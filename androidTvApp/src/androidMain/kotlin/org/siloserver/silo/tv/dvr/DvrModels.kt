package org.siloserver.silo.tv.dvr

import java.net.URI
import java.util.UUID
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import org.siloserver.silo.common.livetv.LiveFolder

// All wall-clock instants are Unix seconds, like GuideProgram. Playback positions are milliseconds.
// The owner is the digest of a server, local account and profile. No URL or login belongs here.
internal fun dvrId(): String = UUID.randomUUID().toString()

@Serializable
internal data class DvrChannel(
    val playlist: String,
    val id: Long,
    val name: String,
    val source: String,
    val hls: Boolean = false,
) {
    fun same(other: DvrChannel) = playlist == other.playlist && id == other.id
}

@Serializable
internal data class DvrProgram(
    val channel: DvrChannel,
    val start: Long,
    val end: Long,
    val title: String,
    val description: String = "",
    val guide: Boolean = true,
)

@Serializable
internal data class DvrDestination(@SerialName("tree") val folder: String? = null) {
    // Keep existing rows and receipts byte-compatible. Only real document
    // trees participate in grant retention and the system reconnect action.
    val local get() = LiveFolder.parse(folder)
    val tree get() = folder?.takeIf { local == null }
    val usb get() = folder != null && local?.primary != true

    // Space reservations follow the drive even when the folders differ or
    // an older timer still uses Android's picker on that same USB drive.
    val volume: String get() {
        if (folder == null) return LiveFolder.PRIMARY
        local?.let { return it.volume }
        return runCatching {
            URI(folder).takeIf { it.authority == "com.android.externalstorage.documents" }
                ?.path?.substringAfter("/tree/")?.substringBefore(':')?.lowercase()
        }.getOrNull() ?: folder
    }

    override fun toString() = if (usb) "USB" else "Internal"
}

@Serializable
internal data class DvrPadding(val early: Int = 0, val late: Int = 0)

@Serializable
internal data class DvrSettings(
    val destination: DvrDestination? = null,
    val padding: DvrPadding = DvrPadding(),
    // Explicit permission for the recorder only. Never unlocks a profile or its library.
    val recordWhileLocked: Boolean = false,
) {
    fun onlyRevokesPermission(previous: DvrSettings) = previous.recordWhileLocked && !recordWhileLocked &&
        this == previous.copy(recordWhileLocked = false)
}

@Serializable
internal enum class DvrStatus {
    Pending, Scheduled, Attention, Starting, Recording, Reconnecting, Finishing,
    Completed, Stopped, Partial, Missed, Skipped,
}

@Serializable
internal enum class DvrIssue {
    None, NoSpace, Storage, Drive, Unsupported, Interrupted, Network, Login, Channel, Source,
    Authorization, Alarm, Conflict, GuideChange, Timeout, Late, GuideStale, Invalid, Delete, Busy, ReviewChanged,
    ProviderCheck,
}

@Serializable
internal data class DvrPart(
    val location: String, val bytes: Long, val durationMs: Long, val start: Long,
    val discontinuity: Boolean = false,
    val offset: Long = 0,
)

@Serializable
internal data class DvrGap(val start: Long, val end: Long)

/** A negative part count marks a pre-upgrade recording awaiting inspection on IO. */
@Serializable
internal data class DvrTotals(
    val partCount: Int,
    val durationMs: Long,
    val bytes: Long,
    val hasGaps: Boolean,
)

@Serializable
internal data class DvrRecording(
    val id: String,
    val parts: List<DvrPart> = emptyList(),
    val gaps: List<DvrGap> = emptyList(),
    val resumeMs: Long = 0,
    val firstWrite: Long? = null,
    val lastWrite: Long? = null,
    val sequence: Long? = null,
    val summary: DvrTotals? = null,
) {
    init {
        require(summary == null || parts.isEmpty() && gaps.isEmpty())
    }

    val hasParts get() = (summary?.partCount ?: parts.size) > 0
    val durationMs get() = summary?.durationMs ?: parts.sumOf { it.durationMs }
    val bytes get() = summary?.bytes ?: parts.sumOf { it.bytes }
    val playable get() = hasParts && durationMs > 0 && bytes > 0

    fun compact() = if (summary != null) this else copy(
        parts = emptyList(),
        gaps = emptyList(),
        summary = DvrTotals(parts.size, durationMs, bytes, gaps.isNotEmpty()),
    )
}

@Serializable
internal data class DvrAiring(
    val program: DvrProgram,
    val destination: DvrDestination,
    val created: Long,
    val id: String = dvrId(),
    val revision: Long = 1,
    val start: Long = program.start,
    val end: Long = program.end,
    val padding: DvrPadding? = null,
    val ruleIds: Set<String> = emptySet(),
    val independent: Boolean = true,
    val fixed: Boolean = false,
    val immediate: Boolean = false,
    val status: DvrStatus = DvrStatus.Pending,
    val issue: DvrIssue = DvrIssue.None,
    val previous: DvrProgram? = null,
    val allowSwitch: Boolean = false,
    val original: DvrProgram? = null,
    val ownPadding: DvrPadding? = null,
    val hidden: Boolean = false,
    // Retain the original file list until an explicitly confirmed deletion finishes.
    val deletionPending: Boolean = false,
    // A claimed Record now interrupted without alarm access can only be
    // continued by Android's sticky service restart before this Unix second.
    val restartUntil: Long? = null,
) {
    val pending get() = status in setOf(DvrStatus.Pending, DvrStatus.Scheduled, DvrStatus.Attention)
    val active get() = status in setOf(DvrStatus.Starting, DvrStatus.Recording, DvrStatus.Reconnecting, DvrStatus.Finishing)
    val finished get() = !pending && !active
}

@Serializable
internal data class DvrRule(
    val program: DvrProgram,
    val created: Long,
    val id: String = dvrId(),
    val weekdays: Set<Int> = (1..7).toSet(),
    @kotlinx.serialization.Required
    val zone: String = java.time.ZoneId.systemDefault().id,
    val padding: DvrPadding? = null,
    val fromMinute: Int? = null,
    val untilMinute: Int? = null,
    val through: Long? = null,
    val issue: DvrIssue = DvrIssue.None,
    val suspended: Boolean = false,
) {
    val series get() = program.guide
}

@Serializable
internal data class DvrLibrary(
    val settings: DvrSettings = DvrSettings(),
    val airings: List<DvrAiring> = emptyList(),
    val rules: List<DvrRule> = emptyList(),
    val recordings: Map<String, DvrRecording> = emptyMap(),
) {
    fun airing(id: String) = airings.find { it.id == id }
    fun replace(airing: DvrAiring) = copy(airings = airings.filterNot { it.id == airing.id } + airing)
}

// Leave five minutes for preparation and finalization under the API 35 dataSync time budget.
// Android can exhaust the shared allowance sooner if this app has already transferred data.
internal val dvrMaxSeconds get() = if (android.os.Build.VERSION.SDK_INT >= 35) 21_300L else 86_400L
