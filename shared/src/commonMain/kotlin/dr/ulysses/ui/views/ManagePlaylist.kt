package dr.ulysses.ui.views

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AddLink
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.RemoveCircleOutline
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import dr.ulysses.api.internal.isRemote
import dr.ulysses.entities.*
import dr.ulysses.ui.components.SongsList
import dr.ulysses.ui.elements.canManageLibrary
import io.github.vinceglb.filekit.dialogs.FileKitType
import io.github.vinceglb.filekit.dialogs.compose.rememberFilePickerLauncher
import io.github.vinceglb.filekit.readBytes
import kotlinx.coroutines.launch
import kristine.shared.generated.resources.Res
import kristine.shared.generated.resources.icon
import org.jetbrains.compose.resources.painterResource

/**
 * Why [name] can't be saved: blank, or taken by another of [playlists] than the one stored as [originalName]; null
 * when it can.
 */
fun playlistNameError(
    name: String,
    originalName: String?,
    playlists: List<Playlist>,
): String? = when {
    name.isBlank() -> {
        "Enter a name"
    }

    name != originalName && playlists.any {
        it.name == name
    } -> {
        "Another playlist has this name"
    }

    else -> {
        null
    }
}

@Composable
fun ManagePlaylist(
    modifier: Modifier = Modifier,
    playlist: Playlist,
    onPlaylistChanged: (Playlist) -> Unit,
    /**
     * Shown under the name while it can't be saved; see [playlistNameError].
     */
    nameError: String? = null,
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
    val canDownload by canDownloadSongs.collectAsState()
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
            icon = {
                Icon(
                    imageVector = Icons.Outlined.Delete,
                    contentDescription = null
                )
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
                    },
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    )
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
    val imagePicker = rememberFilePickerLauncher(
        type = FileKitType.Image,
    ) { image ->
        image?.let {
            scope.launch {
                onPlaylistChanged(
                    playlist.copy(
                        artwork = image.readBytes()
                    )
                )
            }
        }
    }
    val context = LocalPlatformContext.current
    var searchQuery by remember {
        mutableStateOf("")
    }
    var results by remember {
        mutableStateOf(emptyList<Song>())
    }
    LaunchedEffect(searchQuery) {
        results = if (searchQuery.isBlank()) {
            emptyList()
        } else {
            SongRepository.search(searchQuery)
        }
    }
    val paths = playlist.songs.mapTo(HashSet()) {
        it.path
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(16.dp),
            modifier = Modifier.padding(top = 16.dp)
        ) {
            AsyncImage(
                model = ImageRequest.Builder(context).data(playlist.artwork).build(),
                contentDescription = "Artwork",
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(88.dp)
                    .clip(MaterialTheme.shapes.medium)
                    .clickable(
                        onClickLabel = "Change artwork"
                    ) {
                        imagePicker.launch()
                    },
                error = painterResource(Res.drawable.icon)
            )
            OutlinedTextField(
                value = playlist.name,
                onValueChange = {
                    onPlaylistChanged(
                        playlist.copy(
                            name = it
                        )
                    )
                },
                label = {
                    Text("Name")
                },
                isError = nameError != null,
                supportingText = nameError?.let {
                    {
                        Text(it)
                    }
                },
                singleLine = true,
                modifier = Modifier.weight(1f)
            )
        }
        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(vertical = 8.dp)
        ) {
            OutlinedButton(
                onClick = {
                    imagePicker.launch()
                },
                contentPadding = ButtonDefaults.ButtonWithIconContentPadding
            ) {
                Icon(
                    imageVector = Icons.Outlined.Image,
                    contentDescription = null,
                    modifier = Modifier.size(ButtonDefaults.IconSize)
                )
                Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                Text("Artwork")
            }
            if (onDelete != null) {
                OutlinedButton(
                    onClick = {
                        isDeleteDialogOpen = true
                    },
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.error
                    ),
                    contentPadding = ButtonDefaults.ButtonWithIconContentPadding
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Delete,
                        contentDescription = null,
                        modifier = Modifier.size(ButtonDefaults.IconSize)
                    )
                    Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                    Text("Delete")
                }
            } else if (canDownload || isRemote) {
                OutlinedButton(
                    onClick = {
                        isImportDialogOpen = true
                    },
                    enabled = canManageLibrary(),
                    contentPadding = ButtonDefaults.ButtonWithIconContentPadding
                ) {
                    Icon(
                        imageVector = Icons.Outlined.AddLink,
                        contentDescription = null,
                        modifier = Modifier.size(ButtonDefaults.IconSize)
                    )
                    Spacer(Modifier.size(ButtonDefaults.IconSpacing))
                    Text("Import from YouTube")
                }
            }
        }
        OutlinedTextField(
            value = searchQuery,
            onValueChange = {
                searchQuery = it
            },
            placeholder = {
                Text("Search songs to add")
            },
            leadingIcon = {
                Icon(
                    imageVector = Icons.Rounded.Search,
                    contentDescription = null
                )
            },
            trailingIcon = {
                if (searchQuery.isNotEmpty()) {
                    IconButton(
                        onClick = {
                            searchQuery = ""
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Close,
                            contentDescription = "Clear search"
                        )
                    }
                }
            },
            singleLine = true,
            shape = MaterialTheme.shapes.extraLarge,
            modifier = Modifier.fillMaxWidth()
        )
        Text(
            text = if (searchQuery.isBlank()) {
                "${playlist.songs.size} songs"
            } else {
                "${results.size} found"
            },
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(vertical = 8.dp)
        )
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            when {
                // While searching, the results take the place of the playlist's songs
                searchQuery.isNotBlank() -> {
                    SongsList(
                        modifier = Modifier.fillMaxSize(),
                        songs = results,
                        onClick = { song ->
                            if (song.path !in paths) {
                                onPlaylistChanged(
                                    playlist.copy(
                                        songs = playlist.songs + song
                                    )
                                )
                            }
                        },
                        action = { _, song ->
                            if (song.path in paths) {
                                Icon(
                                    imageVector = Icons.Rounded.Check,
                                    contentDescription = "In the playlist",
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(12.dp)
                                )
                            }
                        }
                    )
                }

                playlist.songs.isEmpty() -> {
                    Text(
                        text = "No songs yet. Search above to add some.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .padding(24.dp)
                    )
                }

                else -> {
                    SongsList(
                        modifier = Modifier.fillMaxSize(),
                        songs = playlist.songs,
                        onMove = { from, to ->
                            onPlaylistChanged(
                                playlist.copy(
                                    songs = playlist.songs.moved(
                                        from = from,
                                        to = to
                                    )
                                )
                            )
                        },
                        action = { _, song ->
                            IconButton(
                                onClick = {
                                    onPlaylistChanged(
                                        playlist.copy(
                                            songs = playlist.songs.filterNot {
                                                it.path == song.path
                                            }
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
        }
    }
}
