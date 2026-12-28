package dr.ulysses.player

import android.content.ComponentName
import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import dr.ulysses.entities.Song
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import org.koin.java.KoinJavaComponent
import androidx.media3.common.Player as MediaPlayer

@UnstableApi
object PlayerObject {
    var onIsPlayingChangedOnDevice: (Boolean) -> Unit = {}
    var onCurrentPlayingChangedOnDevice: (String?, Int) -> Unit = { _, _ -> }
    private val context: Context by KoinJavaComponent.inject(Context::class.java)

    // The service's own player, set while it runs. The app drives it directly: commands sent through the session
    // would go to a connected server, which the session shows to watches and headsets
    var player: MediaPlayer? = null

    // Connecting starts the service
    val sessionToken = SessionToken(context, ComponentName(context, PlaybackService::class.java))
    val controllerFuture = MediaController.Builder(context, sessionToken).buildAsync()
}

// The player must be called on the main thread
@OptIn(UnstableApi::class)
private fun onMain(block: MediaPlayer.() -> Unit) {
    MainScope().launch {
        PlayerObject.player?.block()
    }
}

@UnstableApi
actual fun isPlayingChangedOnDevice(onChange: (Boolean) -> Unit) {
    PlayerObject.onIsPlayingChangedOnDevice = onChange
}

@UnstableApi
actual fun currentPlayingChangedOnDevice(onChange: (String?, Int) -> Unit) {
    PlayerObject.onCurrentPlayingChangedOnDevice = onChange
}

@UnstableApi
actual fun setPlayListOnDevice(songs: List<Song>) {
    val mediaItems = songs.map {
        it.toMediaItem()
    }
    onMain {
        setMediaItems(mediaItems)
    }
}

@UnstableApi
actual fun removeFromPlayListOnDevice(index: Int) = onMain {
    removeMediaItem(index)
}

@UnstableApi
actual fun moveInPlayListOnDevice(
    from: Int,
    to: Int,
) = onMain {
    moveMediaItem(from, to)
}

@UnstableApi
actual fun replaceInPlayListOnDevice(
    index: Int,
    song: Song,
) = onMain {
    val item = song.toMediaItem()
    if (index != currentMediaItemIndex) {
        replaceMediaItem(index, item)
        return@onMain
    }
    // New tags may have shifted the sound in the open file, so the player opens it again where it was. The new entry
    // comes first: replacing the current one would start it from the beginning
    val positionMs = currentPosition
    addMediaItem(index + 1, item)
    seekTo(index + 1, positionMs)
    removeMediaItem(index)
}

@UnstableApi
actual fun pauseCurrentSongOnDevice() = onMain {
    pause()
}

@UnstableApi
actual fun resumeCurrentSongOnDevice() = onMain {
    if (!isPlaying) {
        // After the queue's end play alone does nothing
        if (playbackState == MediaPlayer.STATE_ENDED) {
            seekToDefaultPosition()
        }
        prepare()
        play()
    }
}

@UnstableApi
actual fun stopCurrentSongOnDevice() = onMain {
    stop()
}

@UnstableApi
actual fun seekToOnDevice(positionMs: Long) = onMain {
    seekTo(positionMs)
}

@UnstableApi
actual fun isPlayingOnDevice(): Boolean = PlayerObject.player?.isPlaying == true

@UnstableApi
actual fun playTrackOnDevice(trackNum: Int) = onMain {
    val isSame = trackNum == currentMediaItemIndex
    seekTo(trackNum, 0)
    prepare()
    play()
    // The app waits for the track it asked for; the player tells only about another one
    if (isSame) {
        PlayerObject.onCurrentPlayingChangedOnDevice(
            currentMediaItem?.mediaId,
            currentMediaItemIndex
        )
    }
}

@UnstableApi
// The device skipping on its own (unplayable file); the app reacts to the resulting transition event
internal fun playNextOnDevice() = onMain {
    seekToNextMediaItem()
    resumeCurrentSongOnDevice()
}

@UnstableApi
actual fun setUpcomingOnDevice(
    currentIndex: Int,
    upcoming: List<Song>,
) = onMain {
    if (mediaItemCount > currentIndex + 1) {
        removeMediaItems(
            currentIndex + 1,
            mediaItemCount
        )
    }
    addMediaItems(upcoming.map {
        it.toMediaItem()
    })
}

@UnstableApi
actual fun setRepeatOnDevice(mode: RepeatMode) = onMain {
    repeatMode = when (mode) {
        RepeatMode.None -> MediaPlayer.REPEAT_MODE_OFF
        RepeatMode.All -> MediaPlayer.REPEAT_MODE_ALL
        RepeatMode.One -> MediaPlayer.REPEAT_MODE_ONE
    }
}
