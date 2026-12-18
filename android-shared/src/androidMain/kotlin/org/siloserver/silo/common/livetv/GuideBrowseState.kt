package org.siloserver.silo.common.livetv

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** No credentials, channel names or provider URLs. One bookmark per playlist and one for All. */
@Serializable
data class GuideBrowsePosition(
    val group: String? = null,
    val homeIndex: Int = 0,
    val homeOffset: Int = 0,
    val channelIndex: Int = 0,
    val channelOffset: Int = 0,
) {
    init {
        require(homeIndex >= 0 && homeOffset >= 0 && channelIndex >= 0 && channelOffset >= 0)
    }
}

@Serializable
data class GuideBrowseState(
    val selected: String? = null,
    val positions: Map<String, GuideBrowsePosition> = emptyMap(),
) {
    val position get() = positions[selected.orEmpty()] ?: GuideBrowsePosition()

    fun at(value: GuideBrowsePosition) = copy(positions = positions + (selected.orEmpty() to value))

    /** A combined list may be displaying a group owned by a removed subscription. */
    fun retaining(playlists: Set<String>): GuideBrowseState {
        val kept = positions.filterKeys { it.isEmpty() || it in playlists }.mapValues { (_, row) ->
            val source = row.group?.substringBefore(':', missingDelimiterValue = "").orEmpty()
            if (source.isNotEmpty() && source !in playlists) GuideBrowsePosition() else row
        }
        return GuideBrowseState(selected?.takeIf { it in playlists }, kept)
    }

    internal fun encode() = Json.encodeToString(this)

    internal companion object {
        fun decode(raw: String?): GuideBrowseState = try {
            raw?.let { Json.decodeFromString<GuideBrowseState>(it) } ?: GuideBrowseState()
        } catch (_: IllegalArgumentException) {
            GuideBrowseState()
        }
    }
}
