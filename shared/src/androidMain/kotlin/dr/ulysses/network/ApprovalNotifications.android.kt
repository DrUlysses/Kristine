package dr.ulysses.network

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import androidx.media3.ui.R as MediaUiR

/**
 * Tells about a device that asks for approval while the app isn't on the screen.
 */
object ApprovalNotifications {
    private const val NOTIFICATION_ID = 230
    private const val CHANNEL_ID = "kristine_approvals"

    /**
     * Whether the app is on the screen.
     */
    val isAppOpen = MutableStateFlow(false)

    /**
     * Called once per process.
     */
    fun watch(context: Context) {
        val scope = MainScope()
        scope.launch {
            // For this device's own server: the notification can be answered without the app's screen
            DeviceAccess.asApprover {
                awaitCancellation()
            }
        }
        scope.launch {
            val manager = context.getSystemService(NotificationManager::class.java)
            // Left behind when Android ended the app; nobody waits for them any more
            manager.activeNotifications.filter {
                it.id == NOTIFICATION_ID
            }.forEach {
                manager.cancel(
                    it.tag,
                    it.id
                )
            }
            notifyApprovals(isAppOpen) { request ->
                manager.createNotificationChannel(
                    NotificationChannel(
                        CHANNEL_ID,
                        "Devices that want to connect",
                        NotificationManager.IMPORTANCE_HIGH
                    )
                )
                manager.notify(
                    request.id,
                    NOTIFICATION_ID,
                    context.notification(request)
                )
                try {
                    awaitCancellation()
                } finally {
                    manager.cancel(
                        request.id,
                        NOTIFICATION_ID
                    )
                }
            }
        }
    }

    private fun Context.notification(request: ApprovalRequest) = NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(MediaUiR.drawable.exo_notification_small_icon)
        .setContentTitle("${request.name} wants to connect")
        .setContentText("Tap the number it shows, or open Kristine to refuse. Its address is ${request.address}.")
        .setStyle(NotificationCompat.BigTextStyle())
        .setPriority(NotificationCompat.PRIORITY_HIGH)
        // Only for one left behind when Android ended the app and nobody opens it; otherwise it goes with the request
        .setTimeoutAfter(DeviceAccess.CODE_TIME.inWholeMilliseconds)
        .setContentIntent(
            PendingIntent.getActivity(
                this,
                0,
                packageManager.getLaunchIntentForPackage(packageName),
                PendingIntent.FLAG_IMMUTABLE
            )
        ).apply {
            // Below Android 12 a button also works on the locked screen, where a guest could approve their own device
            if (Build.VERSION.SDK_INT >= 31) {
                request.numbers.forEach {
                    addAction(
                        answerAction(
                            requestId = request.id,
                            number = it
                        )
                    )
                }
            }
        }.build()

    private fun Context.answerAction(
        requestId: String,
        number: Int,
    ) = NotificationCompat.Action.Builder(
        null,
        number.toString(),
        PendingIntent.getBroadcast(
            this,
            0,
            Intent(this, ApprovalReceiver::class.java)
                // Extras alone don't make a different PendingIntent
                .setAction("$requestId $number")
                .putExtra(ApprovalReceiver.REQUEST_ID, requestId)
                .putExtra(ApprovalReceiver.NUMBER, number),
            PendingIntent.FLAG_IMMUTABLE
        )
    ).setAuthenticationRequired(true).build()
}

/**
 * Gets the number tapped in the notification.
 */
class ApprovalReceiver : BroadcastReceiver() {
    override fun onReceive(
        context: Context,
        intent: Intent,
    ) {
        NetworkManager.answerApproval(
            requestId = intent.getStringExtra(REQUEST_ID) ?: return,
            number = intent.getIntExtra(NUMBER, 0)
        )
    }

    companion object {
        const val REQUEST_ID = "requestId"
        const val NUMBER = "number"
    }
}
