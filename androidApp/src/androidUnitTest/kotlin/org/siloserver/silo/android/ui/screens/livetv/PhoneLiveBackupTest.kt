package org.siloserver.silo.android.ui.screens.livetv

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.common.livetv.ChannelGroupLayout
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveForwardSkip
import org.siloserver.silo.common.livetv.LivePlaybackBuffer
import org.siloserver.silo.common.livetv.LivePlaylist
import org.siloserver.silo.common.livetv.LiveTvBackupCategory
import org.siloserver.silo.common.livetv.LiveTvBackupDevice
import org.siloserver.silo.common.livetv.LiveTvBackupSettings.Timeshift
import org.siloserver.silo.common.livetv.LiveTvStorageFailure
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.PlaylistRefreshes
import org.siloserver.silo.common.livetv.ProviderLogin
import org.siloserver.silo.model.server.AccountEntry
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PhoneLiveBackupTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val phone = PhoneLivePreferences(context)
    private val gate = DefaultIdentityTransitionBarrier()
    private val playlist = LivePlaylist(ProviderLogin("https://tv.example", "viewer", "private"), "News",
        genreColors = true)
    private val password = "portable test".toCharArray()

    private fun store(account: String) = LiveTvStore(
        context.getSharedPreferences("backup", 0), context.filesDir, "server", account, "viewer",
        gate, gate.generation.value,
    )

    @Test fun tvTransferSkipsRemoteControlsHiddenStreamsAndStorageButReloadsMatchingPlaylists() = runBlocking {
        val source = store("tv")
        source.savePlaylists(emptyList(), listOf(playlist))
        val channel = playlist.channel(LiveChannel(10, "News"))
        source.toggle(channel)
        source.saveGroupLayouts(mapOf(playlist.key to ChannelGroupLayout(hidden = setOf("all"), hiddenChannels = setOf(9L))))
        val template = phone.snapshot()
        val tv = object : LiveTvBackupDevice by phone {
            override fun snapshot() = template.copy(
                guide = template.guide.copy(showChannelNumbers = true, previewGroupsOnFocus = true),
                playback = template.playback.copy(playbackDelay = 4, timeshift = Timeshift.Storage,
                    forwardSkipSeconds = 60, preloadNextReplay = true),
                shortcuts = mapOf("select" to "play_pause"),
            )
        }
        val file = source.createBackup(password, tv)
        val destination = store("phone")
        val local = playlist.copy(login = playlist.login.copy(password = "local"))
        destination.savePlaylists(emptyList(), listOf(local))
        val catalog = PhoneLiveCatalog(destination, PlaylistRefreshes(), context.cacheDir)
        catalog.reload()
        val oldReader = catalog.readers.getValue(playlist.key)
        val before = PhonePlaybackOptions(backgroundAudio = true, statistics = true, timeshift = true)
        phone.setPlayback(before)
        val review = destination.previewBackup(file, password, phone)
        assertFalse(LiveTvBackupCategory.HiddenChannels in review.available)
        assertFalse(LiveTvBackupCategory.Shortcuts in review.available)
        assertFalse(LiveTvBackupCategory.Playback in review.selected)
        assertFalse(phone.guide.value.numbers)
        assertTrue(catalog.favorites.isEmpty())
        catalog.restore(destination.selectBackup(review, review.available))
        assertEquals(listOf(local), catalog.playlists)
        assertTrue(oldReader !== catalog.readers.getValue(playlist.key))
        assertEquals(setOf(channel.key), catalog.favorites)
        assertEquals(ChannelGroupLayout(hidden = setOf("all")), catalog.groupLayouts[playlist.key])
        assertTrue(phone.guide.value.numbers)
        assertEquals(before.copy(buffer = LivePlaybackBuffer.Four, forward = LiveForwardSkip.Sixty), phone.playback.value)
        assertEquals(phone.playback.value, PhoneLivePreferences(context).playback.value)
    }

    @Test fun phoneBackupKeepsSmartAndMemoryTimeshiftDistinctAndRejectsStalePreviews() = runBlocking {
        val source = store("source")
        source.savePlaylists(emptyList(), listOf(playlist))
        phone.setGuide(PhoneGuideOptions(numbers = true))
        phone.setPlayback(PhonePlaybackOptions(timeshift = true, preferSurround = true))
        assertFalse(phone.snapshot().includesTvControls)
        val file = source.createBackup(password, phone)
        val target = store("new")
        val before = PhonePlaybackOptions(buffer = LivePlaybackBuffer.Three, backgroundAudio = true)
        phone.setPlayback(before)
        val stale = target.previewBackup(file, password, phone)
        phone.setGuide(PhoneGuideOptions(numbers = false))
        assertFailsWith<LiveTvStorageFailure> { target.restoreBackup(stale) }
        assertTrue(target.playlists().isEmpty())
        val review = target.previewBackup(file, password, phone)
        target.restoreBackup(review)
        assertEquals(listOf(playlist), target.playlists())
        assertTrue(phone.guide.value.numbers)
        assertEquals(before, phone.playback.value)
        val again = target.previewBackup(file, password, phone)
        target.restoreBackup(target.selectBackup(again, setOf(LiveTvBackupCategory.Playback)))
        assertEquals(PhonePlaybackOptions(timeshift = true, preferSurround = true, backgroundAudio = true),
            phone.playback.value)
    }

    @Test fun settingsRollbackRestoresUnsetKeysAndLeavesUnrelatedDeviceOptionsAlone() {
        val original = phone.snapshot()
        val prefs = context.getSharedPreferences("silora_phone_live_tv", 0)
        val before = prefs.all.toMap()
        val pending = phone.prepare(original.copy(
            guide = original.guide.copy(showChannelNumbers = true),
            playback = original.playback.copy(playbackDelay = 10, timeshift = Timeshift.Memory),
        ), setOf(LiveTvBackupCategory.Guide, LiveTvBackupCategory.Playback))
        phone.setEnabled(true)
        pending.apply()
        assertTrue(phone.guide.value.numbers)
        assertEquals(LivePlaybackBuffer.Ten, phone.playback.value.buffer)
        pending.rollback()
        assertEquals(original, phone.snapshot())
        assertEquals(before + ("enabled" to true), prefs.all)
    }

    @Test fun noSettingsBlockStillSkipsTvOnlyCategoriesAndMissingPlaylists() = runBlocking {
        val source = store("source")
        source.savePlaylists(emptyList(), listOf(playlist))
        source.saveGroupLayouts(mapOf(playlist.key to ChannelGroupLayout(hiddenChannels = setOf(7L))))
        val target = store("phone")
        val review = target.previewBackup(source.createBackup(password), password, phone)
        assertFalse(LiveTvBackupCategory.HiddenChannels in review.available)
        assertFalse(LiveTvBackupCategory.Guide in review.available)
        val skip = target.selectBackup(review, review.selected - LiveTvBackupCategory.Playlists)
        assertEquals(listOf(playlist.name), skip.skippedPlaylistNames)
        assertTrue(skip.changedGuides.isEmpty())
        assertFalse(skip.canRestore)
        assertTrue(target.playlists().isEmpty())
    }

    @Test fun pickerResultsBelongToTheSignedInAccountAndProfile() {
        val account = AccountEntry("account", "server", profileId = "viewer")
        val target = PhoneBackupTarget("server", "account", "viewer")
        assertTrue(target.matches(account))
        assertTrue(target.matches(store("account")))
        assertFalse(target.matches(store("other")))
        assertFalse(target.matches(account.copy(serverId = "other")))
        assertFalse(target.matches(account.copy(profileId = "other")))
        assertFalse(target.matches(account.copy(needsSignIn = true)))
    }
}
