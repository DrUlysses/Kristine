package dr.ulysses.player

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import dr.ulysses.Logger
import dr.ulysses.player.PlayerObject.onCurrentPlayingChangedOnDevice
import dr.ulysses.player.PlayerObject.onIsPlayingChangedOnDevice
import kotlinx.coroutines.*
import kristine.shared.generated.resources.Res
import kristine.shared.generated.resources.play
import androidx.media3.common.Player as MediaPlayer
import androidx.media3.session.R as MediaSessionR
import androidx.media3.ui.R as MediaUiR

class PlaybackService : MediaLibraryService() {

    private var mediaSession: MediaLibrarySession? = null

    // The phone's own player, also while a Cast device plays
    private lateinit var exo: ExoPlayer
    private lateinit var sessionPlayer: ServerMirroringPlayer

    // Set while a Cast device plays or is being connected
    private var castPlayer: CastPlayer? = null

    // Songs in a row that couldn't be played
    private var failedInARow = 0

    // The player must be called on the main thread
    private val scope = MainScope()
    private val callback by lazy {
        MediaLibrarySessionCallback(this)
    }

    companion object {
        private const val NOTIFICATION_ID = 228
        private const val CHANNEL_ID = "kristine_session_notification_channel_id"
    }

    @UnstableApi // MediaSessionService.setListener
    override fun onCreate() {
        super.onCreate()
        exo = ExoPlayer.Builder(this).build().apply {
            val attributes = AudioAttributes.Builder()
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .setUsage(C.USAGE_MEDIA)
                .build()
            skipSilenceEnabled = false
            setHandleAudioBecomingNoisy(false)
            setAudioAttributes(attributes, true)
            addListener(PlaybackListener(this))
        }

        // The app shuffles the queue itself; ExoPlayer only repeats as told
        exo.repeatMode = MediaPlayer.REPEAT_MODE_ALL
        PlayerObject.player = exo
        // Watches, headsets and the notification control a connected server through it
        sessionPlayer = ServerMirroringPlayer(exo)
        mediaSession = MediaLibrarySession.Builder(this, sessionPlayer, callback).build()
        Casting.caster = object : Caster {
            override val devices = castDevices(this@PlaybackService)

            override fun castTo(device: CastDevice?) = this@PlaybackService.castTo(device)
        }

        setListener(MediaSessionServiceListener())
        // After a restart (an update, the system's cleanup) the session shows the last queue, paused, not an empty player
        scope.launch {
            val positionMs = runCatching {
                Player.restoreQueue()
            }.onFailure {
                currentCoroutineContext().ensureActive()
                Logger.e(it) {
                    "Restoring the queue failed"
                }
            }.getOrNull() ?: return@launch
            exo.setMediaItems(
                Player.state.currentPlaylist.songs.map {
                    it.toMediaItem()
                },
                Player.state.currentTrackNum,
                positionMs
            )
            exo.prepare()
        }
    }

    @OptIn(UnstableApi::class)
    private fun castTo(device: CastDevice?) {
        // From one Cast device to another it plays on
        val isCastPlaying = castPlayer?.playWhenReady == true
        castPlayer?.stopCasting()
        Casting.state = CastState(
            device = device,
            isConnecting = device != null
        )
        if (device == null) {
            return
        }
        lateinit var cast: CastPlayer
        cast = CastPlayer(
            context = this,
            device = device,
            onStarted = {
                play(
                    to = cast,
                    // Also when it was started or paused here while connecting
                    playWhenReady = isCastPlaying || exo.playWhenReady
                )
                Casting.state = CastState(
                    device = device
                )
            },
            onEnded = { error ->
                castPlayer = null
                Casting.state = CastState(
                    error = error
                )
                if (PlayerObject.player === cast) {
                    // Never loud by surprise
                    play(
                        to = exo,
                        playWhenReady = false
                    )
                }
            }
        )
        cast.addListener(PlaybackListener(cast))
        castPlayer = cast
        cast.start()
    }

    /**
     * Moves the queue, where it is, to the player [to].
     */
    @OptIn(UnstableApi::class)
    private fun play(
        to: MediaPlayer,
        playWhenReady: Boolean,
    ) {
        val from = PlayerObject.player ?: return
        failedInARow = 0
        // From here on only the new one tells the app what plays
        PlayerObject.player = to
        to.repeatMode = from.repeatMode
        to.setMediaItems(
            List(from.mediaItemCount) {
                from.getMediaItemAt(it)
            },
            from.currentMediaItemIndex,
            from.currentPosition
        )
        to.playWhenReady = playWhenReady
        to.prepare()
        from.pause()
        from.stop()
        sessionPlayer.use(to)
        onIsPlayingChangedOnDevice(to.isPlaying)
    }

    @OptIn(UnstableApi::class)
    override fun onGetSession(
        controllerInfo: MediaSession.ControllerInfo,
    ): MediaLibrarySession? = mediaSession

    @OptIn(UnstableApi::class)
    override fun onTaskRemoved(rootIntent: Intent?) {
        mediaSession?.let {
            val player = it.player
            if (!player.playWhenReady || player.mediaItemCount == 0) {
                stopSelf()
            }
        }
    }

    @UnstableApi
    override fun onDestroy() {
        scope.cancel()
        Casting.caster = null
        PlayerObject.player = null
        castPlayer?.release()
        Player.onStateChanged = {}
        mediaSession?.run {
            release()
        }
        exo.release()
        callback.release()
        clearListener()
        super.onDestroy()
    }

    /**
     * Tells the app what [player] does while it's the one that plays, and skips what it can't play.
     */
    @UnstableApi
    private inner class PlaybackListener(private val player: MediaPlayer) : MediaPlayer.Listener {
        private val isInUse
            get() = PlayerObject.player === player

        override fun onPlayerError(error: PlaybackException) {
            super.onPlayerError(error)
            if (!isInUse) {
                return
            }
            // A missing, broken or unsupported file is skipped, until none of the queue could be played
            // The codes before the audio output's: reading, parsing, decoding, and getting stuck in a file
            val isFile = error.errorCode < PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED
            if (isFile && player.hasNextMediaItem() && ++failedInARow < player.mediaItemCount) {
                playNextOnDevice()
            } else {
                failedInARow = 0
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            super.onIsPlayingChanged(isPlaying)
            if (!isInUse) {
                return
            }
            if (isPlaying) {
                failedInARow = 0
            }
            onIsPlayingChangedOnDevice(isPlaying)
        }

        override fun onMediaItemTransition(
            mediaItem: MediaItem?,
            reason: Int,
        ) {
            super.onMediaItemTransition(mediaItem, reason)
            if (!isInUse) {
                return
            }
            // The media id is the song path exactly as the app gave it
            onCurrentPlayingChangedOnDevice(
                mediaItem?.mediaId,
                player.currentMediaItemIndex
            )
        }
    }

    @UnstableApi // MediaSessionService.Listener
    private inner class MediaSessionServiceListener : Listener {

        // Android 12+: a controller tried to resume playback while the service is in the background
        override fun onForegroundServiceStartNotAllowedException() {
            if (
                Build.VERSION.SDK_INT >= 33 &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) {
                // Notification permission is required but not granted
                return
            }
            val notificationManagerCompat = NotificationManagerCompat.from(this@PlaybackService)
            ensureNotificationChannel(notificationManagerCompat)
            val builder =
                NotificationCompat.Builder(this@PlaybackService, CHANNEL_ID)
                    .setSmallIcon(MediaUiR.drawable.exo_notification_small_icon)
                    .setContentTitle(Res.string.play.toString())
                    .setStyle(
                        NotificationCompat.BigTextStyle().bigText(Res.string.play.toString())
                    ).setPriority(NotificationCompat.PRIORITY_DEFAULT)
                    .setAutoCancel(true)
            notificationManagerCompat.notify(NOTIFICATION_ID, builder.build())
        }
    }

    private fun ensureNotificationChannel(notificationManagerCompat: NotificationManagerCompat) {
        if (
            Build.VERSION.SDK_INT < 26 ||
            notificationManagerCompat.getNotificationChannel(CHANNEL_ID) != null
        ) {
            return
        }

        val channel =
            NotificationChannel(
                CHANNEL_ID,
                getString(MediaSessionR.string.default_notification_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT
            )
        notificationManagerCompat.createNotificationChannel(channel)
    }
}
