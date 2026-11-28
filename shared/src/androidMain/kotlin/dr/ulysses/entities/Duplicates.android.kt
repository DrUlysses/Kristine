package dr.ulysses.entities

import android.media.MediaScannerConnection
import dr.ulysses.Logger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

actual suspend fun deleteSongFile(path: String): Boolean = withContext(Dispatchers.IO) {
    val file = localFilePath(path)
    // Gone already, e.g. moved by a sort while the library kept its old path: its entry can go
    if (!SystemFileSystem.exists(Path(file))) {
        return@withContext true
    }
    runCatching {
        // Another app's file only through MediaStore, which removes its entry too
        val item = othersMediaItem(path)
        if (item != null) {
            check(context().contentResolver.delete(item.uri, null, null) > 0) {
                "MediaStore deleted nothing"
            }
        } else {
            SystemFileSystem.delete(Path(file))
            // Otherwise MediaStore keeps listing the file, and the next scan brings the entry back
            MediaScannerConnection.scanFile(
                context(),
                arrayOf(file),
                null,
                null
            )
        }
    }.onFailure {
        Logger.w(it) {
            "Couldn't delete $file"
        }
    }.isSuccess
}
