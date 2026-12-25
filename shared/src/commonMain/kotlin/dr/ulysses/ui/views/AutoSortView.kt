package dr.ulysses.ui.views

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dr.ulysses.entities.AutoSort
import dr.ulysses.entities.plainAlbum
import dr.ulysses.ui.elements.ListScrollbar
import dr.ulysses.ui.elements.songs

/**
 * Also the title of the auto-sort screen.
 */
const val AUTO_SORT = "Auto-sort"

/**
 * The unsorted songs that match the catalog closely, all checked, to sort at once; the rest can be looked up further,
 * and those finds are checked only when the sound matched, or stay for a manual look.
 */
@Composable
fun AutoSortView() {
    val state by AutoSort.state.collectAsState()
    // What the user chose, by path, over the default
    var choices by remember {
        mutableStateOf(emptyMap<String, Boolean>())
    }
    LaunchedEffect(Unit) {
        AutoSort.start()
    }
    // Once per change: the confidence rules run over every match
    val proposals = remember(state.matches) {
        state.proposals
    }
    val selected = proposals.filter {
        choices[it.song.path] ?: it.isSure()
    }
    val listState = rememberLazyListState()

    Column(
        modifier = Modifier.fillMaxSize()
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(12.dp),
            modifier = Modifier.padding(16.dp)
        ) {
            if (state.isRunning) {
                Text(
                    text = "Looking up ${state.checked} of ${state.total} songs",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                LinearProgressIndicator(
                    progress = {
                        state.checked / state.total.coerceAtLeast(1).toFloat()
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }
            state.further?.let { [done, total] ->
                Text(
                    text = "Looking further: $done of ${songs(total)}",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                LinearProgressIndicator(
                    progress = {
                        done / total.coerceAtLeast(1).toFloat()
                    },
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Text(
                text = "${songs(proposals.size)} match the catalog closely. Uncheck any that are wrong; " +
                        "sorting gives the others the shown title and artist, keeps their album, and files them in " +
                        "Artist / Album folders. " +
                        "Songs not listed stay in Manage Library for a manual look.",
                style = MaterialTheme.typography.bodyMedium
            )
            if (!state.isRunning && state.further == null && proposals.size < state.total) {
                Text(
                    text = "Look further searches more catalogs for those and listens on YouTube, about a minute " +
                            "per song. It checks only what sounds the same.",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
            val sorting = state.sorting
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    enabled = selected.isNotEmpty() && sorting == null,
                    onClick = {
                        AutoSort.sort(selected)
                    }
                ) {
                    Text(
                        if (sorting != null) {
                            "Sorting ${sorting.first} of ${sorting.second}…"
                        } else {
                            "Sort ${songs(selected.size)}"
                        }
                    )
                }
                if (state.further != null) {
                    OutlinedButton(
                        onClick = AutoSort::stopLookingFurther
                    ) {
                        Text("Stop looking")
                    }
                } else if (!state.isRunning && proposals.size < state.total) {
                    OutlinedButton(
                        onClick = AutoSort::lookFurther
                    ) {
                        Text("Look further")
                    }
                }
            }
        }
        HorizontalDivider()
        Box(
            modifier = Modifier.weight(1f)
        ) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize()
            ) {
                items(
                    items = proposals,
                    key = {
                        it.song.path
                    }
                ) { proposal ->
                    (val title, val artist, val album, val soundMatch) = proposal.match
                    val isChecked = choices[proposal.song.path] ?: proposal.isSure()
                    ListItem(
                        leadingContent = {
                            Checkbox(
                                checked = isChecked,
                                // The row toggles it
                                onCheckedChange = null
                            )
                        },
                        overlineContent = {
                            Text(
                                text = proposal.song.path.substringAfterLast('/'),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        supportingContent = {
                            Text(
                                text = listOfNotNull(
                                    artist,
                                    (AutoSort.albumToKeep(proposal.song) ?: album)?.let(::plainAlbum),
                                    if (soundMatch != null) {
                                        "same sound"
                                    } else {
                                        "same name"
                                    }
                                ).joinToString(" · "),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        modifier = Modifier.toggleable(
                            value = isChecked,
                            enabled = state.sorting == null,
                            role = Role.Checkbox,
                            onValueChange = { checked ->
                                choices = choices + (proposal.song.path to checked)
                            }
                        )
                    ) {
                        Text(
                            text = title,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            ListScrollbar(
                state = listState
            )
        }
    }
}
