package dr.ulysses

import androidx.compose.ui.window.ComposeUIViewController
import dr.ulysses.inject.initKoin
import dr.ulysses.network.NetworkManager
import dr.ulysses.network.reconnectWhenOpened
import dr.ulysses.player.restoreQueueOnDevice
import dr.ulysses.player.showOnLockScreen
import platform.UIKit.UIViewController

/**
 * Starts everything that lives as long as the app; called once, before [mainViewController].
 */
@Suppress("unused") // Called from Swift
fun startKristine() {
    initKoin {}
    NetworkManager.start()
    reconnectWhenOpened()
    showOnLockScreen()
    restoreQueueOnDevice()
}

@Suppress("unused") // Called from Swift
fun mainViewController(): UIViewController = ComposeUIViewController {
    App()
}
