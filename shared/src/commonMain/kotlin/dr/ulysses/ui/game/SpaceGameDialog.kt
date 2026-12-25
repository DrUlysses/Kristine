package dr.ulysses.ui.game

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.*
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import dr.ulysses.api.internal.LibraryClient
import dr.ulysses.api.internal.isRemote
import dr.ulysses.entities.*
import dr.ulysses.network.NetworkManager
import dr.ulysses.player.Player
import dr.ulysses.theme.AppTheme
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.random.Random
import kotlin.time.Duration.Companion.seconds

/**
 * A dialog as large as the window, also behind Android's system bars.
 */
internal expect val fullScreenDialog: DialogProperties

// After a longer break the game goes on where it was, instead of catching up
private const val LONGEST_FRAME_SECONDS = 0.05f

// How long the end of a game nobody steers stays on the screen
private const val NEXT_GAME_SECONDS = 4

private const val SECONDS_BEFORE_BETTER = 3

/**
 * The hidden game over the whole app, played to the current song; see [SpaceGame].
 */
@Composable
fun SpaceGameDialog(onClose: () -> Unit) = Dialog(
    onDismissRequest = onClose,
    properties = fullScreenDialog
) {
    AppTheme(
        darkTheme = true
    ) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLowest,
            modifier = Modifier.fillMaxSize()
        ) {
            SpaceGameContent(onClose)
        }
    }
}

@Composable
private fun SpaceGameContent(onClose: () -> Unit) {
    val haptics = LocalHapticFeedback.current
    val game = remember {
        lateinit var game: SpaceGame

        // Nothing the player did while the ship steers itself
        fun vibrate(type: HapticFeedbackType) {
            if (!game.isSelfPlaying) {
                haptics.performHapticFeedback(type)
            }
        }
        game = SpaceGame(
            onSuccess = {
                vibrate(
                    if (it) {
                        HapticFeedbackType.SegmentTick
                    } else {
                        HapticFeedbackType.SegmentFrequentTick
                    }
                )
            },
            // Several pulses, unlike the single ticks above
            onHit = {
                vibrate(HapticFeedbackType.Reject)
            }
        )
        game
    }
    val player = Player.state
    val song = player.currentSong
    var clock by remember(song?.path) {
        mutableStateOf<BeatClock?>(null)
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(song?.path) {
        if (song == null) {
            return@LaunchedEffect
        }
        val rhythm = rhythmOf(song)
        game.play(rhythm)
        val running = BeatClock(rhythm)
        clock = running
        if (rhythm.bars.isNotEmpty()) {
            return@LaunchedEffect
        }
        // Not for songs that are only skipped
        delay(SECONDS_BEFORE_BETTER.seconds)
        // Android stops apps that calculate in the background
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            betterRhythmOf(song)?.let {
                running.switchTo(it)
                game.switchTo(
                    rhythm = it,
                    beat = running.beat,
                    ticksAhead = running.ticksAhead
                )
                this@LaunchedEffect.cancel()
            }
        }
    }

    // The server's queue window has whole seconds only, too coarse for a beat
    LaunchedEffect(
        key1 = song?.path,
        key2 = player.isPlaying,
        key3 = player.isRemotePlaying
    ) {
        while (player.isRemotePlaying) {
            NetworkManager.askPosition()
            delay(1.seconds)
        }
    }

    var best by remember {
        mutableIntStateOf(0)
    }
    LaunchedEffect(Unit) {
        best = SettingsRepository.get(SettingKey.GameBestScore)?.value?.toIntOrNull() ?: 0
        snapshotFlow {
            game.score
        }.collect {
            if (it > best) {
                best = it
                SettingsRepository.upsert(
                    Setting(
                        key = SettingKey.GameBestScore,
                        value = it.toString()
                    )
                )
            }
        }
    }

    val heldKeys = remember {
        mutableSetOf<Key>()
    }
    val isFocused = LocalWindowInfo.current.isWindowFocused
    LaunchedEffect(isFocused) {
        // Their release goes to the other window
        heldKeys.clear()
    }
    var isTouched by remember {
        mutableStateOf(false)
    }

    LaunchedEffect(
        key1 = game.isOver,
        key2 = player.isPlaying
    ) {
        if (game.isOver && game.isSelfPlaying && player.isPlaying) {
            delay(NEXT_GAME_SECONDS.seconds)
            game.restart(
                isSelfPlaying = true
            )
        }
    }

    val isRunning = player.isPlaying && !game.isOver
    val focus = remember {
        FocusRequester()
    }
    LaunchedEffect(isRunning) {
        // A button that disappears takes the focus with it
        focus.requestFocus()
    }

    // Read only while drawing, so a frame draws again but composes nothing
    val frame = remember {
        mutableLongStateOf(0)
    }
    LaunchedEffect(
        key1 = isRunning,
        key2 = clock
    ) {
        val running = clock.takeIf {
            isRunning
        } ?: return@LaunchedEffect
        var before = withFrameNanos {
            it
        }
        while (true) {
            withFrameNanos { now ->
                val seconds = (now - before) / 1e9f
                before = now
                running.moveTo(
                    positionMs = Player.soundPositionMs(),
                    seconds = seconds,
                    onTick = game::onTick
                )
                game.update(
                    seconds = seconds.coerceAtMost(LONGEST_FRAME_SECONDS),
                    direction = heldKeys.direction(),
                    isTouched = isTouched,
                    beat = running.beat
                )
                frame.longValue = now
            }
        }
    }

    val glow = MaterialTheme.colorScheme.primaryContainer
    val hitGlow = MaterialTheme.colorScheme.errorContainer
    var fieldWidth by remember {
        mutableIntStateOf(1)
    }
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        modifier = Modifier
            .fillMaxSize()
            // Brighter in loud parts, red when the ship was hit
            .drawBehind {
                frame.longValue
                drawRect(
                    brush = Brush.verticalGradient(
                        0.3f to Color.Transparent,
                        1f to lerp(
                            start = glow,
                            stop = hitGlow,
                            fraction = game.pain
                        ).copy(
                            alpha = maxOf(0.5f * game.energy, 0.5f * game.pain)
                        )
                    )
                )
            }.focusRequester(focus)
            .onPreviewKeyEvent { event ->
                val isPress = event.type == KeyEventType.KeyDown && heldKeys.add(event.key)
                if (event.type == KeyEventType.KeyUp) {
                    heldKeys -= event.key
                }
                if (isPress && event.key == Key.Spacebar) {
                    if (game.isOver) {
                        game.restart()
                    } else {
                        Player.onPlayOrPauseCommand()
                    }
                }
                event.key in LEFT_KEYS || event.key in RIGHT_KEYS || event.key == Key.Spacebar
            }.focusable()
            // Also a finger that rests, which is no drag
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        isTouched = awaitPointerEvent(PointerEventPass.Initial).changes.any {
                            it.pressed
                        }
                    }
                }
            }
            // Anywhere on the screen, so the finger needn't cover the ship
            .pointerInput(Unit) {
                detectDragGestures { change, dragged ->
                    change.consume()
                    if (isRunning(game)) {
                        game.moveShip(dragged.x * FIELD_WIDTH / fieldWidth)
                    }
                }
            }.windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(8.dp)
    ) {
        Header(
            game = game,
            best = best,
            isPlaying = player.isPlaying,
            onClose = onClose
        )
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier.weight(1f).fillMaxWidth()
        ) {
            Field(
                game = game,
                frame = frame,
                modifier = Modifier
                    .aspectRatio(FIELD_WIDTH / FIELD_HEIGHT)
                    .onSizeChanged {
                        fieldWidth = it.width.coerceAtLeast(1)
                    }.alpha(
                        // Behind a message
                        if (isRunning && clock != null) {
                            1f
                        } else {
                            0.3f
                        }
                    )
            )
            when {
                game.isOver -> Message(
                    title = "Game over",
                    text = "Score ${game.score}, best $best",
                    button = "Play again",
                    onClick = {
                        game.restart()
                    }
                )

                song == null -> Message("Nothing playing")
                !player.isPlaying -> Message(
                    title = "Paused",
                    button = "Play",
                    onClick = Player::onPlayOrPauseCommand
                )

                clock == null -> Message("Finding the beat…")
            }
        }
    }
}

private fun isRunning(game: SpaceGame) = Player.state.isPlaying && !game.isOver

@Composable
private fun Header(
    game: SpaceGame,
    best: Int,
    isPlaying: Boolean,
    onClose: () -> Unit,
) = Row(
    verticalAlignment = Alignment.CenterVertically,
    modifier = Modifier.widthIn(max = 480.dp).fillMaxWidth()
) {
    Column(
        modifier = Modifier.weight(1f).padding(start = 8.dp)
    ) {
        Text(
            text = "Score ${game.score}" + if (game.multiplier > 1) {
                " · ×${game.multiplier}"
            } else {
                ""
            },
            style = MaterialTheme.typography.titleMedium
        )
        Text(
            text = if (game.isSelfPlaying) {
                "Self-play until you steer"
            } else {
                "Best $best"
            },
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    Lives(game.ships)
    IconButton(
        onClick = Player::onPlayOrPauseCommand
    ) {
        Icon(
            imageVector = if (isPlaying) {
                Icons.Rounded.Pause
            } else {
                Icons.Rounded.PlayArrow
            },
            contentDescription = if (isPlaying) {
                "Pause the music and the game"
            } else {
                "Play"
            }
        )
    }
    IconButton(
        onClick = onClose
    ) {
        Icon(
            imageVector = Icons.Rounded.Close,
            contentDescription = "Close the game"
        )
    }
}

/**
 * One ship per life. A lost one turns red and goes, and its place stays; the last one is red.
 */
@Composable
private fun Lives(ships: Int) = Row(
    horizontalArrangement = Arrangement.spacedBy(4.dp),
    modifier = Modifier.padding(horizontal = 8.dp).clearAndSetSemantics {
        contentDescription = "$ships of $SHIPS lives left"
    }
) {
    val colors = MaterialTheme.colorScheme
    repeat(SHIPS) {
        val isLeft = it < ships
        val part by animateFloatAsState(
            targetValue = if (isLeft) {
                1f
            } else {
                0f
            },
            animationSpec = if (isLeft) {
                spring(Spring.DampingRatioMediumBouncy)
            } else {
                tween(900)
            }
        )
        val color by animateColorAsState(
            if (isLeft && ships > 1) {
                colors.primary
            } else {
                colors.error
            }
        )
        Canvas(
            modifier = Modifier.size(30.dp)
        ) {
            scale(
                scale = size.width / 30,
                pivot = Offset.Zero
            ) {
                drawShape(
                    shape = SHIP,
                    x = 15f,
                    y = 16.5f,
                    color = colors.surfaceContainerHighest
                )
                drawShape(
                    shape = SHIP,
                    x = 15f,
                    y = 16.5f,
                    color = color.copy(
                        alpha = part.coerceIn(
                            minimumValue = 0f,
                            maximumValue = 1f
                        )
                    ),
                    size = if (isLeft) {
                        part
                    } else {
                        // Bursts instead of shrinking
                        1.5f - 0.5f * part
                    }
                )
            }
        }
    }
}

@Composable
private fun Message(
    title: String,
    text: String? = null,
    button: String? = null,
    onClick: () -> Unit = {},
) = Column(
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(12.dp)
) {
    Text(
        text = title,
        style = MaterialTheme.typography.headlineMedium
    )
    if (text != null) {
        Text(text)
    }
    if (button != null) {
        Button(
            onClick = onClick
        ) {
            Text(button)
        }
    }
}

@Composable
private fun Field(
    game: SpaceGame,
    frame: LongState,
    modifier: Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Canvas(
        modifier = modifier.clipToBounds()
    ) {
        // Read to draw each frame
        frame.longValue
        scale(
            scale = size.width / FIELD_WIDTH,
            pivot = Offset.Zero
        ) {
            // A boss takes the whole field with it for a moment
            val kick = game.wrecks.maxOfOrNull {
                if (it.kind == Kind.Boss) {
                    1 - it.secondsSinceBurst / 0.2f
                } else {
                    0f
                }
            } ?: 0f
            drawContext.transform.translate(
                top = -5 * kick.coerceAtLeast(0f)
            )
            STARS.forEach { [x, y, speed] ->
                drawCircle(
                    color = colors.outlineVariant,
                    radius = speed / 12,
                    center = Offset(
                        x = x,
                        y = (y + game.distance * speed) % FIELD_HEIGHT
                    )
                )
            }
            // A new part of the song
            if (game.section > 0 && game.sectionAge < 2) {
                drawCircle(
                    color = colors.primary.copy(alpha = 0.4f * (1 - game.sectionAge / 2)),
                    radius = 20 + 200 * game.sectionAge,
                    center = Offset(
                        x = game.shipX,
                        y = SHIP_Y
                    ),
                    style = Stroke(2f)
                )
            }
            game.enemies.forEach {
                drawEnemy(
                    enemy = it,
                    game = game,
                    colors = colors
                )
            }
            game.wrecks.forEach {
                drawWreck(
                    enemy = it,
                    game = game,
                    colors = colors
                )
            }
            if (!game.isOver) {
                val places = if (game.isDouble) {
                    listOf(game.shipX - DOUBLE_GAP, game.shipX + DOUBLE_GAP)
                } else {
                    listOf(game.shipX)
                }
                places.forEach {
                    drawShape(
                        shape = SHIP,
                        x = it,
                        // Every shot kicks it back a little
                        y = SHIP_Y + 4 * game.shotGlow(),
                        color = lerp(
                            start = colors.primary,
                            stop = colors.error,
                            fraction = game.pain
                        ).copy(
                            alpha = if (game.isSafe) {
                                0.4f + 0.6f * game.pain
                            } else {
                                1f
                            }
                        ),
                        // Two fit side by side
                        width = if (game.isDouble) {
                            0.8f
                        } else {
                            1f
                        }
                    )
                    drawCircle(
                        color = colors.onSurface,
                        radius = 6 * game.shotGlow(),
                        center = Offset(
                            x = it,
                            y = SHIP_Y - 14
                        )
                    )
                }
            }
            if (game.hasNewLives) {
                drawLives(
                    game = game,
                    colors = colors
                )
            }
            if (game.pain > 0) {
                drawCircle(
                    color = colors.error.copy(alpha = game.pain),
                    radius = 14 + 90 * (1 - game.pain),
                    center = Offset(
                        x = game.shipX,
                        y = SHIP_Y
                    ),
                    style = Stroke(1 + 5 * game.pain)
                )
            }
            game.shots.forEach {
                drawStreak(
                    flying = it,
                    color = colors.primary,
                    length = 22f,
                    width = 5f
                )
                drawStreak(
                    flying = it,
                    color = colors.onSurface,
                    length = 16f,
                    width = 2f
                )
            }
            // Bombs on top, nothing may hide them
            game.falling.sortedBy {
                it.drop == Drop.Bomb
            }.forEach {
                drawFalling(
                    item = it,
                    colors = colors
                )
            }
            game.sparks.forEach {
                drawStreak(
                    flying = it,
                    color = it.kind?.let { kind ->
                        colors.of(
                            kind = kind,
                            section = game.section
                        ).first
                    } ?: colors.onSurface,
                    length = 20 * it.secondsLeft,
                    width = 8 * it.secondsLeft
                )
            }
        }
    }
}

/**
 * 1 when the ship just shot, gone in a tenth of a second.
 */
private fun SpaceGame.shotGlow() = (1 - secondsSinceShot / 0.1f).coerceAtLeast(0f)

/**
 * A line behind [flying], along its way.
 */
private fun DrawScope.drawStreak(
    flying: Flying,
    color: Color,
    length: Float,
    width: Float,
) {
    val part = length / hypot(flying.speedX, flying.speedY).coerceAtLeast(1f)
    drawLine(
        color = color,
        start = Offset(
            x = flying.x,
            y = flying.y
        ),
        end = Offset(
            x = flying.x - flying.speedX * part,
            y = flying.y - flying.speedY * part
        ),
        strokeWidth = width,
        cap = StrokeCap.Round
    )
}

/**
 * The wings' and the body's color: none of the ship's; with each part of the song they change places.
 */
private fun ColorScheme.of(
    kind: Kind,
    section: Int,
): Pair<Color, Color> {
    val kindColors = listOf(error, tertiary, YELLOW)
    val i = kind.ordinal + section
    return kindColors[i % kindColors.size] to kindColors[(i + 1) % kindColors.size]
}

private fun DrawScope.drawEnemy(
    enemy: Enemy,
    game: SpaceGame,
    colors: ColorScheme,
) {
    val beam = enemy.beamAt(game.beat)
    if (beam > 0) {
        drawBeam(
            enemy = enemy,
            reach = beam,
            beat = game.beat,
            color = colors.primary
        )
    }
    val [wings, body] = colors.of(
        kind = enemy.kind,
        section = game.section
    )
    // Lit up where a shot hit, and thrown up by it, for a moment
    val lit = (1 - enemy.secondsSinceHit / 0.12f).coerceAtLeast(0f)
    val y = enemy.y - 7 * lit
    val look = LOOKS.getValue(enemy.kind)
    // Largest on the beat, more so on a strong one
    val size = 1 + 0.3f * game.pulse
    drawShape(
        shape = look.wings,
        x = enemy.x,
        y = y,
        color = lerp(
            // A boss that takes one more shot
            start = if (enemy.kind == Kind.Boss && enemy.hitsLeft == 1 && !enemy.isPassing) {
                colors.outline
            } else {
                wings
            },
            stop = colors.onSurface,
            fraction = lit
        ),
        size = size,
        // Open on the beat
        width = 0.85f + 0.15f * cos(2 * PI * game.beat).toFloat(),
        angle = enemy.angle
    )
    drawShape(
        shape = look.body,
        x = enemy.x,
        y = y,
        color = lerp(
            start = body,
            stop = colors.onSurface,
            fraction = lit
        ),
        size = size,
        angle = enemy.angle
    )
    enemy.captive?.let {
        val risen = it.risenAt(game.beat)
        drawShape(
            shape = SHIP,
            x = it.fromX + (enemy.x - it.fromX) * risen,
            y = SHIP_Y + (enemy.y - 24 - SHIP_Y) * risen,
            color = colors.primary.copy(alpha = 0.7f),
            size = 0.8f,
            // Two turns on the way up
            angle = 720 * risen
        )
    }
}

/**
 * Its wings and its body fly apart the way the shot went, behind a ring.
 */
private fun DrawScope.drawWreck(
    enemy: Enemy,
    game: SpaceGame,
    colors: ColorScheme,
) {
    val [wings, body] = colors.of(
        kind = enemy.kind,
        section = game.section
    )
    val look = LOOKS.getValue(enemy.kind)
    val age = enemy.secondsSinceBurst / WRECK_SECONDS
    val alpha = 0.9f * (1 - age)
    // Fast at first
    val apart = 1 - (1 - age) * (1 - age)
    val scale = if (enemy.kind == Kind.Boss) {
        1.5f
    } else {
        1f
    }
    val wave = (2 * age).coerceAtMost(1f)
    drawCircle(
        color = wings.copy(alpha = 1 - wave),
        radius = scale * (12 + 34 * wave),
        center = Offset(
            x = enemy.x,
            y = enemy.y
        ),
        style = Stroke(5 * (1 - wave))
    )
    listOf(-1f, 1f).forEach {
        drawShape(
            shape = look.wing,
            x = enemy.x + it * 30 * scale * apart,
            y = enemy.y + 6 * apart,
            color = wings.copy(alpha = alpha),
            size = 1.2f,
            width = it,
            angle = enemy.angle + it * 260 * apart
        )
    }
    drawShape(
        shape = look.body,
        x = enemy.x,
        y = enemy.y - 14 * apart,
        color = body.copy(alpha = alpha),
        size = 1.2f,
        angle = enemy.angle - 180 * apart
    )
}

/**
 * Down from [enemy], with rings that sink to the ship, one per half beat.
 */
private fun DrawScope.drawBeam(
    enemy: Enemy,
    reach: Float,
    beat: Float,
    color: Color,
) {
    val top = enemy.y + 12
    val length = (SHIP_Y + 14 - top) * reach

    fun halfWidth(part: Float) = 6 + (BEAM_WIDTH - 6) * part
    drawPath(
        path = Path().apply {
            moveTo(enemy.x - halfWidth(0f), top)
            lineTo(enemy.x + halfWidth(0f), top)
            lineTo(enemy.x + halfWidth(reach), top + length)
            lineTo(enemy.x - halfWidth(reach), top + length)
            close()
        },
        color = color.copy(alpha = 0.18f)
    )
    repeat(6) {
        val part = (it / 6f + beat / 3).mod(1f) * reach
        drawLine(
            color = color.copy(alpha = 0.6f),
            start = Offset(
                x = enemy.x - halfWidth(part),
                y = top + (SHIP_Y + 14 - top) * part
            ),
            end = Offset(
                x = enemy.x + halfWidth(part),
                y = top + (SHIP_Y + 14 - top) * part
            ),
            strokeWidth = 1.5f
        )
    }
}

/**
 * The lives after one was lost or came back, right below the ship, where the player looks.
 */
private fun DrawScope.drawLives(
    game: SpaceGame,
    colors: ColorScheme,
) = repeat(SHIPS) {
    drawShape(
        shape = SHIP,
        x = game.shipX.coerceIn(
            minimumValue = 28f,
            maximumValue = FIELD_WIDTH - 28
        ) + (it - (SHIPS - 1) / 2f) * 17,
        y = SHIP_Y + 25,
        color = when {
            it >= game.ships -> colors.surfaceContainerHighest
            game.ships == 1 -> colors.error
            else -> colors.primary
        },
        size = 0.5f
    )
}

private fun DrawScope.drawFalling(
    item: Falling,
    colors: ColorScheme,
) {
    if (item.drop == Drop.Bomb) {
        drawCircle(
            color = colors.error,
            radius = 3.5f,
            center = Offset(
                x = item.x,
                y = item.y
            )
        )
        return
    }
    val color = if (item.drop == Drop.Note) {
        colors.tertiary
    } else {
        colors.primary
    }
    if (item.drop == Drop.Upgrade) {
        drawUpgrade(
            item = item,
            colors = colors
        )
    } else {
        drawShape(
            shape = when (item.drop) {
                Drop.Note -> NOTE
                Drop.Ship -> SHIP
                else -> PLUS
            },
            x = item.x,
            y = item.y,
            color = color
        )
    }
    // Closes in on where it lands, until the beat it does
    if (item.left in 0f..1f) {
        drawCircle(
            color = color.copy(alpha = 0.6f * (1 - item.left)),
            radius = 10 + 24 * item.left,
            center = Offset(
                x = item.toX,
                y = SHIP_Y
            ),
            style = Stroke(1.5f)
        )
    }
}

/**
 * A capsule with a spread of the ship's own shots, as nothing else on the field looks like.
 */
private fun DrawScope.drawUpgrade(
    item: Falling,
    colors: ColorScheme,
) = translate(
    left = item.x,
    top = item.y
) {
    drawCircle(
        color = colors.surfaceContainerHighest,
        radius = 13f,
        center = Offset.Zero
    )
    drawCircle(
        color = colors.onSurface,
        radius = 13f,
        center = Offset.Zero,
        style = Stroke(1.5f)
    )
    listOf(-1, 0, 1).forEach {
        listOf(colors.primary to 3.5f, colors.onSurface to 1.2f).forEach { [color, width] ->
            drawLine(
                color = color,
                start = Offset(
                    x = it * 5f,
                    y = 3f + abs(it) * 3
                ),
                end = Offset(
                    x = it * 7.5f,
                    y = -8f + abs(it) * 6
                ),
                strokeWidth = width,
                cap = StrokeCap.Round
            )
        }
    }
}

private fun DrawScope.drawShape(
    shape: Path,
    x: Float,
    y: Float,
    color: Color,
    size: Float = 1f,
    width: Float = 1f,
    angle: Float = 0f,
) = translate(
    left = x,
    top = y
) {
    rotate(
        degrees = angle,
        pivot = Offset.Zero
    ) {
        scale(
            scaleX = size * width,
            scaleY = size,
            pivot = Offset.Zero
        ) {
            drawPath(
                path = shape,
                color = color
            )
        }
    }
}

/**
 * The rhythm of [song] from the connected server, which has the file, or from this device's copy.
 */
private suspend fun rhythmOf(song: Song): Rhythm = if (isRemote) {
    LibraryClient.rhythm(song.path) ?: SongRepository.findMatch(song)?.let {
        SongRhythms.of(it.path)
    }
} else {
    SongRhythms.of(song.path)
}?.takeIf {
    it.beats.isNotEmpty()
} ?: Rhythm.STEADY

/**
 * As [rhythmOf], but the better beats, which may take a while; null when there are none.
 */
private suspend fun betterRhythmOf(song: Song): Rhythm? = if (isRemote) {
    LibraryClient.betterRhythm(song.path) ?: SongRepository.findMatch(song)?.let {
        SongRhythms.better(it.path)
    }
} else {
    SongRhythms.better(song.path)
}

private fun Set<Key>.direction(): Int {
    val left = any(LEFT_KEYS::contains)
    val right = any(RIGHT_KEYS::contains)
    return when {
        left == right -> 0
        left -> -1
        else -> 1
    }
}

private val LEFT_KEYS = setOf(Key.DirectionLeft, Key.A)
private val RIGHT_KEYS = setOf(Key.DirectionRight, Key.D)

// Each at x and y, with its speed: nearer ones are larger and faster
private val STARS = Random(1).let { random ->
    List(50) {
        Triple(
            first = random.nextFloat() * FIELD_WIDTH,
            second = random.nextFloat() * FIELD_HEIGHT,
            third = 6 + random.nextFloat() * 12
        )
    }
}

private val YELLOW = Color(0xFFFFD166)

private val SHIP = shape(0, -14, 4, -4, 13, 6, 13, 11, 4, 8, 0, 11, -4, 8, -13, 11, -13, 6, -4, -4)

/**
 * What a kind of enemy looks like: [wings] that beat, the right [wing] alone, and a [body].
 */
private class Look(
    val wings: Path,
    val wing: Path,
    val body: Path,
)

// Their noses point down
private val LOOKS = mapOf(
    Kind.Boss to Look(
        wings = symmetric(0, -4, 5, -12, 10, -14, 9, -6, 16, -4, 18, 5, 12, 13, 11, 5, 4, 3, 0, 5),
        wing = shape(0, -4, 5, -12, 10, -14, 9, -6, 16, -4, 18, 5, 12, 13, 11, 5, 4, 3, 0, 5),
        body = symmetric(0, -11, 4, -7, 6, 1, 3, 13, 0, 9)
    ),
    Kind.Escort to Look(
        wings = symmetric(0, -3, 7, -10, 13, -11, 13, -4, 7, 0, 12, 3, 11, 9, 6, 9, 0, 3),
        wing = shape(0, -3, 7, -10, 13, -11, 13, -4, 7, 0, 12, 3, 11, 9, 6, 9, 0, 3),
        body = symmetric(0, -8, 3, -6, 2, 6, 0, 11)
    ),
    Kind.Drone to Look(
        wings = symmetric(0, -4, 8, -10, 13, -8, 12, -3, 6, 2, 0, 2),
        wing = shape(0, -4, 8, -10, 13, -8, 12, -3, 6, 2, 0, 2),
        body = symmetric(0, -9, 3, -7, 5, 0, 3, 7, 0, 11)
    )
)
private val NOTE = shape(-1, 7, -7, 7, -7, 2, 1, 1, 1, -9, 8, -6, 8, -2, 3, -4, 3, 5)
private val PLUS = shape(-3, -9, 3, -9, 3, -3, 9, -3, 9, 3, 3, 3, 3, 9, -3, 9, -3, 3, -9, 3, -9, -3, -3, -3)

/**
 * The outline through [points], the right half from top to bottom, and their mirror image.
 */
private fun symmetric(vararg points: Int) = shape(
    *points,
    *points.toList().chunked(2).asReversed().flatMap { [x, y] ->
        listOf(-x, y)
    }.toIntArray()
)

/**
 * The outline through [points], x and y in turn, around its middle.
 */
private fun shape(vararg points: Int) = Path().apply {
    points.toList().chunked(2).forEachIndexed { i, [x, y] ->
        if (i == 0) {
            moveTo(
                x = x.toFloat(),
                y = y.toFloat()
            )
        } else {
            lineTo(
                x = x.toFloat(),
                y = y.toFloat()
            )
        }
    }
    close()
}
