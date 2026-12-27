package org.siloserver.silo.tv.data.preferences

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.common.livetv.AdaptiveBufferSpeed
import org.siloserver.silo.common.livetv.AdaptiveBufferTarget
import org.siloserver.silo.common.livetv.LiveBufferSize
import org.siloserver.silo.common.livetv.LivePlaybackBuffer
import org.siloserver.silo.common.livetv.LivePlaylist
import org.siloserver.silo.common.livetv.LiveTvBackupCategory
import org.siloserver.silo.common.livetv.LiveTvBackupSettings.Timeshift
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.ProviderLogin
import org.siloserver.silo.model.server.AccountEntry
import org.siloserver.silo.model.server.ServerEntry
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class TvLiveTvBackupSettingsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val local = context.getSharedPreferences("backup-tv", 0)
    private val remote = context.getSharedPreferences("backup-shortcuts", 0)
    private val account = AccountEntry("aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa", "server", profileId = "viewer")
    private val active = MutableStateFlow(ServerEntry(
        account.serverId, "https://example.org", accountId = account.localAccountId, profileId = account.profileId,
    ))
    private val live = LiveTvExperiment(local)
    private val shortcuts = TvRemoteShortcutsStore(remote, active)
    private val adapter = TvLiveTvBackupSettings(live, shortcuts, account)

    @Test fun deviceSettingsRespectSelectionsAndKeepLocalGrantsAndDiagnosticsPrivate() {
        val destination = LiveGuideOptions(
            localTimeshift = true, storageRewind = true, rewindFolder = "content://local/previous",
            debugLogging = true, nerdStatistics = true,
        )
        live.setGuide(destination)
        live.setEnabled(true)
        live.setStartupScreen(TvStartupScreen.Guide)
        val saved = adapter.snapshot()
        assertFalse(saved.guide.solidFocus)
        assertTrue(saved.guide.plainOutline)
        // Backups made with Outline + omit both focus flags.
        val plus = saved.copy(guide = saved.guide.copy(plainOutline = false))
        adapter.prepare(plus, setOf(LiveTvBackupCategory.Guide)).apply()
        assertEquals(GuideFocusStyle.OutlinePlus, LiveTvExperiment(local).guide.value.focusStyle)
        assertEquals(plus.guide, adapter.snapshot().guide)
        adapter.prepare(saved, setOf(LiveTvBackupCategory.Guide)).apply()
        assertEquals(GuideFocusStyle.Outline, LiveTvExperiment(local).guide.value.focusStyle)
        assertEquals(saved.guide, adapter.snapshot().guide)
        assertTrue(saved.guide.onePlaylistAtATime)
        assertTrue(saved.guide.showChannelNumbers)
        assertTrue(saved.guide.loopChannels)
        assertTrue(saved.playback.preloadNextReplay)
        assertEquals(120, saved.playback.rewindMinutes)
        assertFalse(saved.guide.scrollGroupNames)
        assertFalse(saved.guide.previewGroupsOnFocus)
        assertTrue(saved.needsRewindFolder)
        assertFalse("content://" in saved.toString())
        assertFalse("debugLogging" in saved.toString())
        val incoming = saved.copy(
            guide = saved.guide.copy(
                solidFocus = true, plainOutline = false, genreMarkers = false, genreFills = true,
                genreColors = true, showPreview = false, genreColorDarkness = 35, reverseGuidePaging = true,
                onePlaylistAtATime = false, scrollGroupNames = true, previewGroupsOnFocus = true,
                showChannelNumbers = false, loopChannels = false, showCatchUp = false,
            ),
            playback = saved.playback.copy(
                bufferSeconds = 90, playbackDelay = 4, rewindMinutes = 30, preloadNextReplay = false,
                adaptiveBuffering = true, adaptiveTargetMs = 22_500, adaptiveSlowdownPercent = 3,
            ),
        )
        adapter.prepare(incoming, setOf(LiveTvBackupCategory.Guide)).apply()
        val guideOnly = destination.copy(
            focusStyle = GuideFocusStyle.Solid, genreMarkers = false, genreFills = true,
            showPreview = false, genreColorDarkness = 35, reverseGuidePaging = true,
            playlistLayout = PlaylistLayout.Stacked, scrollGroupNames = true, changeGroupsOnFocus = true,
            showChannelNumbers = false, loopChannels = false,
        )
        assertEquals(guideOnly, live.guide.value)
        assertEquals(incoming.guide.copy(genreColors = false, showCatchUp = true), adapter.snapshot().guide)
        assertFalse(local.contains("live_tv_guide_catch_up"))
        assertFalse(local.contains("live_tv_guide_genre_colors"))
        assertEquals(saved.playback, adapter.snapshot().playback)

        adapter.prepare(incoming.copy(guide = saved.guide), setOf(LiveTvBackupCategory.Playback)).apply()
        val expected = guideOnly.copy(
            bufferSize = LiveBufferSize.ExtraLarge,
            playbackBuffer = LivePlaybackBuffer.Four, rewindMinutes = 30, preloadNextReplay = false,
            adaptiveBuffering = true, adaptiveTarget = AdaptiveBufferTarget.Standard, adaptiveSpeed = AdaptiveBufferSpeed.Speed0970,
            localTimeshift = false, storageRewind = false, rewindFolderNeedsSelection = true,
        )
        assertEquals(expected, live.guide.value)
        assertEquals(expected, LiveTvExperiment(local).guide.value)
        assertEquals(incoming.playback.copy(timeshift = Timeshift.Off), adapter.snapshot().playback)
        assertEquals(90, local.getInt("live_tv_buffer_seconds", 0))
        assertTrue(live.enabled.value)
        assertEquals(TvStartupScreen.Guide, live.startupScreen.value)

        val memory = incoming.copy(playback = saved.playback.copy(timeshift = Timeshift.Memory))
        adapter.prepare(memory, setOf(LiveTvBackupCategory.Playback)).apply()
        assertEquals(memory.playback, adapter.snapshot().playback)
        assertEquals(LivePlaybackBuffer.Smart, live.guide.value.playbackBuffer)
        assertTrue(live.guide.value.rewindFolderNeedsSelection)
    }

    @Test fun classicOsdUsesTheTvMapAndRestoresOnlyWithGuideIncludingEarlyDvrBackups() {
        val refined = adapter.snapshot()
        live.setGuide(live.guide.value.copy(playerOsdStyle = PlayerOsdStyle.Classic))
        val classic = adapter.snapshot()
        assertEquals(refined.guide, classic.guide)
        assertEquals("true", classic.shortcuts["guide_classic_player_osd"])
        val guide = setOf(LiveTvBackupCategory.Guide)
        val early = refined.copy(guide = refined.guide.copy(classicPlayerOsd = true))
        for (backup in listOf(classic, early)) {
            adapter.prepare(refined, guide).apply()
            adapter.prepare(backup, setOf(LiveTvBackupCategory.Playback, LiveTvBackupCategory.Shortcuts)).apply()
            assertEquals(PlayerOsdStyle.Refined, live.guide.value.playerOsdStyle)
            val restore = adapter.prepare(backup, guide)
            restore.apply()
            assertEquals(PlayerOsdStyle.Classic, LiveTvExperiment(local).guide.value.playerOsdStyle)
            restore.rollback()
            assertEquals(PlayerOsdStyle.Refined, live.guide.value.playerOsdStyle)
        }
    }

    @Test fun onlyPlaybackFromATvWithTheMultiviewSettingRestoresIt() = runBlocking {
        val enabled = adapter.snapshot()
        live.setGuide(live.guide.value.copy(keepMultiviewPlaying = false))
        val gate = DefaultIdentityTransitionBarrier()
        val store = LiveTvStore(context.getSharedPreferences("multiview-backup", 0), context.filesDir,
            "server", "account", "viewer", gate, gate.generation.value)
        store.savePlaylists(emptyList(), listOf(LivePlaylist(ProviderLogin("https://tv.example", "test", "test"))))
        val password = "multiview test".toCharArray()
        val disabled = store.createBackup(password, adapter)
        val playback = setOf(LiveTvBackupCategory.Playback)
        val legacy = enabled.copy(shortcuts = shortcuts.backupMappings(account))
        val phone = enabled.copy(shortcuts = emptyMap())
        for (backup in listOf(legacy, phone)) {
            adapter.prepare(backup, playback).apply()
            assertFalse(LiveTvExperiment(local).guide.value.keepMultiviewPlaying)
        }
        adapter.prepare(enabled, setOf(LiveTvBackupCategory.Guide, LiveTvBackupCategory.Shortcuts)).apply()
        assertFalse(live.guide.value.keepMultiviewPlaying)
        val change = adapter.prepare(enabled, playback)
        change.apply()
        assertTrue(LiveTvExperiment(local).guide.value.keepMultiviewPlaying)
        change.rollback()
        assertFalse(live.guide.value.keepMultiviewPlaying)
        live.setGuide(live.guide.value.copy(keepMultiviewPlaying = true))
        val preview = store.previewBackup(disabled, password, adapter)
        assertFalse(LiveTvBackupCategory.Playback in preview.selected)
        store.restoreBackup(store.selectBackup(preview, playback))
        assertFalse(LiveTvExperiment(local).guide.value.keepMultiviewPlaying)
    }

    @Test fun mobileBackupChangesOnlyPortableSettingsEvenWhenAllCategoriesAreSelected() {
        val phone = adapter.snapshot().let {
            it.copy(
                guide = it.guide.copy(showChannelNumbers = false),
                playback = it.playback.copy(playbackDelay = 4, preferSurroundSound = true, timeshift = Timeshift.Memory),
                shortcuts = emptyMap(),
            )
        }
        val destination = LiveGuideOptions(
            playerOsdStyle = PlayerOsdStyle.Classic,
            changeGroupsOnFocus = true, reverseGuidePaging = true, showLogos = false,
            focusStyle = GuideFocusStyle.Solid, bufferSize = LiveBufferSize.ExtraLarge, preloadNextReplay = false,
            localTimeshift = true, storageRewind = true, rewindMinutes = 30, rewindFolder = "content://local/selected",
        )
        live.setGuide(destination)
        shortcuts.setLiveAction(TvRemoteButton.Left, LiveTvShortcutAction.PreviousChannel)
        val original = adapter.snapshot()
        assertTrue(original.includesTvControls)
        val changes = adapter.prepare(phone, LiveTvBackupCategory.entries.toSet())
        changes.apply()
        assertEquals(destination.copy(showChannelNumbers = false, playbackBuffer = LivePlaybackBuffer.Four,
            preferSurroundSound = true), LiveTvExperiment(local).guide.value)
        assertEquals(original.shortcuts, adapter.snapshot().shortcuts)
        changes.rollback()
        assertEquals(original, adapter.snapshot())
        live.setGuide(LiveGuideOptions())
        adapter.prepare(phone, setOf(LiveTvBackupCategory.Playback)).apply()
        assertTrue(live.guide.value.localTimeshift)
        assertTrue(live.guide.value.showChannelNumbers)
    }

    @Test fun shortcutsOnlyAffectLiveButtonsOfTheCurrentAccountAndProfile() {
        shortcuts.setAction(TvRemoteButton.Select, TvRemoteShortcutAction.AudioSettings)
        shortcuts.setLiveAction(TvRemoteButton.Left, LiveTvShortcutAction.PreviousChannel)
        val before = remote.all.toMap()
        val settings = adapter.snapshot().copy(
            shortcuts = mapOf("select" to "nerd_statistics", "left" to "future_action", "future_button" to "none"),
        )
        val change = adapter.prepare(settings, setOf(LiveTvBackupCategory.Shortcuts))
        assertEquals(before, remote.all)
        change.apply()
        assertEquals(LiveTvShortcutAction.NerdStatistics, shortcuts.liveActionFor(TvRemoteButton.Select))
        assertEquals(LiveTvShortcutAction.PreviousChannel, shortcuts.liveActionFor(TvRemoteButton.Left))
        assertEquals(TvRemoteShortcutAction.AudioSettings, shortcuts.actionFor(TvRemoteButton.Select))
        assertTrue(local.all.isEmpty())
        val viewer = active.value
        for (other in listOf(viewer.copy(profileId = "another"), viewer.copy(accountId = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb"))) {
            active.value = other
            assertFailsWith<IllegalStateException> { adapter.snapshot() }
            assertEquals(LiveTvShortcutAction.Default, shortcuts.liveActionFor(TvRemoteButton.Select))
        }
        active.value = viewer
        change.rollback()
        assertEquals(before, remote.all)
    }

    @Test fun failedShortcutCommitRollsBackBothStoresIncludingPreviouslyUnsetKeys() {
        val failing = object : SharedPreferences by remote {
            var fail = true
            override fun edit(): SharedPreferences.Editor {
                val editor = remote.edit()
                return object : SharedPreferences.Editor by editor {
                    override fun commit(): Boolean {
                        val ok = editor.commit()
                        if (!fail) return ok
                        fail = false
                        return false
                    }
                }
            }
        }
        val target = TvLiveTvBackupSettings(live, TvRemoteShortcutsStore(failing, active), account)
        val saved = target.snapshot()
        val incoming = saved.copy(
            guide = saved.guide.copy(showChannelNumbers = false),
            shortcuts = mapOf("select" to "play_pause"),
        )
        val before = local.all.toMap()
        val beforeRemote = remote.all.toMap()
        val change = target.prepare(incoming, setOf(LiveTvBackupCategory.Guide, LiveTvBackupCategory.Shortcuts))
        assertFailsWith<IllegalStateException> { change.apply() }
        change.rollback()
        assertEquals(before, local.all)
        assertEquals(beforeRemote, remote.all)
        assertEquals(saved, target.snapshot())
    }

    @Test fun malformedOrStaleSettingsCannotOverwriteNewerChoices() {
        val saved = adapter.snapshot()
        val selected = setOf(LiveTvBackupCategory.Guide)
        for (invalid in listOf(
            saved.copy(guide = saved.guide.copy(solidFocus = true, plainOutline = true)),
            saved.copy(guide = saved.guide.copy(genreColorStrength = 103)),
            saved.copy(playback = saved.playback.copy(rewindMinutes = 999)),
            saved.copy(playback = saved.playback.copy(adaptiveTargetMs = 23_000)),
            saved.copy(playback = saved.playback.copy(adaptiveSlowdownPercent = 4)),
            saved.copy(shortcuts = mapOf("other.key" to "none")),
        )) {
            assertFailsWith<IllegalArgumentException> { adapter.prepare(invalid, selected) }
        }
        val pending = adapter.prepare(saved, selected)
        live.setGuide(live.guide.value.copy(showChannelNumbers = false))
        assertFailsWith<IllegalStateException> { pending.apply() }
        pending.rollback()
        assertFalse(live.guide.value.showChannelNumbers)
    }
}
