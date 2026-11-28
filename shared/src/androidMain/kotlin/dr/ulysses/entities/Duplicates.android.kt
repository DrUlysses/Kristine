package dr.ulysses.entities

import android.content.Context
import android.content.Intent
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import org.koin.java.KoinJavaComponent.inject
import org.koin.mp.KoinPlatform

// A plain file delete: Android 11+ refuses it for files another app created until the user allows all files access
actual suspend fun deleteSongFile(path: String): Boolean = withContext(Dispatchers.IO) {
    val file = localFilePath(path)
    val deleted = runCatching { SystemFileSystem.delete(Path(file)) }.isSuccess
    if (deleted) {
        // Otherwise MediaStore keeps listing the file, and the next scan brings the entry back
        val context: Context by inject(Context::class.java)
        MediaScannerConnection.scanFile(
            context,
            arrayOf(file),
            null,
            null
        )
    }
    deleted
}

actual fun needsAllFilesAccess(): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && !Environment.isExternalStorageManager()

actual fun requestAllFilesAccess() {
    // Before Android 11 the storage permission already allows it
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
        return
    }
    val context = KoinPlatform.getKoin().get<Context>()
    val intent = Intent().apply {
        action = Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION
        data = "package:${context.packageName}".toUri()
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    context.startActivity(intent)
}
