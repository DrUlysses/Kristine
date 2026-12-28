package dr.ulysses.api.external

import dr.ulysses.entities.Rhythm
import dr.ulysses.entities.SoundAction
import dr.ulysses.entities.soundListsOf
import org.khronos.webgl.Int32Array
import org.khronos.webgl.toIntArray

actual suspend fun audioFingerprint(path: String): AudioFingerprint? = soundListsOf(
    path = path,
    action = SoundAction.Fingerprint
)?.let { [seconds, _, compressed] ->
    AudioFingerprint(
        durationSeconds = ints(seconds).first(),
        fingerprint = compressed.toString()
    )
}

actual suspend fun rawFingerprint(path: String): IntArray? = soundListsOf(
    path = path,
    action = SoundAction.Fingerprint
)?.let { [_, raw] ->
    ints(raw)
}

actual suspend fun rhythm(path: String): Rhythm? = soundListsOf(
    path = path,
    action = SoundAction.Rhythm
)?.map {
    ints(it).toList()
}?.let { [beats, accents, energies, sections] ->
    Rhythm(
        beats = beats,
        accents = accents,
        energies = energies,
        sections = sections
    )
}

// Its neural network runs only in the apps
actual suspend fun betterRhythm(path: String): Rhythm? = null

private fun ints(list: JsAny): IntArray = list.unsafeCast<Int32Array>().toIntArray()
