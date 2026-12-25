package dr.ulysses.entities

import dr.ulysses.Logger
import kotlinx.coroutines.await
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.w3c.files.File
import kotlin.js.Promise

actual suspend fun localLyrics(path: String): String? = readTextFile(lrcPath(path))
    ?: MusicFolder.read(path) {
        tagOf(it, "lyrics")?.ifBlank {
            null
        }
    }

// Only where the user has allowed changes already: showing lyrics is no reason to ask
actual suspend fun saveLyricsFile(
    path: String,
    lyrics: String,
) {
    if (!MusicFolder.mayChange() || path !in MusicFolder) {
        return
    }
    runCatching {
        MusicFolder.write(
            path = lrcPath(path),
            content = lyrics.toJsString()
        )
    }.onFailure {
        currentCoroutineContext().ensureActive()
        Logger.w(it) {
            "Couldn't keep the lyrics of $path"
        }
    }
}

private fun lrcPath(path: String) = "${path.substringBeforeLast('.')}.lrc"

internal actual suspend fun readTextFile(path: String): String? = MusicFolder.file(path)?.let {
    textOf(it).await<JsString>().toString()
}

private fun textOf(file: File): Promise<JsString> = js("file.text()")
