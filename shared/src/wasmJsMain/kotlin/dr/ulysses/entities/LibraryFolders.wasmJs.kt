package dr.ulysses.entities

import dr.ulysses.PLAYLIST_EXTENSIONS
import io.github.vinceglb.filekit.PlatformFile
import io.ktor.client.*
import io.ktor.client.request.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*

internal actual val canChangeFiles: StateFlow<Boolean> = folderState {
    it.canWrite
}

internal actual val canSync: StateFlow<Boolean> = folderState {
    it.isOpen
}

private fun folderState(of: (MusicFolder.State) -> Boolean): StateFlow<Boolean> = MusicFolder.state.map {
    of(it)
}.stateIn(
    scope = CoroutineScope(Dispatchers.Main),
    started = SharingStarted.Eagerly,
    initialValue = false
)

internal actual suspend fun openMusicFolder(): Boolean {
    val isOpened = MusicFolder.open(
        staysConnected = true
    )
    if (isOpened) {
        MusicFolder.state.first {
            it.songs != null
        }
    }
    return isOpened
}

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

actual suspend fun writeSongFile(
    file: String,
    content: SongContent,
): String? = file.takeIf {
    MusicFolder.add(
        path = file,
        content = content
    )
}

// The browser reads the file itself while sending it: Ktor would hold all of it in memory, and fails over 100 MB
actual suspend fun songFileBody(path: String): (HttpRequestBuilder.() -> Unit)? = MusicFolder.file(path)?.let { file ->
    {
        fetchOptions {
            body = file
        }
    }
}

internal actual suspend fun playlistFiles(root: String): List<String> = MusicFolder.paths().filter {
    it.substringAfterLast('.').lowercase() in PLAYLIST_EXTENSIONS
}

internal actual suspend fun emptyFolders(
    root: String,
    delete: Boolean,
): Int = MusicFolder.emptyFolders(delete)
