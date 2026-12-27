package dr.ulysses.entities

import dr.ulysses.api.external.rawFingerprint
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.io.File

actual val canDownloadSongs: StateFlow<Boolean> = MutableStateFlow(true)

/**
 * Gives [use] the mp3 that yt-dlp makes of [query], a link or a search, named [fileName]; it's deleted afterward.
 */
internal expect suspend fun <T> withYouTubeAudio(
    query: String,
    fileName: String,
    onProgress: (String) -> Unit = {},
    use: suspend (File) -> T,
): T

actual suspend fun youTubeFingerprint(link: String): IntArray? = withYouTubeAudio(
    query = link,
    fileName = "sound"
) {
    rawFingerprint("file:///" + it.absolutePath)
}
