package dr.ulysses.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dr.ulysses.entities.Song
import dr.ulysses.entities.moved
import dr.ulysses.ui.elements.LIST_END_PADDING
import dr.ulysses.ui.elements.ListScrollbar
import dr.ulysses.ui.elements.SongDownloadButton
import dr.ulysses.ui.elements.SongListEntry
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState

@Composable
fun SongsList(
    modifier: Modifier = Modifier,
    songs: List<Song>,
    onClick: (Song) -> Unit = {},
    /**
     * Instead of [onClick] where a song may be in the list twice: its index.
     */
    onClickAt: ((Int) -> Unit)? = null,
    /**
     * The song at the first index was dropped at the second one; null where the order can't be changed.
     */
    onMove: ((Int, Int) -> Unit)? = null,
    /**
     * Shown at the end of each song, given with its index, instead of its download button.
     */
    action: (@Composable (Int, Song) -> Unit)? = null,
    /**
     * What fast scrolling shows past a song, for a sorted list, e.g. its title's first letter.
     */
    scrollLabel: (Song) -> String? = {
        null
    },
) {
    val listState = rememberSaveable(
        saver = LazyListState.Saver
    ) {
        LazyListState(
            firstVisibleItemIndex = 0,
            firstVisibleItemScrollOffset = 0
        )
    }
    // While a song is dragged: the rows in their order so far, whatever happens to [songs] meanwhile
    var draggedRows by remember {
        mutableStateOf<List<KeyedSong>?>(null)
    }
    val rows = draggedRows ?: remember(songs) {
        songs.keyed()
    }
    // The handles keep the callbacks of their first composition, so these must read the latest values
    val currentRows by rememberUpdatedState(rows)
    val currentSongs by rememberUpdatedState(songs)
    val currentOnMove by rememberUpdatedState(onMove)
    // Drags, animates the rows that make way and scrolls along at the list's edges
    val reorderState = rememberReorderableLazyListState(listState) { from, to ->
        draggedRows = draggedRows?.moved(
            from = from.index,
            to = to.index
        )
    }

    @Composable
    fun SongRow(
        index: Int,
        song: Song,
        modifier: Modifier,
        handle: (@Composable () -> Unit)?,
    ) {
        SongListEntry(
            path = song.path,
            artwork = song.artwork,
            title = song.title,
            artist = song.artist,
            isAvailable = song.state != Song.State.NotDownloaded,
            trailing = {
                if (action == null) {
                    SongDownloadButton(song)
                } else {
                    action(index, song)
                }
                handle?.invoke()
            },
            onClick = {
                onClickAt?.invoke(index) ?: onClick(song)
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
            contentPadding = LIST_END_PADDING,
            modifier = modifier
                .fillMaxSize()
                .overscroll(rememberOverscrollEffect())
        ) {
            if (onMove == null) {
                itemsIndexed(songs) { index, song ->
                    SongRow(
                        index = index,
                        song = song,
                        modifier = Modifier,
                        handle = null
                    )
                }
                return@LazyColumn
            }
            itemsIndexed(
                items = rows,
                key = { _, row ->
                    row.key
                }
            ) { index, row ->
                ReorderableItem(
                    state = reorderState,
                    key = row.key
                ) { isDragging ->
                    SongRow(
                        index = row.index,
                        song = row.song,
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
                                    .draggableHandle(
                                        onDragStarted = {
                                            draggedRows = currentRows
                                        },
                                        onDragStopped = {
                                            val from = currentSongs.keyed().indexOfKey(row.key)
                                            val to = draggedRows?.indexOfKey(row.key) ?: from
                                            draggedRows = null
                                            if (from != to) {
                                                currentOnMove?.invoke(from, to)
                                            }
                                        }
                                    ).semantics {
                                        // For screen readers, which can't drag
                                        customActions = listOfNotNull(
                                            CustomAccessibilityAction("Move up") {
                                                onMove(index, index - 1)
                                                true
                                            }.takeIf {
                                                index > 0
                                            },
                                            CustomAccessibilityAction("Move down") {
                                                onMove(index, index + 1)
                                                true
                                            }.takeIf {
                                                index < rows.lastIndex
                                            }
                                        )
                                    }.padding(12.dp)
                            )
                        }
                    )
                }
            }
        }
        ListScrollbar(
            state = listState,
            label = { index ->
                songs.getOrNull(index)?.let(scrollLabel)
            }
        )
    }
}

/**
 * @param index The song's place in the list, also while a drag shows it or another one elsewhere
 * @param key Its own also for each copy of a song; it stays when the order changes
 */
private data class KeyedSong(
    val index: Int,
    val key: String,
    val song: Song,
)

private fun List<Song>.keyed(): List<KeyedSong> {
    val seen = mutableMapOf<String, Int>()
    return mapIndexed { index, song ->
        val count = seen[song.path] ?: 0
        seen[song.path] = count + 1
        KeyedSong(
            index = index,
            key = "$count ${song.path}",
            song = song
        )
    }
}

private fun List<KeyedSong>.indexOfKey(key: String) = indexOfFirst {
    it.key == key
}
