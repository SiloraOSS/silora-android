package org.siloserver.silo.common.livetv

import java.text.Normalizer
import java.time.ZoneId
import kotlin.math.abs

/** Supply full names and curated aliases (never a city alone) for a schedule window. */
data class SportsTeam(val name: String, val aliases: Set<String> = emptySet())

// Index Women and Women's only for women's teams. Removing the qualifier
// from a listing could also match a men's game between the same schools.
internal fun SportsTeam.matchNames(league: String) = buildSet {
    for (raw in aliases + name) {
        val label = sportsWords(raw)
        if (label.isEmpty()) continue
        add(label)
        if (league == "WNCAAB") {
            val school = label.withoutWomensQualifier()
            add(school)
            add("$school women")
            add("$school womens")
            add("women $school")
            add("womens $school")
        }
    }
}

/** Start is UTC in Unix seconds, as in GuideProgram. The caller supplies the
 * competition code (NFL, NBA, etc.) and omits games outside the requested slate. */
data class SportsGame(
    val id: String,
    val league: String,
    val start: Long,
    val first: SportsTeam,
    val second: SportsTeam,
    val canceled: Boolean = false,
)

enum class SportsEvidence { GuideTitle, GuideDescription, EventChannel, TeamChannel, RegionalListing }
enum class SportsTiming { GuideStart, ProviderClock, Unverified }

data class SportsMatch(
    val game: SportsGame,
    val channel: LiveChannel,
    val evidence: SportsEvidence,
    val timing: SportsTiming,
)

data class SportsMatches(val matches: List<SportsMatch>, val complete: Boolean)

/** Match an entire slate in one local pass. Missing zones intentionally stay unknown.
 * These are viewing suggestions only. No tune, entitlement or replay decisions here. */
suspend fun matchSportsChannels(
    games: List<SportsGame>,
    playlists: List<SearchPlaylist>,
    now: Long,
    until: Long,
    providerZones: Map<String, ZoneId> = emptyMap(),
): SportsMatches {
    require(until > now)
    val matcher = SportsMatcher(games.filter { it.start < until })
    val matches = mutableListOf<SportsMatch>()
    val complete = scanSportsCatalog(playlists, now, until, matcher::plausibleTitle, schedule = matcher) { channel, programs ->
        matches += matcher.match(channel, programs, providerZones[channel.playlist])
    }
    return SportsMatches(matches, complete)
}

private val accents = Regex("""\p{M}+""")
private val punctuation = Regex("""[^\p{L}\p{N}]+""")
internal fun sportsWords(text: String): String {
    val latin = if (text.all { it.code < 128 }) text else Normalizer.normalize(text, Normalizer.Form.NFD).replace(accents, "")
    // The schedule can spell out "and" where a local listing uses an
    // ampersand, including in unspaced school names such as Texas A&M.
    val words = if ('&' in latin) latin.replace("&", " and ") else latin
    return words.lowercase().replace("’", "").replace("'", "").replace(punctuation, " ").trim()
}

private val versus = Regex("""(?i)\b(?:vs?|versus|at)\b|[@–—/|-]""")
private val broadcastChoice = Regex("""(?i)\b(?:or|and)\b|[;/]""")
internal val sportsExcluded = Regex(
    """(?i)\b(?:cancelled|canceled|postponed|replay|rerun|re[ -]?air|repeat of|encore|(?<!winter )classic|highlights?|preview|recap|studio|""" +
        // A half-hour "Mini - A vs B" is condensed coverage, not a new fixture.
        """mini(?=\s+[-–—]\s+)|mini[ -]match|condensed (?:match|game)|""" +
        """pre[ -]?(?:game|show)|post[ -]?(?:game|show)|countdown|analysis|talk|documentary|game[ -]?day|""" +
        """weigh[ -]?ins?|press conferences?|best of|(?:pre|post)[ -]?fight|face[ -]?offs?|embedded)\b""",
)
// Providers repeat the full matchup on schedule notices around a broadcast.
// Keep these rows in the guide for slot ownership, never as fixtures or feeds.
private val scheduleNotice = Regex(
    """(?i)^\s*(?:upcoming|ended)\s*:|""" +
        """\b(?:game (?:later today|over)|teams (?:are )?warming up|possible overtime|next event(?=\s*:))\b""",
)

internal fun sportsPlaceholder(title: String): Boolean {
    val notice = scheduleNotice.find(title) ?: return false
    // "A vs B (possible overtime)" can still be the actual game.
    return notice.range.first < (explicitPair.find(title)?.range?.first ?: title.length)
}

internal val sportsLeagueLabel = Regex(
    """(?i)\b(?:nfl|w?nba|nhl|mlb|(?:w?ncaa[fbwm]?|ncaa w|college)\s+(?:(?:wo)?men['’]?s\s+)?(?:basketball|football)|""" +
        """(?:wo)?men['’]?s\s+(?:college|ncaa)\s+basketball|(?:(?:ncaa|college)\s+)?[mw]bb|""" +
        """w?ncaa[fbwm]|fcs|fbs|cfp|march madness|""" +
        """(?:monday|thursday|sunday) night football|""" +
        """mls|major league soccer|epl|(?:english )?premier league|la ?liga|bundesliga|serie ?a|ligue ?1|liga ?mx|""" +
        """ucl|(?:uefa )?champions league|ufc|boxing|aew|all elite wrestling)\b""",
)
private val sportTitle = Regex("""(?i)\b(?:football|basketball|baseball|hockey|soccer|live sports)\b""")

private val women = Regex("""(?i)\b(?:women(?:['’]?s)?|ladies|wbb)\b""")
private val men = Regex("""(?i)\b(?:men(?:['’]?s)?|mbb)\b""")
private val unsupportedLeague = Regex(
    """(?i)\b(?:nwsl|usl|liga mx femenil|women['’]?s champions league|wsl|mls next|2\.\s*bundesliga|""" +
        // These competition names also occur outside UEFA, England and Italy.
        """(?:caf|afc|concacaf|ofc|african|asian) champions league|""" +
        """(?:indian|canadian|scottish|russian|israeli|egyptian|ukrainian|saudi|south african) premier league|""" +
        """(?:brazil(?:ian)?|brasil(?:e[ií]r[aã]o)?|ecuador(?:ian)?) serie a|""" +
        """(?:ncaa|college)\s+(?:(?:wo)?men['’]?s\s+)?(?:baseball|hockey|soccer|lacrosse|volleyball|softball))\b""",
)

internal fun sportsCompetition(text: String): String? {
    if (!competitionWords.possible(text)) return null
    if (unsupportedLeague.containsMatchIn(text)) return "unsupported"
    val label = sportsLeagueLabel.find(text)?.value ?: return null
    val name = sportsWords(label)
    return when {
        name == "aew" || name == "all elite wrestling" -> "AEW"
        name.endsWith("wbb") -> if (men.containsMatchIn(text)) "unsupported" else "WNCAAB"
        name.endsWith("mbb") || name == "ncaam" -> if (women.containsMatchIn(text)) "unsupported" else "NCAAB"
        "night football" in name -> "NFL"
        women.containsMatchIn(text) && name != "ufc" && name != "boxing" && !name.startsWith("ncaa") && !name.startsWith("wncaa") &&
            "basketball" !in name && name != "march madness" -> "unsupported"
        "football" in name || name == "fcs" || name == "fbs" || name == "cfp" -> "NCAAF"
        "basketball" in name || name == "march madness" || name == "ncaab" -> when {
            women.containsMatchIn(text) && (men.containsMatchIn(text) || "ncaam" in name) -> "unsupported"
            women.containsMatchIn(text) || "wncaa" in name || "ncaaw" in name || "ncaa w " in name -> "WNCAAB"
            men.containsMatchIn(text) || "ncaam" in name || "ncaab" in name -> "NCAAB"
            else -> "college basketball"
        }
        "premier league" in name -> "EPL"
        "champions league" in name -> "UCL"
        "major league soccer" in name -> "MLS"
        name == "ncaaw" -> "WNCAAB"
        else -> name.replace(" ", "").uppercase()
    }
}

private fun SportsGame.accepts(code: String?) = when (code) {
    null -> true
    "college basketball" -> league.equals("NCAAB", true) || league.equals("WNCAAB", true)
    else -> league.equals(code, true)
}

// Some guide sources say "Football" without a competition. An explicit
// football listing must never confirm a basketball game between two schools.
private val broadSport = Regex("""(?i)\b(?:football|basketball|baseball|hockey|soccer)\b""")
private val basketball = setOf("NBA", "NCAAB", "WNCAAB")
internal val soccerLeagues = setOf("EPL", "LALIGA", "BUNDESLIGA", "SERIEA", "LIGUE1", "MLS", "LIGAMX", "UCL")

internal fun SportsGame.compatible(text: String): Boolean {
    val code = sportsCompetition(text)
    if (code != null) return accepts(code)
    if (women.containsMatchIn(text) && league != "WNCAAB" || men.containsMatchIn(text) && league == "WNCAAB") return false
    return when (broadSport.find(text)?.value?.lowercase()) {
        "football" -> league == "NFL" || league == "NCAAF" || league in soccerLeagues
        "basketball" -> league in basketball
        "baseball" -> league == "MLB"
        "hockey" -> league == "NHL"
        "soccer" -> league in soccerLeagues
        else -> true
    }
}

// A guide source may be off by a few minutes. It still owns the slot,
// including when its listing contradicts the provider's event label.
internal fun List<GuideProgram>.claimsSlot(start: Long) = any {
    start == 0L || start in it.start until it.end || it.start in start..(start + SPORTS_START_SLOP)
}

// A slot number, clock, league or separated provider heading may precede
// a short name. Other adjacent words could be part of a different school or market.
private val headingBreak = Regex("""[|:,;•·]|(?<=\s)[/–—-](?=\s)""")
private val headingWord = Regex(
    """(?:\d+|[ecmp][ds]?t|utc|gmt|am|pm|us|usa|uk|ca|[uf]?hd|sd|[48]k|2160p|1080[pi]|720p|hdr(?:10)?|hevc|60fps|""" +
        """live|sports|football|basketball|baseball|hockey|soccer|ncaa|espn\d*|abc|cbs|nbc|fox|""" +
        """and|with|the|today|tonight|featuring)""",
)

// Explicit broadcast headings may precede an exact team even on Strict.
// Never accept "feed" or "prime" on its own, or remove words from a team.
internal val nflHeading = Regex("""(?i)\b(?:mnf|snf|tnf)\b""")
internal const val BROADCAST_LABELS =
    """mnf|snf|tnf|(?:prime|special) feed|(?:prime|playbook with) next ?gen stats|""" +
        """(?:on field|field pass) with (?:the )?pat ma?cafee(?: show)?|with peyton and eli"""
private val allowedBroadcastHeading = Regex("""\b(?:$BROADCAST_LABELS)$""")

// "Ipswich HD" can be coverage of Ipswich Town. "Ipswich United" cannot.
private val clubReserve = Regex("""^ (?:ii|u ?\d+|reserves?|youth)\b""")
private val clubTail = Regex(
    """ (?:[uf]?hd|sd|[48]k|1080[pi]|720p|60fps|live|national|home|away|english|spanish|""" +
        """epl|ucl|premier league|champions league|\d+)\b""",
)

private fun allowsClubSuffix(text: String, label: String, suffix: String): Boolean {
    if (clubReserve.containsMatchIn(suffix)) return false
    if (clubTail.matchesAt(suffix, 0)) return true
    // Providers also put their station name in parentheses after the game.
    return '(' in text && ')' in text && sportsWords(text.substringBeforeLast('(')) == label
}

private fun allowsShortName(text: String, full: String, label: String): Boolean {
    if (label == full) return true
    val prefix = full.dropLast(label.length + 1)
    if (headingWord.matches(prefix.substringAfterLast(' ')) ||
        allowedBroadcastHeading.containsMatchIn(prefix) ||
        sportsLeagueLabel.findAll(prefix).any { it.range.last == prefix.lastIndex }) return true
    val boundary = headingBreak.findAll(text).lastOrNull() ?: return false
    return sportsWords(text.substring(boundary.range.last + 1)) == label
}

// An inexpensive negative test for unconnected labels. A collision only
// admits extra work to the exact matcher. Non-ASCII names and apostrophes
// need its full folding rules, so don't reject those here. The literal
// English tags and separators can be checked without folding names.
internal class SportsWordFilter(
    private val literal: Boolean = false,
    private val digits: Boolean = !literal,
) {
    private val bits = BooleanArray(8_192)

    fun add(word: String) { bits[word.hashCode() and bits.lastIndex] = true }

    fun accepts(hash: Int) = bits[hash and bits.lastIndex]

    fun possible(text: String, from: Int = 0, end: Int = text.length, firstOnly: Boolean = false): Boolean {
        var code = 0
        var word = false
        for (i in from until end) {
            val c = text[i]
            // College rankings (#5, (12), No. 4) can precede the right
            // school. Leave their removal to the college-only matcher.
            if (firstOnly && !word && (c == '#' || c == '(' || c == 'n' || c == 'N') &&
                schoolRank.matchesAt(text, i)) return true
            if (literal && c.code > 127 && c.uppercaseChar().lowercaseChar().code <= 127) return true
            if (!literal && (c == '\'' || c.code > 127 && c != '•' && c != '·' && c != '–' && c != '—')) return true
            // A number can directly follow a promotion, as in UFC324.
            if (c in 'a'..'z' || c in 'A'..'Z' || digits && c in '0'..'9') {
                code = code * 31 + c.lowercaseChar().code
                word = true
            } else if (word) {
                if (bits[code and bits.lastIndex]) return true
                if (firstOnly) return false
                code = 0
                word = false
            }
        }
        return word && bits[code and bits.lastIndex]
    }
}

/** Index team names once per slate instead of scanning every game for every title. */
internal class SportsMatcher(
    games: List<SportsGame>,
    private val now: Long? = null,
    private val confirmedLive: Set<String> = emptySet(),
) {
    private data class Side(val game: SportsGame, val team: SportsTeam)
    private val names = mutableMapOf<String, MutableList<Side>>()
    private val teamChannels = mutableMapOf<String, MutableList<SportsGame>>()
    private val initials = mutableSetOf<String>()
    private var longestName = 0
    private val terms = SportsWordFilter()
    private val starts = LongArray(games.size) { games[it].start }.also { it.sort() }
    private val firstLiveStart = games.minOfOrNull { if (it.id in confirmedLive) it.start else Long.MAX_VALUE }
        ?: Long.MAX_VALUE

    init {
        for (game in games.distinctBy { it.id }) {
            if (game.canceled) continue
            for (team in listOf(game.first, game.second)) {
                val full = sportsWords(team.name)
                if (full.isEmpty()) continue
                val key = game.league.lowercase() + " " + full
                teamChannels.getOrPut(key) { mutableListOf() }.add(game)
                for (name in team.matchNames(game.league)) {
                    val token = name.substringBefore(' ')
                    if (initials.add(token)) terms.add(token)
                    names.getOrPut(name) { mutableListOf() }.add(Side(game, team))
                    longestName = maxOf(longestName, name.length)
                }
            }
        }
    }

    internal fun identifiesPair(text: String, hint: String?, start: Long): Boolean {
        val league = sportsCompetition(text) ?: hint
        // An explicitly identified school team can have the same opponents
        // and start as its counterpart in the other basketball competition.
        val gender = league?.takeIf { it == "NCAAB" || it == "WNCAAB" }
        return opponents(text, gender).any {
            it.league != league || !distinctFixture(it.start, start)
        }
    }

    internal val hasNames get() = names.isNotEmpty()
    internal fun plausibleToken(token: String) = token in initials
    internal fun plausibleHash(hash: Int) = terms.accepts(hash)

    // Avoid reading full rows for everyday titles such as "News at Noon".
    fun plausibleTitle(text: String) =
        competitionWords.possible(text) && (sportsLeagueLabel.containsMatchIn(text) || sportTitle.containsMatchIn(text)) ||
        opponents(text, null).isNotEmpty()

    // Longest whole name next to the separator wins. "New York Giants" must
    // not turn into a match for a different team that also uses "Giants".
    private fun sides(text: String, left: Boolean): List<Side> {
        val full = sportsWords(text.withoutSportsBadges())
        var label = full
        // The schedule may use just the school, while a listing names its mascot.
        val hasMascot = left && collegeSuffix.containsMatchIn(label)
        while (label.isNotEmpty()) {
            names[label]?.let { choices ->
                if (left) {
                    if (allowsShortName(text, full, label)) return choices
                    // A full professional team name can also occur within prose.
                    return choices.filter {
                        it.game.league !in schoolLeagues && ' ' in label && sportsWords(it.team.name) == label
                    }
                }
                if (label == full) return choices
                val suffix = full.substring(label.length)
                return choices.filter {
                    when {
                        it.game.league in schoolLeagues -> schoolSuffixAllowed(suffix)
                        clubNames(it.game.league, label).isNotEmpty() -> allowsClubSuffix(text, label, suffix)
                        else -> true
                    }
                }
            }
            if (hasMascot) {
                val school = label.replace(collegeSuffix, "")
                names[school]?.filter { it.game.league in schoolLeagues }?.takeIf { it.isNotEmpty() }?.let {
                    return if (allowsShortName(text, full, label)) it else emptyList()
                }
            }
            label = if (left) label.substringAfter(' ', "") else label.substringBeforeLast(' ', "")
        }
        return emptyList()
    }

    // sides(..., false) must start with a known name or alias. Check that
    // first word in the same slice before running regexes on an unrelated
    // listing or its description. Keep punctuation and uncertain folding
    // permissive. Only opponents() can confirm an actual fixture.
    internal fun possiblePair(text: String): Boolean {
        for (i in 1 until text.lastIndex) {
            val after = when (text[i]) {
                '@', '/', '-', '–', '—', '|' -> i + 1
                'a', 'A' -> {
                    if (!text[i + 1].equals('t', true)) continue
                    if (text[i - 1].code <= 127 && text[i - 1].isLetterOrDigit()) continue
                    i + 2
                }
                'v', 'V' -> {
                    if (text[i - 1].code <= 127 && text[i - 1].isLetterOrDigit()) continue
                    when {
                        text[i + 1].equals('s', true) -> i + 2
                        text.regionMatches(i, "versus", 0, 6, true) -> i + 6
                        else -> i + 1
                    }
                }
                else -> continue
            }
            if (terms.possible(text, after, minOf(text.length, after + longestName + 24), firstOnly = true)) return true
        }
        return false
    }

    private fun opponents(text: String, league: String?): Set<SportsGame> {
        if (names.isEmpty() || !possiblePair(text)) return emptySet()
        // "A vs B or C vs D" does not identify the regional broadcast.
        // Test the original text, before schedule or start time filtering
        // can make one of the alternatives appear to be the only match.
        val pairing = explicitPair.find(text)
        if (pairing != null) {
            val choice = broadcastChoice.find(text, pairing.range.last + 1)
            if (choice != null && explicitPair.find(text, choice.range.last + 1) != null) return emptySet()
        }
        val found = mutableSetOf<SportsGame>()
        // Leave room for the longer alternate-feed headings before the away team.
        val leftRadius = longestName + 48
        val rightRadius = longestName + 24
        val football = nflHeading.containsMatchIn(text)
        for (separator in versus.findAll(text)) {
            val before = separator.range.first
            val after = separator.range.last + 1
            val left = sides(text.substring(maxOf(0, before - leftRadius), before), true)
            if (left.isEmpty()) continue
            val raw = text.substring(after, minOf(text.length, after + rightRadius))
            val home = if (left.any { it.game.league in schoolLeagues }) schoolRank.replaceFirst(raw, "") else raw
            val right = sides(home, false)
            for ((game, team) in left) {
                if (football && game.league != "NFL") continue
                if (!game.accepts(league) || home != raw && game.league !in schoolLeagues) continue
                if (right.any { it.game == game && it.team != team }) found.add(game)
            }
        }
        return found
    }

    // Affiliates repeat the same game and description across feeds.
    // Reuse only the guide evidence. A channel can still contradict it.
    private class Evidence(val options: List<SportsGame>, val explicit: Boolean, val source: SportsEvidence)
    private val evidence = hashMapOf<GuideProgram, Evidence?>()
    private fun resolve(program: GuideProgram): Evidence? {
        val title = program.title
        val byName = possiblePair(title)
        if (!byName && (!competitionWords.possible(title) || !possiblePair(program.description))) return null
        val sports = sportsLeagueLabel.containsMatchIn(title) || sportTitle.containsMatchIn(title)
        if (!sports && !versus.containsMatchIn(title)) return null
        if (sportsExcluded.containsMatchIn(title) || sportsPlaceholder(title)) return null
        val league = sportsCompetition(title)
        val byTitle = if (byName) opponents(title, league) else emptySet()
        if (byTitle.isEmpty() && (!sports || explicitPair.containsMatchIn(title))) return null
        val games = when {
            byTitle.isNotEmpty() -> byTitle
            else -> opponents(program.description, league).filter { it.accepts(sportsCompetition(program.description)) }
        }
        if (games.isEmpty() || sportsExcluded.containsMatchIn(program.description)) return null
        val hits = games.filter {
            abs(program.start - it.start) <= SPORTS_START_SLOP && it.start < program.end &&
                (league != null || it.compatible(title)) && (byTitle.isNotEmpty() || it.compatible(program.description))
        }
        if (hits.isEmpty()) return null
        val source = if (byTitle.isEmpty()) SportsEvidence.GuideDescription else SportsEvidence.GuideTitle
        // Generic college basketball does not tell us whether this is
        // the men's or women's fixture. Retain the channel's league hint.
        return Evidence(hits, league != null && league != "college basketball", source)
    }

    private fun listing(channel: LiveChannel, program: GuideProgram): SportsMatch? {
        // Use the original matchup at kickoff to identify a station. A
        // following program cannot end a game the schedule still reports live.
        val ended = now != null && program.end <= now
        if (ended && program.end <= firstLiveStart) return null
        // Only a fixture near the start of this listing can match. Keep
        // every other listing on the row to resolve timing conflicts.
        val index = starts.binarySearch(program.start - SPORTS_START_SLOP)
        val first = starts.getOrNull(if (index < 0) -index - 1 else index) ?: return null
        if (first > program.start + SPORTS_START_SLOP || first >= program.end) return null
        val pick = if (program in evidence) evidence[program] else resolve(program).also {
            if (evidence.size < 2_048) evidence[program] = it
        }
        if (pick == null) return null
        val game = pick.options.singleOrNull { pick.explicit || it.compatible(channel.providerName) } ?: return null
        if (ended && game.id !in confirmedLive) return null
        return SportsMatch(game, channel, pick.source, SportsTiming.GuideStart)
    }

    private class Label(val game: SportsGame, val evidence: SportsEvidence, val timing: SportsTiming)
    private val labels = hashMapOf<Pair<String, ZoneId?>, Label?>()

    // Require an independently matched title and channel name for the same
    // scheduled game. No fuzzy evidence, unlabeled team feeds or local guesses.
    internal fun clockSample(channel: LiveChannel, programs: List<GuideProgram>): Pair<String, Long>? {
        val name = channel.providerName
        if (!explicitPair.containsMatchIn(name) || !feedClock.containsMatchIn(name)) return null
        val feed = channelMatch(name, null) ?: return null
        if (feed.evidence != SportsEvidence.EventChannel || feed.timing != SportsTiming.Unverified) return null
        val start = feed.game.start
        val slot = programs.singleOrNull {
            start in it.start until it.end || it.start in start..(start + SPORTS_START_SLOP)
        } ?: return null
        val hit = listing(channel, slot) ?: return null
        if (hit.game != feed.game || hit.evidence != SportsEvidence.GuideTitle) return null
        return hit.game.id to slot.start
    }

    private fun channelMatch(raw: String, zone: ZoneId?): Label? {
        if (!plausibleTitle(raw)) return null
        if (sportsExcluded.containsMatchIn(raw) || sportsPlaceholder(raw)) return null
        val name = sportsWords(epgSearchName(raw))
        // Only a dedicated, league-qualified full team name can stand alone.
        // Two games for the same team require additional evidence.
        teamChannels[name]?.singleOrNull()?.let {
            return Label(it, SportsEvidence.TeamChannel, SportsTiming.Unverified)
        }
        if (!versus.containsMatchIn(raw)) return null
        val pair = opponents(raw, sportsCompetition(name))
        val number = fixtureNumber.find(raw)?.groupValues?.get(1)?.toIntOrNull()
        // Require the same teams and a known chronological order before
        // using "Game 1/2". A completed first game still occupies its slot.
        val ordered = if (number != null && pair.size > 1) {
            val first = pair.first()
            if (pair.any { it.league != first.league || it.start == 0L ||
                setOf(it.first.name, it.second.name) != setOf(first.first.name, first.second.name) } ||
                pair.map { it.start }.distinct().size != pair.size) return null
            listOfNotNull(pair.sortedBy { it.start }.getOrNull(number - 1))
        } else pair
        return ordered.mapNotNull { game ->
            if (!game.compatible(raw)) return@mapNotNull null
            val timing = if (game.start == 0L) SportsTiming.Unverified
                else sportsFeedTime(raw, game.start, zone) ?: return@mapNotNull null
            Label(game, SportsEvidence.EventChannel, timing)
        }.singleOrNull()
    }

    // Some providers lay hourly slot notices over an explicit game. Only
    // restore coverage inside that game's raw XMLTV interval. A real
    // intervening listing (even one that already ended) ends the match.
    fun retainOverlappingGame(
        channel: LiveChannel,
        slot: String,
        xml: EpgRow,
        programs: List<GuideProgram>,
        at: Long,
    ): List<GuideProgram> {
        val current = programs.indexOfFirst { at in it.start until it.end }
        if (current <= 0) return programs
        val raw = channel.providerName
        val feed = channelMatch(raw, null) ?: return programs
        val game = feed.game
        if (feed.evidence != SportsEvidence.EventChannel || game.league != "NFL" ||
            !feedDate.containsMatchIn(raw) || !confirmsSportsStart(raw, game.start, null)) return programs
        val kickoff = programs.indexOfFirst { it.start == game.start }
        if (kickoff !in 0 until current) return programs
        val original = xml.primaryProviderProgram(game.start) ?: return programs
        if (original.end <= at || original.title != programs[kickoff].title) return programs
        val hit = listing(channel, original) ?: return programs
        if (hit.evidence != SportsEvidence.GuideTitle || hit.game != game) return programs
        for (i in kickoff + 1..current) {
            if (programs[i - 1].end != programs[i].start) return programs
            val title = programs[i].title.trim()
            if (title.equals("$slot - OFFLINE $slot", ignoreCase = true)) continue
            if (!title.startsWith("POSSIBLE OVERTIME ", ignoreCase = true) ||
                !confirmsSportsStart(title, game.start, null) ||
                opponents(title.drop("POSSIBLE OVERTIME ".length), game.league).singleOrNull() != game) return programs
        }
        // Recheck at the next slot boundary. This copy never reaches the
        // player, regular guide, archive permissions or the shared row cache.
        val active = original.copy(end = minOf(original.end, programs[current].end))
        return fillGuideGaps(listOf(active), programs)
    }

    // A dedicated feed can announce the actual kickoff while its guide lists
    // the broadcast start. Require independent title evidence for that game.
    // This depends on the channel, so never cache it with the shared guide row.
    private fun earlyCoverage(raw: String, programs: List<GuideProgram>, zone: ZoneId?, feed: Label): Boolean {
        if (feed.timing != SportsTiming.ProviderClock || feed.evidence != SportsEvidence.EventChannel) return false
        val game = feed.game
        val slot = programs.singleOrNull { game.start in it.start until it.end } ?: return false
        if (now != null && slot.end <= now && game.id !in confirmedLive) return false
        if (game.start - slot.start <= SPORTS_START_SLOP || distinctFixture(slot.start, game.start)) return false
        if (!sportsEventSlot.containsMatchIn(sportsWords(epgSearchName(raw))) ||
            !confirmsSportsStart(raw, game.start, zone)) return false
        val title = slot.title
        if (!game.compatible(title) || sportsPlaceholder(title) ||
            sportsExcluded.containsMatchIn(title) || sportsExcluded.containsMatchIn(slot.description)) return false
        if (feedClock.containsMatchIn(title) && !confirmsSportsStart(title, game.start, zone)) return false
        return game in opponents(title, game.league)
    }

    fun match(channel: LiveChannel, programs: List<GuideProgram>, zone: ZoneId?, checkName: Boolean = true): List<SportsMatch> {
        if (names.isEmpty()) return emptyList()
        val hits = programs.mapNotNull { program ->
            val hit = listing(channel, program) ?: return@mapNotNull null
            // A lower-priority entry clipped by PM4 can begin shortly after
            // kickoff. Keep the actual winner at kickoff authoritative.
            hit.takeUnless { program.start > it.game.start && programs.any { p -> it.game.start in p.start until p.end } }
        }.distinctBy { it.game.id }
        val raw = channel.providerName
        if (!checkName || !terms.possible(raw)) return hits
        val key = raw to zone
        val feed = if (key in labels) labels[key] else channelMatch(raw, zone).also {
            if (labels.size < 2_048 && raw.length <= 320) labels[key] = it
        }
        if (feed == null || hits.any { it.game.id == feed.game.id }) return hits
        // A stale event label must not overrule the effective PM4 listing.
        if (programs.claimsSlot(feed.game.start)) {
            if (!earlyCoverage(raw, programs, zone, feed)) return hits
            return hits + SportsMatch(feed.game, channel, SportsEvidence.GuideTitle, SportsTiming.GuideStart)
        }
        return hits + SportsMatch(feed.game, channel, feed.evidence, feed.timing)
    }
}
