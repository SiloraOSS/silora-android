package org.siloserver.silo.common.livetv

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.abs

private val editionYear = Regex("""\b20\d\d\b""")
private val withSeconds = Regex("""\b(\d{1,2}:\d\d):[0-5]\d\b""")
private val wholeHour = Regex("""(?i)(?<!:)\b(\d{1,2})\s*(am|pm)\b""")

// Normalize only the time used for matching. Keep the original provider name for display.
internal fun String.sportsTimeLabel() = replace(withSeconds, "$1").replace(wholeHour, "$1:00 $2")

internal fun String.matchesSportsYear(start: Long): Boolean {
    val year = editionYear.find(this)?.value?.toInt() ?: return true
    // A Dec 31 evening feed can start on Jan 1 UTC. The shared clock
    // matcher still checks any explicit calendar date in the feed's zone.
    val instant = Instant.ofEpochSecond(start)
    return year in instant.atOffset(ZoneOffset.ofHours(-12)).year..instant.atOffset(ZoneOffset.ofHours(14)).year
}

// A network's coverage may start before tipoff. Never slide a match into a
// different listing just because the two start times are close.
internal const val SPORTS_START_SLOP = 15 * 60L

// The slot number may run directly into the clock, as in "05:13:00".
internal val feedClock = Regex("""(?i)\b(\d{1,2}):(\d{2})(?!:)(?:\s*(am|pm))?\b""")
// Some event channels put "12.20 4:25 PM ET" in parentheses. Require a
// following clock for dotted dates so audio labels like 5.1 stay harmless.
internal val feedDate = Regex(
    """(?<![\d/:.-])(?:(\d{4})[-/])?(\d{1,2})(?:[-/]|\.(?=\d{2}\s+\d{1,2}:\d{2}))(\d{1,2})(?![\d/:.-])""",
)
private val zoneSuffix = Regex("""^\s*\(?(UTC|GMT|[ECPM][DS]?T)\b""", RegexOption.IGNORE_CASE)

private fun feedZone(label: String, clock: MatchResult, zone: ZoneId?): ZoneId? =
    when (zoneSuffix.find(label.substring(clock.range.last + 1))?.groupValues?.get(1)?.uppercase()) {
        "GMT", "UTC" -> ZoneOffset.UTC
        "ET" -> ZoneId.of("America/New_York")
        "CT" -> ZoneId.of("America/Chicago")
        "MT" -> ZoneId.of("America/Denver")
        "PT" -> ZoneId.of("America/Los_Angeles")
        "EDT" -> ZoneOffset.ofHours(-4)
        "EST", "CDT" -> ZoneOffset.ofHours(-5)
        "CST", "MDT" -> ZoneOffset.ofHours(-6)
        "MST", "PDT" -> ZoneOffset.ofHours(-7)
        "PST" -> ZoneOffset.ofHours(-8)
        else -> zone
    }

private fun MatchResult?.dateMatches(day: LocalDate): Boolean {
    if (this == null) return true
    val (year, month, number) = destructured
    return (year.isEmpty() || year.toInt() == day.year) &&
        month.toInt() == day.monthValue && number.toInt() == day.dayOfMonth
}

private fun MatchResult.time(): LocalTime? {
    val (hour, minute, period) = destructured
    val h = hour.toInt()
    val m = minute.toInt()
    if (m > 59 || h > 23 || (period.isNotEmpty() && h !in 1..12)) return null
    val hour24 = when (period.lowercase()) {
        "am" -> h % 12
        "pm" -> h % 12 + 12
        else -> h
    }
    return LocalTime.of(hour24, m)
}

private val writtenDate = Regex("""(?i)\b(Jan|Feb|Mar|Apr|May|Jun|Jul|Aug|Sep|Oct|Nov|Dec)\s+(\d{1,2})\s*$""")

private fun MatchResult?.matchesMonthDay(day: LocalDate): Boolean {
    if (this == null) return true
    val (month, number) = destructured
    return day.month.name.startsWith(month, ignoreCase = true) && day.dayOfMonth == number.toInt()
}

// The IPTV account zone may differ from clocks in channel names. Without
// a date, a wall time may admit two different offsets a day apart.
private fun unzonedClockDeltas(label: String, start: Long): List<Long> {
    val clock = feedClock.find(label) ?: return emptyList()
    if (feedZone(label, clock, null) != null || clock.next() != null) return emptyList()
    val time = clock.time() ?: return emptyList()
    val date = feedDate.find(label)
    val written = writtenDate.find(label.take(clock.range.first))
    val utcDay = Instant.ofEpochSecond(start).atOffset(ZoneOffset.UTC).toLocalDate()
    return (-1L..1L).mapNotNull { shift ->
        val day = utcDay.plusDays(shift)
        if (!date.dateMatches(day) || !written.matchesMonthDay(day)) null
        else day.atTime(time).toEpochSecond(ZoneOffset.UTC) - start
    }
}

// Learn from the actual guide start. Only when checking a different feed
// against kickoff do we allow the usual margin for early coverage.
internal fun observedFeedOffset(label: String, guideStart: Long): ZoneOffset? =
    unzonedClockDeltas(label, guideStart).singleOrNull {
        it in -12 * 3600L..14 * 3600L && it % 900L == 0L
    }?.let { ZoneOffset.ofTotalSeconds(it.toInt()) }

internal fun matchesPlaylistClock(label: String, start: Long, offset: ZoneOffset): Boolean =
    unzonedClockDeltas(label, start).any { abs(it - offset.totalSeconds) <= SPORTS_START_SLOP }

/** One playlist and one guide scan only. Simulcasts count as one game.
 * Mixed offsets (including a daylight saving change) leave timing unverified. */
internal class SportsClockSamples {
    private val games = mutableSetOf<String>()
    private var offset: ZoneOffset? = null
    private var mixed = false

    fun record(game: String, observed: ZoneOffset) {
        if (offset != null && offset != observed) mixed = true
        offset = observed
        if (games.size < 3) games.add(game)
    }

    fun confirmed(): ZoneOffset? = offset?.takeIf { !mixed && games.size >= 3 }
}

/** Early coverage needs the exact announced kickoff in an unambiguous zone.
 * Check both "12.20 4:25 PM ET" and "Dec 20 4:25 PM (EST)" against that instant. */
internal fun confirmsSportsStart(label: String, start: Long, zone: ZoneId?): Boolean {
    val clock = feedClock.find(label) ?: return false
    val source = feedZone(label, clock, zone) ?: return false
    val local = Instant.ofEpochSecond(start).atZone(source).toLocalDateTime()
    if (clock.time() != local.toLocalTime() || source.rules.getValidOffsets(local).size != 1) return false
    if (!feedDate.find(label).dateMatches(local.toLocalDate())) return false
    return writtenDate.find(label.take(clock.range.first)).matchesMonthDay(local.toLocalDate())
}

/** Compare wall times in the feed's known zone. Never substitute the phone's
 * zone or infer it from a channel prefix. A label can omit the year or date. */
internal fun sportsFeedTime(label: String, start: Long, zone: ZoneId?): SportsTiming? {
    val date = feedDate.find(label)
    val clock = feedClock.find(label)
    val source = if (clock != null) feedZone(label, clock, zone) else zone
    val local = Instant.ofEpochSecond(start).atZone(source ?: ZoneOffset.UTC).toLocalDate()
    if (clock == null) {
        val possible = if (source == null) -1L..1L else 0L..0L
        return SportsTiming.Unverified.takeIf { possible.any { date.dateMatches(local.plusDays(it)) } }
    }
    val time = clock.time() ?: return null
    for (offset in -1L..1L) {
        val day = local.plusDays(offset)
        if (!date.dateMatches(day)) continue
        val stamp = day.atTime(time)
        if (source == null) {
            // Reject stale dates even allowing every civil offset, UTC-12 through UTC+14.
            val delta = stamp.toEpochSecond(ZoneOffset.UTC) - start
            if (delta in (-12 * 3600 - SPORTS_START_SLOP)..(14 * 3600 + SPORTS_START_SLOP)) {
                return SportsTiming.Unverified
            }
            continue
        }
        val offsets = source.rules.getValidOffsets(stamp)
        if (offsets.any { abs(stamp.toEpochSecond(it) - start) <= SPORTS_START_SLOP }) {
            return if (offsets.size == 1) SportsTiming.ProviderClock else SportsTiming.Unverified
        }
    }
    return null
}

/** A label on a rotating event slot is evidence for Today only without a full
 * date and timezone. Preserve that uncertainty instead of guessing kickoff. */
internal fun localFeedStart(label: String, zone: ZoneId?, from: Long, until: Long, now: Long): Long? {
    val date = feedDate.find(label)
    val clock = feedClock.find(label)
    val today = now in from until until
    if (date == null && !today) return null
    val source = if (clock != null) feedZone(label, clock, zone) else zone
    val time = clock?.let { it.time() ?: return null }
    if (source == null || time == null) {
        if (!today) return null
        val first = Instant.ofEpochSecond(from).atZone(source ?: ZoneOffset.ofHours(-12)).toLocalDate()
        val last = Instant.ofEpochSecond(until - 1).atZone(source ?: ZoneOffset.ofHours(14)).toLocalDate()
        return 0L.takeIf { (0L..3L).any { n ->
            val day = first.plusDays(n)
            if (day > last || !date.dateMatches(day)) return@any false
            if (time == null) return@any true
            val wall = day.atTime(time).toEpochSecond(ZoneOffset.UTC)
            wall - 14 * 3600 < until && wall + 12 * 3600 >= from
        } }
    }
    // A bare clock can only refer to today in the source zone. Otherwise
    // "22:00" might be pulled back into this window from *yesterday*.
    val day = Instant.ofEpochSecond(if (date == null) now else from).atZone(source).toLocalDate()
    val days = if (date == null) 0L else 2L
    for (offset in 0L..days) {
        val candidate = day.plusDays(offset)
        if (!date.dateMatches(candidate)) continue
        val stamp = candidate.atTime(time)
        val hits = source.rules.getValidOffsets(stamp).map { stamp.toEpochSecond(it) }.filter { it in from until until }
        if (hits.size > 1) return 0L.takeIf { today }
        hits.singleOrNull()?.let { return it }
    }
    return null
}
