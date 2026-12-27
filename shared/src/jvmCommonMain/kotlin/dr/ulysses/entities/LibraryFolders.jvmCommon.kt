package dr.ulysses.entities

import io.github.vinceglb.filekit.PlatformFile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

internal actual val canChangeFiles: StateFlow<Boolean> = MutableStateFlow(true)

internal actual val canSync: StateFlow<Boolean> = canChangeFiles

internal actual suspend fun openMusicFolder(): Boolean = true

actual fun chooseMusicFolder() = Unit

actual fun pickerFolder(path: String): PlatformFile? = PlatformFile(path)
