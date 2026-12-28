package dr.ulysses.api.external

import dr.ulysses.Logger
import dr.ulysses.entities.*
import dr.ulysses.fingerprint.stopBetterRhythm
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.io.buffered
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import kotlinx.io.readString
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource
import dr.ulysses.fingerprint.betterRhythm as rustBetterRhythm

// After that a song is nearly over
private val LIMIT = 2.minutes

// It takes about 200 MB; with less than this free, a phone soon closes other apps
private const val FREE_MEGABYTES = 1000

private val turn = Mutex()
private var calls = 0u
private var isTooSlow = false

/**
 * One song at a time, and never next to the audio tagger or the text model: together they would fill a phone's memory.
 */
actual suspend fun betterRhythm(path: String): Rhythm? = turn.withLock {
    // Tagging a library takes hours, so this doesn't wait for it
    if (isTooSlow || !Tagger.turn.tryLock()) {
        return null
    }
    try {
        if (!TextModel.lock.tryLock()) {
            return null
        }
        try {
            calculate(path)
        } finally {
            TextModel.lock.unlock()
        }
    } finally {
        Tagger.turn.unlock()
    }
}

private suspend fun calculate(path: String): Rhythm? {
    val free = megabytes(
        file = "/proc/meminfo",
        name = "MemAvailable"
    )
    if (free != null && free < FREE_MEGABYTES) {
        Logger.i {
            "Better beats: only $free MB of memory free"
        }
        return null
    }
    val call = ++calls
    val start = TimeSource.Monotonic.markNow()
    val before = usedMegabytes()
    var most = before
    val rhythm = try {
        withTimeoutOrNull(LIMIT) {
            val watch = launch(Dispatchers.IO) {
                try {
                    while (true) {
                        most = maxOf(most, usedMegabytes())
                        delay(50.milliseconds)
                    }
                } finally {
                    // Rust doesn't notice when the coroutine ends, e.g. as the next song starts
                    orNull {
                        stopBetterRhythm(call)
                    }
                }
            }
            withContext(Dispatchers.IO) {
                orNull {
                    rustBetterRhythm(
                        path = localFilePath(path),
                        call = call
                    )
                }
            }.also {
                watch.cancel()
            }
        }
    } finally {
        // Also when it was stopped
        returnFreedMemory()
    }
    val time = start.elapsedNow()
    isTooSlow = time >= LIMIT
    // The way to measure a phone: adb logcat | grep "Better beats"
    Logger.i {
        val beats = rhythm?.beats
        "Better beats: ${beats?.size ?: "failed, no"} beats, ${
            beats?.lastOrNull()?.div(1000) ?: 0
        } s of song in $time, " +
                "memory $before to $most MB, $free MB were free"
    }
    return rhythm?.let(::rhythmFrom)
}

private fun usedMegabytes() = megabytes(
    file = "/proc/self/status",
    name = "VmRSS"
) ?: 0

/**
 * The value of [name] in one of Linux' and Android's lists of `name: 123 kB`; null on other systems.
 */
private fun megabytes(
    file: String,
    name: String,
): Int? = runCatching {
    SystemFileSystem.source(Path(file)).buffered().use {
        it.readString()
    }.lineSequence().first {
        it.startsWith("$name:")
    }.filter(Char::isDigit).toInt() / 1024
}.getOrNull()
