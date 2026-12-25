package dr.ulysses.ui.components

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dr.ulysses.entities.MusicFolder
import dr.ulysses.entities.canKeepFolder
import dr.ulysses.network.NetworkManager
import kotlinx.coroutines.launch

@Composable
actual fun MusicFolderNotice(onConnect: () -> Unit) {
    val folder by MusicFolder.state.collectAsState()
    val isConnected by NetworkManager.isConnected.collectAsState()
    val scope = rememberCoroutineScope()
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
            title = "Play music from this computer",
            text = folder.problem ?: "Pick your music folder. Its songs stay on this computer."
        ) {
            NoticeButtons {
                Button(
                    onClick = MusicFolder::choose
                ) {
                    Text("Choose folder")
                }
                OutlinedButton(
                    onClick = onConnect
                ) {
                    Text("Connect to a server")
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
            text = folder.problem ?: "Kristine plays MP3, FLAC, M4A, AAC, OGG, Opus and WAV files."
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

// Below each other where they don't fit side by side
@Composable
private fun NoticeButtons(buttons: @Composable FlowRowScope.() -> Unit) = FlowRow(
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    modifier = Modifier.padding(top = 12.dp),
    content = buttons
)
