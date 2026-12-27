package dr.ulysses.network

import dr.ulysses.entities.SongContent
import kotlinx.coroutines.flow.Flow
import kotlin.time.Duration.Companion.seconds

internal const val BROADCAST_MESSAGE_PREFIX = "Kristine Server Discovery:"
internal const val DISCOVERY_PORT = 45678
internal val BROADCAST_INTERVAL = 5.seconds

/** The server's TLS port, unless another app holds it. */
internal const val SERVER_PORT = 45679

/** Serves the file of a library song: `GET /song?path=<server path>`. */
internal const val SONG_ROUTE = "/song"

/** Serves the stored artwork of a library song: `GET /artwork?path=<server path>`. */
internal const val ARTWORK_ROUTE = "/artwork"

/** Serves the audio tagger's installed model files to clients: `GET /tagger?path=<one of TAGGER_FILES>`. */
internal const val TAGGER_ROUTE = "/tagger"

/** Tells a device whether its key is good: 401 without one, 404 on servers from before approval. */
internal const val DEVICE_ROUTE = "/device"

/** The WebSocket where a new device asks for approval; the only route open without a key. */
internal const val PAIR_ROUTE = "/pair"

/** Names the WebSockets' protocol; the device's key follows as a second one, since a browser can send no headers. */
internal const val SOCKET_PROTOCOL = "kristine"

/**
 * Passes a web app's WebSocket on to an MPD server on the local network, byte by byte: `/mpd?address=<it>&port=<it>`.
 */
internal const val MPD_ROUTE = "/mpd"

/** Plays commands from LAN clients, pushes [PlayerUpdate]s to them and announces itself over UDP. */
expect class NetworkServer() {
    suspend fun start(): ServerInfo
    fun stop()
    fun sendPlayerUpdate(update: PlayerUpdate)
}

/** What this device is called on another one that approves it. */
internal expect fun deviceName(): String

/** Emits (address, port) for every server announcement heard on the LAN. */
internal expect fun serverAnnouncements(): Flow<Pair<String, Int>>

/** Whether this platform can store a server's songs to play them here; the web app can't, it only remote-controls. */
internal expect val canPlayServerSongsHere: Boolean

/** Server songs downloaded to play here, kept by their server path. */
internal expect class SongCache() {
    /**
     * The local path of the server song at [serverPath]; [download] streams it into the cache first. Null where
     * files can't be stored.
     */
    suspend fun pathFor(
        serverPath: String,
        download: suspend (into: suspend (SongContent) -> Unit) -> Unit,
    ): String?

    /** Deletes every cached song except [serverPaths]. */
    suspend fun retain(serverPaths: Set<String>)
}

/** This device's IPv4 LAN addresses, the one the default route leaves from first; none in the browser. */
internal expect suspend fun localIpv4Addresses(): List<String>
