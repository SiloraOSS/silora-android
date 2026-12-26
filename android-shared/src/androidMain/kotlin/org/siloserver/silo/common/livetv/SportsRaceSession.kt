package org.siloserver.silo.common.livetv

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.serialization.Serializable

/**
 * A race has no home/away sides. For a timed session [date] is the UTC page,
 * otherwise it is the advertised calendar date and must never be zone shifted.
 * The season can differ from the year of a pre-season test.
 */
@Serializable
data class RaceSession(
    val date: String,
    val season: String,
    val venue: String? = null,
    val round: String? = null,
)

internal val raceLeagues = setOf("NASCAR_CUP", "NASCAR_OREILLY", "NASCAR_TRUCK", "F1", "INDYCAR", "MOTOGP")

internal val SportsEvent.dateOnlyRace get() = race != null && start == 0L

internal fun SportsEvent.raceDay(zone: ZoneId): LocalDate =
    if (dateOnlyRace) LocalDate.parse(requireNotNull(race).date)
    else Instant.ofEpochSecond(start).atZone(zone).toLocalDate()

internal fun SportsEvent.validRace(day: LocalDate): Boolean {
    val session = race ?: return false
    return league in raceLeagues && session.date == day.toString() &&
        session.season.length == 4 && session.season.toIntOrNull() in day.year - 1..day.year + 1 &&
        (session.venue == null || session.venue.length in 1..180) &&
        (session.round == null || session.round.toIntOrNull() in 0..999) &&
        title.isNotBlank() && home == null && away == null && homeScore == null && awayScore == null &&
        period == null && clock == null && result == null && bouts.isEmpty() && segments.isEmpty() &&
        if (dateOnlyRace) end == null && status != SportsStatus.LIVE
        else start > 0 && start / 86_400 == day.toEpochDay() && (end == null || end > start)
}

// Longest phrases first. In particular, Sprint Qualifying isn't a sprint or
// normal qualifying. Practice and Free Practice are different MotoGP sessions.
internal val sessionPattern = Regex(
    """(?i)\b(?:high line and final practice|fast friday|final practice|sprint[ -]+(?:qualifying|quali|shootout)|""" +
        """sprint(?: race)?|(?:free )?practice(?:\s*\d{1,2})?|qualifying(?:\s*\d{1,2})?|quali|""" +
        """fp\s*\d{1,2}|q\s*\d{1,2}|sq|test(?:ing)?(?:\s*\d+)?(?: day \d+)?|race)\b""",
)
private val compactSession = Regex("""(fp|q|practice|qualifying|test)\s*(\d+)""")

internal fun sessionName(raw: String): String {
    val words = sportsWords(raw).replace("testing", "test")
    return when (words) {
        "sprint race" -> "sprint"
        "sq", "sprint quali", "sprint shootout" -> "sprint qualifying"
        "quali" -> "qualifying"
        else -> compactSession.replace(words) {
            val (kind, number) = it.destructured
            val name = when (kind) {
                "fp" -> "free practice"
                "q" -> "qualifying"
                else -> kind
            }
            "$name $number"
        }
    }
}

internal data class RaceTitle(val meeting: String, val session: String)

/** Split only the suffix of a schedule title. Preserve the original title
 * on the event, including sponsor names and the name of the All-Star Race. */
internal fun parseRaceTitle(title: String): RaceTitle {
    val trimmed = title.trim()
    val part = sessionPattern.findAll(trimmed).lastOrNull()
    if (part == null || part.range.last != trimmed.lastIndex || part.range.first == 0 ||
        part.value.equals("race", true)) return RaceTitle(trimmed, "race")
    val meeting = trimmed.take(part.range.first).trimEnd(' ', '-', ':', '–', '—')
    return RaceTitle(meeting, sessionName(part.value))
}

internal fun SportsEvent.raceSessionLabel() = parseRaceTitle(title).session
internal fun SportsEvent.raceMeeting() = parseRaceTitle(title).meeting
