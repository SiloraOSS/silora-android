package org.siloserver.silo.updates

import androidx.media3.common.Player
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdatePlaybackTest {
    @Test
    fun durationStartsWithPlaybackAndFollowsRetunesAndMultiviewUntilExit() {
        var now = 0L
        val sessions = PlaybackSessions { now }
        var primary = true
        var tile = false
        val viewer = sessions.track { primary || tile }
        now += TimeUnit.HOURS.toMillis(6)
        val first = sessions.snapshot()
        assertEquals(now, first.durationMillis)
        primary = false
        tile = true
        sessions.refresh()
        primary = true
        tile = false
        now += 1_000
        assertEquals(first.sessionId, sessions.snapshot().sessionId)
        assertEquals(now, sessions.snapshot().durationMillis)
        viewer.close()
        assertEquals(SiloraPlaybackStatus.IDLE, sessions.snapshot().status)
        sessions.track { true }.use {
            assertNotEquals(first.sessionId, sessions.snapshot().sessionId)
            assertEquals(0L, sessions.snapshot().durationMillis)
        }
    }

    @Test
    fun serviceAudioStartsAtItsFirstEventAndOverlappingVideoOwnsAnUnbrokenSession() {
        var now = 500L
        val sessions = PlaybackSessions { now }
        sessions.serviceChanged(true)
        now += 12_000L
        val audio = sessions.snapshot()
        assertEquals(12_000L, audio.durationMillis)
        sessions.track { true }.use {
            sessions.serviceChanged(false)
            now += 1_000L
            assertEquals(audio.copy(durationMillis = 13_000L), sessions.snapshot())
        }
        assertEquals(SiloraPlaybackStatus.UNKNOWN, sessions.snapshot(SiloraPlaybackStatus.UNKNOWN).status)
        sessions.serviceChanged(true)
        assertNotEquals(audio.sessionId, sessions.snapshot().sessionId)
        assertEquals(0L, sessions.snapshot().durationMillis)
    }

    @Test
    fun aRecordingCanBlockInstallsWithoutStartingOrExtendingAViewingSession() {
        var now = 0L
        val sessions = PlaybackSessions { now }
        val first = sessions.trackRecording()
        val second = sessions.trackRecording()
        first.close()
        first.close()
        now = TimeUnit.HOURS.toMillis(8)
        assertTrue(sessions.snapshot().recording)
        assertEquals(SiloraPlaybackStatus.IDLE, sessions.snapshot().status)
        var available = true
        sessions.track { available }.use {
            assertEquals(0L, sessions.snapshot().durationMillis)
            val original = sessions.snapshot().sessionId
            available = false
            sessions.refresh()
            now += 60_000L
            available = true
            sessions.refresh()
            assertNotEquals(original, sessions.snapshot().sessionId)
            second.close()
            assertFalse(sessions.snapshot().recording)
            assertEquals(SiloraPlaybackStatus.PLAYING, sessions.snapshot().status)
            assertEquals(0L, sessions.snapshot().durationMillis)
        }
    }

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
