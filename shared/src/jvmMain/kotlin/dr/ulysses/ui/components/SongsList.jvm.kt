package dr.ulysses.ui.components

import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import dr.ulysses.api.internal.isRemote
import dr.ulysses.entities.Song
import dr.ulysses.entities.SongRepository
import dr.ulysses.models.MainViewModel
import dr.ulysses.ui.elements.SongDownloadButton
import dr.ulysses.ui.elements.SongListEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.jaudiotagger.audio.AudioFileIO
import kotlin.io.path.Path
import kotlin.math.roundToInt

@OptIn(ExperimentalFoundationApi::class)
@Composable
actual fun SongsList(
    modifier: Modifier,
    songs: List<Song>,
    onSongsChanged: (List<Song>) -> Unit,
    onClick: (Song) -> Unit,
    rearrangeable: Boolean,
    action: (@Composable (Song) -> Unit)?,
) {
    val listState = rememberSaveable(
        saver = LazyListState.Saver
    ) {
        LazyListState(
            firstVisibleItemIndex = 0,
            firstVisibleItemScrollOffset = 0
        )
    }

    var draggedIndex by remember {
        mutableStateOf<Int?>(null)
    }
    var dragOffset by remember {
        mutableStateOf(Offset.Zero)
    }
    var rememberedSongs by remember {
        mutableStateOf(emptyList<Song>())
    }
    rememberedSongs = songs

    Box(
        modifier = modifier.fillMaxSize()
    ) {
        LaunchedEffect(listState) {
            listState.scrollToItem(listState.firstVisibleItemIndex)
        }

        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            state = listState,
            modifier = modifier
                .fillMaxSize()
                .overscroll(rememberOverscrollEffect()),
            content = {
                itemsIndexed(
                    items = rememberedSongs
                ) { index, song ->
                    val isDragging = draggedIndex == index
                    var image: ByteArray? by remember(song.path) {
                        mutableStateOf(song.artwork)
                    }
                    if (image == null) {
                        LaunchedEffect(song.path) {
                            image = MainViewModel.artwork(song.path)

                            // A NotDownloaded song has no file to read, and a server's song no file here
                            if (image == null && song.state != Song.State.NotDownloaded && !isRemote) {
                                runCatching {
                                    // Reading the file would block the UI thread
                                    image = withContext(Dispatchers.IO) {
                                        AudioFileIO
                                            .read(Path(song.path.substringAfter("file:///")).toFile())
                                            .tag
                                            .firstArtwork
                                            .binaryData
                                    }
                                    if (image != null) {
                                        SongRepository.upsert(
                                            song.copy(
                                                artwork = image
                                            )
                                        )
                                    }
                                }.onFailure {
                                    currentCoroutineContext().ensureActive()
                                }
                            }
                        }
                    }
                    SongListEntry(
                        image = image,
                        title = song.title,
                        artist = song.artist,
                        isAvailable = song.state != Song.State.NotDownloaded,
                        trailing = {
                            if (action == null) {
                                SongDownloadButton(song)
                            } else {
                                action(song)
                            }
                        },
                        onClick = {
                            onClick(song)
                        },
                        modifier = if (!rearrangeable) {
                            Modifier
                        } else {
                            Modifier
                                .fillMaxWidth()
                                .height(50.dp)
                                .background(
                                    color = if (isDragging) {
                                        Color.Gray
                                    } else {
                                        Color.DarkGray
                                    },
                                    shape = RoundedCornerShape(8.dp)
                                ).padding(8.dp)
                                .offset {
                                    if (isDragging) {
                                        IntOffset(
                                            x = dragOffset.x.roundToInt(),
                                            y = dragOffset.y.roundToInt()
                                        )
                                    } else {
                                        IntOffset(
                                            x = 0,
                                            y = 0
                                        )
                                    }
                                }.pointerInput(Unit) {
                                    detectDragGestures(
                                        onDragStart = {
                                            draggedIndex = index
                                        },
                                        onDrag = { change, dragAmount ->
                                            change.consume()
                                            dragOffset += Offset(
                                                x = dragAmount.x,
                                                y = dragAmount.y
                                            )
                                        },
                                        onDragEnd = {
                                            draggedIndex?.let { currentIndex ->
                                                val newIndex =
                                                    ((dragOffset.y / 60.dp.toPx()).roundToInt() + currentIndex)
                                                        .coerceIn(
                                                            minimumValue = 0,
                                                            maximumValue = rememberedSongs.lastIndex
                                                        )
                                                onSongsChanged(rememberedSongs.toMutableList().apply {
                                                    add(
                                                        index = newIndex,
                                                        element = removeAt(currentIndex)
                                                    )
                                                })
                                            }
                                            draggedIndex = null
                                            dragOffset = Offset.Zero
                                        },
                                        onDragCancel = {
                                            draggedIndex = null
                                            dragOffset = Offset.Zero
                                        }
                                    )
                                }
                        }
                    )
                }
            }
        )

        VerticalScrollbar(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .fillMaxHeight(),
            adapter = rememberScrollbarAdapter(
                scrollState = listState
            ),
            style = LocalScrollbarStyle.current.copy(
                minimalHeight = 48.dp,
                thickness = 20.dp,
                shape = RoundedCornerShape(24.dp)
            )
        )
    }
}
