package dr.ulysses.api.external

import dr.ulysses.Logger
import dr.ulysses.entities.Rhythm
import dr.ulysses.entities.localFilePath
import dr.ulysses.fingerprint.Fingerprint
import dr.ulysses.fingerprint.fingerprint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import dr.ulysses.fingerprint.Rhythm as RustRhythm
import dr.ulysses.fingerprint.rhythm as rustRhythm

actual suspend fun audioFingerprint(path: String): AudioFingerprint? = rustFingerprint(path)?.let {
    AudioFingerprint(
        durationSeconds = it.durationSeconds.toInt(),
        fingerprint = it.compressed
    )
}

actual suspend fun rawFingerprint(path: String): IntArray? = rustFingerprint(path)?.raw?.toIntArray()

/**
 * Decodes the first two minutes of the file; null for unreadable files, and for WMA on Android or without ffmpeg.
 */
private suspend fun rustFingerprint(path: String): Fingerprint? = withContext(Dispatchers.Default) {
    orNull {
        fingerprint(localFilePath(path))
    }
}

actual suspend fun rhythm(path: String): Rhythm? = withContext(Dispatchers.Default) {
    orNull {
        rustRhythm(localFilePath(path))
    }
}?.let(::rhythmFrom)

/**
 * What the Rust library answers; null too when it crashes on a broken file, or isn't in the app, as on 32-bit phones.
 */
internal fun <T> orNull(call: () -> T?): T? = runCatching(call).onFailure {
    Logger.e(it) {
        "The Rust library failed"
    }
}.getOrNull()

internal fun rhythmFrom(rhythm: RustRhythm) = Rhythm(
    beats = rhythm.beats,
    accents = rhythm.accents,
    energies = rhythm.energies,
    sections = rhythm.sections,
    bars = rhythm.bars
)
