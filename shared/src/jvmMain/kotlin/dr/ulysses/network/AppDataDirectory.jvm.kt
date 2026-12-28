package dr.ulysses.network

import com.sun.jna.Platform
import kotlinx.io.files.Path
import kotlinx.io.files.SystemFileSystem
import java.net.InetAddress

/**
 * Kristine's own folder (database, certificate, default music folder):
 * KRISTINE_HOME, else the user's data folder.
 */
internal actual fun appDataDirectory(): String {
    val home = System.getenv("KRISTINE_HOME")
        ?: System.getenv("APPDATA")?.let {
            "$it/Kristine"
        }
        ?: "${System.getProperty("user.home")}/Library/Application Support/Kristine".takeIf {
            Platform.isMac()
        }
        ?: ((System.getenv("XDG_DATA_HOME") ?: "${System.getProperty("user.home")}/.local/share") + "/Kristine")
    SystemFileSystem.createDirectories(Path(home))
    return home
}

internal actual fun deviceName(): String = runCatching {
    InetAddress.getLocalHost().hostName
}.getOrDefault("Computer")
