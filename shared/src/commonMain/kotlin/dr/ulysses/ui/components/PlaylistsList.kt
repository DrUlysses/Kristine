package dr.ulysses.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.overscroll
import androidx.compose.foundation.rememberOverscrollEffect
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dr.ulysses.api.external.LanguageModel
import dr.ulysses.api.internal.isRemote
import dr.ulysses.entities.Playlist
import dr.ulysses.entities.PlaylistMaker
import dr.ulysses.entities.PlaylistRepository
import dr.ulysses.entities.Tagger
import dr.ulysses.network.NetworkManager
import dr.ulysses.ui.elements.LIST_END_PADDING
import dr.ulysses.ui.elements.PlaylistFromTextDialog
import dr.ulysses.ui.elements.PlaylistListEntry
import kotlinx.coroutines.launch

@Composable
fun PlaylistsList(
    modifier: Modifier = Modifier,
    playlists: List<Playlist>,
    onPlaylistsChanged: (List<Playlist>) -> Unit,
    onPlaylistClicked: (Playlist) -> Unit,
    listState: LazyListState = rememberLazyListState(),
    initialLoad: Boolean = true,
    /**
     * Opens the player's queue, listed first; null hides it, e.g. while nothing is queued.
     */
    onQueueClicked: (() -> Unit)? = null,
    /**
     * Opens an unsaved playlist made from text or an idea, for editing and saving.
     */
    onDraft: (Playlist) -> Unit,
) {
    val scope = rememberCoroutineScope()
    var showFromText by remember {
        mutableStateOf(false)
    }
    val isConnected by NetworkManager.isConnected.collectAsState()
    // A connected client without its own AI server asks the server's
    val canAsk by produceState(
        initialValue = false,
        key1 = isConnected
    ) {
        value = isRemote || LanguageModel.isReachable()
    }
    val isTagging = Tagger.state.collectAsState().value.step != null
    // Made again once tagging ends, as the words change
    val ideas by produceState(
        initialValue = emptyList(),
        key1 = canAsk,
        key2 = isTagging
    ) {
        if (canAsk && !isTagging) {
            value = PlaylistMaker.ideas()
        }
    }
    if (showFromText) {
        PlaylistFromTextDialog(
            onDismiss = {
                showFromText = false
            },
            onDraft = {
                showFromText = false
                onDraft(it)
            }
        )
    }
    Box(
        modifier = modifier.fillMaxSize()
    ) {
        LaunchedEffect(Unit) {
            onPlaylistsChanged(PlaylistRepository.getAllPlaylists())
            if (initialLoad) {
                listState.scrollToItem(0)
            }
        }

        LazyColumn(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            state = listState,
            contentPadding = LIST_END_PADDING,
            modifier = Modifier
                .fillMaxSize()
                .overscroll(rememberOverscrollEffect()),
            content = {
                item {
                    AssistChip(
                        enabled = canAsk,
                        onClick = {
                            showFromText = true
                        },
                        leadingIcon = {
                            Icon(
                                imageVector = Icons.Filled.AutoAwesome,
                                contentDescription = null,
                                modifier = Modifier.size(AssistChipDefaults.IconSize)
                            )
                        },
                        label = {
                            Text(
                                if (canAsk) {
                                    "From text"
                                } else {
                                    "Connect an AI server"
                                }
                            )
                        },
                        modifier = Modifier.padding(horizontal = 8.dp)
                    )
                }
                onQueueClicked?.let { onClick ->
                    item {
                        PlaylistListEntry(
                            image = null,
                            name = CURRENT_QUEUE,
                            onClick = onClick
                        )
                    }
                }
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
                if (ideas.isNotEmpty()) {
                    item {
                        Text(
                            text = "Suggested",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(
                                start = 8.dp,
                                top = 12.dp
                            )
                        )
                    }
                    items(
                        items = ideas
                    ) { idea ->
                        OutlinedCard(
                            onClick = {
                                scope.launch {
                                    onDraft(
                                        Playlist(
                                            name = idea.name,
                                            songs = PlaylistMaker.songs(
                                                idea = idea,
                                                size = null
                                            )
                                        )
                                    )
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp)
                        ) {
                            Text(
                                text = idea.name,
                                style = MaterialTheme.typography.titleMedium,
                                modifier = Modifier.padding(
                                    start = 16.dp,
                                    top = 12.dp,
                                    end = 16.dp
                                )
                            )
                            Text(
                                text = (idea.wanted + idea.avoided.map {
                                    "not $it"
                                }).joinToString(" · "),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(
                                    start = 16.dp,
                                    end = 16.dp,
                                    bottom = 12.dp
                                )
                            )
                        }
                    }
                }
            }
        )
    }
}

const val CURRENT_QUEUE = "Current queue"
