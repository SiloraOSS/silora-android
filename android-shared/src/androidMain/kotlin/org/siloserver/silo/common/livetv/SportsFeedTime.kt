package org.siloserver.silo.common.livetv

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.abs

// A network's coverage may start before tipoff. Never slide a match into a
// different listing just because the two start times are close.
internal const val SPORTS_START_SLOP = 15 * 60L

// The slot number may run directly into the clock, as in "05:13:00".
private val feedClock = Regex("""(?i)\b(\d{1,2}):(\d{2})(?!:)(?:\s*(am|pm))?\b""")
private val feedDate = Regex("""(?<![\d/:.-])(?:(\d{4})[-/])?(\d{1,2})[-/](\d{1,2})(?![\d/:.-])""")

/** Compare wall times in the feed's known zone. Never substitute the phone's
 * zone or infer it from a channel prefix. A label can omit the year or date. */
internal fun sportsFeedTime(label: String, start: Long, zone: ZoneId?): SportsTiming? {
    val date = feedDate.find(label)
    val clock = feedClock.find(label)
    val instant = Instant.ofEpochSecond(start)
    fun dateMatches(day: LocalDate): Boolean {
        if (date == null) return true
        val (year, month, number) = date.destructured
        return (year.isEmpty() || year.toInt() == day.year) &&
            month.toInt() == day.monthValue && number.toInt() == day.dayOfMonth
    }
    val local = instant.atZone(zone ?: ZoneOffset.UTC).toLocalDate()
    if (clock == null) {
        val possible = if (zone == null) -1L..1L else 0L..0L
        return SportsTiming.Unverified.takeIf { possible.any { dateMatches(local.plusDays(it)) } }
    }
    val (hour, minute, period) = clock.destructured
    val h = hour.toInt()
    val m = minute.toInt()
    if (m > 59 || h > 23 || (period.isNotEmpty() && h !in 1..12)) return null
    val hour24 = when (period.lowercase()) {
        "am" -> h % 12
        "pm" -> h % 12 + 12
        else -> h
    }
    for (offset in -1L..1L) {
        val day = local.plusDays(offset)
        if (!dateMatches(day)) continue
        val time = day.atTime(hour24, m)
        if (zone == null) {
            // Reject stale dates even allowing every civil offset, UTC-12 through UTC+14.
            val delta = time.toEpochSecond(ZoneOffset.UTC) - start
            if (delta in (-12 * 3600 - SPORTS_START_SLOP)..(14 * 3600 + SPORTS_START_SLOP)) {
                return SportsTiming.Unverified
            }
            continue
        }
        val offsets = zone.rules.getValidOffsets(time)
        if (offsets.any { abs(time.toEpochSecond(it) - start) <= SPORTS_START_SLOP }) {
            // During a fall-back the same clock reading can mean two instants.
            return if (offsets.size == 1) SportsTiming.ProviderClock else SportsTiming.Unverified
        }
    }
    return null
}
