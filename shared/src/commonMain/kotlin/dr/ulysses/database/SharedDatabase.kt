package dr.ulysses.database

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext

class SharedDatabase(
    private val driverFactory: DriverFactory,
) {
    private val mutex = Mutex()
    private val turns = Mutex()
    private var database: Database? = null

    // Off the caller's thread: the Android driver blocks, and covers query from the UI thread while a list scrolls
    suspend operator fun <R> invoke(block: suspend (Database) -> R): R = withContext(Dispatchers.Default) {
        val db = mutex.withLock {
            database ?: Database(driverFactory.createDriver("kristine.db")).also {
                database = it
            }
        }
        if (!hasOneConnection || currentCoroutineContext()[Turn] != null) {
            block(db)
        } else {
            turns.withLock {
                withContext(Turn) {
                    block(db)
                }
            }
        }
    }
}

/**
 * All queries share one connection, so two transactions at a time would become one: each block waits for its turn.
 */
internal expect val hasOneConnection: Boolean

/**
 * Marks a coroutine whose block has its turn, so blocks inside it don't wait for it.
 */
private object Turn : CoroutineContext.Element, CoroutineContext.Key<Turn> {
    override val key = this
}
