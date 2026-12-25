package dr.ulysses.ui.game

import kotlin.math.hypot
import kotlin.math.round

/**
 * A place on the field.
 */
data class Place(
    val x: Float,
    val y: Float,
)

/**
 * A smooth curve through [places] at an even speed, flown from the beat [start] to the beat [end].
 */
class Flight(
    private val places: List<Place>,
    private val start: Float,
    val end: Float,
) {
    // How far each place is along the way
    private val distances = places.zipWithNext { a, b ->
        hypot(
            x = b.x - a.x,
            y = b.y - a.y
        )
    }.runningFold(0f, Float::plus)

    fun retimed(retiming: Retiming): Flight {
        val [start, end] = retiming.span(
            start = start,
            end = end
        )
        return Flight(
            places = places,
            start = start,
            end = end
        )
    }

    /**
     * How much of the way is behind when it comes down to [y] for the last time, 0 to 1.
     */
    fun crossing(y: Float) = (100 downTo 1).first {
        at(start + (end - start) * it / 100).y <= y
    } / 100f

    fun at(beat: Float): Place {
        val progress = ((beat - start) / (end - start)).coerceIn(
            minimumValue = 0f,
            maximumValue = 1f
        )
        val distance = progress * distances.last()
        val i = distances.indexOfLast {
            it <= distance
        }.coerceIn(
            minimumValue = 0,
            maximumValue = places.size - 2
        )
        val length = distances[i + 1] - distances[i]
        // Hovering in one place
        if (length == 0f) {
            return places[i]
        }
        val part = (distance - distances[i]) / length
        val before = places[(i - 1).coerceAtLeast(0)]
        val after = places[(i + 2).coerceAtMost(places.lastIndex)]

        // Catmull-Rom: through every place, heading from the one before to the one after
        fun between(coordinate: (Place) -> Float): Float {
            val a = coordinate(before)
            val b = coordinate(places[i])
            val c = coordinate(places[i + 1])
            val d = coordinate(after)
            return b + 0.5f * part * (c - a + part * (2 * a - 5 * b + 4 * c - d + part * (3 * (b - c) + d - a)))
        }
        return Place(
            x = between(Place::x),
            y = between(Place::y)
        )
    }
}

/**
 * Carries what is under way over to other beats of the same song, where the beat [from] is [to] and the next ones are
 * [scale] times as many. Everything stays where it is and goes on about as fast, but arrives on one of the new beats.
 */
class Retiming(
    val from: Float,
    private val to: Float,
    private val scale: Float,
) {
    /**
     * What is still to come on a whole beat comes on one again, the rest on a quarter.
     */
    fun time(beat: Float): Float {
        val exact = to + (beat - from) * scale
        if (beat <= from) {
            return exact
        }
        val step = if (beat % 1 == 0f) {
            1f
        } else {
            0.25f
        }
        val nearest = round(exact / step) * step
        // Rather late than in a rush
        return if (nearest - to < (exact - to) / 2) {
            nearest + step
        } else {
            nearest
        }
    }

    /**
     * The new start and end of something that is as far on its way as before.
     *
     * @param to When it ends, if that is known
     */
    fun span(
        start: Float,
        end: Float,
        to: Float? = null,
    ): Pair<Float, Float> {
        val newEnd = to ?: time(end)
        val newStart = if (start < from && end > from) {
            this.to - (from - start) * (newEnd - this.to) / (end - from)
        } else {
            time(start)
        }
        return newStart to newEnd.coerceAtLeast(newStart + 0.25f)
    }
}

/**
 * Ways into the formation, for groups from the left; those from the right fly them mirrored. Each ends with a loop.
 */
val ENTRANCES = listOf(
    // Down from the top, out to the other side and back up
    path(120, -20, 135, 55, 180, 125, 235, 180, 255, 235, 220, 275, 170, 255, 160, 200, 190, 150),
    // In low from the side, then a full circle
    path(-20, 335, 50, 325, 115, 285, 150, 220, 125, 165, 75, 165, 60, 215, 95, 255, 150, 235, 175, 175),
    // From the top corner in a snake
    path(-20, 50, 55, 95, 130, 90, 205, 95, 245, 150, 205, 205, 130, 205, 85, 250, 45, 205, 75, 150)
)

/**
 * Ways through the field and out again, for bonus waves.
 */
val PASSAGES = listOf(
    path(100, -20, 115, 70, 75, 150, 50, 225, 90, 290, 160, 295, 215, 245, 195, 175, 130, 160, 60, 110, -25, 90),
    path(-20, 250, 55, 260, 125, 220, 190, 160, 250, 105, 215, 50, 155, 75, 150, 145, 180, 215, 240, 260, 325, 270),
    path(
        60,
        -20,
        60,
        60,
        60,
        140,
        95,
        205,
        150,
        225,
        205,
        205,
        240,
        140,
        205,
        85,
        150,
        110,
        145,
        190,
        150,
        330,
        325,
        345
    )
)

private fun path(vararg points: Int) = points.toList().chunked(2) { [x, y] ->
    Place(
        x = x.toFloat(),
        y = y.toFloat()
    )
}

fun List<Place>.mirrored() = map {
    it.copy(
        x = FIELD_WIDTH - it.x
    )
}

/**
 * Peels off upwards to [side] (-1 left, 1 right), the start of every dive.
 */
private fun peelOff(
    from: Place,
    side: Int,
) = listOf(
    from,
    Place(
        x = from.x + side * 14,
        y = from.y - 24
    ),
    Place(
        x = from.x + side * 42,
        y = from.y - 18
    ),
    Place(
        x = from.x + side * 54,
        y = from.y + 24
    )
).map(Place::inField)

/**
 * Swoops down across [target] and out at the bottom.
 */
fun dive(
    from: Place,
    side: Int,
    target: Float,
) = peelOff(
    from = from,
    side = side
) + listOf(
    Place(
        x = (from.x + target) / 2 + side * 20,
        y = 200f
    ),
    Place(
        x = target - side * 50,
        y = 275f
    ),
    Place(
        x = target - side * 45,
        y = 345f
    )
).map(Place::inField) + Place(
    x = target + side * 10,
    y = FIELD_HEIGHT + 30
)

/**
 * Swoops down to [target], turns around right above the ship and flies back up to [home].
 */
fun loopDive(
    from: Place,
    side: Int,
    target: Float,
    home: Place,
) = peelOff(
    from = from,
    side = side
) + listOf(
    Place(
        x = target + side * 60,
        y = 230f
    ),
    Place(
        x = target + side * 50,
        y = 320f
    ),
    Place(
        x = target + side * 10,
        y = 378f
    ),
    Place(
        x = target - side * 42,
        y = 350f
    ),
    Place(
        x = target - side * 50,
        y = 280f
    ),
    Place(
        x = (target + home.x) / 2 - side * 20,
        y = 190f
    )
).map(Place::inField) + home

/**
 * Comes down to [hover], from where the boss casts its beam.
 */
fun approach(
    from: Place,
    side: Int,
    hover: Place,
) = peelOff(
    from = from,
    side = side
) + Place(
    x = hover.x + side * 35,
    y = (from.y + hover.y) / 2 + 20
).inField() + hover

private fun Place.inField() = copy(
    x = x.coerceIn(
        minimumValue = 10f,
        maximumValue = FIELD_WIDTH - 10
    )
)
