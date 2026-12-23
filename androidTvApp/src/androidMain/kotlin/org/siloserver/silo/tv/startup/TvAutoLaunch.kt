package org.siloserver.silo.tv.startup

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.annotation.MainThread
import androidx.core.content.edit
import androidx.core.net.toUri
import java.util.UUID
import org.siloserver.silo.tv.MainTvActivity

internal enum class TvLaunchTrigger { Boot, Wake }

internal enum class LaunchStatus { Off, On, AccessLost, Unconfirmed }

/** Device-local opt-ins. Only a trigger in this process can issue a launch ticket.
 * The exported activity never takes a profile, channel or destination from an intent. */
@MainThread
internal class TvAutoLaunch(
    private val context: Context,
    private val now: () -> Long = SystemClock::elapsedRealtime,
) {
    private val prefs = context.getSharedPreferences("tv_auto_launch", Context.MODE_PRIVATE)
    private val action = context.packageName + ".AUTO_LAUNCH"
    private class Ticket(val trigger: TvLaunchTrigger, val id: String, val issued: Long)
    private var outstanding: Ticket? = null

    // Android 10 introduced the background activity launch restriction. This
    // grant is for opening the activity only. It does not start a service.
    fun hasAccess() = Build.VERSION.SDK_INT < Build.VERSION_CODES.Q || Settings.canDrawOverlays(context)

    fun permissionIntent() = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION).apply {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) data = "package:${context.packageName}".toUri()
    }

    fun status(trigger: TvLaunchTrigger): LaunchStatus {
        // Both switches share the Android grant. After a revocation, later
        // granting access for one must not silently reactivate the other.
        if (prefs.getBoolean(trigger.name, false) && !hasAccess()) {
            cancelTicket()
            prefs.edit {
                for (option in TvLaunchTrigger.entries) if (prefs.getBoolean(option.name, false)) {
                    remove(option.name)
                    remove("unconfirmed_${option.name}")
                    putBoolean("revoked_${option.name}", true)
                }
            }
        }
        return when {
            prefs.getBoolean("revoked_${trigger.name}", false) -> LaunchStatus.AccessLost
            !prefs.getBoolean(trigger.name, false) -> LaunchStatus.Off
            prefs.getBoolean("unconfirmed_${trigger.name}", false) -> LaunchStatus.Unconfirmed
            else -> LaunchStatus.On
        }
    }

    fun enabled(trigger: TvLaunchTrigger) = when (status(trigger)) {
        LaunchStatus.On, LaunchStatus.Unconfirmed -> true
        LaunchStatus.Off, LaunchStatus.AccessLost -> false
    }

    fun setEnabled(trigger: TvLaunchTrigger, enabled: Boolean): Boolean {
        if (enabled && !hasAccess()) return false
        if (outstanding?.trigger == trigger) outstanding = null
        prefs.edit {
            putBoolean(trigger.name, enabled)
            remove("revoked_${trigger.name}")
            remove("unconfirmed_${trigger.name}")
        }
        return true
    }

    /** A successful startActivity call isn't proof Android let the activity open.
     * Keep the attempt unconfirmed until the actual activity receives it. No retries. */
    fun request(trigger: TvLaunchTrigger) {
        if (!enabled(trigger)) return
        outstanding?.let { if (it.trigger == trigger && now() - it.issued in 0..TICKET_LIFETIME_MS) return }
        val ticket = Ticket(trigger, UUID.randomUUID().toString(), now())
        outstanding = ticket
        prefs.edit { putBoolean("unconfirmed_${trigger.name}", true) }
        val intent = Intent(context, MainTvActivity::class.java)
            .setAction(action)
            .putExtra("ticket", ticket.id)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            outstanding = null
        } catch (_: SecurityException) {
            outstanding = null
        }
    }

    fun cancelTicket() {
        outstanding = null
    }

    fun receive(intent: Intent): TvLaunchTrigger? {
        val ticket = outstanding ?: return null
        if (intent.action != action || intent.getStringExtra("ticket") != ticket.id) return null
        outstanding = null
        if (now() - ticket.issued !in 0..TICKET_LIFETIME_MS || !enabled(ticket.trigger)) return null
        prefs.edit { remove("unconfirmed_${ticket.trigger.name}") }
        return ticket.trigger
    }
}

private const val TICKET_LIFETIME_MS = 15_000L
