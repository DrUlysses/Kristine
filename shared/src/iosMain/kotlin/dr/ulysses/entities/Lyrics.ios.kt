package dr.ulysses.entities

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.writeString
import platform.AVFoundation.lyrics

actual suspend fun localLyrics(path: String): String? = lrcPath(path).takeIf(::fileExists)?.let {
    readTextFile(it)
} ?: withContext(Dispatchers.IO) {
    audioFile(path).lyrics?.ifBlank {
        null
    }
}

actual suspend fun saveLyricsFile(
    path: String,
    lyrics: String,
) {
    withContext(Dispatchers.IO) {
        // Without the file the lyrics are looked up again
        val _ = runCatching {
            if (fileExists(path)) {
                SystemFileSystem.sink(Path(localFilePath(lrcPath(path)))).buffered().use {
                    it.writeString(lyrics)
                }
            }
        }
    }
}

/**
 * "Song.mp3" → "Song.lrc" in the same folder, as most players look for it.
 */
private fun lrcPath(path: String) = "${path.substringBeforeLast('.')}.lrc"
