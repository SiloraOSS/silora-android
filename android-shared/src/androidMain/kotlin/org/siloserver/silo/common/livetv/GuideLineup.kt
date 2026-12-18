package org.siloserver.silo.common.livetv

data class LiveGroup(val id: String, val name: String)

/** Only reusable artwork may be written to a catalog or disk cache. */
data class ChannelLogo(val url: String, val reusable: Boolean = true)

/** A provider stream ID is unique only within its playlist. */
data class ChannelKey(val playlist: String, val id: Long) : java.io.Serializable

data class LiveChannel(
    val id: Long,
    val name: String,
    val logo: ChannelLogo? = null,
    val archiveDays: Int = 0,
    val playlist: String = "",
    val groupId: String? = null,
    // Only set when an alias hides part of the provider label.
    val originalName: String? = null,
) {
    val key = ChannelKey(playlist, id)
    val providerName get() = originalName ?: name
}

/** Raw provider IDs are scoped to this lineup, including mappings for unnamed streams. */
data class GuideLineup(
    val guideIds: Map<Long, String>,
    val logos: Map<Long, ChannelLogo>,
    val channels: List<LiveChannel>,
)
