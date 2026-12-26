package org.siloserver.silo.common.livetv

// Provider labels can contain results before the viewer has even opened a card.
// Keep unmodified names for local matching. Only the display model is scrubbed.
private val scoreLine = Regex(
    """(?i)(?<![\d/])\d{1,3}\s*(?:[-–—×]\s*\d{1,3}(?!\d)|:\s*\d{1,3}(?!\d|\s*(?:[ap]\.?m|[ecmp][ds]?t|utc)\b))""",
)
private val winner = Regex("""(?i)[(\[]\s*W\s*[)\]]""")
private val fighterMark = Regex("""(?i)\s*[(\[]\s*[WLD]\s*[)\]]""")
// Strip result tags from fighter identities, including a single winner marker.
// A (W) on a team name can indicate women's competition and must remain intact.
internal fun String.fighterDisplayName() = replace(fighterMark, "").trim()

private val sideScore = Regex(
    """(?i)[(\[]\s*(?:L|D|\d{1,3})\s*[)\]]|(?<![\d:])\d{1,3}(?:,|\s*/|\s+vs?\.?|\s+@|\s+at)?\s+\p{L}[^,]*?\s+\d{1,3}\b""",
)
// Split scoreboards can place the separator between the first score
// and the second team. A trailing channel date or clock is not a score.
private val splitScore = Regex(
    """(?<![\p{L}\d:])\d{1,3}\s*[-–—·•|:]\s*(?:\d{1,2})?\p{L}[^,|\n]{0,72}?\s+\d{1,3}\b(?![:/-]\d)""",
)
private val fightDecision = Regex("""(?i)\bUD\b""")
private val suffixScore = Regex("""\s+\d{1,3}\s*[-–—:×]\s*\d{1,3}\s*$""")
// SD and MD also identify channel quality and station locations. A decision
// needs context, not just an abbreviation at the end of a station's name.
private val outcomeWord = Regex(
    """(?i)\b(?:def(?:eated|eats|eat)?\.?|beat(?:en|s)?|won|winner|wins?(?!\s+sports\b)|loss|lost|loses?|victory|victorious|""" +
        """draw|knocks?|knocked|knock[- ]?out|t?k\.?o\.?(?:s|['’]?d)?|submission|submit(?:s|ted|ting)?|decision|DQ|""" +
        """(?:by|via)\s+[USM]D|[USM]D(?=\s*(?:\d|\)|\]|over\b))|""" +
        """outpoints?|outpointed|armbar|chok(?:e[sd]?|ing)|taps? out|disqualifi(?:ed|cation)|prevails?|triumphs?|""" +
        """stoppage|finish(?:es|ed)?|round\s*\d+|r(?:nd)?\.?\s*\d+|result(?:s)?|no contest|""" +
        """retains?|champion|eliminated|advances?|penalt(?:y|ies)|walk[- ]?off|shutout|stuns?|stops?)\b""",
)
internal fun sportsOutcome(label: String): Boolean {
    if (outcomeWord.containsMatchIn(label) || sideScore.containsMatchIn(label) ||
        raceResult.containsMatchIn(label)) return true
    if (splitScore.findAll(label).any {
            !explicitPair.containsMatchIn(it.value) && !sportsLeagueLabel.containsMatchIn(it.value)
        }) return true
    if (fightDecision.containsMatchIn(label) && fightTag.containsMatchIn(label)) return true
    // A single winner marker can appear without an accompanying loss.
    // Keep paired women's team labels such as City (W) vs United (W).
    if (('(' in label || '[' in label) && winner.findAll(label).singleOrNull() != null &&
        (fightTag.containsMatchIn(label) || explicitPair.containsMatchIn(label))) return true
    if (!scoreLine.containsMatchIn(label)) return false
    // Numbered feeds frequently read "06: 13:00 Giants vs Patriots".
    // Only strip an actual clock before the pairing, never the score after it.
    val pairing = explicitPair.find(label) ?: return true
    val before = label.take(pairing.range.first)
    // A clock has a team name between it and "vs". "City 14:13 vs United" does not.
    val clean = feedClock.replace(before) {
        if (before.drop(it.range.last + 1).any(Char::isLetter)) " " else it.value
    } + label.drop(pairing.range.first)
    return scoreLine.containsMatchIn(clean)
}

// “Round 2”, “Formula 1” and “Daytona 500” can all be part of the same
// race listing. Team score and fight round patterns would hide the meeting.
private val raceRound = Regex("""(?i)\b(?:round|r(?:nd)?\.?)\s*\d+\b""")
private val raceResult = Regex("""(?i)\b(?:podium|fastest lap|takes? pole|on pole|classification|championship leader)\b""")
internal fun raceOutcome(label: String) = outcomeWord.containsMatchIn(raceRound.replace(label, "")) ||
    winner.containsMatchIn(label) || raceResult.containsMatchIn(label)

/** Numbered feeds can end with a date indistinguishable from a score. Keep the useful prefix. */
internal fun String.sportsChannelLabel(fallback: String, racing: Boolean = false): String {
    if (racing) return if (raceOutcome(this)) fallback else this
    if (!sportsOutcome(this)) return this
    val prefix = replace(suffixScore, "").trimEnd()
    return if (prefix.isNotEmpty() && prefix != this && !sportsOutcome(prefix)) prefix else fallback
}

// An excerpt can still disclose who won even after stripping a trailing score.
fun String.sportsDescription(hideScores: Boolean) = if (hideScores && sportsOutcome(this)) "" else this

/** The full event, aliases and raw result fields never become semantics or search text. */
internal fun SportsEvent.safeTitle(): String {
    // The localized session name is prepended separately in SportsPresentation.
    if (race != null) {
        return raceMeeting().takeIf { it.isNotBlank() && !raceOutcome(it) }
            ?: race.venue?.takeIf { it.isNotBlank() && !raceOutcome(it) }
            ?: sportsLeagues[league]?.name ?: league
    }
    // A late substitution can leave an obsolete headliner in the card title.
    val removedPair = isFight && bouts.any { !it.onCard } &&
        fightLabel(title, league)?.let { it.pair != null && !SportsFightCard(this).matches(it) } == true
    if (!removedPair && !sportsOutcome(title)) return title
    if (!isFight) {
        val names = listOfNotNull(away?.name, home?.name).filterNot(::sportsOutcome)
        if (names.size == 2) return names.joinToString(" vs ")
    }
    // Preserve the promotion and number when the rest names a winner.
    return fightLabel(title, league)?.number ?: sportsLeagues[league]?.name ?: league
}

// Results feeds can list winners first. When hiding outcomes, order both
// names independently of the result, and omit prose and round descriptions.
internal fun SportsBout.presentation(hidden: Boolean, clock: (Long) -> String): String {
    val names = listOf(first.name, second.name)
    val participants = if (hidden) names.map { it.fighterDisplayName() }
        .filter { it.isNotBlank() && !sportsOutcome(it) }.sorted() else names
    return listOfNotNull(
        segment?.takeUnless { sportsOutcome(it) },
        participants.joinToString(" vs ").takeIf { participants.size == 2 },
        start?.takeIf { it > 0L }?.let(clock),
        result?.takeIf { !hidden && status == SportsStatus.FINAL && it.isNotBlank() },
    ).joinToString(" · ")
}

internal fun SportsEvent.visibleScore(): String? {
    if (race != null) return null
    if (status != SportsStatus.LIVE && status != SportsStatus.FINAL) return null
    if (isFight) return result?.takeIf { it.isNotBlank() }
    if (homeScore == null || awayScore == null || homeScore < 0 || awayScore < 0) return null
    val first = home?.name ?: return null
    val second = away?.name ?: return null
    // Local providers often use “away at home” while schedules use “home vs away”.
    val display = safeTitle()
    val homeFirst = display.startsWith(first, ignoreCase = true)
    val awayFirst = display.startsWith(second, ignoreCase = true)
    if (awayFirst && (!homeFirst || second.length > first.length)) return "$awayScore – $homeScore"
    if (homeFirst) return "$homeScore – $awayScore"
    return "$second $awayScore · $first $homeScore"
}
