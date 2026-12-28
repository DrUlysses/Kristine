package dr.ulysses.entities

import dr.ulysses.fingerprint.isSamePicture
import dr.ulysses.fingerprint.opusArtwork
import io.ktor.client.request.*
import io.ktor.http.content.*
import io.ktor.util.cio.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jaudiotagger.audio.AudioFileIO
import java.io.File

// Desktop stores file:/// URIs, Android plain paths
internal actual fun localFilePath(path: String): String = path.removePrefix("file:///")

/**
 * Runs [edit] on [file], or on a copy of it where the tag library can't rewrite the file itself, and keeps the
 * result in [file].
 */
internal expect fun editSongFile(
    file: File,
    edit: (File) -> Unit,
)

actual suspend fun songFileBody(path: String): (HttpRequestBuilder.() -> Unit)? = File(localFilePath(path)).takeIf {
    it.isFile && it.canRead()
}?.let { file ->
    {
        // With its length, so the server can tell a whole file from one cut off
        setBody(object : OutgoingContent.ReadChannelContent() {
            override val contentLength = file.length()

            override fun readFrom() = file.readChannel()
        })
    }
}

actual fun isSamePicture(
    picture: ByteArray,
    other: ByteArray?,
): Boolean = other != null && isSamePicture(
    a = picture,
    b = other
)

actual suspend fun coverInFile(path: String): ByteArray? = withContext(Dispatchers.IO) {
    runCatching {
        val file = File(localFilePath(path))
        if (opusTagsOf(file) != null) {
            opusArtwork(file.path)
        } else {
            AudioFileIO.read(file).tag?.firstArtwork?.binaryData
        }
    }.getOrNull()
}
