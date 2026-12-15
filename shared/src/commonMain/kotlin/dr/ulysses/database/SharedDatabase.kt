package dr.ulysses.database

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class SharedDatabase(
    private val driverFactory: DriverFactory,
) {
    private val mutex = Mutex()
    private var database: Database? = null

    // Off the caller's thread: the Android driver blocks, and covers query from the UI thread while a list scrolls
    suspend operator fun <R> invoke(block: suspend (Database) -> R): R = withContext(Dispatchers.Default) {
        val db = mutex.withLock {
            database ?: Database(driverFactory.createDriver("kristine.db")).also {
                database = it
            }
        }
        block(db)
    }
}
