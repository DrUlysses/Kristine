package dr.ulysses.ui.views

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddLink
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import dr.ulysses.api.internal.isRemote
import dr.ulysses.entities.Playlist
import dr.ulysses.entities.Song
import dr.ulysses.entities.SongRepository
import dr.ulysses.entities.canDownloadSongs
import dr.ulysses.ui.components.SongsList
import dr.ulysses.ui.elements.canManageLibrary
import io.github.vinceglb.filekit.compose.rememberFilePickerLauncher
import io.github.vinceglb.filekit.core.PickerType
import kotlinx.coroutines.launch
import kristine.shared.generated.resources.Res
import kristine.shared.generated.resources.icon
import org.jetbrains.compose.resources.painterResource

@Composable
fun ManagePlaylist(
    modifier: Modifier = Modifier,
    playlist: Playlist,
    onPlaylistChanged: (Playlist) -> Unit,
    /**
     * Deletes the stored playlist; null for a new one.
     */
    onDelete: (() -> Unit)? = null,
    /**
     * After a new playlist's import from YouTube started: the download makes the playlist, not this screen.
     */
    onImported: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    var isImportDialogOpen by remember {
        mutableStateOf(false)
    }
    if (isImportDialogOpen) {
        DownloadLinkDialog(
            // The default name means none was typed: the YouTube playlist's is used
            intoPlaylist = playlist.name.takeUnless {
                it == Playlist().name
            }.orEmpty(),
            onDismiss = {
                isImportDialogOpen = false
            },
            onStarted = onImported
        )
    }
    var isDeleteDialogOpen by remember {
        mutableStateOf(false)
    }
    if (isDeleteDialogOpen && onDelete != null) {
        AlertDialog(
            onDismissRequest = {
                isDeleteDialogOpen = false
            },
            title = {
                Text("Delete ${playlist.name}?")
            },
            text = {
                Text("The playlist goes; its songs stay in the library.")
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        isDeleteDialogOpen = false
                        onDelete()
                    }
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        isDeleteDialogOpen = false
                    }
                ) {
                    Text("Cancel")
                }
            }
        )
    }
    var updatedImage by remember {
        mutableStateOf(playlist.artwork)
    }
    val imagePicker = rememberFilePickerLauncher(
        type = PickerType.Image,
    ) { image ->
        image?.let {
            scope.launch {
                updatedImage = image.readBytes()
                onPlaylistChanged(
                    playlist.copy(
                        artwork = updatedImage
                    )
                )
            }
        }
    }
    val context = LocalPlatformContext.current
    var searchQuery by remember {
        mutableStateOf("")
    }
    var entries by remember {
        mutableStateOf(emptyList<Song>())
    }
    LaunchedEffect(searchQuery) {
        entries = if (searchQuery.isBlank()) {
            emptyList()
        } else {
            SongRepository.search(searchQuery)
        }
    }

    Column(
        modifier = modifier.fillMaxSize()
    ) {
        Row {
            Column {
                AsyncImage(
                    model = ImageRequest.Builder(context).data(updatedImage).build(),
                    contentDescription = "Art",
                    modifier = Modifier
                        .padding(8.dp)
                        .size(64.dp)
                        .clickable {
                            imagePicker.launch()
                        },
                    error = painterResource(Res.drawable.icon)
                )
            }

            Column {
                TextField(
                    modifier = modifier
                        .fillMaxWidth()
                        .padding(
                            start = 8.dp,
                            end = 8.dp,
                        ),
                    value = playlist.name,
                    onValueChange = {
                        onPlaylistChanged(
                            playlist.copy(
                                name = it
                            )
                        )
                    },
                    singleLine = true
                )
                if (onDelete != null) {
                    TextButton(
                        onClick = {
                            isDeleteDialogOpen = true
                        },
                        colors = ButtonDefaults.textButtonColors(
                            contentColor = MaterialTheme.colorScheme.error
                        ),
                        modifier = Modifier.padding(start = 8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Delete,
                            contentDescription = null
                        )
                        Text(
                            text = "Delete playlist",
                            modifier = Modifier.padding(start = 8.dp)
                        )
                    }
                } else if (canDownloadSongs || isRemote) {
                    TextButton(
                        onClick = {
                            isImportDialogOpen = true
                        },
                        enabled = canManageLibrary(),
                        modifier = Modifier.padding(start = 8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.AddLink,
                            contentDescription = null
                        )
                        Text(
                            text = "Import from YouTube",
                            modifier = Modifier.padding(start = 8.dp)
                        )
                    }
                }
            }
        }

        Row {
            HorizontalDivider(
                modifier = modifier
                    .fillMaxWidth()
                    .padding(8.dp)
            )
        }

        if (playlist.songs.isNotEmpty()) {
            Column(
                modifier = modifier
                    .weight(1f)
                    .fillMaxHeight()
            ) {
                SongsList(
                    modifier = modifier
                        .fillMaxWidth()
                        .padding(8.dp),
                    songs = playlist.songs,
                    onSongsChanged = { songs ->
                        onPlaylistChanged(
                            playlist.copy(
                                songs = songs
                            )
                        )
                    },
                    rearrangeable = true,
                    action = { song ->
                        IconButton(
                            onClick = {
                                onPlaylistChanged(
                                    playlist.copy(
                                        songs = playlist.songs - song
                                    )
                                )
                            }
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.RemoveCircleOutline,
                                contentDescription = "Remove from playlist"
                            )
                        }
                    }
                )
            }
        }

        Column(
            modifier = modifier
                .weight(1f)
                .fillMaxHeight()
        ) {
            OutlinedTextField(
                modifier = modifier
                    .fillMaxWidth()
                    .padding(8.dp),
                value = searchQuery,
                onValueChange = { value ->
                    searchQuery = value
                },
                label = {
                    Text("Search")
                },
                maxLines = 1,
            )

            SongsList(
                modifier = modifier.fillMaxWidth(),
                songs = entries,
                onSongsChanged = {
                    entries = it
                },
                onClick = { song ->
                    onPlaylistChanged(
                        playlist.copy(
                            songs = playlist.songs + song
                        )
                    )
                }
            )
        }
    }
}
