package org.siloserver.silo.common.livetv

import java.time.ZoneId
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Keep provider slots and cached XMLTV local. Scan once, then match only the
 * shortlisted rows so an XML-only game can also find channels in another playlist. */
internal suspend fun discoverSportsEvents(
    events: List<SportsEvent>,
    playlists: List<SearchPlaylist>,
    from: Long,
    until: Long,
    now: Long,
    providerZones: Map<String, ZoneId> = emptyMap(),
    selectedOnly: Boolean = false,
): SportsSchedule = withContext(Dispatchers.Default) {
    require(until > from)
    val discovery = SportsDiscovery(events, from, until, now)
    val complete = scanSportsCatalog(playlists, from, until, discovery::plausible, now, selectedOnly) { channel, programs ->
        discovery.visit(channel, programs, providerZones[channel.playlist])
    }
    SportsSchedule(discovery.listings(), complete)
}

private data class SportsRow(
    val channel: LiveChannel,
    val programs: List<GuideProgram>,
    val zone: ZoneId?,
    val feedStart: Long?,
)

internal class SportsDiscovery(
    events: List<SportsEvent>,
    private val from: Long,
    private val until: Long,
    private val now: Long,
) {
    private val today = now in from until until
    // A broadcaster can put a 23:58 fixture on the other side of midnight.
    // Keep nearby fixtures as evidence (including cancellations and doubleheader
    // order), but only publish events that belong to the requested day.
    private val slate = events.filter {
        it.inWindow() || it.start > 0 && (!distinctFixture(it.start, from) || !distinctFixture(it.start, until))
    }
    private val existing = SportsMatcher(slate.mapNotNull { it.asGame() })
    // The same titles occur on many affiliates. Bound the memo to this one
    // scan, including the cost of any unusually long provider strings.
    private val titleMemo = mutableMapOf<String, Boolean>()
    private val rows = mutableListOf<SportsRow>()
    private val candidates = linkedSetOf<SportsEvent>()

    private fun SportsEvent.inWindow(): Boolean {
        if (start in from until until || segments.any { it.start != null && it.start in from until until }) return true
        if (!today || start >= from) return false
        if (start == 0L) return local
        // Include live coverage past local midnight without converting a scheduled start into a "live" claim.
        return status == SportsStatus.LIVE || status == SportsStatus.DELAYED || (end ?: 0) > now
    }

    fun plausible(title: String): Boolean {
        titleMemo[title]?.let { return it }
        // One station may have only the bare pair, another the league and full names.
        val candidate = mayContainSports(title) && (existing.plausibleTitle(title) ||
            fightTag.containsMatchIn(title) || barePair.containsMatchIn(title) && !news.containsMatchIn(title))
        if (title.length <= 180) {
            if (titleMemo.size == 1_024) titleMemo.clear()
            titleMemo[title] = candidate
        }
        return candidate
    }

    // Most of a large TV lineup is unrelated to sports. Avoid expensive
    // regular expressions on channel labels such as "US | Local 104 - HD".
    private fun mayContainSports(text: String): Boolean {
        var start = 0
        for (i in 0..text.length) {
            if (i < text.length) {
                val c = text[i]
                if (c == '@' || c.code > 127) return true
                if (c.isLetterOrDigit()) continue
            }
            if (i > start) {
                val token = text.substring(start, i).lowercase()
                if (token in sportsTokens || existing.plausibleToken(token)) return true
            }
            start = i + 1
        }
        return false
    }

    fun visit(channel: LiveChannel, programs: List<GuideProgram>, zone: ZoneId? = null) {
        val raw = channel.providerName
        val byName = plausible(raw)
        val channelLeague = if (byName) sportsCompetition(raw) else null
        var byGuide = false
        for (program in programs) {
            if (!plausible(program.title)) continue
            byGuide = true
            if (sportsExcluded.containsMatchIn(program.title) || sportsExcluded.containsMatchIn(program.description)) continue
            val hint = sportsCompetition(program.title)
            if (hint == "UFC" || hint == "BOXING" || fightTag.containsMatchIn(program.title)) {
                val card = fightProgramLabel(program, raw, hint)?.localEvent(program.start, program.end)
                if (card != null && card.inWindow()) candidates.add(card)
                continue
            }
            if (!discover(program.title, program.start, program.end, hint ?: channelLeague) &&
                hint != null && !explicitPair.containsMatchIn(program.title)) {
                discover(program.description, program.start, program.end, hint)
            }
        }
        if (!byName && !byGuide) return
        val stamp = if (byName) localFeedStart(raw, zone, from, until, now) else null
        if (stamp != null && !sportsExcluded.containsMatchIn(raw)) discover(raw, stamp, null, null)
        rows.add(SportsRow(channel, programs, zone, stamp))
    }

    private fun discover(label: String, start: Long, end: Long?, hint: String?): Boolean {
        if (label.isBlank()) return false
        val event = if (hint == "UFC" || hint == "BOXING" || fightTag.containsMatchIn(label)) {
            fightLabel(label, hint)?.localEvent(start, end)
        } else {
            // Keep a recognized pairing under its verified competition and time,
            // even if a provider name has the wrong league or the event was canceled.
            if (!pairSeparator.containsMatchIn(label)) return false
            if (existing.identifiesPair(label, hint, start)) return true
            localTeamEvent(label, start, end, hint)
        } ?: return false
        if (!event.inWindow()) return false
        candidates.add(event)
        return true
    }

    private fun SportsEvent.available(): Boolean {
        if (status == SportsStatus.FINAL || status == SportsStatus.POSTPONED || status == SportsStatus.CANCELED) return false
        return status == SportsStatus.LIVE || end == null || end > now
    }

    suspend fun listings(): List<SportsListing> {
        val reconciled = reconcileSportsEvents(slate, candidates)
        val events = reconciled.filter { it.inWindow() }
        val active = events.filter { it.available() }
        val games = SportsMatcher(reconciled.mapNotNull { it.asGame() }, now)
        val available = active.mapTo(hashSetOf()) { it.id }
        val live = active.filter { it.status == SportsStatus.LIVE }.mapTo(hashSetOf()) { it.id }
        val fights = FightMatcher(active, now)
        val regional = RegionalBroadcasts(active)
        val feeds = mutableMapOf<String, MutableMap<ChannelKey, SportsFeed>>()
        for ((channel, programs, zone, feedStart) in rows) {
            currentCoroutineContext().ensureActive()
            val raw = channel.providerName
            fun add(id: String, feed: SportsFeed) {
                val options = feeds.getOrPut(id) { linkedMapOf() }
                val other = options.putIfAbsent(channel.key, feed) ?: return
                // Two successive listings can use the same channel for prelims
                // and the main card. Preserve both labels on a single choice.
                if (other.timing == SportsTiming.GuideStart && feed.timing == SportsTiming.GuideStart &&
                    other.segment != null && feed.segment != null && other.segment != feed.segment) {
                    val labels = (other.segment.split(" · ") + feed.segment).distinct()
                    options[channel.key] = other.copy(segment = labels.joinToString(" · "))
                }
            }
            for (hit in games.match(channel, programs, zone)) {
                if (hit.game.id !in available) continue
                // A rolling guide may no longer include kickoff. A current
                // listing still takes priority over a stale channel name.
                if (hit.timing != SportsTiming.GuideStart && (hit.game.start <= now || hit.game.id in live) &&
                    programs.any { now in it.start until it.end }) continue
                if (hit.evidence == SportsEvidence.EventChannel &&
                    (hit.game.start == 0L || !today) && feedStart == null) continue
                add(hit.game.id, SportsFeed(channel, hit.evidence, hit.timing))
            }
            for (program in programs) {
                if (program.end <= now || !plausible(program.title)) continue
                regional.match(channel, program)?.takeUnless { event ->
                    program.start > event.start && programs.any { event.start in it.start until it.end }
                }?.let { event ->
                    add(event.id, SportsFeed(channel, SportsEvidence.RegionalListing, SportsTiming.GuideStart))
                }
                val (event, label) = fights.program(raw, program, programs) ?: continue
                val reason = if (fightLabel(program.title) != null) SportsEvidence.GuideTitle else SportsEvidence.GuideDescription
                add(event.id, SportsFeed(channel, reason, SportsTiming.GuideStart, label.segment))
            }
            if (!today && feedStart == null) continue
            val (event, timing) = fights.channel(raw, programs, zone, feedStart) ?: continue
            add(event.id, SportsFeed(channel, SportsEvidence.EventChannel, timing, fightLabel(raw)?.segment))
        }
        return events.mapNotNull { event ->
            val options = feeds[event.id]?.values.orEmpty()
            if (event.local && options.isEmpty()) null else SportsListing(event, options.toList())
        }
    }
}

private val sportsTokens = setOf(
    "v", "vs", "versus", "at", "nfl", "nba", "mlb", "nhl", "wnba", "ncaa", "ncaab", "ncaam", "ncaaw", "wncaab",
    "college", "ncaaf", "fbs", "fcs", "cfp", "march", "epl", "laliga", "liga", "ligamx", "serie", "seriea",
    "bundesliga", "ligue", "ligue1", "mls", "ucl", "premier", "champions", "ufc", "boxing", "pbc", "matchroom",
    "top", "golden", "football", "basketball", "baseball", "hockey", "soccer", "sports",
)
private val barePair = Regex("""(?i)\b(?:vs?|versus|at)\b|@""")
private val news = Regex("""(?i)\b(?:news|headlines?|weather|\d+(:\d+)?)\s+(?:at|@)\s+""")

// Distinctive regional stations only. A network name such as CBS, a time and
// even the right sport are insufficient when affiliates carry different games.
private fun station(label: String): String? {
    if (sportsWords(label).substringBefore(' ') in setOf("ca", "uk")) return null
    return when (sportsWords(epgSearchName(label))) {
        "yes", "yes network" -> "YES"
        "monumental", "monumental sports network", "nbc sports washington", "mnmt" -> "MNMT"
        else -> null
    }
}

private class RegionalBroadcasts(events: List<SportsEvent>) {
    private val byStation = events.flatMap { event ->
        event.broadcasters.mapNotNull(::station).distinct().map { it to event }
    }.groupBy({ it.first }, { it.second })

    fun match(channel: LiveChannel, program: GuideProgram): SportsEvent? {
        if (byStation.isEmpty() || program.description.isNotBlank()) return null
        val events = byStation[station(channel.providerName)] ?: return null
        val league = sportsCompetition(program.title) ?: return null
        val title = sportsWords(program.title)
        if (title != league.lowercase() && title !in setOf("nba basketball", "nhl hockey", "mlb baseball")) return null
        return events.singleOrNull { it.league == league && abs(it.start - program.start) <= SPORTS_START_SLOP &&
            it.start < program.end }
    }
}
