package org.siloserver.silo.tv.dvr

import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LivePlaylist
import org.siloserver.silo.common.livetv.LiveTransport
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

/** Keep the known lower bound even if one simultaneous job has no bitrate sample yet. */
internal data class DvrEstimate(val minimum: Long, val complete: Boolean) {
    val display get() = minimum.takeIf { complete }
}

internal fun DvrLibrary.estimate(airing: DvrAiring, now: Long) = estimate(listOf(airing), airing.destination, now)

private val DvrAiring.sampleKey get() = ChannelKey(channel.playlist, channel.id)

/** A rule or destination change reserves every affected occurrence on this
 * volume, including disjoint days. An overlapping writer counts only once,
 * even if it spans two episodes or belongs to another provider. */
internal fun DvrLibrary.estimate(affected: List<DvrAiring>, destination: DvrDestination, now: Long): DvrEstimate {
    val selected = affected.filter { !it.finished && it.destination == destination && it.end > now }.associateBy { it.id }
    if (selected.isEmpty()) return DvrEstimate(0, true)
    val reservations = selected.toMutableMap()
    for (row in airings) {
        if (row.id !in reservations && (row.active || row.canArm) && row.destination == destination && row.end > now &&
            selected.values.any(row::overlaps)) reservations[row.id] = row
    }
    // Read the newest usable sample once per relevant channel, without
    // walking other recordings' potentially hours-long extent lists.
    val needed = reservations.values.mapTo(hashSetOf()) { it.sampleKey }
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
    for (row in reservations.values) {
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
    suspend fun usage() = provider.connections(verified)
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
