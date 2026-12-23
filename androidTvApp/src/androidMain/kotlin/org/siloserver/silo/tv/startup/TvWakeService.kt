package org.siloserver.silo.tv.startup

import android.app.AppOpsManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import org.koin.core.context.GlobalContext
import org.siloserver.silo.tv.R

/** A start request can be rejected before the service is created, including at boot. */
internal fun Context.startWakeListener(): Boolean = try {
    val intent = Intent(this, TvWakeService::class.java)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) startForegroundService(intent) != null
    else startService(intent) != null
} catch (_: RuntimeException) {
    false
}

internal fun Context.stopWakeListener() {
    stopService(Intent(this, TvWakeService::class.java))
}

/** Keep only a runtime receiver alive. Starting this service is never a power transition. */
class TvWakeService : Service() {
    private val automation by lazy { GlobalContext.get().get<TvAutoLaunch>() }
    private var registered = false
    private var appOps: AppOpsManager? = null
    private val accessListener = AppOpsManager.OnOpChangedListener { _, _ ->
        ContextCompat.getMainExecutor(this).execute {
            if (registered && !automation.enabled(TvLaunchTrigger.Wake)) stopSelf()
        }
    }
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val interactive = when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> false
                Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> true
                else -> return
            }
            automation.onPowerChanged(interactive)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!registered) {
            try {
                val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0
                ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(), type)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    appOps = checkNotNull(getSystemService(AppOpsManager::class.java)).also {
                        it.startWatchingMode(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, packageName, accessListener)
                    }
                }
                val filter = IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
                    addAction(Intent.ACTION_SCREEN_ON)
                    addAction(Intent.ACTION_USER_PRESENT)
                }
                // All three actions are protected. System UI can send USER_PRESENT from a different UID.
                ContextCompat.registerReceiver(this, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
                registered = true
            } catch (_: RuntimeException) {
                automation.onWakeListenerFailed()
                stopSelf()
                return START_NOT_STICKY
            }
        }
        // Close the gap between the start request and installing the access watcher.
        if (automation.enabled(TvLaunchTrigger.Wake)) automation.onWakeListenerReady() else stopSelf()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (registered) unregisterReceiver(receiver)
        registered = false
        appOps?.stopWatchingMode(accessListener)
        stopForeground(STOP_FOREGROUND_REMOVE)
        automation.onWakeListenerStopped()
        super.onDestroy()
    }

    private fun notification(): Notification {
        val title = getString(R.string.tv_launch_wake)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(CHANNEL_ID, title, NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
            }
            checkNotNull(getSystemService(NotificationManager::class.java)).createNotificationChannel(channel)
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.silo_mark)
            .setContentTitle(title)
            .setContentText(getString(R.string.tv_wake_notification_text))
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setOngoing(true)
            .setShowWhen(false)
            .setSilent(true)
            .build()
    }
}

private const val CHANNEL_ID = "tv_auto_launch_wake"
private const val NOTIFICATION_ID = 7401
