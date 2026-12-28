package dr.ulysses.entities

import androidx.compose.ui.graphics.toPixelMap
import org.jetbrains.compose.resources.decodeToImageBitmap
import kotlin.math.abs

/**
 * Whether [picture] and [other] show nearly the same pixels, as [isSamePicture] where Rust can't compare them.
 */
// The same comparison as in pictures.rs, with Compose as decoder
internal fun haveSamePixels(
    picture: ByteArray,
    other: ByteArray?,
): Boolean {
    if (other == null || picture.contentEquals(other)) {
        return other != null
    }
    val [a, b] = listOf(picture, other).map {
        runCatching {
            it.decodeToImageBitmap().toPixelMap()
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
