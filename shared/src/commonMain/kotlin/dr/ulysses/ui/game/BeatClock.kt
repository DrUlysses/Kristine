package dr.ulysses.ui.game

import dr.ulysses.entities.Rhythm
import dr.ulysses.entities.Rhythm.Companion.TICKS
import kotlin.math.abs
import kotlin.math.floor

// More at once is a seek, not playback
private const val JUMP_MS = 500

// How much of its error the clock loses per second: slowly, as a change of speed would look jerky
private const val CORRECTION = 2

// Players tell their position in steps, on Android up to a second apart. Longer without a new one, and the sound stopped
private const val LONGEST_STEP_MS = 1500

/**
 * Follows a song's [rhythm] by its position, in ticks: the beats and the quarters between them.
 */
class BeatClock(
    private var rhythm: Rhythm,
) {
    private var timeMs = Double.NEGATIVE_INFINITY

    // What the player told last, and how long ago
    private var toldMs = Long.MIN_VALUE
    private var toldAgoMs = 0.0

    // How far the clock was behind it, less what was made up for since
    private var errorMs = 0.0

    // Right after a start or a seek the position may already be old
    private var isExact = false

    // The last tick that passed, in the song
    private var tick = 0

    // The same without the seeks, so it only grows; both are on a beat at the same time
    private var played = 0

    /**
     * How many beats were played, with the part of the running one.
     */
    var beat = 0f
        private set

    /**
     * From played ticks to the song's.
     */
    val ticksAhead get() = tick - played

    /**
     * Follows better beats of the same song from here on. [beat] only grows, but is now as far between two of them as
     * the song is.
     */
    fun switchTo(rhythm: Rhythm) {
        this.rhythm = rhythm
        if (timeMs.isFinite()) {
            findTick()
            if (beatNow() < beat) {
                played += TICKS
            }
            beat = beatNow()
        }
    }

    /**
     * Goes on by [seconds] and towards the song's position. Calls [onTick] for each tick on the way, with its number in
     * the song and in played beats. A seek only moves on to the ticks there.
     */
    fun moveTo(
        positionMs: Long,
        seconds: Float,
        onTick: (tick: Int, beat: Float) -> Unit,
    ) {
        toldAgoMs += seconds * 1000
        if (positionMs != toldMs) {
            // Only a new position tells anything about the clock
            errorMs = positionMs - (timeMs + seconds * 1000)
            toldMs = positionMs
            toldAgoMs = 0.0
            if (abs(errorMs) > JUMP_MS) {
                errorMs = 0.0
                isExact = false
                timeMs = positionMs.toDouble()
                findTick()
                beat = beatNow()
                return
            }
        }
        if (toldAgoMs > LONGEST_STEP_MS) {
            return
        }
        val correctionMs = errorMs * if (isExact) {
            (CORRECTION * seconds).coerceAtMost(1f)
        } else {
            1f
        }
        isExact = isExact || errorMs != 0.0
        errorMs -= correctionMs
        timeMs += (seconds * 1000 + correctionMs).coerceAtLeast(0.0)
        while (msOf(tick + 1) <= timeMs) {
            tick++
            played++
            onTick(tick, played.toFloat() / TICKS)
        }
        beat = beatNow()
    }

    private fun findTick() {
        tick = tickAt(timeMs)
        played += (tick - played).mod(TICKS)
    }

    private fun beatNow(): Float {
        val part = (timeMs - msOf(tick)) / (msOf(tick + 1) - msOf(tick))
        return (played + part.toFloat()) / TICKS
    }

    private fun msOf(tick: Int): Double {
        val beat = tick.floorDiv(TICKS)
        return rhythm.beatMs(beat) + rhythm.lengthMs(beat) * tick.mod(TICKS) / TICKS
    }

    private fun tickAt(ms: Double): Int {
        val beats = rhythm.beats
        val beat = if (ms < beats.first()) {
            floor((ms - beats.first()) / rhythm.lengthMs(0)).toInt()
        } else {
            beats.binarySearch(ms.toInt()).let {
                if (it < 0) {
                    -it - 2
                } else {
                    it
                }
            }
        }
        var tick = beat * TICKS
        while (msOf(tick + 1) <= ms) {
            tick++
        }
        return tick
    }
}
