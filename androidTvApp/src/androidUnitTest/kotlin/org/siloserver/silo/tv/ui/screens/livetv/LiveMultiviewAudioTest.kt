package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.core.app.ApplicationProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@androidx.annotation.OptIn(UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LiveMultiviewAudioTest {
    private val ExoPlayer.hasAudio get() = C.TRACK_TYPE_AUDIO !in trackSelectionParameters.disabledTrackTypes

    private fun withPlayers(test: (ExoPlayer, ExoPlayer) -> Unit) {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val primary = ExoPlayer.Builder(context).build()
        val secondary = ExoPlayer.Builder(context).build()
        try {
            primary.trackSelectionParameters = primary.trackSelectionParameters.buildUpon()
                .setPreferredAudioLanguage("es")
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
            secondary.trackSelectionParameters = secondary.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build()
            primary.play()
            secondary.play()
            test(primary, secondary)
        } finally {
            if (!secondary.isReleased) secondary.release()
            if (!primary.isReleased) primary.release()
        }
    }

    // Media3 processes the selector change, then posts the player message
    // back to the application thread. Neither test player needs real media.
    private fun ExoPlayer.finishHandoff() {
        repeat(2) { shadowOf(playbackLooper).idle() }
        shadowOf(applicationLooper).idle()
    }

    @Test fun switchingBeforeTracksArriveUsesOnlyTheLastSelection() = withPlayers { primary, secondary ->
        val original = primary.trackSelectionParameters
        val sound = LiveMultiviewAudio(primary, secondary)
        sound.select(true)
        assertFalse(primary.hasAudio)
        assertFalse(secondary.hasAudio)
        sound.select(false)
        sound.select(true)
        primary.finishHandoff()
        assertTrue(sound.secondarySelected)
        assertFalse(primary.hasAudio)
        assertTrue(secondary.hasAudio)

        primary.pause()
        assertFalse(secondary.playWhenReady)
        primary.play()
        assertTrue(secondary.playWhenReady)

        sound.select(false)
        assertFalse(primary.hasAudio)
        assertFalse(secondary.hasAudio)
        secondary.finishHandoff()
        assertTrue(primary.hasAudio)
        assertFalse(secondary.hasAudio)
        assertEquals(original, primary.trackSelectionParameters)
        secondary.release()
        sound.close()
    }

    @Test fun closingDuringHandoffIgnoresDelayedEventsAndRestoresTheOriginalTrack() = withPlayers { primary, secondary ->
        val original = primary.trackSelectionParameters
        val sound = LiveMultiviewAudio(primary, secondary)
        sound.select(true)
        secondary.release()
        sound.close()
        sound.close()
        primary.finishHandoff()
        assertEquals(original, primary.trackSelectionParameters)
    }

    @Test fun promotionLeavesTheOriginalSilentAndReleasesItsFocusListener() = withPlayers { primary, secondary ->
        val sound = LiveMultiviewAudio(primary, secondary)
        sound.select(true)
        primary.finishHandoff()
        sound.closeForPromotion()
        sound.close()
        primary.pause()
        assertFalse(primary.hasAudio)
        assertTrue(secondary.hasAudio)
        assertTrue(secondary.playWhenReady)
    }
}
