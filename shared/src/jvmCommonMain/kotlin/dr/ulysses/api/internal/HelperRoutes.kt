package dr.ulysses.api.internal

import dr.ulysses.Logger
import dr.ulysses.api.external.MpdSocket
import dr.ulysses.api.external.connectToMpd
import dr.ulysses.entities.SongDownloader
import dr.ulysses.entities.withYouTubeAudio
import dr.ulysses.entities.youTubeFingerprint
import dr.ulysses.entities.youTubeVideos
import dr.ulysses.network.MPD_ROUTE
import dr.ulysses.network.SOCKET_PROTOCOL
import dr.ulysses.network.closeOnRemoval
import dr.ulysses.network.isLocalNetwork
import io.ktor.server.routing.*
import io.ktor.server.websocket.*
import io.ktor.util.cio.*
import io.ktor.utils.io.*
import io.ktor.websocket.*
import kotlinx.coroutines.*
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import java.io.File
import java.net.InetAddress

private const val CHUNK_BYTES = 64 * 1024

// A close reason has room for 123 bytes
private const val MAX_REASON_LENGTH = 60

private val YOUTUBE_SEARCH = Regex("""ytsearch\d{1,2}:.*""")

/**
 * What the web app can't do in a browser: raw connections to MPD, and yt-dlp.
 */
internal fun Route.helperApi() {
    webSocket(
        path = MPD_ROUTE,
        protocol = SOCKET_PROTOCOL
    ) {
        closeOnRemoval()
        val failure = runCatching {
            passOnToMpd(
                address = requireNotNull(call.request.queryParameters["address"]),
                port = requireNotNull(call.request.queryParameters["port"]).toInt()
            )
        }.onFailure {
            currentCoroutineContext().ensureActive()
            Logger.w(it) {
                "Passing a web app on to MPD failed"
            }
        }.exceptionOrNull()
        close(
            CloseReason(
                code = CloseReason.Codes.NORMAL,
                message = failure?.let {
                    it.message ?: it::class.simpleName
                }.orEmpty().take(MAX_REASON_LENGTH)
            )
        )
    }
    webSocket(
        path = LibraryRoutes.YOUTUBE_ROUTE,
        protocol = SOCKET_PROTOCOL
    ) {
        closeOnRemoval()
        runCatching {
            answer(Json.decodeFromString<YouTubeRequest>((incoming.receive() as Frame.Text).readText()))
        }.onFailure {
            currentCoroutineContext().ensureActive()
            Logger.w(it) {
                "A web app's YouTube request failed"
            }
            send(YouTubeFailure(it.message.orEmpty()))
        }
    }
}

/**
 * Passes everything between this web app and the MPD server at [address]:[port] on, until one of them leaves. Only an
 * MPD server on the local network, so nothing else is reached through this device.
 */
private suspend fun WebSocketServerSession.passOnToMpd(
    address: String,
    port: Int,
) {
    val host = withContext(Dispatchers.IO) {
        InetAddress.getByName(address)
    }
    require(host.isLocalNetwork()) {
        "$address isn't on the local network"
    }
    val connection = connectToMpd(
        address = checkNotNull(host.hostAddress),
        port = port
    )
    try {
        // Nothing is sent before it has proven to be MPD
        send("${MpdSocket(connection).greet()}\n".encodeToByteArray())
        coroutineScope {
            val answers = launch {
                val buffer = ByteArray(CHUNK_BYTES)
                while (true) {
                    val count = connection.input.readAvailable(buffer)
                    if (count < 0) {
                        break
                    }
                    send(buffer.copyOf(count))
                }
                // Ends the loop below too
                incoming.cancel()
            }
            try {
                for (frame in incoming) {
                    connection.send(frame.data)
                }
            } catch (_: CancellationException) {
                currentCoroutineContext().ensureActive()
            }
            answers.cancel()
        }
    } finally {
        connection.close()
    }
}

private suspend fun WebSocketServerSession.answer(request: YouTubeRequest) = when (request) {
    is VideosRequest -> send(YouTubeVideos(youTubeVideos(checked(request.link))))
    is PrintRequest -> send(YouTubePrint(youTubeFingerprint(checked(request.link))))
    is AudioRequest -> withYouTubeAudio(
        query = checked(request.query),
        fileName = "song",
        onProgress = {
            outgoing.trySend(frame(YouTubeProgress(it)))
        },
        use = ::sendFile
    )
}

/**
 * [query] if yt-dlp may be given it: a YouTube link or search, never an option, a file or another site.
 */
private fun checked(query: String) = query.trim().also {
    require(SongDownloader.isYouTubeLink(it) || YOUTUBE_SEARCH.matches(it)) {
        "Not a YouTube link"
    }
}

private suspend fun WebSocketServerSession.sendFile(file: File) {
    send(
        YouTubeFile(
            extension = file.extension,
            size = file.length()
        )
    )
    val content = file.readChannel()
    val buffer = ByteArray(CHUNK_BYTES)
    while (true) {
        val count = content.readAvailable(buffer)
        if (count < 0) {
            break
        }
        send(buffer.copyOf(count))
    }
}

private suspend fun WebSocketServerSession.send(answer: YouTubeAnswer) = send(frame(answer))

private fun frame(answer: YouTubeAnswer) = Frame.Text(Json.encodeToString(answer))
