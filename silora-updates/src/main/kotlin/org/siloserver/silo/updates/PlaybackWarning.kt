package org.siloserver.silo.updates

import android.content.res.Resources
import android.os.SystemClock
import androidx.annotation.StringRes
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable

data class PlaybackWarning(
    val id: Long,
    val secondsRemaining: Int,
    val deferralsRemaining: Int?,
)

fun Resources.playbackLimitLabel(hours: Int): String =
    if (hours == 0) getString(R.string.updates_limit_disabled)
    else getQuantityString(R.plurals.updates_limit_hours, hours, hours)

fun Resources.deferralLimitLabel(limit: Int): String =
    if (limit == 0) getString(R.string.updates_limit_unlimited) else limit.toString()

fun Resources.playbackDeferralStatus(state: UpdateState, @StringRes waiting: Int): String {
    val limit = state.settings.maxPlaybackDeferrals
    if (limit == 0 || state.playbackDeferrals == 0) return getString(waiting)
    return getString(R.string.updates_playback_deferred, state.playbackDeferrals.coerceAtMost(limit), limit)
}

fun Resources.playbackWarningMessage(warning: PlaybackWarning): String {
    val seconds = warning.secondsRemaining
    val message = getQuantityString(R.plurals.updates_warning_message, seconds, seconds)
    val remaining = warning.deferralsRemaining ?: return message
    val detail = if (remaining == 0) getString(R.string.updates_warning_final)
        else getQuantityString(R.plurals.updates_deferrals_remaining, remaining, remaining)
    return "$message\n\n$detail"
}

internal enum class WarningChoice { INSTALL, DEFER, INTERRUPTED }

/** The scheduled worker owns the deadline. Recomposition cannot restart it or answer an old warning. */
internal class PlaybackWarningController(
    private val publish: (PlaybackWarning?) -> Unit,
    private val nowMillis: () -> Long = SystemClock::elapsedRealtime,
) {
    private class Pending(val warning: PlaybackWarning, val deadline: Long) {
        val response = CompletableDeferred<WarningChoice>()
    }

    private val hosts = mutableSetOf<Any>()
    private var sequence = 0L
    private var pending: Pending? = null

    @Synchronized
    fun attach(): Closeable {
        val host = Any()
        hosts.add(host)
        return Closeable {
            synchronized(this) {
                if (hosts.remove(host) && hosts.isEmpty()) pending?.response?.complete(WarningChoice.INTERRUPTED)
            }
        }
    }

    @Synchronized
    fun respond(id: Long, defer: Boolean) {
        val active = pending ?: return
        if (id != active.warning.id || nowMillis() >= active.deadline) return
        if (defer && active.warning.deferralsRemaining == 0) return
        active.response.complete(if (defer) WarningChoice.DEFER else WarningChoice.INSTALL)
    }

    suspend fun await(remaining: Int?, stillEligible: suspend () -> Boolean): WarningChoice {
        val active = synchronized(this) {
            if (hosts.isEmpty()) return WarningChoice.INTERRUPTED
            check(pending == null)
            Pending(PlaybackWarning(++sequence, 60, remaining), nowMillis() + 60_000).also { pending = it }
        }
        try {
            while (!active.response.isCompleted) {
                if (!stillEligible()) {
                    active.response.complete(WarningChoice.INTERRUPTED)
                    break
                }
                val millis = active.deadline - nowMillis()
                if (millis <= 0) {
                    active.response.complete(WarningChoice.INSTALL)
                    break
                }
                val seconds = ((millis + 999) / 1000).toInt()
                publish(active.warning.copy(secondsRemaining = seconds))
                val untilTick = millis - (seconds - 1) * 1000L
                withTimeoutOrNull(untilTick) { active.response.await() }?.let { return it }
            }
            return active.response.await()
        } finally {
            synchronized(this) { pending = null }
            publish(null)
        }
    }
}
