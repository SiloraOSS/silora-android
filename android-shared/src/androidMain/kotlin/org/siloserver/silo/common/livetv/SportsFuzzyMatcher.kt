package org.siloserver.silo.common.livetv

import java.time.ZoneId
import kotlin.math.abs

// Remove only broadcast decorations. Preserve team qualifiers such as
// State, campus codes, United, II and Women. Never rewrite the displayed name.
private val coverageWords = Regex(
    """\b(?:$BROADCAST_LABELS|(?:away|home) feed|next ?gen stats|on field|field pass|[48]k|(?:f|u)?hd|live)\b""",
)
private val feedZoneLabel = Regex("""(?i)^\s*\(?(?:[CEPM][DS]?T|UTC|GMT)\b""")
private val homeAway = Regex("""(?i)\((?:home|away)\)""")
private val alternatePair = Regex("""(?i)\btakes? on\b""")
private val slotNumber = Regex("""^(?:[a-z] |game |event )?\d{1,4} """)

private fun broadcastPair(text: String): Pair<String, String>? {
    // A network can offer two regional games at once. Never choose one.
    var label = alternatePair.replace(text.withoutSportsBadges(), " vs ")
    val separator = explicitPair.find(label) ?: return null
    if (separator.next() != null || fixtureNumber.containsMatchIn(label)) return null
    label = homeAway.replace(feedDate.replace(label, " "), " ")
    val clock = feedClock.find(label)
    if (clock != null) {
        label = label.take(clock.range.first) + " " +
            label.substring(clock.range.last + 1).replaceFirst(feedZoneLabel, "")
    }
    val split = explicitPair.find(label) ?: return null
    val left = label.take(split.range.first)
    val right = label.substring(split.range.last + 1)
    fun clean(side: String) = sportsWords(coverageWords.replace(sportsWords(side), " "))
    val first = clean(sportsLeagueLabel.replaceFirst(left, " ")).replaceFirst(slotNumber, "")
    val second = clean(right)
    if (first.isEmpty() || second.isEmpty() || first == second) return null
    return first to second
}

// At most one insertion, deletion, substitution or adjacent transposition.
// Walk the two strings once, without building an edit-distance matrix.
private fun oneEdit(a: String, b: String): Boolean {
    if (abs(a.length - b.length) > 1) return false
    val short = if (a.length <= b.length) a else b
    val long = if (a.length <= b.length) b else a
    var i = 0
    while (i < short.length && short[i] == long[i]) i++
    if (short.length < long.length) return short.regionMatches(i, long, i + 1, short.length - i)
    if (i == short.length) return false
    return short.regionMatches(i + 1, long, i + 1, short.length - i - 1) ||
        i + 1 < short.length && short[i] == long[i + 1] && short[i + 1] == long[i] &&
        short.regionMatches(i + 2, long, i + 2, short.length - i - 2)
}

/** Index both directions by the opponent that must match exactly. Never
 * compare a playlist against every team or guess from a lone partial name. */
internal class SportsFuzzyMatcher(events: List<SportsEvent>, private val level: SportsMatching) {
    private data class Opponent(val game: SportsGame, val names: Set<String>)
    private val opponents = mutableMapOf<String, MutableList<Opponent>>()
    private val pairs = hashMapOf<String, Pair<String, String>?>()

    init {
        fun SportsTeam.labels() = (aliases + name).mapTo(mutableSetOf(), ::sportsWords).apply { remove("") }
        for (event in events) {
            if (event.local || event.isFight || event.start <= 0) continue
            val game = event.asGame() ?: continue
            val a = game.first.labels()
            val b = game.second.labels()
            for (name in a) opponents.getOrPut(name) { mutableListOf() }.add(Opponent(game, b))
            for (name in b) opponents.getOrPut(name) { mutableListOf() }.add(Opponent(game, a))
        }
    }

    fun possible(label: String) = pair(label) != null

    private fun pair(label: String): Pair<String, String>? {
        if (label in pairs) return pairs[label]
        if (label.length > 320 || opponents.isEmpty() ||
            !explicitPair.containsMatchIn(label) && !alternatePair.containsMatchIn(label)) return null
        val pair = if (sportsExcluded.containsMatchIn(label) || sportsPlaceholder(label)) null
            else broadcastPair(label)?.takeIf { (a, b) -> a in opponents || b in opponents }
        if (pairs.size < 2_048) pairs[label] = pair
        return pair
    }

    private fun Opponent.accepts(other: String, league: String?): Boolean {
        if (other in names) return true
        if (level == SportsMatching.Flexible || other in opponents || other.length < 5 || other.any(Char::isDigit)) return false
        // A shortened campus or reserve qualifier can identify a different team.
        return names.any { name ->
            if (name.length < 5 || name.any(Char::isDigit)) return@any false
            val last = other.substringAfterLast(' ')
            if (last.length < 5 || !last.all(Char::isLetter)) return@any false
            val expected = name.substringAfterLast(' ')
            val samePrefix = other.substringBeforeLast(' ', "") == name.substringBeforeLast(' ', "")
            if (samePrefix && expected.length >= 5 && oneEdit(last, expected)) return@any true
            level == SportsMatching.Aggressive && game.league == league &&
                name.startsWith(other) && name.getOrNull(other.length)?.isLetter() == true
        }
    }

    private fun candidates(label: String, time: Long, hint: String?): Set<SportsGame> {
        val (a, b) = pair(label) ?: return emptySet()
        val football = nflHeading.containsMatchIn(label)
        val league = sportsCompetition(label) ?: hint ?: if (football) "NFL" else null
        if (football && league != "NFL") return emptySet()
        return buildSet {
            fun consider(name: String, other: String) {
                for (candidate in opponents[name].orEmpty()) {
                    val game = candidate.game
                    if (time > 0 && abs(game.start - time) > SPORTS_START_SLOP) continue
                    if (league != null && league != "college basketball" && game.league != league) continue
                    if (candidate.accepts(other, league) && game.compatible(label)) add(game)
                }
            }
            consider(a, b)
            consider(b, a)
        }
    }

    // An ambiguous, canceled or finished pairing is still evidence against
    // inventing a second game named after the provider's misspelling.
    fun recognizes(label: String, time: Long, hint: String?) = candidates(label, time, hint).isNotEmpty()

    fun match(
        channel: LiveChannel,
        programs: List<GuideProgram>,
        relevant: List<GuideProgram>,
        zone: ZoneId?,
        feedStart: Long?,
        now: Long,
        confirmedLive: Set<String>,
        add: (SportsGame, SportsEvidence) -> Unit,
    ) {
        val raw = channel.providerName
        if (sportsExcluded.containsMatchIn(raw) || sportsPlaceholder(raw)) return
        val league = sportsCompetition(raw)
        for (program in relevant) {
            if (program.end <= now && confirmedLive.isEmpty()) continue
            val game = candidates(program.title, program.start, league).singleOrNull() ?: continue
            if (!game.compatible(raw) || program.end <= game.start ||
                program.end <= now && game.id !in confirmedLive ||
                program.start > game.start && programs.any { game.start in it.start until it.end } ||
                sportsExcluded.containsMatchIn(program.description) ||
                sportsFeedTime(program.title, game.start, zone) == null) continue
            add(game, SportsEvidence.GuideTitle)
        }
        if (feedStart == null || feedStart <= 0) return
        val game = candidates(raw, feedStart, league).singleOrNull() ?: return
        if (sportsFeedTime(raw, game.start, zone) != SportsTiming.ProviderClock || programs.claimsSlot(game.start)) return
        if (game.start <= now && game.id !in confirmedLive && programs.any { now in it.start until it.end }) return
        add(game, SportsEvidence.EventChannel)
    }
}
