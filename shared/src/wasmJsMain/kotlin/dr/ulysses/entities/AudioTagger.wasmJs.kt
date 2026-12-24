package dr.ulysses.entities

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * The browser can't run the model; connected, the server tags.
 */
actual object AudioTagger {
    actual val installed: StateFlow<Boolean> = MutableStateFlow(false)

    actual suspend fun install(): Boolean = false

    actual suspend fun words(path: String): List<String>? = null

    actual suspend fun close() = Unit
}
