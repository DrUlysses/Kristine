package dr.ulysses.player

import dr.ulysses.entities.Song
import uk.co.caprica.vlcj.factory.discovery.NativeDiscovery
import uk.co.caprica.vlcj.media.MediaRef
import uk.co.caprica.vlcj.player.base.MediaPlayer
import uk.co.caprica.vlcj.player.base.MediaPlayerEventAdapter
import uk.co.caprica.vlcj.player.base.State
import uk.co.caprica.vlcj.player.component.AudioListPlayerComponent
import uk.co.caprica.vlcj.player.list.ListApi
import uk.co.caprica.vlcj.player.list.MediaListPlayer
import uk.co.caprica.vlcj.player.list.MediaListPlayerEventAdapter
import uk.co.caprica.vlcj.player.list.PlaybackMode

object PlayerObject {
    lateinit var onMediaStateChanged: (Boolean) -> Unit
    lateinit var onMediaChanged: (String?) -> Unit

    private val playerComponent = run {
        NativeDiscovery().discover()
        AudioListPlayerComponent()
    }
    val player: MediaListPlayer = playerComponent.mediaListPlayer()
    val playerList: ListApi = player.list()

    // The native player behind the list player; player.mediaPlayer().mediaPlayer() stays null in this setup
    val mediaPlayer: MediaPlayer = playerComponent.mediaPlayer()

    // The queue as the app gave it; VLC reports URL-encoded MRLs, which differ from these paths
    var paths: List<String> = emptyList()

    // The current song's file was rewritten after VLC opened it
    @Volatile
    var fileChanged = false

    // Songs in a row that couldn't be played
    private var failedInARow = 0

    private val playerListener = object : MediaPlayerEventAdapter() {
        // Says which track VLC really plays; it is mapped back by position in the queue. Not the list player's
        // nextItem: after play(index) that one names the track before
        override fun mediaChanged(
            mediaPlayer: MediaPlayer,
            media: MediaRef,
        ) {
            fileChanged = false
            val changed = media.duplicateMedia()
            onVlcThread {
                val mrl = changed.info().mrl()
                changed.release()
                val index = (0 until playerList.media().count()).firstOrNull {
                    playerList.media().mrl(it) == mrl
                }
                onMediaChanged(index?.let(paths::getOrNull))
            }
        }

        override fun playing(mediaPlayer: MediaPlayer) {
            onVlcThread {
                failedInARow = 0
                onMediaStateChanged(true)
            }
        }

        override fun paused(mediaPlayer: MediaPlayer) {
            onVlcThread {
                onMediaStateChanged(false)
            }
        }

        override fun stopped(mediaPlayer: MediaPlayer) {
            onVlcThread {
                onMediaStateChanged(false)
            }
        }

        // A missing or broken file is skipped, until none of the queue could be played
        override fun error(mediaPlayer: MediaPlayer) {
            onVlcThread {
                if (
                    !mediaPlayer.status().isPlayable &&
                    (++failedInARow >= playerList.media().count() || !player.controls().playNext())
                ) {
                    failedInARow = 0
                    onMediaStateChanged(false)
                }
            }
        }
    }

    private val listListener = object : MediaListPlayerEventAdapter() {
        override fun stopped(mediaListPlayer: MediaListPlayer) {
            onVlcThread {
                onMediaStateChanged(false)
            }
        }
    }

    init {
        mediaPlayer.events().addMediaPlayerEventListener(playerListener)
        player.events().addMediaListPlayerEventListener(listListener)
        // Like the app's default, Repeat all
        player.controls().setMode(PlaybackMode.LOOP)
    }

    // vlcj forbids calling libvlc on its event thread (it deadlocks, freezing the UI on the next call),
    // so every handler hands its work to submit()
    private fun onVlcThread(action: () -> Unit) = player.submit(action)
}

actual fun setPlayListOnDevice(songs: List<Song>) {
    val paths = songs.map {
        it.path
    }
    PlayerObject.paths = paths
    PlayerObject.playerList.media().clear()
    paths.forEach {
        PlayerObject.playerList.media().add(it)
    }
}

actual fun removeFromPlayListOnDevice(index: Int) {
    PlayerObject.paths = PlayerObject.paths.filterIndexed { i, _ ->
        i != index
    }
    PlayerObject.playerList.media().remove(index)
}

actual fun replaceInPlayListOnDevice(
    index: Int,
    song: Song,
) {
    PlayerObject.paths = PlayerObject.paths.mapIndexed { i, path ->
        if (i == index) {
            song.path
        } else {
            path
        }
    }
    replaceMedia(
        index = index,
        path = song.path
    )
    if (index == Player.state.currentTrackNum) {
        // Paused, the song waits for that until it plays again
        PlayerObject.fileChanged = true
        if (PlayerObject.mediaPlayer.status().isPlaying) {
            reopenCurrentSong()
        }
    }
}

// New tags shift the sound in the file VLC has open, and an m4a goes silent: VLC opens the file again where it was
private fun reopenCurrentSong() {
    val index = Player.state.currentTrackNum
    val path = PlayerObject.paths.getOrNull(index) ?: return
    replaceMedia(
        index = index,
        path = path,
        options = listOf(":start-time=${PlayerObject.mediaPlayer.status().time() / 1000.0}")
    )
    PlayerObject.player.controls().play(index)
    // The start time is only for now
    replaceMedia(
        index = index,
        path = path
    )
}

// VLC keeps its place in the list by index
private fun replaceMedia(
    index: Int,
    path: String,
    options: List<String> = emptyList(),
) {
    val media = PlayerObject.playerList.media()
    media.insert(
        index,
        path,
        *options.toTypedArray()
    )
    media.remove(index + 1)
}

actual fun pauseCurrentSongOnDevice() {
    PlayerObject.player.controls().pause()
    PlayerObject.onMediaStateChanged(false)
}

actual fun resumeCurrentSongOnDevice() {
    if (PlayerObject.fileChanged && PlayerObject.mediaPlayer.status().state() == State.PAUSED) {
        reopenCurrentSong()
    } else {
        PlayerObject.player.controls().play()
    }
    PlayerObject.onMediaStateChanged(true)
}

actual fun stopCurrentSongOnDevice() {
    PlayerObject.player.controls().stop()
    PlayerObject.onMediaStateChanged(false)
}

actual fun seekToOnDevice(positionMs: Long) {
    PlayerObject.mediaPlayer.controls().setTime(positionMs)
}

actual fun isPlayingOnDevice(): Boolean = PlayerObject.player.status().isPlaying

actual fun isPlayingChangedOnDevice(onChange: (Boolean) -> Unit) {
    PlayerObject.onMediaStateChanged = onChange
}

actual fun currentPlayingChangedOnDevice(onChange: (String?) -> Unit) {
    PlayerObject.onMediaChanged = onChange
}

actual fun playTrackOnDevice(trackNum: Int) {
    PlayerObject.player.controls().play(trackNum)
}

actual fun setUpcomingOnDevice(
    currentIndex: Int,
    upcoming: List<Song>,
) {
    val media = PlayerObject.playerList.media()
    // Only entries after the current one change: VLC keeps its place in the list by index
    while (media.count() > currentIndex + 1) {
        media.remove(media.count() - 1)
    }
    upcoming.forEach {
        media.add(it.path)
    }
    PlayerObject.paths = PlayerObject.paths.take(currentIndex + 1) + upcoming.map {
        it.path
    }
}

actual fun setRepeatOnDevice(mode: RepeatMode) {
    PlayerObject.player.controls().setMode(
        when (mode) {
            RepeatMode.None -> PlaybackMode.DEFAULT
            RepeatMode.All -> PlaybackMode.LOOP
            RepeatMode.One -> PlaybackMode.REPEAT
        }
    )
}
