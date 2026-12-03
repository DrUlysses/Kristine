package dr.ulysses.ui.views

import dr.ulysses.player.PlayerObject

private val mediaPlayer get() = PlayerObject.mediaPlayer

actual fun getCurrentPositionMs(): Long = mediaPlayer.status().time()

actual fun getVolume(): Float = mediaPlayer.audio().volume() / 100f

actual fun setVolume(volume: Float) {
    mediaPlayer.audio().setVolume((volume * 100).toInt())
}

actual fun isDesktopOrWasm(): Boolean = true
