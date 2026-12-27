package dr.ulysses.entities

import kotlinx.coroutines.suspendCancellableCoroutine
import org.w3c.dom.MessageEvent
import org.w3c.dom.Worker
import org.w3c.files.Blob
import org.w3c.files.File
import kotlin.coroutines.resume

/**
 * What only decoding a song tells, off the page's thread: see webApp's sound.worker.mjs.
 */
internal enum class SoundAction {
    /**
     * The length in seconds, the raw print and the one for AcoustID.
     */
    Fingerprint,

    /**
     * The beats, accents, energies and sections.
     */
    Rhythm,

    /**
     * The whole song as a WAV [Blob], for a format no browser plays.
     */
    Wav,
}

/**
 * The result of [action] on [file]; null when it can't be decoded.
 */
internal suspend fun soundOf(
    file: File,
    action: SoundAction,
): JsAny? = suspendCancellableCoroutine { waiting ->
    // One per song: its memory, which grows with the song, goes with it
    val worker = soundWorker()
    fun finish(result: JsAny?) {
        worker.terminate()
        if (waiting.isActive) {
            waiting.resume(result)
        }
    }
    waiting.invokeOnCancellation {
        worker.terminate()
    }
    worker.onmessage = {
        finish(resultOf(it))
    }
    worker.onerror = {
        finish(null)
    }
    worker.postMessage(
        request(
            action = action.name.lowercase(),
            file = file
        )
    )
}

/**
 * As [soundOf], the lists of numbers and texts it consists of; null also when the file can't be read.
 */
internal suspend fun soundListsOf(
    path: String,
    action: SoundAction,
): List<JsAny>? = MusicFolder.file(path)?.let {
    soundOf(
        file = it,
        action = action
    )
}?.unsafeCast<JsArray<JsAny>>()?.toList()?.ifEmpty {
    null
}

private fun soundWorker(): Worker =
    js("""new Worker(new URL("./sound.worker.mjs", import.meta.url), { type: "module" })""")

private fun request(
    action: String,
    file: File,
): JsAny = js("({ action, file })")

private fun resultOf(message: MessageEvent): JsAny? = js(
    """{
    if (message.data.error) console.warn("Couldn't decode a song", message.data.error);
    return message.data.result ?? null;
}"""
)
