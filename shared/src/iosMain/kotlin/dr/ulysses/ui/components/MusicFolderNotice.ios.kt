package dr.ulysses.ui.components

import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import dr.ulysses.models.MainViewModel
import dr.ulysses.network.NetworkManager

@Composable
actual fun MusicFolderNotice(onConnect: () -> Unit) {
    val isConnected by NetworkManager.isConnected.collectAsState()
    val state = MainViewModel.state
    if (isConnected || state.isLoadingSongs || state.allSongs.isNotEmpty()) {
        return
    }
    Notice(
        title = "Play your music here",
        text = "In the Files app, copy songs to On My iPhone, Kristine. Then look for them here."
    ) {
        NoticeButtons {
            Button(
                onClick = {
                    MainViewModel.scanLibrary()
                }
            ) {
                Text("Look for songs")
            }
            OutlinedButton(
                onClick = onConnect
            ) {
                Text("Connect to a server")
            }
        }
    }
}

@Composable
actual fun WebDavRow() = Unit
