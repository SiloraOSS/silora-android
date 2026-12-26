package org.siloserver.silo.common.livetv

import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.IdentityHashMap
import kotlin.math.abs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** A large XMLTV file can take much longer than the channel catalog. On a
 * cold visit, try explicitly named matchups with a published schedule first.
 * Check the real guide rows before showing anything, including name-only
 * slots which a different listing at kickoff may disqualify. */
internal suspend fun firstSportsMatches(
    events: List<SportsEvent>,
    playlists: List<SearchPlaylist>,
    from: Long,
    until: Long,
    now: Long,
    confirmedLive: Set<String> = emptySet(),
    matching: SportsMatching = SportsMatching.Strict,
): SportsSchedule? = withContext(Dispatchers.Default) {
    if (events.isEmpty()) return@withContext null
    val matcher = SportsMatcher(events.mapNotNull { it.asGame() }, now)
    val racing = if (events.any { it.race != null }) RaceWords(events) else null
    if (!matcher.hasNames && racing == null) return@withContext null
    val fuzzy = if (matching == SportsMatching.Strict) null else SportsFuzzyMatcher(events, matching)
    val shortlist = playlists.mapNotNull { playlist ->
        if (!playlist.source.playlist.enabled || playlist.failed) return@mapNotNull null
        val groups = playlist.source.groups.orEmpty().associate { it.id to it.name }
        val rows = playlist.catalog?.filter { row ->
            ensureActive()
            val name = row.providerName
            (matcher.possiblePair(name) && explicitPair.containsMatchIn(name) &&
                matcher.match(row, emptyList(), null).isNotEmpty()) ||
                (fuzzy != null && feedClock.containsMatchIn(name) && fuzzy.possible(name)) ||
                (racing != null && (racing.possible(name) || racing.possible(groups[row.groupId].orEmpty())) &&
                    feedClock.containsMatchIn(name.sportsTimeLabel()))
        }.orEmpty()
        if (rows.isEmpty()) null else playlist.copy(catalog = rows)
    }
    if (shortlist.isEmpty()) return@withContext null
    val first = discoverSportsEvents(events, shortlist, from, until, now, selectedOnly = true, evidence = events,
        confirmedLive = confirmedLive, matching = matching)
    if (!first.complete) return@withContext null
    // A second game or a later fight segment can be identified solely by a
    // different station. Defer those and all untimed slots to the full pass.
    val certain = first.listings.map { listing ->
        listing.copy(feeds = listing.feeds.filter {
            !listing.event.isFight && it.timing != SportsTiming.Unverified
        })
    }
    if (certain.none { it.feeds.isNotEmpty() }) return@withContext null
    SportsSchedule(certain, complete = false, nextChange = first.nextChange, playlistOffsets = first.playlistOffsets)
}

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
    evidence: List<SportsEvent>? = null,
    confirmedLive: Set<String> = emptySet(),
    matching: SportsMatching = SportsMatching.Strict,
    checkedOffsets: Map<String, ZoneOffset> = emptyMap(),
): SportsSchedule = withContext(Dispatchers.Default) {
    require(until > from)
    val groups = playlists.associate { playlist ->
        playlist.source.key to playlist.source.groups.orEmpty().associate { it.id to it.name }
    }
    val discovery = SportsDiscovery(events, from, until, now, confirmedLive, matching, groups)
    // A game that crosses local midnight can still need yesterday's kickoff
    // row. Keep the visible day and the service's eight-hour lookback intact.
    val scanFrom = if (now in from until until) events.fold(from) { first, event ->
        if (event.id in confirmedLive) minOf(first, event.start.coerceAtLeast(from - 8 * 3600)) else first
    } else from
    val complete = scanSportsCatalog(playlists, scanFrom, until, discovery::plausible, now, selectedOnly,
        schedule = discovery.existing, includeGroup = discovery::raceGroup) { channel, programs ->
        discovery.visit(channel, programs, providerZones[channel.playlist])
    }
    val slate = evidence ?: discovery.reconcile()
    val offsets = if (complete) checkedOffsets.ifEmpty { discovery.playlistOffsets() } else emptyMap()
    val listings = discovery.listings(slate, offsets)
    SportsSchedule(listings, complete, slate, discovery.nextChange, offsets)
}

private data class SportsRow(
    val channel: LiveChannel,
    val programs: List<GuideProgram>,
    val relevant: List<GuideProgram>,
    val zone: ZoneId?,
    val feedStart: Long?,
)

internal class SportsDiscovery(
    events: List<SportsEvent>,
    private val from: Long,
    private val until: Long,
    private val now: Long,
    private val confirmedLive: Set<String> = emptySet(),
    matching: SportsMatching = SportsMatching.Strict,
    groups: Map<String, Map<String, String>> = emptyMap(),
) {
    private val today = now in from until until
    private val day = Instant.ofEpochSecond(from).atZone(ZoneId.systemDefault()).toLocalDate().toString()
    // A broadcaster can put a 23:58 fixture on the other side of midnight.
    // Keep nearby fixtures as evidence (including cancellations and doubleheader
    // order), but only publish events that belong to the requested day.
    private val slate = events.filter {
        it.inWindow() || it.start > 0 && (!distinctFixture(it.start, from) || !distinctFixture(it.start, until))
    }
    private val racing = RacingScan(slate, from, until, now, groups)
    private val raceGroups = groups.mapValues { (_, byId) -> byId.filterValues(racing::plausible).keys }
    fun raceGroup(channel: LiveChannel) = channel.groupId != null &&
        raceGroups[channel.playlist]?.contains(channel.groupId) == true

    val existing = SportsMatcher(slate.mapNotNull { it.asGame() })
    private val clockSamples = mutableMapOf<String, SportsClockSamples>()
    private val scheduled = slate.filter {
        !it.local && it.start in from until until &&
            it.status != SportsStatus.CANCELED && it.status != SportsStatus.POSTPONED
    }.mapTo(hashSetOf()) { it.id }

    fun playlistOffsets() = clockSamples.mapNotNull { (playlist, samples) ->
        samples.confirmed()?.let { playlist to it }
    }.toMap()

    // Limit approximate evidence to independently scheduled games. A typo
    // discovered in one playlist must never become an alias in another.
    private val fuzzy = if (matching == SportsMatching.Strict || !existing.hasNames) null
        else SportsFuzzyMatcher(slate, matching)
    // The same titles occur on many affiliates. Bound the memo to this one
    // scan, including the cost of any unusually long provider strings.
    private val titleMemo = object : LinkedHashMap<String, Boolean>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Boolean>?) = size > 2_048
    }
    private data class Slot(val league: String?, val stamp: Long?)
    private val slots = hashMapOf<Pair<String, ZoneId?>, Slot>()
    private val knownRows = IdentityHashMap<List<GuideProgram>, List<GuideProgram>>()
    private val seenPrograms = hashSetOf<GuideProgram>()
    private val rows = mutableListOf<SportsRow>()
    private val candidates = linkedSetOf<SportsEvent>()
    private val fightLabels = FightLabels()
    private val numberedSlots = NumberedFightSlots()
    var nextChange = Long.MAX_VALUE
        private set

    private fun boundary(at: Long?) {
        if (at != null && at > now && at < nextChange) nextChange = at
    }

    // Identifying a local pairing depends on its competition hint and exact
    // window. A repeated attempt can reuse its outcome within this scan.
    private data class Attempt(val label: String, val hint: String?, val start: Long, val end: Long?)
    private val attempted = object : LinkedHashMap<Attempt, Boolean>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Attempt, Boolean>?) = size > 2_048
    }

    private fun SportsEvent.inWindow(): Boolean {
        if (dateOnlyRace) return race?.date == day
        if (start in from until until || segments.any { it.start != null && it.start in from until until }) return true
        if (!today || start >= from) return false
        if (start == 0L) return local
        // Include live coverage past local midnight without converting a scheduled start into a "live" claim.
        return status == SportsStatus.LIVE || status == SportsStatus.DELAYED || (end ?: 0) > now
    }

    fun plausible(title: String): Boolean {
        titleMemo[title]?.let { return it }
        // One station may have only the bare pair, another the league and full names.
        val candidate = (racing.plausible(title) || when (screen(title, existing)) {
            Signal.NONE -> false
            Signal.PAIR -> barePair.containsMatchIn(title) && !news.containsMatchIn(title)
            Signal.CHECK -> existing.plausibleTitle(title) || fuzzy?.possible(title) == true || possibleEvent(title) &&
                (fightTag.containsMatchIn(title) || barePair.containsMatchIn(title) && !news.containsMatchIn(title))
        }) && !sportsPlaceholder(title)
        if (title.length <= 180) titleMemo[title] = candidate
        return candidate
    }

    fun visit(channel: LiveChannel, programs: List<GuideProgram>, zone: ZoneId? = null) {
        val raw = channel.providerName
        // Continuous replay feeds often reuse the live broadcast's exact
        // title. Their XMLTV times are showings, not event times.
        if ('/' in raw && continuousReplay.containsMatchIn(raw)) return
        racing.visit(channel, programs, zone)
        val key = if (plausible(raw)) raw to zone else null
        if (programs.isEmpty() && key == null) return
        val known = key?.let(slots::get)
        val slot = known ?: key?.let {
            val league = sportsCompetition(raw)
            val timed = if (league == "AEW") raw.sportsTimeLabel() else raw
            Slot(league, localFeedStart(timed, zone, from, until, now))
        }
        val channelLeague = slot?.league
        val relevant = knownRows[programs] ?: programs.filter { plausible(it.title) }.also {
            if (it.isNotEmpty() && knownRows.size < 4_096) knownRows[programs] = it
        }
        for (program in relevant) {
            // A numbered card can take its segment from the channel name.
            if (program in seenPrograms && (slot == null || !fightTag.containsMatchIn(program.title))) continue
            val hint = sportsCompetition(program.title)
            if (hint == "AEW") {
                if (seenPrograms.size < 2_048) seenPrograms.add(program)
                val show = aewShow(program.title, program.description) ?: continue
                if (!program.title.matchesSportsYear(program.start)) continue
                val event = show.localEvent(program.start, program.end)
                if (event.inWindow()) candidates.add(event)
                continue
            }
            val candidate = possibleEvent(program.title)
            if (!candidate && !possibleEvent(program.description)) continue
            val fight = candidate && (hint == "UFC" || hint == "BOXING" || fightTag.containsMatchIn(program.title))
            // Only an explicit competition can identify a new local game.
            // Unqualified titles can still match another station's fixture later.
            if (!fight && hint == null && channelLeague == null) continue
            if (seenPrograms.size < 2_048 && (if (fight) slot == null else hint != null)) seenPrograms.add(program)
            if (fight) {
                val card = fightLabels.guide(program, raw)?.localEvent(program.start, program.end)
                if (card != null && card.inWindow()) candidates.add(card)
                continue
            }
            if (sportsExcluded.containsMatchIn(program.title) || sportsExcluded.containsMatchIn(program.description)) continue
            if ((candidate || existing.possiblePair(program.title)) &&
                discover(program.title, program.start, program.end, hint ?: channelLeague)) continue
            if (hint != null && (!candidate || !explicitPair.containsMatchIn(program.title)) &&
                possibleEvent(program.description)) discover(program.description, program.start, program.end, hint)
        }
        if (slot == null && relevant.isEmpty()) return
        if (slot != null && zone == null && relevant.isNotEmpty() && scheduled.isNotEmpty()) {
            existing.clockSample(channel, programs)?.let { (game, start) ->
                if (game in scheduled) observedFeedOffset(raw, start)?.let { offset ->
                    clockSamples.getOrPut(channel.playlist) { SportsClockSamples() }.record(game, offset)
                }
            }
        }
        // On a named feed even a non-sports program can block the channel
        // while it airs. Ignore unrelated programming on ordinary stations.
        for (program in if (slot != null) programs else relevant) {
            boundary(program.start)
            boundary(program.end)
        }
        if (known == null && key != null && slot != null) {
            if (slots.size < 2_048) slots[key] = slot
        }
        if (channelLeague == "AEW") {
            // Bare 24/7 channel names cannot establish a new airing. A scheduled
            // show can still match a dedicated feed that has no clock of its own.
            if (known == null && slot.stamp != null && raw.matchesSportsYear(slot.stamp.takeIf { it > 0 } ?: now) &&
                feedClock.containsMatchIn(raw.sportsTimeLabel())) discover(raw, slot.stamp, null, "AEW")
        } else if (slot?.stamp != null && !numberedSlots.collect(channel, slot.stamp) &&
            known == null && possibleEvent(raw) && !sportsExcluded.containsMatchIn(raw)) {
            discover(raw, slot.stamp, null, null)
        }
        rows.add(SportsRow(channel, programs, relevant, zone, slot?.stamp))
    }

    private fun discover(label: String, start: Long, end: Long?, hint: String?): Boolean {
        if (label.isBlank()) return false
        if (label.length > 320) return identify(label, start, end, hint)
        val key = Attempt(label, hint, start, end)
        return attempted.getOrPut(key) { identify(label, start, end, hint) }
    }

    private fun identify(label: String, start: Long, end: Long?, hint: String?): Boolean {
        val event = if (hint == "AEW") {
            aewShow(label)?.localEvent(start, end)
        } else if (hint == "UFC" || hint == "BOXING" || fightTag.containsMatchIn(label)) {
            fightLabel(label, hint)?.localEvent(start, end)
        } else {
            // Keep a recognized pairing under its verified competition and time,
            // even if a provider name has the wrong league or the event was canceled.
            if (!pairSeparator.containsMatchIn(label)) return false
            if (existing.identifiesPair(label, hint, start)) return true
            if (fuzzy?.recognizes(label, start, hint) == true) return true
            localTeamEvent(label, start, end, hint)
        }
        if (event == null || !event.inWindow()) return false
        candidates.add(event)
        return true
    }

    private fun SportsEvent.available(): Boolean {
        if (status == SportsStatus.FINAL || status == SportsStatus.POSTPONED || status == SportsStatus.CANCELED) return false
        return status == SportsStatus.LIVE || end == null || end > now
    }

    suspend fun reconcile() = reconcileSportsEvents(slate, candidates + numberedSlots.isolatedCards() + racing.candidates)

    suspend fun listings(): List<SportsListing> = listings(reconcile())

    suspend fun listings(
        reconciled: List<SportsEvent>,
        offsets: Map<String, ZoneOffset> = playlistOffsets(),
    ): List<SportsListing> {
        val events = reconciled.filter { it.inWindow() }
        val active = events.filter { it.available() }
        for (event in active) {
            boundary(event.start)
            boundary(event.end)
            for (segment in event.segments) boundary(segment.start)
            for (segment in event.guideSegments) boundary(segment.start)
        }
        val games = SportsMatcher(reconciled.mapNotNull { it.asGame() }, now, confirmedLive)
        val available = active.mapTo(hashSetOf()) { it.id }
        val live = active.filter { it.status == SportsStatus.LIVE }.mapTo(hashSetOf()) { it.id }
        val fights = FightMatcher(active, now, fightLabels)
        val wrestling = AewMatcher(active, now)
        val regional = RegionalBroadcasts(active)
        val feeds = mutableMapOf<String, MutableMap<ChannelKey, SportsFeed>>()
        boundary(racing.nextChange)
        racing.match(reconciled) { id, feed ->
            if (id in available) feeds.getOrPut(id) { linkedMapOf() }.putIfAbsent(feed.channel.key, feed)
        }
        for ((channel, programs, relevant, zone, feedStart) in rows) {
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
            val byName = screen(raw, games) != Signal.NONE
            for (hit in games.match(channel, programs, zone, byName)) {
                if (hit.game.id !in available) continue
                // A fresh status can keep a named matchup through an overrun.
                // A team name alone never identifies the broadcast.
                if (hit.timing != SportsTiming.GuideStart && (hit.game.start <= now || hit.game.id in live) &&
                    !(hit.game.id in confirmedLive && hit.evidence == SportsEvidence.EventChannel) &&
                    programs.any { now in it.start until it.end }) continue
                if (hit.evidence == SportsEvidence.EventChannel &&
                    (hit.game.start == 0L || !today) && feedStart == null) continue
                // An inferred clock can confirm an existing exact match only.
                // Keep other feeds unverified in the full list. For instance,
                // hockey coverage can start half an hour before puck drop.
                val offset = offsets[channel.playlist]
                val timing = if (offset != null && zone == null && hit.evidence == SportsEvidence.EventChannel &&
                    hit.timing == SportsTiming.Unverified && hit.game.id in scheduled &&
                    matchesPlaylistClock(raw, hit.game.start, offset)) {
                    SportsTiming.ProviderClock
                } else hit.timing
                add(hit.game.id, SportsFeed(channel, hit.evidence, timing))
            }
            for (program in relevant) {
                if (program.end <= now && confirmedLive.isEmpty()) continue
                wrestling.program(program, programs)?.let { event ->
                    if (program.end > now || event.id in confirmedLive) {
                        add(event.id, SportsFeed(channel, SportsEvidence.GuideTitle, SportsTiming.GuideStart))
                    }
                }
                regional.match(channel, program)?.takeUnless { event ->
                    program.end <= now && event.id !in confirmedLive ||
                        program.start > event.start && programs.any { event.start in it.start until it.end }
                }?.let { event ->
                    add(event.id, SportsFeed(channel, SportsEvidence.RegionalListing, SportsTiming.GuideStart))
                }
                if (program.end <= now) continue
                val (event, label) = fights.program(raw, program, programs) ?: continue
                val reason = if (fightLabels.label(program.title) != null) SportsEvidence.GuideTitle else SportsEvidence.GuideDescription
                add(event.id, SportsFeed(channel, reason, SportsTiming.GuideStart, label.segment))
            }
            // Same channel key and ordering as any other choice. Strict
            // evidence (including a regional listing) has first refusal.
            fuzzy?.match(channel, programs, relevant, zone, feedStart, now, confirmedLive) { game, source ->
                if (game.id in available) {
                    val timing = if (source == SportsEvidence.GuideTitle) SportsTiming.GuideStart else SportsTiming.ProviderClock
                    add(game.id, SportsFeed(channel, source, timing, fuzzy = true))
                }
            }
            if (!byName || !today && feedStart == null) continue
            if (feedStart != null) {
                wrestling.channel(raw, programs, zone)?.let { (event, timing) ->
                    add(event.id, SportsFeed(channel, SportsEvidence.EventChannel, timing))
                }
            }
            val (event, timing) = fights.channel(raw, programs, zone, feedStart) ?: continue
            add(event.id, SportsFeed(channel, SportsEvidence.EventChannel, timing, fightLabels.label(raw)?.segment))
        }
        return events.mapNotNull { event ->
            val options = feeds[event.id]?.values.orEmpty()
            if (event.local && options.isEmpty()) null else SportsListing(event, options.toList())
        }
    }
}

private val continuousReplay = Regex("""\b24\s*/\s*7\b(?!\s*/\s*\d)""")
private val sportsTokens = setOf(
    "nfl", "nba", "mlb", "nhl", "wnba", "ncaa", "ncaab", "ncaam", "ncaaw", "wncaab", "mbb", "wbb",
    "college", "ncaaf", "fbs", "fcs", "cfp", "march", "epl", "laliga", "liga", "ligamx", "serie", "seriea",
    "bundesliga", "ligue", "ligue1", "mls", "ucl", "premier", "champions", "ufc", "boxing", "pbc", "matchroom",
    "top", "golden", "football", "basketball", "baseball", "hockey", "soccer", "sports", "aew", "wrestling",
)
// Include the unsupported competition markers so the full matcher can
// still reject an otherwise plausible cross-competition fixture.
internal val competitionWords = SportsWordFilter(literal = true).also { words ->
    for (token in sportsTokens + listOf("wncaa", "wncaaf", "wncaaw", "wncaam", "nwsl", "usl", "wsl")) words.add(token)
}

private val screeningWords = SportsWordFilter().also { words ->
    for (token in sportsTokens + listOf("v", "vs", "versus", "at")) words.add(token)
}

// A word from a competition or known team needs the full matcher.
// A bare separator can support later discovery, except in news titles.
private enum class Signal { NONE, PAIR, CHECK }

private fun screen(text: String, matcher: SportsMatcher): Signal {
    var signal = Signal.NONE
    var start = 0
    var accented = false
    var hash = 0
    for (i in 0..text.length) {
        if (i < text.length) {
            val c = text[i]
            if (c == '@') signal = Signal.PAIR
            if (c.isLetterOrDigit()) {
                if (c.code > 127) accented = true
                hash = hash * 31 + c.lowercaseChar().code
                continue
            }
            // The exact matcher strips apostrophes and combining marks.
            if (matcher.hasNames && (c == '’' || c == '\'' ||
                c.code > 127 && Character.getType(c) == Character.NON_SPACING_MARK.toInt())) return Signal.CHECK
        }
        if (i > start && (accented || screeningWords.accepts(hash) || matcher.plausibleHash(hash))) {
            val token = text.substring(start, i).lowercase()
            if (token in sportsTokens || matcher.plausibleToken(token)) return Signal.CHECK
            if (accented && matcher.hasNames && matcher.plausibleToken(sportsWords(token))) return Signal.CHECK
            if (token == "v" || token == "vs" || token == "versus" || token == "at") signal = Signal.PAIR
        }
        hash = 0
        accented = false
        start = i + 1
    }
    return signal
}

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
    private val regional = SportsWordFilter().also { words ->
        for (token in listOf("yes", "monumental", "mnmt", "washington")) words.add(token)
    }
    private val stations = hashMapOf<String, String?>()
    private val byStation = events.flatMap { event ->
        event.broadcasters.mapNotNull(::station).distinct().map { it to event }
    }.groupBy({ it.first }, { it.second })

    fun match(channel: LiveChannel, program: GuideProgram): SportsEvent? {
        if (byStation.isEmpty() || program.description.isNotBlank()) return null
        val raw = channel.providerName
        if (!regional.possible(raw)) return null
        val id = if (raw in stations) stations[raw] else station(raw).also {
            if (stations.size < 512 && raw.length <= 320) stations[raw] = it
        }
        val events = byStation[id] ?: return null
        val league = sportsCompetition(program.title) ?: return null
        val title = sportsWords(program.title)
        if (title != league.lowercase() && title !in setOf("nba basketball", "nhl hockey", "mlb baseball")) return null
        return events.singleOrNull { it.league == league && abs(it.start - program.start) <= SPORTS_START_SLOP &&
            it.start < program.end }
    }
}
