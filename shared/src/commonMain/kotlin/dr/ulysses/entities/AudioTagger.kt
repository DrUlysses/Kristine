package dr.ulysses.entities

import kotlinx.coroutines.flow.StateFlow

/**
 * The audio tagger's model files in Kristine's data folder. A server gets them put there by hand, its clients copy
 * them from it.
 */
internal val TAGGER_FILES = listOf(
    "kristine-tagger-1.onnx",
    "kristine-tagger-1.labels.json",
)

/**
 * Tags songs from their sound with Kristine's small audio model (on the JVM and Android; never in the browser).
 */
expect object AudioTagger {
    /**
     * Whether the model files are on this device.
     */
    val installed: StateFlow<Boolean>

    /**
     * Copies the model files from the connected Kristine server; false when not connected, the server has none, or
     * this platform can't run the model.
     */
    suspend fun install(): Boolean

    /**
     * The tag words for the song at [path] from its sound; null when it can't be decoded or the model can't run.
     */
    suspend fun words(path: String): List<String>?

    /**
     * Unloads the model, which gives its memory back; the next [words] loads it again.
     */
    suspend fun close()
}
