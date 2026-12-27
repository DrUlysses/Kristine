package dr.ulysses.player

import dr.ulysses.Logger
import dr.ulysses.entities.*
import kotlinx.browser.document
import kotlinx.browser.localStorage
import kotlinx.browser.window
import kotlinx.coroutines.*
import org.w3c.dom.HTMLAudioElement
import org.w3c.dom.url.URL
import org.w3c.files.Blob
import org.w3c.files.File
import kotlin.js.Promise

private val scope = MainScope()
private var queue: List<String> = emptyList()
private var currentIndex = 0
private var repeat = RepeatMode.All
private var isPlayingCallback: ((Boolean) -> Unit)? = null
private var currentPlayingCallback: ((String?, Int) -> Unit)? = null

// Reading a song's file takes a moment; a newer command replaces the one before
private var loading: Job? = null

// The song the element has, as an address of its file in memory or on a WebDAV server; null until it's loaded
private var loadedUrl: String? = null

// Where a song not loaded yet starts
private var startAtMs = 0L

// What the user wants, also while the song is loading
private var isWanted = false

// Songs in a row that couldn't be played
private var failedInARow = 0

/**
 * Plays the songs of [MusicFolder].
 */
internal val audioElement = (document.createElement("audio") as HTMLAudioElement).apply {
    addEventListener("timeupdate") {
        // Without a sound card a song also starts, and fails a moment later
        if (currentTime > 1) {
            failedInARow = 0
        }
    }
    addEventListener("playing") {
        isPlayingCallback?.invoke(true)
    }
    addEventListener("pause") {
        // Also comes at a song's end, and when one is unloaded for the next
        if (!isWanted) {
            isPlayingCallback?.invoke(false)
        } else if (!ended && loadedUrl != null) {
            // Paused by the browser, e.g. with the keyboard's media key
            isWanted = false
            isPlayingCallback?.invoke(false)
        }
    }
    addEventListener("play") {
        isWanted = true
    }
    addEventListener("ended") {
        if (repeat == RepeatMode.One) {
            playTrackOnDevice(currentIndex)
        } else {
            goOn()
        }
    }
    addEventListener("error") {
        // A format the browser doesn't know, a broken file, or one gone while it played
        if (loadedUrl != null) {
            onFailed()
        }
    }
    window.addEventListener("pagehide") {
        keepPosition()
    }
}

/**
 * On to the next song, as when one ends.
 */
private fun goOn() {
    when {
        currentIndex < queue.lastIndex -> playTrackOnDevice(currentIndex + 1)
        repeat == RepeatMode.All && queue.isNotEmpty() -> playTrackOnDevice(0)
        else -> onStopped()
    }
}

private fun onStopped() {
    isWanted = false
    isPlayingCallback?.invoke(false)
}

private fun unload() {
    loading?.cancel()
    loading = null
    loadedUrl?.let {
        loadedUrl = null
        audioElement.pause()
        audioElement.removeAttribute("src")
        URL.revokeObjectURL(it)
    }
}

/**
 * Loads the current song and plays it if [isWanted]. A song on a server plays while it loads, unless [whole].
 */
private fun load(
    positionMs: Long,
    whole: Boolean = false,
) {
    unload()
    startAtMs = positionMs
    val path = queue.getOrNull(currentIndex) ?: return
    loading = scope.launch {
        // Without the folder every song would fail; asking for it works right after a click
        if (!MusicFolder.open()) {
            return@launch onStopped()
        }
        val address = MusicFolder.streamAddress(path).takeIf {
            !whole && !isWma(path)
        } ?: MusicFolder.file(path)?.let {
            playable(
                path = path,
                file = it
            )
        }?.let {
            URL.createObjectURL(it)
        }
        loading = null
        if (address == null) {
            if (MusicFolder.isStillThere()) {
                onUnplayable()
            } else {
                onStopped()
            }
            return@launch
        }
        loadedUrl = address
        audioElement.src = address
        audioElement.currentTime = startAtMs / 1000.0
        if (isWanted) {
            play()
        }
    }
}

private fun isWma(path: String) = path.endsWith(
    suffix = ".wma",
    ignoreCase = true
)

/**
 * [file], or its sound as WAV for WMA, which no browser plays; null when it can't be decoded.
 */
private suspend fun playable(
    path: String,
    file: File,
): Blob? = if (isWma(path)) {
    soundOf(
        file = file,
        action = SoundAction.Wav
    )?.unsafeCast<Blob>()
} else {
    file
}

private fun play() {
    scope.launch {
        runCatching {
            playElement(audioElement).await()
        }.onFailure {
            ensureActive()
            // Also when the next song interrupts it; a song that can't be played tells through its error event
            Logger.d(it) {
                "Playing didn't start"
            }
            if (isRefused(it)) {
                onStopped()
            }
        }
    }
}

private fun playElement(audio: HTMLAudioElement): Promise<JsAny?> = js("audio.play()")

// Browsers start sound only after the user did something on the page
private fun isRefused(error: Throwable) = "NotAllowedError" in error.toString()

/**
 * The element gave up on its song. If its folder is gone, playing can go on here once it's back. Else a song from a
 * server gets a second try as a whole file, in case only webdav.worker.js didn't get through, and any other is skipped.
 */
private fun onFailed() {
    val failed = loadedUrl ?: return
    val positionMs = positionOnDevice()
    scope.launch {
        val isThere = MusicFolder.isStillThere()
        if (loadedUrl != failed) {
            return@launch
        }
        if (!isThere) {
            unload()
            startAtMs = positionMs
            onStopped()
        } else if (failed.startsWith("blob:")) {
            onUnplayable()
        } else {
            load(
                positionMs = positionMs,
                whole = true
            )
        }
    }
}

private fun onUnplayable() {
    Logger.w {
        "Couldn't play ${queue.getOrNull(currentIndex)}"
    }
    unload()
    if (++failedInARow < queue.size) {
        goOn()
    } else {
        failedInARow = 0
        onStopped()
    }
}

/**
 * The position in the current song, also while it's loading.
 */
internal fun positionOnDevice(): Long = if (loadedUrl == null) {
    startAtMs
} else {
    (audioElement.currentTime * 1000).toLong()
}

/**
 * Shows the last visit's queue, paused where it was; its song is loaded when the user plays it.
 */
internal suspend fun restoreQueueOnDevice() {
    val positionMs = Player.restoreQueue() ?: return
    queue = Player.state.currentPlaylist.songs.map {
        it.path
    }
    currentIndex = Player.state.currentTrackNum
    startAtMs = keptPosition(queue[currentIndex]) ?: positionMs
}

// The queue is saved with each new song and pause. A page that closes while playing can only store something at once
private const val POSITION = "kristine.position"

private fun keepPosition() {
    queue.getOrNull(currentIndex)?.let {
        val _ = runCatching {
            localStorage.setItem(
                key = POSITION,
                value = "${positionOnDevice()} $it"
            )
        }
    }
}

private fun keptPosition(path: String): Long? = runCatching {
    localStorage.getItem(POSITION)
}.getOrNull()?.takeIf {
    it.substringAfter(' ') == path
}?.substringBefore(' ')?.toLongOrNull()

actual fun setPlayListOnDevice(songs: List<Song>) {
    unload()
    queue = songs.map {
        it.path
    }
    currentIndex = 0
    startAtMs = 0
}

actual fun removeFromPlayListOnDevice(index: Int) {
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

actual fun moveInPlayListOnDevice(
    from: Int,
    to: Int,
) {
    queue = queue.moved(
        from = from,
        to = to
    )
    currentIndex = Player.state.currentTrackNum
}

actual fun replaceInPlayListOnDevice(
    index: Int,
    song: Song,
) {
    queue = queue.mapIndexed { i, path ->
        if (i == index) {
            song.path
        } else {
            path
        }
    }
    // The browser can't read the changed file through the old address
    if (index == currentIndex) {
        load(positionOnDevice())
    }
}

actual fun pauseCurrentSongOnDevice() {
    isWanted = false
    audioElement.pause()
    isPlayingCallback?.invoke(false)
}

actual fun resumeCurrentSongOnDevice() {
    isWanted = true
    if (loadedUrl != null) {
        play()
    } else if (loading?.isActive != true) {
        load(startAtMs)
    }
}

actual fun stopCurrentSongOnDevice() {
    unload()
    startAtMs = 0
    onStopped()
}

actual fun seekToOnDevice(positionMs: Long) {
    if (loadedUrl == null) {
        startAtMs = positionMs
    } else {
        audioElement.currentTime = positionMs / 1000.0
    }
}

actual fun isPlayingOnDevice(): Boolean = isWanted

actual fun isPlayingChangedOnDevice(onChange: (Boolean) -> Unit) {
    isPlayingCallback = onChange
}

actual fun currentPlayingChangedOnDevice(onChange: (String?, Int) -> Unit) {
    currentPlayingCallback = onChange
}

actual fun playTrackOnDevice(trackNum: Int) {
    if (trackNum !in queue.indices) {
        return
    }
    currentIndex = trackNum
    isWanted = true
    load(0)
    currentPlayingCallback?.invoke(queue[trackNum], trackNum)
}

actual fun setUpcomingOnDevice(
    currentIndex: Int,
    upcoming: List<Song>,
) {
    queue = queue.take(currentIndex + 1) + upcoming.map {
        it.path
    }
}

actual fun setRepeatOnDevice(mode: RepeatMode) {
    repeat = mode
}
