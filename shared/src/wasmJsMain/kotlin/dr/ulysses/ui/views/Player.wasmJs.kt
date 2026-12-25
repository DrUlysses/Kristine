package dr.ulysses.ui.views

import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.runtime.Composable
import androidx.window.core.layout.WindowSizeClass
import dr.ulysses.player.audioElement
import dr.ulysses.player.positionOnDevice

actual fun getCurrentPositionMs(): Long = positionOnDevice()

actual fun getVolume(): Float = audioElement.volume.toFloat()

actual fun setVolume(volume: Float) {
    audioElement.volume = volume.toDouble()
}

actual fun isDesktopOrWasm(): Boolean = true

@Composable
actual fun currentWindowSizeClass(): WindowSizeClass = currentWindowAdaptiveInfoV2().windowSizeClass
