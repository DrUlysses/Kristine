package dr.ulysses.entities

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

actual suspend fun deleteSongFile(path: String): Boolean = withContext(Dispatchers.IO) {
    runCatching {
        SystemFileSystem.delete(Path(localFilePath(path)))
    }.isSuccess
}

// The app owns its folder
actual suspend fun allowChanges(
    paths: List<String>,
    again: Boolean,
) = Unit

// The app's folder has no links from one file to another
internal actual fun isSameFile(
    a: String,
    b: String,
): Boolean = localFilePath(a) == localFilePath(b)
