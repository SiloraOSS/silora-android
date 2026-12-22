package org.siloserver.silo.common.livetv

import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.abs

// Both weekly shows can have the same start and special subtitle. Identify the
// broadcast, never the arena, a wrestler in the description or a match result.
private val promotion = Regex("""(?i)\b(?:AEW|All Elite Wrestling)\b""")
private val weekly = Regex("""(?i)\b(Dynamite|Collision|Rampage)\b(?:\s*#\s*(\d{1,4})\b)?""")
private val specials = listOf(
    "Worlds End", "Revolution", "Dynasty", "Double or Nothing", "All In", "Forbidden Door",
    "All Out", "WrestleDream", "Full Gear", "Grand Slam", "Fight for the Fallen", "Fyter Fest",
    "Winter Is Coming", "Holiday Bash", "Battle of the Belts", "Blood and Guts", "Beach Break",
    "Big Business", "Saturday Tailgate Brawl", "House Rules", "Fairway to Hell",
    "Brawl in the Ballpark", "Redemption",
).associateBy { sportsWords(it) }
private val specialName = Regex(specials.keys.joinToString("|", """\b(?:""", """)\b"""))
private val leadIn = Regex("""\b(zero hour|buy in)\b""")
private val preShow = Regex("""(?i)\bpre[ -]?show\b""")
private val notBroadcast = Regex("""(?i)\b(?:offline|replays?|reruns?|review|podcast|after show|media scrum|24\s*/\s*7)\b""")
private val editionYear = Regex("""\b20\d\d\b""")
private val withSeconds = Regex("""\b(\d{1,2}:\d\d):[0-5]\d\b""")
private val wholeHour = Regex("""(?i)(?<!:)\b(\d{1,2})\s*(am|pm)\b""")

// Normalize only the time used for matching. Keep the original provider name for display.
internal fun String.aewTimeLabel() = replace(withSeconds, "$1").replace(wholeHour, "$1:00 $2")

internal data class AewShow(val name: String, val episode: String?) {
    fun matches(other: AewShow) = name == other.name &&
        (episode == null || other.episode == null || episode == other.episode)

    fun localEvent(start: Long, end: Long?): SportsEvent {
        val title = "AEW $name" + (episode?.let { " #$it" } ?: "")
        return SportsEvent("local:AEW:$start:$title", "AEW", start, title, end = end, local = true)
    }
}

/** Only named, explicitly branded events may create a local listing. */
internal fun aewShow(text: String, description: String = ""): AewShow? {
    if (text.length > 320 || !promotion.containsMatchIn(text) || sportsPlaceholder(text) ||
        notBroadcast.containsMatchIn(text)) return null
    val label = text.withoutSportsBadges()
    val words = sportsWords(label).replace("wrestle dream", "wrestledream")
    val series = weekly.find(label)
    if (series?.next() != null) return null
    val name = if (series != null) {
        series.groupValues[1].lowercase().replaceFirstChar { it.uppercaseChar() }
    } else {
        val special = specialName.find(words) ?: return null
        if (special.next() != null) return null
        specials.getValue(special.value)
    }
    val suffix = when (leadIn.find(words)?.value) {
        "zero hour" -> " Zero Hour"
        "buy in" -> " Buy In"
        else -> ""
    }
    // A named Zero Hour or Buy In is a broadcast in its own right. A generic
    // pre-show is never evidence that the main event is airing.
    fun excluded(value: String) = sportsExcluded.containsMatchIn(
        if (suffix.isEmpty()) value else preShow.replace(value, ""),
    )
    if (excluded(text) || excluded(description)) return null
    return AewShow(name + suffix, series?.groupValues?.get(2)?.ifEmpty { null })
}

internal fun String.matchesAewYear(start: Long): Boolean {
    val year = editionYear.find(this)?.value?.toInt() ?: return true
    // A Dec 31 evening feed can start on Jan 1 UTC. The shared clock
    // matcher still checks any explicit calendar date in the feed's zone.
    val instant = Instant.ofEpochSecond(start)
    return year in instant.atOffset(ZoneOffset.ofHours(-12)).year..instant.atOffset(ZoneOffset.ofHours(14)).year
}

internal class AewMatcher(events: List<SportsEvent>, private val now: Long) {
    private val shows = events.filter { it.league == "AEW" }.mapNotNull { event ->
        aewShow(event.title)?.let { event to it }
    }

    fun program(program: GuideProgram, programs: List<GuideProgram>): SportsEvent? {
        if (shows.isEmpty()) return null
        val show = aewShow(program.title, program.description) ?: return null
        return shows.singleOrNull { (event, scheduled) ->
            show.matches(scheduled) && program.title.matchesAewYear(event.start) &&
                abs(event.start - program.start) <= SPORTS_START_SLOP && event.start < program.end &&
                (program.start <= event.start || programs.none { event.start in it.start until it.end })
        }?.first
    }

    fun channel(raw: String, programs: List<GuideProgram>, zone: ZoneId?): Pair<SportsEvent, SportsTiming>? {
        if (shows.isEmpty()) return null
        val show = aewShow(raw) ?: return null
        val label = raw.aewTimeLabel()
        return shows.mapNotNull { (event, scheduled) ->
            if (!show.matches(scheduled) || !raw.matchesAewYear(event.start.takeIf { it > 0 } ?: now) ||
                programs.claimsSlot(event.start) ||
                event.start <= now && programs.any { now in it.start until it.end }) return@mapNotNull null
            val timing = if (event.start == 0L) SportsTiming.Unverified else
                sportsFeedTime(label, event.start, zone) ?: return@mapNotNull null
            event to timing
        }.singleOrNull()
    }
}
