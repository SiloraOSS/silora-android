package org.siloserver.silo.common.livetv

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import java.nio.ByteBuffer
import java.time.Instant
import java.util.zip.CRC32
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.siloserver.silo.common.store.LiveTvLineupFiles
import org.siloserver.silo.model.server.AccountEntry
import org.siloserver.silo.network.AccountSignIn
import org.siloserver.silo.network.AndroidServerRegistry
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier
import org.siloserver.silo.network.EncryptedTokenManagerImpl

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

    private fun store(
        server: String, account: String, profile: String,
        legacyLiveHls: Boolean = false, legacyGenreColors: Boolean = false,
    ) = LiveTvStore(prefs, ApplicationProvider.getApplicationContext<Context>().filesDir, server, account, profile,
        transitions, transitions.generation.value, legacyLiveHls, legacyGenreColors)

    @Test fun openingTheStoreRequiresTheCurrentAccountAndPersistentProfile() = runBlocking {
        val registry = AndroidServerRegistry(prefs, transitions)
        val tokens = EncryptedTokenManagerImpl(prefs, registry, transitions)
        val server = registry.addOrUpdate("https://silo.example")
        tokens.replaceAccountSession(serverId = server, accessToken = "access", refreshToken = "refresh",
            expiresIn = 3600, profileId = "first", account = AccountSignIn(serverUserId = "member", username = "viewer"))
        val account = checkNotNull(registry.activeAccount.value)
        val generation = transitions.generation.value
        val files = ApplicationProvider.getApplicationContext<Context>().filesDir
        suspend fun open(active: AccountEntry?) =
            LiveTvStore.open(prefs, files, active, tokens, transitions, generation)
        assertNull(open(null))
        assertNull(open(account.copy(needsSignIn = true)))
        assertNull(open(account.copy(serverId = "other")))
        assertNull(open(account.copy(localAccountId = "other")))
        val first = checkNotNull(open(account))
        first.savePlaylists(emptyList(), listOf(LivePlaylist(login)))
        first.toggle(news)
        assertEquals(mapOf(news.key to news.name), checkNotNull(open(account)).favorites(sources))
        tokens.setProfileId(null)
        assertNull(open(account))
        tokens.signOutCurrentServer()
        assertFailsWith<CancellationException> { open(account) }
        assertFailsWith<CancellationException> { first.accountPlaylists() }
        assertFailsWith<CancellationException> { first.recordChannel(news) }
        assertFailsWith<CancellationException> { first.clearRecentChannels(setOf(news.key)) }
        Unit
    }

    @Test fun backgroundPlaylistReadLeavesLegacyLoginAndBothProfilesFirstGuideVisitsIntact() = runBlocking {
        val legacy = AndroidServerRegistry.accountScopedKey("a", "1", "live_tv.v1.login")
        prefs.edit().putString(legacy, Json.encodeToString(listOf(login.address, login.username, login.password))).commit()
        val owner = store("a", "1", "first", legacyLiveHls = true, legacyGenreColors = true)
        val viewer = store("a", "1", "second", legacyLiveHls = true, legacyGenreColors = true)
        val second = news.copy(id = 42L, name = "Weather")
        owner.saveChannelOrder(source, "all", listOf(news))
        viewer.saveChannelOrder(source, "all", listOf(second, news))
        viewer.saveChannelOrder(source, "favorites", listOf(second))
        val expected = listOf(LivePlaylist(login, transport = LiveTransport.Hls, genreColors = true))

        val legacySettings = prefs.all
        assertEquals(expected, viewer.accountPlaylists())
        assertEquals(emptyList(), store("a", "2", "second").accountPlaylists())
        assertEquals(emptyList(), store("b", "1", "second").accountPlaylists())
        assertEquals(legacySettings, prefs.all)
        assertTrue(prefs.contains(legacy))

        assertEquals(expected, owner.playlists())
        assertFalse(prefs.contains(legacy))
        assertEquals(listOf(news.key), owner.channelOrder(null, "all"))
        val migratedSettings = prefs.all
        assertEquals(expected, viewer.accountPlaylists())
        assertEquals(migratedSettings, prefs.all)
        assertTrue(viewer.channelOrder(null, "all").isEmpty())
        assertTrue(viewer.channelOrder(null, "favorites").isEmpty())
        assertEquals(expected, viewer.playlists())
        assertEquals(listOf(second.key, news.key), viewer.channelOrder(null, "all"))
        assertEquals(listOf(second.key), viewer.channelOrder(null, "favorites"))
        assertEquals(listOf(news.key), owner.channelOrder(null, "all"))
    }

    @Test fun migratesExistingLoginOnceWithoutChangingLineupOrProfileKeys() = runBlocking {
        val legacy = AndroidServerRegistry.accountScopedKey("a", "1", "live_tv.v1.login")
        val fields = listOf(login.address, login.username, login.password)
        prefs.edit().putString(legacy, Json.encodeToString(fields)).commit()
        val first = store("a", "1", "first", legacyGenreColors = true)
        val second = store("a", "1", "second", legacyGenreColors = true)
        assertTrue(first.hasGenreColors())
        assertTrue(prefs.contains(legacy))
        first.toggle(news)
        first.cacheAllChannels(login, listOf(channel))
        second.recordChannel(news)
        second.saveChannelOrder(source, "all", listOf(news))

        val migrated = first.playlists()
        assertEquals(listOf(LivePlaylist(login, "provider.example", genreColors = true)), migrated)
        assertEquals(false, prefs.contains(legacy))
        assertEquals(migrated, second.playlists())
        assertEquals(migrated, store("a", "1", "first").playlists())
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
        val changed = PlaylistUpdatePolicy(48, 0, channelsOnStart = false, guideOnStart = true, guideDays = 3, pastDays = 7)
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

    @Test fun onlyOldPlaylistsInheritDeviceTransportAndGenreColors() = runBlocking {
        val key = AndroidServerRegistry.accountScopedKey("a", "1", "live_tv.v1.playlists")
        val row = mapOf("address" to login.address, "username" to login.username, "password" to login.password,
            "name" to "First", "enabled" to "true")
        val disabled = row + mapOf("username" to "second", "enabled" to "false")
        prefs.edit().putString(key, Json.encodeToString(listOf(row, disabled))).commit()
        val defaultStore = store("a", "1", "first")
        assertTrue(defaultStore.playlists().all { it.transport == LiveTransport.MpegTs && !it.genreColors })
        val first = store("a", "1", "first", legacyLiveHls = true, legacyGenreColors = true)
        val saved = first.playlists()
        assertEquals(listOf(LiveTransport.Hls, LiveTransport.Hls), saved.map { it.transport })
        assertTrue(saved.all { it.genreColors })
        val added = LivePlaylist.fromForm(login.copy(username = "third"), "", null)
        assertEquals(LiveTransport.MpegTs, added.transport)
        assertFalse(added.genreColors)
        val changed = listOf(
            saved[0].copy(transport = LiveTransport.MpegTs), saved[1].copy(enabled = true, genreColors = false), added,
        )
        first.savePlaylists(saved, changed)
        assertEquals(changed, store("a", "1", "second", legacyLiveHls = true, legacyGenreColors = true).playlists())
        assertEquals(changed, store("a", "1", "second").playlists())
        assertTrue(store("a", "2", "first", legacyLiveHls = true).playlists().isEmpty())
        prefs.edit().putString(key, Json.encodeToString(listOf(row + ("transport" to "unknown")))).commit()
        assertEquals(LiveTransport.MpegTs, first.playlists().single().transport)
    }

    @Test fun phoneGenreOptInSeedsExistingPlaylistsOncePerAccountIncludingPlaceholderValues() = runBlocking {
        val first = store("a", "1", "first")
        val other = store("a", "2", "first")
        val saved = listOf(LivePlaylist(login), LivePlaylist(login.copy(username = "second"), enabled = false))
        // The previous phone writer saved explicit false values even when the global switch was on.
        first.savePlaylists(emptyList(), saved)
        other.savePlaylists(emptyList(), saved)
        first.migratePhoneGenreColors()
        val inherited = saved.map { it.copy(genreColors = true) }
        assertEquals(inherited, first.playlists())
        assertEquals(saved, other.playlists())

        val updated = listOf(saved.first(), inherited.last(), LivePlaylist(login.copy(username = "new")))
        first.savePlaylists(inherited, updated)
        val nextProfile = store("a", "1", "second")
        nextProfile.migratePhoneGenreColors()
        assertEquals(updated, nextProfile.playlists())
        other.migratePhoneGenreColors()
        assertEquals(inherited, other.playlists())
    }

    @Test fun phoneGenreOptInDoesNotApplyToFirstPlaylistAddedAfterUpgrade() = runBlocking {
        val first = store("a", "1", "first")
        first.migratePhoneGenreColors()
        first.savePlaylists(emptyList(), listOf(LivePlaylist(login)))
        first.migratePhoneGenreColors()
        assertFalse(first.playlists().single().genreColors)
    }

    @Test fun aListeningOwnerTracksCredentialsAndEnablementAcrossStoreInstances() = runBlocking {
        val first = store("a", "1", "first")
        val editor = store("a", "1", "first")
        val playlist = LivePlaylist(login)
        val renamed = playlist.copy(name = "New label")
        first.savePlaylists(emptyList(), listOf(playlist))
        val owner = launch(start = CoroutineStart.UNDISPATCHED) { first.awaitPlaylistRemoval(playlist) }
        editor.savePlaylists(listOf(playlist), listOf(renamed))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(owner.isActive)
        editor.savePlaylists(listOf(renamed), listOf(renamed.copy(enabled = false)))
        shadowOf(Looper.getMainLooper()).idle()
        withTimeout(5_000L) { owner.join() }
        // Registering after the removal must also finish, without another edit.
        withTimeout(5_000L) { first.awaitPlaylistRemoval(playlist) }
    }

    @Test fun onlyEnabledPlaylistsOnTheCurrentAccountExposeGenreControls() = runBlocking {
        val first = store("a", "1", "first", legacyGenreColors = true)
        assertFalse(first.hasGenreColors())
        val plain = LivePlaylist(login)
        val colored = LivePlaylist(login.copy(username = "other"), genreColors = true)
        val disabled = listOf(plain, colored.copy(enabled = false))
        val enabled = listOf(plain, colored)
        first.savePlaylists(emptyList(), disabled)
        assertFalse(first.hasGenreColors())
        first.savePlaylists(disabled, enabled)
        assertTrue(store("a", "1", "second").hasGenreColors())
        assertFalse(store("a", "2", "first").hasGenreColors())
        val cleared = listOf(plain, colored.copy(genreColors = false))
        first.savePlaylists(enabled, cleared)
        assertFalse(first.hasGenreColors())
        assertTrue(first.isCurrent(colored))
        first.savePlaylists(cleared, enabled)
        first.removePlaylist(enabled, colored)
        assertFalse(first.hasGenreColors())
    }

    @Test fun nameRulesArePerPlaylistAndNeverOverwriteRawChannelsOrProfileData() = runBlocking {
        val profile = store("a", "1", "first")
        val rules = ChannelNames(";US ;US East ;CA ;;", " HD; UHD;")
        val playlist = LivePlaylist(login, channelNames = rules)
        val other = LivePlaylist(login.copy(username = "other"))
        val items = listOf(playlist, other)
        profile.savePlaylists(emptyList(), items)
        assertEquals(items, store("a", "1", "second").playlists())
        assertEquals(rules, LivePlaylist.fromForm(login.copy(password = "new"), "Updated", playlist).channelNames)
        assertEquals(ChannelNames(), LivePlaylist.fromForm(other.login, "New", playlist).channelNames)
        val raw = LiveChannel(42, "US East News HD")
        val channel = playlist.channel(raw)
        assertEquals("News", channel.name)
        assertEquals(raw.name, other.channel(raw).name)
        assertEquals("USA Network", rules.display("USA Network"))
        assertEquals("Local US News HD West", rules.display("Local US News HD West"))
        assertEquals("US ", rules.display("US "))
        assertEquals("US News", rules.display("US US News"))
        assertEquals("us News", rules.display("us News"))
        profile.toggle(channel)
        profile.recordChannel(channel)
        profile.saveChannelOrder(playlist.key, "all", listOf(channel))
        val assignment = EpgAssignment(12, "news", "News")
        profile.assignEpg(channel.key, assignment)
        val cleared = playlist.copy(channelNames = ChannelNames())
        profile.savePlaylists(items, listOf(cleared, other))
        assertEquals(raw.name, cleared.channel(channel).name)
        assertEquals(raw.name, profile.favorites(setOf(playlist.key))[channel.key])
        assertEquals(raw.name, profile.recentChannels(setOf(playlist.key)).single().name)
        assertEquals(listOf(channel.key), profile.channelOrder(playlist.key, "all"))
        assertEquals(assignment, profile.epgAssignments(playlist.key)[channel.id])
    }

    @Test fun subscriptionDetailsAreLocalToTheAccountAndCannotOutliveTheLogin() = runBlocking {
        val owner = store("a", "1", "first")
        val other = store("a", "2", "first")
        val first = LivePlaylist(login)
        val second = LivePlaylist(login.copy(username = "second"))
        val saved = listOf(first, second)
        owner.savePlaylists(emptyList(), saved)
        other.savePlaylists(emptyList(), saved)
        val details = XtreamSubscription(SubscriptionStatus.ACTIVE, 1_800_000_000L, 3)
        owner.cacheSubscription(first, details)
        assertEquals(details, store("a", "1", "second").cachedSubscription(first))
        assertNull(owner.cachedSubscription(second))
        assertNull(other.cachedSubscription(first))
        val renamed = first.copy(name = "Renamed")
        owner.savePlaylists(saved, listOf(renamed, second))
        assertEquals(details, owner.cachedSubscription(renamed))

        val rotated = renamed.copy(login = login.copy(password = "replacement"))
        owner.savePlaylists(listOf(renamed, second), listOf(rotated, second))
        owner.cacheSubscription(first, details) // a late response for the old password
        assertNull(owner.cachedSubscription(rotated))
        owner.cacheSubscription(rotated, details)
        val remaining = owner.removePlaylist(listOf(rotated, second), rotated)
        owner.savePlaylists(remaining, saved)
        assertNull(owner.cachedSubscription(first))
    }

    @Test fun subscriptionChoicesFollowTheSameLineupAcrossEdits() = runBlocking {
        val first = store("a", "1", "first")
        val second = store("a", "1", "second")
        val original = LivePlaylist(login, enabled = false, verifiedConnections = 3,
            transport = LiveTransport.Hls, genreColors = true)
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
        assertFalse(replaced.genreColors)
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

    @Test fun browsePositionsSurviveEditsButNotLineupRemovalOrLateSaves() = runBlocking {
        val first = store("a", "1", "one")
        val second = store("a", "1", "two")
        val a = LivePlaylist(login)
        val b = LivePlaylist(login.copy(username = "other"))
        val both = listOf(a, b)
        first.savePlaylists(emptyList(), both)
        val row = GuideBrowsePosition("${a.key}:group-7", 8, 31, 42, 12)
        val saved = GuideBrowseState().at(row).copy(selected = a.key).at(row.copy(channelIndex = 6))
        first.saveBrowseState(saved)
        assertEquals(saved, store("a", "1", "one").browseState())
        assertEquals(GuideBrowseState(), second.browseState())
        assertEquals(GuideBrowseState(), store("a", "2", "one").browseState())
        second.saveBrowseState(GuideBrowseState(b.key).at(row.copy(group = "favorites")))
        val changed = listOf(b, a.copy(login = login.copy(password = "updated")))
        first.savePlaylists(both, changed)
        assertEquals(saved, first.browseState())
        second.removePlaylist(changed, changed.last())
        assertNull(first.browseState().selected)
        assertEquals(GuideBrowsePosition(), first.browseState().position)
        first.saveBrowseState(saved)
        assertNull(first.browseState().positions[a.key])
        assertEquals("favorites", second.browseState().position.group)
        assertEquals(42, second.browseState().position.channelIndex)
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

    @Test fun clearingRecentChannelsPreservesUnlistedRowsInOrderAndOtherProfiles() = runBlocking {
        val first = store("a", "1", "first")
        val second = store("a", "1", "second")
        val hidden = news.copy(playlist = login.copy(username = "other").lineupKey())
        val sports = LiveChannel(30, "Sports", playlist = source)
        val current = LiveChannel(40, "Movies", playlist = source)
        for (row in listOf(news, hidden, sports, current)) first.recordChannel(row)
        first.toggle(news)
        second.recordChannel(news)
        first.clearRecentChannels(setOf(news.key, sports.key))

        val reopened = store("a", "1", "first")
        val all = sources + hidden.playlist
        assertEquals(listOf(current, hidden), reopened.recentChannels(all))
        assertEquals(mapOf(news.key to news.name), reopened.favorites(sources))
        assertEquals(listOf(news), second.recentChannels(sources))
        reopened.clearRecentChannels(emptySet())
        assertEquals(listOf(current, hidden), reopened.recentChannels(all))
    }

    @Test fun clearingRecentChannelsMigratesLegacyHistoryAndPersistsAnEmptyList() = runBlocking {
        val first = store("a", "1", "first")
        first.savePlaylists(emptyList(), listOf(LivePlaylist(login)))
        val key = AndroidServerRegistry.accountScopedKey("a", "1", "live_tv.v1.history.$source.first")
        prefs.edit().putString(key, Json.encodeToString(listOf(news.id to news.name))).commit()
        first.clearRecentChannels(setOf(news.key))
        assertFalse(prefs.contains(key))
        val reopened = store("a", "1", "first")
        assertEquals(emptyList(), reopened.recentChannels(sources))
        reopened.recordChannel(news)
        assertEquals(listOf(news), reopened.recentChannels(sources))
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
        first.cacheSchedule(news.key, ScheduleEntry(programs, now))
        val second = store("a", "1", "second")
        assertEquals(programs.take(2), second.cachedSchedule(news.key)?.programs)
        second.saveUpdatePolicy(playlist, PlaylistUpdatePolicy())
        assertTrue(checkNotNull(first.cachedSchedule(news.key)).partial)
    }

    @Test fun oversizedRowsKeepTheLeftEdgeAndCurrentPageWithinTheExistingPreviewBudget() = runBlocking {
        val first = store("a", "1", "first")
        first.savePlaylists(emptyList(), listOf(LivePlaylist(login)))
        val now = clockSeconds() - 1
        val description = "x".repeat(3_000)
        val programs = (-6..60).map { i ->
            val start = now - 60 + i * 1800L
            GuideProgram(start, start + 1800, "Title $i", description, "archive", true, GuideGenre.News)
        }
        first.cacheSchedule(news.key, ScheduleEntry(programs, now))
        val saved = checkNotNull(store("a", "1", "second").cachedSchedule(news.key))
        assertTrue(saved.partial)
        assertEquals(48, saved.programs.size + saved.elapsedTitles.size)
        assertEquals(listOf("Title -4", "Title -3", "Title -2", "Title -1"), saved.elapsedTitles.map { it.title })
        assertTrue(saved.elapsedTitles.all { it.description.isEmpty() && it.archiveStart == null && !it.hasArchive })
        assertEquals("Title 0", saved.programs.first().title)
        assertEquals("Title 43", saved.programs.last().title)
        assertEquals(GuideGenre.News, saved.elapsedTitles.last().genre)
        val fresh = ScheduleEntry(programs.drop(6), now + 60).keepElapsed(saved)
        assertEquals(saved.elapsedTitles, fresh.elapsedTitles)
        assertEquals(programs.drop(6), fresh.programs)
        // A second refresh starts at the next program. Keep the title that
        // just ended, drop the oldest one and strip the previous replay grant.
        val rollover = ScheduleEntry(programs.drop(7), programs[6].end).keepElapsed(fresh)
        assertEquals(listOf("Title -3", "Title -2", "Title -1", "Title 0"), rollover.elapsedTitles.map { it.title })
        assertTrue(rollover.elapsedTitles.all { it.description.isEmpty() && !it.hasArchive && it.archiveStart == null })
        assertEquals("Title 1", rollover.programs.first().title)
        assertTrue(fresh.elapsedTitles.none { it.canReplay(1, now) })
        val corrected = ScheduleEntry(programs, now + 60).keepElapsed(fresh)
        assertTrue(corrected.elapsedTitles.isEmpty())
    }

    @Test fun cachedSchedulePreservesIndividualProgramGenresAndUntaggedListings() = runBlocking {
        val first = store("a", "1", "first")
        first.savePlaylists(emptyList(), listOf(LivePlaylist(login)))
        val now = clockSeconds()
        val entry = ScheduleEntry(listOf(
            GuideProgram(now - 600, now + 900, "Match", "", genre = GuideGenre.Sports),
            GuideProgram(now + 900, now + 1800, "Untyped", ""),
        ), now)
        first.cacheSchedule(news.key, entry)
        assertEquals(entry, store("a", "1", "second").cachedSchedule(news.key))
    }

    @Test fun shorteningHistoryFiltersOlderRowsImmediatelyAndLimitsFutureWrites() = runBlocking {
        val first = store("a", "1", "first")
        val playlist = LivePlaylist(login)
        first.savePlaylists(emptyList(), listOf(playlist))
        val now = clockSeconds() - 1
        val shows = listOf(
            GuideProgram(now - 90_000, now - 88_000, "Old", "", "older", true),
            GuideProgram(now - 3_600, now, "Recent", "", "recent", true),
            GuideProgram(now + 172_800, now + 176_400, "Future", ""),
        )
        val entry = ScheduleEntry(shows, now)
        first.cacheSchedule(news.key, entry)
        first.saveUpdatePolicy(playlist, PlaylistUpdatePolicy(pastDays = 1))
        val second = store("a", "1", "second")
        assertEquals(shows.drop(1), second.cachedSchedule(news.key)?.programs)
        second.cacheSchedule(news.key, entry)
        second.saveUpdatePolicy(playlist, PlaylistUpdatePolicy())
        val restored = checkNotNull(first.cachedSchedule(news.key))
        assertEquals(shows.drop(1), restored.programs)
        assertTrue(restored.partial)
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

    @Test fun historyChangeRejectsAnInFlightOldRangeAndKeepsTheLastGoodIndex() = runBlocking {
        val first = store("a", "1", "first")
        val playlist = LivePlaylist(login)
        first.savePlaylists(emptyList(), listOf(playlist))
        assertTrue(first.persistGuide(playlist, "Tennis"))
        first.saveUpdatePolicy(playlist, PlaylistUpdatePolicy(pastDays = 1))
        assertFalse(first.persistGuide(playlist, "Stale"))
        assertEquals("Tennis", first.savedGuideTitle(playlist))
    }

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

    @Test fun tvCarouselDefaultsToStandardAndRemembersOnlyThisProfilesChoice() = runBlocking {
        val first = store("a", "1", "first")
        assertFalse(first.tvMultiviewCarousel())
        first.saveTvMultiviewCarousel(true)
        assertTrue(store("a", "1", "first").tvMultiviewCarousel())
        assertFalse(store("a", "1", "second").tvMultiviewCarousel())
        assertFalse(store("a", "2", "first").tvMultiviewCarousel())
        assertFalse(store("b", "1", "first").tvMultiviewCarousel())

        store("a", "1", "second").saveTvMultiviewCarousel(true)
        first.saveTvMultiviewCarousel(false)
        assertFalse(store("a", "1", "first").tvMultiviewCarousel())
        assertTrue(store("a", "1", "second").tvMultiviewCarousel())
    }

    @Test fun tvPairRemembersEveryCornerEvenWhenSwitchingToSideBySide() = runBlocking {
        val first = store("a", "1", "first")
        assertEquals(TvMultiviewPair(pip = false, corner = InsetCorner.TopRight), first.tvMultiviewPair())
        for (corner in InsetCorner.entries) {
            val pip = TvMultiviewPair(pip = true, corner = corner)
            first.saveTvMultiviewPair(pip)
            assertEquals(pip, store("a", "1", "first").tvMultiviewPair())
            val sideBySide = pip.copy(pip = false)
            first.saveTvMultiviewPair(sideBySide)
            assertEquals(sideBySide, store("a", "1", "first").tvMultiviewPair())
        }
    }

    @Test fun tvPairIsScopedToTheProfileAndIndependentOfCarousel() = runBlocking {
        val first = store("a", "1", "first")
        val second = store("a", "1", "second")
        val pip = TvMultiviewPair(pip = true, corner = InsetCorner.BottomLeft)
        first.saveTvMultiviewCarousel(true)
        first.saveTvMultiviewPair(pip)
        assertTrue(first.tvMultiviewCarousel())
        assertEquals(TvMultiviewPair(), second.tvMultiviewPair())
        assertEquals(TvMultiviewPair(), store("a", "2", "first").tvMultiviewPair())
        assertEquals(TvMultiviewPair(), store("b", "1", "first").tvMultiviewPair())

        val sideBySide = TvMultiviewPair(pip = false, corner = InsetCorner.TopLeft)
        second.saveTvMultiviewPair(sideBySide)
        first.saveTvMultiviewCarousel(false)
        assertEquals(pip, store("a", "1", "first").tvMultiviewPair())
        assertEquals(sideBySide, store("a", "1", "second").tvMultiviewPair())
    }

    @Test fun tvPairFallsBackToTopRightWithoutLosingPipForAnUnknownCorner() = runBlocking {
        val first = store("a", "1", "first")
        first.saveTvMultiviewPair(TvMultiviewPair(pip = true, corner = InsetCorner.BottomRight))
        val key = AndroidServerRegistry.accountScopedKey("a", "1", "live_tv.v1.tv_multiview_corner.first")
        assertEquals("bottom_right", prefs.getString(key, null))
        prefs.edit().putString(key, "unknown").commit()
        assertEquals(TvMultiviewPair(pip = true, corner = InsetCorner.TopRight), first.tvMultiviewPair())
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
        first.saveTvMultiviewCarousel(true)
        val pair = TvMultiviewPair(pip = true, corner = InsetCorner.BottomLeft)
        first.saveTvMultiviewPair(pair)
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
        assertFailsWith<CancellationException> { first.tvMultiviewCarousel() }
        assertFailsWith<CancellationException> { first.saveTvMultiviewCarousel(true) }
        assertFalse(store(server, account, "first").tvMultiviewCarousel())
        assertFailsWith<CancellationException> { first.tvMultiviewPair() }
        assertFailsWith<CancellationException> { first.saveTvMultiviewPair(pair) }
        assertEquals(TvMultiviewPair(), store(server, account, "first").tvMultiviewPair())
        assertEquals(emptyList(), store(server, account, "first").recentChannels(sources))
        assertNull(store(server, account, "first").playlists().firstOrNull()?.login)
        for (profile in listOf("first", "second")) {
            assertEquals(emptyMap(), store(server, account, profile).favorites(sources))
        }
    }
}
