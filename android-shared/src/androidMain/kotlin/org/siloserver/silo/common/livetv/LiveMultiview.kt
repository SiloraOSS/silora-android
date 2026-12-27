package org.siloserver.silo.common.livetv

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

enum class MultiviewProblem {
    NotReady, OtherPlaylist, Duplicate, Busy, UnknownLimit, SingleConnection, Full, Account, Resources, Playback, SavingLimit,
    ListingChanged,
}

// Counts may lag or include our streams. Always reserve at least the local
// usage on this subscription, even if the provider reports zero.
internal fun XtreamConnections.blocked(
    verified: Int?,
    local: Int = 1,
    knownLimit: Int? = null,
): MultiviewProblem? {
    val maximum = minOf(limit ?: Int.MAX_VALUE, verified ?: Int.MAX_VALUE, knownLimit ?: Int.MAX_VALUE)
    return when {
        maximum < 2 && local > 0 -> MultiviewProblem.SingleConnection
        maxOf(local, active ?: 0) >= maximum -> MultiviewProblem.Full
        (limit == null || active == null) && verified == null &&
            (local > 0 || (active ?: 0) > 0) -> MultiviewProblem.UnknownLimit
        else -> null
    }
}

// Check fresh counts for each extra stream, including those reopened on Back.
suspend fun XtreamProvider.multiviewConnections(verified: Int?) =
    connections(verified, timeoutMillis = 20_000L)

class MultiviewAccount(
    val subscription: String,
    val verified: Int?,
    val limit: Int?,
    val check: suspend () -> XtreamConnections,
)

/** One owner for the primary and up to three secondary players on the application thread. */
class LiveMultiview<T : AutoCloseable>(
    // The guide can outlive the full-screen player when preview is off.
    private val releaseScope: CoroutineScope? = null,
) {
    private class Primary<T>(
        val key: ChannelKey,
        val scope: CoroutineScope,
        val ready: () -> Boolean,
        val resolve: (String) -> MultiviewAccount?,
        val capacity: () -> Int,
        val open: (LiveChannel, (MultiviewProblem) -> Unit) -> T?,
    )

    class Slot<T> internal constructor(val channel: LiveChannel, val fromSports: Boolean) {
        internal var check: Job? = null
        // Reuse this admission's fresh provider response when an app has additional local
        // users of the subscription. It is valid only inside the synchronous open callback.
        var admission: XtreamConnections? = null
            internal set
        var tile by mutableStateOf<T?>(null)
            internal set
    }

    private var primary: Primary<T>? = null
    private var draining: Job? = null
    private var promoting: ChannelKey? = null
    // Transfer display policy together with the selected tile, never with a saved channel.
    var promotingSport: ChannelKey? = null
        private set
    var slots by mutableStateOf<List<Slot<T>>>(emptyList())
        private set
    val reserved get() = slots.firstOrNull()?.channel?.key
    val extra get() = slots.firstOrNull()?.tile
    var problem by mutableStateOf<MultiviewProblem?>(null)
        private set

    fun begin(
        key: ChannelKey,
        scope: CoroutineScope,
        ready: () -> Boolean,
        source: (String) -> MultiviewAccount?,
        capacity: () -> Int = { 2 },
        open: (LiveChannel, (MultiviewProblem) -> Unit) -> T?,
    ) {
        if (promoting != key) close()
        promoting = null
        promotingSport = null
        primary = Primary(key, scope, ready, source, capacity, open)
    }

    fun clearProblem() { problem = null }
    fun saveFailed() { problem = MultiviewProblem.SavingLimit }

    fun roomForMore(): Boolean = (primary?.capacity?.invoke() ?: 1).coerceAtMost(4) > slots.size + 1

    // Transfer only the chosen tile. When changing or removing the primary,
    // keep the other players and their original callbacks through the handoff.
    fun takeExtra(key: ChannelKey? = reserved, keepOthers: Boolean = false): T? {
        val slot = slots.find { it.channel.key == key } ?: return null
        val tile = slot.tile ?: return null
        slots = slots - slot
        if (!keepOthers) remove()
        problem = null
        promoting = key
        promotingSport = key.takeIf { slot.fromSports }
        return tile
    }

    fun add(
        channel: LiveChannel,
        afterPromotion: Boolean = false,
        replaceKey: ChannelKey? = null,
        fromSports: Boolean = false,
        beforeReplace: (() -> Unit)? = null,
        stillCurrent: (() -> Boolean)? = null,
    ) {
        val owner = primary
        if (owner == null || promoting != null || (!afterPromotion && !owner.ready())) {
            problem = MultiviewProblem.NotReady
            return
        }
        val account = owner.resolve(channel.playlist)
        val old = slots.find { it.channel.key == replaceKey }
        fun sameStream(key: ChannelKey): Boolean = channel.id == key.id &&
            owner.resolve(key.playlist)?.subscription == account?.subscription
        problem = when {
            channel.playlist.isEmpty() || account == null -> MultiviewProblem.OtherPlaylist
            sameStream(owner.key) || slots.any { sameStream(it.channel.key) } -> MultiviewProblem.Duplicate
            replaceKey != null && old == null -> MultiviewProblem.NotReady
            slots.any { it !== old && it.tile == null } -> MultiviewProblem.Busy
            old == null && !roomForMore() ->
                if (slots.isEmpty()) MultiviewProblem.Resources else MultiviewProblem.Busy
            else -> null
        }
        if (account == null || problem != null) return

        // Close the old transport first. Only one addition can be pending.
        if (old != null) {
            // Only an accepted replacement may move sound off the outgoing
            // tile. A rejected request keeps its picture and sound intact.
            beforeReplace?.invoke()
            release(old)
        }
        val request = Slot<T>(channel, fromSports)
        slots = slots + request
        fun fail(reason: MultiviewProblem) {
            if (request !in slots) return
            release(request)
            problem = reason
        }
        request.check = owner.scope.launch {
            try {
                awaitRelease()
                if (afterPromotion) withTimeoutOrNull(5_000L) {
                    while (!owner.ready()) delay(100L)
                }
                if (!owner.ready()) return@launch fail(MultiviewProblem.NotReady)
                val counts = account.check()
                // A different tile can fail while the account request is in flight.
                // Its fresh release window must finish before we use this reservation.
                awaitRelease()
                ensureActive()
                if (request !in slots) return@launch
                val current = owner.resolve(channel.playlist)
                if (current == null || current.subscription != account.subscription) {
                    return@launch fail(MultiviewProblem.OtherPlaylist)
                }
                fun same(key: ChannelKey) = owner.resolve(key.playlist)?.subscription == current.subscription
                val local = (if (same(owner.key)) 1 else 0) + slots.count { it !== request && same(it.channel.key) }
                val refusal = counts.blocked(current.verified, local, current.limit)
                when {
                    !owner.ready() -> fail(MultiviewProblem.NotReady)
                    refusal != null -> fail(refusal)
                    slots.size + 1 > owner.capacity().coerceAtMost(4) -> fail(MultiviewProblem.Resources)
                    // A provider may reuse an event slot during release or the account check.
                    stillCurrent?.invoke() == false -> fail(MultiviewProblem.ListingChanged)
                    else -> {
                        request.admission = counts
                        val tile = try { owner.open(channel, ::fail) } finally { request.admission = null }
                        if (request !in slots) tile?.close()
                        else if (tile == null) fail(MultiviewProblem.Resources)
                        else {
                            problem = null
                            request.tile = tile
                        }
                    }
                }
            } catch (_: ProviderFailure) {
                fail(MultiviewProblem.Account)
            } finally {
                if (request.tile == null) slots = slots - request
                request.check = null
            }
        }
    }

    private fun release(slot: Slot<T>) {
        slots = slots - slot
        slot.check?.cancel()
        slot.tile?.let {
            it.close()
            waitForRelease()
        }
    }

    fun removeOne(key: ChannelKey) {
        slots.find { it.channel.key == key }?.let(::release)
    }

    fun remove(reason: MultiviewProblem? = null) {
        slots.forEach(::release)
        problem = reason
    }

    // A retune can dispose multiple players in the same frame. Keep the release
    // wait across that change, including a primary retry, but never delay
    // ordinary one-channel playback. The host cancels a superseded open.
    fun startPrimary(scope: CoroutineScope, start: () -> Unit): Job? {
        val wait = draining
        if (wait == null || wait.isCompleted) {
            start()
            return null
        }
        return scope.launch {
            awaitRelease()
            start()
        }
    }

    private suspend fun awaitRelease() {
        while (true) {
            val wait = draining ?: return
            wait.join()
            if (draining === wait) return
        }
    }

    private fun waitForRelease() {
        draining = (releaseScope ?: primary?.scope)?.launch { delay(RELEASE_WAIT_MS) }
    }

    fun releasePrimary() {
        if (promoting == null) remove()
        else waitForRelease()
        primary = null
    }

    fun close() {
        remove()
        if (promoting != null) waitForRelease()
        promoting = null
        promotingSport = null
        primary = null
    }
}
