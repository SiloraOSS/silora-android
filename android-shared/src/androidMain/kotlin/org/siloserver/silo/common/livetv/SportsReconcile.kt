package org.siloserver.silo.common.livetv

import kotlin.math.abs
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

// A small coverage offset isn't evidence of a second fixture. A clearly
// timed rematch later in the day can fill a hole in a partial schedule.
internal fun distinctFixture(first: Long, second: Long) =
    first > 0L && second > 0L && abs(first - second) >= 90 * 60

private fun SportsEvent.sameOpponentPair(other: SportsEvent): Boolean {
    val a = asGame() ?: return false
    val b = other.asGame() ?: return false
    fun same(team: SportsTeam, opponent: SportsTeam): Boolean {
        if (league != "WNCAAB") return team.matches(opponent)
        // Use the same school variants as the channel matcher when two
        // local sources spell the qualifier or campus differently.
        return sportsWords(opponent.name) in team.matchNames(league) ||
            sportsWords(team.name) in opponent.matchNames(league)
    }
    return same(a.first, b.first) && same(a.second, b.second) ||
        same(a.first, b.second) && same(a.second, b.first)
}

private fun SportsEvent.sameCard(other: SportsEvent): Boolean {
    val publicCard = if (local) other else this
    val label = if (local) this else other
    return fightLabel(label.title, label.league)?.let(SportsFightCard(publicCard)::matches) == true
}

/** Remap a local listing when the schedule arrives. If more than one event
 * qualifies (e.g. an untimed doubleheader), the caller must not choose one. */
internal fun equivalentSportsEvent(a: SportsEvent, b: SportsEvent): Boolean {
    if (a.league != b.league) return false
    if (!a.local && !b.local && a.id != b.id) return false
    if (a.race != null || b.race != null) return a.sameRace(b)
    val sameBroadcast = a.isFight && (a.segments.isNotEmpty() || b.segments.isNotEmpty() ||
        fightLabel(a.title, a.league)?.number != null || fightLabel(b.title, b.league)?.number != null)
    val tolerance = if (sameBroadcast) FIGHT_WINDOW else SPORTS_START_SLOP
    if (a.start > 0 && b.start > 0 && abs(a.start - b.start) > tolerance) return false
    if (a.league == "AEW") {
        val other = aewShow(b.title) ?: return false
        return aewShow(a.title)?.matches(other) == true
    }
    return if (a.isFight) a.sameCard(b) else a.sameOpponentPair(b)
}

/** Shortlist peers before comparing both participants and timing. A college
 * weekend can have hundreds of games from a playlist with no service data. */
private fun SportsEvent.identityHints(): Set<String> = buildSet {
    fun include(team: SportsParticipant?) {
        if (team == null) return
        for (name in team.asTeam(league).aliases + team.name) add("$league:${sportsWords(name)}")
    }
    if (race != null) {
        add(raceHint())
    } else if (league == "AEW") {
        aewShow(title)?.let { add("AEW:" + it.name) }
    } else if (isFight) {
        val label = fightLabel(title, league)
        (label?.number ?: label?.named)?.let { add("$league:${sportsWords(it)}") }
        include(label?.pair?.first)
        include(label?.pair?.second)
        for (bout in bouts) {
            include(bout.first)
            include(bout.second)
        }
    } else {
        include(home)
        include(away)
    }
}

/** Resolve dated listings before unverified provider labels. Otherwise the
 * first label in a playlist could accidentally merge both halves of a doubleheader. */
internal suspend fun reconcileSportsEvents(
    schedule: List<SportsEvent>,
    candidates: Collection<SportsEvent>,
): List<SportsEvent> {
    val events = schedule.distinctBy { it.id }.toMutableList()
    if (candidates.isEmpty()) return events
    val index = mutableMapOf<String, MutableList<Int>>()
    fun indexEvent(i: Int) {
        for (hint in events[i].identityHints()) index.getOrPut(hint) { mutableListOf() }.add(i)
    }
    events.indices.forEach(::indexEvent)
    val context = currentCoroutineContext()
    val guideSegments = mutableMapOf<Int, MutableSet<SportsSegment>>()
    val disputed = mutableSetOf<Int>()
    val numbered = mutableMapOf<String, Int>()
    for (event in candidates.sortedBy { it.start == 0L }) {
        context.ensureActive()
        val peers = event.identityHints().flatMapTo(linkedSetOf()) { index[it].orEmpty() }
        // Do not recreate a canceled event or an old opponent as a new local listing.
        if (peers.any { !events[it].local && events[it].suppresses(event) }) {
            // A unique timed listing can fill a missing segment on a scheduled card.
            // A channel name alone or a withdrawn opponent cannot establish a time.
            if (event.isFight && event.end != null && event.segments.isNotEmpty()) {
                val match = peers.singleOrNull { !events[it].local && equivalentSportsEvent(events[it], event) }
                if (match != null) guideSegments.getOrPut(match) { linkedSetOf() }.addAll(event.segments)
            }
            continue
        }
        // Numbered cards have a single identity even when two playlists
        // disagree about a replacement fighter. Don't publish both with the
        // same key, or let one channel inherit the other label's opponents.
        val number = if (event.isFight) fightLabel(event.title, event.league)?.number?.lowercase() else null
        val known = number?.let(numbered::get)
        val related = if (known != null) listOf(known) else
            peers.filter { events[it].local && equivalentSportsEvent(events[it], event) }
        when (related.size) {
            0 -> {
                events.add(event)
                if (number != null) numbered[number] = events.lastIndex
                indexEvent(events.lastIndex)
            }
            1 -> {
                val i = related.single()
                if (number != null) {
                    numbered[number] = i
                    if (events[i].conflictingBouts(event)) disputed.add(i)
                }
                val merged = events[i].mergeLocal(event)
                if (merged != events[i]) {
                    events[i] = merged
                    indexEvent(i)
                }
            }
            // A bare rotating slot cannot disambiguate a doubleheader.
        }
    }
    for ((i, times) in guideSegments) events[i] = events[i].copy(guideSegments = times.toList())
    for (i in disputed) {
        val event = events[i]
        val title = fightLabel(event.title, event.league)?.number ?: continue
        events[i] = event.copy(title = title, bouts = emptyList())
    }
    return events.distinctBy { it.id }.map { event ->
        if (!event.local || !event.isFight) return@map event
        // An event-channel label can confirm later coverage without
        // stating its time. An undercard ending does not end that feed.
        val segments = event.segments.distinctBy { it.name }.map {
            SportsSegment(it.name, event.segmentStart(it.name))
        }
        val end = event.end?.takeUnless { segments.any { segment -> segment.start == null } }
        event.copy(segments = segments, end = end)
    }
}

private fun SportsEvent.suppresses(candidate: SportsEvent): Boolean {
    if (race != null) return sameRace(candidate, suppress = true)
    // The same weekly show runs again on delayed feeds. Do not turn those
    // showings (or an outdated episode number) into additional live events.
    if (league == "AEW") return candidate.start == 0L || abs(start - candidate.start) < 24 * 3600
    if (!isFight) {
        // Regional stations can rebroadcast the exact fixture several
        // hours apart without a replay label. Don't create new kickoffs
        // for a known pro matchup or attach those off-time feeds to it.
        // Keep independently scheduled legs, local-only games, baseball
        // doubleheaders and school tournaments separate.
        val repeat = league != "MLB" && league !in schoolLeagues && abs(start - candidate.start) < 24 * 3600
        return (repeat || !distinctFixture(start, candidate.start)) && sameOpponentPair(candidate)
    }
    val label = fightLabel(title, league)
    val other = fightLabel(candidate.title, league)?.number
    if (label?.number != null && other != null) return label.number.equals(other, ignoreCase = true)
    if (sameCard(candidate)) return true
    // One side of a withdrawn bout may still be advertised. A shared
    // fighter shortlists the row, but can't confirm that opponent.
    if (start > 0L && candidate.start > 0L && abs(start - candidate.start) > FIGHT_WINDOW) return false
    val known = bouts + listOfNotNull(label?.pair?.let { SportsBout(it.first, it.second) })
    return known.any { a -> candidate.bouts.any { b -> a.sharesFighter(b, league) } }
}

private fun SportsBout.sharesFighter(other: SportsBout, league: String) =
    listOf(first, second).any { a -> listOf(other.first, other.second).any { b -> a.asTeam(league).matches(b.asTeam(league)) } }

private fun SportsBout.samePair(other: SportsBout, league: String): Boolean {
    fun SportsParticipant.matchesFighter(rival: SportsParticipant) = asTeam(league).matches(rival.asTeam(league))
    return first.matchesFighter(other.first) && second.matchesFighter(other.second) ||
        first.matchesFighter(other.second) && second.matchesFighter(other.first)
}

private fun SportsEvent.conflictingBouts(other: SportsEvent): Boolean {
    // A channel may advertise the headline matchup even during prelims.
    // Segment evidence belongs to the broadcast, never to a local bout.
    val separate = segments.isNotEmpty() && other.segments.isNotEmpty() &&
        segments.none { a -> other.segments.any { b -> a.name == b.name } }
    return bouts.any { a ->
        other.bouts.any { b -> !a.samePair(b, league) && (!separate || a.sharesFighter(b, league)) }
    }
}

private fun SportsEvent.mergeLocal(other: SportsEvent): SportsEvent {
    if (!isFight) {
        // Affiliates can stop at different times. Prune each expired listing
        // independently and keep the game until the last coverage ends.
        val lastEnd = listOfNotNull(end, other.end).maxOrNull()
        return if (other.title.length > title.length) {
            copy(title = other.title, home = other.home, away = other.away, end = lastEnd)
        } else copy(end = lastEnd)
    }
    val earliest = listOf(start, other.start).filter { it > 0 }.minOrNull() ?: 0
    val lineup = bouts + other.bouts.filterNot { b -> bouts.any { it.samePair(b, league) } }
    val number = fightLabel(title, league)?.number
    val otherNumber = fightLabel(other.title, league)?.number
    return copy(
        title = when {
            lineup.size > 1 -> number ?: otherNumber ?: title
            otherNumber != null && (number == null || bouts.isEmpty() && other.bouts.isNotEmpty()) -> other.title
            else -> title
        },
        start = earliest,
        end = listOfNotNull(end, other.end).maxOrNull(),
        segments = (segments + other.segments).distinct(),
        bouts = lineup,
    )
}
