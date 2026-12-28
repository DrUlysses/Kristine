package dr.ulysses.entities

import dr.ulysses.Logger
import io.ktor.utils.io.*
import kotlinx.coroutines.*
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

/**
 * The plain file path of the song at [path].
 */
internal expect fun localFilePath(path: String): String

actual fun fileExists(path: String): Boolean = SystemFileSystem.exists(Path(localFilePath(path)))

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
        var written = 0L
        SystemFileSystem.sink(partial).use { sink ->
            while (!content.channel.exhausted()) {
                val buffer = content.channel.readBuffer(WRITE_SIZE)
                written += buffer.size
                sink.write(
                    source = buffer,
                    byteCount = buffer.size
                )
            }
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

/**
 * Folders a move left empty, up to [root] itself, which stays.
 */
internal fun removeEmptyFolders(
    from: Path?,
    root: Path,
) {
    var folder = from
    while (
        folder != null &&
        folder != root &&
        folder.toString().startsWith(root.toString()) &&
        SystemFileSystem.list(folder).isEmpty()
    ) {
        SystemFileSystem.delete(folder)
        folder = folder.parent
    }
}

private const val WRITE_SIZE = 64L * 1024
