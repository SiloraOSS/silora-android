package org.siloserver.silo.tv.dvr

import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LivePlaylist
import org.siloserver.silo.common.livetv.LiveTransport
import org.siloserver.silo.common.livetv.ProviderFailure
import org.siloserver.silo.common.livetv.ProviderProblem
import org.siloserver.silo.common.livetv.XtreamConnections
import org.siloserver.silo.common.livetv.XtreamProvider
import org.siloserver.silo.tv.ui.screens.livetv.provider

internal fun dvrNow() = System.currentTimeMillis() / 1000L

internal val DvrAiring.canArm: Boolean
    get() = pending && issue in setOf(DvrIssue.None, DvrIssue.Alarm, DvrIssue.Conflict,
        DvrIssue.GuideChange, DvrIssue.GuideStale, DvrIssue.Interrupted, DvrIssue.Late)

internal val DvrAiring.channel get() = program.channel
internal val DvrChannel.live get() = LiveChannel(id, name, playlist = playlist)
internal fun DvrAiring.overlaps(other: DvrAiring) = start < other.end && other.start < end
internal fun DvrAiring.sharesConnection(other: DvrAiring, aliases: Map<String, Set<String>>) =
    overlaps(other) && (channel.playlist == other.channel.playlist || other.channel.playlist in aliases[channel.playlist].orEmpty())
internal fun DvrAiring.isDue(now: Long) = start <= now && now < end

internal val dvrPriority = compareBy<DvrAiring> { it.start }.thenBy { it.created }.thenBy { it.id }

// A guide can change between clicking a listing and opening its editor.
// Follow corrections only for a new listing, never an explicit override,
// an existing timer, or a Record now duration chosen by the viewer.
internal fun DvrLibrary.followsListing(request: DvrAiring) =
    request.pending && request.program.guide && !request.fixed && !request.immediate && requestMatch(request) == null

internal fun DvrLibrary.planAiring(request: DvrAiring, guide: DvrGuideSnapshot?, now: Long): DvrLibrary {
    val planned = DvrSchedule.save(this, request, now)
    if (guide == null || planned === this || !followsListing(request)) return planned
    val row = planned.airing(request.id) ?: return planned
    // Use the ordinary correction policy without touching any other timer
    // or expanding unrelated rules as a side effect of this one-off save.
    val single = DvrLibrary(settings, airings = listOf(row))
    val corrected = guide.apply(single, now).airings.single()
    if (corrected == row) return planned
    if (airings.any { it.program.sameSlot(corrected.program) }) {
        return planned.replace(row.copy(issue = DvrIssue.GuideChange, revision = row.revision + 1))
    }
    return planned.replace(corrected)
}

internal fun DvrLibrary.reviewAirings(
    before: DvrLibrary,
    candidate: DvrAiring? = null,
    rule: DvrRule? = null,
): List<DvrAiring> {
    if (candidate != null) return listOfNotNull(requestMatch(candidate)?.takeUnless { it.finished })
    val original = before.airings.associateBy { it.id }
    return airings.filter { row ->
        !row.finished && (original[row.id] != row || rule != null && rule.id in row.ruleIds)
    }.sortedBy { it.start }
}

private fun DvrAiring.reserves(now: Long) =
    (active || canArm) && !hidden && !deletionPending && end > maxOf(start, now)

// The reviewed version replaces any old window for that ID. A shared
// timer, or one already present in the planned library, still has one writer.
private fun DvrLibrary.contenders(
    proposedIds: Set<String>,
    others: Collection<DvrLibrary>,
    now: Long,
    visit: (DvrAiring, otherProfile: Boolean) -> Unit,
) {
    val seen = proposedIds.toMutableSet()
    fun read(library: DvrLibrary, otherProfile: Boolean) {
        for (row in library.airings) {
            if (row.reserves(now) && seen.add(row.id)) visit(row, otherProfile)
        }
    }
    read(this, false)
    for (library in others) read(library, true)
}

private enum class Reservation { Proposed, Existing, OtherProfile }
private data class CapacityChange(val at: Long, val delta: Int, val kind: Reservation)

/** The only information a review may show about other profiles is whether
 * a competing reservation could exceed local subscription capacity. */
internal fun DvrLibrary.otherProfileConflict(
    proposed: Collection<DvrAiring>,
    others: Collection<DvrLibrary>,
    aliases: Map<String, Set<String>>,
    limits: Map<String, Int?>,
    now: Long,
): Boolean {
    if (proposed.isEmpty() || others.isEmpty()) return false
    // DvrSource.aliases normally supplies complete groups. Also tolerate
    // partial and chained mappings without counting a mirror separately.
    val parent = mutableMapOf<String, String>()
    fun group(key: String): String {
        var root = key
        while (true) root = parent[root] ?: break
        if (key != root) parent[key] = root
        return root
    }
    for ((key, members) in aliases) {
        val root = group(key)
        for (member in members) {
            val other = group(member)
            if (other != root) parent[other] = root
        }
    }
    val capacity = mutableMapOf<String, Int>()
    for ((key, limit) in limits) {
        if (limit == null || limit <= 0) continue
        val root = group(key)
        capacity[root] = minOf(capacity[root] ?: limit, limit)
    }
    val changes = mutableMapOf<String, MutableList<CapacityChange>>()
    fun add(row: DvrAiring, kind: Reservation) {
        val root = group(row.channel.playlist)
        if (kind != Reservation.Proposed && root !in changes) return
        val group = changes.getOrPut(root) { mutableListOf() }
        group.add(CapacityChange(maxOf(row.start, now), 1, kind))
        group.add(CapacityChange(row.end, -1, kind))
    }
    val reviewed = proposed.associateBy { it.id }
    for (row in reviewed.values) if (row.reserves(now)) add(row, Reservation.Proposed)
    if (changes.isEmpty()) return false
    contenders(reviewed.keys, others, now) { row, other ->
        add(row, if (other) Reservation.OtherProfile else Reservation.Existing)
    }
    for ((root, events) in changes) {
        if (events.none { it.kind == Reservation.OtherProfile }) continue
        val limit = capacity[root] ?: 1
        // End events come first at a shared boundary. Two different timers
        // overlapping a long proposal need not overlap each other.
        events.sortWith(compareBy<CapacityChange> { it.at }.thenBy { it.delta })
        var total = 0
        var selected = 0
        var foreign = 0
        for (event in events) {
            total += event.delta
            if (event.kind == Reservation.Proposed) selected += event.delta
            if (event.kind == Reservation.OtherProfile) foreign += event.delta
            if (selected > 0 && foreign > 0 && total > limit) return true
        }
    }
    return false
}

/** Keep the known lower bound even if one simultaneous job has no bitrate sample yet. */
internal data class DvrEstimate(val minimum: Long, val complete: Boolean) {
    val display get() = minimum.takeIf { complete }
}

internal fun DvrLibrary.estimate(airing: DvrAiring, now: Long, others: Collection<DvrLibrary> = emptyList()) =
    estimate(listOf(airing), airing.destination, now, others)

private val DvrAiring.sampleKey get() = ChannelKey(channel.playlist, channel.id)

/** A rule or destination change reserves every affected occurrence on this
 * volume, including disjoint days. An overlapping writer counts only once,
 * even if it spans two episodes or belongs to another provider. Other
 * profiles contribute windows for admission only, never sample media. */
internal fun DvrLibrary.estimate(
    affected: List<DvrAiring>,
    destination: DvrDestination,
    now: Long,
    others: Collection<DvrLibrary> = emptyList(),
): DvrEstimate {
    val reviewed = affected.associateBy { it.id }
    val volume = destination.volume
    val selected = reviewed.values.filter { !it.finished && it.destination.volume == volume && it.end > maxOf(now, it.start) }
    if (selected.isEmpty()) return DvrEstimate(0, true)
    val reservations = selected.toMutableList()
    contenders(reviewed.keys, others, now) { row, _ ->
        if (row.destination.volume == volume && selected.any(row::overlaps)) reservations.add(row)
    }
    // Read the newest usable sample once per relevant channel, without
    // walking other recordings' potentially hours-long extent lists.
    val needed = reservations.mapTo(hashSetOf()) { it.sampleKey }
    val rates = mutableMapOf<ChannelKey, Double>()
    val history = airings.filter { it.id in recordings && it.sampleKey in needed }.sortedByDescending { it.start }
    for (row in history) {
        if (rates.size == needed.size) break
        val key = row.sampleKey
        if (key in rates) continue
        val sample = recordings.getValue(row.id)
        val duration = sample.durationMs
        if (duration < 5_000) continue
        val bytes = sample.bytes
        if (bytes > 0) rates[key] = bytes.toDouble() * 1000 / duration
    }
    var total = 0L
    var complete = true
    for (row in reservations) {
        val rate = rates[row.sampleKey]
        val seconds = row.end - maxOf(row.start, now)
        if (rate == null) complete = false
        else total += (rate * seconds).toLong().coerceIn(0, Long.MAX_VALUE - total)
    }
    return DvrEstimate(total, complete)
}

internal fun DvrAiring.outcome(recording: DvrRecording?, reason: DvrIssue, stopped: Boolean): DvrAiring {
    val playable = recording?.playable == true
    val incomplete = playable && (
        recording.gaps.isNotEmpty() || (recording.firstWrite ?: start) > start + 2 ||
            // HLS downloads a whole segment at once. Its last write can precede the
            // end of its playable timeline by the duration of that segment.
            (!channel.hls && (recording.lastWrite ?: start) < end - 2) ||
            recording.durationMs + 2_000 < (end - start) * 1_000
        )
    val result = when {
        !playable -> DvrStatus.Missed
        stopped -> DvrStatus.Stopped
        incomplete || reason != DvrIssue.None -> DvrStatus.Partial
        else -> DvrStatus.Completed
    }
    val issue = when {
        result == DvrStatus.Stopped || result == DvrStatus.Completed -> DvrIssue.None
        reason != DvrIssue.None -> reason
        recording?.firstWrite != null && recording.firstWrite >= start + 2 && recording.gaps.isEmpty() -> DvrIssue.Late
        else -> DvrIssue.Interrupted
    }
    return copy(status = result, issue = issue, restartUntil = null)
}

/** Keep the opaque playlist key for stream identity and a transitive set of aliases for limits.
 * Provider objects, passwords and URLs exist only for the lifetime of the operation. */
internal class DvrSource(
    val playlist: LivePlaylist,
    val provider: XtreamProvider,
    val aliases: Set<String>,
    val verified: Int?,
    val known: Int?,
) {
    fun matches(key: String, other: XtreamProvider) = key in aliases || provider.sharesSubscription(other)
    suspend fun usage(): XtreamConnections = try {
        provider.connections(verified, timeoutMillis = 20_000L)
    } catch (failure: ProviderFailure) {
        throw DvrFailure(when (failure.problem) {
            ProviderProblem.LOGIN -> DvrIssue.Login
            ProviderProblem.FORMAT -> DvrIssue.Unsupported
            ProviderProblem.ADDRESS -> DvrIssue.Source
            ProviderProblem.PROVIDER -> DvrIssue.ProviderCheck
        })
    }

    // The subscription details card can outlive a change of plan. A current provider
    // response supersedes that historical maximum. Always honor stricter verified,
    // other live viewer and active writer limits across aliases.
    fun ceiling(counts: XtreamConnections) =
        listOfNotNull(verified, provider.knownLimit, counts.limit ?: known).minOrNull()

    fun limit(counts: XtreamConnections): Int {
        val cap = ceiling(counts) ?: 1
        return if ((counts.active == null || counts.limit == null) && verified == null) 1 else cap
    }

    companion object {
        fun aliases(playlists: List<LivePlaylist>): Map<String, Set<String>> {
            val sources = playlists.associateWith { it.login.provider() }
            val groups = mutableMapOf<String, Set<String>>()
            for (item in playlists) {
                if (item.key in groups) continue
                val members = sources.related(item)
                val keys = members.mapTo(mutableSetOf()) { it.key }
                for (key in keys) groups[key] = keys
            }
            return groups
        }

        private fun Map<LivePlaylist, XtreamProvider>.related(target: LivePlaylist): Set<LivePlaylist> {
            val group = linkedSetOf(target)
            do {
                val added = keys.filter { candidate ->
                    candidate !in group && group.any { getValue(it).sharesSubscription(getValue(candidate)) }
                }
                group.addAll(added)
            } while (added.isNotEmpty())
            return group
        }

        fun resolve(playlists: List<LivePlaylist>, channel: DvrChannel, cachedCap: Int? = null): DvrSource? {
            val target = playlists.firstOrNull { it.enabled && it.key == channel.playlist } ?: return null
            if ((target.transport == LiveTransport.Hls) != channel.hls) return null
            val providers = playlists.associateWith { it.login.provider() }
            val aliases = providers.related(target)
            return DvrSource(target, providers.getValue(target), aliases.mapTo(mutableSetOf()) { it.key },
                aliases.mapNotNull { it.verifiedConnections }.minOrNull(), cachedCap)
        }
    }
}

internal data class DvrCapacity(val limit: Int, val externalCount: Int?, val viewers: Int, val writers: Int) {
    // The provider total includes local streams. Count a reservation once even when its request has
    // already reached the provider. A missing limit never implies a second connection.
    val occupied get() = maxOf(viewers + writers, externalCount ?: 0)
    val free get() = occupied < limit
    val canReleaseLocal get() = viewers > 0 && writers < limit && occupied == limit
}
