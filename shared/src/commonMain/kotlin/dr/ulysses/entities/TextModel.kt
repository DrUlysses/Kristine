package dr.ulysses.entities

import kotlinx.coroutines.flow.StateFlow

/**
 * EmbeddingGemma 2 (Apache 2.0), an optional download that reads a playlist request on the device itself: it turns a
 * text into a vector, and texts that mean the same have vectors close to each other. Runs on the JVM and Android; only
 * Android offers it.
 */
expect object TextModel {
    val state: StateFlow<TextModelState>

    /**
     * Downloads the model in the background, going on where an interrupted download stopped.
     */
    fun download()

    /**
     * Stops the download and keeps what is there.
     */
    fun cancelDownload()

    /**
     * Deletes the model, also a partly downloaded one.
     */
    suspend fun remove()

    /**
     * The vector of each of [texts], each of length 1; null when the model isn't installed or can't run. The model's
     * memory is given back afterwards.
     */
    suspend fun embed(texts: List<String>): List<FloatArray>?
}

/**
 * @param progress The downloaded part from 0 to 1; null when no download runs
 * @param hasFailed The last download stopped with an error
 */
data class TextModelState(
    val isInstalled: Boolean = false,
    val progress: Float? = null,
    val hasFailed: Boolean = false,
)

/**
 * The size of the download, for the user.
 */
const val TEXT_MODEL_SIZE = "180 MB"
