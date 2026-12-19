package org.siloserver.silo.tv.diagnostics

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import androidx.annotation.MainThread
import org.siloserver.silo.common.diagnostics.SiloLog
import org.siloserver.silo.common.diagnostics.SiloLogAttribute
import org.siloserver.silo.model.diagnostics.DiagnosticsLogCategory

/**
 * One short, main-thread-only timeline in the existing diagnostics buffer. Use uptime
 * throughout so an event queued while the UI was stalled has a meaningful age.
 * No title, content ID, key value, view or activity is retained.
 */
@MainThread
internal class TvPlaybackReturnTrace private constructor(private val exitMs: Long) {
    private var remainingInputs = 6
    private var remainingEvents = 40
    private var inputReachedDetail = false

    fun end() {
        if (active === this) active = null
    }

    fun mark(phase: String, outcome: String, reason: String = "") {
        val elapsed = SystemClock.uptimeMillis() - exitMs
        if (active !== this || elapsed > WINDOW_MS || remainingEvents == 0) return
        remainingEvents--
        SiloLog.i(
            DiagnosticsLogCategory.LIFECYCLE,
            "TvPlaybackReturn",
            "Return +${elapsed}ms $phase $outcome $reason".trimEnd(),
            buildMap {
                put("phase", SiloLogAttribute.Text(phase))
                put("duration_ms", SiloLogAttribute.Integer(elapsed))
                put("outcome", SiloLogAttribute.Text(outcome))
                if (reason.isNotEmpty()) put("reason", SiloLogAttribute.Text(reason))
            },
        )
    }

    // Only observe navigation presses. The player bridge can still own a press
    // during the exit transition, before the detail page sees any key event.
    fun beginInput(event: KeyEvent): Long? {
        if (remainingInputs == 0 || event.action != KeyEvent.ACTION_DOWN || event.repeatCount != 0) return null
        when (event.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> Unit
            else -> return null
        }
        remainingInputs--
        inputReachedDetail = false
        return SystemClock.uptimeMillis()
    }

    fun reachedDetail() {
        inputReachedDetail = true
    }

    fun finishInput(event: KeyEvent, startMs: Long, playerHandled: Boolean, handled: Boolean) {
        val queued = (startMs - event.eventTime).coerceAtLeast(0)
        val dispatch = SystemClock.uptimeMillis() - startMs
        val route = when {
            playerHandled -> "player"
            inputReachedDetail -> "detail"
            else -> "outside_detail"
        }
        mark("input", route, "queued_ms=$queued dispatch_ms=$dispatch handled=$handled")
    }

    // A delayed callback distinguishes a busy main thread from a responsive
    // page with no focused control. Healthy ticks produce no log traffic.
    private fun watchMainThread() {
        val handler = Handler(Looper.getMainLooper())
        var due = exitMs + CHECK_MS
        handler.postAtTime(object : Runnable {
            override fun run() {
                if (active !== this@TvPlaybackReturnTrace) return
                val now = SystemClock.uptimeMillis()
                if (now - due >= CHECK_MS) mark("main_thread", "late", "late_ms=${now - due}")
                if (now - exitMs >= WINDOW_MS) {
                    end()
                    return
                }
                due = minOf(now + CHECK_MS, exitMs + WINDOW_MS)
                handler.postAtTime(this, due)
            }
        }, due)
    }

    companion object {
        private const val WINDOW_MS = 12_000L
        private const val CHECK_MS = 250L
        private var active: TvPlaybackReturnTrace? = null
        val current: TvPlaybackReturnTrace?
            get() = active?.takeIf { SystemClock.uptimeMillis() - it.exitMs <= WINDOW_MS }

        fun begin(): TvPlaybackReturnTrace {
            val trace = TvPlaybackReturnTrace(SystemClock.uptimeMillis())
            active = trace
            trace.watchMainThread()
            trace.mark("player", "exit")
            return trace
        }
    }
}
