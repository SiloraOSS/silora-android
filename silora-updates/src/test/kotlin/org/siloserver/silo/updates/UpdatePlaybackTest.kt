package org.siloserver.silo.updates

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatePlaybackTest {
    @Test
    fun liveTvStartingDuringASessionReadHidesAnOpenOfferUntilRelease() {
        val offer = UpdatePrompt.UPDATE_AVAILABLE
        fun status() = SiloraMediaSession.status(Player.STATE_IDLE, false)
        assertFalse(UpdatePlayback.isActive())
        assertEquals(offer, offer.forPlayback(null, status()))

        var unavailable = false
        UpdatePlayback.track { !unavailable }.use {
            assertEquals(SiloraPlaybackStatus.PLAYING, status())
            assertNull(offer.forPlayback(offer, status()))
            unavailable = true
            assertEquals(SiloraPlaybackStatus.IDLE, status())
            unavailable = false
            assertEquals(SiloraPlaybackStatus.PLAYING, status())
        }
        assertEquals(offer, offer.forPlayback(null, status()))
    }

    @Test
    fun overlappingScreensHaveIndependentIdempotentRegistrations() {
        val active = { true }
        UpdatePlayback.track(active).use { outgoing ->
            UpdatePlayback.track(active).use {
                outgoing.close()
                outgoing.close()
                assertTrue(UpdatePlayback.isActive())
                assertEquals(SiloraPlaybackStatus.PLAYING, SiloraMediaSession.status(Player.STATE_READY, false))
                assertEquals(SiloraPlaybackStatus.PLAYING, SiloraMediaSession.status(Player.STATE_BUFFERING, false))
            }
            assertFalse(UpdatePlayback.isActive())
        }
        assertEquals(SiloraPlaybackStatus.IDLE, SiloraMediaSession.status(Player.STATE_READY, false))
    }
}
