package dr.ulysses.network

import kotlinx.browser.window
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

// A browser can't open a server socket or use UDP, so the web app is a client only
actual class NetworkServer {
    actual suspend fun start(): ServerInfo = ServerInfo(0)
    actual fun stop() {}
    actual fun sendPlayerUpdate(update: PlayerUpdate) {}
}

internal actual fun serverAnnouncements(): Flow<Pair<String, Int>> = emptyFlow()

// A page can't list the device's network interfaces
internal actual suspend fun localIpv4Addresses(): List<String> = emptyList()

// Edge and Opera also call themselves Chrome, and Chrome calls itself Safari
internal actual fun deviceName(): String = listOf("Edg", "OPR", "Firefox", "Chrome", "Safari").firstOrNull {
    it in window.navigator.userAgent
}.let {
    when (it) {
        null -> "Web app"
        "Edg" -> "Web app in Edge"
        "OPR" -> "Web app in Opera"
        else -> "Web app in $it"
    }
}
