package dr.ulysses.ui.components

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.KeyboardActionHandler
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import dr.ulysses.entities.MusicFolder
import dr.ulysses.entities.canKeepFolder
import dr.ulysses.network.NetworkManager
import kotlinx.browser.window
import kotlinx.coroutines.launch

@Composable
actual fun MusicFolderNotice(onConnect: () -> Unit) {
    val folder by MusicFolder.state.collectAsState()
    val isConnected by NetworkManager.isConnected.collectAsState()
    val scope = rememberCoroutineScope()
    var isConnecting by remember {
        mutableStateOf(false)
    }
    if (isConnecting) {
        WebDavDialog(
            onDismiss = {
                isConnecting = false
            }
        )
    }
    if (isConnected || !folder.isKnown) {
        return
    }
    val name = folder.name
    val progress = folder.progress
    when {
        progress != null -> Notice(
            title = "Reading “$name”",
            text = "${progress.first} of ${progress.second} files"
        ) {
            LinearProgressIndicator(
                progress = {
                    progress.first.toFloat() / progress.second.coerceAtLeast(1)
                },
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 12.dp)
            )
        }

        name == null -> Notice(
            title = "Play your music here",
            text = folder.problem ?: "Pick a folder on this computer, or one on Nextcloud or another WebDAV server."
        ) {
            NoticeButtons {
                Button(
                    onClick = MusicFolder::choose
                ) {
                    Text("Choose folder")
                }
                OutlinedButton(
                    onClick = {
                        isConnecting = true
                    }
                ) {
                    Text("Open from Nextcloud")
                }
                OutlinedButton(
                    onClick = onConnect
                ) {
                    Text("Connect to a server")
                }
            }
        }

        // Seen for a moment on each visit, while the server answers
        folder.login != null && !folder.isOpen -> folder.problem?.let {
            Notice(
                title = "“$name” isn't available",
                text = it
            ) {
                NoticeButtons {
                    Button(
                        onClick = {
                            scope.launch {
                                MusicFolder.open()
                            }
                        }
                    ) {
                        Text("Try again")
                    }
                    OutlinedButton(
                        onClick = {
                            isConnecting = true
                        }
                    ) {
                        Text("Change sign-in")
                    }
                    if (canKeepFolder()) {
                        OutlinedButton(
                            onClick = MusicFolder::choose
                        ) {
                            Text("Choose folder")
                        }
                    }
                }
            }
        }

        !folder.isOpen -> Notice(
            title = "Open “$name” to play its songs",
            text = folder.problem ?: if (canKeepFolder()) {
                "The browser asks once more whether Kristine may read it."
            } else {
                "This browser forgets the folder when the page closes, so pick it again."
            }
        ) {
            NoticeButtons {
                // Moved or unplugged, asking for access again can still help once it's back
                Button(
                    onClick = {
                        scope.launch {
                            MusicFolder.open()
                        }
                    }
                ) {
                    Text("Open folder")
                }
                if (canKeepFolder()) {
                    OutlinedButton(
                        onClick = MusicFolder::choose
                    ) {
                        Text("Choose another")
                    }
                }
            }
        }

        folder.songs == 0 -> Notice(
            title = "No songs in “$name”",
            text = folder.problem ?: "Kristine plays MP3, FLAC, M4A, AAC, OGG, Opus, WMA and WAV files."
        ) {
            NoticeButtons {
                Button(
                    onClick = MusicFolder::choose
                ) {
                    Text("Choose another")
                }
            }
        }

        !folder.isKept -> Notice(
            title = "Changes here aren't kept",
            text = "Kristine is open in another tab, or this is a private window. The library lasts until this tab closes."
        )
    }
}

@Composable
private fun Notice(
    title: String,
    text: String,
    actions: @Composable () -> Unit = {},
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp)
            .semantics {
                liveRegion = LiveRegionMode.Polite
            }
    ) {
        Column(
            modifier = Modifier.padding(16.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                text = text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            actions()
        }
    }
}

@Composable
actual fun WebDavRow() {
    val folder by MusicFolder.state.collectAsState()
    var isConnecting by remember {
        mutableStateOf(false)
    }
    ListItem(
        supportingContent = {
            Text(folder.login?.address ?: "Not used")
        },
        modifier = Modifier.clickable {
            isConnecting = true
        }
    ) {
        Text("Music from Nextcloud or WebDAV")
    }
    if (isConnecting) {
        WebDavDialog(
            onDismiss = {
                isConnecting = false
            }
        )
    }
}

/**
 * Asks for the folder on a WebDAV server and opens it; stays open with what's wrong until that works.
 */
@Composable
private fun WebDavDialog(onDismiss: () -> Unit) {
    val login = remember {
        MusicFolder.state.value.login
    }
    val address = rememberTextFieldState(login?.address.orEmpty())
    val user = rememberTextFieldState(login?.user.orEmpty())
    val password = rememberTextFieldState()
    val folder = rememberTextFieldState(login?.folder ?: "Music")
    val scope = rememberCoroutineScope()
    var isBusy by remember {
        mutableStateOf(false)
    }
    var problem by remember {
        mutableStateOf<String?>(null)
    }
    val isComplete = listOf(address, user, password).all {
        it.text.isNotBlank()
    }

    fun connect() {
        if (isBusy || !isComplete) {
            return
        }
        isBusy = true
        scope.launch {
            problem = MusicFolder.connect(
                address = address.text.toString(),
                user = user.text.toString(),
                password = password.text.toString(),
                folder = folder.text.toString()
            )
            isBusy = false
            if (problem == null) {
                onDismiss()
            }
        }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text("Music from Nextcloud or WebDAV")
        },
        text = {
            Column(
                verticalArrangement = Arrangement.spacedBy(12.dp),
                modifier = Modifier.verticalScroll(rememberScrollState())
            ) {
                Text(
                    "The server must allow this page. On Nextcloud, an administrator installs the app WebAppPassword " +
                            "and adds ${window.location.origin} to its allowed origins."
                )
                LoginField(
                    state = address,
                    label = "Address",
                    note = "https://cloud.example.com",
                    keyboardType = KeyboardType.Uri
                )
                LoginField(
                    state = user,
                    label = "User name"
                )
                OutlinedSecureTextField(
                    state = password,
                    label = {
                        Text("App password")
                    },
                    supportingText = {
                        Text("From Nextcloud's settings, Security. This browser keeps it.")
                    },
                    keyboardOptions = KeyboardOptions(
                        autoCorrectEnabled = false,
                        keyboardType = KeyboardType.Password,
                        imeAction = ImeAction.Next
                    ),
                    modifier = Modifier.fillMaxWidth()
                )
                LoginField(
                    state = folder,
                    label = "Folder",
                    note = "Empty for all files",
                    imeAction = ImeAction.Go,
                    onGo = ::connect
                )
                problem?.let {
                    Text(
                        text = it,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.semantics {
                            liveRegion = LiveRegionMode.Polite
                        }
                    )
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = ::connect,
                enabled = isComplete && !isBusy
            ) {
                Text(
                    if (isBusy) {
                        "Connecting…"
                    } else {
                        "Connect"
                    }
                )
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

@Composable
private fun LoginField(
    state: TextFieldState,
    label: String,
    note: String? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
    imeAction: ImeAction = ImeAction.Next,
    onGo: (() -> Unit)? = null,
) = OutlinedTextField(
    state = state,
    label = {
        Text(label)
    },
    supportingText = note?.let {
        {
            Text(it)
        }
    },
    lineLimits = TextFieldLineLimits.SingleLine,
    keyboardOptions = KeyboardOptions(
        autoCorrectEnabled = false,
        keyboardType = keyboardType,
        imeAction = imeAction
    ),
    onKeyboardAction = onGo?.let {
        KeyboardActionHandler {
            it()
        }
    },
    modifier = Modifier.fillMaxWidth()
)

// Below each other where they don't fit side by side
@Composable
private fun NoticeButtons(buttons: @Composable FlowRowScope.() -> Unit) = FlowRow(
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    modifier = Modifier.padding(top = 12.dp),
    content = buttons
)
