package org.siloserver.silo.tv.dvr

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import org.koin.core.context.GlobalContext
import org.siloserver.silo.tv.startup.TvAutoLaunch
import org.siloserver.silo.tv.startup.TvLaunchTrigger

/** Explicit shell commands only. The manifest requires DUMP even in a debug build. */
class DvrTestReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val alarm = DvrAlarm(context)
        try {
            alarm.reconcile()
            when (intent.getStringExtra("command")) {
                "schedule" -> alarm.schedule(DvrWindow.create(
                    host = intent.getStringExtra("host").orEmpty(),
                    lead = intent.getIntExtra("lead", 300),
                    seconds = intent.getIntExtra("seconds", 300),
                    now = System.currentTimeMillis(),
                ))
                "cancel" -> alarm.cancel()
                "restore" -> alarm.restore()
                "status" -> Unit
                "wake-on", "wake-off" -> {
                    val wake = GlobalContext.get().get<TvAutoLaunch>()
                    check(wake.setEnabled(TvLaunchTrigger.Wake, intent.getStringExtra("command") == "wake-on"))
                }
                else -> error("Unknown DVR command")
            }
            setResult(0, alarm.status(), null)
        } catch (failure: RuntimeException) {
            setResult(1, "${failure.javaClass.simpleName} ${alarm.status()}", null)
        }
    }
}
