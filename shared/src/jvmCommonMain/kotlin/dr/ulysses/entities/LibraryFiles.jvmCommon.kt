package dr.ulysses.entities

import dr.ulysses.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import java.io.File

// shortcut: java.io.File, as kotlinx-io has no recursive walk

internal actual suspend fun playlistFiles(root: String): List<String> = withContext(Dispatchers.IO) {
    File(localFilePath(root)).walkTopDown().filter {
        it.isFile && it.extension.lowercase() in PLAYLIST_EXTENSIONS
    }.map {
        it.absolutePath
    }.toList()
}

internal actual suspend fun readTextFile(path: String): String? = withContext(Dispatchers.IO) {
    runCatching {
        File(path).readText()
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
    val top = File(localFilePath(root))
    // Bottom up, so a folder whose folders were all empty is empty by the time it's visited
    val removed = HashSet<File>()
    top.walkBottomUp().filter {
        it.isDirectory && it != top
    }.count { folder ->
        val isEmpty = folder.listFiles()?.all {
            it in removed
        } == true
        when {
            !isEmpty -> false
            !delete -> removed.add(folder)
            // On Android a folder of another app may refuse; it then stays, and so do the folders around it
            folder.delete() -> removed.add(folder)
            else -> false
        }
    }
}

private val PLAYLIST_EXTENSIONS = setOf(
    "m3u",
    "m3u8"
)

/** Folders a move left empty, up to [root] itself, which stays. */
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
