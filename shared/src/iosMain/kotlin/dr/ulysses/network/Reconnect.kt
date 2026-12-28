package dr.ulysses.network

import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.UIKit.UIApplicationDidBecomeActiveNotification
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import kotlin.time.Duration.Companion.seconds

// The app learns only once it's open again that iOS ended its connection
private val LOSS_TIME = 10.seconds

/**
 * Goes back to the Kristine server the app was connected to when the user left it: iOS ends the connections of an app
 * that isn't open. The connection to MPD comes back by itself.
 */
internal fun reconnectWhenOpened() {
    val scope = MainScope()
    var left: Pair<String, Int>? = null
    var waiting: Job? = null
    onNotification(UIApplicationDidEnterBackgroundNotification) {
        waiting?.cancel()
        left = NetworkManager.currentServer.value?.takeIf {
            NetworkManager.serverType.value == ServerType.Kristine
        }
    }
    onNotification(UIApplicationDidBecomeActiveNotification) {
        val [address, port] = left ?: return@onNotification
        left = null
        waiting = scope.launch {
            val isLost = withTimeoutOrNull(LOSS_TIME) {
                NetworkManager.currentServer.first {
                    it == null
                }
                // Without an error the user ended it
                NetworkManager.connectionError.value != null
            } == true
            if (isLost) {
                NetworkManager.connect(
                    address = address,
                    port = port
                )
            }
        }
    }
}

private fun onNotification(
    name: String?,
    action: () -> Unit,
) {
    NSNotificationCenter.defaultCenter.addObserverForName(
        name = name,
        `object` = null,
        queue = NSOperationQueue.mainQueue
    ) {
        action()
    }
}
