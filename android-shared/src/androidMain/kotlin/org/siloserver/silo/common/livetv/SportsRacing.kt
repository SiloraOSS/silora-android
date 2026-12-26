package org.siloserver.silo.common.livetv

import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.abs
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

private const val RACE_LEAD_SECONDS = 90 * 60L
private val nonSession = Regex(
    """(?i)\b(?:replays?|reruns?|repeats?|offline|review|podcast|interviews?|warm[ -]?up|""" +
        """pre[ -]?race|post[ -]?race|race[ -]?day|race hub|press conference|news|practice recap|""" +
        """qualifying highlights|magazine|grid walk|race reaction|drivers? parade|race rewind|24\s*/\s*7)\b""",
)
private val timeZoneText = Regex("""(?i)^\s*\(?(?:[CEPM][DS]?T|UTC|GMT)\b""")
private val sessionSeparator = Regex("""\b(?:and|then|plus)\b""")
private val numberedRace = Regex("""\b\d{3}\b""")
private val bareName = Regex("""(?:live|event|race|tba|tbd|special|racing|channel|feed|nascar|sports|motorsports?|\d+)(?: \d+)?""")
private val spaceRun = Regex(" +")
private val weakTime = Regex("""\b(?:am|pm|utc|et|gmt)\b""")
private val namedRace = Regex("""\b(?:daytona 500|indy 500|indianapolis 500)\b""")

private val raceSponsor = Regex("""(?i)\bstraight talk wireless\b""")
private fun excludedRace(value: String) = sportsPlaceholder(value) ||
    sportsExcluded.containsMatchIn(raceSponsor.replace(value, "")) || nonSession.containsMatchIn(value)

private fun String.withoutRaceClock(): String {
    val label = sportsTimeLabel()
    val clock = feedClock.find(label)
    val noTime = if (clock == null) label else
        label.take(clock.range.first) + " " + label.substring(clock.range.last + 1).replaceFirst(timeZoneText, " ")
    return feedDate.replace(noTime, " ")
}

private fun SportsEvent.meeting(): String =
    meetingKey(raceBody(raceWords(raceMeeting().removePrefix("[TEST] ")), league))

private fun SportsEvent.session() = sessionKey(league, raceSessionLabel())

internal fun SportsEvent.raceHint() = "$league:${session()}"

internal fun SportsEvent.sameRace(other: SportsEvent, suppress: Boolean = false): Boolean {
    if (race == null || other.race == null || league != other.league || session() != other.session()) return false
    val a = meeting()
    val b = other.meeting()
    if (a != b && a != other.race.venue?.let(::raceWords) && b != race.venue?.let(::raceWords)) return false
    if (dateOnlyRace || other.dateOnlyRace) {
        val date = if (dateOnlyRace) race.date else other.race.date
        val timed = if (dateOnlyRace) other else this
        return date == timed.race?.date || (!timed.dateOnlyRace && date == timed.raceDay(ZoneId.systemDefault()).toString())
    }
    // Don't resurrect off-time showings of this same session as new local
    // races. Two different sessions at the same track still have different keys.
    val difference = abs(start - other.start)
    if (suppress) return difference <= 12 * 3600L
    val early = if (start < other.start) this else other
    return difference <= SPORTS_START_SLOP || early.local && difference <= RACE_LEAD_SECONDS &&
        maxOf(start, other.start) < (early.end ?: 0)
}

private data class RaceLabel(
    val series: String?,
    val meeting: String,
    val sessions: List<String>,
    val explicit: Boolean,
    val original: String,
) {
    fun local(start: Long, end: Long?): SportsEvent? {
        if (series == null || sessions.size != 1 || meeting.length < 3 || !meeting.any(Char::isLetter) ||
            bareName.matches(meeting) || weakTime.containsMatchIn(meeting)) return null
        // An explicit, timed race or named session can stand on its own.
        // A network, title sponsor or commentator on a branded channel cannot.
        val words = raceWords(original)
        if (!explicit && !numberedRace.containsMatchIn(meeting) && "grand prix" !in words &&
            !words.endsWith(" gp") && "all star" !in meeting && "duel" !in meeting && "clash" !in meeting) return null
        val date = Instant.ofEpochSecond(start).atOffset(ZoneOffset.UTC).toLocalDate()
        val session = sessions.single()
        val name = meeting.split(' ').joinToString(" ") {
            when (it) {
                "gp", "usa" -> it.uppercase()
                else -> it.replaceFirstChar(Char::uppercase)
            }
        }
        val title = if (session == "race") name else "$name $session"
        return SportsEvent("local:$series:$start:$title", series, start, title, end = end, local = true,
            race = RaceSession(date.toString(), date.year.toString()))
    }
}

private fun raceLabel(raw: String, channel: String, group: String): RaceLabel? {
    if (raw.isBlank() || raw.length > 320 || excludedRace(raw)) return null
    val words = raceWords(raw.withoutSportsBadges().withoutRaceClock())
    val hints = listOfNotNull(raceSeries(words, "$channel $group"),
        raceSeries(channel, "$group $words"), raceSeries(group, "$channel $words"))
        .distinct()
    if (RACE_CONFLICT in hints || hints.size > 1) return null
    val series = hints.firstOrNull()
    val body = raceBody(words, series)
    if (body.isEmpty() || bareName.matches(body) && body != "race") return null
    val parts = sessionPattern.findAll(body).toList()
    val sessions = parts.map { sessionKey(series, sessionName(it.value)) }.ifEmpty { listOf("race") }
    if (sessions.size > 1 && (!sessionSeparator.containsMatchIn(body) || sessions.distinct().size != sessions.size)) return null
    val meeting = if (parts.isEmpty()) body else sessionPattern.replace(body, " ")
        .let { if (parts.size > 1) sessionSeparator.replace(it, " ") else it }
        .trim().removePrefix("at ").replace(spaceRun, " ")
    if (series == null && (meeting.isEmpty() || parts.isEmpty() && !numberedRace.containsMatchIn(meeting) &&
            "grand prix" !in meeting && !meeting.endsWith(" gp"))) return null
    return RaceLabel(series, meeting, sessions, parts.isNotEmpty(), raw)
}

private class ScheduledRace(val event: SportsEvent) {
    val key = event.meeting()
    val kind = event.session()
    private val venue = event.race?.venue?.let(::raceWords)

    fun accepts(label: RaceLabel, session: String, start: Long, end: Long?): Boolean {
        if (event.league != (label.series ?: event.league) || sessionKey(event.league, session) != kind) return false
        val name = meetingKey(label.meeting)
        val unqualified = label.series == null
        if (unqualified && (name.length < 4 || !label.explicit && !numberedRace.containsMatchIn(name) &&
                "grand prix" !in label.meeting && !label.meeting.endsWith(" gp"))) return false
        if (name.isEmpty()) {
            // "F1 FP2" needs a unique, exactly timed practice. "Race" alone
            // and unconfirmed starts never establish a particular meeting.
            if (event.dateOnlyRace || kind == "race" || unqualified) return false
        } else if (name != key && name != venue) return false
        if (!label.original.matchesSportsYear(start)) return false
        if (event.dateOnlyRace) {
            if (name.isEmpty() || name != key || label.sessions.size > 1 || unqualified && !namedRace.containsMatchIn(name)) return false
            val date = event.race!!.date
            val instant = Instant.ofEpochSecond(start)
            return date == instant.atOffset(ZoneOffset.UTC).toLocalDate().toString() ||
                date == instant.atZone(ZoneId.systemDefault()).toLocalDate().toString()
        }
        // Two local listings can have different lead-ins. Neither time
        // is official, so overlapping windows must work in either order.
        if (event.local && name.isNotEmpty() && start > event.start && start < (event.end ?: 0) &&
            start - event.start <= RACE_LEAD_SECONDS) return true
        if (abs(event.start - start) <= SPORTS_START_SLOP) return end == null || end > event.start
        return end != null && name.isNotEmpty() && event.start in start until end && event.start - start <= RACE_LEAD_SECONDS
    }
}

private data class RaceBroadcast(
    val channel: LiveChannel,
    val label: RaceLabel,
    val start: Long,
    val end: Long?,
    val programs: List<GuideProgram>,
) {
    fun conflictsWith(event: SportsEvent): Boolean {
        if (event.dateOnlyRace || event.local) return false
        if (end == null) return programs.claimsSlot(event.start)
        return start > event.start && programs.any { event.start in it.start until it.end }
    }
}

/** Collect broadcast evidence during the normal catalog pass. Only link it
 * after all scheduled and local sessions are known, including cancellations. */
internal class RacingScan(
    events: List<SportsEvent>,
    private val from: Long,
    private val until: Long,
    private val now: Long,
    private val groups: Map<String, Map<String, String>>,
) {
    private val words = RaceWords(events)
    private val broadcasts = mutableListOf<RaceBroadcast>()
    private val known = events.filter { it.race != null }.map(::ScheduledRace)
    val candidates = linkedSetOf<SportsEvent>()
    var nextChange: Long = Long.MAX_VALUE
        private set

    fun plausible(label: String) = words.possible(label)

    private fun observe(row: RaceBroadcast) {
        broadcasts.add(row)
        if (row.start > now) nextChange = minOf(nextChange, row.start)
        if (row.end != null && row.end > now) nextChange = minOf(nextChange, row.end)
        val label = row.label
        if (label.sessions.size != 1 || label.series == null || !label.original.matchesSportsYear(row.start)) return
        if (known.any { it.accepts(label, label.sessions.single(), row.start, row.end) }) return
        val local = label.local(row.start, row.end) ?: return
        if (row.start in from until until && row.end?.let { it > now } != false) candidates.add(local)
    }

    fun visit(channel: LiveChannel, programs: List<GuideProgram>, zone: ZoneId?) {
        val raw = channel.providerName
        val category = groups[channel.playlist]?.get(channel.groupId).orEmpty()
        val possible = plausible(raw) || plausible(category)
        if (!possible && programs.none { plausible(it.title) }) return
        if (excludedRace(raw) || category.isNotBlank() && excludedRace(category)) return
        val group = raceWords(category)
        val name = raceWords(raw)
        for (program in programs) {
            if (program.end <= now || !plausible(program.title) && !possible || excludedRace(program.description)) continue
            val label = raceLabel(program.title, name, group) ?: continue
            observe(RaceBroadcast(channel, label, program.start, program.end, programs))
        }
        if (!possible) return
        val timed = raw.sportsTimeLabel()
        if (!feedClock.containsMatchIn(timed)) return
        val start = localFeedStart(timed, zone, from, until, now)?.takeIf { it > 0 } ?: return
        if (programs.claimsSlot(start) || start <= now && programs.any { now in it.start until it.end }) return
        val label = raceLabel(raw, "", group) ?: return
        observe(RaceBroadcast(channel, label, start, null, programs))
    }

    suspend fun match(events: List<SportsEvent>, add: (String, SportsFeed) -> Unit) {
        if (broadcasts.isEmpty()) return
        val races = events.filter { it.race != null }.map(::ScheduledRace)
        for (broadcast in broadcasts) {
            val (channel, label, start, end) = broadcast
            currentCoroutineContext().ensureActive()
            val matches = label.sessions.mapNotNull { key ->
                races.singleOrNull { it.accepts(label, key, start, end) }?.event
            }
            if (matches.size != label.sessions.size || matches.any(broadcast::conflictsWith)) continue
            for (event in matches) {
                val evidence = if (end == null) SportsEvidence.EventChannel else SportsEvidence.GuideTitle
                val timing = if (end == null) SportsTiming.ProviderClock else SportsTiming.GuideStart
                add(event.id, SportsFeed(channel, evidence, timing, coverageStart = start))
            }
        }
    }
}
