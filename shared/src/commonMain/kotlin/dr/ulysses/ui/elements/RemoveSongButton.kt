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
 * A button offering to delete [song] with its file, or only to take it out of the library, each after a
 * confirmation; [onRemoved] follows when it's gone.
 */
@Composable
fun RemoveSongButton(
    song: Song,
    onRemoved: () -> Unit,
) {
    if (!canManageLibrary()) {
        return
    }
    var isExpanded by remember {
        mutableStateOf(false)
    }
    // Null while nothing waits for confirmation; else whether the file goes too
    var confirming by remember {
        mutableStateOf<Boolean?>(null)
    }
    val scope = rememberCoroutineScope()
    // A song whose file is gone has only its entry left
    val hasFile = song.state != Song.State.NotDownloaded
    Box {
        IconButton(
            onClick = {
                isExpanded = true
            }
        ) {
            Icon(
                imageVector = Icons.Outlined.Delete,
                contentDescription = "Delete or remove ${song.title}"
            )
        }
        DropdownMenu(
            expanded = isExpanded,
            onDismissRequest = {
                isExpanded = false
            }
        ) {
            if (hasFile) {
                DropdownMenuItem(
                    text = {
                        Text("Delete song")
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
    val deleteFile = confirming ?: return
    AlertDialog(
        onDismissRequest = {
            confirming = null
        },
        icon = {
            Icon(
                imageVector = if (deleteFile) {
                    Icons.Outlined.Delete
                } else {
                    Icons.Outlined.PlaylistRemove
                },
                contentDescription = null
            )
        },
        title = {
            Text(
                if (deleteFile) {
                    "Delete song?"
                } else {
                    "Remove from library?"
                }
            )
        },
        text = {
            Text(
                if (deleteFile) {
                    "${song.title} and its file are deleted, and it leaves its playlists."
                } else {
                    "${song.title} leaves the library and its playlists. Its file stays, and refreshing the library " +
                        "doesn't add it again."
                }
            )
        },
        confirmButton = {
            TextButton(
                onClick = {
                    confirming = null
                    scope.launch {
                        val removed = SongRepository.remove(
                            song = song,
                            deleteFile = deleteFile
                        )
                        MainViewModel.loadSongs()
                        if (removed) {
                            onRemoved()
                        }
                    }
                }
            ) {
                Text(
                    if (deleteFile) {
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
