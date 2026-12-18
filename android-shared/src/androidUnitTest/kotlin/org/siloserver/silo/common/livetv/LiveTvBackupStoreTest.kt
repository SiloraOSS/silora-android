package org.siloserver.silo.common.livetv

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.network.AndroidServerRegistry
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier
import org.siloserver.silo.network.IdentityTransitionKind

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LiveTvBackupStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val prefs = context.getSharedPreferences("live-backup", 0)
    private val gate = DefaultIdentityTransitionBarrier()
    private val first = LivePlaylist(ProviderLogin("https://one.example", "member", "private-A"), "Station A",
        transport = LiveTransport.Hls, channelNames = ChannelNames("US ;", " HD"))
    private val second = LivePlaylist(ProviderLogin("http://two.example:80/player_api.php", "other", "private-B"),
        "Station B", enabled = false)
    private val a = first.channel(LiveChannel(9, "US News HD"))
    private val b = second.channel(LiveChannel(9, "Drama"))
    private val c = first.channel(LiveChannel(10, "Sports"))
    private val both = setOf(first.key, second.key)

    private fun store(account: String, profile: String = "viewer", settings: SharedPreferences = prefs) =
        LiveTvStore(settings, context.filesDir, "server", account, profile, gate, gate.generation.value)

    private suspend fun export(): ByteArray {
        val source = store("source")
        source.savePlaylists(emptyList(), listOf(first.copy(verifiedConnections = 3), second))
        source.toggle(a)
        source.toggle(b)
        source.toggle(c)
        source.saveChannelOrder(first.key, "group-21", listOf(c, a))
        source.saveChannelOrder(first.key, "favorites", listOf(a, c))
        source.saveChannelOrder(second.key, "all", listOf(b))
        source.saveChannelOrder(null, "favorites", listOf(b, c, a))
        source.saveChannelOrder(null, "all", listOf(a, b, c))
        source.recordChannel(c.copy(name = "History only"))
        source.saveEpgSources(first, listOf(EpgSource.PROVIDER),
            listOf(EpgSource.PROVIDER, checkNotNull(EpgSource.external("Feed", "https://epg.example/secret"))))
        store("source", "different").toggle(a.copy(name = "Other profile", originalName = null))
        return source.exportBackup()
    }

    @Test fun encryptedTransferDoesNotMigrateOrEditSourceDuringExport() = runBlocking {
        val source = store("source")
        val password = "a portable backup".toCharArray()
        assertFailsWith<NoLiveTvPlaylists> { source.createBackup(password) }
        assertTrue(source.matchesProfile("viewer"))
        assertFalse(source.matchesProfile("someone else"))
        val key = AndroidServerRegistry.accountScopedKey("server", "source", "live_tv.v1.login")
        prefs.edit().putString(key, """["https://legacy.example","customer","secret-login"]""").commit()
        val before = prefs.all.toMap()
        val file = source.createBackup(password)
        assertFalse("secret-login" in file.decodeToString())
        val destination = store("destination")
        assertFailsWith<IllegalArgumentException> { destination.previewBackup(file, "a wrong password".toCharArray()) }
        val preview = destination.previewBackup(file, password)
        assertEquals(before, prefs.all)
        destination.restoreBackup(preview)
        assertEquals(ProviderLogin("https://legacy.example", "customer", "secret-login"), destination.playlists().single().login)
    }

    @Test fun offlineRoundTripKeepsDisabledLineupsAndCollidingStreamIdsSeparate() = runBlocking {
        val payload = export()
        for (omitted in listOf("History only", "epg.example", "Other profile", "verifiedConnections", "viewer")) {
            assertFalse(omitted in payload.decodeToString())
        }
        val target = store("destination")
        val before = prefs.all.toMap()
        val preview = target.previewBackup(payload)
        assertEquals(before, prefs.all)
        assertEquals(listOf(first.name, second.name), preview.newPlaylistNames)
        assertEquals(0, preview.existingPlaylists)
        assertEquals(3, preview.favorites)
        assertEquals(5, preview.orders)
        assertFalse("private-A" in preview.toString())
        payload.fill(0)
        target.restoreBackup(preview)
        assertEquals(listOf(first, second), target.playlists())
        assertEquals(mapOf(a.key to "US News HD", b.key to b.name, c.key to c.name), target.favorites(both))
        assertEquals(listOf(c.key, a.key), target.channelOrder(first.key, "group-21"))
        assertEquals(listOf(a.key, c.key), target.channelOrder(first.key, "favorites"))
        assertEquals(listOf(b.key), target.channelOrder(second.key, "all"))
        assertEquals(listOf(b.key, c.key, a.key), target.channelOrder(null, "favorites"))
        assertEquals(listOf(a.key, b.key, c.key), target.channelOrder(null, "all"))
        assertTrue(target.recentChannels(both).isEmpty())
        assertEquals(listOf(EpgSource.PROVIDER), target.epgSources(first))
        val other = store("destination", "different")
        assertEquals(target.playlists(), other.playlists())
        assertTrue(other.favorites(both).isEmpty())
        assertTrue(other.channelOrder(null, "favorites").isEmpty())
    }

    @Test fun restorePreservesRotatedCredentialsOtherPlaylistsAndOtherProfiles() = runBlocking {
        val payload = export()
        val target = store("destination")
        val rotated = first.copy(name = "Renamed", login = first.login.copy(password = "new-password"),
            verifiedConnections = 2, transport = LiveTransport.MpegTs)
        val third = LivePlaylist(first.login.copy(username = "third"), "Third")
        val thirdRow = third.channel(LiveChannel(9, "Unrelated"))
        val old = first.channel(LiveChannel(101, "Old"))
        target.savePlaylists(emptyList(), listOf(third, rotated))
        target.toggle(thirdRow)
        target.toggle(old)
        target.saveChannelOrder(first.key, "group-999", listOf(old))
        target.saveChannelOrder(third.key, "favorites", listOf(thirdRow))
        target.saveChannelOrder(null, "favorites", listOf(old, thirdRow))
        val other = store("destination", "second")
        other.toggle(old)
        other.saveChannelOrder(first.key, "group-999", listOf(old))
        val preview = target.previewBackup(payload)
        assertEquals(listOf(rotated.name), preview.existingPlaylistNames)
        assertEquals(listOf(second.name), preview.newPlaylistNames)
        target.restoreBackup(preview)
        assertEquals(listOf(third, rotated, second), target.playlists())
        assertTrue(old.key !in target.favorites(both))
        assertTrue(target.channelOrder(first.key, "group-999").isEmpty())
        assertEquals(listOf(b.key, thirdRow.key, c.key, a.key), target.channelOrder(null, "favorites"))
        assertEquals(listOf(thirdRow.key), target.channelOrder(third.key, "favorites"))
        assertEquals(mapOf(thirdRow.key to thirdRow.name), target.favorites(setOf(third.key)))
        assertEquals(listOf(old.key), other.channelOrder(first.key, "group-999"))
        assertEquals(mapOf(old.key to old.name), other.favorites(both))
    }

    @Test fun staleConfirmationAndIdentityChangeCannotApply() = runBlocking {
        val payload = export()
        val target = store("destination")
        val preview = target.previewBackup(payload)
        assertFailsWith<LiveTvStorageFailure> { store("destination", "other").restoreBackup(preview) }
        target.savePlaylists(emptyList(), listOf(first))
        assertFailsWith<LiveTvStorageFailure> { target.restoreBackup(preview) }
        val updated = target.previewBackup(payload)
        target.toggle(a)
        assertFailsWith<LiveTvStorageFailure> { target.restoreBackup(updated) }
        val latest = target.previewBackup(payload)
        val before = prefs.all.toMap()
        gate.changing(IdentityTransitionKind.PROFILE_SWITCH) {}
        assertFailsWith<CancellationException> { target.restoreBackup(latest) }
        assertEquals(before, prefs.all)
    }

    @Test fun malformedPayloadsCannotWriteOrEchoSecrets() = runBlocking {
        val json = export().decodeToString()
        val target = store("destination")
        val before = prefs.all.toMap()
        for (invalid in listOf(
            json.dropLast(2),
            json.replace("\"version\":1", "\"version\":2"),
            json.replace("https://one.example", "https://one.example?key=secret"),
            json.replace("group-21", "playlists"),
            json.replace("\"first\":0", "\"first\":-1"),
            json.replace("\"second\":9", "\"second\":0"),
            json.replace("http://two.example:80/player_api.php", "https://one.example").replace("other", "member"),
        )) {
            assertTrue(json != invalid)
            val error = assertFailsWith<IllegalArgumentException> { target.previewBackup(invalid.encodeToByteArray()) }
            assertFalse("private-" in error.message.orEmpty())
        }
        assertEquals(before, prefs.all)
    }

    @Test fun failedCommitRestoresPreviousInMemoryState() = runBlocking {
        val payload = export()
        val failing = object : SharedPreferences by prefs {
            var fail = true
            override fun edit(): SharedPreferences.Editor {
                val delegate = prefs.edit()
                return object : SharedPreferences.Editor by delegate {
                    override fun commit(): Boolean {
                        val result = delegate.commit()
                        if (!fail) return result
                        fail = false
                        return false
                    }
                }
            }
        }
        val target = store("destination", settings = failing)
        val preview = target.previewBackup(payload)
        val before = prefs.all.toMap()
        assertFailsWith<LiveTvStorageFailure> { target.restoreBackup(preview) }
        assertEquals(before, prefs.all)
        assertTrue(target.playlists().isEmpty())
    }
}
