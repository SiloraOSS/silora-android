package org.siloserver.silo.common.livetv

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import org.siloserver.silo.common.BuildConfig
import org.siloserver.silo.common.R

internal data class SportsInput(
    val search: SearchPlaylist,
    val groups: List<LiveGroup>?,
    val assignments: Map<Long, EpgAssignment>,
    val enabled: List<String>,
    val titles: GuideTitleSnapshot?,
    val range: GuideRange,
)

internal fun PlaylistGuide.sportsInput() = SportsInput(
    SearchPlaylist(this, catalog, schedules.index, catalogProblem != null || schedules.indexFailed),
    groups,
    schedules.currentAssignments, schedules.enabledIds, schedules.titles, schedules.range,
)

// Scores can change while a viewer is choosing a channel. A new fixture,
// different opponents or a revised status must instead invalidate the check.
internal fun List<SportsEvent>.sameSlate(other: List<SportsEvent>): Boolean {
    if (this === other) return true
    fun SportsEvent.withoutResults() = copy(
        homeScore = null, awayScore = null, result = null, period = null, clock = null,
        bouts = bouts.map { it.copy(result = null) },
    )
    if (size != other.size) return false
    // UTC pages can swap order when just one of them receives a score.
    val byId = if (indices.any { this[it].id != other[it].id }) other.associateBy { it.id } else null
    return indices.all { i ->
        val next = if (byId == null) other[i] else byId[this[i].id] ?: return false
        this[i] == next || this[i].withoutResults() == next.withoutResults()
    }
}

internal const val SPORTS_LISTING_SECONDS = 240L

// Regroup the visible cards at the cutoff without expiring the channel scan.
internal fun SportsSchedule.secondsToNextDisplayTick(now: Long, expiresAt: Long?): Long {
    var next = now + 30L
    if (expiresAt != null && expiresAt > now) next = minOf(next, expiresAt)
    for ((event) in listings) {
        val cutoff = event.startingSoonUntil
        if (cutoff > now && cutoff < next && event.section(now) == SportsSection.SOON) next = cutoff
    }
    return next - now
}

// Keep only the most recent discovery for this Live TV session. XMLTV readers
// and catalogs are replaced as units. The small provider cache, however,
// may change independently as the player or ordinary guide reads a row.
internal class SportsRead(
    private val inputs: List<SportsInput>,
    private val events: List<SportsEvent>,
    private val from: Long,
    private val until: Long,
    private val sampled: Long,
    private val elapsed: Long = SystemClock.elapsedRealtime() / 1000,
    val revision: Int = 0,
    val confirmedLive: Set<String> = emptySet(),
    val matching: SportsMatching = SportsMatching.Strict,
) {
    private val api = inputs.map { it.programs() }

    fun sameGroups(latest: List<SportsInput>) = inputs.size == latest.size && inputs.indices.all { i ->
        inputs[i].search.source.key == latest[i].search.source.key && inputs[i].groups == latest[i].groups
    }

    private fun SportsInput.programs(): Map<Long, List<GuideProgram>> {
        if (EpgSource.PROVIDER.id !in enabled) return emptyMap()
        // A visit to the player often fills an empty row. It contributes
        // exactly the same evidence as a cache miss.
        return search.source.schedules.searchSnapshot().filterValues { it.programs.isNotEmpty() }
            .mapValues { it.value.programs }
    }

    // Undated ET/PT/UTC clocks can roll into a different provider day.
    fun expiresAt(schedule: SportsSchedule) =
        minOf(sampled + SPORTS_LISTING_SECONDS, schedule.nextChange, (sampled / 3600 + 1) * 3600)

    // The four-minute deadline and Refresh require a new scan, but neither
    // changes which other games can compete for the selected slot. Recheck
    // just that row if the complete discovery still has the same inputs.
    fun tuneEvidence(
        latest: List<SportsInput>, slate: List<SportsEvent>, start: Long, end: Long, now: Long,
        schedule: SportsSchedule, elapsedNow: Long = SystemClock.elapsedRealtime() / 1000,
    ): SportsSchedule? = schedule.takeIf {
        // An early batch can establish the label clock, never the full set
        // of competing fixtures. Both expire when their source rows change.
        (it.complete || it.playlistOffsets.isNotEmpty()) && now < it.nextChange &&
            current(latest, slate, start, end, now, elapsedNow = elapsedNow)
    }

    fun current(
        latest: List<SportsInput>, slate: List<SportsEvent>, start: Long, end: Long, now: Long,
        schedule: SportsSchedule? = null,
        elapsedNow: Long = SystemClock.elapsedRealtime() / 1000,
    ): Boolean =
        (schedule == null || schedule.complete && now < expiresAt(schedule)) &&
            from == start && until == end && now >= sampled && now / 3600 == sampled / 3600 &&
            // A wall clock correction can stay inside the same four-minute window.
            abs((now - sampled) - (elapsedNow - elapsed)) <= 1 &&
            inputs == latest && events.sameSlate(slate) &&
            inputs.indices.all { i ->
                val input = inputs[i]
                input.search.source.sportsInput() == input && input.programs() == api[i]
            }
}

private class Tune(val event: SportsEvent, val feed: SportsChoice, val play: (LiveChannel) -> Unit)

private suspend fun SportsSchedule.prepare(inputs: List<SportsInput>) = withContext(Dispatchers.Default) {
    val groups = inputs.associate { input ->
        input.search.source.key to input.groups.orEmpty().associate { it.id to it.name }
    }
    listings.map {
        ensureActive()
        SportsRowText(it, groups)
    }
}

// A provider can reuse an event ID after changing a kickoff or an opponent.
// Result-only updates must not interrupt a selection already being checked.
internal fun SportsEvent.sameBroadcastAs(other: SportsEvent): Boolean {
    fun SportsParticipant.identity() = id?.takeIf { it.isNotBlank() } ?: name
    fun SportsEvent.lineup() = bouts.filter { it.onCard }.map {
        listOf(it.first.identity(), it.second.identity(), it.segment, it.start)
    }
    return id == other.id && league == other.league && start == other.start &&
        (league != "AEW" || title == other.title) &&
        race == other.race && (race == null || title == other.title && status == other.status) &&
        home?.identity() == other.home?.identity() && away?.identity() == other.away?.identity() &&
        (!isFight || title == other.title && segments == other.segments && lineup() == other.lineup()) &&
        other.status !in setOf(SportsStatus.POSTPONED, SportsStatus.CANCELED, SportsStatus.FINAL)
}

internal fun sportsPlaylistLabels(sources: Collection<PlaylistGuide>): Map<String, String> {
    val names = mutableSetOf<String>()
    return sources.associate { source ->
        val name = source.playlist.name
        var label = name
        var n = 2
        while (!names.add(label.lowercase())) label = "$name (${n++})"
        source.key to label
    }
}

internal fun SportsSchedule.replacementFor(event: SportsEvent): SportsListing? =
    listings.firstOrNull { it.event.id == event.id }
        ?: listings.singleOrNull { equivalentSportsEvent(it.event, event) }

/** Only follow an existing selection when its advertised date resolves
 * to a different local day inside the visible seven-day schedule. */
internal fun SportsEvent.confirmedDay(
    events: List<SportsEvent>, today: LocalDate, zone: ZoneId,
): LocalDate? {
    if (!dateOnlyRace) return null
    val replacement = events.singleOrNull {
        it.id == id && it.league == league && it.race != null && it.start > 0
    } ?: return null
    val resolved = replacement.raceDay(zone)
    return resolved.takeIf { it != raceDay(zone) && it >= today && it < today.plusDays(7) }
}

/** Rebuild the selected matchup from its own row when possible. Team-only
 * channels and fight segments can depend on other stations' listings. */
internal suspend fun SportsEvent.recheckFeed(
    key: ChannelKey,
    segment: String?,
    events: List<SportsEvent>,
    playlists: List<SearchPlaylist>,
    from: Long,
    until: Long,
    now: Long,
    evidence: List<SportsEvent>? = null,
    requireIndependentRow: Boolean = false,
    confirmedLive: Set<String> = emptySet(),
    matching: SportsMatching = SportsMatching.Strict,
    checkedOffsets: Map<String, ZoneOffset> = emptyMap(),
): SportsFeed? {
    if (requireIndependentRow && isFight) return null
    val source = playlists.singleOrNull { it.source.key == key.playlist } ?: return null
    val current = withContext(Dispatchers.Default) { source.catalog?.firstOrNull { it.id == key.id } } ?: return null
    // Always reload the selected row and rematch it at the current time.
    // On unchanged inputs its competitors and cross-station segment times
    // are already known. Never retain the raw XML rows between scans.
    val targeted = requireIndependentRow || evidence != null || !local && !(isFight && segment != null)
    val candidates = if (targeted) listOf(source.copy(catalog = listOf(current))) else playlists
    val check = discoverSportsEvents(events, candidates, from, until, now, selectedOnly = targeted, evidence = evidence,
        confirmedLive = confirmedLive, matching = matching, checkedOffsets = checkedOffsets)
    if ((requireIndependentRow || evidence != null) && !check.complete) return null
    val hit = check.replacementFor(this) ?: return null
    if (!sameBroadcastAs(hit.event)) return null
    if (segment != null && segment.split(" · ").any { segmentStart(it) != hit.event.segmentStart(it) }) return null
    val feed = hit.feeds.firstOrNull { it.channel.key == key && it.segment == segment } ?: return null
    if (!requireIndependentRow) return feed
    // A feed such as "20:20 Lions at Vikings" names the matchup even
    // without a time zone. It must independently reproduce the same
    // untimed event, never choose a kickoff or a leg of a doubleheader.
    return when (feed.evidence) {
        SportsEvidence.TeamChannel, SportsEvidence.RegionalListing -> null
        SportsEvidence.EventChannel -> feed.takeIf { it.timing != SportsTiming.Unverified || local && start == 0L }
        SportsEvidence.GuideTitle, SportsEvidence.GuideDescription -> feed
    }
}

/** A poll can finish during or after a slow XMLTV read. If the events
 * haven't changed, a scan begun since that request already covers it.
 * Collect serially so later polls never starve a slow scan. */
internal suspend fun <T> observeSportsScans(
    polls: Flow<Long>,
    current: () -> Boolean,
    scan: suspend (Long) -> T,
    publish: (T) -> Unit,
    clock: () -> Long = ::clockSeconds,
    reusable: (Long) -> Boolean = { false },
) {
    var sampledAt = Long.MIN_VALUE
    // Coalesce reader restoration and a fast metadata reply.
    delay(100)
    polls.collect { requestedAt ->
        val now = clock()
        if ((requestedAt <= sampledAt && now >= sampledAt) || !current() || reusable(now)) return@collect
        val rows = scan(now)
        currentCoroutineContext().ensureActive()
        if (current()) publish(rows)
        sampledAt = now
    }
}

/** Retain one instance in the Live TV visit, including while a game is playing.
 * Only observe it on the visible guide. Disposing the screen stops requests and pending tunes. */
class SportsGuideState(private val session: Session = Session()) {
    // The TV browser can be rebuilt after Settings or playlist management.
    // Keep only the choices and public date pages across reader replacement.
    class Session {
        internal val filters = mutableStateOf(SportsFilters())
        internal var calendar: SportsCalendar? = null
    }

    private var filters by session.filters
    private var schedule by mutableStateOf(SportsSchedule(emptyList(), false))
    private var rows by mutableStateOf<List<SportsRowText>>(emptyList())
    private var detail by mutableStateOf<SportsEvent?>(null)
    private var pending by mutableStateOf<Tune?>(null)
    private var changed by mutableStateOf(false)
    private var refreshRequest by mutableIntStateOf(0)
    private var lastRead by mutableStateOf<SportsRead?>(null)
    private var scannedDay by mutableStateOf<LocalDate?>(null)
    private var scannedMatching by mutableStateOf(SportsMatching.Strict)
    private var scannedMetadata by mutableStateOf(SportsMetadata())
    private var checkedAt by mutableLongStateOf(0L)
    private var assignedStore: LiveTvStore? = null
    private var scope: CoroutineScope? = null
    // Never flash outcomes while the profile is loading or if the read fails.
    private val preferences get() = assignedStore?.sports?.value ?: SportsPreferences(hideScores = true)

    var anchor by mutableStateOf<String?>(null)
    var scoresProtected by mutableStateOf(false)
        private set
    val query get() = filters.query
    val channelsOnly get() = preferences.channelsOnly
    val localAffiliates get() = preferences.localAffiliates
    val channelSort get() = preferences.channelSort
    val channelMatching get() = preferences.channelMatching
    val hideScores get() = preferences.hideScores
    val showGameClock get() = preferences.showGameClock
    val gameClockHint get() = if (hideScores || scoresProtected) R.string.sports_game_clock_hidden
        else R.string.sports_game_clock_hint
    val favorites get() = preferences.favorites
    val favoritesOnly get() = filters.favoritesOnly
    val includeHiddenChannels get() = preferences.includeHiddenChannels

    fun protectScores(delayed: Boolean) { scoresProtected = delayed }

    fun isFavorite(person: SportsFavorite) = favorites.any { it.key == person.key }

    private fun changePreferences(update: (SportsPreferences) -> SportsPreferences) {
        assignedStore?.sports?.change(scope ?: return, update)
    }

    fun toggleScores() {
        if (!scoresProtected) changePreferences { it.copy(hideScores = !it.hideScores) }
    }

    fun toggleGameClock() {
        if (!scoresProtected && !hideScores) changePreferences { it.copy(showGameClock = !it.showGameClock) }
    }

    fun toggleFavorite(person: SportsFavorite) = changePreferences { it.toggle(person) }

    fun setChannelSort(sort: SportsChannelSort) {
        if (channelSort != sort) changePreferences { it.copy(channelSort = sort) }
    }

    fun setChannelMatching(mode: SportsMatching) {
        if (channelMatching == mode) return
        pending = null
        changePreferences { it.copy(channelMatching = mode) }
    }

    fun toggleFavoritesOnly() = update(filters.copy(favoritesOnly = !favoritesOnly))

    fun toggleHiddenChannels() {
        changePreferences { it.copy(includeHiddenChannels = !it.includeHiddenChannels) }
        update(filters)
    }

    fun search(value: String) = update(filters.copy(query = value.take(100)))

    fun choose(filter: SportsFilter, id: String) {
        update(when (filter) {
            SportsFilter.DAY -> filters.copy(day = LocalDate.parse(id))
            SportsFilter.SPORT -> filters.copy(sport = id, league = "")
            SportsFilter.LEAGUE -> filters.copy(league = id)
            SportsFilter.PLAYLIST -> filters.copy(playlist = id)
        })
    }

    fun toggleChannels() {
        changePreferences { it.copy(channelsOnly = !it.channelsOnly) }
        update(filters)
    }

    fun setLocalAffiliates(mode: LocalAffiliates) {
        if (localAffiliates == mode) return
        changePreferences { it.copy(localAffiliates = mode) }
        // A tablet can have details and a pending tune under the settings menu.
        pending = null
        if (mode == LocalAffiliates.Hide && channelsOnly) {
            val selected = detail ?: return
            val main = rows.find { it.event.id == selected.id }?.channels?.main.orEmpty()
            if (main.none { filters.playlist.isEmpty() || filters.playlist == it.channel.playlist }) closeDetails()
        }
    }

    fun clearFilters() = update(SportsFilters(day = filters.day))

    fun refresh() {
        changed = false
        refreshRequest++
    }

    fun open(card: SportsCard) {
        // In a two-pane layout a viewer can switch games during validation.
        pending = null
        anchor = card.id
        changed = false
        detail = schedule.listings.firstOrNull { it.event.id == card.id }?.event
    }

    fun closeDetails() {
        pending = null
        detail = null
        changed = false
    }

    fun tune(feed: SportsChoice, play: (LiveChannel) -> Unit) {
        val event = detail ?: return
        if (pending == null) pending = Tune(event, feed, play)
    }

    private fun reset() {
        update(SportsFilters())
        schedule = SportsSchedule(emptyList(), false)
        rows = emptyList()
        scannedMetadata = SportsMetadata()
        scannedDay = null
        checkedAt = 0L
        scoresProtected = false
        session.calendar = null
        lastRead = null
        scope = null
    }

    private fun update(next: SportsFilters) {
        filters = next
        anchor = null
        closeDetails()
    }

    private fun rejectSelection() {
        pending = null
        detail = null
        changed = true
    }

    private fun publish(next: SportsSchedule) {
        val previous = detail
        if (previous != null) {
            val replacement = next.replacementFor(previous)
            if (replacement == null) rejectSelection() else detail = replacement.event
        }
        val old = anchor
        if (old != null && next.listings.none { it.event.id == old }) {
            schedule.listings.find { it.event.id == old }?.let {
                next.replacementFor(it.event)?.let { match -> anchor = match.event.id }
            }
        }
        schedule = next
    }

    @Composable
    fun observe(sources: Map<String, PlaylistGuide>, hiddenChannels: Set<ChannelKey> = emptySet()): SportsBoard {
        val context = LocalContext.current
        val owner = LocalLifecycleOwner.current
        val lifecycle by owner.lifecycle.currentStateAsState()
        val active = lifecycle.isAtLeast(Lifecycle.State.STARTED)
        val store = sources.values.firstOrNull()?.store
        val ownerScope = rememberCoroutineScope()
        val enabled = sources.values.filter { it.playlist.enabled }
        // Ask each Live TV reader once on entry, resume or Refresh. Don't key
        // this to the scan inputs: publishing a new catalog must not request it again.
        val resumed = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
        LaunchedEffect(this, enabled, resumed, refreshRequest) {
            if (resumed) enabled.forEach { it.requestSportsCheck() }
        }
        val inputs = enabled.map { it.sportsInput() }
        val latestInputs by rememberUpdatedState(inputs)
        // Keep matching evidence intact. Changing visibility only affects the displayed and selectable feeds.
        val latestHiddenChannels by rememberUpdatedState(hiddenChannels)
        val service = remember(this, store) {
            if (assignedStore != null && assignedStore !== store) reset()
            assignedStore = store
            val packageName = context.packageName
            session.calendar ?: SportsCalendar(sportsOrigin(BuildConfig.SPORTS_ORIGIN, packageName), packageName)
                .also { session.calendar = it }
        }
        DisposableEffect(this, store, ownerScope) {
            scope = ownerScope
            onDispose { scope = null }
        }
        LaunchedEffect(store, refreshRequest) { store?.sports?.load() }
        var now by remember(this, active) { mutableLongStateOf(clockSeconds()) }
        val zone = ZoneId.systemDefault()
        val today = Instant.ofEpochSecond(now).atZone(zone).toLocalDate()
        val day = filters.day?.takeIf { !it.isBefore(today) && it < today.plusDays(7) } ?: today
        val from = day.atStartOfDay(zone).toEpochSecond()
        val until = day.plusDays(1).atStartOfDay(zone).toEpochSecond()

        val expiresAt = lastRead?.expiresAt(schedule)
        LaunchedEffect(this, store, active, expiresAt, schedule.listings) {
            if (!active) return@LaunchedEffect
            while (true) {
                now = clockSeconds()
                delay(schedule.secondsToNextDisplayTick(now, expiresAt) * 1000)
            }
        }
        LaunchedEffect(enabled) {
            if (filters.playlist.isNotEmpty() && enabled.none { it.key == filters.playlist }) {
                choose(SportsFilter.PLAYLIST, "")
            }
        }
        DisposableEffect(this, active) { onDispose { pending = null } }

        var scanning by remember(this, day) { mutableStateOf(true) }
        var fetching by remember(this, day) { mutableStateOf(true) }
        var movedMetadata by remember(this, service) { mutableStateOf<Pair<LocalDate, SportsMetadata>?>(null) }
        var metadata by remember(this, day, service) {
            mutableStateOf(if (scannedDay == day) scannedMetadata
                else movedMetadata?.takeIf { it.first == day }?.second ?: SportsMetadata())
        }
        // The matching effect must survive score, period and result changes,
        // including a response arriving partway through a slow XMLTV scan.
        var fixtures by remember(this, day, service) { mutableStateOf(metadata.events) }
        var metadataCheckedAt by remember(this, day, service) { mutableLongStateOf(checkedAt) }
        var lastRequest by remember(this) { mutableIntStateOf(refreshRequest) }
        LaunchedEffect(service, from, until, active, refreshRequest) {
            if (!active) return@LaunchedEffect
            movedMetadata = null
            while (true) {
                val force = lastRequest != refreshRequest
                lastRequest = refreshRequest
                fetching = true
                val requestedAt = clockSeconds()
                val received = service.read(from, until, requestedAt, force)
                // The last 30-second UI tick can predate this request.
                // Sample again before publishing so a fresh reply never
                // looks like a clock rollback and hides Live now.
                now = clockSeconds()
                // Keep the selected ID when a TBD event moves across midnight.
                // Seed the new scan so an offline pass cannot clear its focus.
                if (scannedDay == day && anchor != null && !received.stale) {
                    val selected = schedule.listings.find { it.event.id == anchor }?.event
                    val resolved = selected?.confirmedDay(received.events, today, zone)
                    if (resolved != null) {
                        pending = null
                        filters = filters.copy(day = resolved)
                        scannedDay = null
                        lastRead = null
                        movedMetadata = resolved to received
                        return@LaunchedEffect
                    }
                }
                metadata = received
                if (!fixtures.sameSlate(received.events)) fixtures = received.events
                metadataCheckedAt = service.checkedAt
                if (scannedDay == day && scannedMetadata.events.sameSlate(received.events)) {
                    scannedMetadata = metadata
                    checkedAt = metadataCheckedAt
                }
                fetching = false
                delay((metadataCheckedAt + SPORTS_REFRESH_SECONDS - now).coerceIn(1, SPORTS_REFRESH_SECONDS) * 1000)
            }
        }
        val events = fixtures
        val revision = refreshRequest
        val matching = channelMatching
        // A failed poll can turn a live result into a last-known result
        // without changing any of the fixture fields used by sameSlate.
        val confirmedLive = remember(metadata, metadataCheckedAt, now) {
            metadata.confirmedLiveGames(metadataCheckedAt, now)
        }
        fun reusable(at: Long) = lastRead?.let {
            it.revision == revision && it.matching == matching && it.confirmedLive == confirmedLive &&
                it.current(inputs, metadata.events, from, until, at, schedule)
        } == true
        LaunchedEffect(this, service, inputs, events, from, until, active, revision, confirmedLive, matching) {
            if (!active) return@LaunchedEffect
            scanning = !reusable(clockSeconds())
            var reading: SportsRead? = null
            val playlists = inputs.map { it.search }
            fun current() = matching == channelMatching && revision == refreshRequest && events == fixtures && inputs == latestInputs &&
                inputs.all { it.search.source.sportsInput() == it }
            fun show(next: SportsSchedule, text: List<SportsRowText>) {
                // A provider can move a group into Locals without changing
                // the matched streams or the event metadata.
                if (next.listings != schedule.listings || lastRead?.sameGroups(inputs) != true) rows = text
                lastRead = reading.takeIf { next.complete || next.playlistOffsets.isNotEmpty() }
                publish(next)
                scannedMetadata = metadata
                checkedAt = metadataCheckedAt
                scannedDay = day
                scannedMatching = matching
            }
            // Start with local listings even when the service is slow or offline.
            // Changing a reader, day or event still cancels obsolete discovery.
            observeSportsScans(
                // A partial read retries on a new poll or reopen. A complete
                // one has its own deadline, independent of metadata polls.
                polls = snapshotFlow { if (lastRead == null || !schedule.complete) metadataCheckedAt else now },
                current = ::current,
                reusable = ::reusable,
                scan = { at ->
                    scanning = true
                    reading = SportsRead(inputs, events, from, until, at, revision = revision,
                        confirmedLive = confirmedLive, matching = matching)
                    // A level change already has today's rows. A quick name-only
                    // pass would temporarily drop every existing guide match.
                    // An automatically moved race may have XMLTV-only feeds.
                    // Keep its anchor until the full scan can confirm them.
                    if (scannedDay != day && anchor == null && playlists.any { it.index != null && (it.catalog?.size ?: 0) >= 5_000 }) {
                        firstSportsMatches(events, playlists, from, until, at, confirmedLive, matching)?.let { first ->
                            val text = first.prepare(inputs)
                            if (current()) show(first, text)
                        }
                    }
                    val next = discoverSportsEvents(events, playlists, from, until, at,
                        confirmedLive = confirmedLive, matching = matching)
                    next to next.prepare(inputs)
                },
                publish = { (next, text) ->
                    show(next, text)
                    scanning = false
                },
            )
        }

        val request = pending
        // An arriving playlist or EPG can replace a reader mid-check.
        // Validate the same choice against the new rows before handing it off.
        LaunchedEffect(this, request, active, inputs) {
            if (request == null || !active) return@LaunchedEffect
            val channel = request.feed.channel
            val source = sources[channel.playlist]
            val needsContext = request.event.local || request.event.isFight && request.feed.segment != null
            var check: SportsRead
            var fresh: SportsFeed?
            var triedRow = false
            while (true) {
                val at = clockSeconds()
                val slate = metadata.events
                val live = metadata.confirmedLiveGames(metadataCheckedAt, at)
                check = SportsRead(inputs, slate, from, until, at, confirmedLive = live, matching = matching)
                val prior = lastRead?.takeIf { it.matching == matching && it.confirmedLive == live }
                    ?.tuneEvidence(inputs, slate, from, until, at, schedule)
                val evidence = prior?.takeIf { it.complete }?.evidence
                val tryRow = !triedRow && needsContext && evidence == null
                fresh = try {
                    if (source == null || !source.playlist.enabled ||
                        !source.store.isCurrent(source.playlist)) null
                    else request.event.recheckFeed(
                        channel.key, request.feed.segment, slate, inputs.map { it.search }, from, until, at, evidence,
                        requireIndependentRow = tryRow, confirmedLive = live, matching = matching,
                        checkedOffsets = prior?.playlistOffsets.orEmpty(),
                    )
                } catch (_: IOException) { null }
                currentCoroutineContext().ensureActive()
                if (pending !== request) return@LaunchedEffect
                if (!tryRow || fresh != null) break
                // Only join discovery if the selected row cannot establish
                // the match by itself. Never queue a second full scan behind it.
                triedRow = true
                snapshotFlow { scanning }.first { !it }
                if (pending !== request) return@LaunchedEffect
            }
            val current = schedule.replacementFor(request.event)
            val hiddenAffiliate = localAffiliates == LocalAffiliates.Hide && fresh != null &&
                fresh.channelType(request.event, source?.groups?.find { it.id == fresh.channel.groupId }?.name) ==
                    SportsChannelType.Affiliate
            val changedEvent = !request.event.local &&
                metadata.events.none { request.event.sameBroadcastAs(it) }
            val checkedNow = clockSeconds()
            val lostConfirmation = request.event.id in check.confirmedLive &&
                request.event.id !in metadata.confirmedLiveGames(metadataCheckedAt, checkedNow)
            if (preferences.excludes(channel.key, latestHiddenChannels)) {
                rejectSelection()
                return@LaunchedEffect
            }
            if (fresh == null || request.feed.coverageStart != fresh.coverageStart || hiddenAffiliate ||
                matching != channelMatching || fresh.fuzzy && !request.feed.fuzzy ||
                !check.current(latestInputs, metadata.events, from, until, checkedNow) || changedEvent || lostConfirmation ||
                current == null || !request.event.sameBroadcastAs(current.event) ||
                current.feeds.none { it.channel.key == channel.key && it.segment == request.feed.segment &&
                    it.coverageStart == fresh.coverageStart }) {
                rejectSelection()
                lastRead = null
                refreshRequest++
            } else {
                anchor = detail?.id
                closeDetails()
                request.play(fresh.channel)
            }
        }

        val settings = preferences
        val displayed = scannedMetadata.forDisplay(checkedAt, now)
        val results = remember(displayed.events) { displayed.events.associateBy { it.id } }
        // Map equality would miss a change to playlist order alone.
        val names = LocalLiveNames.current?.byPlaylist.orEmpty()
        val presentation = remember(context, LocalConfiguration.current, now, today, enabled, names, hiddenChannels,
            filters, settings, scoresProtected, displayed.stale, results, scannedMatching) {
            SportsPresentation(context, now, today, sportsPlaylistLabels(enabled), filters, settings, scoresProtected,
                displayed.stale, results, scannedMatching, names, hiddenChannels)
        }
        val cards = remember(presentation, rows, scannedDay, day) {
            if (scannedDay == day) presentation.cards(rows) else emptyList()
        }
        val visible = remember(cards, channelsOnly) {
            if (channelsOnly) cards.filter { it.hasChannels } else cards
        }
        val showAll = channelsOnly && visible.isEmpty() && cards.isNotEmpty()
        // Format feeds and bouts only for the displayed event. A wide screen
        // can show an inline preview without opening a dialog or recording a tap.
        val detailsFor = remember(rows, presentation) {
            val snapshot = rows
            { id: String -> snapshot.firstOrNull { it.event.id == id }?.let { presentation.card(it) } }
        }
        val details = remember(detail, detailsFor) { detail?.let { detailsFor(it.id) } }
        val updating = scanning || fetching
        return SportsBoard(
            cards = visible,
            menus = presentation.menus(),
            details = details,
            detailsFor = detailsFor,
            updating = updating,
            checking = pending != null,
            notice = when {
                changed -> stringResource(R.string.sports_change)
                store?.sports?.failed == true -> stringResource(R.string.sports_save_failed)
                scoresProtected && !hideScores -> stringResource(R.string.sports_protected)
                scannedDay != day || fetching && !displayed.stale -> null
                scanning && (!schedule.complete || scannedMatching != matching) && !displayed.stale ->
                    stringResource(R.string.sports_checking_more)
                else -> presentation.notice(displayed, schedule.complete)
            },
            empty = stringResource(when {
                updating && visible.isEmpty() -> R.string.sports_checking
                showAll -> R.string.sports_no_matches
                favoritesOnly && favorites.isEmpty() -> R.string.sports_no_favorites
                favoritesOnly -> R.string.sports_no_favorite_events
                else -> R.string.sports_no_events
            }),
            canShowAll = showAll,
        )
    }
}
