package dr.ulysses.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dr.ulysses.Logger
import dr.ulysses.entities.*
import dr.ulysses.network.*
import dr.ulysses.ui.views.getCurrentPosition
import dr.ulysses.ui.views.getCurrentPositionMs
import dr.ulysses.ui.views.getVolume
import dr.ulysses.ui.views.setVolume
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.concurrent.Volatile
import kotlin.math.abs
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

// Below this, two speakers sound as one; a seek's own skip is worse than the drift
private const val DRIFT_TOLERANCE_MS = 50L

// One check alone may be wrong, e.g. on slow Wi-Fi: the middle one of this many counts
private const val DRIFT_CHECKS = 3

// A device that isn't in step after this many corrections in a song never lands exactly: each further one must be worth
// twice as much, as every one is heard as a short pause
private const val EXACT_CORRECTIONS = 3

// More than any device takes to play on after a seek
private const val MAX_SEEK_LAG_MS = 1000L

// Longer without a new position, the device's player is stuck
private val MAX_POSITION_STEP = 1500.milliseconds
private val POSITION_CHECK_INTERVAL = 20.milliseconds

// The server tells its position in whole seconds; further apart, it was moved
private const val SEEK_TOLERANCE_MS = 2000L

// Radio keeps this many songs queued after the current one, and doesn't repeat any of the last queued
private const val RADIO_AHEAD = 3
private const val RADIO_RECENT = 50

enum class RepeatMode {
    None,
    All,
    One,
}

/**
 * @param isRemotePlaying Commands go to the connected server instead of this device
 */
data class PlayerState(
    val currentSong: Song? = null,
    val isPlaying: Boolean = false,
    val currentTrackNum: Int = 0,
    val currentPlaylist: Playlist = Playlist(),
    val isRemotePlaying: Boolean = false,
    val shuffle: Boolean = false,
    val repeatMode: RepeatMode = RepeatMode.All,
    /**
     * Songs like the one before them keep coming; see [Radio].
     */
    val radio: Boolean = false,
)

/**
 * The local queue as saved for the next start: song paths, the current song's index and its position.
 */
@Serializable
private data class LastQueue(
    val paths: List<String>,
    val index: Int,
    val positionMs: Long,
)

object Player {
    // Written one after the other, so an older queue never overwrites a newer one
    private val queueToSave = MutableStateFlow<LastQueue?>(null)
    private val saving = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private var snapshotState by mutableStateOf(PlayerState())

    var state: PlayerState
        get() = snapshotState
        private set(value) {
            snapshotState = value
            onStateChanged()
        }

    /**
     * Called after each state change, on the thread that made it; the device's media session follows a server so.
     */
    var onStateChanged: () -> Unit = {}

    // The local queue survives a session as a remote control
    private var localState: PlayerState? = null

    // The queue's order before shuffling, restored when shuffle is turned off
    private var originalOrder: List<Song>? = null

    // Radio applies its picks on the main thread: the device player and the saved position must be read there
    private val radioScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var radioJob: Job? = null

    // The server song this device plays along with, as a local file path
    private var followedPath: String? = null

    // How far ahead to seek so this device is in step once it plays on, learned from one correction to the next
    private var seekLagMs = 0L
    private var wasCorrected = false

    // How far this device was ahead at the last checks, how often it was corrected in this song, and for which delay
    private val drifts = mutableListOf<Long>()
    private var corrections = 0
    private var driftDelayMs = 0L
    private var isCheckingDrift = false

    private val remote get() = state.isRemotePlaying

    /**
     * As a remote control: the server's whole queue, null while only the songs around the current one are known.
     */
    private var remoteQueue: List<Song>? by mutableStateOf(null)

    /**
     * Whether [onMoveInQueueCommand] works; an older server doesn't tell its whole queue.
     */
    val canMoveInQueue get() = !remote || remoteQueue != null

    // As a remote control: whether the server takes songs out of its queue; an older one doesn't say so
    private var canRemoveRemotely by mutableStateOf(false)

    /**
     * Whether [onRemoveFromQueueCommand] works for the queue shown.
     */
    val canRemoveFromQueue get() = !remote || (canRemoveRemotely && remoteQueue != null)

    /**
     * As a remote control: the server's volume, 0 to 1.
     */
    var remoteVolume by mutableStateOf(1f)
        private set

    // As a remote control: the server's position in milliseconds and when it came, counted on while the server plays
    private var remotePosition = 0L
    private var remotePositionAt = TimeSource.Monotonic.markNow()

    // As a server: the volume to go back to while silent for clients that play along
    @Volatile
    private var silencedVolume: Float? = null

    // The track the app last asked the device for. Device reports lag behind fast clicking, so until the device
    // confirms this track, reports about other tracks are stale and must not move the UI back
    @Volatile
    private var requestedTrack: Int? = null

    init {
        saving.launch {
            queueToSave.filterNotNull().collect {
                writeQueue(it)
            }
        }
        isPlayingChangedOnDevice { isPlaying ->
            if (!remote) {
                setState {
                    copy(
                        isPlaying = isPlaying
                    )
                }
            }
        }
        currentPlayingChangedOnDevice { path, place ->
            // The device moved on by itself (end of song, skip): follow it; an unknown path changes nothing. The device's
            // place tells copies of a song apart, unless the queue changed meanwhile
            val songs = state.currentPlaylist.songs
            val index = place.takeIf {
                songs.getOrNull(it)?.path == path
            } ?: songs.indexOfFirst {
                it.path == path
            }
            if (remote || index == -1) {
                return@currentPlayingChangedOnDevice
            }
            requestedTrack?.let { requested ->
                if (requested != index) {
                    return@currentPlayingChangedOnDevice
                }
                requestedTrack = null
            }
            setState {
                copy(
                    currentSong = currentPlaylist.songs[index],
                    currentTrackNum = index
                )
            }
        }
    }

    /**
     * The current song's position in seconds, on this device or on the connected server.
     */
    fun position(): Int = if (remote) {
        (remotePositionMs() / 1000).toInt()
    } else {
        getCurrentPosition()
    }

    private fun remotePositionMs(): Long = remotePosition + if (state.isPlaying) {
        remotePositionAt.elapsedNow().inWholeMilliseconds
    } else {
        0
    }

    /**
     * How far what is heard is in the current song, in milliseconds: from this device when it plays, else from the
     * connected server, as exact as its last [onRemotePosition]. Must be called on the main thread.
     */
    fun soundPositionMs(): Long = if (remote && followedPath == null) {
        remotePositionMs()
    } else {
        getCurrentPositionMs()
    }

    /**
     * As a remote control: the server's position right now, more exact than the seconds of its queue window.
     */
    fun onRemotePosition(positionMs: Long) {
        if (remote) {
            remotePosition = positionMs
            remotePositionAt = TimeSource.Monotonic.markNow()
        }
    }

    private fun playTrack(trackNum: Int) {
        requestedTrack = trackNum
        playTrackOnDevice(trackNum)
    }

    fun setRemote(remote: Boolean) {
        if (remote == this.remote) {
            return
        }
        remoteQueue = null
        canRemoveRemotely = false
        if (remote) {
            // The web app's controls act on the server from now on: nothing may play on here without them
            if (!canPlayServerSongsHere && state.isPlaying) {
                pauseCurrentSongOnDevice()
                state = state.copy(
                    isPlaying = false
                )
            }
            localState = state
            state = PlayerState(
                isRemotePlaying = true,
                shuffle = state.shuffle,
                repeatMode = state.repeatMode
            )
        } else {
            state = localState ?: PlayerState()
            localState = null
            // The device played the server's songs; it gets the local queue back, paused
            if (followedPath != null) {
                followedPath = null
                stopCurrentSongOnDevice()
                setPlayListOnDevice(state.currentPlaylist.songs)
            }
        }
    }

    /**
     * As a remote control: the server takes songs out of its queue.
     */
    fun onRemoteCanRemove() {
        canRemoveRemotely = remote
    }

    /** As a remote control: shows the server's queue window. */
    fun onRemoteWindow(window: QueueWindowUpdate) {
        if (!remote) {
            return
        }
        window.volume?.let {
            remoteVolume = it
        }
        val toldMs = (window.position ?: 0) * 1000L
        val knownMs = remotePositionMs()
        // The window has whole seconds only, and took a moment to come: the known position is more exact if it agrees
        remotePosition = if (window.current?.path == state.currentSong?.path && knownMs - toldMs in 0..1500) {
            knownMs
        } else {
            toldMs
        }
        remotePositionAt = TimeSource.Monotonic.markNow()
        window.queue?.let {
            remoteQueue = it
        }
        val queue = remoteQueue
        setState {
            copy(
                currentSong = window.current,
                isPlaying = window.isPlaying,
                shuffle = window.shuffle ?: shuffle,
                repeatMode = window.repeatMode ?: repeatMode,
                radio = window.radio ?: radio,
                currentPlaylist = Playlist(
                    name = "Server",
                    songs = queue ?: listOfNotNull(window.previous, window.current, window.next)
                ),
                currentTrackNum = when {
                    queue != null -> window.currentIndex ?: queue.currentIn(window)

                    window.previous != null -> 1
                    else -> 0
                }
            )
        }
    }

    // A song may be queued twice: its neighbors tell which one plays, or where the one was that left the queue
    private fun List<Song>.currentIn(window: QueueWindowUpdate): Int {
        val matches = (0..size).filter {
            window.current == null || getOrNull(it)?.path == window.current.path
        }
        return matches.firstOrNull {
            getOrNull(it - 1)?.path == window.previous?.path && getOrNull(it + 1)?.path == window.next?.path
        } ?: matches.firstOrNull() ?: 0
    }

    /**
     * As a remote control that plays along: moves this device to the server's position plus [delayMs] when several checks
     * agree that it is further than [DRIFT_TOLERANCE_MS] from there. Must be called on the main thread, where the
     * device's player lives.
     */
    suspend fun correctDrift(delayMs: Long) {
        if (isCheckingDrift) {
            return
        }
        if (!canCorrectDrift()) {
            drifts.clear()
            return
        }
        if (delayMs != driftDelayMs) {
            driftDelayMs = delayMs
            forgetDrift()
        }
        val positionMs = try {
            isCheckingDrift = true
            newPositionOnDevice()
        } finally {
            isCheckingDrift = false
        }
        // Paused meanwhile, or stuck
        if (positionMs == null || !canCorrectDrift()) {
            drifts.clear()
            return
        }
        drifts += positionMs - remotePositionMs() - delayMs
        if (drifts.size < DRIFT_CHECKS) {
            return
        }
        val aheadMs = drifts.sorted()[DRIFT_CHECKS / 2]
        drifts.clear()
        // What is left after a correction is how long this device takes to play on after a seek
        if (wasCorrected && abs(aheadMs) < MAX_SEEK_LAG_MS) {
            seekLagMs = (seekLagMs - aheadMs).coerceIn(0, MAX_SEEK_LAG_MS)
        }
        wasCorrected = abs(aheadMs) > DRIFT_TOLERANCE_MS shl (corrections - EXACT_CORRECTIONS + 1).coerceAtLeast(0)
        if (wasCorrected) {
            corrections++
            seekToOnDevice(remotePositionMs() + delayMs + seekLagMs)
        }
    }

    // A Cast device takes seconds to play on after a seek, so chasing the drift would only stutter
    private fun canCorrectDrift() =
        remote && state.isPlaying && followedPath != null && Casting.state.device == null && isPlayingOnDevice()

    // After a new song, a seek or a pause the checks before say nothing anymore
    private fun forgetDrift() {
        drifts.clear()
        corrections = 0
        wasCorrected = false
    }

    // Android tells its position in steps up to a second apart: in between it looks behind, so only a new one counts
    private suspend fun newPositionOnDevice(): Long? {
        val oldMs = getCurrentPositionMs()
        return withTimeoutOrNull(MAX_POSITION_STEP) {
            var positionMs = oldMs
            while (positionMs == oldMs) {
                delay(POSITION_CHECK_INTERVAL)
                positionMs = getCurrentPositionMs()
            }
            positionMs
        }
    }

    /** As a remote control that plays along: plays [song] (a local copy of the server's current song) on this device. */
    fun followOnDevice(
        song: Song?,
        isPlaying: Boolean,
    ) {
        if (!remote) {
            return
        }
        if (song?.path != followedPath) {
            followedPath = song?.path
            if (song == null) {
                stopCurrentSongOnDevice()
                return
            }
            setPlayListOnDevice(listOf(song))
            playTrackOnDevice(0)
            // Where the server is by now, also after a download
            seekToOnDevice(remotePositionMs() + seekLagMs)
            forgetDrift()
        } else if (song != null && abs(getCurrentPositionMs() - position() * 1000L) > SEEK_TOLERANCE_MS) {
            // Someone moved the server within the song
            seekToOnDevice(remotePositionMs() + seekLagMs)
            forgetDrift()
        }
        if (song == null) {
            return
        }
        if (isPlaying) {
            resumeCurrentSongOnDevice()
        } else {
            pauseCurrentSongOnDevice()
            forgetDrift()
        }
    }

    fun onPlaySongCommand(song: Song) {
        if (!song.isPlayable()) {
            return
        }
        if (remote) {
            // A pick from the server's window ("Up next") moves the server's queue instead of replacing it
            when (song) {
                state.currentPlaylist.songs.getOrNull(state.currentTrackNum + 1) -> {
                    return NetworkManager.send(NextCommand)
                }

                state.currentPlaylist.songs.getOrNull(state.currentTrackNum - 1) -> {
                    return NetworkManager.send(PreviousCommand)
                }
            }
            // A song of the server's queue: the server jumps to it; any other plays on its own
            if (
                state.currentPlaylist.songs.any {
                    it.path == song.path
                }
            ) {
                return NetworkManager.send(PlaySongCommand(song.copy(artwork = null)))
            }
            startQueue(
                songs = listOf(song),
                first = song
            )
            return
        }
        // A song outside the queue goes to its front, so the device plays what the UI shows
        if (song !in state.currentPlaylist.songs) {
            onSongsChanged(listOf(song) + state.currentPlaylist.songs)
        }
        onPlayInQueueCommand(state.currentPlaylist.songs.indexOf(song))
    }

    /**
     * Jumps to the song at [index] of the queue, here or on the connected server.
     */
    fun onPlayInQueueCommand(index: Int) {
        val songs = state.currentPlaylist.songs
        val song = songs.getOrNull(index)
        if (song?.isPlayable() != true) {
            return
        }
        // Without the server's whole queue, the index says nothing to it
        if (remote && remoteQueue == null) {
            return onPlaySongCommand(song)
        }
        if (remote) {
            val first = songs.indexOfFirst {
                it.path == song.path
            }
            return NetworkManager.send(
                PlaySongCommand(
                    song = song.copy(
                        artwork = null
                    ),
                    index = index.takeIf {
                        it != first
                    }
                )
            )
        }
        setState {
            copy(
                currentTrackNum = index,
                currentSong = song
            )
        }
        playTrack(index)
    }

    /** The device got a queue from outside the app (Android Auto, Bluetooth) and is starting it at [trackNum]. */
    fun onQueueSetByDevice(
        playlist: Playlist,
        trackNum: Int,
    ) {
        if (remote) {
            return
        }
        requestedTrack = trackNum
        setState {
            copy(
                currentPlaylist = playlist,
                currentTrackNum = trackNum,
                currentSong = playlist.songs.getOrNull(trackNum)
            )
        }
    }

    fun onPauseCommand() = if (remote) {
        NetworkManager.send(PauseCommand)
    } else {
        pauseCurrentSongOnDevice()
    }

    fun onResumeCommand() = if (remote) {
        NetworkManager.send(ResumeCommand)
    } else {
        resumeCurrentSongOnDevice()
    }

    fun onPlayOrPauseCommand() {
        val playing = if (remote) {
            state.isPlaying
        } else {
            isPlayingOnDevice()
        }
        if (playing) {
            onPauseCommand()
        } else {
            onResumeCommand()
        }
    }

    fun onToggleShuffleCommand() = setShuffle(!state.shuffle)

    /**
     * On: the songs after the current one play in random order. Off: they go back to the order the queue had,
     * continuing after the current song. Songs already played stay where they are, and so does the current one.
     */
    fun setShuffle(shuffle: Boolean) {
        if (remote) {
            // Shown right away; the server's next window confirms it
            setState {
                copy(
                    shuffle = shuffle
                )
            }
            return NetworkManager.send(ShuffleCommand(shuffle))
        }
        if (shuffle == state.shuffle) {
            return
        }
        val songs = state.currentPlaylist.songs
        val current = state.currentTrackNum
        val played = songs.take(current + 1)
        val upcoming = if (shuffle) {
            originalOrder = songs
            songs.drop(current + 1).shuffled()
        } else {
            val original = originalOrder ?: songs
            originalOrder = null
            val position = original.indexOf(songs.getOrNull(current)).coerceAtLeast(0)
            (original.drop(position + 1) + original.take(position)).withoutCopies(songs.take(current))
        }
        setState {
            copy(
                shuffle = shuffle,
                currentPlaylist = currentPlaylist.copy(
                    songs = played + upcoming
                )
            )
        }
        setUpcomingOnDevice(
            currentIndex = current,
            upcoming = upcoming
        )
    }

    // One copy goes for each of [songs], the last ones first; a song queued twice and played once is still to come
    private fun List<Song>.withoutCopies(songs: List<Song>): List<Song> {
        val copies = songs.groupingBy {
            it.path
        }.eachCount().toMutableMap()
        return asReversed().filter {
            val left = copies[it.path] ?: 0
            copies[it.path] = left - 1
            left <= 0
        }.asReversed()
    }

    fun onToggleRadioCommand() = setRadio(!state.radio)

    /**
     * On: the songs after the current one are replaced by songs like it, and more keep coming. Off: the queue stays as
     * it is.
     */
    fun setRadio(on: Boolean) {
        if (remote) {
            // Shown right away; the server's next window confirms it
            setState {
                copy(
                    radio = on
                )
            }
            return NetworkManager.send(RadioCommand(on))
        }
        if (on && state.radio) {
            return
        }
        radioJob?.cancel()
        radioJob = null
        setState {
            copy(
                radio = on
            )
        }
        if (on) {
            fillRadio(replace = true)
        }
    }

    /**
     * Queues songs like the last one ahead until [RADIO_AHEAD] wait after the current song; with [replace], the songs
     * after the current one go first. A pick that finds the queue changed meanwhile is made again.
     */
    private fun fillRadio(replace: Boolean = false) {
        if (radioJob?.isActive == true) {
            return
        }
        val songs = state.currentPlaylist.songs
        val current = state.currentTrackNum
        val kept = if (replace) {
            songs.take(current + 1)
        } else {
            songs
        }
        val missing = RADIO_AHEAD - (kept.size - current - 1)
        val last = kept.lastOrNull()
        if (missing <= 0 || last == null) {
            return
        }
        radioJob = radioScope.launch {
            val picked = withContext(Dispatchers.Default) {
                Radio.next(
                    after = last,
                    avoid = kept.takeLast(RADIO_RECENT).map {
                        it.path
                    }.toSet(),
                    count = missing
                )
            }
            if (!state.radio || remote || picked.isEmpty()) {
                return@launch
            }
            // A skip meanwhile moved the current song, usually still within the kept ones
            val now = state.currentTrackNum
            if (state.currentPlaylist.songs !== songs || now >= kept.size) {
                radioJob = null
                return@launch fillRadio(replace)
            }
            // The order before shuffling is of songs radio replaced
            originalOrder = null
            setState {
                copy(
                    currentPlaylist = currentPlaylist.copy(
                        songs = kept + picked
                    )
                )
            }
            setUpcomingOnDevice(
                currentIndex = now,
                upcoming = (kept + picked).drop(now + 1)
            )
        }
    }

    fun onSwitchRepeatCommand() = setRepeat(
        when (state.repeatMode) {
            RepeatMode.None -> RepeatMode.All
            RepeatMode.All -> RepeatMode.One
            RepeatMode.One -> RepeatMode.None
        }
    )

    /**
     * Also what the device does when a song ends: play it again (One), start the queue over (All) or stop (None).
     */
    fun setRepeat(mode: RepeatMode) {
        setState {
            copy(
                repeatMode = mode
            )
        }
        if (remote) {
            return NetworkManager.send(RepeatCommand(mode))
        }
        setRepeatOnDevice(mode)
    }

    /**
     * As a server: no sound while a client plays its songs, without changing the volume clients see and set.
     */
    fun setSilent(silent: Boolean) {
        val volume = silencedVolume
        if (silent && volume == null) {
            silencedVolume = getVolume()
            setVolume(0f)
        }
        if (!silent && volume != null) {
            silencedVolume = null
            setVolume(volume)
        }
    }

    private fun reportedVolume() = silencedVolume ?: getVolume()

    /**
     * Sets this device's volume, or the connected server's.
     */
    fun onVolumeCommand(volume: Float) {
        if (remote) {
            remoteVolume = volume
            return NetworkManager.send(SetVolumeCommand(volume))
        }
        if (silencedVolume != null) {
            silencedVolume = volume
        } else {
            setVolume(volume)
        }
        // Other clients show the new volume too
        tellClients(
            position = getCurrentPosition(),
            volume = volume
        )
    }

    fun onSeekCommand(positionMs: Long) {
        val position = (positionMs / 1000).toInt()
        if (remote) {
            remotePosition = position * 1000L
            remotePositionAt = TimeSource.Monotonic.markNow()
            return NetworkManager.send(SeekCommand(position))
        }
        seekToOnDevice(positionMs)
        // Clients count on from the position they were told, which a seek changes
        tellClients(position)
    }

    fun onNextCommand() {
        if (remote) {
            return NetworkManager.send(NextCommand)
        }
        val songs = state.currentPlaylist.songs
        when {
            state.repeatMode == RepeatMode.One -> replayCurrent()
            state.currentTrackNum < songs.size - 1 -> {
                setState {
                    copy(
                        currentSong = songs[currentTrackNum + 1],
                        currentTrackNum = currentTrackNum + 1
                    )
                }
                playTrack(state.currentTrackNum)
            }

            // Skipped faster than radio picks: on to its next pick, not back to the queue's start
            state.radio && radioJob?.isActive == true -> radioScope.launch {
                radioJob?.join()
                onNextCommand()
            }

            state.repeatMode == RepeatMode.All && songs.isNotEmpty() -> {
                // A finished shuffled queue is reshuffled for the next round
                val queue = if (state.shuffle) {
                    songs.shuffled()
                } else {
                    songs
                }
                setState {
                    copy(
                        currentPlaylist = currentPlaylist.copy(
                            songs = queue
                        ),
                        currentSong = queue.first(),
                        currentTrackNum = 0
                    )
                }
                if (state.shuffle) {
                    setPlayListOnDevice(queue)
                }
                playTrack(0)
            }
        }
    }

    fun onPreviousCommand() {
        if (remote) {
            return NetworkManager.send(PreviousCommand)
        }
        val songs = state.currentPlaylist.songs
        when {
            state.repeatMode == RepeatMode.One -> replayCurrent()
            state.currentTrackNum > 0 -> {
                setState {
                    copy(
                        currentSong = songs[currentTrackNum - 1],
                        currentTrackNum = currentTrackNum - 1
                    )
                }
                playTrack(state.currentTrackNum)
            }

            state.repeatMode == RepeatMode.All && songs.isNotEmpty() -> {
                setState {
                    copy(
                        currentSong = songs.last(),
                        currentTrackNum = songs.lastIndex
                    )
                }
                playTrack(songs.lastIndex)
            }
        }
    }

    private fun replayCurrent() {
        val song = state.currentPlaylist.songs.getOrNull(state.currentTrackNum) ?: return
        setState {
            copy(
                currentSong = song
            )
        }
        playTrack(state.currentTrackNum)
        // The same song from its start looks like no change
        tellClients(0)
    }

    /**
     * Starts a new queue of [songs] at [first], as a click in a song list or a playlist does; moving within the
     * queue (next, previous, a click in the queue) is [onPlaySongCommand].
     *
     * @param firstIndex Where [first] is in [songs], for a playlist of MPD, which may hold a song twice; Kristine's don't
     */
    fun startQueue(
        songs: List<Song>,
        first: Song,
        firstIndex: Int = songs.indexOf(first),
    ) {
        if (!remote) {
            // A new queue is a new choice: radio stops
            radioJob?.cancel()
            setState {
                copy(
                    radio = false
                )
            }
            // Shuffled, the clicked song still comes first
            originalOrder = songs.takeIf {
                state.shuffle
            }
            onSongsChanged(
                if (state.shuffle) {
                    listOf(first) + (songs - first).shuffled()
                } else {
                    songs
                }
            )
            onPlaySongCommand(first)
            return
        }
        // The server answers with its new window; the songs go without artwork to keep the message small
        val queue = songs.filter {
            it.isPlayable()
        }
        NetworkManager.send(
            SetPlaylistCommand(
                songs = queue.map {
                    it.copy(
                        artwork = null
                    )
                },
                // Songs left out of the queue don't count
                currentSongIndex = songs.take(firstIndex.coerceAtLeast(0)).count {
                    it.isPlayable()
                }
            )
        )
    }

    fun onSongsChanged(songs: List<Song>) {
        val playable = songs.filter {
            it.isPlayable()
        }
        if (remote) {
            return
        }
        setState {
            copy(
                currentPlaylist = currentPlaylist.copy(
                    songs = playable
                )
            )
        }
        setPlayListOnDevice(playable)
    }

    /**
     * Takes every copy of [song] out of the local queue, e.g. because its file goes; a server's queue stays.
     */
    fun onRemoveFromQueueCommand(song: Song) {
        if (remote) {
            return
        }
        state.currentPlaylist.songs.indices.reversed().filter {
            state.currentPlaylist.songs[it].path == song.path
        }.forEach(::onRemoveFromQueueCommand)
    }

    /**
     * Takes the song at [index] out of the queue, here or on the connected server; the current song stops (MPD goes on
     * with the next one), any other keeps playing.
     */
    fun onRemoveFromQueueCommand(index: Int) {
        val songs = state.currentPlaylist.songs
        if (index !in songs.indices || !canRemoveFromQueue) {
            return
        }
        val isCurrent = index == state.currentTrackNum
        val queue = songs.filterIndexed { i, _ ->
            i != index
        }
        if (remote) {
            remoteQueue = queue
        } else {
            // Else turning shuffle off brings the song back
            originalOrder = originalOrder?.withoutCopies(listOf(songs[index]))
            requestedTrack = requestedTrack?.let {
                when {
                    it > index -> it - 1
                    it == index -> null
                    else -> it
                }
            }
            if (isCurrent) {
                stopCurrentSongOnDevice()
            }
        }
        // As a remote control: shown right away; the server's next window confirms it
        setState {
            copy(
                currentPlaylist = currentPlaylist.copy(
                    songs = queue
                ),
                // Play resumes where the removed song was, so the next song plays next
                currentTrackNum = if (index < currentTrackNum) {
                    currentTrackNum - 1
                } else {
                    currentTrackNum
                },
                currentSong = if (isCurrent) {
                    null
                } else {
                    currentSong
                }
            )
        }
        if (remote) {
            return NetworkManager.send(
                RemoveFromQueueCommand(
                    index = index,
                    path = songs[index].path
                )
            )
        }
        removeFromPlayListOnDevice(index)
    }

    /**
     * Moves the song at [from] in the queue to [to], here or on the connected server; the current song plays on.
     */
    fun onMoveInQueueCommand(
        from: Int,
        to: Int,
    ) {
        val songs = state.currentPlaylist.songs
        if (from == to || from !in songs.indices || to !in songs.indices) {
            return
        }

        fun moved(index: Int) = when (index) {
            from -> to
            in from..to -> index - 1
            in to..from -> index + 1
            else -> index
        }
        requestedTrack = requestedTrack?.let(::moved)
        val queue = songs.moved(
            from = from,
            to = to
        )
        if (remote) {
            remoteQueue = queue
        }
        // As a remote control: shown right away; the server's next window confirms it
        setState {
            copy(
                currentPlaylist = currentPlaylist.copy(
                    songs = queue
                ),
                currentTrackNum = moved(currentTrackNum)
            )
        }
        if (remote) {
            return NetworkManager.send(
                MoveInQueueCommand(
                    from = from,
                    to = to,
                    path = songs[from].path
                )
            )
        }
        moveInPlayListOnDevice(
            from = from,
            to = to
        )
    }

    /**
     * [song]'s file has new tags and is at [newPath] now, maybe where it was: the local queue follows, and if the song
     * plays, it plays on.
     */
    fun onSongFileChanged(
        song: Song,
        newPath: String,
    ) {
        if (remote) {
            return
        }
        val moved = song.copy(
            path = newPath
        )

        fun List<Song>.followed() = map {
            if (it.path == song.path) {
                moved
            } else {
                it
            }
        }
        originalOrder = originalOrder?.followed()
        val songs = state.currentPlaylist.songs
        val indices = songs.indices.filter {
            songs[it].path == song.path
        }
        if (indices.isEmpty()) {
            return
        }
        setState(
            songGoesOn = true
        ) {
            copy(
                currentPlaylist = currentPlaylist.copy(
                    songs = songs.followed()
                ),
                currentSong = if (currentSong?.path == song.path) {
                    moved
                } else {
                    currentSong
                }
            )
        }
        indices.forEach {
            replaceInPlayListOnDevice(
                index = it,
                song = moved
            )
        }
    }

    // A missing file must never reach the device player: VLC errors on it and the skip chain can crash it
    private fun Song.isPlayable() = state != Song.State.NotDownloaded

    /**
     * Loads the queue the last run saved, paused, unless a queue is set already, and returns the position to start
     * at in milliseconds; null when there is nothing to load. The caller hands the queue to the device.
     */
    suspend fun restoreQueue(): Long? {
        val saved = SettingsRepository.get(SettingKey.LastQueue)?.value?.let {
            runCatching {
                Json.decodeFromString<LastQueue>(it)
            }.getOrNull()
        } ?: return null
        val byPath = SongRepository.ownSongs().associateBy {
            it.path
        }
        // Songs deleted since drop out; the queue goes on without them
        val songs = saved.paths.mapNotNull {
            byPath[it]
        }.filter {
            it.isPlayable()
        }
        val index = if (byPath[saved.paths.getOrNull(saved.index)]?.isPlayable() == true) {
            saved.paths.take(saved.index).count {
                byPath[it]?.isPlayable() == true
            }
        } else {
            -1
        }
        // Checked after loading: something may have started playing meanwhile
        if (
            index == -1 ||
            remote ||
            state.currentPlaylist.songs.isNotEmpty()
        ) {
            return null
        }
        // Not through setState: saving now would store position 0 before the device seeks
        state = state.copy(
            currentPlaylist = state.currentPlaylist.copy(
                songs = songs
            ),
            currentTrackNum = index,
            currentSong = songs[index]
        )
        // Also for clients that connect before anything plays
        tellClients((saved.positionMs / 1000).toInt())
        return saved.positionMs
    }

    private fun saveQueue() {
        queueToSave.value = LastQueue(
            paths = state.currentPlaylist.songs.map {
                it.path
            },
            index = state.currentTrackNum,
            positionMs = getCurrentPositionMs()
        )
    }

    private suspend fun writeQueue(queue: LastQueue) {
        runCatching {
            SettingsRepository.upsert(
                Setting(
                    key = SettingKey.LastQueue,
                    value = Json.encodeToString(queue)
                )
            )
        }.onFailure {
            currentCoroutineContext().ensureActive()
            Logger.e(it) {
                "Saving the queue failed"
            }
        }
    }

    private fun PlayerState.window(): QueueWindowUpdate {
        val songs = currentPlaylist.songs

        // Songs go without artwork: it would make every message megabytes big
        fun at(index: Int) = songs.getOrNull(index)?.copy(
            artwork = null
        )
        return QueueWindowUpdate(
            current = currentSong?.copy(
                artwork = null
            ),
            next = at(currentTrackNum + 1),
            previous = at(currentTrackNum - 1),
            isPlaying = isPlaying,
            queue = songs,
            shuffle = shuffle,
            repeatMode = repeatMode,
            radio = radio
        )
    }

    /**
     * As a server: the queue and the current song, at [position] seconds.
     */
    private fun tellClients(
        position: Int,
        volume: Float = reportedVolume(),
    ) = NetworkManager.sendPlayerUpdate(
        state.window().copy(
            position = position,
            volume = volume
        )
    )

    /**
     * @param songGoesOn The current song stays the same though its path changes
     */
    private inline fun setState(
        songGoesOn: Boolean = false,
        update: PlayerState.() -> PlayerState,
    ) {
        val old = state
        state = state.update()
        // Only the device that really plays reports to its clients
        if (remote) {
            return
        }
        // A pause keeps the position for the next start
        if (
            state.currentPlaylist.songs !== old.currentPlaylist.songs ||
            state.currentTrackNum != old.currentTrackNum ||
            (old.isPlaying && !state.isPlaying)
        ) {
            saveQueue()
        }
        if (state.radio) {
            fillRadio()
        }
        if (state.window() != old.window()) {
            tellClients(
                // The device still tells where the song before was
                if (songGoesOn || state.currentSong?.path == old.currentSong?.path) {
                    getCurrentPosition()
                } else {
                    0
                }
            )
        }
    }
}

expect fun setPlayListOnDevice(songs: List<Song>)

/** Replaces the queue entries after [currentIndex] with [upcoming] without interrupting the song that plays. */
expect fun setUpcomingOnDevice(
    currentIndex: Int,
    upcoming: List<Song>,
)

/** What the device does when a song ends by itself. */
expect fun setRepeatOnDevice(mode: RepeatMode)

/** Removes the queue entry at [index] without interrupting the song that plays. */
expect fun removeFromPlayListOnDevice(index: Int)

/**
 * Moves the queue entry at [from] to [to] without interrupting the song that plays.
 */
expect fun moveInPlayListOnDevice(
    from: Int,
    to: Int,
)

/** Gives the queue entry at [index] the path and tags of [song], the same song after a move; if it plays, it plays on. */
expect fun replaceInPlayListOnDevice(
    index: Int,
    song: Song,
)

/** Starts playing the queue at [trackNum] in one step; a separate resume could race the switch and play another track. */
expect fun playTrackOnDevice(trackNum: Int)
expect fun pauseCurrentSongOnDevice()
expect fun isPlayingOnDevice(): Boolean
expect fun resumeCurrentSongOnDevice()
expect fun stopCurrentSongOnDevice()
expect fun seekToOnDevice(positionMs: Long)

/**
 * Tells the path of the song the device plays now and its place in the queue.
 */
expect fun currentPlayingChangedOnDevice(onChange: (String?, Int) -> Unit)
expect fun isPlayingChangedOnDevice(onChange: (Boolean) -> Unit)
