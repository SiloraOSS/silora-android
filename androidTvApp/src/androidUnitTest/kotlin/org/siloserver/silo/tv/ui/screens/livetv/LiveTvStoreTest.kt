package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.IOException
import java.nio.ByteBuffer
import java.time.Instant
import java.util.zip.CRC32
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Semaphore
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.ChannelLogo
import org.siloserver.silo.common.livetv.GuideGenre
import org.siloserver.silo.common.livetv.GuideProgram
import org.siloserver.silo.common.livetv.GuideTitleSnapshot
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveGroup
import org.siloserver.silo.common.livetv.LiveSearchQuery
import org.siloserver.silo.common.livetv.PlaylistUpdate
import org.siloserver.silo.common.livetv.PlaylistUpdatePolicy
import org.siloserver.silo.common.livetv.XmlGuideIndex
import org.siloserver.silo.common.livetv.XtreamProvider
import org.siloserver.silo.common.store.LiveTvLineupFiles
import org.siloserver.silo.network.AccountSignIn
import org.siloserver.silo.network.AndroidServerRegistry
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier
import org.siloserver.silo.network.EncryptedTokenManagerImpl
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LiveTvStoreTest {
    private val prefs = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("live-tv-test", 0)
    private val transitions = DefaultIdentityTransitionBarrier()
    private val login = ProviderLogin("https://provider.example", "member", "test-secret")
    private val channel = LiveChannel(20L, "News")
    private val source = login.lineupKey()
    private val news = channel.copy(playlist = source)
    private val sources = setOf(source)

    private fun store(server: String, account: String, profile: String, legacyLiveHls: Boolean = false) =
        LiveTvStore(prefs, ApplicationProvider.getApplicationContext<Context>().filesDir, server, account, profile,
            transitions, transitions.generation.value, legacyLiveHls)

    @Test fun migratesExistingLoginOnceWithoutChangingLineupOrProfileKeys() = runBlocking {
        val legacy = AndroidServerRegistry.accountScopedKey("a", "1", "live_tv.v1.login")
        val fields = listOf(login.address, login.username, login.password)
        prefs.edit().putString(legacy, Json.encodeToString(fields)).commit()
        val first = store("a", "1", "first")
        val second = store("a", "1", "second")
        first.toggle(news)
        first.cacheAllChannels(login, listOf(channel))
        second.recordChannel(news)
        second.saveChannelOrder(source, "all", listOf(news))

        val migrated = first.playlists()
        assertEquals(listOf(LivePlaylist(login, "provider.example")), migrated)
        assertEquals(false, prefs.contains(legacy))
        assertEquals(migrated, second.playlists())
        assertEquals(emptyList(), store("a", "2", "first").playlists())
        val changed = login.copy(password = "new-password")
        val renamed = LivePlaylist(changed, "My TV")
        first.savePlaylists(migrated, listOf(renamed))
        assertEquals(renamed, second.playlists().single())
        assertEquals(mapOf(news.key to "News"), first.favorites(setOf(changed.lineupKey())))
        assertEquals(emptyMap(), second.favorites(setOf(changed.lineupKey())))
        assertEquals(listOf(news), second.recentChannels(setOf(changed.lineupKey())))
        assertEquals(listOf(news.key), second.channelOrder(changed.lineupKey(), "all"))
        assertEquals(listOf(channel), second.cachedChannels(changed))
        assertEquals(false, changed.toString().contains(changed.password))
        assertEquals(false, renamed.toString().contains(changed.password))
    }

    @Test fun updatePolicyFollowsTheSubscriptionAcrossProfilesButNotRemoval() = runBlocking {
        val legacy = AndroidServerRegistry.accountScopedKey("a", "1", "live_tv.v1.login")
        prefs.edit().putString(legacy, Json.encodeToString(listOf(login.address, login.username, login.password))).commit()
        val first = store("a", "1", "first")
        val second = store("a", "1", "second")
        val item = first.playlists().single()
        val other = LivePlaylist(login.copy(username = "other"))
        val defaults = PlaylistUpdatePolicy(24, 24, channelsOnStart = false, guideOnStart = false)
        assertEquals(defaults, first.updatePolicy(item))
        first.savePlaylists(listOf(item), listOf(item, other))
        val changed = PlaylistUpdatePolicy(48, 0, channelsOnStart = false, guideOnStart = true, guideDays = 3)
        first.saveUpdatePolicy(item, changed)
        assertEquals(changed, second.updatePolicy(item))
        assertEquals(defaults, second.updatePolicy(other))
        assertEquals(defaults, store("a", "2", "first").updatePolicy(item))
        val renamed = item.copy(login = login.copy(password = "new"), name = "Renamed")
        second.savePlaylists(listOf(item, other), listOf(other, renamed))
        assertEquals(changed, first.updatePolicy(renamed))
        second.removePlaylist(listOf(other, renamed), renamed)
        assertFailsWith<LiveTvStorageFailure> { first.saveUpdatePolicy(renamed, changed) }
        first.savePlaylists(listOf(other), listOf(other, item))
        assertEquals(defaults, second.updatePolicy(item))
    }

    @Test fun onlyOldPlaylistsInheritTheDeviceTransportAndNewChoicesAreIndependent() = runBlocking {
        val key = AndroidServerRegistry.accountScopedKey("a", "1", "live_tv.v1.playlists")
        val row = mapOf("address" to login.address, "username" to login.username, "password" to login.password,
            "name" to "First", "enabled" to "true")
        val disabled = row + mapOf("username" to "second", "enabled" to "false")
        prefs.edit().putString(key, Json.encodeToString(listOf(row, disabled))).commit()
        val defaultStore = store("a", "1", "first")
        assertTrue(defaultStore.playlists().all { it.transport == LiveTransport.MpegTs })
        val first = store("a", "1", "first", legacyLiveHls = true)
        val saved = first.playlists()
        assertEquals(listOf(LiveTransport.Hls, LiveTransport.Hls), saved.map { it.transport })
        val added = LivePlaylist.fromForm(login.copy(username = "third"), "", null)
        assertEquals(LiveTransport.MpegTs, added.transport)
        val changed = listOf(saved[0].copy(transport = LiveTransport.MpegTs), saved[1].copy(enabled = true), added)
        first.savePlaylists(saved, changed)
        assertEquals(changed, store("a", "1", "second", legacyLiveHls = true).playlists())
        assertEquals(changed, store("a", "1", "second").playlists())
        assertTrue(store("a", "2", "first", legacyLiveHls = true).playlists().isEmpty())
        prefs.edit().putString(key, Json.encodeToString(listOf(row + ("transport" to "unknown")))).commit()
        assertEquals(LiveTransport.MpegTs, first.playlists().single().transport)
    }

    @Test fun verifiedConnectionsAndTransportFollowTheSubscriptionAcrossEdits() = runBlocking {
        val first = store("a", "1", "first")
        val second = store("a", "1", "second")
        val original = LivePlaylist(login, enabled = false, verifiedConnections = 3, transport = LiveTransport.Hls)
        val other = LivePlaylist(login.copy(username = "other"))
        val both = listOf(original, other)
        first.savePlaylists(emptyList(), both)
        assertEquals(both, second.playlists())
        assertEquals(emptyList(), store("a", "2", "first").playlists())
        val rotated = login.copy(address = login.address + "/player_api.php", password = "new")
        val edited = LivePlaylist.fromForm(rotated, " Renamed ", original)
        assertEquals(original.copy(login = rotated, name = "Renamed"), edited)
        val reordered = listOf(other, edited)
        second.savePlaylists(both, reordered)
        assertEquals(reordered, first.playlists())
        assertNull(LivePlaylist.fromForm(login.copy(username = "changed"), "", edited).verifiedConnections)
        val replaced = LivePlaylist.fromForm(login.copy(address = "https://new.example"), "", edited)
        assertNull(replaced.verifiedConnections)
        assertEquals(LiveTransport.MpegTs, replaced.transport)
        first.savePlaylists(reordered, listOf(other, replaced))
        assertEquals(listOf(other, replaced), second.playlists())
    }

    @Test fun verifiedLimitEditsPreserveFreshPlaylistStateAndCannotRestoreRemovedAccounts() = runBlocking {
        val first = store("a", "1", "first")
        val second = store("a", "1", "second")
        val a = LivePlaylist(login)
        val b = LivePlaylist(login.copy(username = "other"), "Backup")
        first.savePlaylists(emptyList(), listOf(a, b))
        val reordered = listOf(b, a.copy(name = "Renamed"))
        second.savePlaylists(listOf(a, b), reordered)
        first.saveConnectionLimit(a.key, 3)
        assertEquals(listOf(b, reordered[1].copy(verifiedConnections = 3)), second.playlists())
        assertEquals(emptyList(), store("a", "2", "first").playlists())
        first.saveConnectionLimit(a.key, null)
        assertEquals(reordered, second.playlists())
        second.removePlaylist(reordered, reordered[1])
        assertFailsWith<LiveTvStorageFailure> { first.saveConnectionLimit(a.key, 2) }
        assertEquals(listOf(b), first.playlists())
    }

    @Test fun aMissingOrMalformedConnectionLimitNeverGrantsExtraStreams() = runBlocking {
        val key = AndroidServerRegistry.accountScopedKey("a", "1", "live_tv.v1.playlists")
        val first = store("a", "1", "first")
        val playlist = LivePlaylist(login)
        first.savePlaylists(emptyList(), listOf(playlist))
        val legacy = requireNotNull(prefs.getString(key, null))
        assertEquals(false, legacy.contains("verifiedConnections"))
        assertEquals(listOf(playlist), first.playlists())
        for (value in listOf("\"0\"", "\"-1\"", "\"bad\"", "\"2147483648\"", "null", "2", "[]")) {
            val malformed = legacy.replace("}]", ",\"verifiedConnections\":$value}]")
            prefs.edit().putString(key, malformed).commit()
            assertEquals(listOf(playlist), first.playlists())
        }
    }

    @Test fun playlistEditsAreAccountScopedAndRemovalOnlyClearsTheChosenLineup() = runBlocking {
        val first = store("a", "1", "first")
        val second = store("a", "1", "second")
        val a = LivePlaylist(login)
        val b = LivePlaylist(login.copy(username = "other"), "Backup")
        val both = listOf(a, b)
        assertEquals(false, first.hasEnabledPlaylist())
        first.savePlaylists(emptyList(), both)
        assertEquals(true, second.hasEnabledPlaylist())
        assertEquals(false, store("a", "2", "first").hasEnabledPlaylist())
        val disabled = both.map { it.copy(enabled = false) }
        first.savePlaylists(both, disabled)
        assertEquals(false, second.hasEnabledPlaylist())
        first.savePlaylists(disabled, both)
        first.saveGuideCategory("global:all")
        second.saveGuideCategory("${a.key}:group-11")
        assertEquals("global:all", store("a", "1", "first").guideCategory())
        assertEquals("${a.key}:group-11", store("a", "1", "second").guideCategory())
        assertNull(store("a", "2", "first").guideCategory())
        for (playlist in both) {
            first.toggle(channel.copy(playlist = playlist.key))
            second.toggle(channel.copy(playlist = playlist.key))
            second.recordChannel(channel.copy(playlist = playlist.key))
            second.saveChannelOrder(playlist.key, "favorites", listOf(channel.copy(playlist = playlist.key)))
            second.cacheAllChannels(playlist.login, listOf(channel))
        }
        val reordered = listOf(b.copy(enabled = false), a)
        second.savePlaylists(both, reordered)
        assertEquals(reordered, store("a", "1", "third").playlists())
        assertEquals(listOf(channel.copy(playlist = b.key)), second.recentChannels(setOf(b.key)))
        assertFailsWith<LiveTvStorageFailure> { first.savePlaylists(both, both.reversed()) }
        assertFailsWith<LiveTvStorageFailure> {
            first.savePlaylists(reordered, reordered + a.copy(login = login.copy(password = "new")))
        }
        first.removePlaylist(reordered, a)
        assertNull(second.guideCategory())
        assertEquals("global:all", first.guideCategory())
        assertEquals(listOf(b.copy(enabled = false)), second.playlists())
        assertEquals(emptyMap(), first.favorites(sources))
        assertEquals(emptyMap(), second.favorites(sources))
        assertEquals(emptyList(), second.recentChannels(sources))
        assertEquals(emptyList(), second.channelOrder(source, "favorites"))
        assertNull(first.cachedChannels(login))
        assertEquals(mapOf(ChannelKey(b.key, 20) to "News"), first.favorites(setOf(b.key)))
        assertEquals(listOf(ChannelKey(b.key, 20)), second.channelOrder(b.key, "favorites"))
        assertEquals(listOf(channel), second.cachedChannels(b.login))
    }

    @Test fun correctionsFollowThePlaylistAcrossProfilesUntilResetOrRemoval() = runBlocking {
        val first = store("a", "1", "first")
        val second = store("a", "1", "second")
        val playlist = LivePlaylist(login)
        val other = LivePlaylist(login.copy(username = "second"))
        val playlists = listOf(playlist, other)
        first.savePlaylists(emptyList(), playlists)
        val assignment = EpgAssignment(44, "sports.us", "ESPN")
        first.assignEpg(news.key, assignment)
        assertEquals(mapOf(news.id to assignment), second.epgAssignments(playlist.key))
        assertEquals(emptyMap(), second.epgAssignments(other.key))
        assertEquals(emptyMap(), store("a", "2", "first").epgAssignments(playlist.key))
        second.assignEpg(news.key, null)
        assertEquals(emptyMap(), first.epgAssignments(playlist.key))
        first.assignEpg(news.key, assignment)
        first.assignEpg(ChannelKey(other.key, news.id), assignment.copy(guideId = null))
        first.removePlaylist(playlists, playlist)
        assertEquals(emptyMap(), second.epgAssignments(playlist.key))
        assertEquals(assignment.copy(guideId = null), second.epgAssignments(other.key)[news.id])
        assertFailsWith<LiveTvStorageFailure> { second.assignEpg(news.key, assignment) }
        assertEquals(emptyMap(), first.epgAssignments(playlist.key))
    }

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

    @Test fun migratesSeparateHistoriesOnceAndPurgesRemovedPlaylistsForAllProfiles() = runBlocking {
        val a = LivePlaylist(login)
        val b = LivePlaylist(login.copy(username = "other"))
        val items = listOf(a, b)
        val first = store("a", "1", "first")
        first.savePlaylists(emptyList(), items)
        for (playlist in items) {
            val key = AndroidServerRegistry.accountScopedKey("a", "1", "live_tv.v1.history.${playlist.key}.first")
            prefs.edit().putString(key, Json.encodeToString(listOf(1L to "News", 2L to "Movies"))).commit()
        }
        val keys = linkedSetOf(a.key, b.key)
        assertEquals(listOf(a.key, a.key, b.key, b.key), first.recentChannels(keys).map { it.playlist })
        val west = LiveChannel(1, "News", playlist = b.key)
        first.recordChannel(west)
        assertEquals(west, store("a", "1", "first").recentChannels(keys).first())
        store("a", "1", "second").removePlaylist(items, b)
        assertEquals(listOf(a.key, a.key), first.recentChannels(keys).map { it.playlist })
    }

    @Test fun globalHistoryUsesPlaylistAndStreamIdAndKeepsOnlyTwentyVisible() = runBlocking {
        val a = LivePlaylist(login)
        val b = LivePlaylist(login.copy(username = "other"))
        val store = store("a", "1", "first")
        val keys = linkedSetOf(a.key, b.key)
        val rows = (1L..12L).flatMap { id -> keys.map { LiveChannel(id, "Channel $id", playlist = it) } }
        for (row in rows) store.recordChannel(row)
        val reopened = store("a", "1", "first")
        assertEquals(rows.takeLast(20).reversed(), reopened.recentChannels(keys))
        reopened.recordChannel(rows[10])
        assertEquals(rows[10], reopened.recentChannels(keys).first())
        assertEquals(20, reopened.recentChannels(keys).distinctBy { it.key }.size)
        assertEquals(rows.takeLast(20).filter { it.playlist == b.key }.reversed(), reopened.recentChannels(setOf(b.key)))
        assertEquals(emptyList(), store("a", "1", "second").recentChannels(keys))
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
        assertEquals(10_001, b.catalog!!.size)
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

    @Test fun channelScheduleLimitKeepsArchivedListingsAndInvalidatesAFormerlyShortRowOnExpansion() = runBlocking {
        val first = store("a", "1", "first")
        val playlist = LivePlaylist(login)
        first.savePlaylists(emptyList(), listOf(playlist))
        first.saveUpdatePolicy(playlist, PlaylistUpdatePolicy(guideDays = 1))
        val now = clockSeconds() - 1
        val programs = listOf(
            GuideProgram(now - 3600, now, "Earlier", "", "recording", true),
            GuideProgram(now, now + 900, "Now", ""),
            GuideProgram(now + 86_400, now + 90_000, "Tomorrow", ""),
        )
        first.cacheSchedule(news.key, GuideSchedules.Entry(programs, now))
        val second = store("a", "1", "second")
        assertEquals(programs.take(2), second.cachedSchedule(news.key)?.programs)
        second.saveUpdatePolicy(playlist, PlaylistUpdatePolicy())
        assertTrue(checkNotNull(first.cachedSchedule(news.key)).partial)
    }

    @Test fun cachedSchedulePreservesIndividualProgramGenresAndUntaggedListings() = runBlocking {
        val first = store("a", "1", "first")
        first.savePlaylists(emptyList(), listOf(LivePlaylist(login)))
        val now = clockSeconds()
        val entry = GuideSchedules.Entry(listOf(
            GuideProgram(now - 600, now + 900, "Match", "", genre = GuideGenre.Sports),
            GuideProgram(now + 900, now + 1800, "Untyped", ""),
        ), now)
        first.cacheSchedule(news.key, entry)
        assertEquals(entry, store("a", "1", "second").cachedSchedule(news.key))
    }

    @Test fun startupTitlesStayWithinTheirPlaylistAndAreRemovedWithItsSchedules() = runBlocking {
        val first = store("a", "1", "first")
        val playlist = LivePlaylist(login)
        val other = LivePlaylist(login.copy(username = "other"))
        first.savePlaylists(emptyList(), listOf(playlist, other))
        val now = clockSeconds()
        val titles = GuideTitleSnapshot.Builder(now).apply {
            add("local", now - 60, now + 600, "Current bulletin")
        }.encode(mapOf(channel.id to "local"))
        first.cacheGuideTitles(source, titles)
        val reopened = store("a", "1", "second")
        val preview = checkNotNull(reopened.cachedGuideTitles(source))
        assertEquals("Current bulletin", preview.programs(channel.id, null, now).single().title)
        assertNull(reopened.cachedGuideTitles(other.key))
        assertNull(store("a", "2", "first").cachedGuideTitles(source))
        assertNull(store("b", "1", "first").cachedGuideTitles(source))
        first.clearSchedules(playlist)
        assertNull(reopened.cachedGuideTitles(source))
        first.cacheGuideTitles(source, titles)
        first.removePlaylist(listOf(playlist, other), playlist)
        first.cacheGuideTitles(source, titles)
        assertNull(reopened.cachedGuideTitles(source))
    }

    private val guideNow = Instant.parse("2026-12-13T08:00:00Z").epochSecond
    private val guideIds = mapOf(20L to "east", 21L to "west", 22L to "east")

    private suspend fun LiveTvStore.persistGuide(playlist: LivePlaylist, title: String): Boolean {
        val directory = ApplicationProvider.getApplicationContext<Context>().cacheDir
        // Interleave rows. The last program lies beyond the lightweight snapshot's one-day horizon.
        val xml = """
            <tv>
              <programme channel="west" start="20261213070000" stop="20261213080000">
                <title>Earlier</title><category>Music</category>
              </programme>
              <programme channel="east" start="20261213080000" stop="20261213090000">
                <title>$title</title><desc>Final round</desc><category>Sports</category>
              </programme>
              <programme channel="west" start="20261213080000" stop="20261213100000">
                <title>West bulletin</title><category>News</category>
              </programme>
              <programme channel="east" start="20261214120000" stop="20261214130000">
                <title>East bulletin</title><desc>Harbor report</desc><category>News</category>
              </programme>
            </tv>
        """.trimIndent()
        return XmlGuideIndex(directory, guideIds, historyDays = 1).use { index ->
            index.build(xml.byteInputStream(), guideNow)
            saveGuide(playlist, index)
        }
    }

    private suspend fun LiveTvStore.savedGuideTitle(playlist: LivePlaylist) =
        openGuide(playlist, guideNow)?.use { it.programs(channel.id).first().title }

    @Test fun fullGuideReopensAcrossProfilesWithSearchMappingsDescriptionsAndGenres() = runBlocking {
        val first = store("a", "1", "first")
        val playlist = LivePlaylist(login)
        first.savePlaylists(emptyList(), listOf(playlist))
        assertTrue(first.persistGuide(playlist, "Tennis"))

        val second = store("a", "1", "second")
        checkNotNull(second.openGuide(playlist, guideNow)).use { index ->
            assertEquals(guideIds, index.ids)
            val matches = mutableListOf<Triple<String, Long, String>>()
            index.searchTitles(LiveSearchQuery("bulletin")) { id, start, _, title ->
                matches.add(Triple(id, start, title))
            }
            val later = guideNow + 28 * 3600
            assertEquals(listOf(
                Triple("west", guideNow, "West bulletin"),
                Triple("east", later, "East bulletin"),
            ), matches)
            val east = listOf(
                GuideProgram(guideNow, guideNow + 3600, "Tennis", "Final round", genre = GuideGenre.Sports),
                GuideProgram(later, later + 3600, "East bulletin", "Harbor report", genre = GuideGenre.News),
            )
            assertEquals(east, index.programs(channel.id))
            assertEquals(east, index.programs(22L))
            assertEquals("West bulletin", index.programs(channel.id, "west").single().title)
            assertTrue(index.hasHistory("west"))
            assertEquals(GuideGenre.Music, index.row(21L).pastGenres[guideNow - 3600])
        }

        // On the next visit the game has ended. Only the provider can supply its replay and timing.
        checkNotNull(second.openGuide(playlist, guideNow + 3600)).use { index ->
            val row = index.row(channel.id)
            assertEquals("East bulletin", row.programs.single().title)
            assertEquals(GuideGenre.Sports, row.pastGenres[guideNow])
            val archive = GuideProgram(guideNow, guideNow + 3599, "Replay", "Final set", "local-time", true)
            assertEquals(archive.copy(genre = GuideGenre.Sports), row.mergeSchedule(listOf(archive), startup = false).first())
        }
    }

    @Test fun corruptTruncatedAndUnsupportedGuidesCanBeReplaced() = runBlocking {
        val store = store("a", "1", "first")
        val playlist = LivePlaylist(login)
        store.savePlaylists(emptyList(), listOf(playlist))
        assertTrue(store.persistGuide(playlist, "Original"))
        val files = LiveTvLineupFiles(ApplicationProvider.getApplicationContext<Context>().filesDir, "a", "1")
        val path = checkNotNull(files.withGuideFile(playlist.key, "xtream") { it })
        val bytes = path.readBytes()
        val corrupt = bytes.copyOf().apply { this[0] = (this[0].toInt() xor 1).toByte() }
        val truncated = bytes.copyOf(bytes.size / 2)
        // Give the unsupported version a valid checksum so only the version check can reject it.
        val unsupported = bytes.copyOf().apply {
            val checksumOffset = size - Long.SIZE_BYTES
            val footer = ByteBuffer.wrap(this)
            footer.putInt(checksumOffset - 3 * Int.SIZE_BYTES, 0x4550477f)
            val crc = CRC32()
            crc.update(this, 0, checksumOffset)
            footer.putLong(checksumOffset, crc.value)
        }
        for (damaged in listOf(corrupt, truncated, unsupported)) {
            path.writeBytes(damaged)
            assertNull(store.openGuide(playlist, guideNow))
            assertTrue(store.persistGuide(playlist, "Replacement"))
            assertEquals("Replacement", store.savedGuideTitle(playlist))
        }
    }

    @Test fun incompleteAndEmptyXmlCannotReplaceUsableGuide() = runBlocking {
        val store = store("a", "1", "first")
        val playlist = LivePlaylist(login)
        store.savePlaylists(emptyList(), listOf(playlist))
        assertTrue(store.persistGuide(playlist, "Original"))
        val directory = ApplicationProvider.getApplicationContext<Context>().cacheDir
        val partial = """
            <tv><programme channel="east" start="20261213080000" stop="20261213090000">
              <title>Partial</title></programme>
        """.trimIndent()
        for (xml in listOf(partial, "<tv/>")) {
            XmlGuideIndex(directory, guideIds, historyDays = 1).use { index ->
                assertFailsWith<Exception> { index.build(xml.byteInputStream(), guideNow) }
                assertFalse(store.saveGuide(playlist, index))
            }
            assertEquals("Original", store.savedGuideTitle(playlist))
        }
    }

    @Test fun fullGuideReplacementAndRemovalAffectOnlyTheOwningPlaylist() = runBlocking {
        val first = store("a", "1", "first")
        val second = store("a", "1", "second")
        val otherAccount = store("a", "2", "first")
        val otherServer = store("b", "1", "first")
        val playlist = LivePlaylist(login)
        val other = LivePlaylist(login.copy(username = "other"))
        val both = listOf(playlist, other)
        first.savePlaylists(emptyList(), both)
        otherAccount.savePlaylists(emptyList(), listOf(playlist))
        otherServer.savePlaylists(emptyList(), listOf(playlist))
        assertTrue(first.persistGuide(playlist, "Original"))
        assertNull(second.savedGuideTitle(other))
        assertNull(otherAccount.savedGuideTitle(playlist))
        assertNull(otherServer.savedGuideTitle(playlist))
        assertTrue(second.persistGuide(other, "Other playlist"))
        assertTrue(otherAccount.persistGuide(playlist, "Other account"))
        checkNotNull(second.openGuide(playlist, guideNow)).use { reader ->
            assertTrue(first.persistGuide(playlist, "Updated"))
            assertEquals("Original", reader.programs(channel.id).first().title)
            assertEquals("Updated", second.savedGuideTitle(playlist))
        }
        first.removePlaylist(both, playlist)
        assertFalse(second.persistGuide(playlist, "Late completion"))
        first.savePlaylists(listOf(other), both)
        assertNull(second.savedGuideTitle(playlist))
        assertEquals("Other playlist", first.savedGuideTitle(other))
        assertEquals("Other account", otherAccount.savedGuideTitle(playlist))
    }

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
        val row = GuideSchedules.Entry(listOf(GuideProgram(now - 200, now + 500, "News", "Details")), now)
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

    @Test fun allChannelsUsesProviderOrderAndKeepsUnlistedStreams() = runBlocking {
        val rows = """[
            {"stream_id":"20","name":"Sports","epg_channel_id":"sports"},
            {"stream_id":2,"name":"News","stream_icon":"news.png"},
            {"stream_id":20,"name":"Duplicate"},
            {"stream_id":0,"name":"Invalid"}
        ]"""
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(rows.toResponseBody()).build()
        }.build()
        val lineup = XtreamProvider(login.address, login.username, login.password, http).guideLineup()
        assertEquals(listOf(LiveChannel(20, "Sports"), LiveChannel(2, "News")), lineup.channels)
        assertEquals("sports", lineup.guideIds[20])
        assertEquals("https://provider.example/news.png", lineup.logos[2]?.url)
        val first = store("a", "1", "default")
        first.cacheAllChannels(login, lineup.channels)
        assertEquals(lineup.channels, store("a", "1", "second").cachedChannels(login))
        assertNull(store("a", "2", "default").cachedChannels(login))
        assertNull(first.cachedChannels(login, LiveGroup("all", "Provider group")))
    }

    @Test fun accountSharesLoginAndIsolatesEachProfilesChannels() = runBlocking {
        val first = store("a", "1", "default")
        first.savePlaylists(emptyList(), listOf(LivePlaylist(login)))
        first.dismissGuideHelp()
        first.toggle(news)
        val second = store("a", "1", "second")
        assertEquals(false, second.guideHelpDismissed())
        assertEquals(true, store("a", "1", "default").guideHelpDismissed())
        assertEquals(login.password, second.playlists().firstOrNull()?.login?.password)
        assertEquals(emptyMap(), second.favorites(sources))
        second.toggle(LiveChannel(30L, "Sports", playlist = source))

        assertEquals(mapOf(news.key to "News"), store("a", "1", "default").favorites(sources))
        assertEquals(mapOf(ChannelKey(source, 30) to "Sports"), second.favorites(sources))
        for (other in listOf(store("a", "2", "default"), store("b", "1", "default"))) {
            assertNull(other.playlists().firstOrNull()?.login)
            assertEquals(emptyMap(), other.favorites(sources))
        }
        first.toggle(news)
        assertEquals(emptyMap(), first.favorites(sources))
        assertEquals(mapOf(ChannelKey(source, 30) to "Sports"), second.favorites(sources))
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

    @Test fun updatingAPasswordKeepsFavoritesAndDifferentLineupsDoNotReuseStreamIds() = runBlocking {
        val store = store("a", "1", "default")
        store.toggle(news)
        val updated = ProviderLogin("https://provider.example/player_api.php", "member", "updated")
        store.savePlaylists(emptyList(), listOf(LivePlaylist(updated)))
        assertEquals(updated.password, store.playlists().firstOrNull()?.login?.password)
        assertEquals(mapOf(news.key to "News"), store.favorites(setOf(updated.lineupKey())))
        assertEquals(emptyMap(), store.favorites(setOf(ProviderLogin(login.address, "other", "test").lineupKey())))
        assertEquals(emptyMap(), store.favorites(setOf(ProviderLogin("https://other.example", "member", "test").lineupKey())))
    }

    @Test fun lineupIsSharedByProfilesAndScopedToTheAccountAndProvider() = runBlocking {
        val first = store("a", "1", "first")
        val second = store("a", "1", "second")
        val group = LiveGroup("20", "Local")
        first.savePlaylists(emptyList(), listOf(LivePlaylist(login)))
        first.cacheGroups(login, listOf(group))
        first.cacheChannels(login, group, listOf(channel))
        assertEquals(listOf(group), second.cachedGroups(login))
        assertEquals(listOf(channel), second.cachedChannels(login, group))
        assertNull(store("a", "2", "first").cachedGroups(login))
        assertNull(store("b", "1", "first").cachedGroups(login))
        assertNull(first.cachedChannels(ProviderLogin(login.address, "other", "pw"), group))
        first.cacheGroups(login, emptyList())
        first.cacheChannels(login, group, emptyList())
        assertEquals(emptyList(), second.cachedGroups(login))
        assertEquals(emptyList(), second.cachedChannels(login, group))
    }

    @Test fun favoritesReuseGroupLogosAcrossProfilesAndDropReplacedArtwork() = runBlocking {
        val first = store("a", "1", "first")
        val second = store("a", "1", "second")
        val group = LiveGroup("g", "Locals")
        first.savePlaylists(emptyList(), listOf(LivePlaylist(login)))
        val icon = ChannelLogo("https://images.example/news.png")
        val news = channel.copy(logo = icon)
        val signed = LiveChannel(31, "Sports", ChannelLogo("https://images.example/sport?token=private", false))
        first.cacheChannels(login, group, listOf(news, signed))
        assertEquals(mapOf(channel.id to icon), second.cachedLogos(login))
        assertEquals(emptyMap(), store("a", "2", "second").cachedLogos(login))
        second.cacheLogos(login, mapOf(news.id to icon, signed.id to signed.logo!!))
        assertEquals(mapOf(channel.id to icon), first.cachedLogos(login))
        first.cacheChannels(login, group, listOf(channel))
        assertEquals(emptyMap(), second.cachedLogos(login))
    }

    @Test fun historyKeepsTwentyUniqueChannelsPerProfileAndLineup() = runBlocking {
        val first = store("a", "1", "first")
        for (id in 1L..22L) first.recordChannel(LiveChannel(id, "Channel $id", playlist = source))
        first.recordChannel(news.copy(logo = ChannelLogo("https://images.example/private", false)))
        val reopened = store("a", "1", "first")
        val saved = reopened.recentChannels(setOf(ProviderLogin(login.address, login.username, "changed").lineupKey()))
        assertEquals(news, saved.first())
        assertEquals(listOf(20L) + (22L downTo 3L).filterNot { it == 20L }, saved.map { it.id })
        assertEquals(emptyList(), store("a", "1", "second").recentChannels(sources))
        assertEquals(emptyList(), store("a", "2", "first").recentChannels(sources))
        assertEquals(emptyList(), reopened.recentChannels(setOf(ProviderLogin(login.address, "other", "test").lineupKey())))
        assertEquals(emptyMap(), reopened.favorites(sources))
    }

    @Test fun signingOutOneSavedAccountPreservesTheOtherOnTheSameServer() = runBlocking {
        val registry = AndroidServerRegistry(prefs, transitions)
        val tokens = EncryptedTokenManagerImpl(prefs, registry, transitions)
        val server = registry.addOrUpdate("https://silo.example")
        suspend fun signIn(user: String) = tokens.replaceAccountSession(
            serverId = server, accessToken = "access-$user", refreshToken = "refresh-$user", expiresIn = 3600,
            profileId = "default", account = AccountSignIn(serverUserId = user, username = user),
        )
        fun open(account: String) = store(server, account, "default")
        val purger = org.siloserver.silo.common.store.ServerScopedJsonStatePurger(
            ApplicationProvider.getApplicationContext<Context>().filesDir,
        )
        val firstId = signIn("first")
        val first = open(firstId)
        val playlist = LivePlaylist(login, "First")
        first.savePlaylists(emptyList(), listOf(playlist))
        first.toggle(news)
        first.recordChannel(news)
        first.cacheAllChannels(login, listOf(channel))
        assertTrue(first.persistGuide(playlist, "First guide"))

        // Deliberately reuse the profile ID, provider login and channel ID.
        val secondId = signIn("second")
        val second = open(secondId)
        assertFailsWith<CancellationException> { first.recordChannel(news) }
        assertFailsWith<CancellationException> { first.persistGuide(playlist, "Late update") }
        assertEquals(emptyList(), second.playlists())
        assertNull(second.cachedChannels(login))
        val otherPlaylist = LivePlaylist(login, "Second")
        second.savePlaylists(emptyList(), listOf(otherPlaylist))
        assertNull(second.savedGuideTitle(otherPlaylist))
        assertTrue(second.persistGuide(otherPlaylist, "Second guide"))
        assertEquals(emptyMap(), second.favorites(sources))
        assertEquals(emptyList(), second.recentChannels(sources))
        second.cacheAllChannels(login, listOf(channel.copy(name = "Other")))

        registry.switchToAccount(server, firstId)
        assertEquals(listOf(playlist), open(firstId).playlists())
        registry.switchToAccount(server, secondId)
        tokens.signOutCurrentServer()
        purger.deleteAccountsExcept(registry.accounts.value.map { it.localAccountId }.toSet())
        assertEquals(listOf(firstId), registry.accounts.value.map { it.localAccountId })
        assertEquals(emptyList(), open(secondId).playlists())
        assertNull(open(secondId).cachedChannels(login))
        assertNull(open(secondId).savedGuideTitle(otherPlaylist))

        registry.switchToAccount(server, firstId)
        val retained = open(firstId)
        assertEquals(listOf(playlist), retained.playlists())
        assertEquals(mapOf(news.key to news.name), retained.favorites(sources))
        assertEquals(listOf(news), retained.recentChannels(sources))
        assertEquals(listOf(channel), retained.cachedChannels(login))
        assertEquals("First guide", retained.savedGuideTitle(playlist))

        registry.remove(server)
        purger.deleteAccountsExcept(registry.accounts.value.map { it.localAccountId }.toSet())
        assertFailsWith<CancellationException> { retained.toggle(news) }
        assertEquals(emptyList(), open(firstId).playlists())
        assertNull(open(firstId).cachedChannels(login))
        assertNull(open(firstId).savedGuideTitle(playlist))
    }

    @Test fun signingOutRemovesAllProfileDataAndRejectsLateWrites() = runBlocking {
        val registry = AndroidServerRegistry(prefs, transitions)
        val tokens = EncryptedTokenManagerImpl(prefs, registry, transitions)
        val server = registry.addOrUpdate("https://silo.example")
        tokens.replaceAccountSession(serverId = server, accessToken = "test", refreshToken = "refresh", expiresIn = 3600)
        val account = requireNotNull(registry.activeAccountId.value)
        val first = store(server, account, "first")
        first.savePlaylists(emptyList(), listOf(LivePlaylist(login)))
        first.recordChannel(news)
        first.toggle(news)
        store(server, account, "second").toggle(news)
        val group = LiveGroup("20", "Local")
        first.cacheGroups(login, listOf(group))
        first.cacheChannels(login, group, listOf(channel))
        tokens.signOutCurrentServer()
        org.siloserver.silo.common.store.ServerScopedJsonStatePurger(
            ApplicationProvider.getApplicationContext<Context>().filesDir,
        ).deleteAccountsExcept(registry.accounts.value.map { it.localAccountId }.toSet())
        assertNull(store(server, account, "first").cachedGroups(login))
        assertNull(store(server, account, "first").cachedChannels(login, group))
        assertFailsWith<CancellationException> { first.cacheGroups(login, listOf(group)) }
        assertFailsWith<CancellationException> { first.savePlaylists(emptyList(), listOf(LivePlaylist(login))) }
        assertFailsWith<CancellationException> { first.toggle(news) }
        assertFailsWith<CancellationException> { first.recordChannel(news) }
        assertEquals(emptyList(), store(server, account, "first").recentChannels(sources))
        assertNull(store(server, account, "first").playlists().firstOrNull()?.login)
        for (profile in listOf("first", "second")) {
            assertEquals(emptyMap(), store(server, account, profile).favorites(sources))
        }
    }
}
