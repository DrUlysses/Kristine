package dr.ulysses.entities

import dr.ulysses.Logger
import dr.ulysses.PLAYLIST_EXTENSIONS
import io.ktor.client.request.*
import io.ktor.http.content.*
import io.ktor.utils.io.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readString
import platform.Foundation.NSHomeDirectory

// The Files app shows it as "On My iPhone", Kristine. iOS gives the app's folder another place with each update, so
// the library keeps paths from there
internal const val MUSIC_FOLDER = "/Documents"

actual suspend fun musicFolder(): String? = MUSIC_FOLDER

// Songs copied from a server lie outside, with their whole path
internal actual fun localFilePath(path: String): String =
    if (path == MUSIC_FOLDER || path.startsWith("$MUSIC_FOLDER/")) {
        NSHomeDirectory() + path
    } else {
        path
    }

/**
 * The files in the folder [folder] and below, as paths like [folder]'s.
 */
internal fun filesIn(folder: String): Sequence<String> = SystemFileSystem.list(Path(localFilePath(folder)))
    .asSequence()
    .filter {
        // The Files app keeps what the user deleted in .Trash
        !it.name.startsWith('.')
    }.flatMap {
        val path = "$folder/${it.name}"
        if (SystemFileSystem.metadataOrNull(it)?.isDirectory == true) {
            filesIn(path)
        } else {
            sequenceOf(path)
        }
    }

actual suspend fun moveSongFile(
    from: String,
    to: String,
): Boolean = withContext(Dispatchers.IO) {
    val source = Path(localFilePath(from))
    val target = Path(localFilePath(to))
    val moved = runCatching {
        target.parent?.let(SystemFileSystem::createDirectories)
        SystemFileSystem.atomicMove(
            source = source,
            destination = target
        )
    }.isSuccess
    if (moved) {
        // Tidying up must not turn a done move into a failed one: the entry has to follow the file
        val _ = runCatching {
            removeEmptyFolders(
                from = source.parent,
                root = Path(localFilePath(MUSIC_FOLDER))
            )
        }
    }
    moved
}

actual suspend fun writeSongFile(
    file: String,
    content: SongContent,
): String? = file.takeIf {
    writeNewFile(
        file = localFilePath(file),
        content = content
    )
}

actual suspend fun songFileBody(path: String): (HttpRequestBuilder.() -> Unit)? {
    val file = Path(localFilePath(path))
    val size = SystemFileSystem.metadataOrNull(file)?.takeIf {
        it.isRegularFile
    }?.size ?: return null
    return {
        // With its length, so the server can tell a whole file from one cut off
        setBody(object : OutgoingContent.ReadChannelContent() {
            override val contentLength = size

            override fun readFrom() = ByteReadChannel(SystemFileSystem.source(file).buffered())
        })
    }
}

internal actual suspend fun playlistFiles(root: String): List<String> = withContext(Dispatchers.IO) {
    filesIn(root).filter {
        it.substringAfterLast('.').lowercase() in PLAYLIST_EXTENSIONS
    }.toList()
}

internal actual suspend fun readTextFile(path: String): String? = withContext(Dispatchers.IO) {
    runCatching {
        SystemFileSystem.source(Path(localFilePath(path))).buffered().use {
            it.readString()
        }
    }.onFailure {
        Logger.w(it) {
            "Couldn't read $path"
        }
    }.getOrNull()
}

internal actual suspend fun emptyFolders(
    root: String,
    delete: Boolean,
): Int = withContext(Dispatchers.IO) {
    var count = 0

    // Whether [folder] is empty, or was once its empty folders are gone
    fun isEmptied(folder: Path): Boolean {
        // All of them are looked at, also after one that isn't empty
        val isEmpty = SystemFileSystem.list(folder).map {
            !it.name.startsWith('.') &&
                    SystemFileSystem.metadataOrNull(it)?.isDirectory == true &&
                    isEmptied(it)
        }.all {
            it
        }
        if (!isEmpty || folder == Path(localFilePath(root))) {
            return false
        }
        val isGone = !delete || runCatching {
            SystemFileSystem.delete(folder)
        }.isSuccess
        if (isGone) {
            count++
        }
        return isGone
    }

    isEmptied(Path(localFilePath(root)))
    count
}
