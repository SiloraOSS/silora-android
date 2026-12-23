package org.siloserver.silo.tv.startup

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Process
import android.provider.Settings
import org.koin.core.context.GlobalContext

/** This receiver never touches the network, profiles or players. */
class TvBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        GlobalContext.get().get<TvAutoLaunch>().onBootCompleted()
    }
}

internal fun Context.setBootReceiverEnabled(enabled: Boolean): Boolean {
    val state = if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        else PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
    return try {
        packageManager.setComponentEnabledSetting(
            ComponentName(this, TvBootReceiver::class.java), state, PackageManager.DONT_KILL_APP,
        )
        true
    } catch (_: SecurityException) {
        false
    } catch (_: IllegalArgumentException) {
        false
    }
}

internal fun Context.bootCount(): Int? = try {
    Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, -1).takeIf { it >= 0 }
} catch (_: SecurityException) {
    null
}

// Android 15+ can also send BOOT_COMPLETED when an app leaves the stopped
// state. This matters if it was stopped across an actual device reboot.
internal fun Context.startedAfterForceStop(): Boolean {
    if (Build.VERSION.SDK_INT < 35) return false
    return try {
        getSystemService(ActivityManager::class.java)?.getHistoricalProcessStartReasons(1)
            ?.firstOrNull { it.pid == Process.myPid() }?.wasForceStopped() == true
    } catch (_: SecurityException) {
        // The boot counter and age checks still apply on restricted devices.
        false
    }
}
