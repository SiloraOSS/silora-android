package org.siloserver.silo.common.livetv

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.time.Instant
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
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
class LiveSearchTest {
    private val now = Instant.parse("2026-12-13T07:45:00Z").epochSecond
    private val context get() = ApplicationProvider.getApplicationContext<Context>()

    private suspend fun source(
        name: String, lineup: GuideLineup, guideDays: Int = 0, pastDays: Int = 0, names: ChannelNames = ChannelNames(),
    ): PlaylistGuide {
        val store = LiveTvStore(context.getSharedPreferences("search-$name", 0), context.filesDir,
            "server", "search", "profile", DefaultIdentityTransitionBarrier(), 0)
        val playlist = LivePlaylist(ProviderLogin("https://$name.invalid", "viewer", "example"), channelNames = names)
        store.savePlaylists(emptyList(), listOf(playlist))
        if (guideDays > 0 || pastDays > 0) {
            store.saveUpdatePolicy(playlist, PlaylistUpdatePolicy(guideDays = guideDays, pastDays = pastDays))
        }
        val login = playlist.login
        val provider = XtreamProvider(login.address, login.username, login.password, OkHttpClient())
        return PlaylistGuide(playlist, provider, store).apply {
            catalogLoaded(lineup)
            schedules.loadAssignments(playlist.key)
        }
    }

    @Test fun returningFromPlaybackIncludesNewNativeReplaysAlongsideEarlierChecks() = runBlocking {
        val store = LiveTvStore(context.getSharedPreferences("search-return", 0), context.filesDir,
            "server", "search", "profile", DefaultIdentityTransitionBarrier(), 0)
        val login = ProviderLogin("https://return.invalid", "viewer", "example")
        val playlist = LivePlaylist(login)
        store.savePlaylists(emptyList(), listOf(playlist))
        val source = PlaylistGuide(playlist, XtreamProvider(login.address, login.username, login.password, OkHttpClient()), store)
        val channel = playlist.channel(LiveChannel(1, "Sport", archiveDays = 3))
        source.catalogLoaded(GuideLineup(emptyMap(), emptyMap(), listOf(channel)))
        source.schedules.loadAssignments(playlist.key)
        val time = clockSeconds()
        val older = GuideProgram(time - 7200, time - 3600, "Match", "", "2026-12-13:06-00", true)
        val ended = GuideProgram(time - 3600, time - 60, "Match", "", "2026-12-13:07-00", true)
        store.cacheSchedule(channel.key, ScheduleEntry(listOf(older, ended), time))
        source.schedules.searchSchedule(channel)
        val result = LiveSearchQuery("match").programs(
            listOf(SearchPlaylist(source, source.catalog, null, false)), time, 10, mapOf(channel.key to listOf(older)),
        )
        assertEquals(listOf(ended.start, older.start), result.pages.getValue(SearchSection.Replay).hits.map { it.program?.start })
    }

    @Test fun shorterWindowAlsoFiltersOlderFullIndexesAndVerifiedSchedulesByPlaylist() = runBlocking {
        val lineup = GuideLineup(mapOf(1L to "sport"), emptyMap(), listOf(LiveChannel(1, "Sport")))
        val short = source("short", lineup, 1)
        val full = source("full", lineup)
        val provider = EpgSource.PROVIDER.id
        lineup.newIndex(context.cacheDir).use { index ->
            index.build("""<tv><programme channel="sport" start="20261215070000" stop="20261215080000">
                <title>Match</title></programme></tv>""".byteInputStream(), now)
            val reader = EpgIndex(listOf(provider), mapOf(provider to index))
            val playlists = listOf(short, full).map { SearchPlaylist(it, it.catalog, reader, false) }
            val verified = mapOf(ChannelKey(short.key, 1) to index.programs(1L))
            val results = LiveSearchQuery("match").programs(playlists, now, 10, verified)
            assertEquals(listOf(full.key), results.pages.getValue(SearchSection.Upcoming).hits.map { it.channel.playlist })
        }
    }

    @Test fun shorterHistoryFiltersOldTitleScansAndVerifiedRecordingsWithoutExtendingReplayRights() = runBlocking {
        val lineup = GuideLineup(mapOf(1L to "sport", 2L to "sport"), emptyMap(), listOf(
            LiveChannel(1, "Sports", archiveDays = 3), LiveChannel(2, "Local", archiveDays = 1),
        ))
        val short = source("short", lineup, pastDays = 1)
        val wide = source("wide", lineup, pastDays = 7)
        val provider = EpgSource.PROVIDER.id
        lineup.newIndex(context.cacheDir).use { index ->
            index.build("""<tv>
                <programme channel="sport" start="20261211070000" stop="20261211080000"><title>Match</title></programme>
                <programme channel="sport" start="20261213070000" stop="20261213080000"><title>News</title></programme>
            </tv>""".byteInputStream(), now)
            val reader = EpgIndex(listOf(provider), mapOf(provider to index))
            val playlists = listOf(short, wide).map { SearchPlaylist(it, it.catalog, reader, false) }
            val query = LiveSearchQuery("Match")
            val expected = listOf(ChannelKey(wide.key, 1))
            assertEquals(expected, query.programs(playlists, now, 10, emptyMap()).pending.map { it.key })
            val archived = GuideProgram(now - 175_500, now - 171_900, "Match", "", "2026-12-11:07-00", true)
            val checked = listOf(short, wide).flatMap { source ->
                lineup.channels.map { ChannelKey(source.key, it.id) to listOf(archived) }
            }.toMap()
            val results = query.programs(playlists, now, 10, checked)
            assertEquals(expected, results.pages.getValue(SearchSection.Replay).hits.map { it.channel.key })
        }
    }

    @Test fun cancellingAQueryStopsTheCatalogScanAndLeavesTheNextQueryUsable() = runBlocking {
        val channel = LiveChannel(1, "Coast News")
        val owner = source("news", GuideLineup(emptyMap(), emptyMap(), listOf(channel)))
        lateinit var scan: Deferred<List<SearchHit>>
        var reads = 0
        val interrupted = object : AbstractList<LiveChannel>() {
            override val size = 100
            override fun get(index: Int): LiveChannel {
                reads++
                if (index == 1) scan.cancel()
                return channel
            }
        }
        val selection = SearchPlaylist(owner, interrupted, null, false)
        scan = async(start = CoroutineStart.LAZY) { LiveSearchQuery("old").channels(listOf(selection)) }
        scan.join()
        assertTrue(scan.isCancelled)
        assertEquals(2, reads)
        val updated = selection.copy(catalog = owner.catalog)
        assertEquals(channel.copy(playlist = owner.key), LiveSearchQuery("news").channels(listOf(updated)).single().channel)
    }

    @Test fun hiddenPrefixesAndSuffixesRemainSearchableWithoutDuplicateHits() = runBlocking {
        val lineup = GuideLineup(emptyMap(), emptyMap(), listOf(LiveChannel(1, "US News HD")))
        val owner = source("alias", lineup, names = ChannelNames("US ;", " HD;"))
        val snapshots = listOf(SearchPlaylist(owner, owner.catalog, null, false, customNames = mapOf(1L to "My News")))
        for (term in listOf("News", "US", "HD", "US News HD", "MY NEWS")) {
            val hit = LiveSearchQuery(term).channels(snapshots).single().channel
            assertEquals("News", hit.name)
            assertEquals("US News HD", hit.providerName)
            assertEquals(ChannelKey(owner.key, 1), hit.key)
        }
    }

    @Test fun hiddenStreamsDoNotConsumeSearchSlotsOrRequestArchiveChecks() = runBlocking {
        val lineup = GuideLineup(emptyMap(), emptyMap(), listOf(LiveChannel(1, "News", archiveDays = 3)))
        val a = source("first", lineup)
        val b = source("second", lineup)
        val hidden = ChannelKey(a.key, 1)
        val visible = ChannelKey(b.key, 1)
        val snapshots = listOf(a, b).map {
            SearchPlaylist(it, it.catalog, null, false, excludedChannels = setOf(hidden))
        }
        val query = LiveSearchQuery("News")
        assertEquals(visible, query.channels(snapshots).single().channel.key)
        assertEquals(visible, query.programs(snapshots, now, 1, emptyMap()).pending.single().key)
        val shows = listOf(
            GuideProgram(now - 6300, now - 2700, "News", "", "2026-12-13:06-00", true),
            GuideProgram(now - 2700, now + 900, "News", ""),
            GuideProgram(now + 900, now + 4500, "News", ""),
        )
        val checked = mapOf(hidden to shows, visible to shows)
        val filtered = query.programs(snapshots, now, 1, checked)
        for (section in listOf(SearchSection.Now, SearchSection.Upcoming, SearchSection.Replay)) {
            val page = filtered.pages.getValue(section)
            assertEquals(visible, page.hits.single().channel.key)
            assertFalse(page.more)
        }
        val included = snapshots.map { it.copy(excludedChannels = emptySet()) }
        assertEquals(listOf(hidden, visible), query.channels(included).map { it.channel.key })
        assertTrue(query.programs(included, now, 1, checked).pages.values.all { it.more })
    }

    @Test fun searchesBeyondTheGuideLimitAndPreservesPlaylistIdentity() = runBlocking {
        val channels = (1L..25_000L).map { LiveChannel(it, if (it == 25_000L) "US NBA TV" else "Channel $it") }
        val a = source("one", GuideLineup(emptyMap(), emptyMap(), channels))
        val b = source("two", GuideLineup(emptyMap(), emptyMap(), listOf(LiveChannel(25_000, "NBA TV"))))
        val all = listOf(a, b).map { SearchPlaylist(it, it.catalog, null, false) }
        val query = LiveSearchQuery(" nba tv ")
        assertEquals(listOf(b.key, a.key), query.channels(all).map { it.channel.playlist })
        assertEquals(ChannelKey(a.key, 25_000), query.channels(all.take(1)).single().channel.key)
        assertTrue(LiveSearchQuery("  ").channels(all).isEmpty())
    }

    @Test fun findsUnvisitedListingsAndChecksTheActualStreamsArchive() = runBlocking {
        val lineup = GuideLineup(mapOf(2L to "sports"), emptyMap(), listOf(
            LiveChannel(1, "UHD", archiveDays = 2), LiveChannel(2, "Sports"), LiveChannel(3, "Other", archiveDays = 1),
        ))
        val a = source("one", lineup)
        val key = ChannelKey(a.key, 1)
        a.schedules.assign(key, EpgAssignment(2, "sports", "Sports"))
        lineup.newIndex(context.cacheDir).use { index ->
            index.build("""
                <tv>
                  <programme channel="sports" start="20261213060000 +0000" stop="20261213070000 +0000"><title>NBA past</title></programme>
                  <programme channel="sports" start="20261213070000 +0000" stop="20261213080000 +0000"><title>NBA live</title></programme>
                  <programme channel="sports" start="20261213080000 +0000" stop="20261213090000 +0000"><title>NBA next</title></programme>
                </tv>
            """.trimIndent().byteInputStream(), now)
            val query = LiveSearchQuery("nba")
            val guide = EpgIndex(listOf(EpgSource.PROVIDER.id), mapOf(EpgSource.PROVIDER.id to index))
            val playlists = listOf(SearchPlaylist(a, a.catalog, guide, false))
            // Provider history has no row body after restore. A second,
            // sparse guide must not prevent archive candidate verification.
            val multi = EpgIndex(listOf("local", EpgSource.PROVIDER.id), guide.readers)
            val old = LiveSearchQuery("NBA past").programs(listOf(SearchPlaylist(a, a.catalog, multi, false)),
                now, 100, emptyMap())
            assertEquals(1, old.suggested)
            assertEquals(1L, old.pending.first().id)
            assertTrue(old.pages.getValue(SearchSection.Replay).hits.isEmpty())
            val result = query.programs(playlists, now, 100, emptyMap())
            assertEquals(listOf(1L, 3L), result.pending.map { it.id })
            assertEquals(1, result.suggested)
            assertTrue(result.pages.getValue(SearchSection.Replay).hits.isEmpty())
            assertEquals(setOf(1L, 2L), result.pages.getValue(SearchSection.Now).hits.map { it.channel.id }.toSet())
            assertEquals("NBA next", result.pages.getValue(SearchSection.Upcoming).hits.first().program?.title)
            assertEquals(2, index.programs(2).size)
            val past = GuideProgram(now - 6300, now - 2700, "NBA past", "", "2026-12-13:06-00", true)
            val checked = mapOf(key to listOf(past, past.copy(start = now - 8000, hasArchive = false)))
            val updated = query.programs(playlists, now, 1, checked)
            assertTrue(updated.pages.getValue(SearchSection.Now).more)
            val replay = updated.pages.getValue(SearchSection.Replay)
            assertFalse(replay.more)
            assertEquals(key, replay.hits.single().channel.key)
            assertEquals(past, replay.hits.single().program)

            // A refreshed catalog moved the sports feed to stream 3, but
            // its new XML failed. Stream 1 still has a manual assignment.
            a.catalogLoaded(GuideLineup(mapOf(3L to "sports"), emptyMap(), lineup.channels))
            val changed = listOf(SearchPlaylist(a, a.catalog, guide, true))
            val remapped = query.programs(changed, now, 100, emptyMap())
            assertEquals(setOf(1L, 3L), remapped.pages.getValue(SearchSection.Now).hits.map { it.channel.id }.toSet())
        }
    }

    @Test fun searchResolvesPriorityBeforeMatchingAndKeepsIdenticalIdsInSeparatePlaylists() = runBlocking {
        val lineup = GuideLineup(mapOf(1L to "same"), emptyMap(), listOf(LiveChannel(1, "Local")))
        val a = source("east", lineup)
        val b = source("west", lineup)
        val provider = EpgSource.PROVIDER.id
        fun build(title: String) = lineup.newIndex(context.cacheDir).apply {
            build("""<tv><programme channel="same" start="20261213070000" stop="20261213080000">
                <title>$title</title></programme></tv>""".trimIndent().byteInputStream(), now)
        }
        build("Evening News").use { original ->
            build("Evening Sport").use { other ->
                val feeds = mapOf(provider to original, "backup" to other)
                val playlists = listOf(
                    SearchPlaylist(a, a.catalog, EpgIndex(listOf(provider, "backup"), feeds), false),
                    SearchPlaylist(b, b.catalog, EpgIndex(listOf("backup", provider), feeds), false),
                )
                suspend fun results(query: String) = LiveSearchQuery(query).programs(playlists, now, 10, emptyMap())
                    .pages.getValue(SearchSection.Now).hits.map { it.channel.key }
                assertEquals(listOf(ChannelKey(a.key, 1)), results("news"))
                assertEquals(listOf(ChannelKey(b.key, 1)), results("sport"))
                assertEquals(2, results("Evening").size)
            }
        }
    }
}
