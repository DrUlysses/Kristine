package dr.ulysses.network

import dr.ulysses.Logger
import dr.ulysses.api.internal.LibraryRoutes
import dr.ulysses.api.internal.LibraryTasks
import dr.ulysses.api.internal.TaskCommand
import dr.ulysses.api.internal.TaskUpdate
import dr.ulysses.entities.Song
import dr.ulysses.entities.SongContent
import io.ktor.client.*
import io.ktor.client.plugins.*
import io.ktor.client.plugins.websocket.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.http.content.*
import io.ktor.serialization.kotlinx.*
import io.ktor.websocket.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.catch
import kotlinx.serialization.json.Json
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class NetworkClient {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    // Every read and write of `servers` runs here, so the map needs no locking
    private val discoveryContext = Dispatchers.Default.limitedParallelism(1)
    private val servers = mutableMapOf<String, Seen>()
    private var discoveryJob: Job? = null

    private var connectionJob: Job? = null
    private var session: DefaultClientWebSocketSession? = null
    private var tasksSession: DefaultClientWebSocketSession? = null

    // Each connection has its own client, because the client holds that server's pinned certificate
    private var connectionClient: HttpClient? = null
    private var serverUrl = ""
    private var pairSession: DefaultClientWebSocketSession? = null

    private data class Seen(
        val port: Int,
        val at: Long,
    )

    fun startDiscovery(onServersChanged: (Map<String, Int>) -> Unit) {
        if (discoveryJob != null) {
            return
        }
        discoveryJob = scope.launch(discoveryContext) {
            launch {
                while (isActive) {
                    val now = Clock.System.now().toEpochMilliseconds()
                    servers.values.removeAll {
                        now - it.at > SERVER_TIMEOUT.inWholeMilliseconds
                    }
                    onServersChanged(snapshot())
                    delay(BROADCAST_INTERVAL)
                }
            }
            serverAnnouncements()
                .catch {
                    Logger.e(it) {
                        "UDP discovery stopped"
                    }
                }.collect { (address, port) ->
                    servers[address] = Seen(
                        port = port,
                        at = Clock.System.now().toEpochMilliseconds()
                    )
                    onServersChanged(snapshot())
                }
        }
    }

    fun stopDiscovery() {
        discoveryJob?.cancel()
        discoveryJob = null
        scope.launch(discoveryContext) {
            servers.clear()
        }
    }

    /** A server typed in by hand never announces itself, so it never goes stale. */
    fun addCustomServer(
        address: String,
        port: Int,
        onServersChanged: (Map<String, Int>) -> Unit,
    ) {
        scope.launch(discoveryContext) {
            servers[address] = Seen(
                port = port,
                at = Long.MAX_VALUE
            )
            onServersChanged(snapshot())
        }
    }

    // A copy, because StateFlow ignores a value equal to the previous one
    private fun snapshot() = servers.mapValues {
        it.value.port
    }

    /**
     * Connects over TLS, accepting only [pinnedFingerprint] (any certificate when null). [onCertificate] gets the
     * fingerprint of a connected server, [onCertificateChanged] the one a server presented instead of the pinned one.
     * A server that doesn't know this device yet reports to [onPairing] until it lets it in or [onRefused].
     */
    fun connect(
        address: String,
        port: Int,
        pinnedFingerprint: String?,
        onPlayerUpdate: (PlayerUpdate) -> Unit,
        onConnectionChanged: (Boolean) -> Unit,
        onCertificate: suspend (String) -> Unit,
        onCertificateChanged: (String) -> Unit,
        onPairing: (PairUpdate) -> Unit,
        onRefused: (String) -> Unit,
        onFailed: (String) -> Unit,
    ) {
        if (connectionJob?.isActive == true) {
            return
        }
        connectionJob = scope.launch {
            var presented: String? = null
            // Null until the server asked for one
            var key: String? = null
            val client = pinnedHttpClient(
                pinnedFingerprint = pinnedFingerprint,
                onCertificate = {
                    presented = it
                }
            ) {
                install(WebSockets) {
                    contentConverter = KotlinxWebsocketSerializationConverter(Json)
                }
                // No limits of its own; a call that waits for the AI model sets longer ones
                install(HttpTimeout)
                defaultRequest {
                    key?.let(::bearerAuth)
                }
            }
            connectionClient = client
            serverUrl = "https://$address:$port"
            try {
                suspend fun isRefused() = client.get("$serverUrl$DEVICE_ROUTE").status == HttpStatusCode.Unauthorized
                // Servers from before approval don't know the route, and let everyone in
                if (isRefused()) {
                    // The certificate names the server wherever it is; a browser hides it
                    val server = presented ?: "$address:$port"
                    key = ServerKeys.get(server)
                    if (key == null || isRefused()) {
                        key = null
                        key = pair(
                            client = client,
                            address = address,
                            port = port,
                            onPairing = onPairing
                        ).also {
                            ServerKeys.save(
                                server = server,
                                key = it
                            )
                        }
                    }
                }
                client.wss(
                    host = address,
                    port = port,
                    path = "/player",
                    request = {
                        socketProtocols(key)
                    }
                ) {
                    session = this
                    presented?.let {
                        onCertificate(it)
                    }
                    onConnectionChanged(true)
                    // Long library tasks have their own socket; it closes with this one
                    launch {
                        try {
                            client.wss(
                                host = address,
                                port = port,
                                path = LibraryRoutes.TASKS_ROUTE,
                                request = {
                                    socketProtocols(key)
                                }
                            ) {
                                tasksSession = this
                                for (frame in incoming) {
                                    if (frame !is Frame.Text) {
                                        continue
                                    }
                                    runCatching {
                                        Json.decodeFromString<TaskUpdate>(frame.readText())
                                    }.onSuccess(LibraryTasks::onUpdate)
                                        .onFailure {
                                            Logger.e(it) {
                                                "Ignoring malformed task update"
                                            }
                                        }
                                }
                            }
                        } catch (e: Exception) {
                            currentCoroutineContext().ensureActive()
                            Logger.e(e) {
                                "Task connection to $address:$port failed"
                            }
                        } finally {
                            tasksSession = null
                        }
                    }
                    for (frame in incoming) {
                        if (frame !is Frame.Text) {
                            continue
                        }
                        runCatching {
                            Json.decodeFromString<PlayerUpdate>(frame.readText())
                        }.onSuccess(onPlayerUpdate)
                            .onFailure {
                                Logger.e(it) {
                                    "Ignoring malformed player update"
                                }
                            }
                    }
                    // Asking again by itself would pester whoever just removed it
                    val reason = runCatching {
                        closeReason.await()
                    }.onFailure {
                        currentCoroutineContext().ensureActive()
                    }.getOrNull()
                    if (reason?.knownReason == CloseReason.Codes.VIOLATED_POLICY) {
                        throw NotApprovedException("It was removed from the approved devices")
                    }
                }
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                val changed = presented?.takeIf {
                    pinnedFingerprint != null && it != pinnedFingerprint
                }
                if (e is NotApprovedException) {
                    onRefused(e.reason)
                } else if (changed != null) {
                    onCertificateChanged(changed)
                } else {
                    Logger.e(e) {
                        "WebSocket connection to $address:$port failed"
                    }
                    onFailed(e.message ?: e::class.simpleName.orEmpty())
                }
            } finally {
                // Also runs when the server closes the socket, so the app falls back to local playback
                session = null
                connectionClient = null
                client.close()
                onConnectionChanged(false)
            }
        }
    }

    /**
     * Asks for approval; returns this device's new key.
     */
    private suspend fun pair(
        client: HttpClient,
        address: String,
        port: Int,
        onPairing: (PairUpdate) -> Unit,
    ): String {
        var key: String? = null
        client.wss(
            host = address,
            port = port,
            path = PAIR_ROUTE,
            request = {
                header(
                    key = HttpHeaders.SecWebSocketProtocol,
                    value = SOCKET_PROTOCOL
                )
            }
        ) {
            pairSession = this
            try {
                sendSerialized<PairCommand>(PairHello(deviceName()))
                for (frame in incoming) {
                    if (frame !is Frame.Text) {
                        continue
                    }
                    when (val update = Json.decodeFromString<PairUpdate>(frame.readText())) {
                        is PairApproved -> {
                            key = update.key
                            break
                        }

                        is PairRefused -> throw NotApprovedException(update.reason)
                        is PairChallenge, WrongCodeUpdate -> onPairing(update)
                    }
                }
            } finally {
                pairSession = null
            }
        }
        return key ?: throw NotApprovedException("The server ended the connection")
    }

    fun sendPair(command: PairCommand) {
        val session = pairSession ?: return
        scope.launch {
            runCatching {
                session.sendSerialized(command)
            }.onFailure {
                currentCoroutineContext().ensureActive()
                Logger.e(it) {
                    "Sending ${command::class.simpleName} failed"
                }
            }
        }
    }

    // Servers from before approval name no protocol, which a browser that asked for one takes as a failure
    private fun HttpRequestBuilder.socketProtocols(key: String?) {
        if (key != null) {
            listOf(SOCKET_PROTOCOL, key).forEach {
                header(
                    key = HttpHeaders.SecWebSocketProtocol,
                    value = it
                )
            }
        }
    }

    fun disconnect() {
        connectionJob?.cancel()
        connectionJob = null
    }

    /** [disconnect], returning once the connection has ended. */
    suspend fun disconnectAndWait() {
        connectionJob?.cancelAndJoin()
        connectionJob = null
    }

    fun send(command: WebSocketCommand) {
        val session = session ?: return
        // Started right here, so the commands leave in the order they were given
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                session.sendSerialized<WebSocketCommand>(command)
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                Logger.e(e) {
                    "Sending ${command::class.simpleName} failed"
                }
            }
        }
    }

    internal fun sendTask(command: TaskCommand) {
        val session = tasksSession ?: return
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            try {
                session.send(Frame.Text(Json.encodeToString(command)))
            } catch (e: Exception) {
                currentCoroutineContext().ensureActive()
                Logger.e(e) {
                    "Sending ${command::class.simpleName} failed"
                }
            }
        }
    }

    /**
     * A call to the connected server's library API: JSON [body] in, JSON out.
     */
    internal suspend fun callLibrary(
        route: String,
        body: String,
        timeout: Duration? = null,
    ): String {
        val client = checkNotNull(connectionClient) {
            "Not connected"
        }
        val response = client.post("$serverUrl$route") {
            contentType(ContentType.Application.Json)
            setBody(body)
            if (timeout != null) {
                timeout {
                    requestTimeoutMillis = timeout.inWholeMilliseconds
                    socketTimeoutMillis = timeout.inWholeMilliseconds
                }
            }
        }
        if (response.status == HttpStatusCode.ServiceUnavailable) {
            throw ServerBusyException()
        }
        check(response.status.isSuccess()) {
            "$route: ${response.status} ${response.bodyAsText()}"
        }
        return response.bodyAsText()
    }

    /** Null when the server has no artwork for [path]. */
    suspend fun fetchArtwork(path: String): ByteArray? = get(
        route = ARTWORK_ROUTE,
        path = path
    ).takeIf {
        it.status.isSuccess()
    }?.bodyAsBytes()

    /** Null when the server has no audio tagger installed. */
    suspend fun fetchTaggerFile(name: String): ByteArray? = get(
        route = TAGGER_ROUTE,
        path = name
    ).takeIf {
        it.status.isSuccess()
    }?.bodyAsBytes()

    /**
     * Streams the file of the server's song at [path] to [read] as it arrives, so its size doesn't matter.
     */
    suspend fun <T> downloadSong(
        path: String,
        read: suspend (SongContent) -> T,
    ): T {
        val client = checkNotNull(connectionClient) {
            "Not connected"
        }
        return client.prepareGet("$serverUrl$SONG_ROUTE") {
            parameter(
                key = "path",
                value = path
            )
        }.execute { response ->
            check(response.status.isSuccess()) {
                "Download of $path: ${response.status}"
            }
            read(
                SongContent(
                    channel = response.bodyAsChannel(),
                    length = response.contentLength()
                )
            )
        }
    }

    /**
     * Streams [content] as [song]'s file to the server's library, with [song]'s tags; returns its path there, or null
     * when a file of that name is there already.
     */
    suspend fun uploadSong(
        song: Song,
        content: SongContent,
    ): String? {
        val client = checkNotNull(connectionClient) {
            "Not connected"
        }
        val response = client.post("$serverUrl$SONG_ROUTE") {
            parameter(
                key = "song",
                value = Json.encodeToString(
                    song.copy(
                        artwork = null,
                        playlists = emptyList()
                    )
                )
            )
            // With its length, so the server can tell a whole file from one cut off
            setBody(object : OutgoingContent.ReadChannelContent() {
                override val contentLength = content.length

                override fun readFrom() = content.channel
            })
        }
        if (response.status == HttpStatusCode.Conflict) {
            return null
        }
        // Servers from before uploads have no such route; every other song would fail the same way
        if (response.status == HttpStatusCode.MethodNotAllowed) {
            throw UnsupportedOperationException("The server's Kristine is too old to receive songs, update it")
        }
        if (response.status == HttpStatusCode.Forbidden) {
            throw UnsupportedOperationException(response.bodyAsText())
        }
        check(response.status.isSuccess()) {
            "Upload of ${song.path}: ${response.status}"
        }
        return response.bodyAsText()
    }

    /** A request to the connected server, about its song at [path] when given. */
    private suspend fun get(
        route: String,
        path: String? = null,
    ): HttpResponse {
        val client = checkNotNull(connectionClient) {
            "Not connected"
        }
        return client.get("$serverUrl$route") {
            path?.let {
                parameter(
                    key = "path",
                    value = it
                )
            }
        }
    }

    private companion object {
        val SERVER_TIMEOUT = 15.seconds
    }
}

/**
 * The server is scanning its library and answers no library calls until it's done.
 */
class ServerBusyException : Exception("The server is busy scanning its library")

/**
 * The server didn't let this device in.
 */
private class NotApprovedException(val reason: String) : Exception(reason)
