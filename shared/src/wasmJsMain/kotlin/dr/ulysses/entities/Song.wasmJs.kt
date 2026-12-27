package dr.ulysses.entities

import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import org.jetbrains.skia.Image
import kotlin.math.abs
import kotlin.math.roundToInt

actual suspend fun refreshSongs(): List<Song> {
    MusicFolder.scan()
    return SongRepository.ownSongs()
}

actual fun fileExists(path: String): Boolean = path in MusicFolder

actual suspend fun getDurationFromMetadata(path: String): Int? = MusicFolder.read(path) {
    durationOf(it).roundToInt()
}

actual suspend fun artworkFromFile(path: String): ByteArray? = coverInFile(path)

actual suspend fun coverInFile(path: String): ByteArray? = MusicFolder.read(path) {
    coverOf(it)?.toBytes()
}

// The same comparison as in pictures.rs, with Skia as decoder
actual fun isSamePicture(
    picture: ByteArray,
    other: ByteArray?,
): Boolean {
    if (other == null || picture.contentEquals(other)) {
        return other != null
    }
    val [a, b] = listOf(picture, other).map {
        runCatching {
            Image.makeFromEncoded(it).toComposeImageBitmap().toPixelMap()
        }.getOrElse {
            return false
        }
    }
    if (a.width != b.width || a.height != b.height) {
        return false
    }
    val difference = a.buffer.indices.sumOf { i ->
        COLOR_SHIFTS.sumOf {
            abs((a.buffer[i] shr it and 0xff) - (b.buffer[i] shr it and 0xff)).toLong()
        }
    }
    return difference <= MAX_MEAN_DIFFERENCE * a.buffer.size * COLOR_SHIFTS.size
}

private val COLOR_SHIFTS = listOf(0, 8, 16)
private const val MAX_MEAN_DIFFERENCE = 5L
