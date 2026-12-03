package dr.ulysses.ui.views

import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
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
