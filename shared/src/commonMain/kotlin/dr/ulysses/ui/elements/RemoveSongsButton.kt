package dr.ulysses.ui.elements

import androidx.compose.foundation.layout.Box
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.PlaylistRemove
import androidx.compose.material3.*
import androidx.compose.runtime.*
import dr.ulysses.entities.Song
import dr.ulysses.entities.SongRepository
import dr.ulysses.models.MainViewModel
import kotlinx.coroutines.launch

/**
 * A button offering to delete [songs] with their files, or only to take them out of the library, each after a
 * confirmation; [onRemoved] follows when all of them are gone. [name] names them: a song's title, an album, an artist.
 */
@Composable
fun RemoveSongsButton(
    songs: List<Song>,
    name: String,
    onRemoved: () -> Unit,
) {
    if (songs.isEmpty()) {
        return
    }
    var isExpanded by remember {
        mutableStateOf(false)
    }
    // Null while nothing waits for confirmation; else whether the files go too
    var confirming by remember {
        mutableStateOf<Boolean?>(null)
    }
    val scope = rememberCoroutineScope()
    // Songs whose files are gone have only their entries left
    val hasFiles = songs.any {
        it.state != Song.State.NotDownloaded
    }
    val isOne = songs.size == 1
    Box {
        IconButton(
            enabled = canManageLibrary(),
            onClick = {
                isExpanded = true
            }
        ) {
            Icon(
                imageVector = Icons.Outlined.Delete,
                contentDescription = "Delete or remove $name"
            )
        }
        DropdownMenu(
            expanded = isExpanded,
            onDismissRequest = {
                isExpanded = false
            }
        ) {
            if (hasFiles) {
                DropdownMenuItem(
                    text = {
                        Text(
                            if (isOne) {
                                "Delete song"
                            } else {
                                "Delete songs"
                            }
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Outlined.Delete,
                            contentDescription = null
                        )
                    },
                    onClick = {
                        isExpanded = false
                        confirming = true
                    }
                )
            }
            DropdownMenuItem(
                text = {
                    Text("Remove from library")
                },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.PlaylistRemove,
                        contentDescription = null
                    )
                },
                onClick = {
                    isExpanded = false
                    confirming = false
                }
            )
        }
    }
    val deleteFiles = confirming ?: return
    AlertDialog(
        onDismissRequest = {
            confirming = null
        },
        icon = {
            Icon(
                imageVector = if (deleteFiles) {
                    Icons.Outlined.Delete
                } else {
                    Icons.Outlined.PlaylistRemove
                },
                contentDescription = null
            )
        },
        title = {
            Text(
                if (deleteFiles) {
                    "Delete $name?"
                } else {
                    "Remove $name from library?"
                }
            )
        },
        text = {
            Text(
                when {
                    isOne && deleteFiles -> "$name and its file are deleted, and it leaves its playlists."
                    isOne -> "$name leaves the library and its playlists. Its file stays, and refreshing the " +
                            "library doesn't add it again."

                    deleteFiles -> "The ${songs.size} songs of $name and their files are deleted, and they leave " +
                            "their playlists."

                    else -> "The ${songs.size} songs of $name leave the library and their playlists. Their files " +
                            "stay, and refreshing the library doesn't add them again."
                }
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    confirming = null
                    scope.launch {
                        // One by one: a file that can't be deleted keeps only its own song
                        val removed = songs.count {
                            SongRepository.remove(
                                song = it,
                                deleteFile = deleteFiles
                            )
                        }
                        MainViewModel.loadSongs()
                        if (removed == songs.size) {
                            onRemoved()
                        }
                    }
                }
            ) {
                Text(
                    if (deleteFiles) {
                        "Delete"
                    } else {
                        "Remove"
                    }
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    confirming = null
                }
            ) {
                Text("Cancel")
            }
        }
    )
}
