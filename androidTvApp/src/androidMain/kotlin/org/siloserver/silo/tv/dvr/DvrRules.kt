package org.siloserver.silo.tv.dvr

import java.time.DateTimeException
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

private const val REPEAT_DAYS = 14

// Preserve punctuation, years, episode numbers and teams. There are no reliable
// episode IDs or first-run flags in the guide cache.
private val whitespace = Regex("[\\s\\p{Z}]+")
internal fun DvrProgram.matchTitle() = title.trim().lowercase().replace(whitespace, " ")

internal fun DvrProgram.sameSlot(other: DvrProgram) =
    channel.same(other.channel) && start == other.start && end == other.end

internal fun DvrProgram.couldBeCorrection(other: DvrProgram) =
    channel.same(other.channel) && start < other.end && end > other.start && matchTitle() == other.matchTitle()

internal fun DvrPadding.validate() {
    require(early in 0..1440 && late in 0..1440)
}

internal fun DvrProgram.validate() {
    require(title.isNotBlank() && channel.playlist.isNotBlank() && channel.id > 0)
    require(start >= 0 && end > start && end <= 253402300799L) // through 9999-12-31
}

private fun DvrRule.zoneId() = try {
    ZoneId.of(zone)
} catch (_: DateTimeException) {
    throw IllegalArgumentException("Unknown time zone")
}

internal fun DvrRule.validate() {
    program.validate()
    padding?.validate()
    zoneId()
    require(weekdays.isNotEmpty() && weekdays.all { it in 1..7 })
    require(fromMinute == null || fromMinute in 0..1439)
    require(untilMinute == null || untilMinute in 0..1440)
    require(fromMinute == null || fromMinute != untilMinute)
}

internal fun DvrRule.matches(show: DvrProgram): Boolean {
    if (!program.channel.same(show.channel) || show.guide != series) return false
    if (!series) return true
    if (program.matchTitle() != show.matchTitle()) return false
    val start = Instant.ofEpochSecond(show.start).atZone(zoneId())
    if (start.dayOfWeek.value !in weekdays) return false
    val minute = start.hour * 60 + start.minute
    val from = fromMinute ?: 0
    val stop = untilMinute ?: 1440
    return if (from <= stop) minute in from until stop else minute >= from || minute < stop
}

internal fun DvrRule.samePattern(other: DvrRule): Boolean =
    series == other.series && weekdays == other.weekdays && zone == other.zone &&
        padding == other.padding && fromMinute == other.fromMinute && untilMinute == other.untilMinute &&
        if (series) program.channel.same(other.program.channel) && program.matchTitle() == other.program.matchTitle()
        else program.sameSlot(other.program)

// Neither advance by 86,400 seconds nor use atZone's silent spring gap adjustment.
// The first offset is the earlier instant when the clock repeats a local time.
private fun LocalDateTime.firstInstant(zone: ZoneId) =
    zone.rules.getValidOffsets(this).firstOrNull()?.let(::toEpochSecond)

internal fun DvrRule.repeatingTimes(now: Long, onSkipped: (LocalDate) -> Unit = {}): List<DvrProgram> {
    if (series || suspended) return emptyList()
    val zone = zoneId()
    val start = Instant.ofEpochSecond(program.start).atZone(zone)
    val stop = Instant.ofEpochSecond(program.end).atZone(zone)
    val days = ChronoUnit.DAYS.between(start.toLocalDate(), stop.toLocalDate())
    val today = Instant.ofEpochSecond(now).atZone(zone).toLocalDate()
    val first = maxOf(start.toLocalDate(), today)
    return buildList {
        // An overnight timer can still be due just after midnight.
        val earliest = maxOf(start.toLocalDate(), today.minusDays(minOf(1, days)))
        for (offset in 0L..ChronoUnit.DAYS.between(earliest, first) + REPEAT_DAYS) {
            val day = earliest.plusDays(offset)
            if (day.dayOfWeek.value !in weekdays) continue
            val from = day.atTime(start.toLocalTime()).firstInstant(zone)
            val until = day.plusDays(days).atTime(stop.toLocalTime()).firstInstant(zone)
            if (from == null || until == null || until <= from) {
                onSkipped(day)
            } else if (until > now) {
                add(program.copy(start = from, end = until))
            }
        }
    }
}
