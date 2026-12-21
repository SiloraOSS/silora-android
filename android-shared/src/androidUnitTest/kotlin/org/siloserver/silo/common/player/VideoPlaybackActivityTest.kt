package org.siloserver.silo.common.player

import androidx.media3.common.Player
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class VideoPlaybackActivityTest {
    @Test
    fun startupAndEngineReplacementDoNotDependOnMedia3Readiness() {
        assertTrue(videoPlaybackInProgress(null, preparing = true, hasSource = false, failed = false) { false })
        // The outgoing engine can be at EOF with a successor waiting to mount.
        assertTrue(videoPlaybackInProgress(Player.STATE_ENDED, preparing = true, hasSource = true, failed = false) { false })
        for (state in listOf(null, Player.STATE_IDLE, Player.STATE_BUFFERING, Player.STATE_READY)) {
            assertTrue(videoPlaybackInProgress(state, preparing = false, hasSource = true, failed = false) { false })
        }
    }

    @Test
    fun anEndedVideoWaitsOnlyForAnAutomaticSuccessorOrReplacement() {
        fun ended(automatic: Boolean) = videoPlaybackInProgress(
            Player.STATE_ENDED, preparing = false, hasSource = true, failed = false,
        ) { streamEnded -> streamEnded && automatic }
        assertTrue(ended(automatic = true))
        assertFalse(ended(automatic = false))
        assertTrue(videoPlaybackInProgress(Player.STATE_IDLE, preparing = false, hasSource = false, failed = false) { true })
    }

    @Test
    fun exitAndTerminalErrorsReleaseEvenWithStaleEngineState() {
        assertFalse(videoPlaybackInProgress(Player.STATE_READY, preparing = false, hasSource = false, failed = false) { false })
        assertFalse(videoPlaybackInProgress(Player.STATE_IDLE, preparing = true, hasSource = true, failed = true) { true })
    }
}
