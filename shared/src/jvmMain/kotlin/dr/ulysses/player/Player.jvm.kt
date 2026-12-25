package dr.ulysses.player

import dr.ulysses.entities.Song
import dr.ulysses.entities.moved
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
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
import kotlin.time.TimeMark
import kotlin.time.TimeSource

object PlayerObject {
    lateinit var onMediaStateChanged: (Boolean) -> Unit
    lateinit var onMediaChanged: (String?, Int) -> Unit

    private val scope = MainScope()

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

    // The current song's file or its place in the list changed after VLC opened it: VLC plays the old sound, or goes on
    // from the old place when the song ends
    @Volatile
    var outdated = false

    // Where the song was last told to start, in milliseconds: VLC tells its position only a while after opening it
    @Volatile
    var startedAtMs = 0L

    // Songs the app told VLC to open that VLC hasn't reported yet; any other it went on to by itself
    private var opening = 0

    // Songs in a row that couldn't be played
    private var failedInARow = 0

    // VLC tells its time only about every 250 ms, too coarse to play in step with another device: the last one and
    // when it came; null until the song starts
    @Volatile
    private var toldTime: Pair<Long, TimeMark>? = null

    private val playerListener = object : MediaPlayerEventAdapter() {
        // Says which track VLC really plays; it is mapped back by position in the queue. Not the list player's
        // nextItem: after play(index) that one names the track before
        override fun mediaChanged(
            mediaPlayer: MediaPlayer,
            media: MediaRef,
        ) {
            toldTime = null
            val changed = media.duplicateMedia()
            onMain {
                val mrl = changed.info().mrl()
                changed.release()
                val count = playerList.media().count()
                val wentOn = opening == 0 && Player.state.repeatMode != RepeatMode.One
                opening = (opening - 1).coerceAtLeast(0)
                val from = Player.state.currentTrackNum + if (wentOn) {
                    1
                } else {
                    0
                }
                // Most often it is the first one looked at, and a long queue takes a while to search
                val index = (0 until count).asSequence().map {
                    (from + it) % count
                }.firstOrNull {
                    playerList.media().mrl(it) == mrl
                } ?: -1
                // The song VLC went on to starts at 0
                if (wentOn || index != Player.state.currentTrackNum) {
                    startedAtMs = 0
                }
                onMediaChanged(
                    paths.getOrNull(index),
                    index
                )
            }
        }

        override fun timeChanged(
            mediaPlayer: MediaPlayer,
            newTime: Long,
        ) {
            toldTime = newTime to TimeSource.Monotonic.markNow()
        }

        override fun playing(mediaPlayer: MediaPlayer) {
            onMain {
                failedInARow = 0
                onMediaStateChanged(true)
                // It changed while VLC was still opening the song
                if (outdated) {
                    reopenCurrentSong()
                }
            }
        }

        override fun paused(mediaPlayer: MediaPlayer) {
            onMain {
                onMediaStateChanged(false)
            }
        }

        override fun stopped(mediaPlayer: MediaPlayer) {
            onMain {
                onMediaStateChanged(false)
            }
        }

        // A missing or broken file is skipped, until none of the queue could be played
        override fun error(mediaPlayer: MediaPlayer) {
            onMain {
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
            onMain {
                onMediaStateChanged(false)
            }
        }

        // The last song of the queue ended. VLC keeps it open; closing it reports the end, see vlcjStop
        override fun mediaListPlayerFinished(mediaListPlayer: MediaListPlayer) {
            onMain {
                // Unless something was started meanwhile
                if (mediaPlayer.status().state() == State.ENDED) {
                    mediaPlayer.controls().stop()
                }
            }
        }
    }

    // vlcj stops the player when a song ends, and if VLC has started the next one by then, that one falls silent. vlcj
    // keeps the listener that does it to itself; being equal to it is enough to remove it
    private val vlcjStop = object : MediaPlayerEventAdapter() {
        override fun equals(other: Any?) = other?.javaClass?.simpleName == "ResetMediaEventHandler"
        override fun hashCode() = 0
    }

    init {
        mediaPlayer.events().removeMediaPlayerEventListener(vlcjStop)
        mediaPlayer.events().addMediaPlayerEventListener(playerListener)
        player.events().addMediaListPlayerEventListener(listListener)
        // Like the app's default, Repeat all
        player.controls().setMode(PlaybackMode.LOOP)
    }

    /**
     * The current song's position in milliseconds, counted on from what VLC told last.
     */
    fun positionMs(): Long = if (mediaPlayer.status().isPlaying) {
        toldTime?.let { [time, toldAt] ->
            time + toldAt.elapsedNow().inWholeMilliseconds.coerceAtMost(MAX_TIME_GAP_MS)
        } ?: 0
    } else {
        mediaPlayer.status().time()
    }

    fun play(index: Int) {
        opening++
        player.controls().play(index)
    }

    fun seekTo(positionMs: Long) {
        mediaPlayer.controls().setTime(positionMs)
        if (toldTime != null) {
            toldTime = positionMs to TimeSource.Monotonic.markNow()
        }
    }

    // vlcj forbids calling libvlc on its event thread (it deadlocks, freezing the UI on the next call). The main thread
    // is where the app's commands change the queue, so an event never meets a half-changed one
    private fun onMain(action: () -> Unit) {
        scope.launch {
            action()
        }
    }

    // Longer without news, VLC is stuck, e.g. on a slow disk
    private const val MAX_TIME_GAP_MS = 500L
}

// VLC reads these in a file's address as parts of a URL and doesn't find the file
private fun vlcAddress(path: String) = if (path.startsWith("file://")) {
    path.replace("%", "%25").replace("#", "%23").replace("?", "%3F")
} else {
    path
}

actual fun setPlayListOnDevice(songs: List<Song>) {
    val paths = songs.map {
        it.path
    }
    PlayerObject.paths = paths
    PlayerObject.playerList.media().clear()
    paths.forEach {
        PlayerObject.playerList.media().add(vlcAddress(it))
    }
}

actual fun removeFromPlayListOnDevice(index: Int) {
    PlayerObject.paths = PlayerObject.paths.filterIndexed { i, _ ->
        i != index
    }
    PlayerObject.playerList.media().remove(index)
    if (index <= Player.state.currentTrackNum) {
        onCurrentSongOutdated()
    }
}

actual fun moveInPlayListOnDevice(
    from: Int,
    to: Int,
) {
    val path = PlayerObject.paths[from]
    PlayerObject.paths = PlayerObject.paths.moved(
        from = from,
        to = to
    )
    val media = PlayerObject.playerList.media()
    media.remove(from)
    media.insert(to, vlcAddress(path))
    if (Player.state.currentTrackNum in minOf(from, to)..maxOf(from, to)) {
        onCurrentSongOutdated()
    }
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
        onCurrentSongOutdated()
    }
}

// Paused, the song waits until it plays again
private fun onCurrentSongOutdated() {
    PlayerObject.outdated = true
    if (PlayerObject.mediaPlayer.status().isPlaying) {
        reopenCurrentSong()
    }
}

// VLC opens the file again where it was, with a short gap: new tags shift the sound in the open file, and an m4a goes
// silent; and VLC takes a song's new place in the list only when told to play it
private fun reopenCurrentSong() {
    PlayerObject.outdated = false
    val positionMs = PlayerObject.mediaPlayer.status().time().takeIf {
        it > 0
    } ?: PlayerObject.startedAtMs
    PlayerObject.startedAtMs = positionMs
    val index = Player.state.currentTrackNum
    val path = PlayerObject.paths.getOrNull(index) ?: return
    replaceMedia(
        index = index,
        path = path,
        options = listOf(":start-time=${positionMs / 1000.0}")
    )
    PlayerObject.play(index)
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
        vlcAddress(path),
        *options.toTypedArray()
    )
    media.remove(index + 1)
}

actual fun pauseCurrentSongOnDevice() {
    // Not controls().pause(), which starts a paused song
    PlayerObject.mediaPlayer.controls().setPause(true)
    PlayerObject.onMediaStateChanged(false)
}

actual fun resumeCurrentSongOnDevice() {
    if (PlayerObject.outdated) {
        reopenCurrentSong()
    } else {
        PlayerObject.player.controls().play()
    }
    PlayerObject.onMediaStateChanged(true)
}

actual fun stopCurrentSongOnDevice() {
    PlayerObject.startedAtMs = 0
    PlayerObject.player.controls().stop()
    PlayerObject.onMediaStateChanged(false)
}

actual fun seekToOnDevice(positionMs: Long) {
    PlayerObject.seekTo(positionMs)
}

actual fun isPlayingOnDevice(): Boolean = PlayerObject.player.status().isPlaying

actual fun isPlayingChangedOnDevice(onChange: (Boolean) -> Unit) {
    PlayerObject.onMediaStateChanged = onChange
}

actual fun currentPlayingChangedOnDevice(onChange: (String?, Int) -> Unit) {
    PlayerObject.onMediaChanged = onChange
}

actual fun playTrackOnDevice(trackNum: Int) {
    PlayerObject.outdated = false
    PlayerObject.startedAtMs = 0
    PlayerObject.play(trackNum)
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
        media.add(vlcAddress(it.path))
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
