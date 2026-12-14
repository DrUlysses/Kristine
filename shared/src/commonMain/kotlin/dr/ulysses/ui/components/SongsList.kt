package dr.ulysses.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.overscroll
import androidx.compose.foundation.rememberOverscrollEffect
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dr.ulysses.entities.Song
import dr.ulysses.models.MainViewModel
import dr.ulysses.ui.elements.SongDownloadButton
import dr.ulysses.ui.elements.SongListEntry
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

/**
 * Where the platform shows one, a scrollbar for [state] at the list's end.
 */
@Composable
expect fun BoxScope.ListScrollbar(state: LazyListState)

@OptIn(ExperimentalFoundationApi::class)
@Composable
fun SongsList(
    modifier: Modifier = Modifier,
    songs: List<Song>,
    onSongsChanged: (List<Song>) -> Unit = {},
    onClick: (Song) -> Unit = {},
    rearrangeable: Boolean = false,
    /**
     * Shown at the end of each song instead of its download button.
     */
    action: (@Composable (Song) -> Unit)? = null,
) {
    val listState = rememberSaveable(
        saver = LazyListState.Saver
    ) {
        LazyListState(
            firstVisibleItemIndex = 0,
            firstVisibleItemScrollOffset = 0
        )
    }
    var rememberedSongs by remember {
        mutableStateOf(emptyList<Song>())
    }
    rememberedSongs = songs
    // Drags, animates the rows that make way and scrolls along at the list's edges
    val reorderState = rememberReorderableLazyListState(listState) { from, to ->
        rememberedSongs = rememberedSongs.toMutableList().apply {
            add(
                index = to.index,
                element = removeAt(from.index)
            )
        }
        onSongsChanged(rememberedSongs)
    }

    @Composable
    fun SongRow(
        song: Song,
        modifier: Modifier,
        handle: (@Composable () -> Unit)?,
    ) {
        var image: ByteArray? by remember(song.path) {
            mutableStateOf(song.artwork)
        }
        if (image == null) {
            LaunchedEffect(song.path) {
                image = MainViewModel.artwork(song.path)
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
                handle?.invoke()
            },
            onClick = {
                onClick(song)
            },
            modifier = modifier
        )
    }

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
                .overscroll(rememberOverscrollEffect())
        ) {
            if (!rearrangeable) {
                items(rememberedSongs) { song ->
                    SongRow(
                        song = song,
                        modifier = Modifier,
                        handle = null
                    )
                }
                return@LazyColumn
            }
            // Keyed by path: only a playlist is sure to hold each song once
            items(
                items = rememberedSongs,
                key = {
                    it.path
                }
            ) { song ->
                ReorderableItem(
                    state = reorderState,
                    key = song.path
                ) { isDragging ->
                    SongRow(
                        song = song,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(56.dp)
                            .background(
                                color = if (isDragging) {
                                    MaterialTheme.colorScheme.secondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.surfaceContainer
                                },
                                shape = RoundedCornerShape(8.dp)
                            ).padding(start = 8.dp),
                        // Only the handle drags, so the rest of the row scrolls the list
                        handle = {
                            Icon(
                                imageVector = Icons.Rounded.DragHandle,
                                contentDescription = "Drag to reorder",
                                modifier = Modifier
                                    .draggableHandle()
                                    .padding(12.dp)
                            )
                        }
                    )
                }
            }
        }
        ListScrollbar(listState)
    }
}
