package dr.ulysses.entities

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import dr.ulysses.Logger
import io.ktor.client.*
import io.ktor.client.plugins.*
import io.ktor.client.request.*
import io.ktor.client.statement.*
import io.ktor.http.*
import io.ktor.utils.io.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import java.nio.FloatBuffer
import java.nio.LongBuffer
import kotlin.math.sqrt
import kotlin.time.Duration.Companion.seconds

/**
 * Where the model is kept: not in a backup, which it would fill.
 */
internal expect fun modelDirectory(): String

private class ModelFile(
    val name: String,
    val url: String,
    val size: Long,
)

private const val MODEL = "model_q4.onnx"
private const val TOKENIZER = "tokenizer.model"
private const val ONNX_URL =
    "https://huggingface.co/onnx-community/embeddinggemma-2-ONNX/resolve/daa72c51243991dfcaf9f9137d2c573d8f7790c0"
private const val GOOGLE_URL =
    "https://huggingface.co/google/embeddinggemma-2/resolve/f9972ac22e696a105c482202646979e33e4b5a1e"

// Fixed versions, so the sizes stay right; the model looks for its data under exactly this name
private val FILES = listOf(
    ModelFile(
        name = MODEL,
        url = "$ONNX_URL/onnx/model_q4.onnx",
        size = 490_742
    ),
    ModelFile(
        name = "model_q4.onnx_data",
        url = "$ONNX_URL/onnx/model_q4.onnx_data",
        size = 174_028_800
    ),
    ModelFile(
        name = TOKENIZER,
        url = "$GOOGLE_URL/tokenizer.model",
        size = 4_689_013
    ),
)
private val TOTAL_SIZE = FILES.sumOf {
    it.size
}
private val MEDIA_INPUTS = listOf("image_features", "video_features", "audio_features")
private const val MEDIA_SIZE = 512L
private const val BUFFER_SIZE = 64 * 1024
private const val BATCH = 8

actual object TextModel {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client = HttpClient {
        install(HttpTimeout) {
            connectTimeoutMillis = 15.seconds.inWholeMilliseconds
            // A stalled download, not a slow one
            socketTimeoutMillis = 30.seconds.inWholeMilliseconds
        }
    }

    // The files aren't removed while the model reads them, nor read by two requests at once
    internal val lock = Mutex()
    private var job: Job? = null
    private val mutableState = MutableStateFlow(
        TextModelState(
            isInstalled = FILES.all {
                sizeOf(file(it.name)) == it.size
            }
        )
    )
    actual val state: StateFlow<TextModelState> = mutableState.asStateFlow()

    actual fun download() {
        if (state.value.isInstalled || job?.isActive == true) {
            return
        }
        mutableState.value = TextModelState(
            progress = 0f
        )
        job = scope.launch {
            runCatching {
                lock.withLock {
                    SystemFileSystem.createDirectories(directory())
                    FILES.forEachIndexed { index, file ->
                        fetch(
                            file = file,
                            before = FILES.take(index).sumOf {
                                it.size
                            }
                        )
                    }
                }
            }.onFailure {
                currentCoroutineContext().ensureActive()
                Logger.w(it) {
                    "Downloading the text model stopped"
                }
            }.let {
                mutableState.value = TextModelState(
                    isInstalled = it.isSuccess,
                    hasFailed = it.isFailure
                )
            }
        }
    }

    actual fun cancelDownload() {
        scope.launch {
            job?.cancelAndJoin()
            mutableState.update {
                it.copy(
                    progress = null
                )
            }
        }
    }

    actual suspend fun remove() = withContext(Dispatchers.IO) {
        job?.cancelAndJoin()
        lock.withLock {
            FILES.forEach {
                SystemFileSystem.delete(
                    path = file(it.name),
                    mustExist = false
                )
                SystemFileSystem.delete(
                    path = part(it),
                    mustExist = false
                )
            }
            mutableState.value = TextModelState()
        }
    }

    /**
     * Downloads [file] under a temporary name, from where an earlier try stopped, and renames it once it is complete.
     *
     * @param before The size of the files before it, for the progress
     */
    private suspend fun fetch(
        file: ModelFile,
        before: Long,
    ) {
        if (sizeOf(file(file.name)) == file.size) {
            return
        }
        val part = part(file)
        val done = sizeOf(part)
        if (done != file.size) {
            client.prepareGet(file.url) {
                if (done > 0) {
                    header(
                        key = HttpHeaders.Range,
                        value = "bytes=$done-"
                    )
                }
            }.execute { response ->
                check(response.status.isSuccess()) {
                    "${file.url}: ${response.status}"
                }
                val isRest = response.status == HttpStatusCode.PartialContent
                var written = if (isRest) {
                    done
                } else {
                    0
                }
                SystemFileSystem.sink(
                    path = part,
                    append = isRest
                ).buffered().use { sink ->
                    val channel = response.bodyAsChannel()
                    val buffer = ByteArray(BUFFER_SIZE)
                    while (true) {
                        val count = channel.readAvailable(buffer)
                        if (count < 0) {
                            break
                        }
                        sink.write(
                            source = buffer,
                            startIndex = 0,
                            endIndex = count
                        )
                        written += count
                        currentCoroutineContext().ensureActive()
                        mutableState.value = TextModelState(
                            progress = (before + written).toFloat() / TOTAL_SIZE
                        )
                    }
                }
            }
        }
        if (sizeOf(part) != file.size) {
            val size = sizeOf(part)
            // Too much can't be completed; a network's sign-in page can also answer instead of the file
            if (size > file.size) {
                SystemFileSystem.delete(part)
            }
            error("${file.name} has $size bytes instead of ${file.size}")
        }
        SystemFileSystem.atomicMove(
            source = part,
            destination = file(file.name)
        )
    }

    actual suspend fun embed(texts: List<String>): List<FloatArray>? = withContext(Dispatchers.Default) {
        lock.withLock {
            if (!state.value.isInstalled) {
                return@withLock null
            }
            runCatching {
                val tokenizer = SystemFileSystem.source(file(TOKENIZER)).buffered().use(::GemmaTokenizer)
                openModel(file(MODEL)).use { session ->
                    // Several at once take less than half the time
                    texts.chunked(BATCH).flatMap {
                        ensureActive()
                        vectors(
                            session = session,
                            texts = it.map(tokenizer::encode)
                        )
                    }
                }
            }.onFailure {
                currentCoroutineContext().ensureActive()
                Logger.e(it) {
                    "The text model can't run on this device"
                }
            }.getOrNull().also {
                returnFreedMemory()
            }
        }
    }

    private fun vectors(
        session: OrtSession,
        texts: List<LongArray>,
    ): List<FloatArray> {
        val environment = OrtEnvironment.getEnvironment()
        val length = texts.maxOf {
            it.size
        }
        val shape = longArrayOf(texts.size.toLong(), length.toLong())
        // Shorter texts are filled up, and the mask leaves that part out
        val ids = LongBuffer.allocate(texts.size * length)
        val mask = LongBuffer.allocate(texts.size * length)
        texts.forEachIndexed { row, text ->
            text.forEachIndexed { index, id ->
                ids.put(row * length + index, id)
                mask.put(row * length + index, 1)
            }
        }
        val inputs = mapOf(
            "input_ids" to OnnxTensor.createTensor(environment, ids, shape),
            "attention_mask" to OnnxTensor.createTensor(environment, mask, shape),
        ) + MEDIA_INPUTS.associateWith {
            // No pictures, video or sound
            OnnxTensor.createTensor(environment, FloatBuffer.allocate(0), longArrayOf(0, MEDIA_SIZE))
        }
        val vectors = try {
            session.run(inputs).use {
                @Suppress("UNCHECKED_CAST")
                it.get("sentence_embedding").get().value as Array<FloatArray>
            }
        } finally {
            inputs.values.forEach(OnnxTensor::close)
        }
        return vectors.map { vector ->
            val norm = sqrt(
                vector.sumOf {
                    (it * it).toDouble()
                }
            ).toFloat()
            FloatArray(vector.size) {
                vector[it] / norm
            }
        }
    }

    private fun directory() = Path(modelDirectory(), "text-model")

    private fun file(name: String) = Path(directory(), name)

    private fun part(file: ModelFile) = file("${file.name}.part")

    private fun sizeOf(path: Path): Long = SystemFileSystem.metadataOrNull(path)?.size ?: 0
}
