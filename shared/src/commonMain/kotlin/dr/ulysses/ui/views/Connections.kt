package dr.ulysses.ui.views

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Dns
import androidx.compose.material.icons.filled.History
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import dr.ulysses.entities.Sync
import dr.ulysses.entities.canSync
import dr.ulysses.entities.openMusicFolder
import dr.ulysses.network.*
import dr.ulysses.ui.elements.MpdPasswordField
import dr.ulysses.ui.elements.toClipEntry
import kotlinx.coroutines.launch

/**
 * [onSync] opens Sync with the connected Kristine server.
 */
@Composable
fun Connections(onSync: () -> Unit) {
    val localServer by NetworkManager.localServer.collectAsState()
    val discoveredServers by NetworkManager.discoveredServers.collectAsState()
    val currentServer by NetworkManager.currentServer.collectAsState()
    val isConnected by NetworkManager.isConnected.collectAsState()
    val serverType by NetworkManager.serverType.collectAsState()
    val playOn by NetworkManager.playOn.collectAsState()
    val certificateChange by NetworkManager.certificateChange.collectAsState()
    val clipboard = LocalClipboard.current

    // What another device needs to connect here, copied right away; null where this device runs no server
    val ownServer = localServer.addresses.firstOrNull()
        ?.takeIf {
            localServer.fingerprint != null
        }?.let {
            serverText(
                address = it,
                port = localServer.port
            )
        }
    LaunchedEffect(ownServer) {
        ownServer?.let {
            clipboard.setClipEntry(it.toClipEntry())
        }
    }

    Column(
        verticalArrangement = Arrangement.spacedBy(16.dp),
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp)
    ) {
        certificateChange?.let {
            CertificateChangeCard(
                change = it
            )
        }
        currentServer?.let { [address, port] ->
            CurrentServerCard(
                server = serverText(
                    address = address,
                    port = port
                ),
                isConnected = isConnected,
                type = serverType,
                playOn = playOn,
                onSync = onSync
            )
        }
        ConnectField()
        RecentServers(
            currentServer = currentServer
        )
        // Only a device with a server hears announcements; a browser can't
        if (ownServer != null) {
            NearbyServers(
                // This device hears its own announcements too, also over loopback
                servers = discoveredServers.filterKeys {
                    it !in localServer.addresses && !it.startsWith("127.")
                },
                currentServer = currentServer
            )
            OwnServerCard(
                localServer = localServer
            )
        }
    }
}

/** How a server is shown, copied and typed: the address, plus the port only when it isn't the usual one. */
private fun serverText(
    address: String,
    port: Int,
) = if (port == SERVER_PORT) {
    address
} else {
    "$address:$port"
}

/** Reads [serverText]'s format back; a https:// prefix, as from the browser's address bar, is fine too. */
// shortcut: IPv6 addresses aren't understood, fine while servers announce IPv4 only
private fun parseServer(
    text: String,
    defaultPort: Int,
): Pair<String, Int>? {
    val server = text.trim().removePrefix("https://").removeSuffix("/")
    val address = server.substringBefore(':')
    val portText = server.substringAfter(
        delimiter = ':',
        missingDelimiterValue = ""
    )
    if (
        address.isEmpty() ||
        address.any {
            it.isWhitespace()
        }
    ) {
        return null
    }
    val port = if (portText.isEmpty()) {
        defaultPort
    } else {
        portText.toIntOrNull()?.takeIf {
            it in 1..65535
        } ?: return null
    }
    return address to port
}

@Composable
private fun ConnectField() {
    var text by remember {
        mutableStateOf("")
    }
    var type by remember {
        mutableStateOf(ServerType.Kristine)
    }
    val recentServers by NetworkManager.recentServers.collectAsState()
    val password = rememberTextFieldState()
    var isInvalid by remember {
        mutableStateOf(false)
    }

    fun connect() {
        val server = parseServer(
            text = text,
            defaultPort = when (type) {
                ServerType.Kristine -> SERVER_PORT
                ServerType.Mpd -> MPD_PORT
            }
        )
        isInvalid = server == null
        if (server == null) {
            return
        }
        when (type) {
            ServerType.Kristine -> NetworkManager.connectToCustomServer(
                address = server.first,
                port = server.second
            )

            ServerType.Mpd -> NetworkManager.connectToMpd(
                address = server.first,
                port = server.second,
                password = password.text.toString().ifEmpty {
                    null
                }
            )
        }
        text = ""
        // Not sent to the next server
        password.clearText()
    }

    SingleChoiceSegmentedButtonRow(
        modifier = Modifier.fillMaxWidth()
    ) {
        ServerType.entries.forEachIndexed { index, entry ->
            SegmentedButton(
                selected = type == entry,
                onClick = {
                    type = entry
                },
                shape = SegmentedButtonDefaults.itemShape(
                    index = index,
                    count = ServerType.entries.size
                )
            ) {
                Text(entry.label)
            }
        }
    }
    OutlinedTextField(
        value = text,
        onValueChange = {
            text = it
            isInvalid = false
        },
        label = {
            Text("Server address")
        },
        placeholder = {
            Text(
                when (type) {
                    ServerType.Kristine -> "Paste the address copied on the server"
                    ServerType.Mpd -> "The MPD server's address, e.g. 127.0.0.1 (port $MPD_PORT)"
                }
            )
        },
        singleLine = true,
        isError = isInvalid,
        supportingText = if (isInvalid) {
            {
                Text("Expected an address like 127.0.0.1, optionally with :port")
            }
        } else {
            null
        },
        trailingIcon = {
            IconButton(
                onClick = ::connect
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowForward,
                    contentDescription = "Connect"
                )
            }
        },
        keyboardOptions = KeyboardOptions(
            imeAction = ImeAction.Go
        ),
        keyboardActions = KeyboardActions(
            onGo = {
                connect()
            }
        ),
        modifier = Modifier.fillMaxWidth()
    )
    if (type == ServerType.Mpd && !canPlayServerSongsHere) {
        // A browser can't open MPD's plain connections
        Text(
            text = recentServers.firstOrNull {
                it.type == ServerType.Kristine
            }?.let {
                "The browser reaches MPD through your Kristine server ${it.address}, on that server's network."
            } ?: "The browser reaches MPD through a Kristine server. Connect to one first.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
    if (type == ServerType.Mpd) {
        MpdPasswordField(
            password = password,
            label = "Password (optional)",
            onConnect = ::connect
        )
    }
}

private val ServerType.label
    get() = when (this) {
        ServerType.Kristine -> "Kristine"
        ServerType.Mpd -> "MPD"
    }

private const val MPD_PORT = 6600

@Composable
private fun RecentServers(currentServer: Pair<String, Int>?) {
    val servers by NetworkManager.recentServers.collectAsState()
    if (servers.isEmpty()) {
        return
    }
    Column {
        Text(
            text = "Recent servers",
            style = MaterialTheme.typography.titleMedium
        )
        servers.forEach { server ->
            val isCurrent = (server.address to server.port) == currentServer
            ListItem(
                supportingContent = {
                    Text(server.type.label)
                },
                leadingContent = {
                    Icon(
                        imageVector = Icons.Filled.History,
                        contentDescription = null
                    )
                },
                trailingContent = {
                    IconButton(
                        onClick = {
                            NetworkManager.rememberServer(
                                server = server,
                                keep = false
                            )
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = "Forget this server"
                        )
                    }
                },
                modifier = Modifier.clickable(
                    enabled = !isCurrent
                ) {
                    when (server.type) {
                        ServerType.Kristine -> NetworkManager.connect(
                            address = server.address,
                            port = server.port
                        )

                        ServerType.Mpd -> NetworkManager.connectToMpd(
                            address = server.address,
                            port = server.port
                        )
                    }
                }
            ) {
                Text(
                    serverText(
                        address = server.address,
                        port = server.port
                    )
                )
            }
        }
    }
}

@Composable
private fun NearbyServers(
    servers: Map<String, Int>,
    currentServer: Pair<String, Int>?,
) {
    Column {
        Text(
            text = "Nearby servers",
            style = MaterialTheme.typography.titleMedium
        )
        if (servers.isEmpty()) {
            Text(
                text = "Searching the network…",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(
                    vertical = 8.dp
                )
            )
        }
        servers.forEach { [address, port] ->
            val isCurrent = (address to port) == currentServer
            ListItem(
                leadingContent = {
                    Icon(
                        imageVector = Icons.Filled.Dns,
                        contentDescription = null
                    )
                },
                trailingContent = {
                    Text(
                        if (isCurrent) {
                            "Current"
                        } else {
                            "Connect"
                        }
                    )
                },
                modifier = Modifier.clickable(
                    enabled = !isCurrent
                ) {
                    NetworkManager.connect(
                        address = address,
                        port = port
                    )
                }
            ) {
                Text(
                    serverText(
                        address = address,
                        port = port
                    )
                )
            }
        }
    }
}

@Composable
private fun CurrentServerCard(
    server: String,
    isConnected: Boolean,
    type: ServerType,
    playOn: PlayOn,
    onSync: () -> Unit,
) {
    val sync by Sync.state.collectAsState()
    val canSync by canSync.collectAsState()
    val scope = rememberCoroutineScope()
    var isOpening by remember {
        mutableStateOf(false)
    }
    // The web app can't store songs: choosing "This device" there would silence the server and play nothing
    val canPlayHere = type.canPlayHere && canPlayServerSongsHere
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = if (isConnected) {
                            "Connected to"
                        } else {
                            "Connecting to"
                        },
                        style = MaterialTheme.typography.labelMedium
                    )
                    Text(
                        text = "$server · ${type.label}",
                        style = MaterialTheme.typography.titleMedium
                    )
                }
                TextButton(
                    onClick = NetworkManager::disconnect,
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer
                    )
                ) {
                    Text("Disconnect")
                }
            }
            Text(
                text = "Play on",
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(
                    top = 8.dp
                )
            )
            Text(
                text = if (canPlayHere) {
                    when (playOn) {
                        PlayOn.Server -> "Only control the server"
                        PlayOn.Here -> "The server goes silent; its songs play here"
                        PlayOn.Amplify -> "Its songs play on the server and here at once"
                    }
                } else if (!canPlayServerSongsHere) {
                    "The browser only controls the server: songs play on its speakers"
                } else {
                    "This server only plays on its own speakers"
                },
                style = MaterialTheme.typography.bodySmall
            )
            SingleChoiceSegmentedButtonRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(
                        top = 8.dp
                    )
            ) {
                PlayOn.entries.forEachIndexed { index, entry ->
                    SegmentedButton(
                        selected = entry == if (canPlayHere) {
                            playOn
                        } else {
                            PlayOn.Server
                        },
                        enabled = canPlayHere,
                        onClick = {
                            NetworkManager.setPlayOn(entry)
                        },
                        shape = SegmentedButtonDefaults.itemShape(
                            index = index,
                            count = PlayOn.entries.size
                        )
                    ) {
                        Text(entry.label)
                    }
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(
                    top = 8.dp
                )
            ) {
                Column(
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = "Sync with this server",
                        style = MaterialTheme.typography.bodyLarge
                    )
                    Text(
                        text = when {
                            !type.canManageLibrary -> "Only with a Kristine server"
                            isOpening -> "Reading the music folder"
                            !canSync -> "Open your music folder to copy and sort songs between it and the server"
                            else -> {
                                sync.step ?: "Copy and sort songs and playlists between this device and the server"
                            }
                        },
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                FilledTonalButton(
                    onClick = {
                        if (canSync) {
                            onSync()
                        } else {
                            isOpening = true
                            scope.launch {
                                try {
                                    if (openMusicFolder()) {
                                        Sync.compare()
                                    }
                                } finally {
                                    isOpening = false
                                }
                            }
                        }
                    },
                    enabled = isConnected && type.canManageLibrary && !isOpening
                ) {
                    // The comparison runs on connecting: how much a sync would do
                    Text(
                        when {
                            !canSync -> "Open folder"
                            sync.isCompared && sync.todo > 0 -> "$SYNC · ${sync.todo}"
                            else -> SYNC
                        }
                    )
                }
            }
            ApprovedDevicesButton(
                onServer = true,
                enabled = isConnected && type.canManageLibrary
            )
        }
    }
}

@Composable
private fun OwnServerCard(localServer: ServerInfo) {
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    Card(
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp)
        ) {
            Text(
                text = "This device's server",
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                text = "Its address is copied. Paste it on the other device to connect, then approve that device here.",
                style = MaterialTheme.typography.bodySmall
            )
            localServer.addresses.forEach { address ->
                val text = serverText(
                    address = address,
                    port = localServer.port
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = text,
                        style = MaterialTheme.typography.bodyLarge,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = {
                            scope.launch {
                                clipboard.setClipEntry(text.toClipEntry())
                            }
                        }
                    ) {
                        Icon(
                            imageVector = Icons.Filled.ContentCopy,
                            contentDescription = "Copy $text"
                        )
                    }
                }
            }
            ApprovedDevicesButton(
                onServer = false
            )
            localServer.fingerprint?.let {
                // Lets the user check, on a client's first connection, that it pinned this server
                Text(
                    text = "Certificate SHA-256: $it",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun CertificateChangeCard(change: NetworkManager.CertificateChange) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier.padding(16.dp)
        ) {
            Text(
                text = "${change.address} has a different certificate",
                style = MaterialTheme.typography.titleMedium
            )
            Text(
                text = "Connecting was refused. This is expected after the server app was reinstalled; otherwise " +
                        "another device may be pretending to be this server. Compare with the certificate under " +
                        "\"This device's server\" on that device:",
                style = MaterialTheme.typography.bodySmall
            )
            Text(
                text = change.fingerprint,
                style = MaterialTheme.typography.bodySmall
            )
            Row {
                TextButton(
                    onClick = NetworkManager::dismissCertificateChange
                ) {
                    Text("Don't connect")
                }
                TextButton(
                    onClick = {
                        NetworkManager.trustChangedCertificate(change)
                    }
                ) {
                    Text("Trust and connect")
                }
            }
        }
    }
}
