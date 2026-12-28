package dr.ulysses.network

import dr.ulysses.Logger
import dr.ulysses.api.external.MpdClient
import dr.ulysses.api.external.MpdException
import dr.ulysses.api.internal.TaskCommand
import dr.ulysses.entities.*
import dr.ulysses.player.Player
import dr.ulysses.player.pauseCurrentSongOnDevice
import io.ktor.client.request.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlin.concurrent.Volatile
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

private val DRIFT_CHECK_INTERVAL = 2.seconds

private val BUSY_RETRY_INTERVAL = 2.seconds

private val RECONNECT_INTERVAL = 5.seconds

// Over this the answer's timing is too uncertain to correct by
private const val MAX_ROUND_TRIP_MS = 200L

data class ServerInfo(
    val port: Int,
    val addresses: List<String> = emptyList(),
    /** SHA-256 of this server's certificate, which clients pin; null where this device runs no server. */
    val fingerprint: String? = null,
)

/**
 * Where the connected server's songs play.
 */
enum class PlayOn(
    val label: String,
) {
    Server(
        label = "Server"
    ),
    Here(
        label = "This device"
    ),

    /**
     * On the server and on this device at once.
     */
    Amplify(
        label = "Amplify"
    ),
}

/**
 * Owns this device's server, and its client connection to another device.
 */
object NetworkManager {
    private val server = NetworkServer()
    private val client = NetworkClient()
    private val mpd = MpdClient(
        onDenied = {
            currentServer.value?.let { [address, port] ->
                passwordRequest.value = PasswordRequest(
                    address = address,
                    port = port,
                    reason = "$address wants a password that allows this."
                )
            }
        }
    )
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var mpdJob: Job? = null
    private const val MAX_RECENT_SERVERS = 8
    private val recentLock = Mutex()

    val localServer: StateFlow<ServerInfo>
        field = MutableStateFlow(ServerInfo(0))

    /**
     * Address → port.
     */
    val discoveredServers: StateFlow<Map<String, Int>>
        field = MutableStateFlow<Map<String, Int>>(emptyMap())

    val currentServer: StateFlow<Pair<String, Int>?>
        field = MutableStateFlow<Pair<String, Int>?>(null)

    /**
     * What [currentServer] is, and so what can be done while connected to it.
     */
    val serverType: StateFlow<ServerType>
        field = MutableStateFlow(ServerType.Kristine)

    /**
     * False while [currentServer] is still being connected to.
     */
    val isConnected: StateFlow<Boolean>
        field = MutableStateFlow(false)

    /**
     * The servers connected to lately, the last one first.
     */
    val recentServers: StateFlow<List<RecentServer>>
        field = MutableStateFlow(emptyList<RecentServer>())

    /**
     * Why the connection ended or failed, when the user didn't end it; shown until dismissed.
     */
    val connectionError: StateFlow<String?>
        field = MutableStateFlow<String?>(null)

    /**
     * The MPD server that needs a password, or another one; null while none does.
     */
    val passwordRequest: StateFlow<PasswordRequest?>
        field = MutableStateFlow<PasswordRequest?>(null)

    /**
     * A server that presented a different certificate than the one pinned for it.
     */
    val certificateChange: StateFlow<CertificateChange?>
        field = MutableStateFlow<CertificateChange?>(null)

    /**
     * What the server that doesn't know this device yet waits for; null while it isn't asking.
     */
    val pairing: StateFlow<Pairing?>
        field = MutableStateFlow<Pairing?>(null)

    /**
     * The devices that want to use the connected server, which this one can approve.
     */
    val approvalRequests: StateFlow<List<ApprovalRequest>>
        field = MutableStateFlow(emptyList<ApprovalRequest>())

    /**
     * The devices that want to use this device's own server or the connected one.
     */
    val openApprovals: Flow<List<ApprovalRequest>> = combine(
        DeviceAccess.requests,
        approvalRequests
    ) { own, remote ->
        own + remote
    }

    /**
     * Where the server's songs play: there, on this device instead, or on both.
     */
    val playOn: StateFlow<PlayOn>
        field = MutableStateFlow(PlayOn.Server)

    /**
     * Whether the server is scanning its library, so library calls wait for it.
     */
    val serverBusy: StateFlow<Boolean>
        field = MutableStateFlow(false)

    private val isMpd get() = serverType.value == ServerType.Mpd

    // The user disconnected or switched servers: the connection's end is no error
    @Volatile
    private var endRequested = false

    private var lastWindow: QueueWindowUpdate? = null
    private var followJob: Job? = null

    // The path on the server of the song this device plays along with
    @Volatile
    private var followedPath: String? = null
    private var driftJob: Job? = null
    private var reconnectJob: Job? = null

    // This device's own clock for timing round trips to the server
    private val clockStart = TimeSource.Monotonic.markNow()

    @Volatile
    private var amplifyDelayMs = 0L
    private val songCache = SongCache()

    fun start() {
        scope.launch {
            try {
                localServer.value = server.start()
            } catch (e: Exception) {
                ensureActive()
                // The app still works as a client and as a local player
                Logger.e(e) {
                    "Local server failed to start"
                }
            }
            client.startDiscovery {
                discoveredServers.value = it
            }
        }
        scope.launch {
            recentServers.value = runCatching {
                SettingsRepository.get(SettingKey.RecentServers)?.value?.let {
                    Json.decodeFromString<List<RecentServer>>(it)
                }
            }.onFailure {
                currentCoroutineContext().ensureActive()
            }.getOrNull()
                .orEmpty()
            // The web app goes back to its server, unless it was last used without one
            recentServers.value.firstOrNull().takeIf {
                !canPlayServerSongsHere && SettingsRepository.get(SettingKey.OwnLibrary)?.value != "true"
            }?.let {
                when (it.type) {
                    ServerType.Kristine -> dial(
                        address = it.address,
                        port = it.port,
                        keepTrying = true
                    )

                    ServerType.Mpd -> connectToMpd(
                        address = it.address,
                        port = it.port
                    )
                }
            }
        }
    }

    /**
     * Puts [server] first in [recentServers] with its [mpdPassword], or takes both out when [keep] is false.
     */
    fun rememberServer(
        server: RecentServer,
        keep: Boolean = true,
        mpdPassword: String? = null,
    ) = scope.launch {
        recentLock.withLock {
            val others = recentServers.value.filter {
                it.address != server.address || it.port != server.port
            }
            val servers = if (keep) {
                (listOf(server) + others).take(MAX_RECENT_SERVERS)
            } else {
                others
            }
            recentServers.value = servers
            SettingsRepository.upsert(
                Setting(
                    key = SettingKey.RecentServers,
                    value = Json.encodeToString(servers)
                )
            )
            MpdPasswords.save(
                server = server,
                password = mpdPassword,
                recent = servers
            )
        }
    }

    fun stop() {
        server.stop()
        client.stopDiscovery()
        client.disconnect()
    }

    fun connectToCustomServer(
        address: String,
        port: Int,
    ) {
        client.addCustomServer(
            address = address,
            port = port
        ) {
            discoveredServers.value = it
        }
        connect(
            address = address,
            port = port
        )
    }

    /**
     * Ends the connection before, [job] when it was to MPD, so its end can't reset the next one.
     */
    private suspend fun endPrevious(job: Job?) {
        endRequested = true
        reconnectJob?.cancelAndJoin()
        job?.cancelAndJoin()
        client.disconnectAndWait()
        endRequested = false
        connectionError.value = null
        passwordRequest.value = null
        certificateChange.value = null
    }

    fun connect(
        address: String,
        port: Int,
    ) = scope.launch {
        endPrevious(mpdJob)
        dial(
            address = address,
            port = port
        )
    }

    /**
     * Connects to a Kristine server. With [keepTrying], also a first attempt that fails is repeated in the web app,
     * [quietly] without telling the user again.
     */
    private suspend fun dial(
        address: String,
        port: Int,
        keepTrying: Boolean = false,
        quietly: Boolean = false,
    ) {
        var wasConnected = false
        var isRefused = false
        serverType.value = ServerType.Kristine
        currentServer.value = address to port
        client.connect(
            address = address,
            port = port,
            pinnedFingerprint = ServerPins.get(address),
            onPlayerUpdate = { update ->
                when (update) {
                    is QueueWindowUpdate -> {
                        lastWindow = update
                        Player.onRemoteWindow(update)
                        if (playOn.value != PlayOn.Server) {
                            follow(update)
                        }
                    }

                    is PositionUpdate -> onPosition(update)
                    is ApprovalRequestsUpdate -> approvalRequests.value = update.requests
                    CanRemoveFromQueueUpdate -> Player.onRemoteCanRemove()
                }
            },
            onConnectionChanged = { connected ->
                isConnected.value = connected
                pairing.value = null
                approvalRequests.value = emptyList()
                if (connected) {
                    wasConnected = true
                    connectionError.value = null
                    if (playOn.value == PlayOn.Here) {
                        send(PlayHereCommand(true))
                    }
                    keepOwnLibrary(false)
                    // In the background, so Connections can show what a sync would do
                    if (canSync.value) {
                        Sync.compare()
                    }
                    rememberServer(
                        RecentServer(
                            address = address,
                            port = port,
                            type = ServerType.Kristine
                        )
                    )
                }
                if (!connected) {
                    stopFollowing()
                    Sync.reset()
                    // A changed certificate has its own card
                    val isLost = !endRequested && certificateChange.value == null
                    // Other devices fall back to their own library; the web app is mostly a remote control
                    val reconnects = isLost && !canPlayServerSongsHere && !isRefused && (wasConnected || keepTrying)
                    if (isLost && wasConnected && connectionError.value == null) {
                        connectionError.value = if (reconnects) {
                            "The connection to $address ended, reconnecting"
                        } else {
                            "The connection to $address ended"
                        }
                    }
                    if (reconnects) {
                        reconnectJob = scope.launch {
                            delay(RECONNECT_INTERVAL)
                            dial(
                                address = address,
                                port = port,
                                keepTrying = true,
                                quietly = true
                            )
                        }
                    } else {
                        currentServer.value = null
                    }
                }
                Player.setRemote(connected)
            },
            // Trust on first use: the first certificate seen is pinned
            onCertificate = { fingerprint ->
                if (ServerPins.get(address) == null) {
                    ServerPins.save(
                        address = address,
                        fingerprint = fingerprint
                    )
                }
            },
            onCertificateChanged = { fingerprint ->
                certificateChange.value = CertificateChange(
                    address = address,
                    port = port,
                    fingerprint = fingerprint
                )
            },
            onPairing = { update ->
                when (update) {
                    is PairChallenge -> {
                        pairing.value = Pairing(
                            address = address,
                            number = update.number,
                            needsCode = !update.hasApprover
                        )
                        if (!update.hasApprover) {
                            client.sendPair(AskForCodeCommand)
                        }
                    }

                    WrongCodeUpdate -> pairing.update {
                        it?.copy(
                            code = CodeState.Wrong
                        )
                    }

                    // The client ends the pairing on these
                    is PairApproved, is PairRefused -> Unit
                }
            },
            // Asking again by itself would bother the user's other devices without end
            onRefused = { reason ->
                isRefused = true
                if (!endRequested) {
                    connectionError.value = "$address didn't let this device in: $reason."
                }
            },
            onFailed = { reason ->
                if (!endRequested && !quietly) {
                    connectionError.value = if (canPlayServerSongsHere) {
                        "The connection to $address failed: $reason"
                    } else {
                        // A page never learns why the browser refused
                        "The connection to $address failed. Open https://$address:$port in this browser once and " +
                                "accept its certificate. If the browser asks, allow access to the local network."
                    }
                }
            },
        )
    }

    /**
     * Connects to an MPD server as its client, like `mpc`; the lists, the queue and the player are then MPD's.
     *
     * @param password Null uses the remembered one, an empty one connects without
     */
    fun connectToMpd(
        address: String,
        port: Int,
        password: String? = null,
    ) {
        val previous = mpdJob
        mpdJob = scope.launch {
            endPrevious(previous)
            val usedPassword = (password ?: MpdPasswords.get(
                address = address,
                port = port
            ))?.ifEmpty {
                null
            }
            // A connection that ended, e.g. when MPD restarted or the computer slept, is tried again until the user
            // disconnects; a first one that fails is not
            var wasConnected = false
            var isDenied = false
            while (true) {
                serverType.value = ServerType.Mpd
                currentServer.value = address to port
                try {
                    mpd.connect(
                        address = address,
                        port = port,
                        password = usedPassword,
                        onConnected = {
                            // Not on reconnecting: the user may have forgotten it meanwhile
                            if (!wasConnected) {
                                rememberServer(
                                    server = RecentServer(
                                        address = address,
                                        port = port,
                                        type = ServerType.Mpd
                                    ),
                                    mpdPassword = usedPassword
                                )
                            }
                            wasConnected = true
                            connectionError.value = null
                            isConnected.value = true
                            keepOwnLibrary(false)
                            Player.setRemote(true)
                            Player.onRemoteCanRemove()
                        },
                        onWindow = Player::onRemoteWindow,
                        onPosition = ::onPosition
                    )
                } catch (e: Exception) {
                    ensureActive()
                    Logger.e(e) {
                        "MPD connection to $address:$port failed"
                    }
                    isDenied = e is MpdException && e.isDenied
                    if (isDenied) {
                        connectionError.value = null
                        passwordRequest.value = PasswordRequest(
                            address = address,
                            port = port,
                            reason = if (usedPassword == null) {
                                "$address needs a password."
                            } else {
                                "$address refused the password. Leave it empty if the server has none."
                            }
                        )
                    } else {
                        connectionError.value = if (wasConnected) {
                            "The connection to $address ended, reconnecting"
                        } else {
                            "The connection to $address failed: ${e.message ?: e::class.simpleName}"
                        }
                    }
                } finally {
                    // Also when the server closes the connection, so the app falls back to its own library
                    isConnected.value = false
                    currentServer.value = null
                    serverType.value = ServerType.Kristine
                    Player.setRemote(false)
                }
                // The same password would be refused again
                if (!wasConnected || isDenied) {
                    break
                }
                delay(5.seconds)
            }
        }
    }

    /** Pins the changed certificate, e.g. after the server app was reinstalled, and connects. */
    fun trustChangedCertificate(change: CertificateChange) = scope.launch {
        ServerPins.save(
            address = change.address,
            fingerprint = change.fingerprint
        )
        connect(
            address = change.address,
            port = change.port
        )
    }

    /**
     * No approved device is at hand: the server writes a code to its log.
     */
    fun askForPairingCode() {
        pairing.update {
            it?.copy(
                needsCode = true
            )
        }
        client.sendPair(AskForCodeCommand)
    }

    fun enterPairingCode(code: String) {
        pairing.update {
            it?.copy(
                code = CodeState.Checking
            )
        }
        client.sendPair(EnterCodeCommand(code))
    }

    /**
     * Picks [number] for a device out of [openApprovals], or refuses it with null.
     */
    fun answerApproval(
        requestId: String,
        number: Int?,
    ) {
        val isRemote = approvalRequests.value.any {
            it.id == requestId
        }
        if (isRemote) {
            send(
                AnswerApprovalCommand(
                    requestId = requestId,
                    number = number
                )
            )
        } else {
            DeviceAccess.answer(
                requestId = requestId,
                number = number
            )
        }
    }

    fun dismissCertificateChange() {
        certificateChange.value = null
    }

    suspend fun remoteArtwork(path: String): ByteArray? = runCatching {
        if (isMpd) {
            mpd.artwork(path)
        } else {
            client.fetchArtwork(path)
        }
    }.onFailure {
        currentCoroutineContext().ensureActive()
    }.getOrNull()

    /**
     * The connected server's audio tagger file [name]; null when not connected to a Kristine server, or it has none.
     */
    suspend fun remoteTaggerFile(name: String): ByteArray? = runCatching {
        if (isMpd) {
            null
        } else {
            client.fetchTaggerFile(name)
        }
    }.onFailure {
        currentCoroutineContext().ensureActive()
    }.getOrNull()

    internal suspend fun callLibrary(
        route: String,
        body: String,
        timeout: Duration? = null,
    ): String {
        if (isMpd) {
            return mpd.answer(
                route = route,
                body = body
            )
        }
        // A busy server is asked again until it answers; the screens keep loading meanwhile
        try {
            while (true) {
                try {
                    return client.callLibrary(
                        route = route,
                        body = body,
                        timeout = timeout
                    )
                } catch (_: ServerBusyException) {
                    serverBusy.value = true
                    delay(BUSY_RETRY_INTERVAL)
                }
            }
        } finally {
            serverBusy.value = false
        }
    }

    // Whether the web app starts with its own library next time
    private fun keepOwnLibrary(isUsed: Boolean) {
        if (canPlayServerSongsHere) {
            return
        }
        scope.launch {
            SettingsRepository.upsert(
                Setting(
                    key = SettingKey.OwnLibrary,
                    value = isUsed.toString()
                )
            )
        }
    }

    // MPD runs no long library tasks; its screens are disabled
    internal fun sendTask(command: TaskCommand) {
        if (!isMpd) {
            client.sendTask(command)
        }
    }

    fun dismissPasswordRequest() {
        passwordRequest.value = null
    }

    fun dismissConnectionError() {
        connectionError.value = null
    }

    fun disconnect() {
        endRequested = true
        keepOwnLibrary(true)
        reconnectJob?.cancel()
        client.disconnect()
        mpdJob?.cancel()
        isConnected.value = false
        currentServer.value = null
        pairing.value = null
        approvalRequests.value = emptyList()
        stopFollowing()
        Sync.reset()
        Player.setRemote(false)
    }

    fun setPlayOn(target: PlayOn) {
        playOn.value = target
        // Only here, the server goes silent and the song moves here; it gets its sound back when this device leaves
        send(PlayHereCommand(target == PlayOn.Here))
        watchDrift()
        if (target != PlayOn.Server) {
            lastWindow?.let(::follow)
        } else {
            followJob?.cancel()
            followedPath = null
            Player.followOnDevice(
                song = null,
                isPlaying = false
            )
        }
    }

    // While amplifying, asks the server for its exact position now and then; the answers keep this device in step
    private fun watchDrift() {
        driftJob?.cancel()
        if (playOn.value != PlayOn.Amplify) {
            return
        }
        driftJob = scope.launch {
            while (true) {
                // Read each time, so a changed setting applies while playing
                amplifyDelayMs = SettingsRepository.get(SettingKey.AmplifyDelayMs)?.value?.toLongOrNull() ?: 0L
                askPosition()
                delay(DRIFT_CHECK_INTERVAL)
            }
        }
    }

    /**
     * Asks the server for its exact position; the answer goes to the player.
     */
    fun askPosition() = send(PositionCommand(nowMs()))

    private fun onPosition(update: PositionUpdate) {
        val roundTripMs = nowMs() - update.sentAtMs
        // A slow answer says little about where the server is now
        if (roundTripMs > MAX_ROUND_TRIP_MS) {
            return
        }
        scope.launch(Dispatchers.Main) {
            // The server read its position about halfway through the round trip, and has played on since
            val readAtMs = update.sentAtMs + roundTripMs / 2
            val positionMs = update.positionMs + (nowMs() - readAtMs)
            Player.onRemotePosition(positionMs)
            if (playOn.value == PlayOn.Amplify) {
                Player.correctDrift(positionMs + amplifyDelayMs)
            }
        }
    }

    private fun nowMs() = clockStart.elapsedNow().inWholeMilliseconds

    // Plays the server's current song here: this library's own copy, else the downloaded file
    private fun follow(window: QueueWindowUpdate) {
        followJob?.cancel()
        followJob = scope.launch {
            try {
                if (window.current?.path != followedPath) {
                    // The song before is over, also while the new one is still downloaded
                    followedPath = window.current?.path
                    pauseCurrentSongOnDevice()
                }
                val current = window.current?.let {
                    localCopy(it)
                }
                // Where the device's player must be read
                withContext(Dispatchers.Main) {
                    Player.followOnDevice(
                        song = current,
                        isPlaying = window.isPlaying
                    )
                }
                // The neighbors come ahead of time, so skipping doesn't wait for a download
                listOfNotNull(window.next, window.previous).forEach {
                    localCopy(it)
                }
                songCache.retain(window.songs.mapTo(HashSet()) {
                    it.path
                })
            } catch (e: Exception) {
                ensureActive()
                Logger.e(e) {
                    "Playing the server's song here failed"
                }
            }
        }
    }

    /**
     * Streams the file of the connected server's song at [path] to [read].
     */
    suspend fun <T> downloadSong(
        path: String,
        read: suspend (SongContent) -> T,
    ): T = client.downloadSong(
        path = path,
        read = read
    )

    /**
     * Streams [body], from [songFileBody], as [song]'s file to the connected server's library; its path there, or null
     * when the name is taken.
     */
    suspend fun uploadSong(
        song: Song,
        body: HttpRequestBuilder.() -> Unit,
    ): String? = client.uploadSong(
        song = song,
        body = body
    )

    private suspend fun localCopy(song: Song): Song? =
        SongRepository.findMatch(song) ?: songCache.pathFor(song.path) { into ->
            client.downloadSong(
                path = song.path,
                read = into
            )
        }?.let {
            song.copy(
                path = it
            )
        }

    private fun stopFollowing() {
        followJob?.cancel()
        followedPath = null
        lastWindow = null
        scope.launch {
            songCache.retain(emptySet())
        }
    }

    fun send(command: WebSocketCommand) {
        when {
            !isConnected.value -> Unit
            isMpd -> mpd.send(command)
            else -> client.send(command)
        }
    }

    fun sendPlayerUpdate(update: PlayerUpdate) = server.sendPlayerUpdate(update)

    /**
     * This device shows [number] to be picked on an approved one, or takes the code from the server's log when it
     * [needsCode].
     */
    data class Pairing(
        val address: String,
        val number: Int,
        val needsCode: Boolean,
        val code: CodeState = CodeState.Empty,
    )

    enum class CodeState {
        Empty,
        Checking,
        Wrong,
    }

    /**
     * An MPD server that needs a password, and why. Not a data class: each refusal is a new request.
     */
    class PasswordRequest(
        val address: String,
        val port: Int,
        val reason: String,
    )

    /**
     * A server that presented a different certificate than the one pinned for it.
     */
    data class CertificateChange(
        val address: String,
        val port: Int,
        val fingerprint: String,
    )
}
