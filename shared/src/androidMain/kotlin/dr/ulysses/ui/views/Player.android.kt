package dr.ulysses.ui.views

import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.media3.common.util.UnstableApi
import androidx.window.core.layout.WindowSizeClass
import androidx.window.core.layout.computeWindowSizeClass
import dr.ulysses.player.PlayerObject

// Called from composition, i.e. the main thread, which MediaController requires
@OptIn(UnstableApi::class)
actual fun getCurrentPositionMs(): Long = PlayerObject.player?.currentPosition ?: 0L

@OptIn(UnstableApi::class)
actual fun getVolume(): Float = PlayerObject.player?.volume ?: 1f

@OptIn(UnstableApi::class)
actual fun setVolume(volume: Float) {
    PlayerObject.player?.volume = volume
}

actual fun isDesktopOrWasm(): Boolean = false

// Not LocalWindowInfo: after rotating back it kept the landscape width, so a phone in portrait got the tablet layout
@Composable
actual fun currentWindowSizeClass(): WindowSizeClass {
    val configuration = LocalConfiguration.current
    return WindowSizeClass.BREAKPOINTS_V2.computeWindowSizeClass(
        widthDp = configuration.screenWidthDp,
        heightDp = configuration.screenHeightDp
    )
}
