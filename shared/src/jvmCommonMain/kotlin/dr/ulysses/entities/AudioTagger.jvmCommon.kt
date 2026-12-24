package dr.ulysses.entities

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import dr.ulysses.Logger
import dr.ulysses.fingerprint.samples16k
import dr.ulysses.network.NetworkManager
import dr.ulysses.network.appDataDirectory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readString
import kotlinx.serialization.json.Json
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * Gives freed native memory back to the system where the C library would keep it.
 */
internal expect fun returnFreedMemory()

actual object AudioTagger {
    private val installedState = MutableStateFlow(
        TAGGER_FILES.all {
            SystemFileSystem.exists(file(it))
        }
    )
    actual val installed: StateFlow<Boolean> = installedState.asStateFlow()

    // One song at a time: the session isn't shared, and the phone keeps its memory
    private val lock = Mutex()
    private var model: Model? = null
    private var broken = false

    private class Model(
        val session: OrtSession,
        val labels: List<String>,
    )

    actual suspend fun install(): Boolean = withContext(Dispatchers.IO) {
        runCatching {
            TAGGER_FILES.forEach { name ->
                if (!SystemFileSystem.exists(file(name))) {
                    download(name)
                }
            }
            installedState.value = true
        }.onFailure {
            currentCoroutineContext().ensureActive()
            Logger.e(it) {
                "Installing the audio tagger failed"
            }
        }.isSuccess
    }

    /**
     * Copies [name] from the connected server; written to a temporary name first, so an interrupted download is never
     * taken for the model.
     */
    private suspend fun download(name: String) {
        val bytes = checkNotNull(NetworkManager.remoteTaggerFile(name)) {
            "No $name on a connected Kristine server"
        }
        val part = Path("${file(name)}.part")
        SystemFileSystem.sink(part).buffered().use {
            it.write(bytes)
        }
        SystemFileSystem.atomicMove(
            source = part,
            destination = file(name)
        )
    }

    actual suspend fun words(path: String): List<String>? = withContext(Dispatchers.Default) {
        lock.withLock {
            val model = model() ?: return@withLock null
            val bytes = samples16k(
                path = localFilePath(path),
                maxSeconds = MAX_SECONDS.toUInt()
            ) ?: return@withLock null
            val samples = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
            tagWords(
                probabilities = probabilities(
                    session = model.session,
                    samples = samples,
                    size = model.labels.size
                ),
                labels = model.labels
            )
        }
    }

    actual suspend fun close() = lock.withLock {
        model?.session?.close()
        model = null
        returnFreedMemory()
    }

    /**
     * The mean of the model's tag probabilities over all 8 s windows of [samples]; a last part of at least 4 s is
     * padded with silence, and a shorter song is one padded window.
     */
    private fun probabilities(
        session: OrtSession,
        samples: FloatBuffer,
        size: Int,
    ): FloatArray {
        val total = samples.remaining()
        val windows = maxOf(1, (total + WINDOW / 2) / WINDOW)
        val sum = FloatArray(size)
        val environment = OrtEnvironment.getEnvironment()
        for (first in 0 until windows step BATCH) {
            val count = minOf(BATCH, windows - first)
            val input = FloatArray(count * WINDOW)
            val start = first * WINDOW
            val length = minOf(input.size, total - start)
            samples.position(start)
            samples.get(input, 0, length)
            OnnxTensor.createTensor(
                environment,
                FloatBuffer.wrap(input),
                longArrayOf(count.toLong(), WINDOW.toLong()),
            ).use { tensor ->
                session.run(mapOf("audio" to tensor)).use { result ->
                    @Suppress("UNCHECKED_CAST")
                    val tags = result.get("tags").get().value as Array<FloatArray>
                    tags.forEach { window ->
                        window.forEachIndexed { index, value ->
                            sum[index] += value
                        }
                    }
                }
            }
        }
        return FloatArray(size) {
            sum[it] / windows
        }
    }

    /**
     * The loaded model; null when it isn't installed or can't run here (ONNX Runtime missing its native library or
     * this CPU), logged once.
     */
    private fun model(): Model? {
        model?.let {
            return it
        }
        if (broken || !installedState.value) {
            return null
        }
        return runCatching {
            val options = OrtSession.SessionOptions().apply {
                // Few threads that sleep when idle: busy-spinning ONNX threads on every core can overheat a PC
                setIntraOpNumThreads(2)
                setInterOpNumThreads(1)
                addConfigEntry("session.intra_op.allow_spinning", "0")
                addConfigEntry("session.inter_op.allow_spinning", "0")
            }
            val labels = SystemFileSystem.source(file(TAGGER_FILES[1])).buffered().use {
                Json.decodeFromString<List<String>>(it.readString())
            }
            Model(
                session = options.use {
                    OrtEnvironment.getEnvironment().createSession(file(TAGGER_FILES[0]).toString(), it)
                },
                labels = labels
            )
        }.onFailure {
            broken = true
            Logger.e(it) {
                "The audio tagger can't run on this device"
            }
        }.getOrNull()?.also {
            model = it
        }
    }

    private fun file(name: String) = Path(appDataDirectory(), name)

    private const val WINDOW = 8 * 16000

    // Windows per model run: few enough to keep the phone's memory small
    private const val BATCH = 2

    // Longer files (mixes) are tagged by their first 10 minutes
    private const val MAX_SECONDS = 600
}
