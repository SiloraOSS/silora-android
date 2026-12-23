package org.siloserver.silo.tv.startup

import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel

/** One pending entry through sign-in and profile selection. A configuration
 * change retains the in-flight request. Restoring a task never invents one. */
internal class TvStartup : ViewModel() {
    class Request(val trigger: TvLaunchTrigger?)

    var pending by mutableStateOf<Request?>(null)
        private set

    fun receive(intent: Intent?, cold: Boolean, automation: TvAutoLaunch) {
        when {
            intent?.data != null || (intent != null && intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) -> {
                cancel()
                automation.cancelTicket()
            }
            intent?.action == Intent.ACTION_MAIN || intent?.action == null -> {
                automation.cancelTicket()
                if (pending?.trigger == TvLaunchTrigger.Wake) cancel()
                if (cold) pending = Request(null)
            }
            else -> automation.receive(intent)?.let { pending = Request(it) }
        }
    }

    fun onWake() {
        pending = Request(TvLaunchTrigger.Wake)
    }

    fun cancel() {
        pending = null
    }

    fun consume(request: Request, automation: TvAutoLaunch): Boolean {
        if (pending !== request) return false
        pending = null
        return request.trigger == null || automation.enabled(request.trigger)
    }
}
