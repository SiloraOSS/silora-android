package org.siloserver.silo.common.livetv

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
        val sound = LiveMultiviewAudio(primary).also { it.attach(secondary) }
        sound.select(secondary)
        assertFalse(primary.hasAudio)
        assertFalse(secondary.hasAudio)
        sound.select(null)
        sound.select(secondary)
        primary.finishHandoff()
        assertTrue(sound.selected === secondary)
        assertFalse(primary.hasAudio)
        assertTrue(secondary.hasAudio)

        primary.pause()
        assertFalse(secondary.playWhenReady)
        primary.play()
        assertTrue(secondary.playWhenReady)

        sound.select(null)
        assertFalse(primary.hasAudio)
        assertFalse(secondary.hasAudio)
        secondary.finishHandoff()
        assertTrue(primary.hasAudio)
        assertFalse(secondary.hasAudio)
        assertEquals(original, primary.trackSelectionParameters)
        secondary.release()
        sound.remove(secondary)
    }

    @Test fun closingDuringHandoffIgnoresDelayedEventsAndRestoresTheOriginalTrack() = withPlayers { primary, secondary ->
        val original = primary.trackSelectionParameters
        val sound = LiveMultiviewAudio(primary).also { it.attach(secondary) }
        sound.select(secondary)
        secondary.release()
        sound.remove(secondary)
        sound.remove(secondary)
        primary.finishHandoff()
        assertEquals(original, primary.trackSelectionParameters)
    }

    @Test fun delayedSelectionPreparesOnlyTheFinalOwnerImmediatelyBeforeEnablingIt() = withPlayers { primary, second ->
        withPlayers { third, _ ->
            val group = LiveMultiviewAudio(primary)
            group.attach(second)
            group.attach(third)
            val prepared = mutableListOf<ExoPlayer>()
            group.select(second) { prepared.add(second) }
            group.select(third) {
                assertFalse(primary.hasAudio || second.hasAudio || third.hasAudio)
                prepared.add(third)
            }
            assertTrue(prepared.isEmpty())
            primary.finishHandoff()
            assertEquals(listOf(third), prepared)
            assertTrue(third.hasAudio)
            group.select(second) { prepared.add(second) }
            group.select(null)
            third.finishHandoff()
            assertTrue(primary.hasAudio)
            assertEquals(listOf(third), prepared)
            group.select(second) { prepared.add(second) }
            second.release()
            group.remove(second)
            primary.finishHandoff()
            assertTrue(primary.hasAudio)
            assertEquals(listOf(third), prepared)
            third.release()
            group.remove(third)
        }
    }

    @Test fun pauseOrPromotionCancelsPreparationDuringHandoff() = withPlayers { primary, second ->
        val group = LiveMultiviewAudio(primary).also { it.attach(second) }
        var prepares = 0
        group.select(second) { prepares++ }
        primary.pause()
        primary.play()
        primary.finishHandoff()
        assertTrue(second.hasAudio)
        assertEquals(0, prepares)
        group.select(null)
        second.finishHandoff()
        group.select(second) { prepares++ }
        group.preparePromotion(second)
        primary.release()
        group.promote(second)
        assertTrue(second.hasAudio)
        assertEquals(0, prepares)
    }

    @Test fun promotionLeavesTheOriginalSilentAndReleasesItsFocusListener() = withPlayers { primary, secondary ->
        val sound = LiveMultiviewAudio(primary).also { it.attach(secondary) }
        sound.select(secondary)
        primary.finishHandoff()
        sound.preparePromotion(secondary)
        primary.pause()
        assertFalse(primary.hasAudio)
        assertTrue(secondary.hasAudio)
        assertTrue(secondary.playWhenReady)
        primary.release()
        sound.promote(secondary)
        assertTrue(secondary.hasAudio)
    }

    @Test fun onlyTheLastSelectedTileIsAudibleAcrossRemovalAndReplacement() = withPlayers { primary, second ->
        withPlayers { third, fourth ->
            val sound = LiveMultiviewAudio(primary)
            sound.attach(second)
            sound.attach(third)
            sound.attach(fourth)
            sound.select(second)
            sound.select(third)
            primary.finishHandoff()
            assertEquals(listOf(third), listOf(primary, second, third, fourth).filter { it.hasAudio })
            fourth.release()
            sound.remove(fourth)
            assertTrue(third.hasAudio)
            assertFalse(primary.hasAudio)

            // A pending callback on the old owner can be lost on release.
            var prepares = 0
            sound.select(second) { prepares++ }
            third.release()
            sound.remove(third)
            shadowOf(primary.applicationLooper).idle()
            assertEquals(1, prepares)
            assertTrue(second.hasAudio)
            assertFalse(primary.hasAudio)
            second.release()
            sound.remove(second)
            assertTrue(primary.hasAudio)
        }
    }

    @Test fun promotionRebindsSurvivorsAndCancelsAnOldPrimaryHandoff() = withPlayers { primary, second ->
        withPlayers { third, fourth ->
            val sound = LiveMultiviewAudio(primary)
            sound.attach(second)
            sound.attach(third)
            sound.attach(fourth)
            sound.select(third)
            sound.preparePromotion(second)
            primary.release()
            sound.promote(second)
            shadowOf(second.applicationLooper).idle()
            assertEquals(listOf(second), listOf(second, third, fourth).filter { it.hasAudio })

            sound.select(fourth)
            second.finishHandoff()
            assertEquals(listOf(fourth), listOf(second, third, fourth).filter { it.hasAudio })
            second.pause()
            assertFalse(third.playWhenReady)
            assertFalse(fourth.playWhenReady)
            second.play()
            assertTrue(third.playWhenReady)
            assertTrue(fourth.playWhenReady)

            fourth.release()
            sound.remove(fourth)
            assertTrue(second.hasAudio)
            assertFalse(third.hasAudio)
            third.release()
            sound.remove(third)
        }
    }
}
