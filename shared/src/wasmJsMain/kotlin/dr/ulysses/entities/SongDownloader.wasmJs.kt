package dr.ulysses.entities

import dr.ulysses.api.internal.*
import dr.ulysses.network.HelperServer
import dr.ulysses.network.NetworkManager
import dr.ulysses.network.helper
import io.ktor.client.plugins.websocket.*
import io.ktor.utils.io.*
import io.ktor.websocket.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.serialization.json.Json

// A browser can't run yt-dlp or read YouTube's pages: the Kristine server last connected to does it for it
actual val canDownloadSongs: StateFlow<Boolean> = combine(
    flow = MusicFolder.state,
    flow2 = NetworkManager.recentServers
) { folder, servers ->
    folder.canWrite && servers.helper() != null
}.stateIn(
    scope = CoroutineScope(Dispatchers.Main),
    started = SharingStarted.Eagerly,
    initialValue = false
)

actual suspend fun downloadAudio(
    query: String,
    fileName: String,
    onProgress: (String) -> Unit,
): String {
    val folder = checkNotNull(musicFolder()) {
        "The music folder isn't open"
    }
    check(MusicFolder.mayChange()) {
        "The browser wasn't allowed to change the music folder"
    }
    // Usually another copy of the same song, which then already has its own entry
    MusicFolder.paths().find {
        it.substringBeforeLast('.') == "$folder/$fileName"
    }?.let {
        error("${it.substringAfterLast('/')} already exists in $folder")
    }
    return ask(AudioRequest(query)) { answer ->
        when (answer) {
            is YouTubeProgress -> {
                onProgress(answer.line)
                null
            }

            is YouTubeFile -> checkNotNull(
                writeSongFile(
                    file = "$folder/$fileName.${answer.extension}",
                    content = SongContent(
                        channel = ByteReadChannel(receiveBytes(answer.size.toInt())),
                        length = answer.size
                    )
                )
            ) {
                "$fileName couldn't be written to $folder"
            }

            else -> unexpected(answer)
        }
    }
}

actual suspend fun youTubeVideos(link: String): List<YouTubeVideo> = ask(VideosRequest(link)) {
    (it as? YouTubeVideos ?: unexpected(it)).videos
}

actual suspend fun youTubeFingerprint(link: String): IntArray? = ask(PrintRequest(link)) {
    Print((it as? YouTubePrint ?: unexpected(it)).print)
}.values

private class Print(val values: IntArray?)

/**
 * Sends [request] to the server and gives [take] its answers until that returns something.
 */
private suspend fun <T : Any> ask(
    request: YouTubeRequest,
    take: suspend DefaultClientWebSocketSession.(YouTubeAnswer) -> T?,
): T = HelperServer.connect(LibraryRoutes.YOUTUBE_ROUTE) {
    send(Frame.Text(Json.encodeToString(request)))
    for (frame in incoming) {
        if (frame !is Frame.Text) {
            continue
        }
        val answer = Json.decodeFromString<YouTubeAnswer>(frame.readText())
        if (answer is YouTubeFailure) {
            error(answer.reason)
        }
        take(answer)?.let {
            return@connect it
        }
    }
    error("The server ended the connection")
}

private suspend fun DefaultClientWebSocketSession.receiveBytes(size: Int): ByteArray {
    val bytes = ByteArray(size)
    var count = 0
    while (count < size) {
        val data = incoming.receive().data
        data.copyInto(
            destination = bytes,
            destinationOffset = count
        )
        count += data.size
    }
    return bytes
}

private fun unexpected(answer: YouTubeAnswer): Nothing = error("Unexpected answer: ${answer::class.simpleName}")
