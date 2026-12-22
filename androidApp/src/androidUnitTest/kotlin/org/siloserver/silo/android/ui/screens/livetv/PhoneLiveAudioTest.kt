package org.siloserver.silo.android.ui.screens.livetv

import android.app.Application
import android.content.Context
import android.content.res.Configuration
import android.media.AudioDeviceInfo
import androidx.activity.ComponentActivity
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.TrackSelectionParameters
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.android.R
import org.siloserver.silo.common.livetv.GuideBrowseState
import org.siloserver.silo.common.livetv.GuideProgram
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveMultiview
import org.siloserver.silo.common.livetv.LivePlaylist
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.PlaylistGuide
import org.siloserver.silo.common.livetv.ProviderLogin
import org.siloserver.silo.common.livetv.XtreamProvider
import org.siloserver.silo.common.player.ActivePlayerHolder
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier
import org.siloserver.silo.network.IdentityTransitionKind

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PhoneLiveAudioTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val preferences = PhoneLivePreferences(context)
    private val transitions = DefaultIdentityTransitionBarrier()
    private val audio = PhoneLiveAudio(context, preferences, ActivePlayerHolder()) { flowOf(false) }

    private fun store(profile: String) = LiveTvStore(
        context.getSharedPreferences("test-playlists", 0), context.filesDir, "server", "account", profile,
        transitions, transitions.generation.value,
    )

    @Test fun pipDismissalCanLoseTheWindowFlagBeforeStopButExpansionClearsTheVisit() {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        val pip = PhonePipVisit(activity)
        controller.pause()
        assertFalse(pip.entered)
        activity.onPictureInPictureModeChanged(true, Configuration())
        activity.onPictureInPictureModeChanged(false, Configuration())
        assertFalse(activity.isInPictureInPictureMode)
        assertTrue(pip.entered)
        controller.resume()
        assertFalse(pip.entered)
        pip.close()
        controller.pause()
        activity.onPictureInPictureModeChanged(true, Configuration())
        assertFalse(pip.entered)
        controller.stop().destroy()
    }

    @Test fun optInIsLocalAndIndependentOfTheOtherPlaybackSettings() {
        val defaults = preferences.playback.value
        assertFalse(defaults.backgroundAudio)
        preferences.setPlayback(defaults.copy(backgroundAudio = true))
        val reopened = PhoneLivePreferences(context)
        assertEquals(defaults.copy(backgroundAudio = true), reopened.playback.value)
        assertFalse(reopened.enabled.value)
        reopened.setPlayback(defaults)
        assertEquals(defaults, PhoneLivePreferences(context).playback.value)
    }

    @Test fun anExpiredRecordingDoesNotOpenLiveOrLeaveReplayableControls() = runBlocking {
        val first = store("first")
        val player = expiredRecording(first)
        assertFalse(player.start())
        assertNull(player.session)
        audio.unavailable(player, first, R.string.phone_live_recording_unavailable)
        assertTrue(player.finished)
        assertNull(audio.active.value)
        val failure = assertNotNull(audio.failure.value)
        assertEquals(R.string.phone_live_recording_unavailable, audio.takeFailure(store("first"), failure))
        assertNull(audio.takeFailure(first, failure))
    }

    @Test fun noFailureCrossesAProfileOrSignOutEvenAfterReturningToTheSameAccount() = runBlocking {
        val first = store("first")
        audio.unavailable(expiredRecording(first), first, R.string.phone_live_recording_unavailable)
        assertNull(audio.takeFailure(store("other"), assertNotNull(audio.failure.value)))
        audio.unavailable(expiredRecording(first), first, R.string.phone_live_recording_unavailable)
        val failure = assertNotNull(audio.failure.value)
        transitions.changing(IdentityTransitionKind.SIGN_OUT) {}
        assertFalse(first.sameVisit(store("first")))
        assertNull(audio.takeFailure(store("first"), failure))
    }

    @Test fun bufferingPreservesIntentButPauseOrFocusSuppressionStartsTheAwayClock() {
        val active = PhoneAudioState(playing = true, buffering = true, replay = true, interrupted = false)
        assertTrue(active.listening)
        assertFalse(active.copy(playing = false).listening)
        assertFalse(active.copy(interrupted = true).listening)
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    @Test fun silentSuccessorEndsListeningButAnEmptyTransitionDoesNot() {
        fun group(type: String, selected: Boolean) = Tracks.Group(
            TrackGroup(Format.Builder().setSampleMimeType(type).build()),
            false, intArrayOf(C.FORMAT_HANDLED), booleanArrayOf(selected),
        )
        val video = group(MimeTypes.VIDEO_H264, false)
        val audio = group(MimeTypes.AUDIO_AAC, true)
        assertFalse(Tracks.EMPTY.lacksBackgroundAudio())
        assertFalse(Tracks(listOf(video, audio)).lacksBackgroundAudio())
        assertFalse(Tracks(listOf(audio)).lacksBackgroundAudio())
        assertTrue(Tracks(listOf(video)).lacksBackgroundAudio())
        assertTrue(Tracks(listOf(video, group(MimeTypes.AUDIO_AAC, false))).lacksBackgroundAudio())
    }

    @Test fun disabledPlaylistCannotLeaveASelectedRowOrSearchResultsForRetuning() {
        val browse = PhoneBrowse(GuideBrowseState())
        val channel = LiveChannel(1, "Studio", playlist = "gone")
        browse.open(AllChannels)
        browse.search()
        browse.watch(channel, group = listOf(channel))
        browse.playlistUnavailable()
        assertNull(browse.selection)
        assertNull(browse.searchState)
        assertFalse(browse.browsing)
        assertNull(browse.returnTo)
    }

    @Test fun disconnectDuringBufferingCoversListeningRoutesOnly() {
        assertTrue(isExternalListeningDevice(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP))
        assertTrue(isExternalListeningDevice(AudioDeviceInfo.TYPE_WIRED_HEADPHONES))
        assertTrue(isExternalListeningDevice(AudioDeviceInfo.TYPE_USB_HEADSET))
        assertTrue(isExternalListeningDevice(AudioDeviceInfo.TYPE_BLE_HEADSET))
        assertFalse(isExternalListeningDevice(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
        assertFalse(isExternalListeningDevice(AudioDeviceInfo.TYPE_BUILTIN_MIC))
        assertFalse(isExternalListeningDevice(AudioDeviceInfo.TYPE_TELEPHONY))
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    @Test fun archiveKeepsSelectedLanguagesButNeverInheritsTheHiddenVideoFlag() {
        val defaults = TrackSelectionParameters.DEFAULT
        fun choice(mime: String, language: String) = TrackSelectionOverride(
            TrackGroup(Format.Builder().setSampleMimeType(mime).setLanguage(language).build()), 0,
        )
        val audio = choice(MimeTypes.AUDIO_AAC, "es")
        val captions = choice(MimeTypes.TEXT_VTT, "fr")
        val previous = defaults.buildUpon().setOverrideForType(audio).setOverrideForType(captions)
            .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true).build()
        val next = defaults.forPhoneTune(previous)
        assertEquals(previous.overrides, next.overrides)
        assertEquals(listOf("es"), next.preferredAudioLanguages.toList())
        assertEquals(listOf("fr"), next.preferredTextLanguages.toList())
        assertFalse(C.TRACK_TYPE_VIDEO in next.disabledTrackTypes)
        assertFalse(C.TRACK_TYPE_TEXT in next.disabledTrackTypes)
        val off = defaults.forPhoneTune(previous.buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build())
        assertTrue(C.TRACK_TYPE_TEXT in off.disabledTrackTypes)
        assertEquals(listOf(audio), off.overrides.values.toList())
        assertTrue(defaults.forPhoneTune(null).overrides.isEmpty())
    }

    @Test fun sportsPickerStateBelongsToTheAttachedScreenOnly() {
        val store = store("first")
        val playback = expiredRecording(store)
        fun screen() = PhonePlaybackUi({}, {}) { error("No sources needed") }
        val first = screen()
        playback.attach(first, playback.guide)
        val visit = playback.pictures.sports
        playback.pictures.dismiss()
        assertSame(visit, playback.pictures.sports)
        playback.detach(first, store)
        val second = screen()
        playback.attach(second, playback.guide)
        assertNotSame(visit, playback.pictures.sports)
    }

    @Test fun scheduleReturnFollowsTheProgramAcrossReloadsAndNewRecordings() {
        fun show(start: Long) = GuideProgram(start, start + 60, "Program", "", "", hasArchive = true)
        val saved = PhoneSchedulePosition(true, PhoneScheduleAnchor(360, 27), PhoneScheduleAnchor(120, 14))
        val screen = PhoneScheduleState(null, saved)
        screen.history.restore(emptyList(), scrolled = false)
        screen.history.restore(listOf(show(180)), scrolled = false)
        assertEquals(saved, screen.position())
        assertTrue(screen.catchUp)
        val rows = listOf(show(240), show(180), show(120))
        screen.history.restore(rows, scrolled = false)
        assertEquals(2, screen.history.list.firstVisibleItemIndex)
        assertEquals(14, screen.history.list.firstVisibleItemScrollOffset)
        assertEquals(saved, screen.position())
        screen.history.reset()
        screen.history.restore(rows, scrolled = false)
        assertEquals(0, screen.history.list.firstVisibleItemIndex)
        screen.live.restore(listOf(show(300), show(360)), scrolled = false)
        assertEquals(1, screen.live.list.firstVisibleItemIndex)
        assertEquals(27, screen.live.list.firstVisibleItemScrollOffset)
    }

    @Test fun aMissingProgramOrManualResetCannotScrollToAnUnrelatedRow() {
        fun show(start: Long) = GuideProgram(start, start + 60, "Program", "", "", hasArchive = true)
        val saved = PhoneSchedulePosition(false, PhoneScheduleAnchor(60, 19), PhoneScheduleAnchor(120, 7))
        val screen = PhoneScheduleState(show(60), saved)
        assertFalse(screen.catchUp)
        screen.live.restore(listOf(show(180), show(240)), scrolled = false)
        assertEquals(0, screen.live.list.firstVisibleItemIndex)
        screen.live.restore(listOf(show(180), show(240)), scrolled = true)
        screen.live.restore(listOf(show(30), show(60)), scrolled = false)
        screen.history.reset()
        screen.history.restore(listOf(show(180), show(120)), scrolled = false)
        assertEquals(PhoneSchedulePosition(false, null, null), screen.position())
    }

    @Test fun repeatedEventsDoNotExtendPauseOrReviveItAfterDeepSleep() {
        val pause = PhoneAudioPause()
        assertEquals(120_000L, pause.update(true, 1_000L))
        assertEquals(1L, pause.update(true, 120_999L))
        assertNull(pause.update(false, 120_999L))
        assertFalse(pause.expired(500_000L))
        assertEquals(120_000L, pause.update(true, 510_000L))
        assertTrue(pause.expired(630_000L))
        // A focus gain might run before a pending timeout on wake.
        assertEquals(0L, pause.update(false, 700_000L))
        assertTrue(pause.expired(700_000L))
    }

    private fun expiredRecording(store: LiveTvStore): PhonePlayback {
        val http = OkHttpClient()
        val login = ProviderLogin("https://test.invalid", "viewer", "example")
        val provider = XtreamProvider(login.address, login.username, login.password, http)
        val guide = PlaylistGuide(LivePlaylist(login), provider, store)
        val channel = LiveChannel(1, "Studio", playlist = guide.key, archiveDays = 1)
        guide.groupLoaded(listOf(channel))
        val recording = GuideProgram(100L, 200L, "Expired", "", "1970-01-01:00-01", hasArchive = true)
        return PhonePlayback(
            context, http, channel, guide, PhonePlaybackOptions(backgroundAudio = true),
            PhonePlaybackUi({}, {}) { error("No picker") }, recording, LiveMultiview(),
        )
    }
}
