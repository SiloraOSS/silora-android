package org.siloserver.silo.tv.ui.screens.livetv

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private const val RELEASE_WAIT_MS = 2_500L

internal enum class MultiviewProblem {
    NotReady, OtherPlaylist, Duplicate, Busy, UnknownLimit, SingleConnection, Full, Account, Resources, Playback, SavingLimit,
}

// Only the original channel and one extra from its subscription are eligible.
// A panel can already include our stream or still report zero just after tuning.
// A verified value can fill missing data, never raise a known provider limit.
internal fun XtreamConnections.blocked(verified: Int?): MultiviewProblem? {
    val maximum = minOf(limit ?: Int.MAX_VALUE, verified ?: Int.MAX_VALUE)
    return when {
        maximum < 2 -> MultiviewProblem.SingleConnection
        (limit == null || active == null) && verified == null -> MultiviewProblem.UnknownLimit
        maxOf(1, active ?: 0) >= maximum -> MultiviewProblem.Full
        else -> null
    }
}

/**
 * One owner per live player on the application thread. Preview, full screen and
 * retries share the primary slot. The second slot is reserved synchronously,
 * including the account check, prepare, buffering and muted playback.
 */
internal class LiveMultiview<T : AutoCloseable>(
    // The guide can outlive the full-screen player when preview is off.
    private val releaseScope: CoroutineScope? = null,
) {
    private class Primary<T>(
        val key: ChannelKey,
        val scope: CoroutineScope,
        var verified: Int?,
        val ready: () -> Boolean,
        val account: suspend () -> XtreamConnections,
        val open: (LiveChannel, (MultiviewProblem) -> Unit) -> T?,
    )

    private class Slot(val key: ChannelKey) {
        var check: Job? = null
    }

    private var primary: Primary<T>? = null
    private var draining: Job? = null
    private var transferring = false
    private var slot by mutableStateOf<Slot?>(null)
    val reserved get() = slot?.key
    var extra by mutableStateOf<T?>(null)
        private set
    var problem by mutableStateOf<MultiviewProblem?>(null)
        private set

    fun begin(
        key: ChannelKey,
        scope: CoroutineScope,
        verified: Int?,
        ready: () -> Boolean,
        account: suspend () -> XtreamConnections,
        open: (LiveChannel, (MultiviewProblem) -> Unit) -> T?,
    ) {
        close()
        primary = Primary(key, scope, verified, ready, account, open)
    }

    fun setVerifiedLimit(limit: Int?) {
        primary?.verified = limit
    }

    fun clearProblem() { problem = null }

    // Transfer ownership to the new full-screen tune. The old primary is
    // released on the next composition, so hold its slot through the handoff.
    fun takeExtra(): T? {
        val tile = extra ?: return null
        extra = null
        slot = null
        problem = null
        transferring = true
        return tile
    }

    fun add(channel: LiveChannel, replace: Boolean = false, afterPromotion: Boolean = false) {
        val owner = primary
        problem = when {
            transferring || owner == null || (!afterPromotion && !owner.ready()) -> MultiviewProblem.NotReady
            channel.playlist.isEmpty() || channel.playlist != owner.key.playlist -> MultiviewProblem.OtherPlaylist
            channel.key == owner.key || channel.key == reserved -> MultiviewProblem.Duplicate
            slot != null && !replace -> MultiviewProblem.Busy
            else -> null
        }
        if (owner == null || problem != null) return

        // Close the old socket and decoder before asking for a fresh count.
        // Even a replacement must respect a provider that still reports full.
        remove()
        val request = Slot(channel.key)
        slot = request
        fun fail(reason: MultiviewProblem) {
            if (slot !== request) return
            remove(reason)
        }
        request.check = owner.scope.launch {
            try {
                // The SHIELD's loopback server still counted a cancelled
                // request for up to 1.72 s on repeated swaps. Wait before checking
                // active_cons, even for remove followed immediately by add.
                draining?.join()
                // Re-enabling audio on the surviving picture can briefly
                // put it back in BUFFERING. Never start a concurrent retry.
                if (afterPromotion) withTimeoutOrNull(5_000L) {
                    while (!owner.ready()) delay(100L)
                }
                if (!owner.ready()) return@launch fail(MultiviewProblem.NotReady)
                val counts = owner.account()
                ensureActive()
                if (slot !== request) return@launch
                val refusal = counts.blocked(owner.verified)
                when {
                    !owner.ready() -> fail(MultiviewProblem.NotReady)
                    refusal != null -> fail(refusal)
                    else -> {
                        val tile = owner.open(channel, ::fail)
                        if (slot !== request) tile?.close()
                        else if (tile == null) fail(MultiviewProblem.Resources)
                        else {
                            problem = null
                            extra = tile
                        }
                    }
                }
            } catch (_: ProviderFailure) {
                fail(MultiviewProblem.Account)
            } finally {
                if (slot === request && extra == null) slot = null
            }
        }
    }

    fun remove(reason: MultiviewProblem? = null) {
        val old = slot
        slot = null
        old?.check?.cancel()
        val tile = extra
        extra = null
        if (tile != null) {
            tile.close()
            waitForRelease()
        }
        problem = reason
    }

    // A retune can dispose both players in the same frame. Keep the release
    // wait across that change, including a primary retry, but never delay
    // ordinary one-channel playback. The host cancels a superseded open.
    fun startPrimary(scope: CoroutineScope, start: () -> Unit): Job? {
        val wait = draining
        if (wait == null || wait.isCompleted) {
            start()
            return null
        }
        return scope.launch {
            wait.join()
            start()
        }
    }

    private fun waitForRelease() {
        draining = (releaseScope ?: primary?.scope)?.launch { delay(RELEASE_WAIT_MS) }
    }

    fun close() {
        remove()
        // Start this interval when the old player has released its transport,
        // not when the viewer presses OK and the UI requests a handoff.
        if (transferring) waitForRelease()
        transferring = false
        primary = null
    }
}
