package dr.ulysses.entities

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/**
 * Not on iOS yet: ONNX Runtime needs its own iOS library in the build.
 */
actual object TextModel {
    actual val state: StateFlow<TextModelState> = MutableStateFlow(TextModelState())

    actual fun download() = Unit

    actual fun cancelDownload() = Unit

    actual suspend fun remove() = Unit

    actual suspend fun embed(texts: List<String>): List<FloatArray>? = null
}
