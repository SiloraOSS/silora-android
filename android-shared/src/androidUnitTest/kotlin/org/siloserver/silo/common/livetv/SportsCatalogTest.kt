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

    @Test fun groupAloneCanIdentifyASeasonMissingFromMetadata() = runBlocking {
        val station = source("racing", lineup.copy(channels = listOf(LiveChannel(1, "03", groupId = "r"))))
        station.groups = listOf(LiveGroup("r", "NASCAR Xfinity Series"))
        xml("""<programme channel="one" start="20261220180000" stop="20261220200000">
            <title>United Rentals 300</title></programme>""").use { reader ->
            val playlists = listOf(station.snapshot(provider.id to reader))
            val local = discoverSportsEvents(emptyList(), playlists, now, now + 8 * 3600, now).listings.single()
            assertEquals("NASCAR_OREILLY", local.event.league)
            assertEquals(listOf(1L), local.ids())
            station.groups = listOf(LiveGroup("r", "NASCAR O'Reilly Auto Parts Series"))
            val channel = local.feeds.single().channel.key
            assertEquals(local.feeds.single(), local.event.recheckFeed(channel, null, emptyList(), playlists,
                now, now + 8 * 3600, now))
        }
    }

    @Test fun raceShortlistAndFullScanAgreeAndReusedSlotCannotTune() = runBlocking {
        val session = RaceSession("2026-12-20", "2026")
        val fp = SportsEvent("fp", "F1", now, "Chinese Grand Prix Practice 2", race = session)
        val q1 = SportsEvent("q", "MOTOGP", now, "Spain Qualifying 1", race = session)
        val event = SportsEvent("o", "NASCAR_OREILLY", now, "United Rentals 300", race = session)
        val events = listOf(fp, q1, event)
        val slots = listOf("F1 FP2", "MotoGP Q1", "NASCAR Xfinity Series: United Rentals 300")
            .mapIndexed { i, title -> LiveChannel(i + 1L, "$title 18:00 UTC") }
        val large = List(25_000) { LiveChannel(it + 10L, "Local ${it + 1}") } + slots
        val catalog = GuideLineup(mapOf(1L to "one", 2L to "two", 3L to "three"), emptyMap(), large)
        val station = source("race", catalog)
        val until = now + 3 * 3600
        val listing = listOf("one" to "F1 FP2", "two" to "MotoGP Q1", "three" to "Xfinity Series: United Rentals 300")
            .joinToString("") { (id, label) ->
                """<programme channel="$id" start="20261220180000" stop="20261220200000"><title>$label</title></programme>"""
            }
        xml(listing, catalog.guideIds).use { reader ->
            val playlists = listOf(station.snapshot(provider.id to reader))
            val first = firstSportsMatches(events, playlists, now, until, now)
            val result = discoverSportsEvents(events, playlists, now, until, now)
            assertEquals(listOf(1L, 2L, 3L), result.listings.flatMap { it.ids() })
            assertEquals(result.listings, first?.listings)
            val feed = result.listings.last().feeds.single()
            suspend fun recheck(guide: XmlGuideIndex, slate: List<SportsEvent> = events) =
                event.recheckFeed(feed.channel.key, null, slate, listOf(station.snapshot(provider.id to guide)),
                    now, until, now)
            assertNull(recheck(reader, listOf(event.copy(status = SportsStatus.CANCELED))))
            assertNull(recheck(reader, listOf(event.copy(start = now + 60))))
            xml(listing.replace("Xfinity Series", "O’Reilly Series"), catalog.guideIds).use { renamed ->
                assertEquals(feed, recheck(renamed))
            }
            xml(listing.replace("Rentals 300", "Rentals 300 Qualifying"), catalog.guideIds).use { changed ->
                assertNull(recheck(changed))
            }
        }
    }

    @Test fun wrestlingFindsXmlAndEventFeedsAndRechecksTheSelectedShow() = runBlocking {
        val station = source("network")
        val named = source("ppv", lineup.copy(channels = listOf(LiveChannel(1, "AEW Dynamite 1PM ET"))))
        val events = listOf(SportsEvent("d", "AEW", now, "AEW Dynamite #377 Holiday Bash"),
            SportsEvent("c", "AEW", now, "AEW Collision #176 Holiday Bash"))
        val until = now + 8 * 3600
        val listing = """<programme channel="one" start="20261220180000" stop="20261220200000">
            <title>All Elite Wrestling: Dynamite  ᴸᶦᵛᵉ</title></programme>"""
        xml(listing).use { reader ->
            val feeds = listOf(station.snapshot(provider.id to reader), named.snapshot())
            val schedule = discoverSportsEvents(events, feeds, now, until, now)
            assertTrue(schedule.complete)
            val choices = schedule.listings.first().feeds
            assertEquals(listOf(SportsEvidence.GuideTitle, SportsEvidence.EventChannel), choices.map { it.evidence })
            assertTrue(schedule.listings.last().feeds.isEmpty())
            for (choice in choices) {
                assertEquals(choice, events.first().recheckFeed(choice.channel.key, null, events,
                    feeds, now, until, now, schedule.evidence))
            }
            val offline = discoverSportsEvents(emptyList(), feeds, now, until, now).listings.single()
            assertTrue(offline.event.local)
            assertEquals(choices, offline.feeds)
            xml(listing.replace("Dynamite", "Collision")).use { changed ->
                assertNull(events.first().recheckFeed(choices.first().channel.key, null, events,
                    listOf(station.snapshot(provider.id to changed)), now, until, now, schedule.evidence))
            }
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

    @Test fun mondayNightHeadingsDoNotHideAnotherPlaylistsEventChannels() = runBlocking {
        val start = Instant.parse("2026-12-22T01:15:00Z").epochSecond
        val game = SportsEvent("game", "NFL", start, "Kansas City Chiefs vs New England Patriots",
            SportsParticipant("Kansas City Chiefs"), SportsParticipant("New England Patriots"), SportsStatus.SCHEDULED)
        val from = start - 17 * 3600
        val until = from + 24 * 3600
        // Even the station numbers can overlap across playlists.
        val first = source("first", lineup.copy(channels = listOf(
            LiveChannel(1, "NFL B 16: 20:15 MNF Patriots at Chiefs"),
        )))
        val second = source("second", lineup.copy(channels = listOf(
            LiveChannel(1, "NFL 01: Patriots vs. Chiefs (12.21 8:15 PM ET)"),
        )))
        xml("""
            <programme channel="one" start="20261221230000" stop="20261222011500">
                <title>Upcoming: MNF Patriots at Chiefs (starts Mon 21 Dec 8:15 PM ET)</title></programme>
            <programme channel="one" start="20261222011500" stop="20261222044500">
                <title>MNF Patriots at Chiefs</title></programme>
            <programme channel="one" start="20261222044500" stop="20261222054500">
                <title>Ended: MNF Patriots at Chiefs</title></programme>
        """).use { a ->
            xml("""
                <programme channel="one" start="20261222004500" stop="20261222011500">
                    <title>TEAMS ARE WARMING UP Patriots vs. Chiefs</title></programme>
                <programme channel="one" start="20261222011500" stop="20261222044500">
                    <title>Patriots vs. Chiefs</title></programme>
            """).use { b ->
                val playlists = listOf(first.snapshot(provider.id to a), second.snapshot(provider.id to b))
                for (at in listOf(start - 3600, start + 900)) {
                    val events = listOf(if (at < start) game else game.copy(status = SportsStatus.LIVE))
                    val feeds = if (at < start) playlists else playlists.reversed()
                    val initial = firstSportsMatches(events, feeds, from, until, at)
                    val schedule = discoverSportsEvents(events, feeds, from, until, at)
                    assertTrue(schedule.complete)
                    assertEquals(listOf(game.id), schedule.listings.map { it.event.id })
                    val choices = schedule.listings.single().feeds
                    assertEquals(2, choices.size)
                    assertEquals(setOf(first.key, second.key), choices.map { it.channel.playlist }.toSet())
                    assertEquals(choices, initial?.listings?.single()?.feeds)
                    for (choice in choices) {
                        assertEquals(choice, events.single().recheckFeed(choice.channel.key, null, events,
                            feeds, from, until, at, schedule.evidence))
                    }
                }
            }
        }
    }

    @Test fun fuzzyMatchingUsesTheEffectiveGuideAndRechecksTheCurrentLevel() = runBlocking {
        val game = SportsEvent("nfl", "NFL", now, "Tennessee Titans vs Indianapolis Colts",
            SportsParticipant("Tennessee Titans"), SportsParticipant("Indianapolis Colts"), SportsStatus.LIVE)
        val events = listOf(game)
        val owner = source("league", sources = listOf(local, provider))
        val until = now + 4 * 3600
        val row = """<programme channel="one" start="20261220180000" stop="20261220200000">
            <title>NFL: Colts take on Titnas</title></programme>"""
        xml(row).use { providerGuide ->
            xml("""<programme channel="one" start="20261220200000" stop="20261220220000">
                <title>Local news</title></programme>""").use { gaps ->
                val sources = listOf(owner.snapshot(local.id to gaps, provider.id to providerGuide))
                suspend fun scan(mode: SportsMatching) =
                    discoverSportsEvents(events, sources, now, until, now, matching = mode)
                assertTrue(scan(SportsMatching.Flexible).listings.single { it.event.id == game.id }.feeds.isEmpty())
                val result = scan(SportsMatching.Relaxed)
                val choice = result.listings.single().feeds.single()
                assertTrue(result.complete)
                assertTrue(choice.fuzzy)
                suspend fun check(mode: SportsMatching) = game.recheckFeed(choice.channel.key, null, events,
                    sources, now, until, now, result.evidence, matching = mode)
                assertEquals(choice, check(SportsMatching.Aggressive))
                assertNull(check(SportsMatching.Strict))
                val later = now + 3 * 3600
                assertEquals(choice, game.recheckFeed(choice.channel.key, null, events, sources, now, until, later,
                    confirmedLive = setOf(game.id), matching = SportsMatching.Relaxed))
                assertNull(game.recheckFeed(choice.channel.key, null, events, sources, now, until, later,
                    matching = SportsMatching.Relaxed))
                xml(row.replace("NFL: Colts take on Titnas", "Local news")).use { override ->
                    val changed = listOf(owner.snapshot(local.id to override, provider.id to providerGuide))
                    assertNull(game.recheckFeed(choice.channel.key, null, events, changed, now, until, now,
                        result.evidence, matching = SportsMatching.Aggressive))
                }
            }
        }
    }

    @Test fun overlappingSlotNoticesKeepOnlyConfirmedGamesUntilTheirOriginalEnd() = runBlocking {
        val start = now + 900
        val end = start + 3 * 3600 + 1800
        val game = SportsEvent("game", "NFL", start, "Kansas City Chiefs vs New England Patriots",
            SportsParticipant("Kansas City Chiefs"), SportsParticipant("New England Patriots"), SportsStatus.LIVE)
        val events = listOf(game)
        val station = "NFL 02: Patriots vs. Chiefs (12.20 1:15 PM ET)"
        val ids = mapOf(1L to "two", 2L to "two", 3L to "two", 4L to "two", 5L to "two", 6L to "one")
        val channels = listOf(
            LiveChannel(1, station),
            LiveChannel(2, station.replace("02:", "03:")),
            LiveChannel(3, station.replace("1:15", "1:10")),
            LiveChannel(4, station.replace("Patriots", "Bills")),
            LiveChannel(5, station.replace("12.20", "12.19")),
            LiveChannel(6, station.replace("02:", "01:")),
        )
        val owner = source("slots", GuideLineup(ids, emptyMap(), channels))
        val title = "Patriots vs. Chiefs ᴸⁱᵛᵉ"
        val filler = "NFL 02 - OFFLINE NFL 02"
        val programs = """
            <programme channel="two" start="20261220181500" stop="20261220214500"><title>$title</title></programme>
            <programme channel="two" start="20261220190000" stop="20261220200000"><title>$filler</title></programme>
            <programme channel="two" start="20261220200000" stop="20261220210000"><title>$filler</title></programme>
            <programme channel="two" start="20261220210000" stop="20261220220000"><title>$filler</title></programme>
            <programme channel="one" start="20261220181500" stop="20261220214500"><title>$title</title></programme>
            <programme channel="one" start="20261220210000" stop="20261220220000">
                <title>POSSIBLE OVERTIME New England Patriots at Kansas City Chiefs - Sunday, Dec 20 1:15 PM (EST)</title>
            </programme>
        """
        val until = now + 6 * 3600
        xml(programs, ids).use { reader ->
            val feeds = listOf(owner.snapshot(provider.id to reader))
            for (at in listOf(now + 3600, now + 7200, end - 1)) {
                val full = discoverSportsEvents(events, feeds, now, until, at)
                val listing = full.listings.single()
                assertEquals(listOf(1L, 6L), listing.ids(), "at $at")
                assertEquals(listing.feeds, firstSportsMatches(events, feeds, now, until, at)?.listings?.single()?.feeds)
                for (feed in listing.feeds) {
                    assertEquals(SportsEvidence.GuideTitle, feed.evidence)
                    assertEquals(feed, game.recheckFeed(feed.channel.key, null, events, feeds, now, until, at, full.evidence))
                    assertNull(game.recheckFeed(feed.channel.key, null, events, feeds, now, until, end, full.evidence))
                }
                if (at == end - 1) assertEquals(end, full.nextChange)
            }
            assertTrue(discoverSportsEvents(events, feeds, now, until, end).listings.single().feeds.isEmpty())
            val live = SportsMetadata(events, end).confirmedLiveGames(end, end)
            val overtime = discoverSportsEvents(events, feeds, now, until, end, confirmedLive = live)
            // The two different feeds share a valid kickoff listing even after its end.
            assertTrue(overtime.listings.single().ids().containsAll(listOf(1L, 6L)))
            val choice = overtime.listings.single().feeds.first { it.channel.id == 1L }
            assertEquals(choice, game.recheckFeed(choice.channel.key, null, events, feeds, now, until, end,
                overtime.evidence, confirmedLive = live))
            assertNull(game.recheckFeed(choice.channel.key, null, events, feeds, now, until, end, overtime.evidence))
            // The regular guide still has the shorter slot and the provider's own next program.
            val normal = reader.row("two").mergeSchedule(emptyList(), startup = false)
            assertEquals(now + 3600, normal.first().end)
            assertEquals(filler, normal[1].title)
        }
        // A later filler must not revive a game after a real replacement, or extend a short broadcast.
        for (changed in listOf(programs.replaceFirst(filler, "Local News"),
            programs.replaceFirst("20261220214500", "20261220190000"),
            programs.replaceFirst(title, "Giants at Browns"))) {
            xml(changed, ids).use { reader ->
                val feeds = listOf(owner.snapshot(provider.id to reader))
                val schedule = discoverSportsEvents(events, feeds, now, until, end - 1)
                assertEquals(listOf(6L), schedule.listings.single { it.event.id == game.id }.ids())
            }
        }
    }

    @Test fun freshLiveStatusKeepsTheKickoffStationThroughNightlyNewsAndMidnight() = runBlocking {
        val end = now + 3 * 3600
        val at = end + 900
        val game = SportsEvent("verified", "NFL", now, "Indianapolis Colts vs Tennessee Titans",
            SportsParticipant("Indianapolis Colts"), SportsParticipant("Tennessee Titans"), SportsStatus.LIVE, end)
        val owner = source("affiliate")
        xml("""
            <programme channel="one" start="20261220180000" stop="20261220210000">
                <title>NFL Football: Indianapolis Colts at Tennessee Titans</title></programme>
            <programme channel="one" start="20261220210000" stop="20261220220000">
                <title>Nightly News</title></programme>
        """).use { reader ->
            val feeds = listOf(owner.snapshot(provider.id to reader))
            val page = SportsMetadata(listOf(game), at)
            val live = page.confirmedLiveGames(at, at)
            val until = end + 24 * 3600
            // Simulate local midnight at the guide handoff to the news.
            val discovery = discoverSportsEvents(page.events, feeds, end, until, at, confirmedLive = live)
            val feed = discovery.listings.single().feeds.single()
            assertEquals(SportsEvidence.GuideTitle, feed.evidence)
            assertEquals(feed, game.recheckFeed(feed.channel.key, null, page.events, feeds, end, until, at,
                discovery.evidence, confirmedLive = live))
            val stale = page.copy(stale = true).confirmedLiveGames(at, at)
            assertTrue(stale.isEmpty())
            assertNull(game.recheckFeed(feed.channel.key, null, page.events, feeds, end, until, at,
                discovery.evidence, confirmedLive = stale))
            for (status in listOf(SportsStatus.FINAL, SportsStatus.DELAYED, SportsStatus.CANCELED,
                SportsStatus.POSTPONED, SportsStatus.SCHEDULED, SportsStatus.UNKNOWN)) {
                val changed = page.copy(events = listOf(game.copy(status = status)))
                val games = changed.confirmedLiveGames(at, at)
                assertTrue(games.isEmpty())
                assertNull(game.recheckFeed(feed.channel.key, null, changed.events, feeds, now, until, at,
                    confirmedLive = games))
            }
        }
    }

    @Test fun slotNoticesDoNotOverrideAnAssignmentOrHigherPriorityGuide() = runBlocking {
        val channel = LiveChannel(1, "NFL 02: Titans vs. Colts (12.20 1:00 PM ET)")
        val event = SportsEvent("verified", "NFL", now, "Tennessee Titans vs Indianapolis Colts",
            SportsParticipant("Tennessee Titans"), SportsParticipant("Indianapolis Colts"), SportsStatus.SCHEDULED)
        val plain = source("plain", lineup.copy(channels = listOf(channel)))
        val assigned = source("assigned", lineup.copy(channels = listOf(channel)))
        assigned.schedules.assign(ChannelKey(assigned.key, 1), EpgAssignment(2, "one", "Assigned"))
        val priority = source("priority", lineup.copy(channels = listOf(channel)), sources = listOf(local, provider))
        val program = """
            <programme channel="one" start="20261220180000" stop="20261220210000"><title>Titans vs. Colts</title></programme>
            <programme channel="one" start="20261220190000" stop="20261220200000"><title>NFL 02 - OFFLINE NFL 02</title></programme>
        """
        xml(program).use { providerXml ->
            xml(program.replace("20261220210000", "20261220190000")).use { preferred ->
                val feeds = listOf(plain.snapshot(provider.id to providerXml),
                    assigned.snapshot(provider.id to providerXml),
                    priority.snapshot(local.id to preferred, provider.id to providerXml))
                val schedule = discoverSportsEvents(listOf(event), feeds, now, now + 14400, now + 3900)
                assertEquals(plain.key, schedule.listings.single().feeds.single().channel.playlist)
            }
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

    @Test fun verifiedPlaylistClocksPromoteOnlyTheRightUnzonedEventInBothPasses() = runBlocking {
        val start = Instant.parse("2026-12-23T01:40:00Z").epochSecond
        val from = start - 17 * 3600
        val until = from + 86400
        val at = start + 3600
        fun game(a: String, b: String, hour: Long) = SportsEvent(a, "NCAAF", hour, "$a vs $b",
            SportsParticipant(a), SportsParticipant(b))
        val target = game("Washington", "Arizona State", start)
        val anchors = listOf(game("Oregon", "Ohio State", start - 600),
            game("Texas", "Michigan", start - 4200), game("Alabama", "Georgia", start - 7800))
        val slate = listOf(target) + anchors
        val label = "NCAAF 003: 20:30 Arizona State vs #22 Washington 12-22"
        val channels = listOf(LiveChannel(1, label), LiveChannel(2, label.replace("20:30", "20:10")),
            LiveChannel(3, label.replace("20:30", "01:30 UTC").replace("12-22", "12-23")),
            LiveChannel(4, label), LiveChannel(5, label.replace("12-22", "12-19")),
            LiveChannel(6, label.replace("20:30", "20:30 CT"))) +
            anchors.mapIndexed { i, game -> LiveChannel(10L + i, "NCAAF 01$i: ${20 - i}:30 ${game.title} 12-22") }
        val ids = channels.associate { it.id to it.id.toString() }
        val owner = source("east", GuideLineup(ids, emptyMap(), channels))
        val second = source("other", GuideLineup(emptyMap(), emptyMap(), listOf(LiveChannel(1, label))))
        val fmt = DateTimeFormatter.ofPattern("yyyyMMddHHmmss", Locale.ROOT).withZone(ZoneOffset.UTC)
        fun stamp(start: Long) = fmt.format(Instant.ofEpochSecond(start)) + " +0000"
        fun row(id: Long, start: Long, title: String) =
            """<programme channel="$id" start="${stamp(start)}" stop="${stamp(start + 14400)}"><title>$title</title></programme>"""
        val listings = anchors.mapIndexed { i, g -> row(10L + i, g.start, g.title) }.joinToString("") +
            row(4, start - 600, "Local News")
        xml(listings, ids).use { reader ->
            val playlists = listOf(owner.snapshot(provider.id to reader), second.snapshot())
            fun SportsSchedule.options() = this.listings.single { it.event.id == target.id }.feeds
            val early = firstSportsMatches(slate, playlists, from, until, at)!!
            val full = discoverSportsEvents(slate, playlists, from, until, at)
            assertEquals(listOf(1L, 3L), early.options().map { it.channel.id })
            assertTrue(early.options().all { it.timing == SportsTiming.ProviderClock && !it.fuzzy })
            val own = full.options().filter { it.channel.playlist == owner.key }
            assertEquals(early.options(), own.filter { it.timing == SportsTiming.ProviderClock })
            // A 30-minute pregame stays in the full list with its time warning.
            assertEquals(listOf(2L), own.filter { it.timing == SportsTiming.Unverified }.map { it.channel.id })
            assertEquals(SportsTiming.Unverified, full.options().single { it.channel.playlist == second.key }.timing)
            for (scan in listOf(early, full)) {
                val feed = scan.options().first()
                assertEquals(mapOf(owner.key to ZoneOffset.ofHours(-5)), scan.playlistOffsets)
                suspend fun recheck(id: Long) = target.recheckFeed(ChannelKey(owner.key, id), null, slate,
                    playlists, from, until, at, scan.evidence.takeIf { scan.complete }, checkedOffsets = scan.playlistOffsets)
                assertEquals(feed, recheck(1))
                assertEquals(SportsTiming.Unverified, recheck(2)?.timing)
                assertNull(recheck(4))
                assertNull(recheck(6))
            }

            // Even a consistent offset cannot choose between two scheduled games.
            val twice = slate + target.copy(id = "rematch", start = start + 3 * 3600)
            val firstLeg = firstSportsMatches(twice, playlists, from, until, at)!!
            val both = discoverSportsEvents(twice, playlists, from, until, at)
            for (scan in listOf(firstLeg, both)) {
                assertEquals(listOf(3L), scan.options().map { it.channel.id })
                assertFalse(scan.listings.single { it.event.id == "rematch" }.feeds.any { it.channel.id == 1L })
            }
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
