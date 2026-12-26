package org.siloserver.silo.tv.dvr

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
internal fun DvrAiring.isDue(now: Long) = start <= now && now < end

internal val dvrPriority = compareBy<DvrAiring> { it.start }.thenBy { it.created }.thenBy { it.id }

internal fun DvrLibrary.expectedBytes(airing: DvrAiring, now: Long): Long? {
    val sample = airings.asSequence().filter { it.channel.same(airing.channel) }
        .sortedByDescending { it.start }.mapNotNull { recordings[it.id] }
        .firstOrNull { it.durationMs >= 5_000 && it.bytes > 0 } ?: return null
    val seconds = (airing.end - maxOf(airing.start, now)).coerceAtLeast(0)
    return (sample.bytes.toDouble() * 1000 / sample.durationMs * seconds).toLong()
}

/** Keep the known lower bound even if one simultaneous job has no bitrate sample yet. */
internal data class DvrEstimate(val minimum: Long, val complete: Boolean) {
    val display get() = minimum.takeIf { complete }
}

internal fun DvrLibrary.estimate(airing: DvrAiring, now: Long): DvrEstimate {
    var total = 0L
    var complete = true
    fun include(row: DvrAiring) {
        val bytes = expectedBytes(row, now)
        if (bytes == null) complete = false
        else total += bytes.coerceAtMost(Long.MAX_VALUE - total)
    }
    include(airing)
    for (row in airings) {
        if (row.id != airing.id && (row.active || row.canArm) && row.destination == airing.destination &&
            row.overlaps(airing)) include(row)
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
        recording?.firstWrite != null && recording.firstWrite > start + 2 -> DvrIssue.Late
        else -> DvrIssue.Interrupted
    }
    return copy(status = result, issue = issue)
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
