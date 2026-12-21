package org.siloserver.silo.common.livetv

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class SportsCatalogTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val store = LiveTvStore(context.getSharedPreferences("sports", 0), context.filesDir,
        "server", "sports", "profile", DefaultIdentityTransitionBarrier(), 0)
    private val client = OkHttpClient.Builder().addInterceptor { error("Unexpected network request") }.build()
    private val now = Instant.parse("2026-12-20T18:00:00Z").epochSecond
    private val provider = EpgSource.PROVIDER
    private val local = EpgSource("local", "Local", "https://local.invalid/guide")
    private val lineup = GuideLineup(mapOf(1L to "one"), emptyMap(), listOf(LiveChannel(1, "Network")))
    private val plausible = { title: String -> "NFL" in title }

    private suspend fun source(
        name: String,
        catalog: GuideLineup = lineup,
        sources: List<EpgSource> = listOf(provider),
        enabled: Boolean = true,
        guideDays: Int = 0,
    ): PlaylistGuide {
        val login = ProviderLogin("https://$name.invalid", "viewer", "example")
        val playlist = LivePlaylist(login, enabled = enabled, channelNames = ChannelNames("US NFL ;US ", " HD"))
        val previous = store.playlists()
        store.savePlaylists(previous, previous + playlist)
        if (sources != listOf(provider)) store.saveEpgSources(playlist, listOf(provider), sources)
        if (guideDays > 0) store.saveUpdatePolicy(playlist, PlaylistUpdatePolicy(guideDays = guideDays))
        return PlaylistGuide(playlist, XtreamProvider(login.address, login.username, login.password, client), store).apply {
            catalogLoaded(catalog)
            schedules.loadAssignments(key)
        }
    }

    private fun PlaylistGuide.snapshot(vararg readers: Pair<String, XmlGuideIndex>): SearchPlaylist {
        val index = if (readers.isEmpty()) null else EpgIndex(schedules.enabledIds, mapOf(*readers))
        return SearchPlaylist(this, catalog, index, false)
    }

    private fun xml(programs: String, ids: Map<Long, String> = lineup.guideIds) =
        XmlGuideIndex(context.cacheDir, ids, historyDays = 1).apply {
            build("<tv>$programs</tv>".byteInputStream(), now)
        }

    @Test fun sundaySlateFindsExtraEventSlotsAndRegionalListingsAcrossCatalogs() = runBlocking {
        // A saved catalog with no group IDs or XMLTV. All hits are beyond the
        // first 10,000 rows. This playlist hides the league in display names.
        val events = listOf(
            "US NFL Indianapolis Colts HD", "NFL Tennessee Titans",
            "NFL B 05: 13:00 Colts at Titans", "NFL C 05: 13:00 Colts vs Titans",
            "NFL D 10: 13:00 Colts vs Titans", "NFL E 10: 13:00 Tennessee Titans vs Indianapolis Colts (CBS) 12-20",
            "NFL New York Giants", "NFL Cleveland Browns",
            "NFL B 06: 13:00 Browns at Giants", "NFL C 06: 13:00 Browns vs Giants",
            "NFL D 07: 13:00 Browns vs Giants", "NFL E 07: 13:00 New York Giants vs Cleveland Browns (CBS) 12-20",
            "NBA Washington Wizards", "NBA Brooklyn Nets",
            "NFL 04:", "US CBS East", "US CBS West", "NFL Network", "NFL Red Zone",
        )
        val catalog = List(25_000) { LiveChannel(it + 100L, "Local ${it + 1}") } +
            events.mapIndexed { i, label -> LiveChannel(i + 1L, label) }
        val a = source("events", GuideLineup(emptyMap(), emptyMap(), catalog))
        val ids = mapOf(1L to "yes", 2L to "mnmt", 3L to "cbs", 4L to "empty")
        val b = source("stations", GuideLineup(ids, emptyMap(), listOf(
            LiveChannel(1, "US | YES"), LiveChannel(2, "US | Monumental"),
            LiveChannel(3, "US | CBS"), LiveChannel(4, "US | NFL 04"),
        )))
        // No categories. CBS plus a shared kickoff cannot choose an NFL game.
        xml("""
            <programme channel="yes" start="20261220200000" stop="20261220230000"><title>Nets at Wizards</title></programme>
            <programme channel="mnmt" start="20261220200000" stop="20261220230000">
                <title>NBA Basketball</title><desc>Washington Wizards vs. Brooklyn Nets</desc>
            </programme>
            <programme channel="cbs" start="20261220180000" stop="20261220210000"><title>NFL Football</title></programme>
        """, ids).use { reader ->
            val games = listOf(colts, browns, nets)
            val feeds = listOf(a.snapshot(), b.snapshot(provider.id to reader))
            val result = matchSportsChannels(games, feeds, now, now + 21600, mapOf(a.key to eastern))
            assertTrue(result.complete)
            fun expected(game: SportsGame, first: Long, last: Long) =
                (first..last).map { game.id to ChannelKey(a.key, it) }
            val expected = expected(colts, 1, 6) + expected(browns, 7, 12) + expected(nets, 13, 14) +
                listOf(nets.id to ChannelKey(b.key, 1), nets.id to ChannelKey(b.key, 2))
            assertEquals(expected, result.matches.map { it.game.id to it.channel.key })
            assertEquals("Indianapolis Colts", result.matches.first().channel.name)
            assertEquals(mapOf(SportsEvidence.TeamChannel to 6, SportsEvidence.EventChannel to 8,
                SportsEvidence.GuideTitle to 1, SportsEvidence.GuideDescription to 1),
                result.matches.groupingBy { it.evidence }.eachCount())
            assertEquals(8, result.matches.count { it.timing == SportsTiming.ProviderClock })

            val metadata = games.map { game ->
                SportsEvent(game.id, game.league, game.start, "${game.first.name} vs ${game.second.name}",
                    SportsParticipant(game.first.name), SportsParticipant(game.second.name))
            }
            val local = discoverSportsEvents(emptyList(), feeds, now, now + 21600, now)
            val enriched = discoverSportsEvents(metadata, feeds, now, now + 21600, now)
            for (schedule in listOf(local, enriched)) {
                assertTrue(schedule.complete)
                assertEquals(3, schedule.listings.size)
                for (game in metadata) {
                    val listing = schedule.listings.single { equivalentSportsEvent(it.event, game) }
                    assertEquals(expected.filter { it.first == game.id }.map { it.second }, listing.feeds.map { it.channel.key })
                }
            }
            suspend fun channels(input: List<SearchPlaylist>) =
                discoverSportsEvents(metadata, input, now, now + 21600, now).listings
                    .flatMap { listing -> listing.feeds.map { it.channel.key } }
            assertEquals(expected.take(14).map { it.second }, channels(feeds.take(1)))
            assertEquals(expected.drop(14).map { it.second }, channels(feeds.takeLast(1)))
            assertTrue(channels(emptyList()).isEmpty())

            // Tune revalidation must read the same effective XMLTV row.
            val station = feeds.last()
            val check = discoverSportsEvents(metadata, listOf(station.copy(catalog = station.catalog!!.take(1))),
                now, now + 21600, now, selectedOnly = true)
            assertEquals(listOf(ChannelKey(b.key, 1)), check.listings.flatMap { listing ->
                listing.feeds.map { it.channel.key }
            })
        }
    }

    @Test fun earlyFootballCoverageSurvivesTheFullXmlScanAndSelectionRecheck() = runBlocking {
        val start = Instant.parse("2026-12-20T21:25:00Z").epochSecond
        val game = SportsEvent("game", "NFL", start, "Los Angeles Rams vs Dallas Cowboys",
            SportsParticipant("Los Angeles Rams"), SportsParticipant("Dallas Cowboys"), SportsStatus.LIVE)
        val name = "NFL 11: Cowboys vs. Rams (12.20 4:25 PM ET)"
        val slot = source("events", lineup.copy(channels = listOf(LiveChannel(1, name))), guideDays = 1)
        val title = "Dallas Cowboys at Los Angeles Rams - Sunday, Dec 20 4:25 PM (EST)"
        xml("""
            <programme channel="one" start="20261220190000" stop="20261220200000">
                <title>NFL GAME LATER TODAY $title</title></programme>
            <programme channel="one" start="20261220200000" stop="20261220210000">
                <title>TEAMS ARE WARMING UP $title</title></programme>
            <programme channel="one" start="20261220210000" stop="20261221000000">
                <title>$title</title></programme>
            <programme channel="one" start="20261221000000" stop="20261221010000">
                <title>POSSIBLE OVERTIME $title</title></programme>
        """).use { reader ->
            val feeds = listOf(slot.snapshot(provider.id to reader))
            val events = listOf(game)
            val until = now + 8 * 3600
            val at = start + 30 * 60
            val schedule = discoverSportsEvents(events, feeds, now, until, at)
            assertTrue(schedule.complete)
            assertEquals(Instant.parse("2026-12-21T00:00:00Z").epochSecond, schedule.nextChange)
            assertEquals(listOf(game.id), schedule.listings.map { it.event.id })
            val feed = schedule.listings.single().feeds.single()
            assertEquals(SportsEvidence.GuideTitle, feed.evidence)
            assertEquals(feed, firstSportsMatches(events, feeds, now, until, at)?.listings?.single()?.feeds?.single())
            assertEquals(feed, game.recheckFeed(feed.channel.key, null, events, feeds, now, until, at, schedule.evidence))
        }
    }

    @Test fun combatSelectionRechecksLaterCoverageFromAnotherPlaylist() = runBlocking {
        val card = SportsEvent("ufc", "UFC", now, "UFC 324 Gaethje vs Pimblett", status = SportsStatus.SCHEDULED)
        val events = listOf(card)
        val slots = source("slots", GuideLineup(emptyMap(), emptyMap(), listOf(LiveChannel(1, "UFC 324 • Prelims"))))
        val listings = source("cards")
        val until = now + 21600
        val initial = discoverSportsEvents(events, listOf(slots.snapshot()), now, until, now).listings.single()
        val prelims = initial.feeds.single()
        assertEquals("Prelims", prelims.segment)
        val mainStart = now + 7200
        xml("""
            <programme channel="one" start="20261220200000" stop="20261220230000">
                <title>UFC 324: Gaethje vs Pimblett • Main card</title>
            </programme>
        """).use { reader ->
            val fresh = listOf(slots.snapshot(), listings.snapshot(provider.id to reader))
            suspend fun recheck(time: Long) = initial.event.recheckFeed(
                prelims.channel.key, prelims.segment, events, fresh, now, until, time,
            )
            assertEquals(prelims.channel.key, recheck(mainStart - 1)?.channel?.key)
            assertNull(recheck(mainStart))
            // The same rule must hold without rescanning every station on selection.
            val earlier = discoverSportsEvents(events, fresh, now, until, mainStart - 1)
            assertEquals(mainStart, earlier.nextChange)
            suspend fun validate(time: Long) = initial.event.recheckFeed(
                prelims.channel.key, prelims.segment, events, fresh, now, until, time, earlier.evidence,
            )
            assertEquals(prelims.channel.key, validate(mainStart - 1)?.channel?.key)
            assertNull(validate(mainStart))
            val updated = discoverSportsEvents(events, fresh, now, until, mainStart).listings.single()
            assertTrue(updated.event.sameBroadcastAs(card))
            assertEquals(mainStart, updated.event.segmentStart("Main card"))
            val main = updated.feeds.single()
            val selected = updated.event.recheckFeed(main.channel.key, main.segment, events, fresh, now, until, mainStart)
            assertEquals(ChannelKey(listings.key, 1), selected?.channel?.key)
            val old = updated.event.copy(guideSegments = listOf(SportsSegment("Main card", mainStart - 1800)))
            assertNull(old.recheckFeed(main.channel.key, main.segment, events, fresh, now, until, mainStart))
        }
    }

    @Test fun theFirstBatchHonorsConflictsAndDefersAmbiguousNamesToTheFullScan() = runBlocking {
        val event = SportsEvent("known", "NFL", now, "Tennessee Titans vs Indianapolis Colts",
            SportsParticipant("Tennessee Titans"), SportsParticipant("Indianapolis Colts"))
        val ids = mapOf(1L to "available", 2L to "blocked", 3L to "untimed", 4L to "unknown")
        val slot = "NFL 04: Titans vs Colts 1:00 PM ET"
        val rows = listOf(LiveChannel(1, slot), LiveChannel(2, slot),
            LiveChannel(3, "NFL Titans vs Colts"), LiveChannel(4, "NFL Tennessee Titans"))
        val provider = source("stations", GuideLineup(ids, emptyMap(), rows))
        xml("""
            <programme channel="blocked" start="20261220180000" stop="20261220210000">
                <title>Local News</title>
            </programme>
        """, ids).use { reader ->
            val lineup = listOf(provider.snapshot(this@SportsCatalogTest.provider.id to reader))
            val first = firstSportsMatches(listOf(event), lineup, now, now + 21600, now)!!
            assertFalse(first.complete)
            assertEquals(listOf(1L), first.listings.single().ids())
            val full = discoverSportsEvents(listOf(event), lineup, now, now + 21600, now)
            assertTrue(full.complete)
            assertEquals(listOf(1L, 3L, 4L), full.listings.single().ids())
            assertNull(firstSportsMatches(emptyList(), lineup, now, now + 21600, now))
            assertNull(firstSportsMatches(listOf(event.copy(status = SportsStatus.POSTPONED)),
                lineup, now, now + 21600, now))
        }
    }

    @Test fun unzonedEventNameCannotOverrideANewListingOrSelectATimedRematch() = runBlocking {
        val name = "NFL B 15: 20:20 SNF Lions at Vikings"
        val slot = LiveChannel(15, name)
        val ids = mapOf(15L to "event")
        val owner = source("slots", GuideLineup(ids, emptyMap(), listOf(slot)))
        val until = now + 21600
        val game = discoverSportsEvents(emptyList(), listOf(owner.snapshot()), now, until, now).listings.single()
        val feed = game.feeds.single()
        assertEquals(0L, game.event.start)
        assertEquals(SportsTiming.Unverified, feed.timing)
        suspend fun check(input: SearchPlaylist, events: List<SportsEvent> = emptyList()) =
            game.event.recheckFeed(feed.channel.key, null, events, listOf(input), now, until, now,
                requireIndependentRow = true)
        assertEquals(feed, check(owner.snapshot()))
        val replacement = slot.copy(name = "NFL B 15: 20:20 Packers at Dolphins")
        assertNull(check(owner.snapshot().copy(catalog = listOf(replacement))))
        val timed = game.event.copy(id = "first", start = now, local = false)
        assertNull(check(owner.snapshot(), listOf(timed, timed.copy(id = "second", start = now + 10800))))
        assertNull(check(owner.snapshot(), listOf(timed.copy(status = SportsStatus.CANCELED))))
        xml("""
            <programme channel="event" start="20261220180000" stop="20261220210000">
                <title>Local News</title>
            </programme>
        """, ids).use { reader ->
            assertNull(check(owner.snapshot(provider.id to reader)))
        }
    }

    @Test fun aLocalSelectionNeedsTheFullSlateButOnlyRereadsItsOwnEffectiveGuideRow() = runBlocking {
        val slots = source("sports", GuideLineup(emptyMap(), emptyMap(), listOf(
            LiveChannel(1, "NFL Tennessee Titans"),
        )))
        val other = source("elsewhere")
        val until = now + 21600
        val reader = xml("""
            <programme channel="one" start="20261220180000" stop="20261220210000">
                <title>NFL Tennessee Titans vs Indianapolis Colts</title>
            </programme>
        """)
        reader.use {
            val sources = listOf(slots.snapshot(), other.snapshot(provider.id to reader))
            val result = discoverSportsEvents(emptyList(), sources, now, until, now)
            assertEquals(now + 10800, result.nextChange)
            val game = result.listings.single()
            val slot = ChannelKey(slots.key, 1L)
            val key = ChannelKey(other.key, 1L)
            assertEquals(setOf(slot, key), game.feeds.map { it.channel.key }.toSet())
            suspend fun duringScan(channel: ChannelKey) = game.event.recheckFeed(
                channel, null, emptyList(), sources, now, until, now, requireIndependentRow = true,
            )
            // The title establishes this game on its own. Its team channel
            // cannot establish which game is airing without the other row.
            assertEquals(key, duringScan(key)?.channel?.key)
            assertNull(duringScan(slot))
            suspend fun checkAt(channel: ChannelKey, at: Long) = game.event.recheckFeed(
                channel, null, emptyList(), sources, now, until, at, result.evidence,
            )
            assertEquals(slot, checkAt(slot, now)?.channel?.key)
            assertEquals(key, checkAt(key, now)?.channel?.key)
            assertNull(checkAt(slot, now + 10800))
            assertNull(checkAt(key, now + 10800))
            // Even with the same slate, a correction on the selected station is binding.
            other.schedules.assign(key, EpgAssignment(11L, "alternate", "Alternate"))
            assertNull(checkAt(key, now))
            assertNull(duringScan(key))
        }
    }

    @Test fun regionalOptionsRequireLocalEvidenceEvenWhenGamesShareANetworkAndTime() = runBlocking {
        val stations = listOf("US | CBS East", "US | CBS West", "UK | Sky Sports Action", "ES | DAZN 2")
        val rows = stations.mapIndexed { i, name -> LiveChannel(i + 1L, name) }
        val ids = rows.associate { it.id to "region${it.id}" }
        val viewer = source("regional", GuideLineup(ids, emptyMap(), rows))
        suspend fun match(snapshot: SearchPlaylist) =
            matchSportsChannels(listOf(colts, browns), listOf(snapshot), now, now + 3600).matches
        assertTrue(match(viewer.snapshot()).isEmpty())
        // These listings are synthetic, not a claim about actual regional rights.
        val programs = ids.values.joinToString("") { id ->
            """<programme channel="$id" start="20261220180000" stop="20261220210000">
                <title>NFL Football: New York Giants at Cleveland Browns</title></programme>"""
        }
        xml(programs, ids).use { reader ->
            val matches = match(viewer.snapshot(provider.id to reader))
            assertEquals(rows.map { it.id to browns.id }, matches.map { it.channel.id to it.game.id })
        }
    }

    @Test fun manualAssignmentsAndOriginalLabelsSelectRowsWithoutLoadingUnrelatedDescriptions() = runBlocking {
        val ids = mapOf(1L to "old", 2L to "other", 3L to "conflict", 4L to "event")
        val channels = listOf(LiveChannel(1, "US Local HD"), LiveChannel(2, "Movies"),
            LiveChannel(3, "US NFL 02 HD"), LiveChannel(5, "US NFL 05 HD"))
        val owner = source("east", GuideLineup(ids, emptyMap(), channels), guideDays = 1)
        owner.schedules.assign(ChannelKey(owner.key, 1), EpgAssignment(4, "event", "Assigned"))
        val disabled = source("disabled", enabled = false).snapshot().copy(failed = true)
        xml("""
            <programme channel="old" start="20261220170000" stop="20261220190000"><title>NFL old</title></programme>
            <programme channel="event" start="20261220173000" stop="20261220200000">
                <title>NFL live</title><desc>Colts at Titans</desc>
            </programme>
            <programme channel="other" start="20261220170000" stop="20261220180000"><title>NFL past</title></programme>
            <programme channel="other" start="20261220180000" stop="20261220190000">
                <title>Movie</title><desc>NFL</desc>
            </programme>
            <programme channel="other" start="20261221180000" stop="20261221190000"><title>NFL later</title></programme>
            <programme channel="conflict" start="20261220180000" stop="20261220190000"><title>News</title></programme>
        """, ids).use { reader ->
            val rows = mutableListOf<Pair<LiveChannel, List<GuideProgram>>>()
            val snapshots = listOf(disabled, owner.snapshot(provider.id to reader))
            assertTrue(scanSportsCatalog(snapshots, now, now + 2 * 86_400, plausible) { channel, programs ->
                rows.add(channel to programs)
            })
            assertEquals(channels.map(owner.playlist::channel), rows.map { it.first })
            assertEquals("Colts at Titans", rows.first().second.single().description)
            assertEquals(now - 1800, rows.first().second.single().start)
            assertEquals("News", rows[2].second.single().title)
            assertEquals("05", rows.last().first.name)
            assertEquals("US NFL 05 HD", rows.last().first.providerName)
            assertTrue(rows.last().second.isEmpty())
            assertEquals(setOf("event", "conflict"), reader.recentIds())
        }
    }

    @Test fun priorityAndGapFillingAreLocalToEachPlaylistAndKeepOnlyInWindowPrograms() = runBlocking {
        val east = source("east", sources = listOf(provider, local))
        val west = source("west", sources = listOf(local, provider))
        xml("""
            <programme channel="one" start="20261220170000" stop="20261220183000"><title>News</title></programme>
            <programme channel="one" start="20261220190000" stop="20261220200000"><title>NFL late</title></programme>
        """).use { network ->
            xml("""
                <programme channel="one" start="20261220170000" stop="20261220181500"><title>NFL hidden</title></programme>
                <programme channel="one" start="20261220181500" stop="20261220190000"><title>NFL game</title></programme>
            """).use { regional ->
                val snapshots = listOf(east, west).map { it.snapshot(provider.id to network, local.id to regional) }
                val results = mutableMapOf<ChannelKey, List<GuideProgram>>()
                assertTrue(scanSportsCatalog(snapshots, now, now + 3600, plausible) { channel, programs ->
                    results[channel.key] = programs
                })
                val first = results.getValue(ChannelKey(east.key, 1))
                assertEquals(listOf("News", "NFL game"), first.map { it.title })
                assertEquals(now + 1800, first.last().start)
                val second = results.getValue(ChannelKey(west.key, 1))
                assertEquals(listOf("NFL hidden", "NFL game"), second.map { it.title })
                assertEquals(now + 900, second.last().start)
            }
        }
    }

    @Test fun changesToTheCatalogGroupsAssignmentOrProviderListingsInvalidateTheSavedRead() = runBlocking {
        val owner = source("return")
        val time = clockSeconds()
        val channel = owner.playlist.channel(lineup.channels.single())
        fun read() = SportsRead(listOf(owner.sportsInput()), emptyList(), now, now + 3600, now)
        fun SportsRead.current() = current(listOf(owner.sportsInput()), emptyList(), now, now + 3600, now,
            SportsSchedule(emptyList(), true))
        val initial = read()
        assertTrue(initial.current())
        owner.catalog = listOf(channel.copy(name = "New name"))
        assertFalse(initial.current())
        val renamed = read()
        owner.groups = listOf(LiveGroup("1", "Locals"))
        assertFalse(renamed.current())
        val regrouped = read()
        owner.schedules.assign(channel.key, EpgAssignment(4, "one", "Alternate"))
        assertFalse(regrouped.current())
        val reassigned = read()
        val alternate = owner.playlist.channel(LiveChannel(4, "Alternate"))
        store.cacheSchedule(alternate.key, ScheduleEntry(emptyList(), time))
        owner.schedules.searchSchedule(alternate)
        assertTrue(reassigned.current())
        val game = GuideProgram(time - 60, time + 300, "NFL game", "")
        store.cacheSchedule(channel.key, ScheduleEntry(listOf(game), time))
        owner.schedules.searchSchedule(channel)
        assertFalse(reassigned.current())
    }

    @Test fun cachedProviderListingsRespectAssignmentPriorityAndDisableAlongWithStartupTitles() = runBlocking {
        val owner = source("cached", sources = listOf(local, provider))
        val time = clockSeconds()
        val schedules = owner.schedules
        val assigned = owner.playlist.channel(LiveChannel(4, "Assigned"))
        schedules.assign(ChannelKey(owner.key, 1), EpgAssignment(4, "one", assigned.name))
        val game = GuideProgram(time - 60, time + 300, "NFL cached", "", "assigned-time", true)
        store.cacheSchedule(assigned.key, ScheduleEntry(listOf(game), time))
        schedules.searchSchedule(assigned)
        val titles = GuideTitleSnapshot.Builder(time).apply { add("one", time + 300, time + 600, "NFL next") }
        store.cacheGuideTitles(owner.key, titles.encode(lineup.guideIds))
        suspend fun programs(snapshot: SearchPlaylist, complete: Boolean = true): List<GuideProgram> {
            var result: List<GuideProgram>? = null
            assertEquals(complete, scanSportsCatalog(listOf(snapshot), time, time + 600, plausible) { _, row -> result = row })
            return checkNotNull(result)
        }
        val index = lineup.newIndex(context.cacheDir, retainPast = true)
        index.use {
            val format = DateTimeFormatter.ofPattern("yyyyMMddHHmmss", Locale.ROOT).withZone(ZoneOffset.UTC)
            val from = format.format(Instant.ofEpochSecond(game.start))
            val to = format.format(Instant.ofEpochSecond(game.end))
            it.build("""<tv><programme channel="one" start="$from" stop="$to"><title>News</title></programme></tv>"""
                .byteInputStream(), time)
            assertEquals("News", programs(owner.snapshot(local.id to it), complete = false).single().title)
        }
        store.saveEpgSources(owner.playlist, listOf(local, provider), listOf(provider))
        schedules.loadAssignments(owner.key)
        schedules.restoreTitles(owner.key)
        val cached = programs(owner.snapshot())
        assertEquals(listOf("NFL cached", "NFL next"), cached.map { it.title })
        assertFalse(cached.first().hasArchive)
        store.saveEpgSources(owner.playlist, listOf(provider), listOf(provider.copy(enabled = false)))
        schedules.loadAssignments(owner.key)
        assertTrue(programs(owner.snapshot()).isEmpty())
    }

    @Test fun lookingAheadDuringGuideStartupDoesNotDropCurrentProgramFromTheEpg() = runBlocking {
        val owner = source("tomorrow")
        val time = clockSeconds()
        val titles = GuideTitleSnapshot.Builder(time).apply { add("one", time - 120, time + 600, "NFL today") }
        store.cacheGuideTitles(owner.key, titles.encode(lineup.guideIds))
        owner.schedules.restoreTitles(owner.key)
        val snapshot = checkNotNull(owner.schedules.titles)
        scanSportsCatalog(listOf(owner.snapshot()), time + 3_600, time + 7_200, plausible, rangeNow = time) { _, row ->
            assertTrue(row.isEmpty())
        }
        assertEquals("NFL today", snapshot.programs(1, "one", time).single().title)
    }

    @Test fun disablingASourceImmediatelyHidesItsStaleReaderAndMissingFeedsLeaveOthersUsable() = runBlocking {
        val sources = listOf(local, provider)
        val owner = source("toggles", sources = sources)
        xml("""<programme channel="one" start="20261220170000" stop="20261220190000"><title>NFL</title></programme>""")
            .use { reader ->
                val snapshot = owner.snapshot(provider.id to reader)
                val titles = mutableListOf<String>()
                suspend fun scan() = scanSportsCatalog(listOf(snapshot), now, now + 3600, plausible) { _, programs ->
                    titles.addAll(programs.map { it.title })
                }
                assertFalse(scan())
                assertEquals(listOf("NFL"), titles)
                store.saveEpgSources(owner.playlist, sources, sources.map { it.copy(enabled = false) })
                owner.schedules.loadAssignments(owner.key)
                titles.clear()
                assertTrue(scan())
                assertTrue(titles.isEmpty())
            }
    }

    @Test fun closedReaderAndMissingCatalogMarkPartialButLeaveHealthyFeedsAndChannelNamesAvailable() = runBlocking {
        val owner = source("mixed", sources = listOf(provider, local))
        val closed = lineup.newIndex(context.cacheDir).also { it.close() }
        xml("""<programme channel="one" start="20261220170000" stop="20261220190000"><title>NFL</title></programme>""")
            .use { reader ->
                val snapshot = owner.snapshot(provider.id to closed, local.id to reader)
                var title: String? = null
                assertFalse(scanSportsCatalog(listOf(snapshot), now, now + 3600, plausible) { _, programs ->
                    title = programs.single().title
                })
                assertEquals("NFL", title)
            }
        val missing = owner.snapshot().copy(catalog = null)
        assertFalse(scanSportsCatalog(listOf(missing), now, now + 3600, plausible) { _, _ -> error("No catalog") })
    }

    @Test fun cancellationStopsTheCatalogAndLeavesTheNextScanUsable() = runBlocking {
        val snapshot = source("cancel").snapshot().copy(catalog = List(10_000) { LiveChannel(it.toLong(), "Local") })
        lateinit var task: Deferred<Boolean>
        var visits = 0
        task = async(start = CoroutineStart.LAZY) {
            scanSportsCatalog(listOf(snapshot), now, now + 3600, plausible) { _, _ ->
                visits++
                task.cancel()
            }
        }
        task.join()
        assertTrue(task.isCancelled)
        assertEquals(1, visits)
        visits = 0
        assertTrue(scanSportsCatalog(listOf(snapshot), now, now + 3600, plausible) { _, _ -> visits++ })
        assertEquals(10_000, visits)
    }
}
