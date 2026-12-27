package org.siloserver.silo.tv.dvr

import android.os.SystemClock
import androidx.annotation.MainThread
import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.XtreamConnections
import org.siloserver.silo.common.livetv.XtreamProvider

/** A viewer can give up its own preview or tile. No operation targets an external session. */
internal class DvrViewing(
    val owner: DvrOwner?,
    val channel: ChannelKey,
    val provider: XtreamProvider,
    val cap: Int?,
    val kind: Kind,
    val live: Boolean = true,
    val pending: Boolean = false,
    val name: String? = null,
    // Only the recording profile may navigate to the local file.
    val release: (DvrTicket?) -> Unit,
) {
    enum class Kind { Preload, Preview, Tile, Primary }
}

internal data class DvrWarning(
    val owner: DvrOwner,
    val ticket: DvrTicket,
    val until: Long,
    val sequence: Long,
    val multiviewChannel: String?,
)
internal data class DvrAdmission(val willSwitch: Boolean, val blocked: Boolean)
internal enum class DvrDecision { Acquired, Full, Released, Warn, CheckHls, Declined }

private const val LATE_WARNING_SECONDS = 7L
private const val PROVIDER_SETTLE_SECONDS = 15L

private fun DvrOwner?.sameSession(other: DvrOwner?) =
    this != null && other != null && this == other && !supersededBy(other)

/** Player effects, tile admission and reservation changes all run on the application thread.
 * Provider requests happen outside this class. Re-count live owners after every suspension. */
internal class DvrConnections(private val clock: () -> Long = ::dvrNow) {
    private class Lease(
        val owner: DvrOwner,
        val ticket: DvrTicket,
        val source: DvrSource,
        val channel: DvrChannel,
        val acquired: Long,
        var aliases: Set<String>,
        var ceiling: Int,
        var limit: Int,
        var external: Int,
        val retired: AtomicBoolean,
    ) {
        // The recorder still owns its local slot during bounded network
        // backoff. Its closed socket cannot explain a provider connection.
        var retrying = false
        // Only outside usage inferred at admission needs protection from
        // racing reservations. A later high count may be a closing player.
        var reservedOutside = external
        fun matches(channel: ChannelKey, provider: XtreamProvider) =
            channel.playlist in aliases || source.provider.sharesSubscription(provider)
    }

    // A callback is rebuilt on each player snapshot. Identify a target by its
    // registration and role, so an answer never follows a retune or a new player.
    private data class Target(
        val token: Long, val owner: DvrOwner?, val channel: ChannelKey, val kind: DvrViewing.Kind, val live: Boolean,
        val pending: Boolean, val multiviewChannel: String?,
    ) {
        fun matches(other: Target) = this == other && (owner == null || owner.sameSession(other.owner))
    }
    private class Viewer(token: Long, val stream: DvrViewing, multiview: Boolean) {
        val target = Target(token, stream.owner, stream.channel, stream.kind, stream.live, stream.pending,
            stream.name?.takeIf { multiview && it.isNotBlank() })
        fun needsWarning(owner: DvrOwner) = !stream.pending && stream.kind != DvrViewing.Kind.Preload &&
            (stream.kind != DvrViewing.Kind.Preview || !stream.owner.sameSession(owner))
        fun canInterrupt(owner: DvrOwner) = stream.owner?.let { !it.supersededBy(owner) } ?: !needsWarning(owner)
        fun handoff(owner: DvrOwner, channel: DvrChannel) = stream.owner.sameSession(owner) &&
            stream.live && stream.kind != DvrViewing.Kind.Preload &&
            stream.channel.playlist == channel.playlist && stream.channel.id == channel.id
    }
    // Schedule metadata stays inside the arbiter. The UI resolves a title
    // from its own authorized library only after checking the target.
    private class Notice(val target: Target, val warning: DvrWarning, val airing: DvrAiring, var answered: Boolean = false)

    private val writers = mutableMapOf<String, Lease>()
    private val recentReleases = mutableMapOf<String, Long>()
    private val viewers = mutableMapOf<Long, () -> List<DvrViewing>>()
    private val notices = mutableMapOf<DvrTicket, Notice>()
    private val alert = MutableStateFlow<DvrWarning?>(null)
    val warning = alert.asStateFlow()
    private var sequence = 0L

    @MainThread
    fun track(streams: () -> List<DvrViewing>): Closeable {
        val token = ++sequence
        viewers[token] = streams
        return Closeable {
            viewers.remove(token)
            notices.filterValues { it.target.token == token }.keys.forEach(::clear)
        }
    }

    fun hasViewers() = viewers.values.any { it().isNotEmpty() }

    private fun viewing(matches: (DvrViewing) -> Boolean) = viewers.flatMap { (token, streams) ->
        // A surviving tile may be on a different subscription.
        val visible = streams()
        val multiview = visible.any { it.kind == DvrViewing.Kind.Tile && !it.pending }
        visible.filter(matches).map { Viewer(token, it, multiview) }
    }

    private fun attached(target: Target): Boolean {
        val streams = viewers[target.token]?.invoke() ?: return false
        val multiview = streams.any { it.kind == DvrViewing.Kind.Tile && !it.pending }
        return streams.any { Viewer(target.token, it, multiview).target.matches(target) }
    }

    @MainThread
    fun presentedTo(warning: DvrWarning, viewer: DvrOwner): Boolean {
        if (alert.value !== warning) return false
        val notice = notices[warning.ticket] ?: return false
        return notice.target.owner.sameSession(viewer) && notice.airing.end > clock() && attached(notice.target)
    }

    @MainThread
    fun canManage(warning: DvrWarning, viewer: DvrOwner) =
        warning.owner.sameSession(viewer) && presentedTo(warning, viewer)

    // An alias may be visible only in the lease's original profile or in the
    // current one. Compare both connected sets as well as the actual logins.
    private fun related(source: DvrSource) = writers.values.filter {
        it.aliases.any(source.aliases::contains) || source.provider.sharesSubscription(it.source.provider)
    }

    // Snapshot only the release flags, never expose a mutable lease to the IO thread.
    // An interrupted socket retains its place. Only a final release can shorten backoff.
    @MainThread
    fun watchRelease(source: DvrSource): (() -> Boolean)? {
        val held = related(source).map { it.retired }
        if (held.isEmpty()) return null
        return { held.any { it.get() } }
    }

    // A provider can still count the closing socket after the local lease
    // disappeared. This is a hint to recheck, never credit toward capacity.
    @MainThread
    fun justReleased(source: DvrSource): Boolean {
        val now = clock()
        return source.aliases.any { key -> recentReleases[key]?.let { now - it in 0..1 } == true }
    }

    private fun List<Lease>.includes(stream: DvrViewing) =
        any { it.matches(stream.channel, stream.provider) }

    private fun List<Viewer>.strictestLimit() = minOfOrNull {
        minOf(it.stream.cap ?: Int.MAX_VALUE, it.stream.provider.knownLimit ?: Int.MAX_VALUE)
    } ?: Int.MAX_VALUE

    fun hasWriter(channel: ChannelKey, provider: XtreamProvider) =
        writers.values.any { it.matches(channel, provider) }

    fun canTune(channel: ChannelKey, provider: XtreamProvider, limit: Int?, addingTile: Boolean = false,
        live: Boolean = true, counts: XtreamConnections? = null, owner: DvrOwner? = null): Boolean {
        val active = writers.values.filter { it.matches(channel, provider) }
        if (active.isEmpty()) return true
        // A different profile must keep its own provider reader when there
        // is room. It cannot play another profile's local recording.
        if (live && active.any { it.channel.playlist == channel.playlist && it.channel.id == channel.id &&
                (owner == null || it.owner.sameSession(owner)) }) return false
        val local = viewing { active.includes(it) }
        if (counts != null) usage(active.first().source, counts, clock(), active, local)
        val maximum = minOf(limit ?: Int.MAX_VALUE, provider.knownLimit ?: Int.MAX_VALUE,
            active.minOf { it.limit }, local.strictestLimit())
        // LiveMultiview reserves its new tile before invoking open(). Never
        // subtract a primary, preload or another viewer of the same channel.
        val pending = addingTile && local.any {
            it.stream.kind == DvrViewing.Kind.Tile && it.stream.pending && it.stream.channel == channel &&
                it.stream.owner.sameSession(owner)
        }
        val occupied = active.size.toLong() + local.size + active.maxOf { it.external } - if (pending) 1 else 0
        return occupied < maximum
    }

    private class Usage(
        val capacity: DvrCapacity, val viewers: List<Viewer>, val aliases: Set<String>, val ceiling: Int,
        val outside: Int, val canRetry: Boolean,
    )

    private fun usage(
        source: DvrSource,
        counts: XtreamConnections,
        now: Long,
        active: List<Lease> = related(source),
        streams: List<Viewer> = viewing { source.matches(it.channel.playlist, it.provider) || active.includes(it) },
    ): Usage {
        // Keep verified and live limits across aliases. A saved subscription
        // estimate or single-slot fallback applies to this check only, so a
        // fresh response can replace it during recovery.
        val ceiling = listOfNotNull(source.verified, source.provider.knownLimit, counts.limit,
            streams.strictestLimit(), active.minOfOrNull { it.ceiling }).min()
        val limit = minOf(source.limit(counts), ceiling)
        val aliases = active.flatMapTo(source.aliases.toMutableSet()) { it.aliases }
        val local = streams.size + active.size
        // The provider reports a total, including any local sockets it has
        // seen. A new writer cannot erase the outside viewers that were
        // present before it acquired its slot. Keep that lower bound while
        // starts race or the count has not even caught up with local usage.
        val reported = counts.active
        val retrying = active.count { it.retrying }
        val opened = local - retrying - streams.count { it.stream.pending }
        val settled = reported != null && reported >= opened && active.all { now - it.acquired >= PROVIDER_SETTLE_SECONDS }
        val outside = maxOf(0, (reported ?: 0) - opened, when {
            settled -> 0
            reported == null || reported < opened -> active.maxOfOrNull { it.external } ?: 0
            else -> active.maxOfOrNull { it.reservedOutside } ?: 0
        })
        for (lease in active) {
            if (settled) lease.reservedOutside = 0
            lease.aliases = aliases
            lease.ceiling = ceiling
            lease.limit = limit
            lease.external = outside
        }
        val occupied = local.toLong() + outside
        val capacity = DvrCapacity(limit, occupied.coerceAtMost(Int.MAX_VALUE.toLong()).toInt(), streams.size, active.size)
        // New admissions count every hold. An existing recorder can use a
        // physically free connection even if several recorders lost their
        // sockets together. A pending tile still needs admission on this same
        // thread. Each successful retry counts as open immediately.
        return Usage(capacity, streams, aliases, ceiling, outside, opened.toLong() + outside < limit)
    }

    fun conflicts(source: DvrSource, counts: XtreamConnections): Boolean =
        !usage(source, counts, clock()).capacity.free

    fun conflicts(source: DvrSource, counts: XtreamConnections, row: DvrAiring, owner: DvrOwner): Boolean =
        admission(source, counts, row, owner).willSwitch

    // Only query the panel while browsing the review if a local conflict
    // might need a decision. Confirmation always checks external usage.
    fun needsReview(source: DvrSource, row: DvrAiring, owner: DvrOwner): Boolean =
        related(source).isNotEmpty() || viewing { source.matches(it.channel.playlist, it.provider) }
            .any { it.needsWarning(owner) && !it.handoff(owner, row.channel) }

    // Once Record now is confirmed, this hidden guide preview must close
    // even if the account has a spare slot. Close it before asking the panel
    // so the first account response already reflects the released reader.
    @MainThread
    fun releaseMatchingPreview(owner: DvrOwner, row: DvrAiring, source: DvrSource): Boolean {
        if (!row.immediate || !row.pending || row.restartUntil != null || row.channel.hls ||
            row.channel.playlist != source.playlist.key || related(source).isNotEmpty()) return false
        val preview = viewing { true }.singleOrNull() ?: return false
        if (preview.stream.kind != DvrViewing.Kind.Preview || preview.stream.pending ||
            !preview.handoff(owner, row.channel)) return false
        preview.stream.release(row.ticket)
        return true
    }

    // Carry the just-confirmed check across the service launch for this one
    // ticket only. Never share a count across requests or after a release.
    class StartCheck internal constructor(
        private val owner: DvrOwner,
        private val ticket: DvrTicket,
        private val source: DvrSource,
        private val counts: XtreamConnections,
        private val checkedAt: Long,
        private val unchanged: () -> Boolean,
    ) {
        @MainThread
        fun forStart(current: DvrOwner, row: DvrAiring, resolved: DvrSource, now: Long = SystemClock.elapsedRealtime()) =
            counts.takeIf {
                row.immediate && row.pending && row.restartUntil == null && ticket.matches(row) &&
                    now - checkedAt in 0..2_000L && owner.sameSession(current) &&
                    source.playlist == resolved.playlist && source.aliases == resolved.aliases &&
                    source.verified == resolved.verified && source.known == resolved.known && unchanged()
            }
    }

    @MainThread
    fun startCheck(owner: DvrOwner, row: DvrAiring, source: DvrSource): ((XtreamConnections, Long) -> StartCheck)? {
        if (related(source).isNotEmpty()) return null
        fun targets() = viewing { source.matches(it.channel.playlist, it.provider) }.map { it.target }
        val before = targets()
        fun unchanged(): Boolean {
            val after = targets()
            return related(source).isEmpty() && before.size == after.size && before.indices.all { before[it].matches(after[it]) }
        }
        return { counts, checkedAt -> StartCheck(owner, row.ticket, source, counts, checkedAt, ::unchanged) }
    }

    /** Record now can only ask to switch a real, local viewer. An account
     * occupied by other devices or writers is a conflict with no such option. */
    fun admission(source: DvrSource, counts: XtreamConnections, row: DvrAiring, owner: DvrOwner): DvrAdmission {
        val snapshot = usage(source, counts, clock())
        val victim = snapshot.target(owner, row)
        if (victim != null && !victim.stream.owner.sameSession(owner)) return DvrAdmission(false, true)
        return DvrAdmission(
            willSwitch = victim != null && victim.needsWarning(owner) && !victim.handoff(owner, row.channel),
            blocked = victim == null && !snapshot.capacity.free,
        )
    }

    // Both advance notice and final dispatch use this selection. A live
    // handoff takes precedence over an unrelated idle reader. Catch-up and
    // preloading are distinct from the live feed even on the same channel.
    private fun Usage.target(owner: DvrOwner, airing: DvrAiring): Viewer? {
        if (!capacity.free && !capacity.canReleaseLocal) return null
        return viewers.minWithOrNull(compareByDescending<Viewer> { it.handoff(owner, airing.channel) }
            .thenByDescending { it.stream.pending }
            .thenBy { it.stream.kind.ordinal }.thenBy { it.target.token }
            .thenBy { it.stream.channel.playlist }.thenBy { it.stream.channel.id })
            ?.takeIf { !capacity.free || it.handoff(owner, airing.channel) }
    }

    /** Only a real conflict should claim the warning window. In particular,
     * an earlier timer on another subscription or with a bad destination
     * should not hide a simultaneous timer which will displace a viewer. */
    @MainThread
    suspend fun warnUpcoming(
        aliases: Map<String, Set<String>>,
        libraries: suspend () -> Map<DvrOwner, DvrLibrary>,
        probe: suspend (DvrOwner, DvrAiring) -> Pair<DvrSource, XtreamConnections>?,
    ): Boolean {
        val now = clock()
        val watching = viewing { it.owner != null && !it.pending && it.kind != DvrViewing.Kind.Preload }.map { it.target }
        // Project all eligible libraries on IO, then prioritize the imminent
        // timers together. The foreground profile may have no timers at all.
        val candidates = if (watching.isEmpty()) emptyList() else withContext(Dispatchers.IO) {
            libraries().flatMap { (owner, library) ->
                val keys = watching.filter { it.kind != DvrViewing.Kind.Preview || !it.owner.sameSession(owner) }
                    .mapTo(hashSetOf()) { it.channel.playlist }
                if (keys.isEmpty()) emptyList() else library.airings.mapNotNull { row ->
                    if (row.needsWakeup(now) && row.start in now + 1..now + 60 &&
                        aliases[row.channel.playlist]?.none { it in keys } != true) owner to row else null
                }
            }.sortedWith { a, b -> dvrPriority.compare(a.second, b.second) }
        }
        val checkedAt = clock()
        notices.filter { (ticket, notice) ->
            !attached(notice.target) || notice.airing.start > checkedAt &&
                candidates.none { (owner, row) -> notice.warning.owner.sameSession(owner) && ticket.matches(row) }
        }.keys.forEach(::clear)
        for ((owner, row) in candidates) {
            val ready = probe(owner, row)
            val time = clock()
            // Once dispatch begins, the job owns any late warning.
            if (row.start <= time) continue
            if (ready == null) {
                clear(row.ticket)
                continue
            }
            warn(owner, row, ready.first, ready.second, time)
            if (alert.value?.ticket == row.ticket) break
        }
        return candidates.isNotEmpty()
    }

    fun warn(owner: DvrOwner, airing: DvrAiring, source: DvrSource, counts: XtreamConnections, now: Long) {
        if (!current(airing.ticket, now)) return
        val target = usage(source, counts, now).target(owner, airing)
        if (target == null || !target.canInterrupt(owner) || !target.needsWarning(owner) || !airing.canArm ||
            airing.immediate || airing.end <= now || airing.id in writers) {
            clear(airing.ticket)
            return
        }
        waiting(owner, airing, target.target, now)
    }

    // A retime can resolve the conflict, in which case no new warning will
    // replace the old one. Discard the superseded ticket even on a free slot.
    private fun current(ticket: DvrTicket, now: Long): Boolean {
        notices.filter { (key, notice) ->
            notice.airing.end <= now || !attached(notice.target) || key.id == ticket.id && key.revision < ticket.revision
        }.keys.forEach(::clear)
        return notices.keys.none { it.id == ticket.id && it.revision > ticket.revision }
    }

    // Only time actually presented to this viewer counts. A new target gets
    // its own countdown even if the previous viewer already answered.
    private fun waiting(owner: DvrOwner, airing: DvrAiring, target: Target, now: Long): Boolean {
        val ticket = airing.ticket
        val saved = notices[ticket]
        if (saved != null) {
            if (saved.target.matches(target) && saved.warning.owner.sameSession(owner)) {
                // A generic acknowledgement cannot shorten another profile's countdown.
                return now < saved.warning.until && (!saved.answered || !target.owner.sameSession(owner))
            }
            clear(ticket)
        }
        val visible = alert.value?.let { notices[it.ticket] }
        if (visible != null && visible.warning.until > now) {
            if (dvrPriority.compare(airing, visible.airing) >= 0) return true
            clear(visible.airing.ticket)
        }
        val warning = DvrWarning(owner, ticket, maxOf(airing.start, now + LATE_WARNING_SECONDS), ++sequence,
            target.multiviewChannel.takeIf { target.owner.sameSession(owner) })
        notices[ticket] = Notice(target, warning, airing)
        alert.value = warning
        return true
    }

    fun answer(warning: DvrWarning, viewer: DvrOwner) {
        if (!presentedTo(warning, viewer)) return
        val notice = notices[warning.ticket] ?: return
        notice.answered = true
        alert.value = null
    }

    fun clear(ticket: DvrTicket) {
        if (alert.value?.ticket == ticket) alert.value = null
        notices.remove(ticket)
    }

    @MainThread
    fun clearWarnings() {
        alert.value = null
        notices.clear()
    }

    /** Called after the failed reader closed. The job releases its exact
     * ticket in finally, including cancellation or exhausted retries. */
    @MainThread
    fun suspendForRetry(ticket: DvrTicket): Boolean {
        val lease = writers[ticket.id]?.takeIf { it.ticket == ticket } ?: return false
        lease.retrying = true
        return true
    }

    /** Must run only after storage and identity have been rechecked. A release never grants a
     * reservation by itself. The caller waits for closure and requests fresh provider counts. */
    @MainThread
    fun reserve(owner: DvrOwner, airing: DvrAiring, source: DvrSource, counts: XtreamConnections,
        mayRelease: Boolean, hlsChecked: Boolean = false): DvrDecision {
        val ticket = airing.ticket
        val existing = writers[airing.id]
        if (existing != null) {
            if (existing.ticket != ticket || existing.owner != owner || existing.owner.supersededBy(owner) ||
                !existing.channel.same(airing.channel) || existing.channel.hls != airing.channel.hls ||
                existing.source.playlist.key != source.playlist.key ||
                !existing.source.provider.sharesSubscription(source.provider)) return DvrDecision.Declined
            if (!existing.retrying) {
                return if (airing.canArm || airing.status == DvrStatus.Recording && airing.issue == DvrIssue.None)
                    DvrDecision.Acquired else DvrDecision.Declined
            }
            if (mayRelease || airing.status != DvrStatus.Reconnecting || airing.issue != DvrIssue.Network)
                return DvrDecision.Declined
        }
        val now = clock()
        if (!current(ticket, now)) return DvrDecision.Declined
        if (existing == null && !airing.canArm) {
            clear(ticket)
            return DvrDecision.Declined
        }
        val usage = usage(source, counts, now)
        val capacity = usage.capacity
        val victim = if (existing == null) usage.target(owner, airing) else null
        val available = if (existing == null) capacity.free && victim == null else
            usage.canRetry && usage.viewers.none { !it.stream.pending && it.handoff(owner, airing.channel) }
        if (available) {
            // Renew the external usage floor too. A stale total on another
            // retry cannot consume the same physical slot twice.
            writers[airing.id] = Lease(owner, ticket, source, airing.channel, now,
                usage.aliases, usage.ceiling, capacity.limit, usage.outside, existing?.retired ?: AtomicBoolean())
            clear(ticket)
            return DvrDecision.Acquired
        }
        // A visible player can briefly be unbound during startup or profile
        // selection. It has no authorized dialog to receive the countdown.
        if (!mayRelease || victim == null || !victim.canInterrupt(owner)) {
            clear(ticket)
            return DvrDecision.Full
        }
        if (airing.immediate && !victim.stream.owner.sameSession(owner)) return DvrDecision.Declined
        if (victim.needsWarning(owner)) {
            if (airing.immediate) {
                if (!victim.handoff(owner, airing.channel) && !airing.allowSwitch) return DvrDecision.Declined
            } else if (waiting(owner, airing, victim.target, now)) return DvrDecision.Warn
        }
        // A manifest request can count as a session. Only probe the rendition if
        // this decision would actually release a reader, then repeat admission.
        if (airing.channel.hls && !hlsChecked) return DvrDecision.CheckHls
        clear(ticket)
        victim.stream.release(ticket.takeIf { victim.stream.owner.sameSession(owner) })
        return DvrDecision.Released
    }

    fun relinquish(ticket: DvrTicket) {
        if (writers[ticket.id]?.ticket == ticket) relinquish(ticket.id)
    }

    fun relinquish(id: String) {
        val writer = writers.remove(id) ?: return
        writer.retired.set(true)
        val now = clock()
        recentReleases.entries.removeAll { now - it.value !in 0..1 }
        for (key in writer.aliases) recentReleases[key] = now
    }
}
