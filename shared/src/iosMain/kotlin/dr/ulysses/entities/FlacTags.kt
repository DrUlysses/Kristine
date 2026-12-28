package dr.ulysses.entities

import kotlinx.io.*
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem

private const val COMMENTS = 4
private const val PICTURE = 6

/**
 * The texts in the FLAC file [file] by their name in capitals, like "TITLE"; Apple's tag reader doesn't know them.
 */
internal fun flacTexts(file: String): Map<String, String> = flacBlock(
    file = file,
    type = COMMENTS
) {
    // The program that wrote it
    skip(readIntLe().toLong())
    val texts = buildList {
        repeat(readIntLe()) {
            add(readString(readIntLe().toLong()))
        }
    }
    // Of several artists the first one counts
    texts.asReversed().associate {
        it.substringBefore('=').uppercase() to it.substringAfter('=')
    }.filterValues {
        it.isNotBlank()
    }
}.orEmpty()

/**
 * The first picture in the FLAC file [file].
 */
internal fun flacCover(file: String): ByteArray? = flacBlock(
    file = file,
    type = PICTURE
) {
    // What it shows
    skip(4)
    // Its type and description
    repeat(2) {
        skip(readInt().toLong())
    }
    // Its size and colors
    skip(16)
    readByteArray(readInt())
}

/**
 * What [read] makes of the first block of [type]; null without one, or when the file is broken.
 */
private fun <T> flacBlock(
    file: String,
    type: Int,
    read: Buffer.() -> T,
): T? = runCatching {
    SystemFileSystem.source(Path(file)).buffered().use { source ->
        if (source.readString(4) != "fLaC") {
            return null
        }
        do {
            // One bit for the last block, seven for the type, the rest for the size
            val header = source.readInt()
            val size = (header and 0xFFFFFF).toLong()
            if (header ushr 24 and 0x7F == type) {
                val block = Buffer()
                source.readTo(
                    sink = block,
                    byteCount = size
                )
                return block.read()
            }
            source.skip(size)
        } while (header >= 0)
        null
    }
}.getOrNull()
