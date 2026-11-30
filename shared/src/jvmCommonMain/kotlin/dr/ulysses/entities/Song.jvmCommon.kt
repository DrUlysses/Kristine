package dr.ulysses.entities

import dr.ulysses.Logger
import io.ktor.util.cio.readChannel
import io.ktor.utils.io.jvm.javaio.copyTo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import java.io.File

// Desktop stores file:/// URIs, Android plain paths
internal fun localFilePath(path: String) = path.removePrefix("file:///")

actual fun fileExists(path: String): Boolean = SystemFileSystem.exists(Path(localFilePath(path)))

/**
 * Runs [edit] on [file], or on a copy of it where the tag library can't rewrite the file itself, and keeps the
 * result in [file].
 */
internal expect fun editSongFile(
    file: File,
    edit: (File) -> Unit,
)

/**
 * Writes [content] to the new file [file] with its folders as it comes in; false when a file is there already,
 * writing fails, or fewer bytes came than promised.
 */
internal suspend fun writeNewFile(
    file: String,
    content: SongContent,
): Boolean = withContext(Dispatchers.IO) {
    val target = Path(file)
    if (SystemFileSystem.exists(target)) {
        return@withContext false
    }
    // Written aside first, so a canceled or broken download never leaves a cut-off song behind. It keeps the song's
    // extension: Android lets apps create only audio files in the music folder
    val partial = Path("${file.substringBeforeLast('.')}.part.${file.substringAfterLast('.')}")
    try {
        target.parent?.let(SystemFileSystem::createDirectories)
        val written = File(partial.toString()).outputStream().use {
            content.channel.copyTo(it)
        }
        // A sender that stops halfway just ends the stream, which looks like a whole file
        check(content.length == null || written == content.length) {
            "Got $written of ${content.length} bytes"
        }
        SystemFileSystem.atomicMove(
            source = partial,
            destination = target
        )
        true
    } catch (e: Exception) {
        SystemFileSystem.delete(
            path = partial,
            mustExist = false
        )
        currentCoroutineContext().ensureActive()
        Logger.e(e) {
            "Couldn't write $file"
        }
        false
    }
}

actual fun readSongFile(path: String): SongContent? = File(localFilePath(path)).takeIf {
    it.isFile && it.canRead()
}?.let {
    SongContent(
        channel = it.readChannel(),
        length = it.length()
    )
}
