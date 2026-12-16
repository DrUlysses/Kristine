package dr.ulysses.ui.elements

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dr.ulysses.entities.Playlist
import dr.ulysses.entities.PlaylistMaker
import kotlinx.coroutines.launch

/**
 * Asks what the playlist should be and how long, then hands the matching songs over as an unsaved [Playlist].
 */
@Composable
fun PlaylistFromTextDialog(
    onDismiss: () -> Unit,
    onDraft: (Playlist) -> Unit,
) {
    var request by remember {
        mutableStateOf("")
    }
    var size by remember {
        mutableStateOf(SIZES.first())
    }
    var isMaking by remember {
        mutableStateOf(false)
    }
    var error by remember {
        mutableStateOf<String?>(null)
    }
    val scope = rememberCoroutineScope()
    AlertDialog(
        onDismissRequest = onDismiss,
        icon = {
            Icon(
                imageVector = Icons.Filled.AutoAwesome,
                contentDescription = null
            )
        },
        title = {
            Text("Playlist from text")
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                OutlinedTextField(
                    value = request,
                    onValueChange = {
                        request = it
                        error = null
                    },
                    label = {
                        Text("What should it be?")
                    },
                    placeholder = {
                        Text("Calm songs for a rainy evening")
                    },
                    enabled = !isMaking,
                    isError = error != null,
                    supportingText = error?.let {
                        {
                            Text(it)
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                SingleChoiceSegmentedButtonRow(
                    modifier = Modifier.fillMaxWidth()
                ) {
                    SIZES.forEachIndexed { index, choice ->
                        SegmentedButton(
                            selected = size == choice,
                            onClick = {
                                size = choice
                            },
                            enabled = !isMaking,
                            shape = SegmentedButtonDefaults.itemShape(
                                index = index,
                                count = SIZES.size
                            )
                        ) {
                            Text(choice?.let {
                                "$it songs"
                            } ?: "All")
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = request.isNotBlank() && !isMaking,
                onClick = {
                    isMaking = true
                    scope.launch {
                        val idea = PlaylistMaker.idea(request)
                        val songs = idea?.let {
                            PlaylistMaker.songs(
                                idea = it,
                                size = size
                            )
                        }.orEmpty()
                        isMaking = false
                        when {
                            idea == null -> error = "The AI server didn't answer"
                            songs.isEmpty() -> error = "No songs match"
                            else -> onDraft(
                                Playlist(
                                    name = idea.name,
                                    songs = songs
                                )
                            )
                        }
                    }
                }
            ) {
                if (isMaking) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp
                    )
                } else {
                    Text("Make")
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss
            ) {
                Text("Cancel")
            }
        }
    )
}

// Null is all matching songs
private val SIZES = listOf(20, 50, null)
