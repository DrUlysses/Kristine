@file:OptIn(ExperimentalForeignApi::class)

package dr.ulysses.player

import dr.ulysses.Logger
import dr.ulysses.entities.Song
import dr.ulysses.entities.audioFile
import dr.ulysses.entities.moved
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.coroutines.*
import platform.AVFAudio.*
import platform.AVFoundation.*
import platform.CoreMedia.CMTimeGetSeconds
import platform.CoreMedia.CMTimeMake
import platform.Foundation.NSNotification
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSNumber
import platform.Foundation.NSOperationQueue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * Plays the queue with Apple's player. It has one song at a time, and everything but the position and the volume is
 * used on the main thread only.
 */
internal object DevicePlayer {
    var onIsPlayingChanged: (Boolean) -> Unit = {}
    var onSongChanged: (String?, Int) -> Unit = { _, _ -> }

    private val scope = MainScope()
    private val player = AVPlayer()
    private var queue: List<String> = emptyList()
    private var currentIndex = 0
    private var repeat = RepeatMode.All

    // Opening a song's file takes a moment; a newer command replaces the one before
    private var loading: Job? = null

    // Whether the player has the current song
    private var isLoaded = false

    // Where a song not loaded yet starts
    private var startAtMs = 0L

    // What the user wants, also while the song is loading
    var isWanted = false
        private set

    /**
     * Whether a song is playing, paused or loading here.
     */
    val hasSong get() = isLoaded || loading?.isActive == true

    // Songs in a row that couldn't be played
    private var failedInARow = 0

    // A call or another app took the sound while a song was playing
    private var isInterrupted = false

    // iOS may pause the player a moment before it says why
    private var pausedBySystem: TimeMark? = null

    var volume: Float
        get() = player.volume
        set(value) {
            player.volume = value
        }

    init {
        // Else the player pauses at a song's end, which looks like a pause by the system
        player.actionAtItemEnd = AVPlayerActionAtItemEndNone
        observe(AVPlayerItemDidPlayToEndTimeNotification) {
            if (it.`object` == player.currentItem) {
                failedInARow = 0
                if (repeat == RepeatMode.One) {
                    play(currentIndex)
                } else {
                    goOn()
                }
            }
        }
        observe(AVPlayerItemFailedToPlayToEndTimeNotification) {
            if (it.`object` == player.currentItem) {
                onUnplayable()
            }
        }
        // Paused by the system, e.g. when the headphones are unplugged
        observe(AVPlayerRateDidChangeNotification) {
            if (isLoaded && isWanted && player.rate == 0f) {
                pausedBySystem = TimeSource.Monotonic.markNow()
                onStopped()
            }
        }
        observe(AVAudioSessionInterruptionNotification) {
            onInterruption(it.userInfo.orEmpty())
        }
    }

    private fun observe(
        name: String?,
        action: (NSNotification) -> Unit,
    ) {
        NSNotificationCenter.defaultCenter.addObserverForName(
            name = name,
            `object` = null,
            queue = NSOperationQueue.mainQueue
        ) {
            it?.let(action)
        }
    }

    private fun onInterruption(info: Map<Any?, *>) {
        val type = (info[AVAudioSessionInterruptionTypeKey] as? NSNumber)?.unsignedLongValue
        if (type == AVAudioSessionInterruptionTypeBegan) {
            isInterrupted = isWanted || pausedBySystem?.let {
                it.elapsedNow() < 1.seconds
            } == true
            pause()
            return
        }
        val options = (info[AVAudioSessionInterruptionOptionKey] as? NSNumber)?.unsignedLongValue ?: 0u
        if (isInterrupted && options and AVAudioSessionInterruptionOptionShouldResume != 0uL) {
            resume()
        }
        isInterrupted = false
    }

    /**
     * Runs [action] on the main thread, after those before it.
     */
    fun onMain(action: DevicePlayer.() -> Unit) {
        scope.launch {
            action()
        }
    }

    fun setQueue(
        paths: List<String>,
        index: Int = 0,
        positionMs: Long = 0,
    ) {
        unload()
        queue = paths
        currentIndex = index
        startAtMs = positionMs
    }

    fun setUpcoming(
        index: Int,
        upcoming: List<String>,
    ) {
        queue = queue.take(index + 1) + upcoming
    }

    fun setRepeat(mode: RepeatMode) {
        repeat = mode
    }

    fun remove(index: Int) {
        queue = queue.filterIndexed { i, _ ->
            i != index
        }
        if (index < currentIndex) {
            currentIndex--
        } else if (index == currentIndex) {
            // Playing goes on with the song that takes its place
            unload()
            startAtMs = 0
        }
    }

    fun move(
        from: Int,
        to: Int,
    ) {
        queue = queue.moved(
            from = from,
            to = to
        )
        currentIndex = when (currentIndex) {
            from -> to
            in (from + 1)..to -> currentIndex - 1
            in to..<from -> currentIndex + 1
            else -> currentIndex
        }
    }

    fun replace(
        index: Int,
        path: String,
    ) {
        // The song that plays goes on: its open file stays the same after a move
        queue = queue.mapIndexed { i, old ->
            if (i == index) {
                path
            } else {
                old
            }
        }
    }

    fun play(index: Int) {
        if (index !in queue.indices) {
            return
        }
        currentIndex = index
        isWanted = true
        load(0)
        onSongChanged(
            queue[index],
            index
        )
    }

    fun pause() {
        isWanted = false
        player.pause()
        onIsPlayingChanged(false)
    }

    fun resume() {
        isWanted = true
        if (isLoaded) {
            start()
        } else if (loading?.isActive != true) {
            load(startAtMs)
        }
    }

    fun stop() {
        unload()
        startAtMs = 0
        onStopped()
    }

    fun seekTo(positionMs: Long) {
        if (!isLoaded) {
            startAtMs = positionMs
            return
        }
        player.seekToTime(
            time = CMTimeMake(
                value = positionMs,
                timescale = 1000
            ),
            // Else it goes to the next place that is easy to reach, seconds away. An empty CMTime isn't zero but invalid,
            // which ends the app
            toleranceBefore = CMTimeMake(
                value = 0,
                timescale = 1
            ),
            toleranceAfter = CMTimeMake(
                value = 0,
                timescale = 1
            )
        )
    }

    /**
     * The position in the current song, also while it's loading.
     */
    fun positionMs(): Long = if (isLoaded) {
        (CMTimeGetSeconds(player.currentTime()) * 1000).toLong()
    } else {
        startAtMs
    }

    private fun load(positionMs: Long) {
        unload()
        startAtMs = positionMs
        val path = queue.getOrNull(currentIndex) ?: return
        loading = scope.launch {
            val file = audioFile(path)
            // Reads the file's start
            val isPlayable = withContext(Dispatchers.IO) {
                file.playable
            }
            if (!isPlayable) {
                onUnplayable()
                return@launch
            }
            player.replaceCurrentItemWithPlayerItem(AVPlayerItem(asset = file))
            isLoaded = true
            seekTo(startAtMs)
            if (isWanted) {
                start()
            }
        }
    }

    private fun unload() {
        loading?.cancel()
        loading = null
        isLoaded = false
        player.replaceCurrentItemWithPlayerItem(null)
    }

    private fun start() {
        // Sounds also with the ring switch on silent, and goes on in the background
        AVAudioSession.sharedInstance().apply {
            setCategory(
                category = AVAudioSessionCategoryPlayback,
                error = null
            )
            setActive(
                active = true,
                error = null
            )
        }
        player.play()
        onIsPlayingChanged(true)
        // Also while a server is played along with, whose state doesn't change with it
        updateLockScreen()
    }

    /**
     * On to the next song, as when one ends.
     */
    private fun goOn() {
        when {
            currentIndex < queue.lastIndex -> play(currentIndex + 1)
            repeat == RepeatMode.All && queue.isNotEmpty() -> play(0)
            else -> stop()
        }
    }

    private fun onStopped() {
        isWanted = false
        onIsPlayingChanged(false)
    }

    // A format iOS doesn't play, like WMA, or a broken or missing file is skipped, until none of the queue could be
    // played
    private fun onUnplayable() {
        Logger.w {
            "Couldn't play ${queue.getOrNull(currentIndex)}"
        }
        if (isWanted && ++failedInARow < queue.size) {
            goOn()
        } else {
            failedInARow = 0
            stop()
        }
    }
}

/**
 * Shows the last run's queue, paused where it was; its song is loaded when the user plays it.
 */
internal fun restoreQueueOnDevice() = DevicePlayer.onMain {
    MainScope().launch {
        val positionMs = runCatching {
            Player.restoreQueue()
        }.onFailure {
            currentCoroutineContext().ensureActive()
            Logger.e(it) {
                "Restoring the queue failed"
            }
        }.getOrNull() ?: return@launch
        setQueue(
            paths = Player.state.currentPlaylist.songs.map {
                it.path
            },
            index = Player.state.currentTrackNum,
            positionMs = positionMs
        )
    }
}

actual fun setPlayListOnDevice(songs: List<Song>) {
    val paths = songs.map {
        it.path
    }
    DevicePlayer.onMain {
        setQueue(paths)
    }
}

actual fun setUpcomingOnDevice(
    currentIndex: Int,
    upcoming: List<Song>,
) {
    val paths = upcoming.map {
        it.path
    }
    DevicePlayer.onMain {
        setUpcoming(
            index = currentIndex,
            upcoming = paths
        )
    }
}

actual fun setRepeatOnDevice(mode: RepeatMode) = DevicePlayer.onMain {
    setRepeat(mode)
}

actual fun removeFromPlayListOnDevice(index: Int) = DevicePlayer.onMain {
    remove(index)
}

actual fun moveInPlayListOnDevice(
    from: Int,
    to: Int,
) = DevicePlayer.onMain {
    move(
        from = from,
        to = to
    )
}

actual fun replaceInPlayListOnDevice(
    index: Int,
    song: Song,
) = DevicePlayer.onMain {
    replace(
        index = index,
        path = song.path
    )
}

actual fun playTrackOnDevice(trackNum: Int) = DevicePlayer.onMain {
    play(trackNum)
}

actual fun pauseCurrentSongOnDevice() = DevicePlayer.onMain {
    pause()
}

actual fun resumeCurrentSongOnDevice() = DevicePlayer.onMain {
    resume()
}

actual fun stopCurrentSongOnDevice() = DevicePlayer.onMain {
    stop()
}

actual fun seekToOnDevice(positionMs: Long) = DevicePlayer.onMain {
    seekTo(positionMs)
    updateLockScreen()
}

actual fun isPlayingOnDevice(): Boolean = DevicePlayer.isWanted

actual fun currentPlayingChangedOnDevice(onChange: (String?, Int) -> Unit) {
    DevicePlayer.onSongChanged = onChange
}

actual fun isPlayingChangedOnDevice(onChange: (Boolean) -> Unit) {
    DevicePlayer.onIsPlayingChanged = onChange
}
