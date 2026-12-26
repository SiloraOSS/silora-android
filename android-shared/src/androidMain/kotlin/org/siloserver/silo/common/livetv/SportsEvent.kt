package org.siloserver.silo.common.livetv

import java.time.ZoneOffset
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

/** Public metadata only. No subscription identity crosses the service boundary. */
@Serializable
data class SportsParticipant(
    val name: String,
    val id: String? = null,
    val aliases: Set<String> = emptySet(),
)

@Serializable
enum class SportsStatus {
    @SerialName("scheduled") SCHEDULED,
    @SerialName("live") LIVE,
    @SerialName("delayed") DELAYED,
    @SerialName("postponed") POSTPONED,
    @SerialName("canceled") CANCELED,
    @SerialName("final") FINAL,
    @SerialName("unknown") UNKNOWN,
}

@Serializable
data class SportsBout(
    val first: SportsParticipant,
    val second: SportsParticipant,
    val segment: String? = null,
    val start: Long? = null,
    val status: SportsStatus = SportsStatus.UNKNOWN,
    val result: String? = null,
)

@Serializable
data class SportsSegment(val name: String, val start: Long? = null)

/** Unix seconds. An unknown local time or date-only race uses start = 0. */
@Serializable
data class SportsEvent(
    val id: String,
    val league: String,
    val start: Long,
    val title: String,
    val home: SportsParticipant? = null,
    val away: SportsParticipant? = null,
    val status: SportsStatus = SportsStatus.UNKNOWN,
    val end: Long? = null,
    val homeScore: Int? = null,
    val awayScore: Int? = null,
    val broadcasters: List<String> = emptyList(),
    val bouts: List<SportsBout> = emptyList(),
    val segments: List<SportsSegment> = emptyList(),
    val result: String? = null,
    // The optional clock is a reported snapshot. Never count down between updates.
    val period: String? = null,
    val clock: String? = null,
    val race: RaceSession? = null,
    @Transient val local: Boolean = false,
    // Local coverage may time a feed but cannot change the official card, lineup or status.
    @Transient val guideSegments: List<SportsSegment> = emptyList(),
)

/** The following associations are constructed entirely on the device. */
data class SportsFeed(
    val channel: LiveChannel,
    val evidence: SportsEvidence,
    val timing: SportsTiming,
    val segment: String? = null,
    val fuzzy: Boolean = false,
    // A timed broadcast is evidence about this feed, not the official race start.
    val coverageStart: Long? = null,
)

data class SportsListing(val event: SportsEvent, val feeds: List<SportsFeed>)

internal data class SportsSchedule(
    val listings: List<SportsListing>,
    val complete: Boolean,
    // Also keep adjacent fixtures and unlisted games. A hidden second game
    // or a main card on another station can disqualify an untimed feed.
    val evidence: List<SportsEvent> = emptyList(),
    // First known time when the same inputs could produce different feeds.
    val nextChange: Long = Long.MAX_VALUE,
    val playlistOffsets: Map<String, ZoneOffset> = emptyMap(),
)
