package dr.ulysses.database

import app.cash.sqldelight.Transacter
import app.cash.sqldelight.async.coroutines.synchronous
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlinx.io.files.Path
import java.io.File

internal actual val hasOneConnection = false

actual class DriverFactory(private val appPath: String) {
    // Passing the schema makes the driver create or migrate the DB by its user_version;
    // sqlite-jdbc applies pragmas given in the URL to every connection. Each thread has its own connection: with
    // WAL, reads don't wait for a long write like a scan, and writes wait for each other instead of failing as busy
    actual suspend fun createDriver(name: String): SqlDriver {
        val path = Path(appPath, name)
        val driver = JdbcSqliteDriver(
            url = "jdbc:sqlite:$path?foreign_keys=true&journal_mode=WAL&busy_timeout=30000",
            schema = Database.Schema.synchronous(),
        )
        // It holds keys and passwords, not for the computer's other users; Windows has it in the user's own folder
        listOf("", "-wal", "-shm").forEach {
            val file = File("$path$it")
            file.setReadable(false, false)
            file.setReadable(true, true)
        }
        return ReservingDriver(driver)
    }
}

/**
 * [driver] whose transactions reserve the database before they read, waiting for their turn. SQLDelight begins them
 * without: once one has read, SQLite can't let it wait for another write and fails it at once as busy.
 */
private class ReservingDriver(
    private val driver: JdbcSqliteDriver,
) : SqlDriver by driver {
    override fun newTransaction(): QueryResult<Transacter.Transaction> {
        val isNested = driver.transaction != null
        val transaction = driver.newTransaction()
        if (!isNested) {
            try {
                listOf("END TRANSACTION", "BEGIN IMMEDIATE TRANSACTION").forEach {
                    driver.execute(
                        identifier = null,
                        sql = it,
                        parameters = 0
                    )
                }
            } catch (e: Exception) {
                // Nothing has begun; else this thread's next queries would count as part of it
                driver.transaction = null
                throw e
            }
        }
        return transaction
    }
}
