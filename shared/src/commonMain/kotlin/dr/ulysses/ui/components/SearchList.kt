package dr.ulysses.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.overscroll
import androidx.compose.foundation.rememberOverscrollEffect
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import dr.ulysses.entities.Playlist
import dr.ulysses.entities.PlaylistRepository
import dr.ulysses.entities.Song
import dr.ulysses.entities.base.Searchable
import dr.ulysses.ui.elements.PlaylistListEntry
import dr.ulysses.ui.elements.SongDownloadButton
import dr.ulysses.ui.elements.SongListEntry

/**
 * The results for [query] in sections, songs first; a hint before anything is typed and a note when nothing matches.
 */
@Composable
fun SearchList(
    modifier: Modifier = Modifier,
    query: String,
    entries: List<Searchable>,
    onPlaylistClicked: (Playlist) -> Unit,
    onSongClicked: (Song) -> Unit,
) {
    if (entries.isEmpty()) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = modifier
                .fillMaxSize()
                .padding(32.dp)
        ) {
            Text(
                text = if (query.isBlank()) {
                    "Type to search the library"
                } else {
                    "No results for “${query.trim()}”"
                },
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center
            )
        }
        return
    }
    val songs = entries.filterIsInstance<Song>()
    val playlists = entries.filterIsInstance<Playlist>()
    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        state = rememberLazyListState(),
        modifier = modifier
            .fillMaxSize()
            .overscroll(rememberOverscrollEffect())
    ) {
        if (songs.isNotEmpty()) {
            header("Songs")
            // Keyed: a row reused for another result would keep the previous one's cover
            items(
                items = songs,
                key = {
                    it.path
                }
            ) { song ->
                SongListEntry(
                    path = song.path,
                    artwork = song.artwork,
                    title = song.title,
                    artist = song.artist,
                    isAvailable = song.state != Song.State.NotDownloaded,
                    trailing = {
                        SongDownloadButton(song)
                    },
                    onClick = {
                        onSongClicked(song)
                    }
                )
            }
        }
        if (playlists.isNotEmpty()) {
            header("Playlists")
            items(
                items = playlists
            ) { playlist ->
                var image: ByteArray? by remember(playlist.name) {
                    mutableStateOf(playlist.artwork)
                }
                if (image == null) {
                    LaunchedEffect(playlist.name) {
                        image = PlaylistRepository.getArtwork(playlist.name)
                    }
                }
                PlaylistListEntry(
                    image = image,
                    name = playlist.name,
                    onClick = {
                        onPlaylistClicked(playlist)
                    }
                )
            }
        }
    }
}

private fun LazyListScope.header(text: String) {
    item {
        Text(
            text = text,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(
                start = 8.dp,
                top = 8.dp
            )
        )
    }
}
