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
import dr.ulysses.ui.elements.Cover
import dr.ulysses.ui.elements.CoverRow
import dr.ulysses.ui.elements.ListScrollbar
import dr.ulysses.ui.elements.songs
import dr.ulysses.ui.views.AlbumRef
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The albums of [library], one per album and main artist however they are spelled, so two artists' albums of the
 * same name stay apart.
 */
@Composable
fun AlbumsList(
    library: List<Song>,
    onAlbumClicked: (AlbumRef) -> Unit,
    listState: LazyListState = rememberLazyListState(),
    initialLoad: Boolean = true,
) {
    // Grouped once, off the main thread: the rows only show the results, so scrolling stays smooth
    val albums by produceState(
        initialValue = emptyList<AlbumRow>(),
        key1 = library
    ) {
        value = withContext(Dispatchers.Default) {
            library.filter {
                albumOf(it) != null
            }.groupBy {
                albumKey(it)!!
            }.entries
                .sortedBy {
                    it.key
                }.map { (key, inAlbum) ->
                    AlbumRow(
                        key = key,
                        album = AlbumRef(
                            title = mostCommon(inAlbum.mapNotNull(::albumTitleOf)),
                            artist = mostCommon(inAlbum.map(::artistOf))
                        ),
                        songs = inAlbum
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
            modifier = Modifier.fillMaxSize()
        ) {
            items(
                items = albums,
                key = {
                    it.key
                }
            ) { row ->
                val inAlbum = row.songs
                val album = row.album
                CoverRow(
                    title = album.title,
                    subtitle = "${album.artist} · ${songs(inAlbum.size)}",
                    onClick = {
                        onAlbumClicked(album)
                    }
                ) {
                    Cover(
                        key = inAlbum.first().path
                    ) {
                        MainViewModel.artwork(inAlbum)
                    }
                }
            }
        }
        ListScrollbar(
            state = listState,
            label = { index ->
                albums.getOrNull(index)?.let {
                    indexLetter(it.album.title)
                }
            }
        )
    }
}

private data class AlbumRow(
    val key: String,
    val album: AlbumRef,
    val songs: List<Song>,
)
