package dr.ulysses.entities

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

// iOS runs no other programs like yt-dlp
// shortcut: no downloads; a Kristine server could do them as for the web app, share its code when they're wanted here
actual val canDownloadSongs: StateFlow<Boolean> = MutableStateFlow(false)

actual suspend fun downloadAudio(
    query: String,
    fileName: String,
    onProgress: (String) -> Unit,
): String = notOnIos()

actual suspend fun youTubeVideos(link: String): List<YouTubeVideo> = notOnIos()

actual suspend fun youTubeFingerprint(link: String): IntArray? = notOnIos()

private fun notOnIos(): Nothing = throw UnsupportedOperationException("Kristine can't download on this device")
