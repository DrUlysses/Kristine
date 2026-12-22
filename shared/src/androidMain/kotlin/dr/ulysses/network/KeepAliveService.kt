package dr.ulysses.network

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import dr.ulysses.Logger
import dr.ulysses.entities.BackgroundTasks
import dr.ulysses.entities.RunningTask
import dr.ulysses.entities.SettingKey
import dr.ulysses.entities.SettingsRepository
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.seconds
import androidx.media3.ui.R as MediaUiR

/**
 * Keeps the app running while it is connected to a server, a task runs or the user wants it to (Settings): Android
 * freezes an app in the background otherwise, which ends its connections. Its notification tells what for.
 */
class KeepAliveService : Service() {
    private val scope = MainScope()

    override fun onBind(intent: Intent?) = null

    override fun onCreate() {
        super.onCreate()
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "Connection and tasks",
                    NotificationManager.IMPORTANCE_LOW
                )
            )
        }
        scope.launch {
            reasons().collect { reason ->
                if (reason == null) {
                    stopSelf()
                } else {
                    manager.notify(
                        NOTIFICATION_ID,
                        notification(
                            text = reason.first,
                            percent = reason.second
                        )
                    )
                }
            }
        }
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        // Each start asks for the foreground again, within a few seconds
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            notification(current ?: "Kristine"),
            if (Build.VERSION.SDK_INT >= 29) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
            } else {
                0
            }
        )
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun notification(
        text: String,
        percent: Int? = null,
    ) = NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(MediaUiR.drawable.exo_notification_small_icon)
        .setContentTitle("Kristine")
        .setContentText(text)
        // The whole line when it doesn't fit, e.g. a download's song, percent and speed
        .setStyle(NotificationCompat.BigTextStyle().bigText(text))
        .apply {
            if (percent != null) {
                setProgress(
                    100,
                    percent,
                    false
                )
            }
        }.setOngoing(true)
        .setSilent(true)
        .setContentIntent(
            PendingIntent.getActivity(
                this,
                0,
                packageManager.getLaunchIntentForPackage(packageName),
                PendingIntent.FLAG_IMMUTABLE
            )
        ).build()

    companion object {
        private const val NOTIFICATION_ID = 229
        private const val CHANNEL_ID = "kristine_keep_alive"

        // The last reason, for the notification the service starts with
        @Volatile
        private var current: String? = null

        /**
         * What keeps the app running, like "Connected to 192.168.8.101 · Sync: Downloading 3 of 20", with the
         * percent of a task that tells it; null for nothing.
         */
        @OptIn(FlowPreview::class)
        private fun reasons(): Flow<Pair<String, Int?>?> = combine(
            NetworkManager.currentServer,
            BackgroundTasks.running,
            SettingsRepository.observe(SettingKey.KeepRunning)
        ) { server, tasks, keepRunning ->
            val text = (listOfNotNull(server?.let {
                "Connected to ${it.first}"
            }) + tasks.map {
                it.text
            }).joinToString(" · ").ifEmpty {
                if (keepRunning.toBoolean()) {
                    "Running in the background"
                } else {
                    ""
                }
            }
            current = text.ifEmpty {
                null
            }
            text.takeIf {
                it.isNotEmpty()
            }?.let {
                it to tasks.firstNotNullOfOrNull(RunningTask::percent)
            }
        }.distinctUntilChanged()
            // Android drops a notification's updates beyond a few per second; a download reports many
            .sample(1.seconds)

        /**
         * Starts the service each time a reason comes up; it ends itself when none is left. Called once per process.
         */
        fun watch(context: Context) {
            MainScope().launch {
                reasons().map {
                    it != null
                }.distinctUntilChanged().filter {
                    it
                }.collect {
                    start(context)
                }
            }
        }

        /**
         * Starts the service if there is a reason. Android refuses that in the background, so opening the app calls it
         * again.
         */
        fun start(context: Context) {
            if (current == null) {
                return
            }
            runCatching {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, KeepAliveService::class.java)
                )
            }.onFailure {
                Logger.w(it) {
                    "Couldn't keep the app running in the background"
                }
            }
        }
    }
}
