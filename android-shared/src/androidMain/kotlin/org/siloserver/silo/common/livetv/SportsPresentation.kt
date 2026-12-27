package org.siloserver.silo.common.livetv

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.text.Normalizer
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Date
import java.util.Locale
import org.siloserver.silo.common.R

internal data class SportsLeague(val name: String, val sport: Int)

internal val sportsLeagues = linkedMapOf(
    "NFL" to SportsLeague("NFL", R.string.sports_football),
    "NCAAF" to SportsLeague("NCAA Football", R.string.sports_football),
    "NBA" to SportsLeague("NBA", R.string.sports_basketball),
    "NCAAB" to SportsLeague("NCAA Men’s Basketball", R.string.sports_basketball),
    "WNCAAB" to SportsLeague("NCAA Women’s Basketball", R.string.sports_basketball),
    "NHL" to SportsLeague("NHL", R.string.sports_hockey),
    "MLB" to SportsLeague("MLB", R.string.sports_baseball),
    "EPL" to SportsLeague("Premier League", R.string.sports_soccer),
    "LALIGA" to SportsLeague("La Liga", R.string.sports_soccer),
    "BUNDESLIGA" to SportsLeague("Bundesliga", R.string.sports_soccer),
    "SERIEA" to SportsLeague("Serie A", R.string.sports_soccer),
    "LIGUE1" to SportsLeague("Ligue 1", R.string.sports_soccer),
    "MLS" to SportsLeague("MLS", R.string.sports_soccer),
    "LIGAMX" to SportsLeague("Liga MX", R.string.sports_soccer),
    "UCL" to SportsLeague("UEFA Champions League", R.string.sports_soccer),
    "UFC" to SportsLeague("UFC", R.string.sports_mma),
    "BOXING" to SportsLeague("Boxing", R.string.sports_boxing),
    "AEW" to SportsLeague("AEW", R.string.sports_wrestling),
    "NASCAR_CUP" to SportsLeague("NASCAR Cup Series", R.string.sports_motorsports),
    "NASCAR_OREILLY" to SportsLeague("NASCAR O’Reilly Auto Parts Series", R.string.sports_motorsports),
    "NASCAR_TRUCK" to SportsLeague("NASCAR Craftsman Truck Series", R.string.sports_motorsports),
    "F1" to SportsLeague("Formula 1", R.string.sports_motorsports),
    "INDYCAR" to SportsLeague("IndyCar Series", R.string.sports_motorsports),
    "MOTOGP" to SportsLeague("MotoGP", R.string.sports_motorsports),
)

enum class SportsFilter { DAY, SPORT, LEAGUE, PLAYLIST }
data class SportsOption(val id: String, val label: String)
data class SportsMenu(val filter: SportsFilter, val title: String, val current: SportsOption, val options: List<SportsOption>)

sealed interface SportsChannelRow {
    val key: Any
}

sealed interface SportsGroupRow : SportsChannelRow {
    override val key: String
    val count: Int
}

data class SportsAffiliateGroup(override val count: Int, val playlist: String? = null) : SportsGroupRow {
    override val key = if (playlist == null) "local-affiliates" else "local-affiliates:$playlist"
}

data class SportsPlaylistGroup(val playlist: String, val name: String, override val count: Int) : SportsGroupRow {
    override val key = "playlist:$playlist"
}

/** Only the sort preference persists. Keep disclosure state local to one event,
 * independent of the changing counts, labels and positions during discovery. */
@Stable
class SportsChannelSections {
    private var toggled by mutableStateOf(emptySet<String>())

    fun expanded(row: SportsGroupRow) = (row is SportsPlaylistGroup) != (row.key in toggled)

    fun toggle(row: SportsGroupRow) {
        toggled = if (row.key in toggled) toggled - row.key else toggled + row.key
    }
}

data class SportsChoice(
    val channel: LiveChannel,
    val name: String,
    val playlist: String,
    val reason: String,
    val segment: String?,
    val groupName: String? = null,
    val canOmitReason: Boolean = false,
    val fuzzy: Boolean = false,
    val coverage: String? = null,
    val coverageStart: Long? = null,
) : SportsChannelRow {
    override val key get() = channel.key
    val source get() = if (groupName == null) playlist else "$playlist  ·  $groupName"
    val subtitle get() = if (coverage == null) "$source  ·  $reason" else "$coverage  ·  $source  ·  $reason"
}

data class SportsCard(
    val id: String,
    val title: String,
    val league: String,
    val code: String,
    val section: String,
    val status: String,
    val time: String,
    val live: Boolean,
    val upcoming: Boolean,
    val count: String,
    val feeds: List<SportsChoice>,
    val bouts: List<String>,
    val participants: List<SportsFavorite>,
    val favorite: Boolean,
    val score: String?,
    // List rows need the count. Format feed and bout details only for the
    // one open event, not every channel in a full day's schedule.
    val hasChannels: Boolean = feeds.isNotEmpty(),
    val groupedAffiliates: Int = 0,
    val playlistOrder: List<String> = feeds.map { it.channel.playlist }.distinct(),
    val progress: String? = null,
    val warnEarlyTune: Boolean = upcoming,
) {
    val scoreLine get() = if (score != null && progress != null) "$score · $progress" else score
    val canSort get() = playlistOrder.size > 1
    val isMotorsport get() = code in raceLeagues

    fun channelRows(sort: SportsChannelSort, sections: SportsChannelSections): List<SportsChannelRow> {
        if (!canSort || sort == SportsChannelSort.Default) {
            if (groupedAffiliates == 0) return feeds
            return buildList { addFeeds(feeds, groupedAffiliates, null, sections) }
        }
        // Group after ranking so each playlist retains the same feed priority.
        val byPlaylist = feeds.groupBy { it.channel.playlist }
        val locals = feeds.takeLast(groupedAffiliates).groupingBy { it.channel.playlist }.eachCount()
        return buildList {
            for (id in playlistOrder) {
                val choices = byPlaylist.getValue(id)
                val header = SportsPlaylistGroup(id, choices.first().playlist, choices.size)
                add(header)
                if (sections.expanded(header)) addFeeds(choices, locals[id] ?: 0, id, sections)
            }
        }
    }

    private fun MutableList<SportsChannelRow>.addFeeds(
        choices: List<SportsChoice>, locals: Int, playlist: String?, sections: SportsChannelSections,
    ) {
        // A playlist whose only matches are local stations needs no second heading.
        if (locals == 0 || locals == choices.size) {
            addAll(choices)
        } else {
            val header = SportsAffiliateGroup(locals, playlist)
            addAll(choices.subList(0, choices.size - locals))
            add(header)
            if (sections.expanded(header)) addAll(choices.takeLast(locals))
        }
    }
}

data class SportsBoard(
    val cards: List<SportsCard>,
    val menus: List<SportsMenu>,
    val details: SportsCard?,
    val detailsFor: (String) -> SportsCard?,
    val updating: Boolean,
    val checking: Boolean,
    val notice: String?,
    val empty: String,
    val canShowAll: Boolean,
) {
    // Keep populated guides interactive during a score check or channel scan.
    val loading: Boolean get() = updating && cards.isEmpty()
}

internal data class SportsFilters(
    val day: LocalDate? = null,
    val sport: String = "",
    val league: String = "",
    val playlist: String = "",
    val query: String = "",
    val favoritesOnly: Boolean = false,
)

private val nonspacing = Regex("\\p{M}+")
internal fun searchableSportsText(text: String) =
    Normalizer.normalize(text, Normalizer.Form.NFD).replace(nonspacing, "").lowercase()

// Terms are space padded so Q1 cannot find Q10 and NNS cannot find
// Pennsylvania. Keep ordinary partial searches for tracks and race names.
private fun raceTerm(value: String) = " " + raceWords(value) + " "
private fun raceQuery(value: String): String {
    if (value.isEmpty()) return ""
    val words = raceWords(value)
    val code = words.length in 2..5 && ' ' !in words &&
        (words == "sq" || words.any(Char::isDigit) && sessionPattern.matches(words) ||
            raceSeries(words, "nascar") in raceLeagues)
    return if (code) " $words " else words
}

/** Extract safe text once on the discovery worker. Search, favorites and
 * clock ticks can then reuse it without rechecking every string for results. */
internal class SportsRowText(listing: SportsListing, private val groups: Map<String, Map<String, String>> = emptyMap()) {
    val channels = SportsChannelOrder(listing, groups)
    fun groupName(channel: LiveChannel): String? = groups[channel.playlist]?.get(channel.groupId)?.trim()
    val event = listing.event
    val title = event.safeTitle()
    val session = if (event.race == null) null else event.raceSessionLabel()
    val participants = if (event.race == null) event.favoriteOptions() else emptyList()
    private val terms = buildSet {
        if (session != null) {
            add(raceTerm(title))
            if (!raceOutcome(event.title)) add(raceTerm(event.title))
            sportsLeagues[event.league]?.let { add(raceTerm(it.name)) }
            for (alias in event.raceSearchTerms()) if (!raceOutcome(alias)) add(raceTerm(alias))
            return@buildSet
        }
        val searchTitle = searchableSportsText(title)
        add(searchTitle)
        if (event.league == "AEW") {
            add(searchTitle.replaceFirst("aew", "all elite wrestling"))
        }
        fun addNames(person: SportsParticipant) {
            addAll(clubNames(event.league, sportsWords(person.name)))
            for (raw in person.aliases + person.name) {
                val name = if (event.isFight) raw.fighterDisplayName() else raw
                if (!sportsOutcome(name)) add(searchableSportsText(name))
            }
        }
        event.home?.let(::addNames)
        event.away?.let(::addNames)
        for (bout in event.bouts) if (bout.onCard) {
            addNames(bout.first)
            addNames(bout.second)
        }
    }
    fun matches(query: String, racingQuery: String = raceQuery(query)): Boolean {
        if (query.isEmpty()) return true
        val needle = if (session == null) query else racingQuery
        return needle.isNotEmpty() && terms.any { it.contains(needle) }
    }
}

internal enum class SportsSection(val text: Int) {
    LIVE(R.string.sports_live_now),
    SOON(R.string.sports_starting_soon),
    UPCOMING(R.string.sports_upcoming),
    OTHER(R.string.sports_schedule),
    PLAYLIST(R.string.sports_from_playlists),
    COMPLETE(R.string.sports_finished),
    DATE_ONLY(R.string.sports_date_only),
}

// Give the live feed time to catch up without inferring play from the schedule.
internal val SportsEvent.startingSoonUntil: Long get() = start + 10 * 60L

internal fun SportsEvent.section(now: Long): SportsSection = when {
    dateOnlyRace -> SportsSection.DATE_ONLY
    status == SportsStatus.LIVE -> SportsSection.LIVE
    status == SportsStatus.FINAL || status == SportsStatus.CANCELED -> SportsSection.COMPLETE
    status == SportsStatus.DELAYED || status == SportsStatus.POSTPONED -> SportsSection.OTHER
    start <= 0L || now >= startingSoonUntil -> SportsSection.OTHER
    start <= now + 3_600 -> SportsSection.SOON
    else -> SportsSection.UPCOMING
}

private val raceSessions = mapOf(
    "race" to R.string.sports_race,
    "sprint" to R.string.sports_sprint,
    "sprint qualifying" to R.string.sports_sprint_qualifying,
    "qualifying" to R.string.sports_qualifying,
    "practice" to R.string.sports_practice,
    "free practice" to R.string.sports_free_practice,
    "final practice" to R.string.sports_final_practice,
    "fast friday" to R.string.sports_fast_friday,
    "high line and final practice" to R.string.sports_high_line_final,
    "test" to R.string.sports_race_test,
)
private val sessionParts = Regex("""([a-z ]+?)(?: (\d+))?(?: day (\d+))?""")
private val raceInTitle = Regex("""(?i)\b(?:race|all[ -]star open)\b""")

private val footballClock = Regex("""(?:0?[0-9]|1[0-4]):[0-5][0-9]|15:00""")
private val quarters = setOf("Q1", "Q2", "Q3", "Q4")
private val quarterPeriods = quarters + setOf("HT", "OT")
private val collegeHalves = setOf("1H", "2H", "HT", "OT")
private val hockeyPeriods = setOf("P1", "P2", "P3", "OT", "SO")
private val soccerPeriods = setOf("1H", "2H", "HT", "ET")

private val reasonStrings = mapOf(
    SportsEvidence.GuideTitle to R.string.sports_guide_title,
    SportsEvidence.GuideDescription to R.string.sports_guide_description,
    SportsEvidence.EventChannel to R.string.sports_event_name,
    SportsEvidence.TeamChannel to R.string.sports_team_channel,
    SportsEvidence.RegionalListing to R.string.sports_regional,
)

internal class SportsPresentation(
    private val context: Context,
    private val now: Long,
    private val today: LocalDate,
    private val playlists: Map<String, String>,
    private val filters: SportsFilters,
    private val settings: SportsPreferences = SportsPreferences(),
    protected: Boolean = false,
    private val stale: Boolean = false,
    private val results: Map<String, SportsEvent> = emptyMap(),
    scannedMatching: SportsMatching = settings.channelMatching,
    private val names: Map<String?, LiveNameOverrides> = emptyMap(),
    private val hiddenChannels: Set<ChannelKey> = emptySet(),
) {
    // A stricter setting takes effect immediately. Keep the previous
    // exact choices usable until the new scan qualifies additional rows.
    private val includeFuzzy = settings.channelMatching != SportsMatching.Strict && scannedMatching <= settings.channelMatching
    private val hidden = settings.hideScores || protected
    private val showGameClock = settings.showGameClock
    private val localAffiliates = settings.localAffiliates
    private val favorites = settings.favorites.mapTo(mutableSetOf()) { it.key }
    private val strings = hashMapOf<Int, String>()
    private val groupLabels = hashMapOf<String, String>()
    private fun text(id: Int) = strings.getOrPut(id) { context.getString(id) }
    private fun SportsEvent.liveProgress(): String? {
        if (status != SportsStatus.LIVE || period == null) return null
        val sport = sportsLeagues[league]?.sport
        val allowed = when (sport) {
            R.string.sports_football -> quarterPeriods
            R.string.sports_basketball -> if (league == "NCAAB") collegeHalves else quarterPeriods
            R.string.sports_hockey -> hockeyPeriods
            R.string.sports_soccer -> soccerPeriods
            else -> return null
        }
        if (period !in allowed) return null
        if (showGameClock && sport == R.string.sports_football && period in quarters &&
            clock != null && footballClock.matches(clock)) return "$period $clock"
        return if (period == "HT") text(R.string.sports_halftime) else period
    }
    private val time = DateFormat.getTimeFormat(context)
    private val times = hashMapOf<Long, String>()
    private fun clock(value: Long) = times.getOrPut(value) { time.format(Date(value * 1000L)) }
    private val counts = hashMapOf<Int, String>()
    private val dateFormat = DateTimeFormatter.ofPattern("EEE, MMM d", Locale.getDefault())
    private val query = searchableSportsText(filters.query.trim())
    private val racingQuery = raceQuery(query)

    private fun displayTitle(row: SportsRowText): String {
        val session = row.session ?: return row.title
        if (session == "race" && raceInTitle.containsMatchIn(row.title)) return row.title
        val parts = sessionParts.matchEntire(session) ?: return row.title
        val (kind, number, day) = parts.destructured
        var label = text(raceSessions[kind] ?: return row.title)
        if (number.isNotEmpty()) label = context.getString(R.string.sports_numbered_session, label, number)
        if (day.isNotEmpty()) label = context.getString(R.string.sports_test_day, label, day)
        if (row.title.equals(label, ignoreCase = true)) return row.title
        return context.getString(R.string.sports_race_session, label, row.title)
    }

    // A provider's broadcast can start on a different local date. Never
    // substitute the listing time for an unconfirmed official start.
    private fun coverageLabel(start: Long): String {
        val date = Instant.ofEpochSecond(start).atZone(ZoneId.systemDefault()).toLocalDate()
        val label = if (date == (filters.day ?: today)) clock(start) else
            context.getString(R.string.sports_coverage_date_time, dateFormat.format(date), clock(start))
        return context.getString(R.string.sports_coverage_starts, label)
    }

    private fun menu(filter: SportsFilter, title: Int, current: String, options: List<SportsOption>) =
        SportsMenu(filter, text(title), options.find { it.id == current } ?: options.first(), options)

    fun menus(): List<SportsMenu> {
        val dates = (0L..6L).map {
            val date = today.plusDays(it)
            val name = when (it) {
                0L -> text(R.string.sports_today)
                1L -> text(R.string.sports_tomorrow)
                else -> dateFormat.format(date)
            }
            SportsOption(date.toString(), name)
        }
        val sports = sportsLeagues.values.map { it.sport }.distinct().map { SportsOption(it.toString(), text(it)) }
        val leagues = sportsLeagues.filterValues { filters.sport.isEmpty() || filters.sport == it.sport.toString() }
        val racing = filters.sport == R.string.sports_motorsports.toString()
        val leagueTitle = if (racing) R.string.sports_series else R.string.sports_league
        val allLeagues = if (racing) R.string.sports_all_series else R.string.sports_all_leagues
        return listOf(
            menu(SportsFilter.DAY, R.string.sports_date, (filters.day ?: today).toString(), dates),
            menu(SportsFilter.SPORT, R.string.sports_sport, filters.sport,
                listOf(SportsOption("", text(R.string.sports_all_sports))) + sports),
            menu(SportsFilter.LEAGUE, leagueTitle, filters.league,
                listOf(SportsOption("", text(allLeagues))) + leagues.map { SportsOption(it.key, it.value.name) }),
            menu(SportsFilter.PLAYLIST, R.string.sports_playlist, filters.playlist,
                listOf(SportsOption("", text(R.string.sports_all_playlists))) + playlists.map { SportsOption(it.key, it.value) }),
        )
    }

    fun cards(rows: List<SportsRowText>): List<SportsCard> {
        val matches = rows.filter {
            val code = it.event.league
            (filters.league.isEmpty() || filters.league == code) &&
                (filters.sport.isEmpty() || filters.sport == sportsLeagues[code]?.sport?.toString()) &&
                (it.matches(query, racingQuery) || it.session != null && racingQuery.isNotEmpty() &&
                    raceTerm(displayTitle(it)).contains(racingQuery)) &&
                (!filters.favoritesOnly || it.participants.any { person -> person.key in favorites })
        }
        // A station time can indicate a rebroadcast. Keep these suggestions
        // separate when a schedule is present. With no schedule at all,
        // retain the normal chronological sections for local discovery.
        val scheduled = matches.any { !it.event.local }
        fun group(event: SportsEvent) = when {
            event.dateOnlyRace -> SportsSection.DATE_ONLY
            scheduled && event.local -> SportsSection.PLAYLIST
            else -> section(event)
        }
        return matches.sortedWith(compareBy({ group(it.event) }, { section(it.event) },
            { it.event.start.takeIf { start -> start != 0L } ?: Long.MAX_VALUE }, { it.event.id }))
            .map { card(it, details = false, group = group(it.event)) }
    }

    private fun section(event: SportsEvent): SportsSection {
        val section = event.section(now)
        return if (stale && section == SportsSection.LIVE) SportsSection.OTHER else section
    }

    fun card(row: SportsRowText, details: Boolean = true, group: SportsSection = section(row.event)): SportsCard {
        val event = row.event
        // Only results come from the latest poll. Keep the matched event's
        // local segment times, ranked feeds and prepared search text.
        val latest = if (event.local) event else results[event.id] ?: event
        val section = section(event)
        val people = row.participants
        fun included(feed: SportsFeed): Boolean {
            if (settings.excludes(feed.channel.key, hiddenChannels)) return false
            if (feed.fuzzy && !includeFuzzy) return false
            val id = feed.channel.playlist
            return id in playlists && (filters.playlist.isEmpty() || filters.playlist == id)
        }
        val main = row.channels.main
        val locals = if (localAffiliates == LocalAffiliates.Hide) emptyList() else row.channels.affiliates
        val localCount = locals.count(::included)
        val total = main.count(::included) + localCount
        val feeds = if (!details) emptyList() else (main + locals).filter(::included).mapIndexed { index, feed ->
            val channel = feed.channel
            val name = playlists.getValue(channel.playlist)
            val reason = text(reasonStrings.getValue(feed.evidence))
            val warning = if (feed.timing == SportsTiming.Unverified) text(R.string.sports_unconfirmed) else null
            val custom = names[channel.playlist]
            val display = custom?.channels?.get(channel.id) ?:
                if (event.race != null) channel.providerName else channel.name
            val label = if (hidden) display.sportsChannelLabel(context.getString(R.string.sports_feed, index + 1),
                racing = event.race != null) else display
            val coverage = feed.coverageStart?.takeIf { event.race != null && it > 0L }?.let(::coverageLabel)
            val times = feed.segment?.split(" · ")?.mapNotNull { segment ->
                event.segmentStart(segment)?.let { "$segment ${clock(it)}" }
            }.orEmpty()
            val groupLabel = channel.groupId?.let { custom?.groups?.get("group-$it") } ?: row.groupName(channel)
            val groupName = groupLabel?.takeUnless { hidden && event.race != null && raceOutcome(it) }?.let { group ->
                groupLabels.getOrPut(group) { group.sportsDescription(hidden) }
            }?.takeIf { it.isNotBlank() }
            val info = (listOfNotNull(warning) + times + reason).joinToString(" · ")
            SportsChoice(channel, label, name, info, feed.segment, groupName,
                canOmitReason = groupName != null && coverage == null && warning == null && times.isEmpty() &&
                    feed.evidence != SportsEvidence.RegionalListing, fuzzy = feed.fuzzy,
                coverage = coverage, coverageStart = feed.coverageStart)
        }
        val playlistOrder = if (feeds.isEmpty()) emptyList() else {
            val matching = feeds.mapTo(mutableSetOf()) { it.channel.playlist }
            playlists.keys.filter { it in matching }
        }
        val timeLabel = when {
            event.start > 0L -> clock(event.start)
            event.race != null -> text(R.string.sports_time_tbd)
            else -> text(R.string.sports_time_unknown)
        }
        val status = when (event.status) {
            SportsStatus.LIVE -> if (event.dateOnlyRace) timeLabel else
                text(if (stale) R.string.sports_stale else R.string.sports_live)
            SportsStatus.FINAL -> text(R.string.sports_final)
            SportsStatus.CANCELED -> text(R.string.sports_canceled)
            SportsStatus.DELAYED -> text(R.string.sports_delayed)
            SportsStatus.POSTPONED -> text(R.string.sports_postponed)
            else -> timeLabel
        }
        val count = counts.getOrPut(total) {
            if (total == 0) text(R.string.sports_no_feeds)
            else context.resources.getQuantityString(R.plurals.sports_channels, total, total)
        }
        val bouts = if (!details) emptyList() else latest.bouts.filter { it.onCard }.map { bout ->
            val line = bout.presentation(hidden, ::clock)
            when {
                hidden -> line
                stale && bout.status == SportsStatus.FINAL && !bout.result.isNullOrBlank() ->
                    context.getString(R.string.sports_stale_score, line)
                !stale && bout.status == SportsStatus.LIVE -> line + " · " + text(R.string.sports_live)
                else -> line
            }
        }.filter { it.isNotBlank() }
        val score = if (hidden) null else latest.visibleScore()?.let {
            if (stale) context.getString(R.string.sports_stale_score, it) else it
        }
        val upcoming = event.start > now && (section == SportsSection.SOON || section == SportsSection.UPCOMING)
        return SportsCard(
            event.id, displayTitle(row), sportsLeagues[event.league]?.name ?: event.league, event.league,
            text(group.text), status, timeLabel, section == SportsSection.LIVE,
            upcoming, count, feeds, bouts,
            people, people.any { it.key in favorites }, score, total > 0,
            groupedAffiliates = if (details && localAffiliates == LocalAffiliates.Collapsed && total > localCount)
                localCount else 0,
            playlistOrder = playlistOrder,
            progress = if (score != null && !stale) latest.liveProgress() else null,
            warnEarlyTune = upcoming || event.dateOnlyRace && feeds.any { (it.coverageStart ?: 0L) > now },
        )
    }

    fun notice(metadata: SportsMetadata, complete: Boolean): String? = when {
        metadata.stale && metadata.updatedAt != null ->
            context.getString(R.string.sports_last_known, clock(metadata.updatedAt))
        metadata.updatedAt == null -> text(R.string.sports_local_only)
        !complete || metadata.partial -> text(R.string.sports_partial)
        else -> null
    }
}
