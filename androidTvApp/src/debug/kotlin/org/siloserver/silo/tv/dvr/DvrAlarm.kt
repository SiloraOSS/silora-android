package org.siloserver.silo.tv.dvr

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat
import java.util.UUID

internal const val DVR_TAG = "SiloraDvr"
private const val PREPARE_MS = 15_000L

/** One explicit, bounded test window. No provider URL, authentication or playlist data. */
internal data class DvrWindow(
    val id: String,
    val host: String,
    val start: Long,
    val end: Long,
) {
    val alarmTime get() = start - PREPARE_MS

    companion object {
        fun create(host: String, lead: Int, seconds: Int, now: Long): DvrWindow {
            val ip = host.split('.').map { it.toIntOrNull() }
            require(ip.size == 4 && ip.all { it != null && it in 0..255 } && ip.joinToString(".") == host)
            require(ip[0] == 10 || (ip[0] == 172 && ip[1] in 16..31) || (ip[0] == 192 && ip[1] == 168))
            require(lead in 20..86400 && seconds in 5..900)
            val start = now + lead * 1000L
            return DvrWindow(UUID.randomUUID().toString(), host, start, start + seconds * 1000L)
        }
    }
}

/** Receiver and service callbacks serialize all timer transitions on the main thread.
 * Commit before handing work to Android so a cold alarm needs no live application state. */
internal class DvrAlarm(private val context: Context) {
    private val alarms = checkNotNull(context.getSystemService(AlarmManager::class.java))
    private val prefs = context.getSharedPreferences("dvr_probe", Context.MODE_PRIVATE)
    private val state get() = prefs.getString("state", "idle")
    private val allowed get() = Build.VERSION.SDK_INT < 31 || alarms.canScheduleExactAlarms()

    private fun window(): DvrWindow? {
        val id = prefs.getString("id", null) ?: return null
        return DvrWindow(id, checkNotNull(prefs.getString("host", null)),
            prefs.getLong("start", 0), prefs.getLong("end", 0))
    }

    fun status(): String {
        val power = checkNotNull(context.getSystemService(PowerManager::class.java))
        val standby = if (Build.VERSION.SDK_INT >= 33) power.isLowPowerStandbyEnabled else null
        val timer = window()
        return "state=$state exact=$allowed interactive=${power.isInteractive} lowPowerStandby=$standby " +
            "id=${timer?.id} start=${timer?.start} end=${timer?.end}"
    }

    private fun pending(timer: DvrWindow) = PendingIntent.getBroadcast(
        context, 0, Intent(context, DvrAlarmReceiver::class.java).setAction(timer.id),
        PendingIntent.FLAG_IMMUTABLE,
    )

    fun schedule(timer: DvrWindow) {
        check(state !in listOf("pending", "blocked", "recording")) { "busy" }
        check(prefs.edit().clear().putString("id", timer.id).putString("host", timer.host)
            .putLong("start", timer.start).putLong("end", timer.end)
            .putString("state", "pending").commit())
        restore()
    }

    fun cancel() {
        if (state != "pending" && state != "blocked") return
        val timer = window() ?: return
        transition("cancelled")
        alarms.cancel(pending(timer))
    }

    // Called only from external commands or system recovery, never during
    // delivery to a cold service. Leave any incomplete test file intact.
    fun reconcile() {
        if (state == "recording" && !DvrRecordingService.inProgress) transition("interrupted")
    }

    fun restore() {
        reconcile()
        if (state != "pending" && state != "blocked") return
        val timer = window() ?: return
        if (System.currentTimeMillis() >= timer.end) {
            alarms.cancel(pending(timer))
            return transition("missed")
        }
        if (!allowed) return transition("blocked")
        try {
            alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, timer.alarmTime, pending(timer))
            transition("pending")
        } catch (_: SecurityException) {
            transition("blocked")
        }
    }

    fun dispatch(id: String?) {
        val timer = window() ?: return
        if (timer.id != id || state != "pending") return
        val now = System.currentTimeMillis()
        if (now < timer.alarmTime) return restore()
        if (now >= timer.end) return transition("missed")
        if (!allowed) return transition("blocked")
        transition("recording")
        try {
            DvrRecordingService.handoff(context)
            val service = Intent(context, DvrRecordingService::class.java).setAction(timer.id)
            checkNotNull(ContextCompat.startForegroundService(context, service))
        } catch (failure: RuntimeException) {
            DvrRecordingService.releaseHandoff()
            transition("start-failed-${failure.javaClass.simpleName}")
        }
    }

    fun claimed(id: String?) = window()?.takeIf { it.id == id && state == "recording" }

    fun finish(id: String?, result: String) {
        if (claimed(id) != null) transition(result)
    }

    private fun transition(next: String) {
        check(prefs.edit().putString("state", next).commit())
        Log.i(DVR_TAG, status())
    }
}

class DvrAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val alarm = DvrAlarm(context)
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_TIME_CHANGED, Intent.ACTION_MY_PACKAGE_REPLACED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> alarm.restore()
            else -> alarm.dispatch(intent.action)
        }
    }
}
