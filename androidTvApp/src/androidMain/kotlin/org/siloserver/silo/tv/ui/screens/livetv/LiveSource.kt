package org.siloserver.silo.tv.ui.screens.livetv

import java.io.IOException
import okhttp3.HttpUrl

internal data class LiveGroup(val id: String, val name: String)
internal data class ChannelLogo(val url: String, val reusable: Boolean = true)
// Provider stream IDs are unique only within one subscription.
internal data class ChannelKey(val playlist: String, val id: Long) : java.io.Serializable

internal data class LiveChannel(
    val id: Long,
    val name: String,
    val logo: ChannelLogo? = null,
    val archiveDays: Int = 0,
    val playlist: String = "",
    val groupId: String? = null,
) {
    val key = ChannelKey(playlist, id)
}
internal data class GuideLineup(
    val guideIds: Map<Long, String>,
    val logos: Map<Long, ChannelLogo>,
    val channels: List<LiveChannel>,
)

internal enum class ProviderProblem {
    ADDRESS, LOGIN, FORMAT, PROVIDER,
    HOUSE_TUNER_UNPAIRED, HOUSE_TUNER_UNREACHABLE, HOUSE_TUNER_CERTIFICATE,
}

internal class ProviderFailure(val problem: ProviderProblem) : IOException(problem.name)

/**
 * Where a Live TV source's channels, guide and streams come from. The guide, search and player
 * use only this, so another kind of source can sit beside Xtream Codes ([XtreamProvider]).
 * See Silora-House-Tuner-Plan.md.
 *
 * Failures are reported as [ProviderFailure] so provider bodies and request URLs stay out of
 * diagnostics.
 */
internal interface LiveSource {
    /** Whether [streamUrl] and [replayUrl] work yet. House Tuner playback arrives in milestone 5. */
    val playable: Boolean get() = true

    /** The source's channel groups. Also confirms the source still accepts this TV. */
    suspend fun groups(): List<LiveGroup>

    suspend fun channels(group: LiveGroup): List<LiveChannel>

    /** One channel's schedule, including past programs that can replay. */
    suspend fun schedule(channel: LiveChannel): List<GuideProgram>

    /**
     * Programs whose titles match [text], by channel ID, for sources that search their own guide.
     * Others return nothing and are searched through their XMLTV index.
     */
    suspend fun searchPrograms(text: String): List<Pair<Long, GuideProgram>> = emptyList()

    /** Every channel with its guide ID and logo, for the full guide and search. */
    suspend fun guideLineup(): GuideLineup

    /** Builds [index] from the source's full guide and returns its title snapshot. */
    suspend fun loadXmlGuide(index: XmlGuideIndex, now: Long): ByteArray

    fun streamUrl(channel: LiveChannel, hls: Boolean = false): HttpUrl

    fun replayUrl(channel: LiveChannel, program: GuideProgram): HttpUrl
}
