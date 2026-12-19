package org.siloserver.silo.common.livetv

import kotlinx.serialization.Serializable

/** Encrypted playlist metadata. Source order is priority, and both stream IDs are playlist-local. */
@Serializable
internal class BackupEpg private constructor(
    private val sources: List<Source>,
    private val assignments: List<Assignment>,
    private val channelsHours: Int,
    private val guideHours: Int,
    private val channelsOnStart: Boolean,
    private val guideOnStart: Boolean,
    private val guideDays: Int,
    private val pastDays: Int,
    val genreColors: Boolean? = null,
) {
    // A source URL may contain a subscription key. Avoid generated data class string representations.
    @Serializable
    private class Source(val id: String, val name: String, val url: String?, val enabled: Boolean)

    @Serializable
    private class Assignment(val target: Long, val streamId: Long, val guideId: String?, val name: String)

    fun validate() {
        require(sources.size in 1..256)
        require(sources.all { it.name.length <= 512 && (it.url?.length ?: 0) <= 16_384 })
        // Apply the same URL, provider, unique ID and cache filename checks as the source editor.
        EpgSource.encode(sources())
        require(assignments.size <= 100_000)
        val targets = mutableSetOf<Long>()
        for (row in assignments) {
            require(row.target > 0 && targets.add(row.target) && row.streamId > 0)
            require(row.name.isNotBlank() && row.name.length <= 4096 && row.name.none { it.isISOControl() })
            row.guideId?.let { id -> require(id.isNotBlank() && id.length <= 4096 && id.none { it.isISOControl() }) }
        }
        // The policy constructor rejects unsupported intervals and history limits.
        policy()
    }

    fun sources() = sources.map { EpgSource(it.id, it.name, it.url, it.enabled) }

    fun assignments() = assignments.associate { it.target to EpgAssignment(it.streamId, it.guideId, it.name) }

    fun policy() = PlaylistUpdatePolicy(channelsHours, guideHours, channelsOnStart, guideOnStart, guideDays, pastDays)

    companion object {
        fun from(
            sources: List<EpgSource>,
            assignments: Map<Long, EpgAssignment>,
            policy: PlaylistUpdatePolicy,
            genreColors: Boolean? = null,
        ) = BackupEpg(
            sources.map { Source(it.id, it.name, it.url, it.enabled) },
            assignments.map { (target, row) -> Assignment(target, row.streamId, row.guideId, row.name) },
            policy.channelsHours, policy.guideHours, policy.channelsOnStart, policy.guideOnStart,
            policy.guideDays, policy.pastDays, genreColors,
        )
    }
}
