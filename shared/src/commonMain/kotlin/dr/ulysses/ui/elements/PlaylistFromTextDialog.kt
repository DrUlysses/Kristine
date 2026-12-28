package dr.ulysses.ui.elements

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dr.ulysses.Platform
import dr.ulysses.entities.Playlist
import dr.ulysses.entities.PlaylistIdea
import dr.ulysses.entities.PlaylistMaker
import dr.ulysses.entities.TextModel
import dr.ulysses.platform
import kotlinx.coroutines.launch

/**
 * Asks what the playlist should be, in words for the AI server or the [TextModel] or as picked tags, and how long, then
 * hands the matching songs over as an unsaved [Playlist].
 *
 * @param canAsk An AI server can read the text; without one and without the text model only the tags work
 */
@Composable
fun PlaylistFromTextDialog(
    canAsk: Boolean,
    onDismiss: () -> Unit,
    onDraft: (Playlist) -> Unit,
) {
    var request by remember {
        mutableStateOf("")
    }
    // Null until read
    val tags by produceState<List<String>?>(null) {
        value = PlaylistMaker.vocabulary().entries.sortedByDescending {
            it.value
        }.map {
            it.key
        }
    }
    var picked by remember {
        mutableStateOf(emptyList<String>())
    }
    var showsAllTags by remember {
        mutableStateOf(false)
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
    val textModel by TextModel.state.collectAsState()
    val canRead = canAsk || textModel.isInstalled
    // Offered here where the text can't be used without it; Settings always has it
    val offersTextModel = platform == Platform.Android && !textModel.isInstalled && (!canAsk || error == NO_AI_ANSWER)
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
            Text("Playlist from text or tags")
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(16.dp),
                modifier = Modifier.verticalScroll(rememberScrollState())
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
                    // Enter hides the keyboard, which covers "Make" on a phone
                    singleLine = true,
                    // Text typed before the server went away can still be cleared
                    enabled = (canRead || request.isNotEmpty()) && !isMaking,
                    isError = error != null,
                    supportingText = (error ?: if (offersTextModel) {
                        "Connect an AI server or download the text model to use text"
                    } else {
                        "Connect an AI server to use text"
                    }.takeUnless {
                        canRead
                    })?.let {
                        {
                            Text(it)
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                if (offersTextModel) {
                    TextModelRow()
                }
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
                tags?.let { words ->
                    Column {
                        Text(
                            text = "Tags",
                            style = MaterialTheme.typography.titleSmall
                        )
                        Text(
                            text = if (words.isEmpty()) {
                                "No tags yet. “Tag songs” adds them, or a song's editor."
                            } else {
                                "Songs with the most picked tags come first."
                            },
                            style = MaterialTheme.typography.bodySmall
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            words.take(
                                if (showsAllTags) {
                                    words.size
                                } else {
                                    FEW_TAGS
                                }
                            ).forEach { word ->
                                val isPicked = word in picked
                                FilterChip(
                                    selected = isPicked,
                                    onClick = {
                                        picked = if (isPicked) {
                                            picked - word
                                        } else {
                                            picked + word
                                        }
                                        error = null
                                    },
                                    enabled = !isMaking,
                                    label = {
                                        Text(word)
                                    },
                                    leadingIcon = if (isPicked) {
                                        {
                                            Icon(
                                                imageVector = Icons.Filled.Check,
                                                contentDescription = null,
                                                modifier = Modifier.size(FilterChipDefaults.IconSize)
                                            )
                                        }
                                    } else {
                                        null
                                    }
                                )
                            }
                        }
                        if (!showsAllTags && words.size > FEW_TAGS) {
                            TextButton(
                                onClick = {
                                    showsAllTags = true
                                }
                            ) {
                                Text("Show all ${words.size}")
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                enabled = (request.isNotBlank() || picked.isNotEmpty()) && !isMaking,
                onClick = {
                    isMaking = true
                    scope.launch {
                        val idea = if (request.isBlank()) {
                            PlaylistIdea(
                                name = picked.joinToString(),
                                wanted = picked
                            )
                        } else {
                            PlaylistMaker.idea(request)?.let {
                                it.copy(
                                    wanted = (it.wanted + picked).distinct(),
                                    avoided = it.avoided - picked,
                                    unlikely = it.unlikely - picked
                                )
                            }
                        }
                        val songs = idea?.let {
                            PlaylistMaker.songs(
                                idea = it,
                                size = size
                            )
                        }.orEmpty()
                        isMaking = false
                        when {
                            idea == null -> error = if (canAsk) {
                                NO_AI_ANSWER
                            } else {
                                "The text model can't read this. Clear the text to use only tags."
                            }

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

private const val NO_AI_ANSWER = "The AI server didn't answer. Clear the text to use only tags."

// Null is all matching songs
private val SIZES = listOf(20, 50, null)

// The most used tags, shown before "Show all"
private const val FEW_TAGS = 20
