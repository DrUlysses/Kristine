package dr.ulysses.ui.views

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dr.ulysses.entities.Song
import dr.ulysses.entities.Sync
import dr.ulysses.entities.albumOf
import dr.ulysses.entities.artistOf
import dr.ulysses.ui.elements.ListScrollbar
import dr.ulysses.ui.elements.songs

/**
 * Also the title of the sync screen.
 */
const val SYNC = "Sync"

/**
 * Compares this library with the connected server's, then copies and sorts songs and playlists in the chosen
 * direction.
 */
@Composable
fun SyncView() {
    val state by Sync.state.collectAsState()
    // Copies can be large, so nothing is checked at first; a new comparison starts over
    var download by remember(state.missingHere) {
        mutableStateOf(emptySet<String>())
    }
    var upload by remember(state.missingThere) {
        mutableStateOf(emptySet<String>())
    }
    var copyPlaylists by remember(state.playlists) {
        mutableStateOf(emptySet<String>())
    }
    var choices by remember(state.different) {
        mutableStateOf(emptyMap<String, Sync.Choice>())
    }
    var strategies by remember(state.playlists) {
        mutableStateOf(emptyMap<String, Sync.PlaylistStrategy>())
    }
    LaunchedEffect(Unit) {
        if (!state.isCompared) {
            Sync.compare()
        }
    }
    val direction = state.direction
    val missingHere = remember(state.missingHere) {
        bySongName(state.missingHere)
    }
    val missingThere = remember(state.missingThere) {
        bySongName(state.missingThere)
    }
    val playlistsHere = state.playlists.filter {
        it.own == null
    }
    val playlistsThere = state.playlists.filter {
        it.server == null
    }
    val playlistsDifferent = state.playlists.filter {
        it.own != null && it.server != null
    }
    val showsHere = state.copySongs && direction.pulls
    val showsThere = state.copySongs && direction.pushes
    val isIdle = state.step == null
    val hasWork = state.sortSongs && direction.pulls && state.sortHere.isNotEmpty() ||
            state.sortSongs && direction.pushes && state.sortThere.isNotEmpty() ||
            showsHere && download.isNotEmpty() ||
            showsThere && upload.isNotEmpty() ||
            copyPlaylists.isNotEmpty() ||
            choices.values.any {
                it != Sync.Choice.Leave
            } ||
            strategies.values.any {
                it != Sync.PlaylistStrategy.Leave
            }
    val listState = rememberLazyListState()

    Box(
        modifier = Modifier.fillMaxSize()
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize()
        ) {
            item {
                Column(
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                    modifier = Modifier.padding(16.dp)
                ) {
                    SingleChoiceSegmentedButtonRow(
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Sync.Direction.entries.forEachIndexed { index, entry ->
                            SegmentedButton(
                                selected = direction == entry,
                                enabled = isIdle,
                                onClick = {
                                    Sync.setDirection(entry)
                                },
                                shape = SegmentedButtonDefaults.itemShape(
                                    index = index,
                                    count = Sync.Direction.entries.size
                                )
                            ) {
                                Text(entry.label)
                            }
                        }
                    }
                    SwitchRow(
                        text = "Copy missing songs",
                        checked = state.copySongs,
                        enabled = isIdle,
                        onCheckedChange = Sync::setCopySongs
                    )
                    SwitchRow(
                        text = "Sort unsorted songs",
                        checked = state.sortSongs,
                        enabled = isIdle,
                        onCheckedChange = Sync::setSortSongs
                    )
                    state.step?.let { step ->
                        Text(
                            text = if (state.total > 0) {
                                "$step ${state.done} of ${state.total}"
                            } else {
                                step
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        LinearProgressIndicator(
                            progress = {
                                state.done / state.total.coerceAtLeast(1).toFloat()
                            },
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                    state.result?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    if (state.isCompared && state.sortSongs) {
                        Text(
                            text = listOfNotNull(
                                "${songs(state.sortHere.size)} unsorted here match the server's sorted songs".takeIf {
                                    direction.pulls
                                },
                                "${songs(state.sortThere.size)} unsorted on the server match yours".takeIf {
                                    direction.pushes
                                },
                            ).joinToString(
                                separator = ". ",
                                postfix = ": they take the title, artist, album and cover of their copy."
                            ),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            enabled = isIdle && state.isCompared && hasWork,
                            onClick = {
                                Sync.sync(
                                    download = missingHere.filter {
                                        it.path in download
                                    },
                                    upload = missingThere.filter {
                                        it.path in upload
                                    },
                                    choices = choices,
                                    strategies = strategies,
                                    copyPlaylists = copyPlaylists
                                )
                            }
                        ) {
                            Text(SYNC)
                        }
                        TextButton(
                            enabled = isIdle,
                            onClick = Sync::compare
                        ) {
                            Text("Compare again")
                        }
                    }
                }
                HorizontalDivider()
            }
            if (state.isCompared) {
                if (showsHere) {
                    checkList(
                        title = "Missing here",
                        items = missingHere,
                        key = Song::path,
                        headline = Song::title,
                        supporting = ::artistAndAlbum,
                        checked = download,
                        enabled = isIdle,
                        onCheckedChange = {
                            download = it
                        }
                    )
                }
                if (showsThere) {
                    checkList(
                        title = "Missing on the server",
                        items = missingThere,
                        key = Song::path,
                        headline = Song::title,
                        supporting = ::artistAndAlbum,
                        checked = upload,
                        enabled = isIdle,
                        onCheckedChange = {
                            upload = it
                        }
                    )
                }
                choiceList(
                    title = "Sorted differently",
                    items = state.different,
                    key = {
                        it.own.path
                    },
                    headline = {
                        it.own.title
                    },
                    supporting = {
                        "Here: ${artistAndAlbum(it.own)}\nServer: ${it.server.title} · ${artistAndAlbum(it.server)}"
                    },
                    options = Sync.Choice.entries.filter {
                        direction.allows(
                            pulls = it.pulls,
                            pushes = it.pushes
                        )
                    },
                    label = Sync.Choice::label,
                    chosen = choices,
                    default = Sync.Choice.Leave,
                    enabled = isIdle,
                    onChoose = { key, choice ->
                        choices = choices + (key to choice)
                    }
                )
                if (direction.pulls) {
                    checkList(
                        title = "Playlists missing here",
                        items = playlistsHere,
                        key = Sync.PlaylistPair::name,
                        headline = Sync.PlaylistPair::name,
                        supporting = {
                            songs(it.server?.songs.orEmpty().size)
                        },
                        checked = copyPlaylists,
                        enabled = isIdle,
                        onCheckedChange = {
                            copyPlaylists = it
                        }
                    )
                }
                if (direction.pushes) {
                    checkList(
                        title = "Playlists missing on the server",
                        items = playlistsThere,
                        key = Sync.PlaylistPair::name,
                        headline = Sync.PlaylistPair::name,
                        supporting = {
                            songs(it.own?.songs.orEmpty().size)
                        },
                        checked = copyPlaylists,
                        enabled = isIdle,
                        onCheckedChange = {
                            copyPlaylists = it
                        }
                    )
                }
                choiceList(
                    title = "Playlists with different songs",
                    items = playlistsDifferent,
                    key = Sync.PlaylistPair::name,
                    headline = Sync.PlaylistPair::name,
                    supporting = {
                        "Here ${songs(it.own?.songs.orEmpty().size)}, server ${songs(it.server?.songs.orEmpty().size)}"
                    },
                    options = Sync.PlaylistStrategy.entries.filter {
                        direction.allows(
                            pulls = it.pulls,
                            pushes = it.pushes
                        )
                    },
                    label = Sync.PlaylistStrategy::label,
                    chosen = strategies,
                    default = Sync.PlaylistStrategy.Leave,
                    enabled = isIdle,
                    onChoose = { key, strategy ->
                        strategies = strategies + (key to strategy)
                    }
                )
            }
        }
        ListScrollbar(
            state = listState
        )
    }
}

private fun bySongName(songs: List<Song>) = songs.sortedWith(compareBy({
    artistOf(it).lowercase()
}, {
    albumOf(it)?.lowercase()
}, {
    it.title
}))

private fun artistAndAlbum(song: Song) = listOfNotNull(
    artistOf(song),
    albumOf(song)
).joinToString(" · ")

@Composable
private fun SwitchRow(
    text: String,
    checked: Boolean,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    ListItem(
        headlineContent = {
            Text(text)
        },
        trailingContent = {
            Switch(
                checked = checked,
                enabled = enabled,
                // The row toggles it
                onCheckedChange = null
            )
        },
        modifier = Modifier.toggleable(
            value = checked,
            enabled = enabled,
            role = Role.Switch,
            onValueChange = onCheckedChange
        )
    )
}

@Composable
private fun SectionHeader(
    title: String,
    action: @Composable () -> Unit = {},
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(
            start = 16.dp,
            end = 8.dp,
            top = 8.dp
        )
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.weight(1f)
        )
        action()
    }
}

/**
 * [items] with a checkbox each, under [title] with Check all/none; nothing when [items] is empty.
 */
private fun <T> LazyListScope.checkList(
    title: String,
    items: List<T>,
    key: (T) -> String,
    headline: (T) -> String,
    supporting: (T) -> String,
    checked: Set<String>,
    enabled: Boolean,
    onCheckedChange: (Set<String>) -> Unit,
) {
    if (items.isEmpty()) {
        return
    }
    val keys = items.mapTo(HashSet(), key)
    val isAllChecked = checked.containsAll(keys)
    item(
        key = title
    ) {
        SectionHeader(
            title = "$title (${items.size})"
        ) {
            TextButton(
                enabled = enabled,
                onClick = {
                    onCheckedChange(
                        if (isAllChecked) {
                            checked - keys
                        } else {
                            checked + keys
                        }
                    )
                }
            ) {
                Text(
                    if (isAllChecked) {
                        "Check none"
                    } else {
                        "Check all"
                    }
                )
            }
        }
    }
    items(
        items = items,
        key = {
            "$title/${key(it)}"
        }
    ) { item ->
        val isChecked = key(item) in checked
        ListItem(
            leadingContent = {
                Checkbox(
                    checked = isChecked,
                    // The row toggles it
                    onCheckedChange = null
                )
            },
            headlineContent = {
                Text(
                    text = headline(item),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            supportingContent = {
                Text(
                    text = supporting(item),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            modifier = Modifier.toggleable(
                value = isChecked,
                enabled = enabled,
                role = Role.Checkbox,
                onValueChange = { check ->
                    onCheckedChange(
                        if (check) {
                            checked + key(item)
                        } else {
                            checked - key(item)
                        }
                    )
                }
            )
        )
    }
}

/**
 * [items] under [title], each with a menu of [options]; nothing when [items] is empty.
 */
private fun <T, C> LazyListScope.choiceList(
    title: String,
    items: List<T>,
    key: (T) -> String,
    headline: (T) -> String,
    supporting: (T) -> String,
    options: List<C>,
    label: (C) -> String,
    chosen: Map<String, C>,
    default: C,
    enabled: Boolean,
    onChoose: (String, C) -> Unit,
) {
    if (items.isEmpty()) {
        return
    }
    item(
        key = title
    ) {
        SectionHeader(
            title = "$title (${items.size})"
        )
    }
    items(
        items = items,
        key = {
            "$title/${key(it)}"
        }
    ) { item ->
        // A choice the direction no longer allows counts as the default
        val choice = chosen[key(item)]?.takeIf {
            it in options
        } ?: default
        var isExpanded by remember {
            mutableStateOf(false)
        }
        ListItem(
            headlineContent = {
                Text(
                    text = headline(item),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            supportingContent = {
                Text(
                    text = supporting(item),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            },
            trailingContent = {
                Box {
                    TextButton(
                        enabled = enabled,
                        onClick = {
                            isExpanded = true
                        }
                    ) {
                        Text(label(choice))
                        Icon(
                            imageVector = Icons.Default.ArrowDropDown,
                            contentDescription = null
                        )
                    }
                    DropdownMenu(
                        expanded = isExpanded,
                        onDismissRequest = {
                            isExpanded = false
                        }
                    ) {
                        options.forEach { option ->
                            DropdownMenuItem(
                                text = {
                                    Text(label(option))
                                },
                                onClick = {
                                    onChoose(
                                        key(item),
                                        option
                                    )
                                    isExpanded = false
                                }
                            )
                        }
                    }
                }
            }
        )
    }
}
