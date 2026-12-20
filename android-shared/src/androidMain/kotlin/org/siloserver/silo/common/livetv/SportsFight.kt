package org.siloserver.silo.common.livetv

import java.time.ZoneId
import kotlin.math.abs

// A numbered card is identified by promotion *and* series. "UFC 266" and
// "UFC Fight Night 266" are different cards. A numbered PPV slot is neither.
private val cardNumber = Regex(
    """(?i)\b(UFC(?:\s+(?:Fight Night|FN|Freedom))?|(?:Zuffa|U-Next|Top Rank|Matchroom|Golden Boy) Boxing)\s*#?\s*([1-9]\d{0,2})\b(?![:/]\d)""",
)
internal val fightTag = Regex("""(?i)\b(?:UFC(?:\s+(?:Fight Night|FN))?|boxing|PBC|Matchroom|Top Rank|Golden Boy)\b""")
// A run of plain numbered slots on one playlist is a channel bank, not
// a run of simultaneous cards. Keep isolated numbers when offline.
private val emptyFightSlot = Regex(
    """(?i)\s*UFC\s*(\d{1,3})\s*(?:[FU]?HD|4K|\|\s*\d{1,2}:\d\d\s*(?:[AP]M)?)?\s*""",
)
// "UFC 24:" reserves a stream. Its event, if present, follows
// the separator. Keep the number in "UFC 324: Main Card".
private val fightSlotPrefix = Regex("""(?i)^\s*UFC\s*\d{1,3}\s*[:|–-]\s*(?=UFC\b|$)""")
private val fightSegment = Regex(
    """(?i)\b(early prelim(?:s|inaries)?|prelim(?:s|inaries|inary card)?|under ?card|main card)\b""",
)
internal const val FIGHT_WINDOW = 8 * 3600L

private fun segmentName(text: String): String? = when (fightSegment.find(text)?.value?.lowercase()?.take(3)) {
    "ear" -> "Early prelims"
    "pre" -> "Prelims"
    "und" -> "Undercard"
    "mai" -> "Main card"
    else -> null
}

/** An event can have several overlapping feed labels. Expose an actual
 * segment time only when the source gives one unambiguous instant. */
internal fun SportsEvent.segmentStart(label: String): Long? {
    val wanted = segmentName(label) ?: return null
    fun List<SportsSegment>.starts() = mapNotNull { segment ->
        segment.start?.takeIf { it > 0 && segmentName(segment.name) == wanted }
    }.distinct()
    return segments.starts().ifEmpty { guideSegments.starts() }.singleOrNull()
}

private fun segmentOrder(segment: String) = when (segment) {
    "Early prelims" -> 0
    "Prelims", "Undercard" -> 1
    "Main card" -> 2
    else -> -1
}

private fun cardName(number: MatchResult): String {
    val (series, id) = number.destructured
    val title = when (series.uppercase()) {
        "UFC FN", "UFC FIGHT NIGHT" -> "UFC Fight Night"
        "UFC FREEDOM" -> "UFC Freedom"
        "UFC" -> "UFC"
        else -> series
    }
    return "$title $id"
}

/** A bare pair can corroborate an announced bout. To discover a new local
 * card we also require a promotion, a fight series or a boxing label. */
internal data class FightLabel(
    val league: String?,
    val number: String?,
    val pair: Pair<SportsParticipant, SportsParticipant>?,
    val segment: String?,
    val named: String? = null,
) {
    fun localEvent(start: Long, end: Long?): SportsEvent? {
        // An unnumbered title alone can also be the permanent channel name.
        // Only timed guide coverage can introduce one without a public slate.
        if (league == null || named != null && end == null) return null
        val title = number ?: named ?: if (league == "UFC") "UFC Fight Night" else "Boxing"
        val names = pair?.let { "${it.first.name} vs ${it.second.name}" }
        val key = sportsWords(number ?: named ?: checkNotNull(names))
        return SportsEvent(
            "local:$league:$start:$key", league, start, listOfNotNull(title, names).joinToString(": "),
            end = end, segments = listOfNotNull(segment?.let { SportsSegment(it, start.takeIf { it > 0 }) }),
            bouts = listOfNotNull(pair?.let { SportsBout(it.first, it.second) }), local = true,
        )
    }
}

private val fightTitle = Regex("""[\p{L}][\p{L} '-]{3,70}""")
private val genericTitleWords = setOf(
    "boxing", "ufc", "card", "night", "fight", "fights", "main", "live", "ppv", "championship", "world",
    "sports", "network", "channel", "coverage", "show", "the", "event", "special", "tonight",
)

private fun namedCard(text: String, tag: MatchResult): String? {
    val after = text.substring(tag.range.last + 1).trimStart()
    if (!after.startsWith(':')) return null
    val name = fightSegment.replace(after.drop(1), "").trim(' ', '•', '·')
    if (!fightTitle.matches(name)) return null
    if (sportsWords(name).split(' ').count { it.length > 2 && it !in genericTitleWords } < 2) return null
    return tag.value + ": " + name
}

internal fun fightLabel(text: String, hint: String? = null): FightLabel? {
    if (text.length > 320 || sportsExcluded.containsMatchIn(text)) return null
    val offset = fightSlotPrefix.find(text)?.value?.length ?: 0
    if (offset == text.length) return null
    val number = cardNumber.find(text, offset)
    if (number?.next() != null) return null
    val tag = number ?: fightTag.find(text, offset)
    val league = when {
        tag != null -> if (tag.value.startsWith("UFC", true)) "UFC" else "BOXING"
        hint == "UFC" || hint == "BOXING" -> hint
        sportsCompetition(text) != null -> return null
        else -> null
    }
    val body = if (tag == null) text else text.substring(tag.range.last + 1).trimStart(':', '|', '-', '•', '·', ' ')
    val pair = if (possibleEvent(body)) localPair(body) else null
    val named = if (number == null && pair == null && tag != null) namedCard(text, tag) else null
    if (number == null && pair == null && named == null) return null
    // A card number alone cannot rescue an explicit but malformed pair.
    if (pair == null && pairSeparator.containsMatchIn(body)) return null
    return FightLabel(league, number?.let(::cardName), pair, segmentName(text), named)
}

internal class NumberedFightSlots {
    private val byPlaylist = mutableMapOf<String, MutableMap<Int, SportsEvent>>()

    fun collect(channel: LiveChannel, start: Long): Boolean {
        val label = channel.providerName
        val match = emptyFightSlot.matchEntire(label) ?: return false
        val event = fightLabel(label)?.localEvent(start, null) ?: return true
        byPlaylist.getOrPut(channel.playlist) { mutableMapOf() }[match.groupValues[1].toInt()] = event
        return true
    }

    fun isolatedCards() = byPlaylist.values.flatMap { slots ->
        slots.filterKeys { n ->
            !((n - 2)..n).any { it in slots && it + 1 in slots && it + 2 in slots }
        }.values
    }
}

/** Parse common listing text only once across discovery and matching.
 * A numbered channel can supply a missing segment, but only on its own row. */
internal class FightLabels {
    private val labels = hashMapOf<String, FightLabel?>()
    private val programs = hashMapOf<Pair<String, String>, FightLabel?>()

    fun label(text: String): FightLabel? {
        if (text.length > 320 || !possibleEvent(text)) return null
        if (text in labels) return labels[text]
        return fightLabel(text).also { if (labels.size < 1_024) labels[text] = it }
    }

    fun guide(program: GuideProgram, raw: String): FightLabel? {
        if (!possibleEvent(program.title)) return null
        val key = program.title to program.description
        val parsed = if (key in programs) programs[key] else parse(program).also {
            if (programs.size < 4_096) programs[key] = it
        }
        if (parsed?.number == null || parsed.segment != null) return parsed
        val provider = label(raw)
        return if (provider?.segment != null && parsed.number.equals(provider.number, true)) {
            parsed.copy(segment = provider.segment)
        } else parsed
    }

    private fun parse(program: GuideProgram): FightLabel? {
        val tagged = fightTag.containsMatchIn(program.title)
        if (!tagged && !pairSeparator.containsMatchIn(program.title)) return null
        val title = label(program.title)
        if (title == null && (!tagged || pairSeparator.containsMatchIn(program.title))) return null
        if (sportsExcluded.containsMatchIn(program.title) || sportsExcluded.containsMatchIn(program.description)) return null
        val description = program.description.takeIf { possibleEvent(it) }?.let {
            fightLabel(it, title?.league ?: sportsCompetition(program.title))
        }
        val label = title ?: description ?: return null
        if (label.number != null && description?.number != null && !label.number.equals(description.number, true)) return null
        return label.copy(
            pair = label.pair ?: description?.pair,
            segment = segmentName(program.title) ?: segmentName(program.description),
        )
    }
}

internal val SportsEvent.isFight get() = league == "UFC" || league == "BOXING"

internal val SportsBout.onCard: Boolean
    get() = status != SportsStatus.CANCELED && status != SportsStatus.POSTPONED

internal class SportsFightCard(val event: SportsEvent) {
    private val label = fightLabel(event.title, event.league)
    val number = label?.number
    private val named = label?.named?.let(::sportsWords)
    private val pairs = event.bouts.map { it.first.asTeam(event.league) to it.second.asTeam(event.league) }
    private val headliner = label?.pair?.let { it.first.asTeam(event.league) to it.second.asTeam(event.league) }
    // A current XMLTV program can differ from another station's coverage.
    // A name-only slot has no such clock, so use confirmed cross-channel times.
    val channel = FightTimes(event)
    val program = if (event.guideSegments.isEmpty()) channel else FightTimes(event.copy(guideSegments = emptyList()))

    fun index(visit: (String) -> Unit) {
        for ((left, right) in pairs + listOfNotNull(headliner)) {
            for (team in listOf(left, right)) {
                for (name in team.aliases + team.name) visit(sportsWords(name))
            }
        }
    }

    private fun matchingPair(raw: Pair<SportsParticipant, SportsParticipant>): Boolean {
        val (left, right) = raw.first.asTeam(event.league) to raw.second.asTeam(event.league)
        fun Pair<SportsTeam, SportsTeam>.same() =
            first.matches(left) && second.matches(right) || first.matches(right) && second.matches(left)
        val matches = pairs.indices.filter { pairs[it].same() }
        if (matches.isNotEmpty()) return matches.size == 1 && event.bouts[matches.single()].onCard
        return headliner?.same() == true
    }

    fun matches(label: FightLabel): Boolean {
        if (label.league != null && label.league != event.league) return false
        if (label.number != null && !label.number.equals(number, ignoreCase = true)) return false
        if (label.named != null) return sportsWords(label.named) == named &&
            (label.pair == null || matchingPair(label.pair))
        // Never show an old opponent after a replacement, even on a numbered card.
        if (headliner == null && pairs.isEmpty()) return label.number != null && label.pair == null
        return label.pair?.let(::matchingPair) ?: (label.number != null)
    }
}

internal class FightTimes(private val event: SportsEvent) {
    private val starts = (event.segments + event.guideSegments).mapNotNull { segmentName(it.name) }.distinct()
        .mapNotNull { key -> event.segmentStart(key)?.let { key to it } }.toMap()

    fun anchor(segment: String?): Long = starts[segment] ?: event.start

    // A live card can still have a future main feed. Use that segment's
    // confirmed clock before falling back to the overall broadcast status.
    fun started(segment: String?, now: Long) = starts[segment]?.let { it <= now }
        ?: (event.start <= now || event.status == SportsStatus.LIVE)

    fun ended(segment: String?, now: Long): Boolean {
        if (segment == null) return false
        // An out-of-order prelim listing must never end the main card.
        return starts.any { (name, at) -> at <= now && segmentOrder(name) > segmentOrder(segment) }
    }

    fun covers(start: Long, segment: String?): Boolean {
        val tolerance = if (segment != null && segment !in starts) FIGHT_WINDOW else SPORTS_START_SLOP
        return abs(anchor(segment) - start) <= tolerance
    }
}

// A local event needs a literal promotion tag or an explicit pair.
// Matching already-known teams also allows punctuation such as a dash.
private val eventTerms = SportsWordFilter(literal = true).also { words ->
    for (token in listOf("ufc", "boxing", "pbc", "matchroom", "top", "golden", "v", "vs", "versus", "at")) {
        words.add(token)
    }
}

internal fun possibleEvent(text: String) = '@' in text || eventTerms.possible(text)

/** Match the broadcast (or its named segment), never a particular live bout. */
internal class FightMatcher(
    events: List<SportsEvent>,
    private val now: Long,
    private val labels: FightLabels = FightLabels(),
) {
    private val cards = events.filter { it.isFight }.map(::SportsFightCard)
    private val byNumber = cards.mapNotNull { card -> card.number?.lowercase()?.let { it to card } }
        .groupBy({ it.first }, { it.second })
    private val byFighter = hashMapOf<String, MutableList<SportsFightCard>>()

    init {
        for (card in cards) card.index { name ->
            val matches = byFighter.getOrPut(name) { mutableListOf() }
            if (matches.lastOrNull() !== card) matches.add(card)
        }
    }

    private val choices = hashMapOf<FightLabel, List<SportsFightCard>>()

    // Boxing and UFC currently use the same fighter aliases. The index
    // shortlists only. An exact opponent check still decides every match.
    private fun fighterCards(person: SportsParticipant, league: String?): Set<SportsFightCard> {
        val fighter = person.asTeam(league ?: "UFC")
        val found = hashSetOf<SportsFightCard>()
        for (key in fighter.aliases + fighter.name) found.addAll(byFighter[sportsWords(key)].orEmpty())
        return found
    }

    private fun candidates(label: FightLabel): List<SportsFightCard> {
        choices[label]?.let { return it }
        val pool = when {
            label.number != null -> byNumber[label.number.lowercase()].orEmpty()
            label.pair != null -> fighterCards(label.pair.first, label.league)
                .intersect(fighterCards(label.pair.second, label.league))
            else -> cards
        }
        return pool.filter { it.matches(label) }.also { if (choices.size < 512 && it.size <= 32) choices[label] = it }
    }

    fun program(raw: String, program: GuideProgram, listings: List<GuideProgram>): Pair<SportsEvent, FightLabel>? {
        if (cards.isEmpty() || program.end <= now) return null
        val label = labels.guide(program, raw) ?: return null
        val match = candidates(label).singleOrNull { it.program.covers(program.start, label.segment) } ?: return null
        if (match.program.ended(label.segment, now)) return null
        val anchor = match.program.anchor(label.segment)
        if (program.start > anchor && program.start - anchor <= SPORTS_START_SLOP &&
            listings.any { anchor in it.start until it.end }) return null
        return match.event to label
    }

    fun channel(
        raw: String,
        programs: List<GuideProgram>,
        zone: ZoneId?,
        feedStart: Long?,
    ): Pair<SportsEvent, SportsTiming>? {
        if (cards.isEmpty()) return null
        val label = labels.label(raw) ?: return null
        if (label.named != null && (feedStart == null || feedStart == 0L)) return null
        val hits = candidates(label).mapNotNull { card ->
            val anchor = card.channel.anchor(label.segment)
            if (card.channel.ended(label.segment, now) || programs.claimsSlot(anchor)) return@mapNotNull null
            if (card.channel.started(label.segment, now) && programs.any { now in it.start until it.end }) {
                return@mapNotNull null
            }
            if (programs.any { row ->
                row.end <= now && labels.guide(row, raw)?.let { it.segment == label.segment && card.matches(it) } == true
            }) return@mapNotNull null
            val timing = when {
                anchor == 0L -> if (feedStart == null) null else SportsTiming.Unverified
                else -> sportsFeedTime(raw, anchor, zone)
                    ?: SportsTiming.Unverified.takeIf { feedStart != null && card.channel.covers(feedStart, label.segment) }
            }
            timing?.let { card.event to it }
        }
        return hits.singleOrNull()
    }
}
