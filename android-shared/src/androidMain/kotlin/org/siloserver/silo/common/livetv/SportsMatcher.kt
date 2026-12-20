package org.siloserver.silo.common.livetv

import java.text.Normalizer
import java.time.ZoneId
import kotlin.math.abs

/** Supply full names and curated aliases (never a city alone) for a schedule window. */
data class SportsTeam(val name: String, val aliases: Set<String> = emptySet())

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

enum class SportsEvidence { GuideTitle, GuideDescription, EventChannel, TeamChannel }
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
    val complete = scanSportsCatalog(playlists, now, until, matcher::plausibleTitle) { channel, programs ->
        matches += matcher.match(channel, programs, providerZones[channel.playlist])
    }
    return SportsMatches(matches, complete)
}

private val accents = Regex("""\p{M}+""")
private val punctuation = Regex("""[^\p{L}\p{N}]+""")
private fun words(text: String): String {
    val latin = if (text.all { it.code < 128 }) text else Normalizer.normalize(text, Normalizer.Form.NFD).replace(accents, "")
    return latin.lowercase().replace("’", "").replace("'", "").replace(punctuation, " ").trim()
}

private val versus = Regex("""(?i)\b(?:vs?|versus|at)\b|[@–—/|-]""")
private val excluded = Regex(
    """(?i)\b(?:cancelled|canceled|postponed|replay|rerun|re-air|classic|highlights?|preview|recap|studio|""" +
        """pre[ -]?game|post[ -]?game|countdown|analysis|talk|documentary|game[ -]?day)\b""",
)
private val leagueTag = Regex("""\b(?:nfl|nba|wnba|nhl|mlb|mls|epl|ncaaf|ncaab|wncaab|ncaaw|ncaam)\b""")
private val sportTitle = Regex(
    """(?i)\b(?:nfl|w?nba|nhl|mlb|mls|epl|w?ncaa[fbwm]?|football|basketball|baseball|hockey|soccer|premier league|live sports)\b""",
)

private fun competition(text: String): String? {
    val college = "college" in text || "ncaa" in text
    return when {
        college && "football" in text -> "ncaaf"
        college && "basketball" in text && "womens" in text -> "wncaab"
        college && "basketball" in text && "mens" in text -> "ncaab"
        "premier league" in text -> "epl"
        else -> when (val code = leagueTag.find(text)?.value) {
            "ncaaw" -> "wncaab"
            "ncaam" -> "ncaab"
            null -> if (college && "basketball" in text) "college basketball" else null
            else -> code
        }
    }
}

private fun SportsGame.accepts(code: String?) = when (code) {
    null -> true
    "college basketball" -> league.equals("NCAAB", true) || league.equals("WNCAAB", true)
    else -> league.equals(code, true)
}

/** Index team names once per slate instead of scanning every game for every title. */
internal class SportsMatcher(games: List<SportsGame>) {
    private data class Side(val game: SportsGame, val team: SportsTeam)
    private val names = mutableMapOf<String, MutableList<Side>>()
    private val teamChannels = mutableMapOf<String, MutableList<SportsGame>>()
    private var longestName = 0

    init {
        for (game in games.distinctBy { it.id }) {
            if (game.canceled) continue
            for (team in listOf(game.first, game.second)) {
                val full = words(team.name)
                if (full.isEmpty()) continue
                val key = game.league.lowercase() + " " + full
                teamChannels.getOrPut(key) { mutableListOf() }.add(game)
                for (name in (team.aliases + team.name).map(::words).distinct()) {
                    if (name.isEmpty()) continue
                    names.getOrPut(name) { mutableListOf() }.add(Side(game, team))
                    longestName = maxOf(longestName, name.length)
                }
            }
        }
    }

    // Avoid reading full rows for everyday titles such as "News at Noon".
    fun plausibleTitle(text: String) = sportTitle.containsMatchIn(text) || opponents(text, null).isNotEmpty()

    // Longest whole name next to the separator wins. "New York Giants" must
    // not turn into a match for a different team that also uses "Giants".
    private fun sides(text: String, left: Boolean): List<Side> {
        var label = words(text)
        while (label.isNotEmpty()) {
            names[label]?.let { return it }
            label = if (left) label.substringAfter(' ', "") else label.substringBeforeLast(' ', "")
        }
        return emptyList()
    }

    private fun opponents(text: String, league: String?): Set<SportsGame> {
        val found = mutableSetOf<SportsGame>()
        val radius = longestName + 8
        for (separator in versus.findAll(text)) {
            val before = separator.range.first
            val after = separator.range.last + 1
            val left = sides(text.substring(maxOf(0, before - radius), before), true)
            if (left.isEmpty()) continue
            val right = sides(text.substring(after, minOf(text.length, after + radius)), false)
            for ((game, team) in left) {
                if (!game.accepts(league)) continue
                if (right.any { it.game == game && it.team != team }) found.add(game)
            }
        }
        return found
    }

    private fun listing(channel: LiveChannel, program: GuideProgram): SportsMatch? {
        val title = program.title
        val sports = sportTitle.containsMatchIn(title)
        if (!sports && !versus.containsMatchIn(title)) return null
        if (excluded.containsMatchIn(title)) return null
        val league = competition(words(title))
        val byTitle = opponents(title, league)
        if (byTitle.isEmpty() && (!sports || versus.containsMatchIn(title))) return null
        if (excluded.containsMatchIn(program.description)) return null
        val games = when {
            byTitle.isNotEmpty() -> byTitle
            else -> opponents(program.description, league).filter { it.accepts(competition(words(program.description))) }
        }
        val game = games.singleOrNull {
            abs(program.start - it.start) <= SPORTS_START_SLOP && it.start < program.end
        } ?: return null
        val source = if (byTitle.isEmpty()) SportsEvidence.GuideDescription else SportsEvidence.GuideTitle
        return SportsMatch(game, channel, source, SportsTiming.GuideStart)
    }

    private fun channelMatch(channel: LiveChannel, zone: ZoneId?): SportsMatch? {
        val raw = channel.providerName
        if (excluded.containsMatchIn(raw)) return null
        val name = words(epgSearchName(raw))
        // Only a dedicated, league-qualified full team name can stand alone.
        // Two games for the same team require additional evidence.
        teamChannels[name]?.singleOrNull()?.let {
            return SportsMatch(it, channel, SportsEvidence.TeamChannel, SportsTiming.Unverified)
        }
        if (!versus.containsMatchIn(raw)) return null
        return opponents(raw, competition(name)).mapNotNull { game ->
            val timing = sportsFeedTime(raw, game.start, zone) ?: return@mapNotNull null
            SportsMatch(game, channel, SportsEvidence.EventChannel, timing)
        }.singleOrNull()
    }

    fun match(channel: LiveChannel, programs: List<GuideProgram>, zone: ZoneId?): List<SportsMatch> {
        val hits = programs.mapNotNull { program ->
            val hit = listing(channel, program) ?: return@mapNotNull null
            // A lower-priority entry clipped by PM4 can begin shortly after
            // kickoff. Keep the actual winner at kickoff authoritative.
            hit.takeUnless { program.start > it.game.start && programs.any { p -> it.game.start in p.start until p.end } }
        }.distinctBy { it.game.id }
        if (!plausibleTitle(channel.providerName)) return hits
        val feed = channelMatch(channel, zone) ?: return hits
        if (hits.any { it.game.id == feed.game.id }) return hits
        // A stale event label must not overrule the effective PM4 listing.
        if (programs.any { feed.game.start in it.start until it.end }) return hits
        return hits + feed
    }
}
