package org.siloserver.silo.android.ui.screens.livetv

import android.app.Application
import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import androidx.test.core.app.ApplicationProvider
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Test
import org.junit.runner.RunWith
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
