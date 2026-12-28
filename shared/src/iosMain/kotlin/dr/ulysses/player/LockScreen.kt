package dr.ulysses.player

import platform.MediaPlayer.*
import kotlin.math.roundToLong

/**
 * Shows what this device plays on the lock screen and in the Control Center, whose buttons and those of headphones then
 * control the app.
 */
internal fun showOnLockScreen() {
    MPRemoteCommandCenter.sharedCommandCenter().run {
        playCommand.onUse {
            Player.onResumeCommand()
        }
        pauseCommand.onUse {
            Player.onPauseCommand()
        }
        togglePlayPauseCommand.onUse {
            if (Player.state.isPlaying) {
                Player.onPauseCommand()
            } else {
                Player.onResumeCommand()
            }
        }
        nextTrackCommand.onUse {
            Player.onNextCommand()
        }
        previousTrackCommand.onUse {
            Player.onPreviousCommand()
        }
        changePlaybackPositionCommand.onUse {
            (it as? MPChangePlaybackPositionCommandEvent)?.let { event ->
                Player.onSeekCommand((event.positionTime * 1000).roundToLong())
            }
        }
    }
    Player.onStateChanged = ::updateLockScreen
}

private fun MPRemoteCommand.onUse(action: (MPRemoteCommandEvent?) -> Unit) {
    addTargetWithHandler {
        action(it)
        updateLockScreen()
        MPRemoteCommandHandlerStatusSuccess
    }
}

// shortcut: without the cover; add it with MPMediaItemArtwork once the rest has run on an iPhone
internal fun updateLockScreen() = DevicePlayer.onMain {
    val state = Player.state
    val song = state.currentSong
    MPNowPlayingInfoCenter.defaultCenter().nowPlayingInfo = if (song == null || state.isRemotePlaying && !hasSong) {
        // A server's songs don't play here
        null
    } else {
        buildMap<Any?, Any> {
            put(MPMediaItemPropertyTitle, song.title)
            put(MPMediaItemPropertyArtist, song.artist)
            song.album?.let {
                put(MPMediaItemPropertyAlbumTitle, it)
            }
            song.duration?.let {
                put(MPMediaItemPropertyPlaybackDuration, it)
            }
            put(MPNowPlayingInfoPropertyElapsedPlaybackTime, positionMs() / 1000.0)
            put(
                MPNowPlayingInfoPropertyPlaybackRate,
                if (state.isPlaying) {
                    1.0
                } else {
                    0.0
                }
            )
        }
    }
}
