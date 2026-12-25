package dr.ulysses.entities

import dr.ulysses.PLAYLIST_EXTENSIONS
import io.github.vinceglb.filekit.PlatformFile
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

internal actual val canChangeFiles: StateFlow<Boolean> = MusicFolder.state.map {
    it.canWrite
}.stateIn(
    scope = CoroutineScope(Dispatchers.Main),
    started = SharingStarted.Eagerly,
    initialValue = false
)

actual fun chooseMusicFolder() = MusicFolder.choose()

actual suspend fun musicFolder(): String? = MusicFolder.state.value.takeIf {
    it.canWrite
}?.let {
    "/${it.name}"
}

actual fun pickerFolder(path: String): PlatformFile? = null

actual suspend fun moveSongFile(
    from: String,
    to: String,
): Boolean = MusicFolder.move(
    from = from,
    to = to
)

// The web app doesn't sync or download, the only uses of these two
actual suspend fun writeSongFile(
    file: String,
    content: SongContent,
): String? = null

actual fun readSongFile(path: String): SongContent? = null

internal actual suspend fun playlistFiles(root: String): List<String> = MusicFolder.paths().filter {
    it.substringAfterLast('.').lowercase() in PLAYLIST_EXTENSIONS
}

internal actual suspend fun emptyFolders(
    root: String,
    delete: Boolean,
): Int = MusicFolder.emptyFolders(delete)
