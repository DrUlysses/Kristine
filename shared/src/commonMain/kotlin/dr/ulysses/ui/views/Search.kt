package dr.ulysses.ui.views

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import dr.ulysses.entities.PlaylistRepository
import dr.ulysses.entities.Song
import dr.ulysses.entities.SongRepository
import dr.ulysses.entities.base.Searchable
import dr.ulysses.player.Player
import dr.ulysses.ui.components.SearchList

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun Search(
    modifier: Modifier = Modifier,
    playlistsIncluded: Boolean = true,
    onPlaylistClicked: (Searchable) -> Unit = {},
    onQueryChanged: (String) -> Unit,
) {
    var searchQuery by remember {
        mutableStateOf("")
    }
    var entries by remember {
        mutableStateOf(emptyList<Searchable>())
    }
    val focusRequester = remember {
        FocusRequester()
    }
    val keyboard = LocalSoftwareKeyboardController.current

    // Restarted per keystroke, so a slow earlier search can't overwrite newer results
    LaunchedEffect(searchQuery) {
        // An empty query would match everything ('%' || '' || '%')
        entries = if (searchQuery.isBlank()) {
            emptyList()
        } else {
            SongRepository.search(searchQuery) +
                    if (playlistsIncluded) {
                        PlaylistRepository.search(searchQuery)
                    } else {
                        emptyList()
                    }
        }
    }

    LaunchedEffect(Unit) {
        focusRequester.requestFocus()
    }

    fun changeQuery(query: String) {
        searchQuery = query
        onQueryChanged(query)
    }

    Column(
        modifier = modifier.fillMaxSize()
    ) {
        SearchBar(
            inputField = {
                SearchBarDefaults.InputField(
                    query = searchQuery,
                    onQueryChange = ::changeQuery,
                    onSearch = {
                        keyboard?.hide()
                    },
                    expanded = false,
                    onExpandedChange = {},
                    placeholder = {
                        Text(
                            if (playlistsIncluded) {
                                "Songs and playlists"
                            } else {
                                "Songs"
                            }
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.Search,
                            contentDescription = null
                        )
                    },
                    trailingIcon = {
                        if (searchQuery.isNotEmpty()) {
                            IconButton(
                                onClick = {
                                    changeQuery("")
                                }
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = "Clear"
                                )
                            }
                        }
                    },
                    modifier = Modifier.focusRequester(focusRequester)
                )
            },
            expanded = false,
            onExpandedChange = {},
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = 16.dp,
                    end = 16.dp,
                    bottom = 8.dp
                )
        ) {}
        SearchList(
            query = searchQuery,
            entries = entries,
            onPlaylistClicked = onPlaylistClicked,
            onSongClicked = { song ->
                Player.startQueue(
                    songs = entries.filterIsInstance<Song>(),
                    first = song
                )
            }
        )
    }
}
