package dr.ulysses.entities

import kotlinx.serialization.Serializable

/**
 * What the hidden game follows in a song.
 *
 * @param beats Their times in milliseconds; empty for silence
 * @param accents How strong the sound is that starts there, 0 to 100: [TICKS] for each beat, on it and on the quarters
 * after it
 * @param energies How loud and busy the song is around each beat, 0 to 100, compared to the rest of it
 * @param sections The beats where the song changes, e.g. from a verse to the chorus
 * @param bars The beats a bar starts with; empty when nobody knows them, and the beats are only a quick guess
 */
@Serializable
data class Rhythm(
    val beats: List<Int>,
    val accents: List<Int>,
    val energies: List<Int>,
    val sections: List<Int>,
    val bars: List<Int> = emptyList(),
) {
    /**
     * Also before the first beat and after the last one, where the tempo goes on.
     */
    fun beatMs(beat: Int): Double = when {
        beat < 0 -> beats.first() + beat * lengthMs(0)
        beat > beats.lastIndex -> beats.last() + (beat - beats.lastIndex) * lengthMs(beat)
        else -> beats[beat].toDouble()
    }

    /**
     * How long [beat] lasts, up to the next one.
     */
    fun lengthMs(beat: Int): Double {
        val next = (beat + 1).coerceAtMost(beats.lastIndex).coerceAtLeast(1)
        return if (next > beats.lastIndex) {
            STEADY_BEAT_MS.toDouble()
        } else {
            (beats[next] - beats[next - 1]).toDouble()
        }
    }

    /**
     * The bar that [beat] is in; null when nobody knows the bars.
     */
    fun barAt(beat: Int): Bar? {
        if (bars.size < 2) {
            return null
        }
        // The last bar goes on after the song's end, and one as long as the first is before it
        val number = bars.indexOfLast {
            it <= beat
        }
        val known = number.coerceIn(
            minimumValue = 0,
            maximumValue = bars.size - 2
        )
        val length = bars[known + 1] - bars[known]
        return Bar(
            number = number,
            beat = (beat - bars[number.coerceAtLeast(0)]).mod(length),
            length = length
        )
    }

    companion object {
        const val TICKS = 4

        private const val STEADY_BEAT_MS = 500

        /**
         * For a song nobody can tell the beats of: an even march, for up to an hour.
         */
        val STEADY = List(3600 * 1000 / STEADY_BEAT_MS) {
            it
        }.let { beats ->
            Rhythm(
                beats = beats.map {
                    it * STEADY_BEAT_MS
                },
                accents = beats.flatMap {
                    listOf(if (it % 4 == 0) 100 else 60, 0, 0, 0)
                },
                energies = beats.map {
                    50
                },
                sections = beats.filter {
                    it % 32 == 0
                }
            )
        }
    }
}

/**
 * @param number Counted from the song's start
 * @param beat Which beat of it, from 0
 * @param length How many beats it has
 */
data class Bar(
    val number: Int,
    val beat: Int,
    val length: Int,
)
