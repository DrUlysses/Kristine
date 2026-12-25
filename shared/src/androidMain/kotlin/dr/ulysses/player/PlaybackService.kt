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
        val exo: ExoPlayer = ExoPlayer.Builder(this).build().apply {
            val attributes = AudioAttributes.Builder()
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .setUsage(C.USAGE_MEDIA)
                .build()
            skipSilenceEnabled = false
            setHandleAudioBecomingNoisy(false)
            setAudioAttributes(attributes, true)
            addListener(object : MediaPlayer.Listener {
                override fun onPlayerError(error: PlaybackException) {
                    super.onPlayerError(error)
                    // A missing, broken or unsupported file is skipped, until none of the queue could be played
                    // The codes before the audio output's: reading, parsing, decoding, and getting stuck in a file
                    val isFile = error.errorCode < PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED
                    if (isFile && hasNextMediaItem() && ++failedInARow < mediaItemCount) {
                        playNextOnDevice()
                    } else {
                        failedInARow = 0
                    }
                }

                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    super.onIsPlayingChanged(isPlaying)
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
                    // The media id is the song path exactly as the app gave it
                    onCurrentPlayingChangedOnDevice(
                        mediaItem?.mediaId,
                        currentMediaItemIndex
                    )
                }
            })
        }

        // The app shuffles the queue itself; ExoPlayer only repeats as told
        exo.repeatMode = MediaPlayer.REPEAT_MODE_ALL
        PlayerObject.player = exo
        // Watches, headsets and the notification control a connected server through it
        mediaSession = MediaLibrarySession.Builder(this, ServerMirroringPlayer(exo), callback).build()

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
        PlayerObject.player = null
        Player.onStateChanged = {}
        mediaSession?.run {
            release()
            player.release()
        }
        callback.release()
        clearListener()
        super.onDestroy()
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
