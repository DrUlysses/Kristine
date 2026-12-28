package dr.ulysses.ui.views

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dr.ulysses.Platform
import dr.ulysses.api.external.AiServer
import dr.ulysses.api.external.LanguageModel
import dr.ulysses.api.external.findAiServers
import dr.ulysses.api.internal.LibraryClient
import dr.ulysses.entities.*
import dr.ulysses.models.MainViewModel
import dr.ulysses.network.NetworkManager
import dr.ulysses.network.canPlayServerSongsHere
import dr.ulysses.platform
import dr.ulysses.ui.components.WebDavRow
import dr.ulysses.ui.elements.LicensesDialog
import dr.ulysses.ui.elements.RadioRow
import dr.ulysses.ui.elements.SwitchRow
import dr.ulysses.ui.elements.TextModelRow
import io.github.vinceglb.filekit.dialogs.compose.rememberDirectoryPickerLauncher
import io.github.vinceglb.filekit.path
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * This device's settings and, while connected, the server's below them; a row opens a dialog that edits it.
 *
 * @param onPendingSaveJobsChanged The screen may only be left once these saves are done
 */
@Composable
fun Settings(
    onPendingSaveJobsChanged: (List<Job>) -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    val isConnected by NetworkManager.isConnected.collectAsState()
    val serverType by NetworkManager.serverType.collectAsState()
    val server by NetworkManager.currentServer.collectAsState()
    val pendingSaves = remember {
        mutableStateListOf<Job>()
    }
    var device by remember {
        mutableStateOf(emptyMap<SettingKey, String>())
    }
    var remote by remember {
        mutableStateOf<Map<SettingKey, String>?>(null)
    }
    var showLicenses by remember {
        mutableStateOf(false)
    }
    var editing by remember {
        mutableStateOf<Editing?>(null)
    }

    // The browser's dialog changes it while this screen is open
    val musicFolder by remember {
        SettingsRepository.observe(SettingKey.SongsPath)
    }.collectAsState(null)

    LaunchedEffect(Unit) {
        onPendingSaveJobsChanged(pendingSaves)
        device = SettingsRepository.getAll().toValues()
    }
    // Only a Kristine server has settings to edit
    LaunchedEffect(
        key1 = isConnected,
        key2 = serverType
    ) {
        remote = if (isConnected && serverType.canManageLibrary) {
            LibraryClient.settings().toValues()
        } else {
            null
        }
    }

    fun save(
        setting: Setting,
        onServer: Boolean,
    ) {
        val change = setting.key to setting.value.orEmpty()
        if (onServer) {
            remote = remote?.plus(change)
        } else {
            device = device + change
        }
        val job = scope.launch {
            if (onServer) {
                LibraryClient.saveSetting(setting)
            } else {
                SettingsRepository.upsert(setting)
            }
            // The changed folder's library is scanned again, in the background
            if (setting.key == SettingKey.SongsPath) {
                MainViewModel.scanLibrary(
                    onServer = onServer
                )
            }
        }
        pendingSaves.add(job)
        job.invokeOnCompletion {
            pendingSaves.remove(job)
        }
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        // The last row can scroll above the floating button
        contentPadding = PaddingValues(
            bottom = 88.dp
        )
    ) {
        item {
            SectionHeader(
                title = "This device",
                note = null
            )
        }
        items(
            when (platform) {
                Platform.Ios -> DEVICE_KEYS - FOLDER_KEYS // the app has only its own folder
                Platform.Web -> WEB_KEYS
                Platform.Android, Platform.Desktop -> DEVICE_KEYS
            }
        ) { key ->
            SettingRow(
                key = key,
                value = if (key == SettingKey.SongsPath) {
                    musicFolder.orEmpty()
                } else {
                    device[key].orEmpty()
                },
                onClick = {
                    // A browser shows no paths to edit, only its own dialog
                    if (key == SettingKey.SongsPath && !canPlayServerSongsHere) {
                        chooseMusicFolder()
                    } else {
                        editing = Editing(
                            key = key,
                            onServer = false
                        )
                    }
                }
            )
            if (key == SettingKey.SongsPath) {
                WebDavRow()
            }
        }
        // Only Android freezes an app that isn't open
        if (platform == Platform.Android) {
            item {
                // shortcut: Android asks for the notification permission itself; ask here once targetSdk is 33 or higher
                SwitchRow(
                    text = label(SettingKey.KeepRunning),
                    supportingText = description(SettingKey.KeepRunning),
                    checked = device[SettingKey.KeepRunning].toBoolean(),
                    onCheckedChange = {
                        save(
                            setting = Setting(
                                key = SettingKey.KeepRunning,
                                value = it.toString()
                            ),
                            onServer = false
                        )
                    }
                )
            }
        }
        // shortcut: only for the phone; the desktop app could use it too, show it there once it is tested
        if (platform == Platform.Android) {
            item {
                TextModelRow()
            }
        }
        val serverValues = remote
        if (serverValues != null) {
            item {
                HorizontalDivider(
                    modifier = Modifier.padding(
                        vertical = 8.dp
                    )
                )
                SectionHeader(
                    title = "Server",
                    note = "Changes apply to ${server?.first ?: "the server"} and its library"
                )
            }
            items(SERVER_KEYS) { key ->
                SettingRow(
                    key = key,
                    value = serverValues[key].orEmpty(),
                    onClick = {
                        editing = Editing(
                            key = key,
                            onServer = true
                        )
                    }
                )
            }
        }
        item {
            HorizontalDivider(
                modifier = Modifier.padding(
                    vertical = 8.dp
                )
            )
            ListItem(
                supportingContent = {
                    Text("Kristine and the libraries in it")
                },
                modifier = Modifier.clickable {
                    showLicenses = true
                }
            ) {
                Text("Licenses")
            }
        }
    }

    if (showLicenses) {
        LicensesDialog(
            onDismiss = {
                showLicenses = false
            }
        )
    }
    editing?.let { edit ->
        SettingDialog(
            key = edit.key,
            value = if (edit.onServer) {
                remote?.get(edit.key)
            } else {
                device[edit.key]
            }.orEmpty(),
            onServer = edit.onServer,
            aiServer = if (edit.onServer) {
                remote?.get(SettingKey.AiServer)
            } else {
                device[SettingKey.AiServer]
            }.orEmpty(),
            onDismiss = {
                editing = null
            },
            onSave = { value ->
                editing = null
                save(
                    setting = Setting(
                        key = edit.key,
                        value = value
                    ),
                    onServer = edit.onServer
                )
            }
        )
    }
}

/**
 * The setting being edited, of the server or of this device.
 */
private data class Editing(
    val key: SettingKey,
    val onServer: Boolean,
)

@Composable
private fun SectionHeader(
    title: String,
    note: String?,
) {
    Column(
        modifier = Modifier.padding(
            start = 16.dp,
            end = 16.dp,
            top = 16.dp,
            bottom = 8.dp
        )
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.primary
        )
        note?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun SettingRow(
    key: SettingKey,
    value: String,
    onClick: () -> Unit,
) {
    ListItem(
        supportingContent = {
            Text(
                text = when {
                    key == SettingKey.AmplifyDelayMs -> "${value.ifBlank { "0" }} ms"
                    value.isBlank() -> "Not set"
                    isSecret(key) -> "••••••••"
                    else -> value
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        },
        modifier = Modifier.clickable(
            onClick = onClick
        )
    ) {
        Text(label(key))
    }
}

@Composable
private fun SettingDialog(
    key: SettingKey,
    value: String,
    onServer: Boolean,
    aiServer: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
) {
    var text by remember {
        mutableStateOf(value)
    }
    // A picker only knows this device's files
    val canBrowse = !onServer
    // The browser has no files to pick
    val hasFiles by produceState(
        initialValue = false
    ) {
        this.value = canBrowse && musicFolder() != null
    }
    val folderPicker = rememberDirectoryPickerLauncher(
        directory = text.ifBlank {
            null
        }?.let(::pickerFolder)
    ) { folder ->
        folder?.path?.let {
            text = it
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(label(key))
        },
        text = {
            Column {
                Text(
                    text = description(key),
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(
                        bottom = 16.dp
                    )
                )
                if (key == SettingKey.AmplifyDelayMs) {
                    val delayMs = text.toIntOrNull() ?: 0
                    Text(
                        text = "$delayMs ms",
                        style = MaterialTheme.typography.titleMedium
                    )
                    val slider = rememberSliderState(
                        trackRange = -MAX_AMPLIFY_DELAY_MS..MAX_AMPLIFY_DELAY_MS
                    )
                    slider.value = delayMs.toFloat()
                    Slider(
                        state = slider,
                        onValueChange = {
                            // Steps of 10 ms: finer than that can't be heard
                            text = ((it / 10).roundToInt() * 10).toString()
                        }
                    )
                } else {
                    when (key) {
                        SettingKey.AiServer -> AiServerChoices(
                            selected = text,
                            onServer = onServer,
                            onSelect = {
                                text = it
                            }
                        )

                        SettingKey.AiModel -> AiModelChoices(
                            selected = text,
                            aiServer = aiServer,
                            onSelect = {
                                text = it
                            }
                        )

                        else -> {}
                    }
                    OutlinedTextField(
                        value = text,
                        onValueChange = {
                            text = it
                        },
                        label = {
                            Text(label(key))
                        },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (hasFiles && key in FOLDER_KEYS) {
                    TextButton(
                        onClick = {
                            folderPicker.launch()
                        }
                    ) {
                        Text("Choose folder")
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onSave(text.trim())
                }
            ) {
                Text("Save")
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

private fun List<Setting>.toValues() = associate {
    it.key to it.value.orEmpty()
}

private val FOLDER_KEYS = setOf(
    SettingKey.SongsPath,
    SettingKey.PlaylistPath
)

private const val MAX_AMPLIFY_DELAY_MS = 500f

// Without those the app keeps itself, and the switch below them
private val DEVICE_KEYS = buildList {
    addAll(SettingKey.entries)
    remove(SettingKey.RecentServers)
    remove(SettingKey.LastQueue)
    remove(SettingKey.KeepRunning)
    remove(SettingKey.GameBestScore)
    remove(SettingKey.OwnLibrary)
    remove(SettingKey.LastCastDevice)
    removeAll(DEVICE_SECRETS)
}

// A browser has no files but the music folder's and doesn't play along with a server
private val WEB_KEYS = buildList {
    addAll(DEVICE_KEYS)
    remove(SettingKey.PlaylistPath)
    remove(SettingKey.AmplifyDelayMs)
}

// How this device's speaker lags is this device's own
private val SERVER_KEYS = DEVICE_KEYS - SettingKey.AmplifyDelayMs

private fun label(key: SettingKey) = when (key) {
    SettingKey.SongsPath -> "Music folder"
    SettingKey.PlaylistPath -> "Playlist folder"
    SettingKey.AcoustIdApiKey -> "AcoustID key"
    SettingKey.DiscogsToken -> "Discogs token"
    SettingKey.RecentServers -> "Recent servers"
    SettingKey.LastQueue -> "Last queue"
    SettingKey.AmplifyDelayMs -> "Amplify delay"
    SettingKey.AiServer -> "AI server"
    SettingKey.AiModel -> "AI model"
    SettingKey.KeepRunning -> "Keep running in the background"
    SettingKey.OwnLibrary -> "Own library"
    SettingKey.ServerKeys -> "Server keys"
    SettingKey.GameBestScore -> "Best score"
    SettingKey.MpdPasswords -> "MPD passwords"
    SettingKey.LastCastDevice -> "Last Cast device"
}

private fun description(key: SettingKey) = when (key) {
    SettingKey.SongsPath -> "Where the library's songs are. Sorted songs are filed here; empty uses the music folder in Kristine's own folder."
    SettingKey.PlaylistPath -> "Where playlists are kept."
    SettingKey.AcoustIdApiKey -> "Identifies songs by their sound. A free application key from acoustid.org."
    SettingKey.DiscogsToken -> "Finds the albums of rare songs in Auto-sort. A free personal access token from discogs.com, under Settings, Developers."
    SettingKey.AmplifyDelayMs -> "While amplifying, how much later this device's speaker sounds than the server's, e.g. about 200 ms over Bluetooth. Raise it when this device sounds behind the server, lower it when it sounds ahead."
    SettingKey.AiServer -> "A local model server (llama.cpp, LM Studio or Ollama) that tags songs, builds playlists and helps sort. On a server, the address the server uses."
    SettingKey.AiModel -> "Which of the AI server's models to use. Empty uses its first."
    SettingKey.KeepRunning -> "A notification keeps Kristine reachable for other devices while it isn't open. Uses some battery."
    // Never listed
    SettingKey.RecentServers,
    SettingKey.LastQueue,
    SettingKey.OwnLibrary,
    SettingKey.ServerKeys,
    SettingKey.GameBestScore,
    SettingKey.MpdPasswords,
    SettingKey.LastCastDevice,
        -> ""
}

private fun isSecret(key: SettingKey) = key == SettingKey.AcoustIdApiKey || key == SettingKey.DiscogsToken

/**
 * Off and the model servers found on this device and the LAN; a server's own setting leaves out this device's
 * localhost, which the server can't reach.
 */
@Composable
private fun AiServerChoices(
    selected: String,
    onServer: Boolean,
    onSelect: (String) -> Unit,
) {
    val found by produceState<List<AiServer>?>(
        initialValue = null
    ) {
        value = findAiServers().filterNot {
            onServer && it.isLocal
        }
    }
    RadioRow(
        selected = selected.isBlank(),
        onClick = {
            onSelect("")
        }
    ) {
        Text("Off")
    }
    val servers = found
    if (servers == null) {
        Text(
            text = "Looking for AI servers…",
            style = MaterialTheme.typography.bodySmall
        )
        LinearProgressIndicator(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    vertical = 8.dp
                )
        )
    } else {
        servers.forEach { server ->
            RadioRow(
                selected = selected.trimEnd('/') == server.baseUrl,
                onClick = {
                    onSelect(server.baseUrl)
                }
            ) {
                Text("${server.baseUrl} · ${server.models.first()}")
            }
        }
        if (servers.isEmpty()) {
            Text(
                text = "None found. Type the address of one below.",
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

/**
 * The AI server's first model (empty) and each model it offers.
 */
@Composable
private fun AiModelChoices(
    selected: String,
    aiServer: String,
    onSelect: (String) -> Unit,
) {
    val models by produceState(
        initialValue = emptyList(),
        key1 = aiServer
    ) {
        value = aiServer.takeIf {
            it.isNotBlank()
        }?.let {
            LanguageModel.probe(it)
        }.orEmpty()
    }
    RadioRow(
        selected = selected.isBlank(),
        onClick = {
            onSelect("")
        }
    ) {
        Text("The server's first")
    }
    models.forEach { model ->
        RadioRow(
            selected = selected == model,
            onClick = {
                onSelect(model)
            }
        ) {
            Text(model)
        }
    }
}
