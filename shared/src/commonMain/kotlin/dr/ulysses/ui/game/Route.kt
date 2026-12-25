package dr.ulysses.ui.game

import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.sign
import kotlin.random.Random

// In units per second, well below what a finger or the keys can do
private const val EASY_SPEED = 150f

private const val LONGEST_WAY = 105f

// When something is about to hit, as fast as a quick finger, and no closer to it than this
private const val QUICK_SPEED = 330f
private const val LEAST_GAP = 5f

// How many beats ahead it hurries then
private const val URGENT_BEATS = 2

// Between two places in the quietest parts, and how much less that is in the loudest
private const val CALM_SECONDS = 1.1f
private const val LESS_SECONDS = 0.6f

// How far ahead a way must go on
private const val LOOK_SECONDS = 3f

// Farther from the route than this, the player goes another way
private const val LOST = 50f

// How far to the side something falls, so it still looks like falling
private const val WIDEST_FALL = 110f

// Notes at the very edge are hard to reach
private const val EDGE = 28
private const val CELL = 4

/**
 * A place at the ship's height that hits from the beat [from] to the beat [until], as far as [reach] around [x].
 *
 * @param lead How many beats before [from] it already hits, at the edge of its reach
 * @param enemies Who it comes from, if shooting them ends it
 */
class Threat(
    val x: Float,
    val reach: Float,
    val from: Float,
    val until: Float = from,
    val lead: Float = 0f,
    val enemies: List<Enemy> = emptyList(),
) {
    /**
     * Whether the ship was in its way shortly before.
     */
    var isAtShip = false

    val isOver
        get() = enemies.isNotEmpty() && enemies.all {
            it.burstsAt != null
        }
}

/**
 * A place to be on [beat].
 */
class Step(
    var beat: Float,
    val x: Float,
) {
    /**
     * Whether something to catch lands there, so it can't change anymore.
     */
    var isShown = false
}

/**
 * The way through [game] that fits the music, a few beats ahead: from one strong beat to the next, in reach and past
 * all [threats]. What there is to catch lands on it, and bombs fall next to it, so getting away from one leads to the
 * other. Nobody has to follow: it starts again from wherever the ship is. When the ship steers itself, it flies exactly
 * this way, see [xAt].
 */
class Route(
    private val game: SpaceGame,
    private val random: Random,
) {
    private val steps = mutableListOf<Step>()

    val threats = mutableListOf<Threat>()
    private var hasNewThreat = false

    /**
     * How far it keeps from what hits: closer the better the player does.
     */
    private val gap get() = 26 - 4 * (game.multiplier - 1) + half

    private val half
        get() = if (game.isDouble) {
            DOUBLE_GAP
        } else {
            0f
        }

    /**
     * How careful the search for a way is: it keeps [gap] from what hits and flies at most at [speed].
     *
     * @param isUrgent Whether it may turn on every half beat at first
     * @param isComplete Whether it must lead to everything that already falls
     */
    private inner class Care(
        val gap: Float,
        val speed: Float,
        val isUrgent: Boolean = false,
        val isComplete: Boolean = true,
    )

    fun clear() {
        steps.clear()
        threats.clear()
    }

    /**
     * Keeps what can't change anymore, in the same order. Bombs come back with [aimAgain].
     *
     * @param threatOf Where enemies hit now that their flights are retimed
     */
    fun retime(
        retiming: Retiming,
        threatOf: (List<Enemy>) -> Threat?,
    ) {
        val fromEnemies = threats.mapNotNull {
            threatOf(it.enemies)
        }
        threats.clear()
        threats += fromEnemies
        if (steps.isEmpty()) {
            return
        }
        steps.subList(lastFixed() + 1, steps.size).clear()
        val current = steps.indexOfLast {
            it.beat <= retiming.from
        }
        val beats = steps.map {
            retiming.time(it.beat)
        }
        // The ship stays where it is on its curve
        val shift = if (current in 0..<steps.lastIndex) {
            retiming.span(
                start = steps[current].beat,
                end = steps[current + 1].beat
            ).first - beats[current]
        } else {
            0f
        }
        steps.forEachIndexed { i, step ->
            step.beat = when {
                i <= current -> beats[i] + shift
                i == current + 1 -> beats[i]
                else -> maxOf(beats[i], steps[i - 1].beat + 1)
            }
        }
    }

    operator fun contains(step: Step) = step in steps

    /**
     * A bomb to [x] that would now arrive on the beat [at]: the nearest quarter beat where it still misses the way.
     */
    fun aimAgain(
        x: Float,
        reach: Float,
        at: Float,
    ): Float {
        val threat = listOf(gap, LEAST_GAP + half).firstNotNullOfOrNull { gap ->
            listOf(0f, 0.25f, -0.25f, 0.5f, -0.5f, 0.75f, 1f).map {
                Threat(
                    x = x,
                    reach = reach,
                    from = at + it
                )
            }.firstOrNull {
                it.from > game.beat && isPast(
                    threat = it,
                    gap = gap
                )
            }
        } ?: Threat(
            x = x,
            reach = reach,
            from = at
        )
        threats += threat
        return threat.from
    }

    /**
     * Goes on up to the beat [until], around what has come up since.
     */
    fun plan(until: Float) {
        // Two behind stay, as the curve to the next one depends on them
        while (steps.size > 2 && steps[2].beat <= game.beat) {
            steps.removeFirst()
        }
        val fixed = lastFixed()
        val isLost = steps.isEmpty() || abs(xAt(game.beat) - game.shipX) > LOST || (1..fixed).any {
            steps[it].beat > game.beat && !isClear(
                from = steps[it - 1],
                to = steps[it],
                gap = LEAST_GAP
            )
        }
        if (isLost) {
            restart(until)
            return
        }
        val isBlocked = (fixed + 1..steps.lastIndex).any {
            !isClear(
                from = steps[it - 1],
                to = steps[it],
                gap = gap
            )
        }
        if (isBlocked || hasNewThreat) {
            // All of it, as it may have to turn earlier
            steps.subList(fixed + 1, steps.size).clear()
        }
        hasNewThreat = false
        if (steps.last().beat <= until) {
            goOn(
                until = until,
                goals = emptyList()
            )
        }
    }

    /**
     * Starts again from where the ship is now.
     */
    fun restart(until: Float) {
        val goals = steps.filter {
            it.isShown && it.beat > game.beat
        }
        steps.clear()
        steps += Step(
            beat = game.beat,
            x = game.shipX
        )
        goOn(
            until = until,
            goals = goals
        )
    }

    private fun goOn(
        until: Float,
        goals: List<Step>,
    ) {
        val cares = listOf(
            Care(
                gap = gap,
                speed = EASY_SPEED
            ),
            Care(
                gap = LEAST_GAP + half,
                speed = QUICK_SPEED,
                isUrgent = true
            ),
            Care(
                gap = LEAST_GAP + half,
                speed = QUICK_SPEED,
                isUrgent = true,
                isComplete = false
            ),
            Care(
                gap = 0f,
                speed = 1.4f * QUICK_SPEED,
                isUrgent = true,
                isComplete = false
            )
        )
        val way = cares.firstNotNullOfOrNull {
            Search(
                goals = goals,
                care = it
            ).from(
                last = steps.last(),
                before = steps.getOrNull(steps.lastIndex - 1)
            )
        }
        // Being hit can't be avoided anymore
            ?: listOf(
                Step(
                    beat = floor(steps.last().beat) + 1,
                    x = steps.last().x
                )
            )
        // Past every threat at once, so it can't turn out later that there is no way
        val end = maxOf(
            a = until,
            b = goals.lastOrNull()?.beat ?: 0f,
            c = threats.maxOfOrNull(Threat::until) ?: 0f
        )
        way.forEach {
            if (steps.last().beat <= end) {
                steps += it
            }
        }
    }

    /**
     * Up to here nothing changes anymore: where something to catch lands, and the ship's curve to the next step, which
     * depends on the one after it.
     */
    private fun lastFixed(): Int {
        val current = steps.indexOfLast {
            it.beat <= game.beat
        }
        return maxOf(
            a = current + 2,
            b = steps.indexOfLast(Step::isShown)
        ).coerceAtMost(steps.lastIndex)
    }

    /**
     * Looks for a way past all threats, step by step, and back again from where it doesn't go on.
     */
    private inner class Search(
        private val goals: List<Step>,
        private val care: Care,
    ) {
        private val end = maxOf(
            a = threats.maxOfOrNull(Threat::until) ?: 0f,
            b = game.beat + game.beatsIn(LOOK_SECONDS)
        )
        private val places = mutableMapOf<Float, List<Step>>()
        private val deadEnds = mutableSetOf<Step>()

        fun from(
            last: Step,
            before: Step?,
        ): List<Step>? {
            val goal = goals.firstOrNull {
                it.beat > last.beat
            }
            if (goal == null && last.beat > end) {
                return emptyList()
            }
            val next = beatAfter(last.beat)
            val beat = minOf(next, goal?.beat ?: next)
            val farthest = care.speed * game.secondsTo(game.beat + beat - last.beat)
            val free = if (goal?.beat == beat && care.isComplete) {
                emptyList()
            } else {
                places.getOrPut(beat) {
                    (EDGE..FIELD_WIDTH.toInt() - EDGE step CELL).map {
                        Step(
                            beat = beat,
                            x = it.toFloat()
                        )
                    }
                }.filter {
                    abs(it.x - last.x) < farthest.coerceAtMost(LONGEST_WAY)
                }.map {
                    it to cost(
                        step = it,
                        last = last,
                        before = before
                    )
                }.sortedBy {
                    it.second
                }.map {
                    it.first
                }
            }
            // What falls was always meant to be reached
            val options = listOfNotNull(
                goal?.takeIf {
                    it.beat == beat && abs(it.x - last.x) < if (care.isUrgent || last.beat % 1 != 0f) {
                        farthest
                    } else {
                        maxOf(farthest, nearest + 10)
                    }
                }
            ) + free
            options.forEach {
                val isWay = it !in deadEnds && isClear(
                    from = last,
                    to = it,
                    gap = care.gap
                )
                if (isWay) {
                    val rest = from(
                        last = it,
                        before = last
                    )
                    if (rest != null) {
                        return listOf(it) + rest
                    }
                    deadEnds += it
                }
            }
            return null
        }

        // Far enough to get away from a bomb
        private val nearest = care.gap + 13

        private fun beatAfter(last: Float): Float {
            if (care.isUrgent && last < game.beat + URGENT_BEATS) {
                return floor(last * 2 + 1.5f) / 2
            }
            val calm = if (game.isSafe) {
                0f
            } else {
                game.energyAt(last)
            }
            val soonest = ceil(last) + game.beatsIn(CALM_SECONDS - LESS_SECONDS * calm)
            return if (game.accent(soonest + 1) > game.accent(soonest) + 10) {
                soonest + 1
            } else {
                soonest
            }
        }

        private fun cost(
            step: Step,
            last: Step,
            before: Step?,
        ): Float {
            val way = step.x - last.x
            var cost = 1.5f * random.nextFloat()
            if (abs(way) < nearest) {
                cost += 5
            }
            // In sweeps, and farther on strong beats
            if (before == null || way.sign != (last.x - before.x).sign) {
                cost += 0.7f
            }
            cost -= game.accent(step.beat) / 100f * abs(way) / LONGEST_WAY
            // Under something to shoot
            if (
                abs(targets(step.beat).minByOrNull {
                    abs(it - step.x)
                }?.minus(step.x) ?: LOST) < 16
            ) {
                cost -= 0.7f
            }
            return cost
        }

        private val targets = mutableMapOf<Float, List<Float>>()

        private fun targets(beat: Float) = targets.getOrPut(beat) {
            game.enemies.filter {
                it.burstsAt == null
            }.map {
                it.at(beat).x
            }
        }
    }

    /**
     * Something to catch from [fromX] that needs until [soonest]: where it lands, null if there is no place for it.
     *
     * @param isRare Lands in any case, as late as possible
     */
    fun show(
        fromX: Float,
        soonest: Float,
        isRare: Boolean,
    ): Step? {
        val step = if (isRare) {
            steps.lastOrNull {
                it.beat % 1 == 0f && it.beat in soonest..soonest + 4
            } ?: steps.lastOrNull()
        } else {
            steps.filter {
                !it.isShown && it.beat % 1 == 0f && it.beat in soonest..soonest + 4 && abs(it.x - fromX) < WIDEST_FALL
            }.minByOrNull {
                abs(it.x - fromX)
            }
        }
        step?.isShown = true
        return step
    }

    /**
     * Where to hit on the beat [at]: where the ship just was, if it has to be somewhere else by then, or right next to
     * its way. Null if there is no such place in reach of [fromX].
     */
    fun aim(
        fromX: Float,
        reach: Float,
        at: Float,
    ): Float? {
        val i = steps.indexOfFirst {
            it.beat >= at
        }
        if (i < 1) {
            return null
        }
        val before = steps[i - 1].x
        val here = xAt(at)
        val side = (before - here).sign
        val beside = reach + gap + 1 + random.nextFloat() * 14
        val places = listOf(before, here + side * beside, here - side * beside)
        return if (random.nextFloat() < 0.7f) {
            places
        } else {
            places.drop(1).shuffled(random)
        }.firstOrNull { x ->
            x in 4f..FIELD_WIDTH - 4 && abs(x - fromX) < WIDEST_FALL && threats.none {
                abs(it.x - x) < 20 && abs(it.from - at) < 0.5f
            } && isPast(
                Threat(
                    x = x,
                    reach = reach,
                    from = at
                )
            )
        }
    }

    /**
     * As close to the ship as possible, but only where it can get past in time and still catch what falls.
     *
     * @param threatAt What would come of an attack on a place
     * @return Null if there is no such attack
     */
    fun aimAtShip(threatAt: (Float) -> Threat?): Threat? = listOf(0, -45, 45, -90, 90, -135, 135).map {
        game.shipX + it
    }.filter {
        it in SHIP_MARGIN..FIELD_WIDTH - SHIP_MARGIN
    }.firstNotNullOfOrNull { x ->
        threatAt(x)?.takeIf(::canPass)
    }?.also {
        threats += it
        hasNewThreat = true
    }

    private fun canPass(threat: Threat): Boolean {
        val fixed = steps.take(lastFixed() + 1)
        if (
            fixed.isEmpty() ||
            !isPast(
                threat = threat,
                steps = fixed
            )
        ) {
            return false
        }
        threats += threat
        val way = Search(
            goals = emptyList(),
            care = Care(
                gap = gap,
                speed = EASY_SPEED
            )
        ).from(
            last = fixed.last(),
            before = fixed.getOrNull(fixed.lastIndex - 1)
        )
        threats -= threat
        return way != null
    }

    /**
     * Where the ship is on this way: in one smooth curve, which turns only on a step and slows down there.
     */
    fun xAt(beat: Float): Float {
        val i = steps.indexOfFirst {
            it.beat >= beat
        }
        return when {
            i < 0 -> steps.lastOrNull()?.x ?: game.shipX
            i == 0 -> steps.first().x
            else -> {
                val from = steps[i - 1]
                val to = steps[i]
                val beats = to.beat - from.beat
                val part = (beat - from.beat) / beats
                val left = 1 - part
                from.x + (to.x - from.x) * part * part * (3 - 2 * part) +
                        speedAt(i - 1) * beats * part * left * left - speedAt(i) * beats * part * part * left
            }
        }
    }

    /**
     * How fast it passes step [i]: at most twice as fast as on the slower side, so the curve stays within what
     * [isPast] checks.
     */
    private fun speedAt(i: Int): Float {
        if (i < 1 || i >= steps.lastIndex) {
            return 0f
        }
        val before = (steps[i].x - steps[i - 1].x) / (steps[i].beat - steps[i - 1].beat)
        val after = (steps[i + 1].x - steps[i].x) / (steps[i + 1].beat - steps[i].beat)
        return if (before * after <= 0) {
            0f
        } else {
            2 * before * after / (before + after)
        }
    }

    private fun isClear(
        from: Step,
        to: Step,
        gap: Float,
    ) = threats.all {
        it.isOver || isPast(
            threat = it,
            from = from,
            to = to,
            gap = gap
        )
    }

    private fun isPast(
        threat: Threat,
        steps: List<Step> = this.steps,
        gap: Float = this.gap,
    ) = steps.zipWithNext().all { [from, to] ->
        isPast(
            threat = threat,
            from = from,
            to = to,
            gap = gap
        )
    }

    private fun isPast(
        threat: Threat,
        from: Step,
        to: Step,
        gap: Float,
    ): Boolean {
        var beat = maxOf(
            a = threat.from - threat.lead,
            b = from.beat,
            c = if (game.isSafe) {
                game.safeUntil - 0.25f
            } else {
                0f
            }
        )
        val until = minOf(threat.until, to.beat)
        val start = from.x - threat.x
        val way = to.x - from.x
        while (beat <= until) {
            val part = (beat - from.beat) / (to.beat - from.beat)
            // Nobody moves exactly evenly
            val early = part * (1 - part)
            val a = start + way * (part - early)
            val b = start + way * (part + early)
            if (a * b < 0 || minOf(abs(a), abs(b)) < threat.reach + gap) {
                return false
            }
            if (beat == until) {
                return true
            }
            beat = minOf(beat + 0.125f, until)
        }
        return true
    }
}
