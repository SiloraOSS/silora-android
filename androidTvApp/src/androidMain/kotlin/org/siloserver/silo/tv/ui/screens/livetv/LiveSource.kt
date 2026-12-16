package org.siloserver.silo.tv.ui.screens.livetv

import org.siloserver.silo.common.player.audio.NightModeParameters
import java.io.IOException
import okhttp3.HttpUrl
import okhttp3.OkHttpClient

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
/** A channel sent to this TV from a phone or the web player. Each send is its own. */
internal class LiveSent(val channel: ChannelKey, private var takeover: String?) {
    /** The sender's stream to take over, once: a later tune of the same send asks normally. */
    @Synchronized fun takeover(): String? = takeover.also { takeover = null }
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

/** Something to tell the viewer about a stream that did open. */
internal sealed interface LiveNotice {
    data class TookOver(val device: String) : LiveNotice

    /** The channel plays from another provider because [from] is full or [down]. */
    data class Fallback(val channel: String, val provider: String, val from: String, val down: Boolean) : LiveNotice
}

/** A stream another TV has open, as a full provider reports it. */
internal data class StreamInUse(val leaseId: String, val device: String, val channel: String, val canTakeOver: Boolean)

/** Why a source won't open a live stream, or ended one. */
internal sealed interface LiveRefusal {
    data class Full(val provider: String, val inUse: List<StreamInUse>) : LiveRefusal
    data class LowerPriority(val device: String) : LiveRefusal
    data class ProviderDown(val provider: String) : LiveRefusal
    data object ServerBusy : LiveRefusal
    data object Unreachable : LiveRefusal
    data object Unpaired : LiveRefusal
    data object CertificateChanged : LiveRefusal
    data class TakenOver(val device: String) : LiveRefusal
    data class Stopped(val device: String, val message: String?) : LiveRefusal
    /** The source can't replay this program; [message] is its reason, if it gave one. */
    data class NoReplay(val message: String?) : LiveRefusal
    data object Failed : LiveRefusal
}

internal class LiveRefused(val refusal: LiveRefusal) : IOException(refusal::class.simpleName)

/** A live stream the source granted. Release it when playback stops. */
internal interface LiveSession {
    val url: HttpUrl
    /** The connection to play [url] through. */
    val client: OkHttpClient
    val hls: Boolean
    val notice: LiveNotice?

    /**
     * Keeps the stream granted until it ends. Returns why it ended, or null when the source
     * simply let it lapse and a new tune should follow quietly.
     */
    suspend fun keepAlive(): LiveRefusal?

    /** Frees the stream. Safe to call more than once. */
    fun release()
}

/**
 * Where a Live TV source's channels, guide and streams come from. The guide, search and player
 * use only this, so another kind of source can sit beside Xtream Codes ([XtreamProvider]).
 * See Silora-House-Tuner-Plan.md.
 *
 * Failures are reported as [ProviderFailure] so provider bodies and request URLs stay out of
 * diagnostics.
 */
internal interface LiveSource {
    /**
     * Opens a live stream that needs a session with the source (House Tuner's stream slots).
     * Null for sources whose [streamUrl] plays directly. [takeover] names a stream to take over.
     * Fails with [LiveRefused] when the source says no.
     */
    suspend fun openLive(channel: LiveChannel, takeover: String? = null): LiveSession? = null

    /** Night Mode settings the source asks for on [channel], or null to play it as it is. */
    fun nightMode(channel: LiveChannel): NightModeParameters? = null

    /** Opens [program] (already cut to the stretch to play) as a session. Null: use [replayUrl]. */
    suspend fun openReplay(channel: LiveChannel, program: GuideProgram): LiveSession? = null

    /** Whether live streams and replays open through sessions rather than [streamUrl] and [replayUrl]. */
    val streamsBySession: Boolean get() = false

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
