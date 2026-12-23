package dr.ulysses.ui.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import dr.ulysses.entities.*
import dr.ulysses.models.MainViewModel
import dr.ulysses.ui.elements.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The main artists of [library] (see [artistOf]), each with how many albums and songs of theirs the library has.
 */
@Composable
fun ArtistsList(
    library: List<Song>,
    onArtistClicked: (String) -> Unit,
    listState: LazyListState = rememberLazyListState(),
    initialLoad: Boolean = true,
) {
    // Grouped once, off the main thread: the rows only show the results, so scrolling stays smooth
    val artists by produceState(
        initialValue = emptyList<ArtistRow>(),
        key1 = library
    ) {
        value = withContext(Dispatchers.Default) {
            library.groupBy {
                nameKey(artistOf(it))
            }.entries.sortedBy {
                it.key
            }.map { (key, bySong) ->
                ArtistRow(
                    key = key,
                    name = mostCommon(bySong.map(::artistOf)),
                    albums = bySong.mapNotNull {
                        albumTitleOf(it)?.let(::nameKey)
                    }.distinct().size,
                    songs = bySong
                )
            }
        }
    }
    LaunchedEffect(Unit) {
        if (initialLoad) {
            listState.scrollToItem(0)
        }
    }
    Box(
        modifier = Modifier.fillMaxSize()
    ) {
        LazyColumn(
            state = listState,
            contentPadding = LIST_END_PADDING,
            modifier = Modifier.fillMaxSize()
        ) {
            items(
                items = artists,
                key = {
                    it.key
                }
            ) { row ->
                val bySong = row.songs
                val artist = row.name
                val albums = row.albums
                CoverRow(
                    title = artist,
                    subtitle = "${
                        count(
                            number = albums,
                            one = "album",
                            many = "albums"
                        )
                    } · ${songs(bySong.size)}",
                    onClick = {
                        onArtistClicked(artist)
                    }
                ) {
                    Cover(
                        key = bySong.first().path
                    ) {
                        MainViewModel.artwork(bySong)
                    }
                }
            }
        }
        ListScrollbar(
            state = listState,
            label = { index ->
                artists.getOrNull(index)?.let {
                    indexLetter(it.name)
                }
            }
        )
    }
}

private data class ArtistRow(
    val key: String,
    val name: String,
    val albums: Int,
    val songs: List<Song>,
)
