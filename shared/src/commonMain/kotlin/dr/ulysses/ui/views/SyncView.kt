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
import dr.ulysses.entities.*
import dr.ulysses.ui.elements.ListScrollbar
import dr.ulysses.ui.elements.SwitchRow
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
    // Suggestions fill the choices; each can still be changed
    // Again on a new direction, which may allow what the last one left out
    LaunchedEffect(
        key1 = state.suggestions,
        key2 = state.direction
    ) {
        choices = choices + state.suggestions.mapValues {
            it.value.choice
        }.filterValues {
            state.direction.allows(
                pulls = it.pulls,
                pushes = it.pushes
            )
        }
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
    val canChangeFiles by canChangeFiles.collectAsState()
    val changes = remember(state.different) {
        changes(state.different)
    }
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
                                enabled = isIdle && (canChangeFiles || !entry.pulls),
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
                    if (!canChangeFiles) {
                        Text(
                            text = "This browser can only read the music folder, so songs only go to the server. " +
                                    "Chrome and Edge can sync both ways.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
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
                differentList(
                    changes = changes,
                    options = Sync.Choice.entries.filter {
                        direction.allows(
                            pulls = it.pulls,
                            pushes = it.pushes
                        )
                    },
                    chosen = choices,
                    enabled = isIdle,
                    reasons = state.suggestions.mapValues { [_, suggestion] ->
                        suggestionText(
                            suggestion = suggestion,
                            direction = direction
                        )
                    },
                    onSuggest = Sync::suggest,
                    onChoose = { paths, choice ->
                        choices = choices + paths.associateWith {
                            choice
                        }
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

/**
 * Songs sorted on both sides whose tags differ the same way, chosen for together: one artist or album spelled
 * differently on many songs is one row. A song whose title differs is a row of its own.
 */
private data class Change(
    val section: Section,
    // Each differing tag: its name, the value here, the value on the server
    val tags: List<Triple<String, String, String>>,
    val songs: List<Sync.Match>,
) {
    val paths = songs.map {
        it.own.path
    }

    enum class Section(
        val title: String,
    ) {
        Artist("Artist"),
        Album("Album"),
        Title("Title"),
    }
}

private fun changes(different: List<Sync.Match>): List<Change> {
    fun tags(match: Sync.Match) = listOfNotNull(
        Triple("Title", match.own.title, match.server.title).takeUnless {
            looksSame(
                a = it.second,
                b = it.third
            )
        },
        Triple("Artist", match.own.artist, match.server.artist).takeUnless {
            looksSame(
                a = it.second,
                b = it.third
            )
        },
        Triple("Album", match.own.album.orEmpty(), match.server.album.orEmpty()).takeUnless {
            looksSame(
                a = it.second,
                b = it.third
            )
        }
    )

    val [titles, others] = different.partition {
        !looksSame(
            a = it.own.title,
            b = it.server.title
        )
    }
    val grouped = others.groupBy(::tags).map { [tags, songs] ->
        Change(
            section = if (tags.first().first == "Artist") {
                Change.Section.Artist
            } else {
                Change.Section.Album
            },
            tags = tags,
            songs = songs
        )
    }.sortedWith(
        compareBy({
            it.section
        }, {
            -it.songs.size
        }, {
            it.tags.first().second.lowercase()
        })
    )
    val byPath = titles.associateBy {
        it.own.path
    }
    val single = bySongName(titles.map {
        it.own
    }).map { own ->
        val match = byPath.getValue(own.path)
        Change(
            section = Change.Section.Title,
            tags = tags(match),
            songs = listOf(match)
        )
    }
    return grouped + single
}

/**
 * The songs sorted differently, as [changes] by section, each with a menu, under a bar choosing for all of them.
 */
private fun LazyListScope.differentList(
    changes: List<Change>,
    options: List<Sync.Choice>,
    chosen: Map<String, Sync.Choice>,
    enabled: Boolean,
    reasons: Map<String, String>,
    onSuggest: () -> Unit,
    onChoose: (List<String>, Sync.Choice) -> Unit,
) {
    if (changes.isEmpty()) {
        return
    }
    val allPaths = changes.flatMap(Change::paths)
    item(
        key = "different"
    ) {
        Column {
            SectionHeader(
                title = "Sorted differently (${songs(allPaths.size)}, ${changes.size} changes)"
            )
            Text(
                text = "Each change shows here → on the server",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(
                    horizontal = 16.dp
                )
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(
                    horizontal = 8.dp
                )
            ) {
                Text(
                    text = "Set all:",
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(
                        start = 8.dp
                    )
                )
                options.forEach { option ->
                    TextButton(
                        enabled = enabled,
                        onClick = {
                            onChoose(
                                allPaths,
                                option
                            )
                        }
                    ) {
                        Text(option.label)
                    }
                }
                Spacer(
                    modifier = Modifier.weight(1f)
                )
                FilledTonalButton(
                    enabled = enabled,
                    onClick = onSuggest
                ) {
                    Text("Suggest")
                }
            }
        }
    }
    changes.groupBy(Change::section).forEach { [section, inSection] ->
        item(
            key = "different/${section.name}"
        ) {
            Text(
                text = section.title,
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(
                    start = 16.dp,
                    top = 8.dp
                )
            )
        }
        items(
            items = inSection,
            key = {
                "different/${it.paths.first()}"
            }
        ) { change ->
            // One choice for the row; songs chosen apart before show as mixed
            val choices = change.paths.map { path ->
                chosen[path]?.takeIf {
                    it in options
                } ?: Sync.Choice.Leave
            }.distinct()
            val song = change.songs.first().own
            // Songs of a row share their tags, so the first one's reason is the row's
            val reason = reasons[change.paths.first()]
            ListItem(
                overlineContent = if (section == Change.Section.Title) {
                    {
                        Text(
                            text = artistAndAlbum(song),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                } else {
                    null
                },
                supportingContent = listOfNotNull(
                    songs(change.songs.size).takeIf {
                        section != Change.Section.Title
                    },
                    reason
                ).takeIf {
                    it.isNotEmpty()
                }?.let { lines ->
                    {
                        Text(lines.joinToString(" · "))
                    }
                },
                trailingContent = {
                    ChoiceMenu(
                        text = choices.singleOrNull()?.label ?: "Mixed",
                        options = options,
                        label = Sync.Choice::label,
                        enabled = enabled,
                        onChoose = {
                            onChoose(
                                change.paths,
                                it
                            )
                        }
                    )
                }
            ) {
                Column {
                    change.tags.forEach { [name, here, server] ->
                        // The tag's name only where it isn't the section's
                        val prefix = if (name == section.title) {
                            ""
                        } else {
                            "$name: "
                        }
                        Text(
                            text = "$prefix${here.ifEmpty { "–" }}  →  ${server.ifEmpty { "–" }}",
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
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
        ) {
            Text(
                text = headline(item),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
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
        ListItem(
            supportingContent = {
                Text(
                    text = supporting(item),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            },
            trailingContent = {
                ChoiceMenu(
                    text = label(choice),
                    options = options,
                    label = label,
                    enabled = enabled,
                    onChoose = {
                        onChoose(
                            key(item),
                            it
                        )
                    }
                )
            }
        ) {
            Text(
                text = headline(item),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * A button showing [text] that opens a menu of [options].
 */
@Composable
private fun <C> ChoiceMenu(
    text: String,
    options: List<C>,
    label: (C) -> String,
    enabled: Boolean,
    onChoose: (C) -> Unit,
) {
    var isExpanded by remember {
        mutableStateOf(false)
    }
    Box {
        TextButton(
            enabled = enabled,
            onClick = {
                isExpanded = true
            }
        ) {
            Text(text)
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
                        onChoose(option)
                        isExpanded = false
                    }
                )
            }
        }
    }
}

/**
 * "Suggests Mine: reason", with the directions that can apply it when the chosen one can't, so a suggestion this
 * direction leaves out isn't mistaken for "Leave".
 */
private fun suggestionText(
    suggestion: SortSuggestion,
    direction: Sync.Direction,
): String {
    val choice = suggestion.choice
    val needs = Sync.Direction.entries.filter {
        it.allows(
            pulls = choice.pulls,
            pushes = choice.pushes
        )
    }.takeUnless {
        direction in it
    }?.joinToString(
        separator = " or ",
        prefix = " (needs ",
        postfix = ")"
    ) {
        it.label
    }.orEmpty()
    return "Suggests ${choice.label}$needs: ${suggestion.reason}"
}
