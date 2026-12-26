package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.IOException
import java.time.Instant
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.common.livetv.ChannelGroupLayout
import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.EpgAssignment
import org.siloserver.silo.common.livetv.GuideProgram
import org.siloserver.silo.common.livetv.GuideSchedules
import org.siloserver.silo.common.livetv.GuideTitleSnapshot
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveGroup
import org.siloserver.silo.common.livetv.LivePlaylist
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.PlaylistGuide
import org.siloserver.silo.common.livetv.PlaylistRefreshes
import org.siloserver.silo.common.livetv.PlaylistUpdate
import org.siloserver.silo.common.livetv.ProviderLogin
import org.siloserver.silo.common.livetv.ScheduleEntry
import org.siloserver.silo.common.livetv.XtreamProvider
import org.siloserver.silo.common.livetv.clockSeconds
import org.siloserver.silo.common.livetv.inGuideOrder
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LiveTvStoreIntegrationTest {
    private val prefs = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("live-tv-test", 0)
    private val transitions = DefaultIdentityTransitionBarrier()
    private val login = ProviderLogin("https://provider.example", "member", "test-secret")
    private val channel = LiveChannel(20L, "News")
    private val source = login.lineupKey()
    private val news = channel.copy(playlist = source)
    private val sources = setOf(source)

    private fun store(server: String, account: String, profile: String) =
        LiveTvStore(prefs, ApplicationProvider.getApplicationContext<Context>().filesDir, server, account, profile,
            transitions, transitions.generation.value)

    @Test fun globalFavoritesAndOrderKeepOverlappingStreamIdsIndependent() = runBlocking {
        val first = LivePlaylist(login)
        val second = LivePlaylist(login.copy(username = "other"))
        val keys = linkedSetOf(first.key, second.key)
        val other = news.copy(playlist = second.key, name = "News West")
        val sports = LiveChannel(21, "Sports", playlist = source)
        val rows = listOf(news, sports, other)
        val store = store("a", "1", "first")
        store.savePlaylists(emptyList(), listOf(first, second))
        store.saveChannelOrder(first.key, "favorites", listOf(sports, news))
        store.playlists()
        assertEquals(listOf(sports.key, news.key), store.channelOrder(null, "favorites"))
        val edit = GuideEditor.Favorites(rows, 0, emptySet())
        edit.horizontal(true)
        store.saveFavorites(edit)
        assertEquals(3, store.favorites(keys).size)
        store.saveChannelOrder(null, "favorites", listOf(other, news, sports))
        val reopened = store("a", "1", "first")
        assertEquals(listOf(other, news, sports), rows.inGuideOrder(reopened.channelOrder(null, "favorites")))
        assertEquals(listOf(sports.key, news.key), reopened.channelOrder(first.key, "favorites"))
        reopened.toggle(news)
        assertEquals(mapOf(other.key to other.name, sports.key to sports.name), reopened.favorites(keys))
        assertEquals(listOf(sports.key), reopened.channelOrder(first.key, "favorites"))
        assertEquals(listOf(other.key, sports.key), reopened.channelOrder(null, "favorites"))
        assertEquals(mapOf(other.key to other.name), reopened.favorites(setOf(second.key)))
        assertEquals(emptyMap(), store("a", "1", "second").favorites(keys))
        reopened.removePlaylist(listOf(first, second), second)
        assertEquals(listOf(sports.key), reopened.channelOrder(null, "favorites"))
    }

    @Test fun allChannelLimitsApplyPerPlaylistAndAcrossTheOrderedCatalogs() {
        val store = store("a", "1", "first")
        val a = PlaylistGuide(LivePlaylist(login), login.provider(), store)
        val other = login.copy(username = "other")
        val b = PlaylistGuide(LivePlaylist(other), other.provider(), store)
        a.catalog = (1L..6_000L).map { LiveChannel(it, "A") }
        b.catalog = (1L..10_001L).map { LiveChannel(it, "B") }
        val combined = allChannels(listOf(a, b))!!
        assertEquals(10_000, combined.size)
        assertEquals(ChannelKey(a.key, 1), combined.first().key)
        assertEquals(ChannelKey(b.key, 1), combined[6000].key)
        assertEquals(ChannelKey(b.key, 4000), combined.last().key)
        assertEquals(ChannelKey(b.key, 10_000), allChannels(listOf(b))!!.last().key)
        val hidden = combined.first()
        val filtered = allChannels(listOf(a, b), hidden, setOf(hidden.key))!!
        assertEquals(10_000, filtered.size)
        assertEquals(ChannelKey(a.key, 2), filtered.first().key)
        assertEquals(ChannelKey(b.key, 1), filtered[5999].key)
        assertEquals(ChannelKey(b.key, 4001), filtered.last().key)
        assertEquals(10_001, b.catalog!!.size)
        val layouts = mapOf<String?, ChannelGroupLayout>(b.key to ChannelGroupLayout(hiddenChannels = setOf(2L, 20_000L)))
        val guides = listOf(a, b).associateBy { it.key }
        val hiddenKeys = setOf(hidden.key, ChannelKey(b.key, 10_001))
        val expanded = allChannels(listOf(a, b), hiddenChannels = hiddenKeys, includeHidden = true)!!
        assertEquals(filtered, expanded.filterNot { it.key in hiddenKeys })
        val editor = GuideEditor.Visibility(expanded, ChannelKey(b.key, 1), hiddenKeys)
        assertEquals(6000, editor.index)
        assertEquals(false, editor.hidden(ChannelKey(b.key, 1)))
        editor.select()
        editor.moveTo(expanded.lastIndex)
        editor.select()
        assertEquals(setOf(ChannelKey(b.key, 1), ChannelKey(b.key, 10_001)), editor.changes)
        assertEquals(true, editor.hidden(hidden.key))
        assertEquals(false, editor.hidden(ChannelKey(b.key, 10_001)))
        val single = ChannelGroups(guides, layouts, combined = false)
        val favorites = linkedMapOf(ChannelKey(b.key, 2) to "Hidden", ChannelKey(a.key, 2) to "Visible")
        assertEquals(Category.Favorites(a.key), single.resolve(Category.Favorites(), null, favorites))
    }

    @Test fun coveredCursorPrefetchChecksTheSavedLeftEdgeWithoutRequestingProviderGaps() = runBlocking {
        val store = store("a", "1", "first")
        store.savePlaylists(emptyList(), listOf(LivePlaylist(login)))
        val now = clockSeconds()
        val left = now - 600
        val ended = GuideProgram(left - 120, now - 60, "Previous", "")
        val saved = ScheduleEntry(listOf(ended), now - 1800)
        store.cacheSchedule(news.key, saved)
        val titles = GuideTitleSnapshot.Builder(now).apply {
            for (id in listOf("older", "complete", "gap", "interior")) add(id, ended.end, now + 3600, "Current")
            add("complete", ended.start, ended.end, ended.title)
            add("interior", ended.start, left + 180, "First")
        }.encode(mapOf(news.id to "older", 21L to "complete", 22L to "gap", 23L to "interior"))
        store.cacheGuideTitles(source, titles)
        val http = OkHttpClient.Builder().addInterceptor { error("A covered cursor must not trigger a request") }.build()
        val schedules = GuideSchedules(XtreamProvider(login.address, login.username, login.password, http), store)
        schedules.restoreTitles(source)
        val slots = Semaphore(2)
        schedules.prefetch(news, slots, now, gridStart = ended.end)
        assertNull(schedules.cached(news))
        schedules.prefetch(news, slots, now, gridStart = left)
        assertEquals(saved, schedules.cached(news))
        val complete = news.copy(id = 21L)
        store.cacheSchedule(complete.key, saved)
        schedules.prefetch(complete, slots, now, gridStart = left)
        assertNull(schedules.cached(complete))
        val gap = news.copy(id = 22L)
        repeat(3) { schedules.prefetch(gap, slots, now, gridStart = left) }
        assertNull(schedules.cached(gap))
        val interior = news.copy(id = 23L)
        store.cacheSchedule(interior.key, saved)
        schedules.prefetch(interior, slots, now, gridStart = left)
        assertEquals(saved, schedules.cached(interior))
    }

    @Test fun coveredRowsLoadSavedReplayFlagsOnlyWhenVisible() = runBlocking {
        val store = store("a", "1", "first")
        store.savePlaylists(emptyList(), listOf(LivePlaylist(login)))
        val now = clockSeconds()
        val left = now - 600
        val ended = GuideProgram(left - 1200, now - 60, "Previous", "", "2026-12-17:20-35", hasArchive = true)
        val current = GuideProgram(ended.end, now + 1800, "Current", "")
        val page = (1L..7L).map { news.copy(id = it, archiveDays = 3) }
        val ids = page.associate { it.id to "guide-${it.id}" }
        val titles = GuideTitleSnapshot.Builder(now).apply {
            for (id in ids.values) {
                add(id, ended.start, ended.end, ended.title)
                add(id, current.start, current.end, current.title)
            }
        }.encode(ids)
        store.cacheGuideTitles(source, titles)
        for (channel in page) {
            store.cacheSchedule(channel.key, ScheduleEntry(listOf(ended, current), now))
        }
        val http = OkHttpClient.Builder().addInterceptor { error("Prefetch must stay local") }.build()
        val schedules = GuideSchedules(XtreamProvider(login.address, login.username, login.password, http), store)
        schedules.restoreTitles(source)
        val slots = Semaphore(2)
        for (channel in page) {
            schedules.prefetch(channel, slots, now, gridStart = left)
            assertNull(schedules.cached(channel))
        }

        val assigned = news.copy(archiveDays = 3)
        val saved = ScheduleEntry(listOf(ended.copy(hasArchive = false), current), now)
        store.cacheSchedule(assigned.key, saved)
        schedules.assign(assigned.key, EpgAssignment(1L, "guide-1", "Station 1"))
        schedules.prefetch(assigned, slots, now, gridStart = left)
        assertNull(schedules.cached(assigned))
        assertNull(schedules.cached(page.first()))

        suspend fun firstVisibleSchedule(channel: LiveChannel): ScheduleEntry {
            val ready = CompletableDeferred<ScheduleEntry>()
            val observer = launch {
                schedules.observe(channel, covered = true, archiveAt = ended.start) { ready.complete(it) }
            }
            return try {
                withTimeout(5_000) { ready.await() }
            } finally {
                observer.cancelAndJoin()
            }
        }
        val visible = page.first()
        assertEquals(true, firstVisibleSchedule(visible).programs.first().canOpenArchive(visible.archiveDays, now))
        // The assigned channel must use its own replay flags, even with the source in memory.
        assertEquals(saved, firstVisibleSchedule(assigned))
    }

    @Test fun prefetchedRowsSurviveRestartAndStayScopedToTheLineup() = runBlocking {
        val first = store("a", "1", "first")
        val a = LivePlaylist(login)
        val b = LivePlaylist(login.copy(username = "other"))
        first.savePlaylists(emptyList(), listOf(a, b))
        val now = clockSeconds()
        var requests = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            requests++
            val body = """{"epg_listings":[{
                "start_timestamp":${now - 600},"stop_timestamp":${now + 900},"title":"Local news",
                "start":"2026-12-14 09:30:00","has_archive":1
            }]}"""
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody()).build()
        }.build()
        val provider = XtreamProvider(login.address, login.username, login.password, client)
        val schedules = GuideSchedules(provider, first)
        schedules.prefetch(news, Semaphore(1))
        val expected = checkNotNull(schedules.cached(news))
        assertEquals("2026-12-14:09-30", expected.programs.single().archiveStart)
        val reopened = store("a", "1", "second")
        val next = GuideSchedules(provider, reopened)
        next.prefetch(news, Semaphore(1))
        assertEquals(expected, next.cached(news))
        assertEquals(1, requests)
        assertNull(reopened.cachedSchedule(ChannelKey(b.key, news.id)))
        assertNull(store("a", "2", "first").cachedSchedule(news.key))
        assertNull(store("b", "1", "first").cachedSchedule(news.key))
        first.cacheSchedule(news.key, expected.copy(refreshed = now - 86_401))
        assertNull(reopened.cachedSchedule(news.key))
        first.cacheSchedule(news.key, expected)
        first.removePlaylist(listOf(a, b), a)
        first.cacheSchedule(news.key, expected)
        assertNull(reopened.cachedSchedule(news.key))
    }

    private val guideNow = Instant.parse("2026-12-13T08:00:00Z").epochSecond
    private suspend fun LiveTvStore.savedGuideTitle(playlist: LivePlaylist) =
        openGuide(playlist, guideNow)?.use { it.programs(channel.id).first().title }

    @Test fun manualRefreshSuppliesOnlyTheChosenPlaylistAndKeepsItsLastGoodGuideOnFailure() = runBlocking {
        val store = store("a", "1", "first")
        val item = LivePlaylist(login)
        val other = LivePlaylist(login.copy(username = "other"))
        store.savePlaylists(emptyList(), listOf(item, other))
        var reject = false
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url
            val body = when {
                reject -> """{"user_info":{"auth":0}}"""
                url.encodedPath == "/xmltv.php" -> """
                    <tv><programme channel="news" start="20991213000000 +0000" stop="20991213010000 +0000">
                    <title>Evening News</title></programme></tv>
                """.trimIndent()
                url.queryParameter("action") == "get_live_categories" ->
                    """[{"category_id":"1","category_name":"Local"}]"""
                url.queryParameter("action") == "get_live_streams" ->
                    """[{"stream_id":20,"name":"News","epg_channel_id":"news"}]"""
                else -> """{"user_info":{"auth":1}}"""
            }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(body.toResponseBody()).build()
        }.build()
        val provider = XtreamProvider(login.address, login.username, login.password, client)
        val refreshes = PlaylistRefreshes()
        val directory = ApplicationProvider.getApplicationContext<Context>().cacheDir
        val empty = checkNotNull(store.updateTimes(item.key))
        assertNull(empty.channelsMillis)
        assertNull(empty.guideMillis)
        refreshes.refresh(store, item, directory, PlaylistUpdate.Channels, provider)
        val channels = checkNotNull(store.fullUpdateTimes(item))
        checkNotNull(channels.channelsMillis)
        assertNull(channels.guideMillis)
        val catalog = checkNotNull(store.cachedCatalog(item))
        assertEquals(listOf(LiveGroup("1", "Local")), catalog.groups)
        assertEquals(listOf(channel), catalog.lineup.channels)
        assertEquals(mapOf(20L to "news"), catalog.lineup.guideIds)
        assertNull(store.cachedCatalog(other))
        val now = clockSeconds()
        val row = ScheduleEntry(listOf(GuideProgram(now - 200, now + 500, "News", "Details")), now)
        store.cacheSchedule(news.key, row)
        refreshes.refresh(store, item, directory, PlaylistUpdate.Guide, provider)
        val saved = checkNotNull(store.updateTimes(item.key))
        assertEquals(channels.channelsMillis, saved.channelsMillis)
        checkNotNull(saved.guideMillis)
        assertEquals(saved, store("a", "1", "second").updateTimes(item.key))
        assertEquals(empty, store("a", "2", "first").updateTimes(item.key))
        assertEquals(empty, store.updateTimes(other.key))
        assertEquals(row, store.cachedSchedule(news.key))
        assertNull(store.savedGuideTitle(other))
        reject = true
        assertFailsWith<IOException> { refreshes.refresh(store, item, directory, PlaylistUpdate.Channels, provider) }
        assertFailsWith<IOException> { refreshes.refresh(store, item, directory, PlaylistUpdate.Guide, provider) }
        assertEquals(saved, store.updateTimes(item.key))
        assertEquals(catalog, store.cachedCatalog(item))
        assertEquals("Evening News", store("a", "1", "second").savedGuideTitle(item))
        store.removePlaylist(listOf(item, other), item)
        assertEquals(empty, store.updateTimes(item.key))
    }

    @Test fun bulkFavoritesOnlyChangeRowsInTheEditedGroup() = runBlocking {
        val first = store("a", "1", "default")
        val outside = LiveChannel(10, "Outside", playlist = source)
        val sports = LiveChannel(30, "Sports", playlist = source)
        first.toggle(outside)
        first.toggle(news)
        val initial = first.favorites(sources)
        val edit = GuideEditor.Favorites(listOf(news, sports), 0, initial.keys)
        edit.horizontal(right = false)
        assertEquals(initial, first.favorites(sources))
        edit.horizontal(right = true)
        edit.select()
        first.saveFavorites(edit)
        assertEquals(mapOf(outside.key to "Outside", sports.key to "Sports"), first.favorites(sources))
        assertEquals(emptyMap(), store("a", "1", "other").favorites(sources))
    }

    @Test fun savedMovesFollowStreamIdsInOnlyOneCategoryAndProfile() = runBlocking {
        val channels = listOf(news, LiveChannel(21, "West", playlist = source), LiveChannel(22, "East", playlist = source))
        val edit = GuideEditor.Reorder(channels, 0)
        edit.select()
        edit.horizontal(right = true)
        assertEquals(listOf(21L, 22L, 20L), edit.channels.map { it.id })
        edit.horizontal(right = false)
        assertEquals(false, edit.changed)
        edit.moveTo(1)
        edit.moveTo(2)
        edit.select()
        val first = store("a", "1", "default")
        first.saveChannelOrder(source, "group-7", edit.channels)
        val reopened = store("a", "1", "default")
        val order = reopened.channelOrder(source, "group-7")
        assertEquals(listOf(21L, 22L, 20L), order.map { it.id })
        val fresh = listOf(LiveChannel(32, "New", playlist = source), news, LiveChannel(22, "Renamed", playlist = source))
        assertEquals(listOf(fresh[2], news, fresh[0]), fresh.inGuideOrder(order))
        assertEquals(emptyList(), reopened.channelOrder(source, "all"))
        assertEquals(emptyList(), reopened.channelOrder(source, "favorites"))
        assertEquals(emptyList(), store("a", "1", "other").channelOrder(source, "group-7"))
        assertEquals(emptyList(), reopened.channelOrder(ProviderLogin(login.address, "other", "test").lineupKey(), "group-7"))
    }
}
