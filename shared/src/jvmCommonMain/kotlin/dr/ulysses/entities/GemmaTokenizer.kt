package dr.ulysses.entities

import kotlinx.io.*

/**
 * Splits a text into the pieces a Gemma model reads, as its `tokenizer.model` (SentencePiece's protobuf file) says:
 * starting from single characters, the two neighbors that make the best piece are joined until none do.
 */
internal class GemmaTokenizer(source: Source) {
    private val ids = HashMap<String, Int>()
    private val scores = ArrayList<Float>()

    init {
        while (!source.exhausted()) {
            val key = source.readVarint()
            if (key == PIECE) {
                addPiece(
                    Buffer().apply {
                        write(source.readByteArray(source.readVarint()))
                    }
                )
            } else {
                source.skipField(key)
            }
        }
    }

    private fun addPiece(piece: Source) {
        var text = ""
        var score = 0f
        var type = NORMAL
        while (!piece.exhausted()) {
            when (val key = piece.readVarint()) {
                PIECE_TEXT -> text = piece.readString(piece.readVarint().toLong())
                PIECE_SCORE -> score = piece.readFloatLe()
                PIECE_TYPE -> type = piece.readVarint()
                else -> piece.skipField(key)
            }
        }
        // Control pieces like <eos> must not be made from what the user typed
        if (type == NORMAL || type == BYTE) {
            ids[text] = scores.size
        }
        scores += score
    }

    /**
     * The ids of [text]'s pieces, between the start and the end mark.
     */
    fun encode(text: String): LongArray {
        val pieces = ArrayList<String>()
        text.replace(
            oldChar = ' ',
            newChar = '▁'
        ).codePoints().forEach {
            pieces += String(Character.toChars(it))
        }
        while (true) {
            val best = (0 until pieces.size - 1).filter {
                pieces[it] + pieces[it + 1] in ids
            }.maxByOrNull {
                scores[ids.getValue(pieces[it] + pieces[it + 1])]
            } ?: break
            pieces[best] += pieces.removeAt(best + 1)
        }
        val inner = pieces.flatMap { piece ->
            ids[piece]?.let(::listOf) ?: piece.encodeToByteArray().map {
                // A character without a piece is written as its bytes
                ids.getValue("<0x%02X>".format(it))
            }
        }
        return (listOf(START) + inner + END).map(Int::toLong).toLongArray()
    }

    private fun Source.readVarint(): Int {
        var value = 0L
        var shift = 0
        while (true) {
            val byte = readByte().toInt()
            value = value or ((byte and 0x7F).toLong() shl shift)
            if (byte >= 0) {
                return value.toInt()
            }
            shift += 7
        }
    }

    private fun Source.skipField(key: Int) {
        when (key and 7) {
            0 -> readVarint()
            1 -> skip(8)
            2 -> skip(readVarint().toLong())
            5 -> skip(4)
            else -> error("Not a tokenizer file")
        }
    }

    private companion object {
        // Protobuf keys: field number shl 3 or wire type
        const val PIECE = 10
        const val PIECE_TEXT = 10
        const val PIECE_SCORE = 21
        const val PIECE_TYPE = 24

        // Piece types
        const val NORMAL = 1
        const val BYTE = 6

        const val START = 2
        const val END = 1
    }
}
