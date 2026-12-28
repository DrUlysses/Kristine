package dr.ulysses.network

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import platform.Foundation.NSHomeDirectory
import platform.UIKit.UIDevice

// iOS stops an app that isn't open, and Ktor serves no TLS there, so an iPhone is a client only
actual class NetworkServer {
    actual suspend fun start(): ServerInfo = ServerInfo(0)
    actual fun stop() {}
    actual fun sendPlayerUpdate(update: PlayerUpdate) {}
}

// Hearing broadcasts takes a permission Apple gives an app only on request
internal actual fun serverAnnouncements(): Flow<Pair<String, Int>> = emptyFlow()

// Only a server tells its addresses
internal actual suspend fun localIpv4Addresses(): List<String> = emptyList()

internal actual fun deviceName(): String = UIDevice.currentDevice.name

// The Files app shows it, so the log can be read there
internal actual fun appDataDirectory(): String = "${NSHomeDirectory()}/Documents"
