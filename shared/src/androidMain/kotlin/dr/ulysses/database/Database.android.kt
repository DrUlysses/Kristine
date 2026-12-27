package dr.ulysses.database

import android.annotation.SuppressLint
import android.content.Context
import android.database.CursorWindow
import android.os.Build
import androidx.sqlite.db.SupportSQLiteDatabase
import app.cash.sqldelight.async.coroutines.synchronous
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import dr.ulysses.Logger

internal actual val hasOneConnection = false

actual class DriverFactory(private val context: Context) {
    actual suspend fun createDriver(name: String): SqlDriver {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            widenCursorWindows()
        }
        val schema = Database.Schema.synchronous()
        return AndroidSqliteDriver(
            schema = schema,
            context = context,
            name = name,
            callback = object : AndroidSqliteDriver.Callback(schema) {
                override fun onConfigure(db: SupportSQLiteDatabase) {
                    db.setForeignKeyConstraintsEnabled(true)
                }
            },
            // From Android 9; older ones: [widenCursorWindows]
            windowSizeBytes = WINDOW_SIZE.toLong(),
        )
    }

    /**
     * Until Android 8.1, every window has the size of this field, which no public call changes.
     */
    @SuppressLint("DiscouragedPrivateApi", "SoonBlockedPrivateApi") // only on versions that don't restrict it
    private fun widenCursorWindows() {
        runCatching {
            CursorWindow::class.java.getDeclaredField("sCursorWindowSize").apply {
                isAccessible = true
            }.setInt(null, WINDOW_SIZE)
        }.onFailure {
            Logger.w(it) {
                "Songs with a cover over 2 MB can't be read on this device"
            }
        }
    }
}

// A row must fit in here: with the usual 2 MB, songs with a larger cover can't be read
private const val WINDOW_SIZE = 32 * 1024 * 1024
