package dr.ulysses.ui.views

import androidx.compose.material3.adaptive.currentWindowAdaptiveInfoV2
import androidx.compose.runtime.Composable
import androidx.window.core.layout.WindowSizeClass
import kotlinx.browser.document
import org.w3c.dom.HTMLAudioElement

private var audioElement: HTMLAudioElement? = null

// The same element the player in dr.ulysses.player creates
private fun getAudioElement(): HTMLAudioElement {
    if (audioElement == null) {
        audioElement = document.getElementById("audio-player") as? HTMLAudioElement
            ?: (document.createElement("audio") as HTMLAudioElement).apply {
                id = "audio-player"
                style.display = "none"
                document.body?.appendChild(this)
            }
    }
    return audioElement!!
}

actual fun getCurrentPositionMs(): Long = (getAudioElement().currentTime * 1000).toLong()

actual fun getVolume(): Float = getAudioElement().volume.toFloat()

actual fun setVolume(volume: Float) {
    getAudioElement().volume = volume.toDouble()
}

actual fun isDesktopOrWasm(): Boolean = true

@Composable
actual fun currentWindowSizeClass(): WindowSizeClass = currentWindowAdaptiveInfoV2().windowSizeClass
