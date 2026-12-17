package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.common.livetv.EpgSource
import org.siloserver.silo.common.livetv.XmlGuideIndex
import org.siloserver.silo.common.store.LiveTvLineupFiles
import org.siloserver.silo.common.store.ServerScopedJsonStatePurger
import org.siloserver.silo.network.AndroidServerRegistry
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier
import org.siloserver.silo.network.EncryptedTokenManagerImpl

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class EpgSourceStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val prefs = context.getSharedPreferences("epg-sources", 0)
    private val transitions = DefaultIdentityTransitionBarrier()
    private val playlist = LivePlaylist(ProviderLogin("https://provider.example", "member", "password"))
    private val provider = EpgSource.PROVIDER
    private val feed = checkNotNull(EpgSource.external("Regional", "https://guide.example/feed?key=private-token"))
    private val original = listOf(provider)
    private val both = listOf(provider, feed)

    private fun store(server: String = "server", account: String = "one", profile: String = "first") =
        LiveTvStore(prefs, context.filesDir, server, account, profile, transitions, transitions.generation.value)

    private suspend fun LiveTvStore.publish(source: EpgSource, title: String, item: LivePlaylist = playlist): Boolean {
        val now = clockSeconds()
        val format = DateTimeFormatter.ofPattern("yyyyMMddHHmmss", Locale.ROOT).withZone(ZoneOffset.UTC)
        val start = format.format(Instant.ofEpochSecond(now - 900))
        val end = format.format(Instant.ofEpochSecond(now + 900))
        val xml = """<tv><programme channel="news" start="$start" stop="$end"><title>$title</title></programme></tv>"""
        return XmlGuideIndex(context.cacheDir, mapOf(1L to "news"), retainPast = !source.isProvider).use {
            val snapshot = it.build(xml.byteInputStream(), now)
            saveGuide(item, it, snapshot, source)
        }
    }

    private suspend fun LiveTvStore.title(source: EpgSource, item: LivePlaylist = playlist) =
        openGuide(item, source = source)?.use { it.programs(1L).single().title }

    @Test fun providerGuideSurvivesUpgradeAndOnlyTheFirstEnabledProviderSuppliesStartupTitles() = runBlocking {
        val first = store()
        first.savePlaylists(emptyList(), listOf(playlist))
        assertEquals(original, first.epgSources(playlist))
        assertTrue(first.publish(provider, "Original"))
        val files = LiveTvLineupFiles(context.filesDir, "server", "one")
        val legacy = checkNotNull(files.withGuideFile(playlist.key, "xtream") { it })
        assertTrue(legacy.isFile)
        val second = store(profile = "second")
        first.saveEpgSources(playlist, original, both)
        assertTrue(second.publish(feed, "Local"))
        assertEquals("Original", second.title(provider))
        assertEquals("Local", second.title(feed))
        val saved = checkNotNull(first.cachedGuideTitles(playlist.key))
        assertEquals("Original", saved.programs(1L, null, clockSeconds()).single().title)
        assertTrue(first.guideTimes(playlist).values.all { it != null })
        val reordered = both.reversed()
        second.saveEpgSources(playlist, both, reordered)
        assertEquals(reordered.map { it.id }, first.enabledSourceIds(playlist.key))
        assertNull(first.cachedGuideTitles(playlist.key))
        val onlyExternal = listOf(feed, provider.copy(enabled = false))
        first.saveEpgSources(playlist, reordered, onlyExternal)
        assertNull(second.title(provider))
        assertNull(second.cachedGuideTitles(playlist.key))
        assertFalse(second.publish(provider, "Late"))
        assertEquals(setOf(feed), first.guideTimes(playlist).keys)
        val disabled = both.map { it.copy(enabled = false) }
        first.saveEpgSources(playlist, onlyExternal, disabled)
        assertNull(second.updateTimes(playlist.key)?.guideMillis)
        assertNull(second.title(feed))
        assertFalse(second.publish(feed, "Late"))
        second.saveEpgSources(playlist, disabled, both)
        assertEquals("Original", first.title(provider))
        assertEquals("Local", first.title(feed))
        assertTrue(legacy.isFile)
    }

    @Test fun replacingOrRemovingAFeedDiscardsItsCacheAndRejectsStaleEditsAndDownloads() = runBlocking {
        val first = store()
        first.savePlaylists(emptyList(), listOf(playlist))
        first.saveEpgSources(playlist, original, both)
        assertTrue(first.publish(feed, "Original"))
        val files = LiveTvLineupFiles(context.filesDir, "server", "one")
        val path = checkNotNull(files.withGuideFile(playlist.key, "external-${feed.id}") { it })
        assertTrue(path.isFile)
        for (secret in listOf("private-token", "guide.example", feed.name)) {
            assertFalse(path.path.contains(secret))
            assertFalse(path.readBytes().decodeToString().contains(secret))
            assertFalse(prefs.all.keys.any { it.contains(secret) })
        }
        val second = store(profile = "second")
        val changed = feed.copy(url = "https://other.example/xml")
        val updated = listOf(provider, changed)
        second.saveEpgSources(playlist, both, updated)
        assertFalse(path.exists())
        assertFailsWith<LiveTvStorageFailure> { first.saveEpgSources(playlist, both, original) }
        assertFalse(first.publish(feed, "Late"))
        assertTrue(second.publish(changed, "Changed"))
        assertEquals("Changed", first.title(changed))
        first.saveEpgSources(playlist, updated, original)
        assertFalse(second.publish(changed, "Removed"))
        assertFalse(path.exists())
    }

    @Test fun identicalFeedAndChannelIdsStayWithinTheirAccountAndPlaylist() = runBlocking {
        val first = store()
        val other = store(account = "two")
        val backup = playlist.copy(login = playlist.login.copy(username = "backup"))
        first.savePlaylists(emptyList(), listOf(playlist, backup))
        first.saveEpgSources(playlist, original, both)
        assertTrue(first.publish(feed, "First"))
        other.savePlaylists(emptyList(), listOf(playlist))
        assertEquals(original, other.epgSources(playlist))
        assertEquals(original, first.epgSources(backup))
        first.saveEpgSources(backup, original, both)
        other.saveEpgSources(playlist, original, both)
        assertNull(first.title(feed, backup))
        assertNull(other.title(feed))
        assertTrue(first.publish(feed, "Backup", backup))
        assertTrue(other.publish(feed, "Other account"))
        assertEquals("First", first.title(feed))
        first.removePlaylist(listOf(playlist, backup), playlist)
        assertFalse(first.publish(feed, "Late"))
        first.savePlaylists(listOf(backup), listOf(playlist, backup))
        assertEquals(original, first.epgSources(playlist))
        first.saveEpgSources(playlist, original, both)
        assertNull(first.title(feed))
        assertEquals("Backup", first.title(feed, backup))
        assertEquals("Other account", other.title(feed))
    }

    @Test fun signOutPurgesTheEncryptedFeedSlotAndItsIndexAndCancelsOldWriters() = runBlocking {
        val registry = AndroidServerRegistry(prefs, transitions)
        val tokens = EncryptedTokenManagerImpl(prefs, registry, transitions)
        val server = registry.addOrUpdate("https://silo.example")
        tokens.replaceAccountSession(serverId = server, accessToken = "test", refreshToken = "refresh", expiresIn = 3600)
        val account = checkNotNull(registry.activeAccountId.value)
        val owner = store(server, account)
        owner.savePlaylists(emptyList(), listOf(playlist))
        owner.saveEpgSources(playlist, original, both)
        assertTrue(owner.publish(feed, "Local"))
        val files = LiveTvLineupFiles(context.filesDir, server, account)
        val path = checkNotNull(files.withGuideFile(playlist.key, "external-${feed.id}") { it })
        assertTrue(path.isFile)
        tokens.signOutCurrentServer()
        ServerScopedJsonStatePurger(context.filesDir).deleteAccountsExcept(registry.accounts.value.map { it.localAccountId }.toSet())
        assertFailsWith<CancellationException> { owner.saveEpgSources(playlist, both, original) }
        assertFailsWith<CancellationException> { owner.publish(feed, "Late") }
        assertFalse(path.exists())
        assertEquals(original, store(server, account).epgSources(playlist))
    }
}
