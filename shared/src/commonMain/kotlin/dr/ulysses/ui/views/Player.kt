package dr.ulysses.ui.views

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.window.core.layout.WindowSizeClass
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import dr.ulysses.Platform
import dr.ulysses.entities.LyricLine
import dr.ulysses.entities.Lyrics
import dr.ulysses.entities.Song
import dr.ulysses.models.MainViewModel
import dr.ulysses.network.NetworkManager
import dr.ulysses.network.PlayOn
import dr.ulysses.platform
import dr.ulysses.player.Casting
import dr.ulysses.player.Player
import dr.ulysses.player.RepeatMode
import dr.ulysses.ui.elements.CastDialog
import dr.ulysses.ui.elements.canManageLibrary
import dr.ulysses.ui.elements.forgetCovers
import kotlinx.coroutines.delay
import kristine.shared.generated.resources.*
import org.jetbrains.compose.resources.stringResource
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/**
 * Bottom bar of the main screen; tapping it opens [NowPlaying].
 */
@Composable
fun Player(onOpen: () -> Unit) {
    val state = Player.state
    val song = state.currentSong
    val position by rememberPosition(
        song = song,
        isPlaying = state.isPlaying
    )

    Surface(
        tonalElevation = 3.dp,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(
                enabled = song != null,
                onClick = onOpen
            )
    ) {
        // The Surface reaches under the system's bar, the buttons don't
        Column(
            modifier = Modifier.windowInsetsPadding(WindowInsets.navigationBars)
        ) {
            LinearProgressIndicator(
                progress = {
                    progressOf(
                        position = position,
                        song = song
                    )
                },
                modifier = Modifier.fillMaxWidth().height(2.dp),
                drawStopIndicator = {},
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(
                    horizontal = 12.dp,
                    vertical = 8.dp
                )
            ) {
                SongArtwork(
                    song = song,
                    modifier = Modifier.size(48.dp)
                )
                Column(
                    Modifier.weight(1f).padding(
                        horizontal = 12.dp
                    )
                ) {
                    Text(
                        text = song?.title ?: "Nothing playing",
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (song != null) {
                        Text(
                            text = song.artist,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                IconButton(
                    onClick = Player::onPreviousCommand
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipPrevious,
                        contentDescription = stringResource(Res.string.previous)
                    )
                }
                FilledIconButton(
                    onClick = Player::onPlayOrPauseCommand
                ) {
                    Icon(
                        imageVector = if (state.isPlaying) {
                            Icons.Rounded.Pause
                        } else {
                            Icons.Rounded.PlayArrow
                        },
                        contentDescription = stringResource(Res.string.play_pause)
                    )
                }
                IconButton(
                    onClick = Player::onNextCommand
                ) {
                    Icon(
                        imageVector = Icons.Rounded.SkipNext,
                        contentDescription = stringResource(Res.string.next)
                    )
                }
            }
        }
    }
}

/**
 * The opened player: a pane at the window's end where there's room beside the lists ([isPane]), the whole screen in
 * windows wider than a phone held upright, otherwise a sheet that is pulled down to close.
 * @param onManageSong opens the tag editor for the current song
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NowPlaying(
    isPane: Boolean,
    onDismiss: () -> Unit,
    onManageSong: (Song) -> Unit,
    onPlayGame: () -> Unit,
) {
    if (isPane) {
        Surface(
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            modifier = Modifier.width(PLAYER_PANE_WIDTH).fillMaxHeight()
        ) {
            NowPlayingContent(
                isWide = false,
                onClose = onDismiss,
                onManageSong = onManageSong,
                onPlayGame = onPlayGame,
                modifier = Modifier.windowInsetsPadding(
                    WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical + WindowInsetsSides.End)
                )
            )
        }
        return
    }
    val isWide = currentWindowSizeClass().isWidthAtLeastBreakpoint(
        WindowSizeClass.WIDTH_DP_MEDIUM_LOWER_BOUND
    )
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberBottomSheetState(
            initialValue = SheetValue.Hidden,
            enabledValues = setOf(
                SheetValue.Hidden,
                SheetValue.Expanded
            )
        ),
        sheetMaxWidth = if (isWide) {
            Dp.Unspecified
        } else {
            BottomSheetDefaults.SheetMaxWidth
        },
        sheetGesturesEnabled = !isWide,
        shape = if (isWide) {
            RectangleShape
        } else {
            BottomSheetDefaults.ExpandedShape
        },
        // The handle would take height that landscape lacks
        dragHandle = if (isWide) {
            null
        } else {
            {
                BottomSheetDefaults.DragHandle()
            }
        },
    ) {
        NowPlayingContent(
            isWide = isWide,
            onClose = onDismiss.takeIf {
                isWide
            },
            onManageSong = onManageSong,
            onPlayGame = onPlayGame,
            modifier = if (isWide) {
                Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)
            } else {
                Modifier
            }
        )
    }
}

/**
 * @param isWide The artwork at the left and the rest beside it, instead of below
 * @param onClose Shows a close button, where there's no sheet to pull down
 */
@Composable
private fun NowPlayingContent(
    isWide: Boolean,
    onClose: (() -> Unit)?,
    onManageSong: (Song) -> Unit,
    onPlayGame: () -> Unit,
    modifier: Modifier,
) {
    val state = Player.state
    val song = state.currentSong
    var position by rememberPosition(
        song = song,
        isPlaying = state.isPlaying
    )
    val duration = song?.duration ?: 0
    val upNext = state.currentPlaylist.songs.drop(state.currentTrackNum + 1)
    var showLyrics by rememberSaveable {
        mutableStateOf(false)
    }
    val artwork = @Composable { size: Dp ->
        if (showLyrics && song != null) {
            LyricsView(
                song = song,
                modifier = Modifier.size(size)
            )
        } else {
            SongArtwork(
                song = song,
                // Holding it while a song plays opens the hidden game
                modifier = Modifier.size(size).pointerInput(Unit) {
                    detectTapGestures(
                        onLongPress = {
                            if (Player.state.isPlaying) {
                                onPlayGame()
                            }
                        }
                    )
                }
            )
        }
    }
    val closeButton = @Composable {
        if (onClose != null) {
            IconButton(
                onClick = onClose
            ) {
                Icon(
                    imageVector = Icons.Rounded.Close,
                    contentDescription = "Close the player"
                )
            }
        }
    }

    BoxWithConstraints(
        modifier = modifier
    ) {
        // The artwork gets the room the title and the buttons leave, so those stay in view on small phones
        val artworkSize = if (isWide) {
            minOf(
                a = maxHeight - 48.dp,
                b = maxWidth * 0.4f
            )
        } else {
            minOf(
                a = maxHeight - CONTROLS_HEIGHT,
                b = maxWidth - 48.dp
            )
        }.coerceIn(
            minimumValue = 120.dp,
            maximumValue = 360.dp
        )
        Row {
            if (isWide) {
                Box(
                    modifier = Modifier.padding(24.dp)
                ) {
                    artwork(artworkSize)
                }
            }
            LazyColumn(
                horizontalAlignment = Alignment.CenterHorizontally,
                contentPadding = PaddingValues(
                    start = if (isWide) {
                        0.dp
                    } else {
                        24.dp
                    },
                    top = if (isWide) {
                        16.dp
                    } else {
                        0.dp
                    },
                    end = 24.dp,
                    bottom = 24.dp
                ),
                modifier = Modifier.weight(1f)
            ) {
                if (!isWide) {
                    item {
                        Box(
                            contentAlignment = Alignment.CenterEnd,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            closeButton()
                        }
                        artwork(artworkSize)
                        Spacer(Modifier.height(24.dp))
                    }
                }

                item {
                    Row(
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            horizontalAlignment = if (isWide) {
                                Alignment.Start
                            } else {
                                Alignment.CenterHorizontally
                            },
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                text = song?.title ?: "Nothing playing",
                                style = MaterialTheme.typography.headlineSmall,
                                textAlign = if (isWide) {
                                    TextAlign.Start
                                } else {
                                    TextAlign.Center
                                },
                                maxLines = if (isWide) {
                                    1
                                } else {
                                    2
                                },
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (song != null) {
                                Text(
                                    text = listOfNotNull(song.artist, song.album).joinToString(" · "),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Casting.state.device?.let {
                                Text(
                                    text = if (Casting.state.isConnecting) {
                                        "Connecting to ${it.name}…"
                                    } else {
                                        "Playing on ${it.name}"
                                    },
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        if (isWide) {
                            closeButton()
                        }
                    }
                }

                item {
                    Row(
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (song != null) {
                            // A connected Kristine server's songs are edited on the server; an MPD server's can't be
                            TextButton(
                                onClick = {
                                    onManageSong(song)
                                },
                                enabled = canManageLibrary()
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Edit,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(Res.string.edit))
                            }
                            TextButton(
                                onClick = {
                                    showLyrics = !showLyrics
                                }
                            ) {
                                Icon(
                                    imageVector = if (showLyrics) {
                                        Icons.Rounded.Image
                                    } else {
                                        Icons.Rounded.Lyrics
                                    },
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    if (showLyrics) {
                                        "Artwork"
                                    } else {
                                        "Lyrics"
                                    }
                                )
                            }
                        }
                        // Not beside the play buttons: six of them don't fit a small phone's width
                        ToggleIcon(
                            icon = Icons.Rounded.Radio,
                            active = state.radio,
                            description = if (state.radio) {
                                "Radio on: songs like the one playing keep coming"
                            } else {
                                "Radio off"
                            },
                            onClick = Player::onToggleRadioCommand,
                        )
                        CastButton()
                    }
                }

                item {
                    // Dragging moves the thumb only; the player seeks once on release
                    val seekBar = remember(duration) {
                        SliderState(
                            trackRange = 0f..duration.coerceAtLeast(1).toFloat()
                        )
                    }
                    if (!seekBar.isDragging) {
                        seekBar.value = position.toFloat()
                    }
                    Slider(
                        state = seekBar,
                        onValueChange = {
                            seekBar.value = it
                        },
                        enabled = duration > 0,
                        onValueChangeFinished = {
                            position = seekBar.value.toInt()
                            Player.onSeekCommand(position * 1000L)
                        },
                    )
                    Row(Modifier.fillMaxWidth()) {
                        Text(
                            text = formatTime(seekBar.value.toInt()),
                            style = MaterialTheme.typography.labelMedium
                        )
                        Spacer(Modifier.weight(1f))
                        Text(
                            text = formatTime(duration),
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                }

                item {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        modifier = Modifier.fillMaxWidth().padding(
                            vertical = 8.dp
                        )
                    ) {
                        ToggleIcon(
                            icon = Icons.Rounded.Shuffle,
                            active = state.shuffle,
                            description = stringResource(
                                if (state.shuffle) {
                                    Res.string.shuffle_on
                                } else {
                                    Res.string.shuffle_off
                                }
                            ),
                            onClick = Player::onToggleShuffleCommand,
                        )
                        IconButton(
                            onClick = Player::onPreviousCommand,
                            modifier = Modifier.size(56.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.SkipPrevious,
                                contentDescription = stringResource(Res.string.previous),
                                modifier = Modifier.size(36.dp)
                            )
                        }
                        FilledIconButton(
                            onClick = Player::onPlayOrPauseCommand,
                            modifier = Modifier.size(72.dp)
                        ) {
                            Icon(
                                imageVector = if (state.isPlaying) {
                                    Icons.Rounded.Pause
                                } else {
                                    Icons.Rounded.PlayArrow
                                },
                                contentDescription = stringResource(Res.string.play_pause),
                                modifier = Modifier.size(40.dp)
                            )
                        }
                        IconButton(
                            onClick = Player::onNextCommand,
                            modifier = Modifier.size(56.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.SkipNext,
                                contentDescription = stringResource(Res.string.next),
                                modifier = Modifier.size(36.dp)
                            )
                        }
                        ToggleIcon(
                            icon = if (state.repeatMode == RepeatMode.One) {
                                Icons.Rounded.RepeatOne
                            } else {
                                Icons.Rounded.Repeat
                            },
                            active = state.repeatMode != RepeatMode.None,
                            description = stringResource(
                                when (state.repeatMode) {
                                    RepeatMode.None -> Res.string.repeat_off
                                    RepeatMode.All -> Res.string.repeat_all
                                    RepeatMode.One -> Res.string.repeat_one
                                }
                            ),
                            onClick = Player::onSwitchRepeatCommand,
                        )
                    }
                }

                // Phones have hardware volume keys; a server's volume is set here
                if (platform == Platform.Desktop || platform == Platform.Web || state.isRemotePlaying) {
                    item {
                        var volume by remember {
                            mutableStateOf(getVolume())
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            val volumeSlider = rememberSliderState()
                            volumeSlider.value = if (state.isRemotePlaying) {
                                Player.remoteVolume
                            } else {
                                volume
                            }
                            Slider(
                                state = volumeSlider,
                                onValueChange = {
                                    volume = it
                                    Player.onVolumeCommand(it)
                                },
                                modifier = Modifier.padding(
                                    start = 12.dp
                                )
                            )
                        }
                    }
                }

                if (upNext.isNotEmpty()) {
                    item {
                        Text(
                            text = "Up next",
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.fillMaxWidth().padding(
                                top = 24.dp,
                                bottom = 8.dp
                            )
                        )
                    }
                }
                itemsIndexed(upNext) { index, queued ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .clickable {
                                Player.onPlayInQueueCommand(state.currentTrackNum + 1 + index)
                            }.padding(
                                vertical = 6.dp
                            )
                    ) {
                        SongArtwork(
                            song = queued,
                            modifier = Modifier.size(40.dp)
                        )
                        Column(
                            Modifier.weight(1f).padding(
                                start = 12.dp
                            )
                        ) {
                            Text(
                                text = queued.title,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = queued.artist,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }
}

// Beside the lists, as wide as a phone
val PLAYER_PANE_WIDTH = 360.dp

// What the player shows besides the artwork, down to the play buttons and the volume
private val CONTROLS_HEIGHT = 400.dp

/**
 * Picks the Google Cast device that plays instead of this one; there only where this device plays itself.
 */
@Composable
private fun CastButton() {
    val caster = Casting.caster ?: return
    val cast = Casting.state
    val playOn by NetworkManager.playOn.collectAsState()
    var isOpen by rememberSaveable {
        mutableStateOf(false)
    }
    if (Player.state.isRemotePlaying && playOn == PlayOn.Server && cast.device == null) {
        return
    }
    ToggleIcon(
        icon = if (cast.device != null && !cast.isConnecting) {
            Icons.Rounded.CastConnected
        } else {
            Icons.Rounded.Cast
        },
        active = cast.device != null,
        description = cast.device?.let {
            "Playing on ${it.name}"
        } ?: "Cast to a TV or speaker",
        onClick = {
            isOpen = true
        },
    )
    if (isOpen) {
        CastDialog(
            caster = caster,
            onDismiss = {
                isOpen = false
            }
        )
    }
}

@Composable
@OptIn(ExperimentalMaterial3Api::class)
private fun ToggleIcon(
    icon: ImageVector,
    active: Boolean,
    description: String,
    onClick: () -> Unit,
) {
    // The mode it's in, shown on hover or a long press
    TooltipBox(
        positionProvider = TooltipDefaults.rememberTooltipPositionProvider(TooltipAnchorPosition.Above),
        tooltip = {
            PlainTooltip {
                Text(description)
            }
        },
        state = rememberTooltipState()
    ) {
        IconButton(
            onClick = onClick
        ) {
            Icon(
                imageVector = icon,
                contentDescription = description,
                tint = if (active) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
    }
}

/** Artwork from the song or the DB, or a note icon on a tinted square. */
@Composable
fun SongArtwork(
    song: Song?,
    modifier: Modifier = Modifier,
) {
    val path = song?.path
    // Keyed by path: a new song must never show the previous song's artwork while its own loads;
    // and by the bytes, so artwork edited on the same song (Manage Library) shows up
    var artwork by remember(
        key1 = path,
        key2 = song?.artwork
    ) {
        mutableStateOf(song?.artwork ?: path?.let {
            artworkCache[it]
        })
    }
    LaunchedEffect(path) {
        if (path == null || artwork != null || path in artworkCache) {
            return@LaunchedEffect
        }
        artwork = MainViewModel.artwork(path)
        rememberArtwork(
            path = path,
            artwork = artwork
        )
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant)
    ) {
        if (artwork != null) {
            AsyncImage(
                // ByteArray data has no cache key of its own, so Coil would decode it on every appearance
                model = ImageRequest.Builder(LocalPlatformContext.current)
                    .data(artwork)
                    // Identity hash: stable while the bytes come from artworkCache, new once they are reloaded
                    .memoryCacheKey("artwork:$path:${artwork.hashCode()}")
                    .build(),
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        } else {
            Icon(
                imageVector = Icons.Rounded.MusicNote,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

// Recently shown artwork, so queue rows and the player don't hit the DB again; null = song has none
private val artworkCache = mutableMapOf<String, ByteArray?>()

private fun rememberArtwork(
    path: String,
    artwork: ByteArray?,
) {
    if (artworkCache.size >= 200) {
        artworkCache.remove(artworkCache.keys.first())
    }
    artworkCache[path] = artwork
}

/** Call when a song's artwork was edited. */
internal fun forgetArtwork(path: String) {
    artworkCache.remove(path)
    forgetCovers()
}

/**
 * [song]'s lyrics; synced ones keep the line being sung highlighted near the middle, and a tap on a line seeks there.
 */
@Composable
private fun LyricsView(
    song: Song,
    modifier: Modifier,
) {
    // Null while looking
    var lines by remember(song.path) {
        mutableStateOf<List<LyricLine>?>(null)
    }
    var isLooking by remember(song.path) {
        mutableStateOf(true)
    }
    LaunchedEffect(song.path) {
        lines = Lyrics.of(song)
        isLooking = false
    }
    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .clip(MaterialTheme.shapes.large)
            .background(MaterialTheme.colorScheme.surfaceContainerHigh)
    ) {
        val found = lines
        when {
            isLooking -> CircularProgressIndicator()
            found == null -> Text(
                text = "No lyrics found",
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            else -> {
                val listState = rememberLazyListState()
                val current by rememberCurrentLine(found)
                LaunchedEffect(current) {
                    if (current >= 0) {
                        listState.animateScrollToItem(
                            index = current,
                            scrollOffset = -listState.layoutInfo.viewportSize.height / 3
                        )
                    }
                }
                LazyColumn(
                    state = listState,
                    contentPadding = PaddingValues(
                        horizontal = 16.dp,
                        vertical = 24.dp
                    ),
                    modifier = Modifier.fillMaxSize()
                ) {
                    itemsIndexed(found) { index, line ->
                        Text(
                            // An empty line is an instrumental part
                            text = line.text.ifEmpty {
                                "♪"
                            },
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = if (index == current) {
                                FontWeight.Bold
                            } else {
                                FontWeight.Normal
                            },
                            color = if (index == current) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            textAlign = TextAlign.Center,
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(enabled = line.time != null) {
                                    line.time?.let {
                                        Player.onSeekCommand(it)
                                    }
                                }.padding(
                                    vertical = 6.dp
                                )
                        )
                    }
                }
            }
        }
    }
}

/**
 * The index of the line being sung in [lines], -1 before the first one and for lyrics without times.
 */
@Composable
private fun rememberCurrentLine(lines: List<LyricLine>): State<Int> {
    val current = remember(lines) {
        mutableIntStateOf(-1)
    }
    if (lines.first().time == null) {
        return current
    }
    val state = Player.state
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    // The server's queue window has whole seconds only
    LaunchedEffect(
        key1 = lines,
        key2 = state.isPlaying,
        key3 = state.isRemotePlaying
    ) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (state.isRemotePlaying && state.isPlaying) {
                NetworkManager.askPosition()
                delay(1.seconds)
            }
        }
    }
    LaunchedEffect(
        key1 = lines,
        key2 = state.isPlaying
    ) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var toldMs = -1L
            var toldAt = TimeSource.Monotonic.markNow()
            // Also while paused, as a seek moves the line then too
            while (true) {
                val positionMs = Player.soundPositionMs()
                if (positionMs != toldMs) {
                    toldMs = positionMs
                    toldAt = TimeSource.Monotonic.markNow()
                }
                // Android's player tells the same position for up to a second while the song goes on
                val sinceMs = if (state.isPlaying) {
                    toldAt.elapsedNow().inWholeMilliseconds.coerceAtMost(1000)
                } else {
                    0
                }
                current.intValue = lines.indexOfLast {
                    (it.time ?: 0) <= toldMs + sinceMs
                }
                delay(50.milliseconds)
            }
        }
    }
    return current
}

/**
 * Playback position in seconds, polled while playing and read once when paused.
 */
@Composable
private fun rememberPosition(
    song: Song?,
    isPlaying: Boolean,
): MutableState<Int> {
    val position = remember(song?.path) {
        mutableStateOf(0)
    }
    LaunchedEffect(
        key1 = song?.path,
        key2 = isPlaying
    ) {
        if (song == null) {
            return@LaunchedEffect
        }
        do {
            position.value = Player.position()
            delay(500.milliseconds)
        } while (isPlaying)
    }
    return position
}

private fun progressOf(
    position: Int,
    song: Song?,
): Float {
    val duration = song?.duration ?: 0
    return if (duration > 0) {
        (position.toFloat() / duration).coerceIn(
            minimumValue = 0f,
            maximumValue = 1f
        )
    } else {
        0f
    }
}

// m:ss
internal fun formatTime(seconds: Int): String =
    if (seconds <= 0) {
        "0:00"
    } else {
        "${seconds / 60}:${
            (seconds % 60).toString().padStart(
                length = 2,
                padChar = '0'
            )
        }"
    }

/**
 * Playback position in seconds, like the song duration the slider compares it with.
 */
fun getCurrentPosition(): Int = (getCurrentPositionMs() / 1000).toInt()

/**
 * Playback position in milliseconds.
 */
expect fun getCurrentPositionMs(): Long
expect fun getVolume(): Float
expect fun setVolume(volume: Float)

/**
 * The window's size class, for layouts that change with the width.
 */
@Composable
expect fun currentWindowSizeClass(): WindowSizeClass
