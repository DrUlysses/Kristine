package dr.ulysses.ui.game

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dr.ulysses.entities.Bar
import dr.ulysses.entities.Rhythm
import dr.ulysses.entities.Rhythm.Companion.TICKS
import kotlin.math.*
import kotlin.random.Random

// The field in its own units, whatever the screen's size
const val FIELD_WIDTH = 300f
const val FIELD_HEIGHT = 450f

const val SHIP_Y = 415f
const val SHIP_MARGIN = 14f

// Of each half of a double ship from its middle
const val DOUBLE_GAP = 11f

// Half of the beam's width at the ship
const val BEAM_WIDTH = 28f
const val HOVER_Y = 262f

/**
 * How many the player starts with, and has at most.
 */
const val SHIPS = 3
private const val SHIP_SPEED = 230f
private const val SAFE_SECONDS = 2f
private const val PAIN_SECONDS = 0.7f

// A little over 1/60 s, so a frame of that length is one step
private const val LONGEST_STEP_SECONDS = 0.018f

// Without a finger or key, until the ship steers itself; sooner if it would be hit before
private const val IDLE_SECONDS = 2f
private const val IDLE_IN_DANGER_SECONDS = 1f

private const val COLUMNS = 8
private const val COLUMN_WIDTH = 31f
private const val ROW_HEIGHT = 31f
private const val TOP_ROW_Y = 52f

// Every third wave only flies through
private const val WAVES_PER_BONUS = 3
private const val BONUS_GROUP = 8

// How near a bomb hits
private const val BOMB_REACH = 11f

// The same for an enemy
private const val ENEMY_REACH = 17f

// How many beats a bar has when nobody knows; the formation's groups come a bar apart
private const val BAR = 4

private const val KILLS_PER_UPGRADE = 12

// How far beside the first one of a group the others dive
private val ASIDES = listOf(0f, -26f, 26f)

// Single, double, spread, wide spread
private const val BEST_WEAPON = 3

private const val NOTES_PER_MULTIPLIER = 8
private const val BEST_MULTIPLIER = 4

// Without a hit in between, to get a lost life back
private const val KILLS_PER_LIFE = 50

// How long it shows that one came back
private const val HEALED_SECONDS = 2f

// A sound between the beats that is heard as one of its own
private const val CLEAR_SOUND = 60

// Each takes as many whole beats as come nearest, so what starts on a beat also arrives on one
private const val ENTER_SECONDS = 2.6f
private const val PASS_SECONDS = 4.5f
private const val RETURN_SECONDS = 1f
private const val DIVE_SECONDS = 2.8f
private const val LOOP_SECONDS = 3.6f
private const val APPROACH_SECONDS = 2f
private const val BEAM_SECONDS = 3.2f
private const val CAPTURE_SECONDS = 1.2f
private const val BOMB_SECONDS = 1.5f
private const val NOTE_SECONDS = 1.2f

// How long before something hits the ship must have been in its way for getting out of it to count
private const val DODGE_SECONDS = 0.8f

// How fast a shot throws an enemy up, and turns it when it hits beside the middle
private const val PUSH_SPEED = 150f
private const val SPIN_SPEED = 60f

/**
 * How long the pieces of a burst enemy fly.
 */
const val WRECK_SECONDS = 0.5f

// How far a burst moves the formation around it
private const val SHOCK_REACH = 55f
private const val SHOCK = 9f

/**
 * Something that flies straight on: a shot or a spark.
 *
 * @param kind The enemy it is a piece of
 */
class Flying(
    var x: Float,
    var y: Float,
    val speedX: Float,
    val speedY: Float,
    var secondsLeft: Float = Float.MAX_VALUE,
    val kind: Kind? = null,
) {
    fun move(seconds: Float) {
        x += speedX * seconds
        y += speedY * seconds
        secondsLeft -= seconds
    }

    val isGone
        get() = secondsLeft <= 0 || x !in -20f..FIELD_WIDTH + 20 || y !in -20f..FIELD_HEIGHT + 20
}

enum class Drop {
    Bomb,
    Note,
    Upgrade,

    /**
     * A lost life comes back
     */
    Life,

    /**
     * A captured ship that was freed
     */
    Ship
}

/**
 * Something that falls to the ship's height, where it is on the beat [arrival].
 *
 * @param step The place on the ship's way where it lands, for what can be caught
 */
class Falling(
    val drop: Drop,
    private val fromX: Float,
    private val fromY: Float,
    val toX: Float,
    private var start: Float,
    arrival: Float,
    val step: Step? = null,
) {
    var arrival = arrival
        private set

    var x = fromX
        private set
    var y = fromY
        private set

    /**
     * How much of the way is left; below 0 past the ship.
     */
    var left = 1f
        private set

    fun moveTo(beat: Float) {
        left = (arrival - beat) / (arrival - start)
        x = toX + (fromX - toX) * left
        y = SHIP_Y + (fromY - SHIP_Y) * left
    }

    /**
     * @param to When it arrives now
     */
    fun retime(
        retiming: Retiming,
        to: Float,
    ) {
        val [newStart, newArrival] = retiming.span(
            start = start,
            end = arrival,
            to = to
        )
        start = newStart
        arrival = newArrival
    }
}

/**
 * @property points For one in formation; twice as many in flight
 */
enum class Kind(val points: Int) {
    /**
     * Leads two escorts, or hovers over the ship to capture it with a beam; takes two shots
     */
    Boss(150),

    /**
     * Attacks in pairs and swoops out at the bottom
     */
    Escort(80),

    /**
     * Attacks alone and turns around right above the ship
     */
    Drone(50)
}

/**
 * @param flights What it flies next, one after the other; in formation when none is left
 * @param hitsLeft How many shots it still takes
 * @param isPassing Whether it leaves the field after its [flights]
 */
class Enemy(
    val kind: Kind,
    val slot: Place,
    var flights: List<Flight>,
    var hitsLeft: Int,
    val isPassing: Boolean = false,
) {
    var x = slot.x
    var y = slot.y

    /**
     * Where its nose points, in degrees from straight down.
     */
    var angle = 0f

    /**
     * The quarter beat it bursts on; null until it is shot. Until then it flies where [push] throws it.
     */
    var burstsAt: Float? = null

    /**
     * Which way the last shot threw it, per second, and how fast it turns.
     */
    var push = Place(
        x = 0f,
        y = 0f
    )
    var spin = 0f
    var secondsSinceHit = Float.MAX_VALUE
    var secondsSinceBurst = 0f

    fun drift(seconds: Float) {
        x += push.x * seconds
        y += push.y * seconds
        angle += spin * seconds
    }

    /**
     * The beats its beam is cast for.
     */
    var beam: ClosedFloatingPointRange<Float>? = null

    var captive: Captive? = null

    val isFlying get() = flights.isNotEmpty()

    fun at(beat: Float): Place {
        val flight = flights.firstOrNull {
            beat < it.end
        } ?: flights.lastOrNull()
        return flight?.at(beat) ?: Place(
            x = x,
            y = y
        )
    }

    /**
     * How far down its beam reaches: 1 at the ship. It grows and shrinks in one beat.
     */
    fun beamAt(beat: Float) = beam?.let {
        minOf(beat - it.start, it.endInclusive - beat).coerceIn(
            minimumValue = 0f,
            maximumValue = 1f
        )
    } ?: 0f

    fun retime(retiming: Retiming) {
        flights = flights.map {
            it.retimed(retiming)
        }
        beam = beam?.let {
            val [start, end] = retiming.span(
                start = it.start,
                end = it.endInclusive
            )
            start..end
        }
        captive?.retime(retiming)
    }
}

/**
 * The player's ship, drawn from [fromX] up to the boss that captured it from the beat [start] to the beat [end].
 */
class Captive(
    val fromX: Float,
    private var start: Float,
    private var end: Float,
) {
    fun risenAt(beat: Float) = ((beat - start) / (end - start)).coerceIn(
        minimumValue = 0f,
        maximumValue = 1f
    )

    fun retime(retiming: Retiming) {
        val [newStart, newEnd] = retiming.span(
            start = start,
            end = end
        )
        start = newStart
        end = newEnd
    }
}

/**
 * An enemy to come, on the beat [start].
 */
private class Arrival(
    var start: Float,
    val kind: Kind,
    val slot: Place,
    val path: List<Place>,
    val isPassing: Boolean,
)

/**
 * The hidden game: a space shooter played by the song that is on. Whatever matters happens on a sound: shots
 * start there and enemies burst there or a quarter beat off, bombs and notes arrive there, groups fly in and attack
 * from there. How much happens follows how loud and busy the song is.
 * Time and beats come from outside, so the game stands still with the music.
 *
 * @param onSuccess A note was caught or something dodged, always on a beat or half of one; true for both at once and for
 * what is rare
 * @param onHit The ship was hit
 */
class SpaceGame(
    private val onSuccess: (isGreat: Boolean) -> Unit = {},
    private val onHit: () -> Unit = {},
    private val random: Random = Random.Default,
) {
    /**
     * What the player got; nothing is added while the ship steers itself.
     */
    var score by mutableIntStateOf(0)
        private set
    var ships by mutableIntStateOf(SHIPS)
        private set
    var isOver by mutableStateOf(false)
        private set

    /**
     * What each hit counts: more after every [NOTES_PER_MULTIPLIER] notes, until the ship is hit.
     */
    var multiplier by mutableIntStateOf(1)
        private set

    /**
     * Whether the ship steers itself, as nobody did for [IDLE_SECONDS].
     */
    var isSelfPlaying by mutableStateOf(false)
        private set

    var shipX = FIELD_WIDTH / 2
        private set

    /**
     * Two ships side by side, after a captured one was freed and caught.
     */
    var isDouble = false
        private set
    var weapon = 0
        private set
    val enemies = mutableListOf<Enemy>()
    val shots = mutableListOf<Flying>()
    val falling = mutableListOf<Falling>()
    val sparks = mutableListOf<Flying>()

    /**
     * Enemies that burst, while their pieces fly.
     */
    val wrecks = mutableListOf<Enemy>()
    var secondsSinceShot = Float.MAX_VALUE
        private set

    /**
     * Whether the ship was just hit and can't be again yet.
     */
    val isSafe get() = safeSeconds > 0

    /**
     * 1 when the ship was just hit, then fading; none when the game is over, as it would stay.
     */
    val pain
        get() = if (isOver) {
            0f
        } else {
            ((safeSeconds - SAFE_SECONDS) / PAIN_SECONDS + 1).coerceAtLeast(0f)
        }

    /**
     * Whether a life was just lost or came back.
     */
    val hasNewLives get() = !isOver && (isSafe || secondsSinceHealed < HEALED_SECONDS)

    /**
     * The beat until which nothing can hit.
     */
    val safeUntil get() = beatIn(safeSeconds.coerceAtLeast(0f))

    /**
     * How loud and busy the song is, 0 to 1, without jumps; none for a moment when the ship was hit.
     */
    var energy = 0f
        private set

    /**
     * How far the ship flew, faster in loud parts.
     */
    var distance = 0f
        private set

    /**
     * Which part of the song it is, and how many beats ago it began.
     */
    var section = 0
        private set
    val sectionAge get() = beat - sectionStart

    /**
     * How strong the current beat sounds, 0 to 1, fading until the next one.
     */
    val pulse get() = accent(floor(beat)) / 100f * (1 - beat.mod(1f))

    private var rhythm = Rhythm.STEADY
    var beat = 0f
        private set
    private var sectionStart = 0f

    // From played beats to the song's
    private var ticksAhead = 0
    private var barLength = BAR

    private val waiting = mutableListOf<Arrival>()
    private val route = Route(
        game = this,
        random = random
    )
    private var idleSeconds = 0f

    // From its way, after a jump in the song
    private var shipAside = 0f
    private var safeSeconds = 0f
    private var wave = 0
    private var kills = 0
    private var killsUnhurt = 0
    private var secondsSinceHealed = Float.MAX_VALUE
    private var notes = 0

    /**
     * Goes on with the next song, which brings its own enemies; the score, the ships and the weapon stay.
     */
    fun play(rhythm: Rhythm) {
        this.rhythm = rhythm
        beat = 0f
        sectionStart = 0f
        clear()
    }

    /**
     * Goes on with better beats of the same song, without a visible jump.
     *
     * @param beat The current beat as [update] counts them from now on
     * @param ticksAhead From played ticks to the song's
     */
    fun switchTo(
        rhythm: Rhythm,
        beat: Float,
        ticksAhead: Int,
    ) {
        val before = this.beat
        val secondsBefore = beatSeconds()
        this.rhythm = rhythm
        this.beat = beat
        this.ticksAhead = ticksAhead
        val retiming = Retiming(
            from = before,
            to = beat,
            scale = secondsBefore / beatSeconds()
        )
        sectionStart = retiming.time(sectionStart)
        enemies.forEach {
            it.retime(retiming)
            if (it.burstsAt != null) {
                it.burstsAt = nextQuarter()
            }
        }
        route.retime(
            retiming = retiming,
            threatOf = ::threatOf
        )
        falling.forEach {
            val arrival = retiming.time(it.arrival)
            it.retime(
                retiming = retiming,
                to = when {
                    it.left <= 0 -> arrival
                    it.step != null && it.step in route -> it.step.beat
                    it.drop != Drop.Bomb -> arrival
                    else -> route.aimAgain(
                        x = it.toX,
                        reach = BOMB_REACH,
                        at = arrival
                    )
                }
            )
        }
        planRoute()
        // They stay as many beats apart
        val later = ceil(beat - before)
        waiting.forEach {
            it.start += later
        }
    }

    /**
     * @param isSelfPlaying Whether the ship steers itself from the start, as in the game before
     */
    fun restart(isSelfPlaying: Boolean = false) {
        this.isSelfPlaying = isSelfPlaying
        idleSeconds = if (isSelfPlaying) {
            IDLE_SECONDS
        } else {
            0f
        }
        score = 0
        ships = SHIPS
        isOver = false
        isDouble = false
        multiplier = 1
        shipX = FIELD_WIDTH / 2
        weapon = 0
        safeSeconds = 0f
        wave = 0
        kills = 0
        killsUnhurt = 0
        notes = 0
        clear()
    }

    private fun clear() {
        waiting.clear()
        enemies.clear()
        shots.clear()
        falling.clear()
        route.clear()
    }

    fun moveShip(distance: Float) {
        shipX = (shipX + distance).coerceIn(
            minimumValue = SHIP_MARGIN,
            maximumValue = FIELD_WIDTH - SHIP_MARGIN
        )
    }

    /**
     * @param tick Its number in the song, [TICKS] per beat
     * @param beat The same in beats as [update] counts them
     */
    fun onTick(
        tick: Int,
        beat: Float,
    ) {
        this.beat = beat
        ticksAhead = tick - (beat * TICKS).roundToInt()
        val isBeat = tick.mod(TICKS) == 0
        if (isBeat || accent(beat) >= CLEAR_SOUND) {
            shoot()
        }
        if (isBeat) {
            onBeat(tick / TICKS)
            planRoute()
        }
        waiting.filter {
            it.start <= beat + 0.01f
        }.forEach(::enter)
        if (tick % 2 == 0) {
            dropBombs(isBeat)
        }
    }

    private fun onBeat(songBeat: Int) {
        val isNewSection = songBeat in rhythm.sections
        if (isNewSection) {
            section++
            sectionStart = beat
        }
        val inSection = (beat - sectionStart).roundToInt()
        val bar = rhythm.barAt(songBeat) ?: Bar(
            number = inSection / BAR,
            beat = inSection % BAR,
            length = BAR
        )
        barLength = bar.length
        val isBarStart = bar.beat == 0
        when {
            waiting.isNotEmpty() -> {}

            // The next part of the song starts with a new wave in place
            enemies.isEmpty() && isBarStart -> startWave()
            enemies.size <= COLUMNS && songBeat + beatsForWave() in rhythm.sections -> startWave()

            // A new part starts with an attack
            isNewSection || isAttackBeat(bar) -> repeat(1 + wave / 4) {
                attack(
                    withBoss = isNewSection || isBarStart
                )
            }
        }
    }

    /**
     * Moves everything on by [seconds], the time of one frame: as far as the screen shows, however often it draws.
     *
     * @param direction Where the keys steer the ship: -1 left, 1 right, 0 nowhere
     * @param isTouched Whether a finger is on the screen or a mouse button held
     * @param beat How many beats were played so far, with the part of the running one
     */
    fun update(
        seconds: Float,
        direction: Int,
        isTouched: Boolean,
        beat: Float,
    ) {
        // In a long frame a shot would fly through an enemy
        val steps = ceil(seconds / LONGEST_STEP_SECONDS).toInt().coerceAtLeast(1)
        repeat(steps) {
            step(
                seconds = seconds / steps,
                direction = direction,
                isTouched = isTouched,
                beat = beat
            )
        }
    }

    private fun step(
        seconds: Float,
        direction: Int,
        isTouched: Boolean,
        beat: Float,
    ) {
        this.beat = beat
        steer(
            seconds = seconds,
            direction = direction,
            isTouched = isTouched
        )
        safeSeconds -= seconds
        secondsSinceHealed += seconds
        secondsSinceShot += seconds
        val target = if (isSafe) {
            0f
        } else {
            energyAt(beat)
        }
        energy += (target - energy) * (2 * seconds).coerceAtMost(1f)
        distance += (0.3f + 2 * energy) * seconds
        listOf(shots, sparks).forEach { flying ->
            flying.forEach {
                it.move(seconds)
            }
            flying.removeAll(Flying::isGone)
        }
        enemies.forEach {
            move(
                enemy = it,
                seconds = seconds
            )
        }
        enemies.removeAll {
            it.isPassing && !it.isFlying && it.burstsAt == null
        }
        capture()
        hitEnemies()
        wrecks.forEach {
            it.secondsSinceBurst += seconds
            it.drift(seconds)
        }
        wrecks.removeAll {
            it.secondsSinceBurst > WRECK_SECONDS
        }
        enemies.filter {
            beat >= (it.burstsAt ?: Float.MAX_VALUE)
        }.forEach(::destroy)
        hitShip()
        val caught = mutableListOf<Drop>()
        falling.removeAll {
            val wasAbove = it.left > 0
            it.moveTo(beat)
            if (wasAbove && it.left <= 0 && isNearShip(it) && !isOver) {
                land(it)
                if (it.drop != Drop.Bomb) {
                    caught += it.drop
                }
                true
            } else {
                it.y > FIELD_HEIGHT + 20
            }
        }
        val hasDodged = dodge()
        if (caught.isNotEmpty() || hasDodged) {
            onSuccess(hasDodged && caught.isNotEmpty() || caught.any {
                it != Drop.Note
            })
        }
    }

    /**
     * Whether the ship just got out of the way of something.
     */
    private fun dodge(): Boolean {
        var hasDodged = false
        route.threats.removeAll {
            val isAtShip = gapTo(it.x) < it.reach
            if (beat < it.from) {
                it.isAtShip = it.isAtShip || isAtShip && secondsTo(it.from) < DODGE_SECONDS
            } else if (it.isAtShip) {
                it.isAtShip = false
                if (!isAtShip && !isSafe && !isOver && !it.isOver) {
                    hasDodged = true
                    addPoints(10)
                    // Past the ship, not off it
                    burst(
                        x = it.x,
                        y = SHIP_Y + 14,
                        push = Place(
                            x = 0f,
                            y = 90f
                        ),
                        seconds = 0.3f
                    )
                }
            }
            it.isOver || beat > it.until
        }
        return hasDodged
    }

    /**
     * Up to where the next bombs land.
     */
    private fun planRoute() = route.plan(routeEnd())

    private fun routeEnd() = beat + beatsIn(BOMB_SECONDS) + 3

    private fun steer(
        seconds: Float,
        direction: Int,
        isTouched: Boolean,
    ) {
        if (direction != 0 || isTouched) {
            idleSeconds = 0f
            isSelfPlaying = false
        } else {
            idleSeconds += seconds
        }
        if (!isSelfPlaying && (idleSeconds >= IDLE_SECONDS || idleSeconds >= IDLE_IN_DANGER_SECONDS && isInDanger())) {
            isSelfPlaying = true
            shipAside = 0f
            route.restart(routeEnd())
        }
        moveShip(
            if (isSelfPlaying) {
                followRoute(seconds)
            } else {
                direction * SHIP_SPEED * seconds
            }
        )
    }

    /**
     * Whether something hits the ship within a second if it stays where it is.
     */
    private fun isInDanger() = route.threats.any {
        !it.isOver && gapTo(it.x) < it.reach + 5 && secondsTo(it.from - it.lead) < 1
    }

    /**
     * Shows how the song is meant to be played: right on the way everything else is planned around.
     *
     * @return How far that is from here
     */
    private fun followRoute(seconds: Float): Float {
        val way = route.xAt(beat) - shipX
        shipAside -= shipAside * (8 * seconds).coerceAtMost(1f)
        // Farther than it can fly: the song jumped
        if (abs(way + shipAside) > 1 + 1500 * seconds) {
            shipAside = -way
        }
        return way + shipAside
    }

    private fun move(
        enemy: Enemy,
        seconds: Float,
    ) {
        enemy.secondsSinceHit += seconds
        if (enemy.burstsAt != null) {
            enemy.drift(seconds)
            return
        }
        val step = (12 * seconds).coerceAtMost(1f)
        enemy.flights = enemy.flights.dropWhile {
            beat >= it.end
        }
        if (!enemy.isFlying) {
            enemy.beam = null
            if (enemy.isPassing) {
                return
            }
            // The formation breathes: widest on every other beat, wider in loud parts; gently, as a seek in the song
            // moves the beat at once
            val breath = 1 + (0.05f + 0.09f * energy) * cos(PI * beat).toFloat()
            enemy.x += (FIELD_WIDTH / 2 + (enemy.slot.x - FIELD_WIDTH / 2) * breath - enemy.x) * step
            enemy.y += (TOP_ROW_Y + (enemy.slot.y - TOP_ROW_Y) * breath - enemy.y) * step
            enemy.angle -= enemy.angle * step
            return
        }
        val place = enemy.at(beat)
        val next = enemy.at(beat + 0.05f)
        enemy.x = place.x
        enemy.y = place.y
        val heading = if (hypot(next.x - place.x, next.y - place.y) < 0.2f) {
            0f
        } else {
            atan2(place.x - next.x, next.y - place.y) * 180 / PI.toFloat()
        }
        // The shorter way around
        enemy.angle += ((heading - enemy.angle + 540).mod(360f) - 180) * step
    }

    private fun startWave() {
        wave++
        if (wave % WAVES_PER_BONUS == 0) {
            startBonusWave()
            return
        }
        val [first, second] = ENTRANCES.shuffled(random)
        val drones = 2 + (wave / 4).coerceAtMost(1)
        // Two groups cross each other, then one from each side
        fly(
            group = List(4) {
                Kind.Drone to slot(
                    column = 2 + it,
                    row = 2
                )
            },
            path = first,
            bar = 0
        )
        fly(
            group = List(4) {
                Kind.Escort to slot(
                    column = 5 - it,
                    row = 1
                )
            },
            path = first.mirrored(),
            bar = 0
        )
        fly(
            group = listOf(
                Kind.Boss to slot(
                    column = 2,
                    row = 0
                ),
                Kind.Boss to slot(
                    column = 5,
                    row = 0
                ),
                Kind.Escort to slot(
                    column = 1,
                    row = 1
                ),
                Kind.Escort to slot(
                    column = 6,
                    row = 1
                )
            ),
            path = second,
            bar = 1
        )
        for (row in 2..drones) {
            fly(
                group = listOf(0, 1, 6, 7).map {
                    Kind.Drone to slot(
                        column = it,
                        row = row
                    )
                },
                path = second.mirrored(),
                bar = row
            )
        }
    }

    private fun startBonusWave() {
        PASSAGES.shuffled(random).forEachIndexed { i, passage ->
            fly(
                group = List(BONUS_GROUP) {
                    Kind.entries[i] to passage.last()
                },
                path = if (i % 2 == 0) {
                    passage
                } else {
                    passage.mirrored()
                },
                bar = 2 * i,
                isPassing = true
            )
        }
    }

    private fun slot(
        column: Int,
        row: Int,
    ) = Place(
        x = FIELD_WIDTH / 2 + (column - (COLUMNS - 1) / 2f) * COLUMN_WIDTH,
        y = TOP_ROW_Y + row * ROW_HEIGHT
    )

    /**
     * Sends [group] along [path] in single file, a quarter beat apart, or half a beat when [isPassing]. Places still taken from the last wave stay so.
     */
    private fun fly(
        group: List<Pair<Kind, Place>>,
        path: List<Place>,
        bar: Int,
        isPassing: Boolean = false,
    ) {
        group.filter { [_, slot] ->
            isPassing || enemies.none {
                it.slot == slot
            }
        }.forEachIndexed { i, [kind, slot] ->
            waiting += Arrival(
                start = beat + bar * barLength + if (isPassing) {
                    i / 2f
                } else {
                    i / 4f
                },
                kind = kind,
                slot = slot,
                path = if (isPassing) {
                    path
                } else {
                    path + slot
                },
                isPassing = isPassing
            )
        }
    }

    /**
     * Until the last group of the next wave is in place, or nearly through.
     */
    private fun beatsForWave() = 2 * barLength + 1 + beatsIn(ENTER_SECONDS)

    private fun enter(arrival: Arrival) {
        waiting -= arrival
        enemies += Enemy(
            kind = arrival.kind,
            slot = arrival.slot,
            flights = listOf(
                Flight(
                    places = arrival.path,
                    start = beat,
                    end = beat + beatsIn(
                        if (arrival.isPassing) {
                            PASS_SECONDS
                        } else {
                            ENTER_SECONDS
                        }
                    )
                )
            ),
            // However good the weapon, it gets too hard some time
            hitsLeft = if (arrival.kind == Kind.Boss && !arrival.isPassing) {
                2
            } else {
                1
            } + wave / 5,
            isPassing = arrival.isPassing
        ).also {
            val [x, y] = arrival.path.first()
            it.x = x
            it.y = y
        }
    }

    /**
     * One attack: a boss that casts its beam or leads two escorts, a pair of escorts, or a drone.
     *
     * @param withBoss Bosses wait for the start of a bar
     */
    private fun attack(withBoss: Boolean) {
        val ready = enemies.filter {
            !it.isFlying && !it.isPassing && it.burstsAt == null && (withBoss || it.kind != Kind.Boss)
        }.shuffled(random).groupBy(Enemy::kind)
        val boss = ready[Kind.Boss]?.first()
        val escorts = ready[Kind.Escort].orEmpty()
        val canCapture = !isDouble && !isSafe && ships > 1 && enemies.none {
            it.beam != null || it.captive != null
        }
        val choice = random.nextFloat()
        when {
            boss != null && canCapture && choice < 0.3f -> castBeam(boss)
            boss != null && choice < 0.5f -> diveTogether(listOf(boss) + escorts.sortedBy {
                abs(it.x - boss.x)
            }.take(2))

            escorts.isNotEmpty() && choice < 0.75f -> diveTogether(escorts.take(2))
            else -> (ready[Kind.Drone] ?: ready.values.firstOrNull())?.first()?.let(::diveAndReturn)
        }
    }

    /**
     * The first leads, the others follow its curve on both sides, a quarter beat behind.
     */
    private fun diveTogether(group: List<Enemy>) {
        val leader = group.firstOrNull() ?: return
        val side = sideOf(leader)

        fun diveTo(target: Float) = dive(
            from = placeOf(leader),
            side = side,
            target = target
        )

        fun sendTo(target: Float) {
            val path = diveTo(target)
            // They pass the ship's height on a beat
            val part = Flight(
                places = path,
                start = 0f,
                end = 1f
            ).crossing(SHIP_Y)
            val beats = beatsIn(DIVE_SECONDS * part) / part
            group.forEachIndexed { i, enemy ->
                val aside = ASIDES[i]
                val start = beat + if (i == 0) {
                    0f
                } else {
                    0.25f
                }
                val end = start + beats
                enemy.flights = listOf(
                    Flight(
                        places = listOf(placeOf(enemy)) + path.drop(1).map {
                            it.copy(
                                x = it.x + aside
                            )
                        },
                        start = start,
                        end = end
                    ),
                    // Below the field; from there it comes back in at the top
                    Flight(
                        places = listOf(
                            enemy.slot.copy(
                                y = -20f
                            ),
                            enemy.slot
                        ),
                        start = end,
                        end = ceil(end) + beatsIn(RETURN_SECONDS)
                    )
                )
            }
        }

        val threat = route.aimAtShip {
            sendTo(it)
            threatOf(group)
        }
        if (threat == null) {
            group.forEach {
                it.flights = emptyList()
            }
        }
    }

    /**
     * Where and when [group] hits on its flights, null if it doesn't.
     */
    private fun threatOf(group: List<Enemy>): Threat? {
        group.firstNotNullOfOrNull { boss ->
            boss.beam?.let {
                boss to it
            }
        }?.let { [boss, beam] ->
            return beamThreat(
                x = boss.at(beam.start + 1).x,
                beam = beam,
                enemies = group
            )
        }
        val end = group.maxOfOrNull {
            it.flights.firstOrNull()?.end ?: beat
        } ?: return null
        val hits = generateSequence(beat) {
            it + 1 / 16f
        }.takeWhile {
            it <= end
        }.flatMap { at ->
            group.map {
                at to it.at(at)
            }
        }.filter { [_, place] ->
            abs(place.y - SHIP_Y) < ENEMY_REACH + 6
        }.toList()
        if (hits.isEmpty()) {
            return null
        }
        val left = hits.minOf {
            it.second.x
        }
        val right = hits.maxOf {
            it.second.x
        }
        val from = hits.first().first
        // They pass the ship itself on a beat
        val on = ceil(from)
        val until = maxOf(on, hits.last().first)
        return Threat(
            x = (left + right) / 2,
            reach = (right - left) / 2 + ENEMY_REACH,
            from = on,
            until = until,
            lead = on - from,
            enemies = group
        )
    }

    private fun diveAndReturn(enemy: Enemy) {
        enemy.flights = listOf(
            Flight(
                places = loopDive(
                    from = placeOf(enemy),
                    side = sideOf(enemy),
                    target = shipX,
                    home = enemy.slot
                ),
                start = beat,
                end = beat + beatsIn(LOOP_SECONDS)
            )
        )
    }

    private fun beamThreat(
        x: Float,
        beam: ClosedFloatingPointRange<Float>,
        enemies: List<Enemy>,
    ) = Threat(
        x = x,
        reach = BEAM_WIDTH,
        // It takes a beat to get down to the ship
        from = beam.start + 1,
        until = beam.endInclusive - 1,
        enemies = enemies
    )

    private fun castBeam(boss: Enemy) {
        val side = sideOf(boss)
        val from = beat + beatsIn(APPROACH_SECONDS)
        val until = from + beatsIn(BEAM_SECONDS).coerceAtLeast(3)
        val beam = from..until
        val threat = route.aimAtShip {
            beamThreat(
                x = it.coerceIn(
                    minimumValue = BEAM_WIDTH + 10,
                    maximumValue = FIELD_WIDTH - BEAM_WIDTH - 10
                ),
                beam = beam,
                enemies = listOf(boss)
            )
        } ?: return
        val hover = Place(
            x = threat.x,
            y = HOVER_Y
        )
        boss.beam = beam
        boss.flights = listOf(
            Flight(
                places = approach(
                    from = placeOf(boss),
                    side = side,
                    hover = hover
                ),
                start = beat,
                end = from
            ),
            Flight(
                places = listOf(hover, hover),
                start = from,
                end = until
            ),
            Flight(
                places = listOf(
                    hover,
                    Place(
                        x = (hover.x + boss.slot.x) / 2 - side * 30,
                        y = 170f
                    ),
                    boss.slot
                ),
                start = until,
                end = until + beatsIn(ENTER_SECONDS)
            )
        )
    }

    private fun placeOf(enemy: Enemy) = Place(
        x = enemy.x,
        y = enemy.y
    )

    private fun sideOf(enemy: Enemy) = if (enemy.x < FIELD_WIDTH / 2) {
        -1
    } else {
        1
    }

    /**
     * Every bar or two at first, later also within a bar; half as often in quiet parts.
     */
    private fun isAttackBeat(bar: Bar): Boolean {
        val every = (BAR - wave / 2).coerceAtLeast(1) * if (energyAt(beat) < 0.4f) {
            2
        } else {
            1
        }
        return if (every < BAR) {
            bar.beat % every == 0
        } else {
            bar.beat == 0 && bar.number % (every.toFloat() / BAR).roundToInt() == 0
        }
    }

    /**
     * A beam that reaches the ship takes it up to the boss.
     */
    private fun capture() {
        if (isSafe || isOver || isDouble || ships < 2) {
            return
        }
        val boss = enemies.firstOrNull {
            it.burstsAt == null && it.beamAt(beat) == 1f && abs(it.x - shipX) < BEAM_WIDTH
        } ?: return
        boss.captive = Captive(
            fromX = shipX,
            start = beat,
            end = beat + beatsIn(CAPTURE_SECONDS)
        )
        lose()
    }

    private fun shoot() {
        secondsSinceShot = 0f
        // To the formation's top row in a little less than a beat, so what it hits there bursts on the next one
        val speedY = -(SHIP_Y - TOP_ROW_Y) / (0.9f * beatSeconds().coerceIn(0.35f..0.7f))
        val offsets = when (weapon) {
            0 -> listOf(0f)
            1 -> listOf(-7f, 7f)
            2 -> listOf(-7f, 7f, -14f, 14f)
            else -> listOf(-7f, 7f, -14f, 14f, -21f, 21f)
        }
        val ships = if (isDouble) {
            listOf(-DOUBLE_GAP, DOUBLE_GAP)
        } else {
            listOf(0f)
        }
        ships.flatMap { ship ->
            offsets.map {
                ship to it
            }
        }.forEach { [ship, it] ->
            shots += Flying(
                x = shipX + ship + it,
                y = SHIP_Y - 14,
                // The inner two go straight up
                speedX = (it - 7 * it.sign) * -speedY / 60,
                speedY = speedY
            )
        }
    }

    /**
     * Drops bombs that arrive on the sound some beats ahead, if it is strong enough: more of them count as strong in
     * loud parts and later waves.
     */
    private fun dropBombs(isBeat: Boolean) {
        val arrival = beat + beatsIn(BOMB_SECONDS)
        val accent = accent(arrival)
        val least = 100 - 5 * wave - 45 * energyAt(arrival) + if (isBeat) {
            0
        } else {
            25
        }
        // In a song that is loud all the time, every sound would do
        val most = (2 + 2f * energyAt(arrival) + wave / 2f).toInt()
        val bombs = falling.count {
            it.drop == Drop.Bomb && it.left > 0
        }
        if (accent < least.coerceAtLeast(45f) || bombs >= most) {
            return
        }
        enemies.filter {
            it.y in 0f..SHIP_Y - 120 && it.burstsAt == null && !it.isPassing && it.beam == null
        }.shuffled(random).asSequence().mapNotNull { enemy ->
            route.aim(
                fromX = enemy.x,
                reach = BOMB_REACH,
                at = arrival
            )?.let {
                enemy to it
            }
        }.take(1 + wave / 6).forEach { [enemy, x] ->
            falling += Falling(
                drop = Drop.Bomb,
                fromX = enemy.x,
                fromY = enemy.y + 10,
                toX = x,
                start = beat,
                arrival = arrival
            )
            route.threats += Threat(
                x = x,
                reach = BOMB_REACH,
                from = arrival
            )
        }
    }

    private fun hitEnemies() {
        shots.removeAll { shot ->
            val hit = enemies.firstOrNull {
                it.burstsAt == null && abs(it.x - shot.x) < 12 && abs(it.y - shot.y) < 12
            }
            hit?.let {
                strike(
                    enemy = it,
                    shot = shot
                )
            }
            hit != null
        }
    }

    /**
     * What the eye takes as the shot's doing must happen at once; the burst on the beat comes on top.
     */
    private fun strike(
        enemy: Enemy,
        shot: Flying,
    ) {
        val aside = enemy.x - shot.x
        enemy.secondsSinceHit = 0f
        // Off the hull, back to where the shot came from
        burst(
            x = shot.x,
            y = enemy.y + 8,
            push = Place(
                x = 0f,
                y = 60f
            ),
            seconds = 0.3f
        )
        if (--enemy.hitsLeft == 0) {
            enemy.push = Place(
                x = 5 * aside + shot.speedX / 4,
                y = -PUSH_SPEED
            )
            enemy.spin = SPIN_SPEED * if (abs(aside) < 4) {
                4 * sideOf(enemy).toFloat()
            } else {
                aside
            }
            enemy.beam = null
            enemy.burstsAt = nextQuarter()
        }
    }

    private fun nextQuarter() = ceil(beat * 4) / 4

    private fun destroy(enemy: Enemy) {
        enemies -= enemy
        wrecks += enemy
        // The formation gives way and comes back by itself
        enemies.forEach {
            val away = hypot(it.x - enemy.x, it.y - enemy.y)
            if (!it.isFlying && it.burstsAt == null && away in 1f..SHOCK_REACH) {
                val shock = SHOCK * (1 - away / SHOCK_REACH) / away
                it.x += (it.x - enemy.x) * shock
                it.y += (it.y - enemy.y) * shock
            }
        }
        addPoints(
            enemy.kind.points * if (enemy.isFlying) {
                2
            } else {
                1
            }
        )
        burst(
            x = enemy.x,
            y = enemy.y,
            push = enemy.push,
            kind = enemy.kind
        )
        kills++
        killsUnhurt++
        val drop = when {
            enemy.captive != null -> Drop.Ship
            ships < SHIPS && killsUnhurt >= KILLS_PER_LIFE -> Drop.Life
            kills % KILLS_PER_UPGRADE == 0 && weapon < BEST_WEAPON -> Drop.Upgrade
            else -> Drop.Note
        }
        if (drop == Drop.Life) {
            killsUnhurt = 0
        }
        val step = route.show(
            fromX = enemy.x,
            soonest = ceil(beat) + beatsIn(NOTE_SECONDS),
            isRare = drop != Drop.Note
        ) ?: return
        falling += Falling(
            drop = drop,
            fromX = enemy.x,
            fromY = enemy.y,
            toX = step.x,
            start = beat,
            arrival = step.beat,
            step = step
        )
    }

    private fun land(item: Falling) {
        when (item.drop) {
            Drop.Bomb -> hit()
            Drop.Note -> {
                notes++
                multiplier = (1 + notes / NOTES_PER_MULTIPLIER).coerceAtMost(BEST_MULTIPLIER)
                addPoints(20)
            }

            Drop.Upgrade -> weapon = (weapon + 1).coerceAtMost(BEST_WEAPON)
            Drop.Ship -> isDouble = true
            Drop.Life -> {
                ships = (ships + 1).coerceAtMost(SHIPS)
                secondsSinceHealed = 0f
            }
        }
        if (item.drop != Drop.Bomb) {
            burst(
                x = item.x,
                y = SHIP_Y
            )
        }
    }

    private fun addPoints(points: Int) {
        if (!isSelfPlaying) {
            score += points * multiplier
        }
    }

    /**
     * How far [x] is from the ship, or from the nearer half of a double one.
     */
    private fun gapTo(x: Float) = if (isDouble) {
        abs(abs(x - shipX) - DOUBLE_GAP)
    } else {
        abs(x - shipX)
    }

    private fun isNearShip(item: Falling) = gapTo(item.toX) < if (item.drop == Drop.Bomb) {
        BOMB_REACH
    } else {
        26f
    }

    private fun hitShip() {
        if (isSafe || isOver) {
            return
        }
        enemies.firstOrNull {
            it.burstsAt == null && gapTo(it.x) < ENEMY_REACH && abs(it.y - SHIP_Y) < ENEMY_REACH
        }?.let {
            destroy(it)
            hit()
        }
    }

    private fun hit() {
        if (isSafe) {
            return
        }
        burst(
            x = shipX,
            y = SHIP_Y
        )
        lose()
    }

    private fun lose() {
        // A double ship loses one half
        if (isDouble) {
            isDouble = false
        } else {
            ships--
        }
        weapon = (weapon - 1).coerceAtLeast(0)
        notes = 0
        killsUnhurt = 0
        multiplier = 1
        safeSeconds = SAFE_SECONDS
        isOver = ships == 0
        onHit()
    }

    private fun burst(
        x: Float,
        y: Float,
        push: Place = Place(
            x = 0f,
            y = 0f
        ),
        kind: Kind? = null,
        seconds: Float = 0.5f,
    ) {
        repeat(10) {
            val angle = random.nextFloat() * 2 * PI.toFloat()
            val speed = 30 + random.nextFloat() * 70
            sparks += Flying(
                x = x,
                y = y,
                speedX = push.x + cos(angle) * speed,
                speedY = push.y + sin(angle) * speed,
                secondsLeft = seconds,
                kind = kind
            )
        }
    }

    /**
     * How strong the sound on [beat] is, 0 to 100.
     */
    fun accent(beat: Float) = rhythm.accents.getOrElse((beat * TICKS).roundToInt() + ticksAhead) {
        0
    }

    private fun songBeat(beat: Float) = floor(beat + ticksAhead / TICKS).toInt()

    /**
     * How loud and busy the song is there, 0 to 1.
     */
    fun energyAt(beat: Float) = rhythm.energies.getOrElse(songBeat(beat)) {
        0
    } / 100f

    private fun beatSeconds() = rhythm.lengthMs(songBeat(beat).coerceAtLeast(0)).toFloat() / 1000

    /**
     * How long it is until [beat] in the song's tempo.
     */
    fun secondsTo(beat: Float) = (beat - this.beat) * beatSeconds()

    /**
     * The beat in [seconds] from now.
     */
    fun beatIn(seconds: Float) = beat + seconds / beatSeconds()

    /**
     * The whole beats nearest to [seconds].
     */
    fun beatsIn(seconds: Float) = (seconds / beatSeconds()).roundToInt().coerceAtLeast(1)
}
