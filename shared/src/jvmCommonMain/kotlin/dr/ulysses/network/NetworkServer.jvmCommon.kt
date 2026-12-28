package dr.ulysses.network

import dr.ulysses.Logger
import dr.ulysses.SUPPORTED_EXTENSIONS
import dr.ulysses.api.internal.LibraryRoutes
import dr.ulysses.api.internal.helperApi
import dr.ulysses.api.internal.libraryApi
import dr.ulysses.entities.*
import dr.ulysses.player.Player
import dr.ulysses.ui.views.getCurrentPositionMs
import io.ktor.http.*
import io.ktor.network.selector.*
import io.ktor.network.sockets.*
import io.ktor.serialization.kotlinx.*
import io.ktor.server.application.*
import io.ktor.server.cio.*
import io.ktor.server.engine.*
import io.ktor.server.plugins.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*
import io.ktor.server.websocket.*
import io.ktor.util.*
import io.ktor.utils.io.core.*
import io.ktor.websocket.*
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.Json
import java.io.File
import java.net.InetAddress
import java.net.NetworkInterface
import kotlin.math.abs
import kotlin.time.Duration.Companion.seconds
import kotlin.use

// A container sets these when the usual ports are taken; clients must use the same discovery port
private val serverPort = System.getenv("KRISTINE_PORT")?.toIntOrNull() ?: SERVER_PORT
private val discoveryPort = System.getenv("KRISTINE_DISCOVERY_PORT")?.toIntOrNull() ?: DISCOVERY_PORT

private const val WEB_APP_ORIGIN = "https://drulysses.github.io"

// Also a web app built and served on the user's own machine
private fun isWebApp(origin: String) = origin == WEB_APP_ORIGIN || parseUrl(origin)?.host in LOCAL_HOSTS

private val LOCAL_HOSTS = setOf(
    "localhost",
    "127.0.0.1"
)

actual class NetworkServer {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var broadcastJob: Job? = null
    private var httpServer: EmbeddedServer<*, *>? = null
    private var tlsFront: TlsFront? = null
    private var server = ServerInfo(0)

    // Each client gets the windows in their order; one that lags behind skips to the latest, and one that connects
    // later gets it right away
    private val windows = MutableSharedFlow<QueueWindowUpdate>(
        replay = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    // The clients that play the songs themselves; this device is silent while there are any
    private val playingHere = MutableStateFlow(emptySet<DefaultWebSocketSession>())


    // Only these songs can be downloaded: the ones clients were told about
    @Volatile
    private var windowPaths: Set<String> = emptySet()

    actual suspend fun start(): ServerInfo {
        if (broadcastJob != null) {
            return server
        }

        val selectorManager = SelectorManager(Dispatchers.IO)
        val socket = aSocket(selectorManager).udp().bind(
            InetSocketAddress(
                hostname = "0.0.0.0",
                port = 0
            )
        ) {
            broadcast = true
        }
        val port = startHttpServer()
        server = ServerInfo(
            port = port,
            addresses = localIpv4Addresses(),
            fingerprint = ServerCertificate.fingerprint
        )
        Logger.d {
            "Server started: $server"
        }

        val announcement = "$BROADCAST_MESSAGE_PREFIX$port".encodeToByteArray()
        // IO: closing the socket at the end blocks
        broadcastJob = scope.launch(Dispatchers.IO) {
            try {
                while (isActive) {
                    // 255.255.255.255 reaches every device on the local network, whatever its subnet;
                    // loopback finds a second instance on the same machine
                    for (address in listOf("255.255.255.255", "127.0.0.1")) {
                        try {
                            socket.send(
                                Datagram(
                                    packet = ByteReadPacket(announcement),
                                    address = InetSocketAddress(
                                        hostname = address,
                                        port = discoveryPort
                                    )
                                )
                            )
                        } catch (e: Exception) {
                            ensureActive()
                            Logger.e(e) {
                                "Broadcast to $address failed"
                            }
                        }
                    }
                    delay(BROADCAST_INTERVAL)
                }
            } finally {
                socket.close()
                selectorManager.close()
            }
        }
        return server
    }

    // TLS only: the plain server listens on loopback, and the LAN reaches it through the TLS front on [port].
    // Clients pin the certificate's fingerprint on their first connection
    /** Returns the port the LAN reaches the server on. */
    private suspend fun startHttpServer(): Int {
        val server = embeddedServer(
            factory = CIO,
            host = "127.0.0.1",
            port = 0
        ) {
            install(WebSockets) {
                contentConverter = KotlinxWebsocketSerializationConverter(Json)
            }
            // The web app is served from another origin. Any other website open in a browser here must not reach the
            // server through it; the apps send no origin
            install(
                createApplicationPlugin("AllowWebApp") {
                    onCall { call ->
                        val origin = call.request.header(HttpHeaders.Origin) ?: return@onCall
                        if (isWebApp(origin)) {
                            call.response.header(
                                name = HttpHeaders.AccessControlAllowOrigin,
                                value = origin
                            )
                        } else {
                            call.respond(HttpStatusCode.Forbidden)
                        }
                    }
                }
            )
            // After the origin's check, whose header the browser needs to read a refusal
            install(
                createApplicationPlugin("ApprovedDevices") {
                    onCall { call ->
                        // The browser's question before a cross-origin call carries no key
                        if (
                            call.response.isCommitted ||
                            call.request.path() == PAIR_ROUTE ||
                            call.request.httpMethod == HttpMethod.Options
                        ) {
                            return@onCall
                        }
                        val device = call.deviceKey()?.let {
                            DeviceAccess.deviceOf(it)
                        }
                        if (device == null) {
                            call.respond(HttpStatusCode.Unauthorized)
                        } else {
                            call.attributes[DEVICE] = device
                        }
                    }
                }
            )
            routing {
                get(DEVICE_ROUTE) {
                    call.respond(HttpStatusCode.OK)
                }
                webSocket(
                    path = PAIR_ROUTE,
                    protocol = SOCKET_PROTOCOL
                ) {
                    pair(tlsFront?.clientAddress(call.request.origin.remotePort).orEmpty())
                }
                post(LibraryRoutes.DEVICES) {
                    call.respondText(
                        text = Json.encodeToString(
                            DeviceAccess.devices.first().map {
                                it.copy(isThis = it.id == call.attributes[DEVICE].id)
                            }
                        ),
                        contentType = ContentType.Application.Json
                    )
                }
                // The web app's JSON calls are cross-origin: the browser asks first, and refuses them on no answer
                options("{...}") {
                    call.response.header(
                        name = HttpHeaders.AccessControlAllowMethods,
                        value = "GET, POST"
                    )
                    call.request.header(HttpHeaders.AccessControlRequestHeaders)?.let {
                        call.response.header(
                            name = HttpHeaders.AccessControlAllowHeaders,
                            value = it
                        )
                    }
                    call.respond(HttpStatusCode.NoContent)
                }
                libraryApi()
                helperApi()
                webSocket(
                    path = "/player",
                    protocol = SOCKET_PROTOCOL
                ) {
                    closeOnRemoval()
                    // Ends with the connection
                    launch {
                        send(Frame.Text(Json.encodeToString<PlayerUpdate>(CanRemoveFromQueueUpdate)))
                        // The whole queue may be long, so it only goes out when it changed
                        var sentQueue: List<Song>? = null
                        windows.collect { window ->
                            val queue = window.queue.takeIf {
                                it !== sentQueue
                            }
                            send(
                                Frame.Text(
                                    Json.encodeToString<PlayerUpdate>(
                                        window.copy(
                                            queue = queue?.map {
                                                it.copy(
                                                    artwork = null
                                                )
                                            }
                                        )
                                    )
                                )
                            )
                            sentQueue = window.queue
                        }
                    }
                    launch {
                        DeviceAccess.asApprover {
                            DeviceAccess.requests.collect {
                                send(Frame.Text(Json.encodeToString<PlayerUpdate>(ApprovalRequestsUpdate(it))))
                            }
                        }
                    }
                    try {
                        for (frame in incoming) {
                            if (frame !is Frame.Text) {
                                continue
                            }
                            // A malformed or unknown command must not drop the client
                            runCatching {
                                Json.decodeFromString<WebSocketCommand>(frame.readText())
                            }.onSuccess {
                                // Android's player throws on any other thread, which would end the connection
                                withContext(Dispatchers.Main) {
                                    handle(
                                        command = it,
                                        session = this@webSocket
                                    )
                                }
                            }.onFailure {
                                Logger.e(it) {
                                    "Ignoring malformed command"
                                }
                            }
                        }
                    } finally {
                        // A client that left plays nothing anymore: the sound comes back here
                        scope.launch(Dispatchers.Main) {
                            setPlayingHere(
                                session = this@webSocket,
                                enabled = false
                            )
                        }
                    }
                }
                get(ARTWORK_ROUTE) {
                    // shortcut: only artwork already stored in the DB; an Android server stores it once a list showed the song
                    val artwork = call.request.queryParameters["path"]?.let {
                        SongRepository.getArtwork(it)
                    }
                    if (artwork == null) {
                        call.respond(HttpStatusCode.NotFound)
                    } else {
                        call.respondBytes(
                            bytes = artwork,
                            contentType = ContentType.Application.OctetStream
                        )
                    }
                }
                get(TAGGER_ROUTE) {
                    // Only the model's own files, never a path a client names
                    val file = call.request.queryParameters["path"]?.takeIf {
                        it in TAGGER_FILES
                    }?.let {
                        File(appDataDirectory(), it)
                    }?.takeIf {
                        it.isFile
                    } ?: return@get call.respond(HttpStatusCode.NotFound)
                    call.respondFile(file)
                }
                get(SONG_ROUTE) {
                    val path = call.request.queryParameters["path"]
                    // The window's songs, and any song of the library for Sync
                    if (path == null || path !in windowPaths && SongRepository.getByPathOrNull(path) == null) {
                        return@get call.respond(HttpStatusCode.NotFound)
                    }
                    // Streamed from the disk, with its length, so any size fits in memory
                    val file = File(localFilePath(path)).takeIf {
                        it.isFile
                    } ?: return@get call.respond(HttpStatusCode.NotFound)
                    call.respondFile(file)
                }
                // A client's song sent by Sync. The server picks the file's place itself, never the client's path
                post(SONG_ROUTE) {
                    val song = call.request.queryParameters["song"]?.let {
                        runCatching {
                            Json.decodeFromString<Song>(it)
                        }.getOrNull()
                    }
                    val extension = song?.path?.substringAfterLast('.')?.lowercase()
                    val root = musicFolder()
                    if (song == null || extension !in SUPPORTED_EXTENSIONS || root == null) {
                        return@post call.respond(HttpStatusCode.BadRequest)
                    }
                    // Without it, a sender that stops halfway would leave a cut-off song
                    val length = call.request.contentLength() ?: return@post call.respond(
                        HttpStatusCode.LengthRequired
                    )
                    // A Windows client's path has backslashes
                    val name = SongDownloader.safeFileName(song.fileName.substringAfterLast('\\'))
                    // E.g. a folder another program owns, like a cloud's; every song would fail the same way
                    if (!File(localFilePath(root)).canWrite()) {
                        return@post call.respondText(
                            text = "The server can't write to its music folder $root",
                            status = HttpStatusCode.Forbidden
                        )
                    }
                    val file = "${root.trimEnd('/')}/$name.$extension"
                    if (File(file).exists()) {
                        return@post call.respond(HttpStatusCode.Conflict)
                    }
                    val path = writeSongFile(
                        file = file,
                        content = SongContent(
                            channel = call.receiveChannel(),
                            length = length
                        )
                    ) ?: return@post call.respond(HttpStatusCode.BadRequest)
                    // Unsorted until the client's save files it, like a sort by hand
                    SongRepository.upsert(
                        song.copy(
                            path = path,
                            artwork = null,
                            playlists = emptyList(),
                            state = if (song.state == Song.State.Sorted) {
                                Song.State.Unsorted
                            } else {
                                song.state
                            }
                        )
                    )
                    call.respondText(path)
                }
            }
        }.start(
            wait = false
        )
        httpServer = server
        val backendPort = server.engine.resolvedConnectors().first().port
        fun front(port: Int) = TlsFront(
            keyStore = ServerCertificate.keyStore,
            password = ServerCertificate.PASSWORD.toCharArray(),
            port = port,
            backendPort = backendPort
        )
        // A fixed port, so a browser keeps the certificate exception it was given; any free one when it's taken
        val front = runCatching {
            front(serverPort)
        }.getOrElse {
            front(0)
        }
        front.start(scope)
        tlsFront = front
        return front.port
    }

    private fun setPlayingHere(
        session: DefaultWebSocketSession,
        enabled: Boolean,
    ) {
        val clients = playingHere.updateAndGet {
            if (enabled) {
                it + session
            } else {
                it - session
            }
        }
        Player.setSilent(clients.isNotEmpty())
    }

    private suspend fun handle(
        command: WebSocketCommand,
        session: DefaultWebSocketSession,
    ) {
        // Only songs from this library are played; a client sends its own copies, which are looked up here
        when (command) {
            is PlaySongCommand -> {
                val index = command.index
                if (
                    index != null &&
                    Player.state.currentPlaylist.songs.getOrNull(index)?.path == command.song.path
                ) {
                    Player.onPlayInQueueCommand(index)
                } else {
                    SongRepository.findMatch(command.song)?.let {
                        Player.onPlaySongCommand(it)
                    }
                }
            }

            is SetPlaylistCommand -> {
                val matches = SongRepository.findMatches(command.songs)
                val first = matches.getOrNull(command.currentSongIndex)
                if (first == null) {
                    Player.onSongsChanged(matches.filterNotNull())
                } else {
                    // Like a click here: shuffled when shuffle is on
                    Player.startQueue(
                        songs = matches.filterNotNull(),
                        first = first
                    )
                }
            }

            is MoveInQueueCommand -> {
                val song = Player.state.currentPlaylist.songs.getOrNull(command.from)
                if (song?.path == command.path) {
                    Player.onMoveInQueueCommand(
                        from = command.from,
                        to = command.to
                    )
                }
            }

            is RemoveFromQueueCommand -> {
                val songs = Player.state.currentPlaylist.songs
                songs.indices.filter {
                    songs[it].path == command.path
                }.minByOrNull {
                    abs(it - command.index)
                }?.let(Player::onRemoveFromQueueCommand)
            }

            PauseCommand -> Player.onPauseCommand()
            is SeekCommand -> Player.onSeekCommand(command.position * 1000L)
            is SetVolumeCommand -> Player.onVolumeCommand(command.volume)
            is ShuffleCommand -> Player.setShuffle(command.shuffle)
            is RadioCommand -> Player.setRadio(command.on)
            is RepeatCommand -> Player.setRepeat(command.mode)
            ResumeCommand -> Player.onResumeCommand()
            NextCommand -> Player.onNextCommand()
            PreviousCommand -> Player.onPreviousCommand()
            is PlayHereCommand -> setPlayingHere(
                session = session,
                enabled = command.enabled
            )

            is AnswerApprovalCommand -> DeviceAccess.answer(
                requestId = command.requestId,
                number = command.number
            )

            // The answer goes out right away, so its delay stays in the round trip
            is PositionCommand -> {
                session.send(
                    Frame.Text(
                        Json.encodeToString<PlayerUpdate>(
                            PositionUpdate(
                                sentAtMs = command.sentAtMs,
                                positionMs = getCurrentPositionMs()
                            )
                        )
                    )
                )
            }
        }
    }

    actual fun stop() {
        broadcastJob?.cancel()
        broadcastJob = null
        tlsFront?.stop()
        tlsFront = null
        httpServer?.stop(
            gracePeriodMillis = 1000,
            timeoutMillis = 2000
        )
        httpServer = null
    }

    actual fun sendPlayerUpdate(update: PlayerUpdate) {
        when (update) {
            is QueueWindowUpdate -> {
                windowPaths = update.songs.mapTo(HashSet()) {
                    it.path
                }
                windows.tryEmit(update)
            }

            // Only sent to the client that asked
            is PositionUpdate -> Unit

            // Each client gets it when it connects
            CanRemoveFromQueueUpdate -> Unit

            // Every client's connection sends them itself
            is ApprovalRequestsUpdate -> Unit
        }
    }
}

private val DEVICE = AttributeKey<ApprovedDevice>("ApprovedDevice")

/** The key the device sent: in a header, or as a WebSocket's second protocol. */
private fun ApplicationCall.deviceKey(): String? =
    request.header(HttpHeaders.Authorization)?.removePrefix("Bearer ")
        ?: request.headers.getAll(HttpHeaders.SecWebSocketProtocol)?.flatMap {
            it.split(',')
        }?.map(String::trim)?.lastOrNull()

/** Ends the connection once its device isn't approved anymore. */
internal fun DefaultWebSocketServerSession.closeOnRemoval() {
    val id = call.attributes[DEVICE].id
    launch {
        DeviceAccess.devices.first { devices ->
            devices.none {
                it.id == id
            }
        }
        close(
            CloseReason(
                code = CloseReason.Codes.VIOLATED_POLICY,
                message = "Removed"
            )
        )
        // A client that doesn't answer the close could go on sending
        this@closeOnRemoval.cancel()
    }
}

private suspend fun DefaultWebSocketServerSession.pair(address: String) {
    suspend fun receive(): PairCommand? {
        while (true) {
            val frame = incoming.receiveCatching().getOrNull() ?: return null
            if (frame is Frame.Text) {
                return runCatching {
                    Json.decodeFromString<PairCommand>(frame.readText())
                }.getOrNull()
            }
        }
    }

    // It has to say its name at once, and not keep an unapproved connection open
    val hello = withTimeoutOrNull(HELLO_TIME) {
        receive()
    } as? PairHello ?: return
    DeviceAccess.pair(
        deviceName = hello.name,
        address = address,
        send = {
            send(Frame.Text(Json.encodeToString<PairUpdate>(it)))
        },
        receive = ::receive
    )
}

private val HELLO_TIME = 10.seconds

/** This device's LAN addresses, the one other devices most likely reach first. */
// shortcut: Ktor has no API to list network interfaces, so this one call stays on java.net
internal actual suspend fun localIpv4Addresses(): List<String> = withContext(Dispatchers.IO) {
    val addresses = NetworkInterface.getNetworkInterfaces().asSequence()
        .filter {
            it.isUp && !VIRTUAL_INTERFACE.containsMatchIn(it.name)
        }.flatMap {
            it.inetAddresses.asSequence()
        }.filter {
            !it.isLoopbackAddress && it.address.size == 4
        }.map {
            it.address.toIpv4()
        }.toList()
    val routed = defaultRouteAddress()
    addresses.sortedByDescending {
        it == routed
    }
}

/** The address the default route leaves from; connecting a UDP socket picks the route without sending anything. */
private suspend fun defaultRouteAddress(): String? = withContext(Dispatchers.IO) {
    runCatching {
        SelectorManager(Dispatchers.IO).use { selector ->
            aSocket(selector).udp().connect(
                remoteAddress = InetSocketAddress(
                    hostname = "192.0.2.1", // TEST-NET-1: never answered, only routed
                    port = 9
                )
            ).use {
                (it.localAddress as InetSocketAddress).resolveAddress()?.toIpv4()
            }
        }
    }.onFailure {
        currentCoroutineContext().ensureActive()
    }.getOrNull()
}

// Docker, VM and container bridges only reach this machine's own containers and VMs
private val VIRTUAL_INTERFACE = Regex("^(docker|br-|veth|virbr|vmnet|vboxnet)")

private fun ByteArray.toIpv4() = joinToString(".") {
    (it.toInt() and 0xff).toString()
}

internal actual fun serverAnnouncements(): Flow<Pair<String, Int>> = flow {
    val releaseLock = acquireMulticastLock()
    val selectorManager = SelectorManager(Dispatchers.IO)
    val socket = aSocket(selectorManager).udp().bind(
        InetSocketAddress(
            hostname = "0.0.0.0",
            port = discoveryPort
        )
    )
    try {
        while (true) {
            val datagram = socket.receive()
            val message = datagram.packet.readText()
            val port = message.removePrefix(BROADCAST_MESSAGE_PREFIX).toIntOrNull()
            if (!message.startsWith(BROADCAST_MESSAGE_PREFIX) || port == null || port <= 0) {
                continue
            }
            // The raw IP: hostname could trigger a reverse DNS lookup. Announcements from outside the local network are fake
            val address = (datagram.address as? InetSocketAddress)?.resolveAddress()?.takeIf {
                it.size == 4 && InetAddress.getByAddress(it).isLocalNetwork()
            }?.toIpv4()
            if (address != null && address != "0.0.0.0" && address != "255.255.255.255") {
                emit(address to port)
            }
        }
    } finally {
        socket.close()
        selectorManager.close()
        releaseLock()
    }
}.flowOn(Dispatchers.IO)

/** Android's Wi-Fi drops broadcast packets unless the app holds a multicast lock. Returns the release. */
internal expect fun acquireMulticastLock(): () -> Unit
