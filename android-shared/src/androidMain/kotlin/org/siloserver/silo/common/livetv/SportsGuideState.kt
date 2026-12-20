package org.siloserver.silo.common.livetv

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import java.io.IOException
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.siloserver.silo.common.BuildConfig
import org.siloserver.silo.common.R

private data class SportsInput(
    val search: SearchPlaylist,
    val assignments: Map<Long, EpgAssignment>,
    val enabled: List<String>,
    val titles: GuideTitleSnapshot?,
    val range: GuideRange,
)

private fun PlaylistGuide.sportsInput() = SportsInput(
    SearchPlaylist(this, catalog, schedules.index, catalogProblem != null || schedules.indexFailed),
    schedules.currentAssignments, schedules.enabledIds, schedules.titles, schedules.range,
)

private class Tune(val event: SportsEvent, val feed: SportsChoice, val play: (LiveChannel) -> Unit)

// A provider can reuse an event ID after changing a kickoff or an opponent.
// Result-only updates must not interrupt a selection already being checked.
internal fun SportsEvent.sameBroadcastAs(other: SportsEvent): Boolean {
    fun SportsParticipant.identity() = id?.takeIf { it.isNotBlank() } ?: name
    fun SportsEvent.lineup() = bouts.map {
        listOf(it.first.identity(), it.second.identity(), it.segment, it.start)
    }
    return id == other.id && league == other.league && start == other.start &&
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

/** Retain one instance in the Live TV visit, including while a game is playing.
 * Only observe it on the visible guide. Disposing the screen stops requests and pending tunes. */
class SportsGuideState {
    private var filters by mutableStateOf(SportsFilters())
    private var schedule by mutableStateOf(SportsSchedule(emptyList(), false))
    private var detail by mutableStateOf<SportsEvent?>(null)
    private var pending by mutableStateOf<Tune?>(null)
    private var changed by mutableStateOf(false)
    private var refreshRequest by mutableIntStateOf(0)
    private var calendar: SportsCalendar? = null
    private var loadedDay: LocalDate? = null
    private var lastMetadata by mutableStateOf(SportsMetadata())
    private var assignedStore: LiveTvStore? = null

    var anchor by mutableStateOf<String?>(null)
    val query get() = filters.query
    val channelsOnly get() = filters.channelsOnly

    fun search(value: String) = update(filters.copy(query = value.take(100)))

    fun choose(filter: SportsFilter, id: String) {
        update(when (filter) {
            SportsFilter.DAY -> filters.copy(day = LocalDate.parse(id))
            SportsFilter.SPORT -> filters.copy(sport = id, league = "")
            SportsFilter.LEAGUE -> filters.copy(league = id)
            SportsFilter.PLAYLIST -> filters.copy(playlist = id)
        })
    }

    fun toggleChannels() = update(filters.copy(channelsOnly = !filters.channelsOnly))

    fun clearFilters() = update(SportsFilters(day = filters.day, channelsOnly = filters.channelsOnly))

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

    fun reset() {
        update(SportsFilters())
        schedule = SportsSchedule(emptyList(), false)
        lastMetadata = SportsMetadata()
        loadedDay = null
        assignedStore = null
        calendar = null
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
    fun observe(sources: Map<String, PlaylistGuide>): SportsBoard {
        val context = LocalContext.current
        val owner = LocalLifecycleOwner.current
        val lifecycle by owner.lifecycle.currentStateAsState()
        val active = lifecycle.isAtLeast(Lifecycle.State.STARTED)
        val store = sources.values.firstOrNull()?.store
        val inputs = sources.values.filter { it.playlist.enabled }.map { it.sportsInput() }
        val latestInputs by rememberUpdatedState(inputs)
        val labels = remember(sources) { sportsPlaylistLabels(sources.values.filter { it.playlist.enabled }) }
        val service = remember(this, store) {
            if (assignedStore !== store) {
                reset()
                assignedStore = store
            }
            calendar ?: SportsCalendar(sportsOrigin(BuildConfig.SPORTS_ORIGIN, context.packageName)).also { calendar = it }
        }
        var now by remember(this) { mutableLongStateOf(clockSeconds()) }
        val zone = ZoneId.systemDefault()
        val today = Instant.ofEpochSecond(now).atZone(zone).toLocalDate()
        val day = filters.day?.takeIf { !it.isBefore(today) && it < today.plusDays(7) } ?: today
        val from = day.atStartOfDay(zone).toEpochSecond()
        val until = day.plusDays(1).atStartOfDay(zone).toEpochSecond()

        LaunchedEffect(this, store, active) {
            if (!active) return@LaunchedEffect
            while (true) {
                now = clockSeconds()
                delay(30_000)
            }
        }
        LaunchedEffect(sources) {
            if (filters.playlist.isNotEmpty() && filters.playlist !in sources) choose(SportsFilter.PLAYLIST, "")
        }
        DisposableEffect(this, active) { onDispose { pending = null } }

        var scanning by remember(this, day) { mutableStateOf(true) }
        var fetching by remember(this, day) { mutableStateOf(true) }
        var metadata by remember(this, day, service) {
            mutableStateOf(if (loadedDay == day) lastMetadata else SportsMetadata())
        }
        val tick = now / 120L
        var lastRequest by remember(this) { mutableIntStateOf(refreshRequest) }
        LaunchedEffect(service, from, until, active, tick, refreshRequest) {
            if (!active) return@LaunchedEffect
            val force = lastRequest != refreshRequest
            lastRequest = refreshRequest
            fetching = true
            metadata = service.read(from, until, now, force)
            lastMetadata = metadata
            loadedDay = day
            fetching = false
        }
        var scannedDay by remember(this, service) { mutableStateOf(loadedDay) }
        LaunchedEffect(this, inputs, metadata, from, until, active, tick, refreshRequest) {
            if (!active) return@LaunchedEffect
            scanning = true
            // Coalesce reader restoration and a fast metadata reply. A slow or failed
            // sports server must never hold local XMLTV/channel discovery hostage.
            delay(100)
            val next = discoverSportsEvents(metadata.events, inputs.map { it.search }, from, until, now)
            currentCoroutineContext().ensureActive()
            publish(next)
            scannedDay = day
            scanning = false
        }

        val request = pending
        LaunchedEffect(this, request, active) {
            if (request == null || !active) return@LaunchedEffect
            val channel = request.feed.channel
            val source = sources[channel.playlist]
            val snapshot = source?.sportsInput()
            val fresh = try {
                if (source == null || snapshot == null || !source.playlist.enabled ||
                    !source.store.isCurrent(source.playlist)) null
                else {
                    val current = withContext(Dispatchers.Default) {
                        snapshot.search.catalog?.firstOrNull { it.id == channel.id }
                    }
                    if (current == null) null else {
                        // Local-only matches may need a listing on another channel to
                        // disambiguate a team feed. Scheduled games only need this row.
                        val targeted = !request.event.local
                        val candidates = if (targeted) listOf(snapshot.search.copy(catalog = listOf(current)))
                            else inputs.map { it.search }
                        val check = discoverSportsEvents(
                            metadata.events, candidates, from, until, clockSeconds(), selectedOnly = targeted,
                        )
                        val hit = check.replacementFor(request.event)
                        hit?.takeIf { request.event.sameBroadcastAs(it.event) }?.feeds?.firstOrNull {
                            it.channel.key == channel.key && it.segment == request.feed.segment
                        }
                    }
                }
            } catch (_: IOException) { null }
            currentCoroutineContext().ensureActive()
            if (pending !== request) return@LaunchedEffect
            val current = schedule.replacementFor(request.event)
            val changedEvent = !request.event.local &&
                metadata.events.none { request.event.sameBroadcastAs(it) }
            if (fresh == null || inputs != latestInputs || source?.sportsInput() != snapshot || changedEvent ||
                current == null || !request.event.sameBroadcastAs(current.event) ||
                current.feeds.none { it.channel.key == channel.key && it.segment == request.feed.segment }) {
                rejectSelection()
                refreshRequest++
            } else {
                anchor = detail?.id
                closeDetails()
                request.play(fresh.channel)
            }
        }

        val presentation = remember(context, now, today, labels, filters) {
            SportsPresentation(context, now, today, labels, filters)
        }
        val cards = remember(presentation, schedule, scannedDay, day) {
            if (scannedDay == day) presentation.cards(schedule.listings) else emptyList()
        }
        val visible = remember(cards, channelsOnly) {
            if (channelsOnly) cards.filter { it.feeds.isNotEmpty() } else cards
        }
        val showAll = channelsOnly && visible.isEmpty() && cards.isNotEmpty()
        val details = detail?.let { event -> cards.find { it.id == event.id } }
        val waiting = (scanning || fetching) && visible.isEmpty()
        return SportsBoard(
            cards = visible,
            menus = presentation.menus(),
            details = details,
            loading = waiting,
            checking = pending != null,
            notice = when {
                changed -> context.getString(R.string.sports_change)
                fetching -> null
                else -> presentation.notice(metadata, schedule.complete)
            },
            empty = context.getString(when {
                waiting -> R.string.sports_checking
                showAll -> R.string.sports_no_matches
                else -> R.string.sports_no_events
            }),
            canShowAll = showAll,
        )
    }
}
