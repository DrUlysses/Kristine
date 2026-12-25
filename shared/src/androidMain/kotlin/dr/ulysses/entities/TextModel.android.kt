package dr.ulysses.entities

import android.content.Context
import org.koin.java.KoinJavaComponent.inject

internal actual fun modelDirectory(): String {
    val context: Context by inject(Context::class.java)
    return context.noBackupFilesDir.path
}
