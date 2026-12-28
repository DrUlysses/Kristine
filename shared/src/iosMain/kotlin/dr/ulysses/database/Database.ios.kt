package dr.ulysses.database

import app.cash.sqldelight.async.coroutines.synchronous
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.native.NativeSqliteDriver
import co.touchlab.sqliter.DatabaseConfiguration

internal actual val hasOneConnection = false

actual class DriverFactory {
    // In the app's Library folder, which the Files app doesn't show
    actual suspend fun createDriver(name: String): SqlDriver = NativeSqliteDriver(
        schema = Database.Schema.synchronous(),
        name = name,
        onConfiguration = {
            it.copy(
                extendedConfig = DatabaseConfiguration.Extended(
                    foreignKeyConstraints = true
                )
            )
        }
    )
}
