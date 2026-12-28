package dr.ulysses.player

import android.content.Context
import android.net.wifi.WifiManager
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.media3.common.*
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import dr.ulysses.Logger
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import java.net.InetAddress
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource
import androidx.media3.common.Player as MediaPlayer

// Google's own receiver app, which shows title, artist, album and cover
private const val DEFAULT_RECEIVER = "CC1AD845"

// Skipping fast loads only the song it ends at
private val LOAD_DELAY = 200.milliseconds

// A cover from a catalog can take longer; the song doesn't wait for it
private val COVER_TIMEOUT = 2.seconds

private val LAUNCH_TIMEOUT = 30.seconds

// How long a lost connection is tried again before playback comes back to the phone
private val REJOIN_TIMEOUT = 60.seconds
private val REJOIN_INTERVAL = 1.seconds

private const val VOLUME_STEPS = 20

/**
 * Plays its queue on a Google Cast [device], one song after the other: the device gets each song from [CastFiles]
 * when it's due, so the queue lives here alone.
 *
 * @param onStarted Called once when the device is ready for songs
 * @param onEnded Called once when it's over, with the reason unless it was asked for; the queue and position stay
 */
@UnstableApi
internal class CastPlayer(
    context: Context,
    private val device: CastDevice,
    private val onStarted: () -> Unit,
    private val onEnded: (String?) -> Unit,
) : SimpleBasePlayer(Looper.getMainLooper()) {
    private val scope = MainScope()

    // The phone must stay awake and online to hand out the songs
    private val wakeLock = context.getSystemService(PowerManager::class.java).newWakeLock(
        PowerManager.PARTIAL_WAKE_LOCK,
        "kristine:cast"
    ).apply {
        setReferenceCounted(false)
    }

    @Suppress("DEPRECATION")
    private val wifiLock = context.applicationContext.getSystemService(WifiManager::class.java).createWifiLock(
        WifiManager.WIFI_MODE_FULL_HIGH_PERF,
        "kristine:cast"
    ).apply {
        setReferenceCounted(false)
    }

    private var items = emptyList<MediaItemData>()
    private var index = 0
    private var isPlayWanted = false
    private var state = STATE_IDLE
    private var error: PlaybackException? = null
    private var repeat = REPEAT_MODE_ALL
    private var volume = 1f
    private var isMuted = false
    private var isVolumeFixed = false

    // The position when it was last known, and when that was
    private var knownPositionMs = 0L
    private var knownAt = 0L

    private var channel: CastChannel? = null
    private var files: CastFiles? = null

    // This phone's address when the last song was loaded, which is part of the song's address
    private var loadedFrom: InetAddress? = null
    private var isOver = false
    private var lastRequest = 0

    // The receiver app: the request that starts it, then its session and address
    private var launchRequest: Int? = null
    private var sessionId: String? = null
    private var appAddress: String? = null
    private var isJoined = false

    // The song on the device: the request that loads it, then its session
    private var loadJob: Job? = null
    private var loadRequest: Int? = null
    private var isLoadedPlaying = false
    private var mediaSessionId: Int? = null

    // Until the device answers these, what it tells is older than what was asked for
    private var mediaRequest: Int? = null
    private var volumeRequest: Int? = null

    fun start() {
        scope.launch {
            var lostAt: TimeSource.Monotonic.ValueTimeMark? = null
            while (!isOver) {
                try {
                    val opened = CastChannel.open(device)
                    if (isOver) {
                        // Ended while it connected
                        opened.close()
                        return@launch opened.run {}
                    }
                    channel = opened
                    isJoined = false
                    if (files == null) {
                        files = CastFiles(opened.deviceAddress).also {
                            it.start()
                        }
                    }
                    join(opened)
                    opened.run(::onMessage)
                } catch (e: Exception) {
                    currentCoroutineContext().ensureActive()
                    Logger.d(e) {
                        "No connection to the Cast device"
                    }
                }
                if (isOver) {
                    return@launch
                }
                if (sessionId == null) {
                    return@launch end("Couldn't connect to ${device.name}")
                }
                if (isJoined || lostAt == null) {
                    lostAt = TimeSource.Monotonic.markNow()
                }
                if (lostAt.elapsedNow() > REJOIN_TIMEOUT) {
                    return@launch end("Lost the connection to ${device.name}")
                }
                delay(REJOIN_INTERVAL)
            }
        }
    }

    /**
     * Ends the receiver app on the device; [onEnded] is called at once.
     */
    fun stopCasting() = end(null)

    private fun join(channel: CastChannel) {
        channel.send(
            namespace = CAST_CONNECTION_NAMESPACE,
            payload = type("CONNECT")
        )
        if (sessionId != null) {
            // The app may have ended meanwhile
            request(
                namespace = CAST_RECEIVER_NAMESPACE,
                type = "GET_STATUS"
            )
            return
        }
        launchRequest = request(
            namespace = CAST_RECEIVER_NAMESPACE,
            type = "LAUNCH"
        ) {
            put("appId", DEFAULT_RECEIVER)
        }
        scope.launch {
            delay(LAUNCH_TIMEOUT)
            if (sessionId == null) {
                channel.close()
            }
        }
    }

    private fun end(reason: String?) {
        if (isOver) {
            return
        }
        knownPositionMs = positionMs()
        isOver = true
        isPlayWanted = false
        state = STATE_IDLE
        error = null
        loadJob?.cancel()
        sessionId?.let {
            request(
                namespace = CAST_RECEIVER_NAMESPACE,
                type = "STOP"
            ) {
                put("sessionId", it)
            }
        }
        // Not in this player's scope, which ends now: the last message still goes out
        val ending = channel
        val served = files
        CoroutineScope(Dispatchers.IO).launch {
            ending?.close()
            served?.stop()
            delay(1.seconds)
            scope.cancel()
        }
        changed()
        onEnded(reason)
    }

    private fun request(
        namespace: String,
        type: String,
        content: JsonObjectBuilder.() -> Unit = {},
    ): Int {
        val id = ++lastRequest
        channel?.send(
            namespace = namespace,
            payload = buildJsonObject {
                put("type", type)
                put("requestId", id)
                content()
            },
            to = if (namespace == CAST_MEDIA_NAMESPACE) {
                appAddress ?: CAST_RECEIVER
            } else {
                CAST_RECEIVER
            }
        )
        return id
    }

    private fun onMessage(message: CastMessage) {
        if (isOver) {
            return
        }
        val payload = message.payload
        val type = payload.string("type")
        val request = payload["requestId"].number()?.toInt()?.takeIf {
            it != 0
        }
        when (type) {
            "RECEIVER_STATUS" -> onReceiverStatus(
                status = payload["status"].fields(),
                request = request
            )

            "LAUNCH_ERROR" -> end("${device.name} refused to play")
            "MEDIA_STATUS" -> onMediaStatus(
                status = (payload["status"] as? JsonArray)?.firstOrNull().fields(),
                request = request
            )

            // Asked for something it can't do any more; the next status tells where it is
            "INVALID_PLAYER_STATE", "INVALID_REQUEST", "LOAD_FAILED", "LOAD_CANCELLED" -> when (request) {
                null -> {}
                loadRequest -> fail()
                mediaRequest -> {
                    mediaRequest = null
                    request(
                        namespace = CAST_MEDIA_NAMESPACE,
                        type = "GET_STATUS"
                    )
                }
            }
        }
        changed()
    }

    private fun onReceiverStatus(
        status: JsonObject,
        request: Int?,
    ) {
        if (volumeRequest == null || request == volumeRequest) {
            volumeRequest = null
            val told = status["volume"].fields()
            volume = told["level"].number()?.toFloat()?.coerceIn(0f, 1f) ?: volume
            isMuted = (told["muted"] as? JsonPrimitive)?.booleanOrNull ?: isMuted
            isVolumeFixed = told.string("controlType") == "fixed"
        }
        val apps = (status["applications"] as? JsonArray).orEmpty().map {
            it.fields()
        }
        val isFirst = sessionId == null
        val app = if (!isFirst) {
            apps.find {
                it.string("sessionId") == sessionId
            } ?: return end("${device.name} stopped playing for this phone")
        } else if (request == launchRequest) {
            apps.find {
                it.string("appId") == DEFAULT_RECEIVER
            } ?: return
        } else {
            return
        }
        if (isJoined) {
            return
        }
        isJoined = true
        sessionId = app.string("sessionId")
        appAddress = app.string("transportId")
        channel?.send(
            namespace = CAST_CONNECTION_NAMESPACE,
            payload = type("CONNECT"),
            to = appAddress ?: CAST_RECEIVER
        )
        if (isFirst) {
            scope.launch {
                rememberCastDevice(device)
            }
            onStarted()
        } else if (state == STATE_BUFFERING || state == STATE_READY) {
            // Lost on the way: what was asked for last, or this phone's address, with which the song was loaded
            if (mediaSessionId == null || mediaRequest != null || channel?.localAddress != loadedFrom) {
                load()
            } else {
                mediaRequest = request(
                    namespace = CAST_MEDIA_NAMESPACE,
                    type = "GET_STATUS"
                )
            }
        }
    }

    private fun onMediaStatus(
        status: JsonObject,
        request: Int?,
    ) {
        val isAnswer = request != null && request == mediaRequest
        if (isAnswer) {
            mediaRequest = null
        }
        val session = status["mediaSessionId"].number()?.toInt()
        if (session == null) {
            // Nothing is loaded any more: the song ended while nobody listened
            if (isAnswer && mediaSessionId != null) {
                onSongEnded()
            }
            return
        }
        if (request != null && request == loadRequest) {
            loadRequest = null
            mediaSessionId = session
            if (isPlayWanted != isLoadedPlaying) {
                sendPlayWanted()
            }
        }
        if (session != mediaSessionId) {
            return
        }
        status["media"].fields()["duration"].number()?.let {
            setDuration((it * C.MICROS_PER_SECOND).roundToLong())
        }
        val told = status.string("playerState")
        val isLoading = status["extendedStatus"].fields().string("playerState") == "LOADING"
        if (told == "IDLE" && !isLoading) {
            when (status.string("idleReason")) {
                "FINISHED" -> onSongEnded()
                "ERROR" -> fail()
                // Stopped on the device, or replaced by another phone: playing again loads it again
                "CANCELLED", "INTERRUPTED" -> {
                    setPosition(positionMs())
                    mediaSessionId = null
                    mediaRequest = null
                    isPlayWanted = false
                    state = STATE_READY
                }
            }
            return
        }
        if (mediaRequest != null) {
            return
        }
        status["currentTime"].number()?.let {
            setPosition((it * 1000).roundToLong())
        }
        when (told) {
            "PLAYING", "PAUSED" -> {
                state = STATE_READY
                isPlayWanted = told == "PLAYING"
            }

            else -> state = STATE_BUFFERING
        }
    }

    private fun onSongEnded() {
        mediaSessionId = null
        mediaRequest = null
        when {
            repeat == REPEAT_MODE_ONE -> goTo(index)
            index < items.lastIndex -> goTo(index + 1)
            repeat == REPEAT_MODE_ALL -> goTo(0)
            else -> {
                setPosition(positionMs())
                state = STATE_ENDED
            }
        }
    }

    private fun goTo(index: Int) {
        this.index = index
        setPosition(0)
        load()
    }

    private fun fail() {
        // It never got through to this phone: no other song would play either
        if (files?.isReached != true) {
            return end("${device.name} can't reach this phone; both must be on the same network, without a VPN")
        }
        setPosition(positionMs())
        forgetSong()
        state = STATE_IDLE
        error = PlaybackException(
            "${device.name} can't play the song",
            null,
            PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
        )
    }

    private fun forgetSong() {
        loadJob?.cancel()
        loadRequest = null
        mediaSessionId = null
        mediaRequest = null
    }

    // Loads the current song at the current position
    private fun load() {
        setPosition(positionMs())
        forgetSong()
        error = null
        val item = items.getOrNull(index)?.mediaItem
        if (item == null || isOver) {
            state = STATE_IDLE
            return
        }
        state = STATE_BUFFERING
        loadJob = scope.launch {
            delay(LOAD_DELAY)
            val cover = scope.async {
                runCatching {
                    castCover(item.mediaId)
                }.onFailure {
                    currentCoroutineContext().ensureActive()
                    Logger.d(it) {
                        "No cover for the Cast device"
                    }
                }.getOrNull()
            }
            val image = withTimeoutOrNull(COVER_TIMEOUT) {
                cover.await()
            }
            // Lost: joining again loads the song
            val host = channel?.localAddress ?: return@launch
            val folder = files?.offer(
                path = item.mediaId,
                cover = image,
                host = host
            ) ?: return@launch
            loadedFrom = host
            isLoadedPlaying = isPlayWanted
            loadRequest = request(
                namespace = CAST_MEDIA_NAMESPACE,
                type = "LOAD"
            ) {
                put("autoplay", isPlayWanted)
                put("currentTime", knownPositionMs / 1000.0)
                putJsonObject("media") {
                    put("contentId", "$folder/song")
                    put("contentType", castMimeType(item.mediaId))
                    put("streamType", "BUFFERED")
                    putJsonObject("metadata") {
                        // A music track
                        put("metadataType", 3)
                        put("title", item.mediaMetadata.title?.toString())
                        put("artist", item.mediaMetadata.artist?.toString())
                        item.mediaMetadata.albumTitle?.let {
                            put("albumName", it.toString())
                        }
                        if (image != null) {
                            putJsonArray("images") {
                                addJsonObject {
                                    put("url", "$folder/cover")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    private fun sendPlayWanted() {
        mediaRequest = mediaCommand(
            if (isPlayWanted) {
                "PLAY"
            } else {
                "PAUSE"
            }
        )
    }

    private fun mediaCommand(
        type: String,
        content: JsonObjectBuilder.() -> Unit = {},
    ) = request(
        namespace = CAST_MEDIA_NAMESPACE,
        type = type
    ) {
        put("mediaSessionId", mediaSessionId)
        content()
    }

    private fun setPosition(positionMs: Long) {
        knownPositionMs = positionMs
        knownAt = SystemClock.elapsedRealtime()
    }

    // The device tells its position only when something changes
    private fun positionMs(): Long {
        val playedMs = if (state == STATE_READY && isPlayWanted) {
            SystemClock.elapsedRealtime() - knownAt
        } else {
            0
        }
        val durationUs = items.getOrNull(index)?.durationUs ?: C.TIME_UNSET
        return if (durationUs == C.TIME_UNSET) {
            knownPositionMs + playedMs
        } else {
            (knownPositionMs + playedMs).coerceAtMost(durationUs / 1000)
        }
    }

    private fun setDuration(durationUs: Long) {
        val item = items.getOrNull(index)
        if (item == null || item.durationUs == durationUs || durationUs < 0) {
            return
        }
        items = items.toMutableList().also {
            it[index] = item.buildUpon().setDurationUs(durationUs).setIsSeekable(true).build()
        }
    }

    private fun changed() {
        val isBusy = isPlayWanted && (state == STATE_BUFFERING || state == STATE_READY)
        if (isBusy) {
            // shortcut: no timeout, as a queue may play for days; end() and pausing give it back
            @Suppress("WakelockTimeout")
            wakeLock.acquire()
            wifiLock.acquire()
        } else {
            wakeLock.release()
            wifiLock.release()
        }
        invalidateState()
    }

    private fun done(): ListenableFuture<*> {
        changed()
        return Futures.immediateVoidFuture()
    }

    override fun getState(): State {
        val hasItems = items.isNotEmpty()
        return State.Builder()
            .setAvailableCommands(
                if (isVolumeFixed) {
                    COMMANDS
                } else {
                    COMMANDS_WITH_VOLUME
                }
            ).setPlaylist(items)
            .setCurrentMediaItemIndex(
                if (hasItems) {
                    index
                } else {
                    C.INDEX_UNSET
                }
            ).setContentPositionMs {
                positionMs()
            }.setPlaybackState(
                if (hasItems) {
                    state
                } else {
                    STATE_IDLE
                }
            ).setPlayWhenReady(isPlayWanted, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlayerError(error)
            .setRepeatMode(repeat)
            .setVolume(volume)
            .setDeviceInfo(DEVICE_INFO)
            .setDeviceVolume((volume * VOLUME_STEPS).roundToInt())
            .setIsDeviceMuted(isMuted)
            .build()
    }

    override fun handleSetMediaItems(
        mediaItems: List<MediaItem>,
        startIndex: Int,
        startPositionMs: Long,
    ): ListenableFuture<*> {
        items = mediaItems.map(::entry)
        index = startIndex.coerceIn(0, items.lastIndex.coerceAtLeast(0))
        setPosition(startPositionMs.coerceAtLeast(0))
        if (state != STATE_IDLE) {
            load()
        }
        return done()
    }

    override fun handleAddMediaItems(
        index: Int,
        mediaItems: List<MediaItem>,
    ): ListenableFuture<*> = change {
        addAll(index, mediaItems.map(::entry))
    }

    override fun handleMoveMediaItems(
        fromIndex: Int,
        toIndex: Int,
        newIndex: Int,
    ): ListenableFuture<*> = change {
        Util.moveItems(this, fromIndex, toIndex, newIndex)
    }

    override fun handleRemoveMediaItems(
        fromIndex: Int,
        toIndex: Int,
    ): ListenableFuture<*> = change(
        fallback = fromIndex
    ) {
        subList(fromIndex, toIndex).clear()
    }

    /**
     * Changes the queue; the current song plays on, or the one at [fallback] when it's gone.
     */
    private fun change(
        fallback: Int = 0,
        edit: MutableList<MediaItemData>.() -> Unit,
    ): ListenableFuture<*> {
        val current = items.getOrNull(index)?.uid
        items = items.toMutableList().apply(edit)
        val moved = items.indexOfFirst {
            it.uid == current
        }
        if (moved != -1) {
            index = moved
            return done()
        }
        index = fallback.coerceIn(0, items.lastIndex.coerceAtLeast(0))
        setPosition(0)
        if (state != STATE_IDLE) {
            load()
        }
        return done()
    }

    private fun entry(item: MediaItem) = MediaItemData.Builder(Any()).setMediaItem(item).setIsSeekable(true).build()

    override fun handlePrepare(): ListenableFuture<*> {
        if (state == STATE_IDLE) {
            load()
        }
        return done()
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        setPosition(positionMs())
        isPlayWanted = playWhenReady
        if (mediaSessionId != null) {
            sendPlayWanted()
        } else if (playWhenReady && state == STATE_READY) {
            // It was stopped on the device
            load()
        }
        return done()
    }

    override fun handleSeek(
        mediaItemIndex: Int,
        positionMs: Long,
        seekCommand: Int,
    ): ListenableFuture<*> {
        if (mediaItemIndex !in items.indices) {
            return Futures.immediateVoidFuture()
        }
        val isSameSong = mediaItemIndex == index
        index = mediaItemIndex
        setPosition(positionMs.coerceAtLeast(0))
        if (isSameSong && mediaSessionId != null) {
            mediaRequest = mediaCommand("SEEK") {
                put("currentTime", knownPositionMs / 1000.0)
            }
        } else if (state != STATE_IDLE) {
            load()
        }
        return done()
    }

    override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> {
        repeat = repeatMode
        return done()
    }

    override fun handleStop(): ListenableFuture<*> {
        setPosition(positionMs())
        if (mediaSessionId != null) {
            mediaCommand("STOP")
        }
        forgetSong()
        state = STATE_IDLE
        error = null
        return done()
    }

    override fun handleRelease(): ListenableFuture<*> {
        end(null)
        return Futures.immediateVoidFuture()
    }

    override fun handleSetVolume(
        volume: Float,
        volumeOperationType: Int,
    ): ListenableFuture<*> {
        this.volume = volume
        return sendVolume(
            key = "level",
            value = JsonPrimitive(volume)
        )
    }

    override fun handleSetDeviceVolume(
        deviceVolume: Int,
        flags: Int,
    ): ListenableFuture<*> = handleSetVolume(
        volume = (deviceVolume.toFloat() / VOLUME_STEPS).coerceIn(0f, 1f),
        volumeOperationType = C.VOLUME_OPERATION_TYPE_SET_VOLUME
    )

    override fun handleIncreaseDeviceVolume(flags: Int): ListenableFuture<*> = handleSetDeviceVolume(
        deviceVolume = (volume * VOLUME_STEPS).roundToInt() + 1,
        flags = flags
    )

    override fun handleDecreaseDeviceVolume(flags: Int): ListenableFuture<*> = handleSetDeviceVolume(
        deviceVolume = (volume * VOLUME_STEPS).roundToInt() - 1,
        flags = flags
    )

    override fun handleSetDeviceMuted(
        muted: Boolean,
        flags: Int,
    ): ListenableFuture<*> {
        isMuted = muted
        return sendVolume(
            key = "muted",
            value = JsonPrimitive(muted)
        )
    }

    private fun sendVolume(
        key: String,
        value: JsonPrimitive,
    ): ListenableFuture<*> {
        volumeRequest = request(
            namespace = CAST_RECEIVER_NAMESPACE,
            type = "SET_VOLUME"
        ) {
            putJsonObject("volume") {
                put(key, value)
            }
        }
        return done()
    }

    private companion object {
        val DEVICE_INFO: DeviceInfo = DeviceInfo.Builder(DeviceInfo.PLAYBACK_TYPE_REMOTE)
            .setMaxVolume(VOLUME_STEPS)
            .build()

        val COMMANDS: MediaPlayer.Commands = MediaPlayer.Commands.Builder().addAll(
            COMMAND_PLAY_PAUSE,
            COMMAND_PREPARE,
            COMMAND_STOP,
            COMMAND_SEEK_TO_DEFAULT_POSITION,
            COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            COMMAND_SEEK_TO_PREVIOUS,
            COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            COMMAND_SEEK_TO_NEXT,
            COMMAND_SEEK_TO_MEDIA_ITEM,
            COMMAND_SEEK_BACK,
            COMMAND_SEEK_FORWARD,
            COMMAND_SET_REPEAT_MODE,
            COMMAND_GET_CURRENT_MEDIA_ITEM,
            COMMAND_GET_TIMELINE,
            COMMAND_GET_METADATA,
            COMMAND_SET_MEDIA_ITEM,
            COMMAND_CHANGE_MEDIA_ITEMS,
            COMMAND_GET_VOLUME,
            COMMAND_GET_DEVICE_VOLUME,
            COMMAND_RELEASE,
        ).build()

        // Some devices leave the volume to the amplifier or TV they are plugged into
        val COMMANDS_WITH_VOLUME: MediaPlayer.Commands = COMMANDS.buildUpon().addAll(
            COMMAND_SET_VOLUME,
            COMMAND_SET_DEVICE_VOLUME_WITH_FLAGS,
            COMMAND_ADJUST_DEVICE_VOLUME_WITH_FLAGS,
        ).build()
    }
}

private fun JsonElement?.fields(): JsonObject = this as? JsonObject ?: JsonObject(emptyMap())

private fun JsonElement?.number(): Double? = (this as? JsonPrimitive)?.doubleOrNull

internal fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
