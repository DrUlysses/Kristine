package dr.ulysses.ui.views

import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.runtime.Composable
import androidx.window.core.layout.WindowSizeClass
import dr.ulysses.player.DevicePlayer

actual fun getCurrentPositionMs(): Long = DevicePlayer.positionMs()

actual fun getVolume(): Float = DevicePlayer.volume

actual fun setVolume(volume: Float) {
    DevicePlayer.volume = volume
}

@Composable
actual fun currentWindowSizeClass(): WindowSizeClass = currentWindowAdaptiveInfoV2().windowSizeClass
