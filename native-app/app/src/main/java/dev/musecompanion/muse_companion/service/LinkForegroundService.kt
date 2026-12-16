package dev.musecompanion.muse_companion.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import dev.musecompanion.muse_companion.MainActivity
import dev.musecompanion.muse_companion.MuseNativeApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * The keep-alive foreground service (port of the Flutter build's
 * flutter_foreground_task service): it does no work itself — it makes
 * the process a foreground-service process so Android's low-memory
 * killer reaps it last, while the notification mirrors link state
 * and offers a Stop button.
 */
class LinkForegroundService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var observing = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            MuseNativeApp.instanceOrNull()?.stopLink()
            stopSelf()
            return START_NOT_STICKY
        }
        val app = MuseNativeApp.instanceOrNull()
        if (app == null || !app.graphReady) {
            stopSelf()
            return START_NOT_STICKY
        }
        ensureChannel()
        val notification = buildNotification(textFor(app))
        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(
                    NOTIFICATION_ID,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
                )
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: SecurityException) {
            // Android 14+ refuses a connectedDevice FGS without a
            // granted nearby-device permission; the link still runs,
            // just without the keep-alive promotion.
            stopSelf()
            return START_NOT_STICKY
        }
        if (!observing) {
            observing = true
            scope.launch {
                combine(app.link.linkState, app.link.agentNameFlow) { state, name ->
                    state to name
                }.collect {
                    val manager = getSystemService(NotificationManager::class.java)
                    manager?.notify(NOTIFICATION_ID, buildNotification(textFor(app)))
                }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun textFor(app: MuseNativeApp): String {
        val name = app.link.agentName ?: "your Muse"
        return when (app.link.linkState.value) {
            LinkState.CONNECTED -> "Connected to $name"
            LinkState.CONNECTING -> "Connecting…"
            LinkState.WAITING -> app.link.statusDetail.value.ifEmpty { "Waiting to reconnect…" }
            LinkState.UNPAIRED -> "Not paired — open the app to pair"
            LinkState.STOPPED -> "Stopped"
        }
    }

    private fun ensureChannel() {
        val manager = getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID,
                    "Muse link",
                    NotificationManager.IMPORTANCE_LOW,
                ).apply {
                    description = "Keeps the Muse Companion link connected."
                }
            )
        }
    }

    private fun buildNotification(text: String): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, LinkForegroundService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("Muse Companion")
            .setContentText(text)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(
                Notification.Action.Builder(null, "Stop", stopIntent).build()
            )
            .build()
    }

    companion object {
        const val CHANNEL_ID = "muse_link"
        const val NOTIFICATION_ID = 0xC0FFEE
        const val ACTION_STOP = "dev.musecompanion.muse_companion.STOP_LINK"

        fun start(context: Context) {
            try {
                context.startForegroundService(
                    Intent(context, LinkForegroundService::class.java)
                )
            } catch (e: Exception) {
                // Background-start restrictions etc.: the link itself
                // still runs in-process; the next app open retries.
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, LinkForegroundService::class.java))
        }
    }
}
