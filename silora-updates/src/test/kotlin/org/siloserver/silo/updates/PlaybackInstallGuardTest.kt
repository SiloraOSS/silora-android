package org.siloserver.silo.updates

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.TimeUnit

class PlaybackInstallGuardTest {
    private var settings = UpdateSettings(automatic = true)
    private var playback = PlaybackSnapshot(SiloraPlaybackStatus.PLAYING, false, TimeUnit.HOURS.toMillis(6), 1)
    private val reader = object : SiloraPlaybackReader {
        override suspend fun read() = playback.status
        override suspend fun snapshot() = playback
        override suspend fun isRecording() = playback.recording
    }
    private var now = 1000L
    private var warning: PlaybackWarning? = null
    private val warnings = PlaybackWarningController({ warning = it }, { now })
    private val charges = mutableListOf<PlaybackDeferrals>()

    private fun guard(used: Int = 0, retryAfterDeferral: Boolean = false, keptWatching: Boolean = false) = PlaybackInstallGuard(
        reader, settings.method, { settings }, { true }, { false },
        PlaybackDeferrals(used, retryAfterDeferral, keptWatching), charges::add, warnings,
    )

    @Test
    fun defaultsAndSavedChoicesAreIndependentOfTheParentSwitches() {
        assertEquals(6, settings.playbackLimitHours)
        assertEquals(3, settings.maxPlaybackDeferrals)
        val saved = settings.copy(automatic = false, waitUntilPlaybackStops = false, playbackLimitHours = 0, maxPlaybackDeferrals = 1)
        assertEquals(saved, saved.normalized())
        assertEquals(settings, settings.copy(playbackLimitHours = -1, maxPlaybackDeferrals = 22).normalized())
    }

    @Test
    fun threeSilentSkipsProtectTheWholeCheckIncludingItsRetriesThenWarnOnTheFourth() = runBlocking {
        playback = playback.copy(durationMillis = playback.durationMillis - 1)
        repeat(3) { used ->
            assertEquals(UpdateStatus.WAITING_FOR_PLAYBACK, guard(used).block(InstallStage.BEFORE_DOWNLOAD))
            repeat(3) {
                assertEquals(UpdateStatus.WAITING_FOR_PLAYBACK, guard(used + 1, true).block(InstallStage.BEFORE_DOWNLOAD))
            }
        }
        assertEquals((1..3).map { PlaybackDeferrals(it, true) }, charges)
        val last = guard(3)
        warnings.attach().use {
            assertNull(last.block(InstallStage.BEFORE_DOWNLOAD))
            assertNull(warning)
            val pending = async(start = CoroutineStart.UNDISPATCHED) { last.block(InstallStage.VERIFIED) }
            val shown = checkNotNull(warning)
            assertEquals(0, shown.deferralsRemaining)
            warnings.respond(shown.id, defer = true)
            assertFalse(pending.isCompleted)
            warnings.respond(shown.id, defer = false)
            assertNull(pending.await())
            assertNull(last.block(InstallStage.COMMIT))
        }
        playback = playback.copy(status = SiloraPlaybackStatus.IDLE)
        assertNull(guard(3, true).block(InstallStage.BEFORE_DOWNLOAD))
    }

    @Test
    fun sixHoursOffersOneChargeAndKeepWatchingCancelsEarlyRetries() = runBlocking {
        warnings.attach().use {
            for (method in InstallMethod.entries) {
                settings = settings.copy(method = method)
                val attempt = guard(1)
                assertNull(attempt.block(InstallStage.BEFORE_DOWNLOAD))
                assertNull(warning)
                val pending = async(start = CoroutineStart.UNDISPATCHED) { attempt.block(InstallStage.VERIFIED) }
                val shown = checkNotNull(warning)
                assertEquals(60, shown.secondsRemaining)
                assertEquals(2, shown.deferralsRemaining)
                warnings.respond(shown.id - 1, defer = false)
                warnings.respond(shown.id, defer = true)
                warnings.respond(shown.id, defer = false)
                val block = checkNotNull(pending.await())
                assertEquals(UpdateStatus.WAITING_FOR_PLAYBACK, block)
                assertFalse(attempt.shouldRetry(block))
                assertNull(warning)
            }
        }
        assertEquals(List(2) { PlaybackDeferrals(2, true, true) }, charges)
        playback = playback.copy(status = SiloraPlaybackStatus.IDLE)
        val interruptedRetry = guard(2, retryAfterDeferral = true, keptWatching = true)
        assertEquals(UpdateStatus.WAITING_FOR_PLAYBACK, interruptedRetry.block(InstallStage.BEFORE_DOWNLOAD))
        assertNull(guard(2).block(InstallStage.BEFORE_DOWNLOAD))
    }

    @Test
    fun countdownExpiryApprovesOnlyTheWarnedSessionAndNeverAnActiveRecording() = runBlocking {
        settings = settings.copy(maxPlaybackDeferrals = 0)
        val attempt = guard()
        warnings.attach().use {
            val pending = async(start = CoroutineStart.UNDISPATCHED) { attempt.block(InstallStage.VERIFIED) }
            val shown = checkNotNull(warning)
            assertNull(shown.deferralsRemaining)
            now += 60_000L
            warnings.respond(shown.id, defer = true)
            assertNull(withTimeout(5_000) { pending.await() })
            assertNull(warning)
            assertNull(attempt.block(InstallStage.COMMIT))
            playback = playback.copy(sessionId = 2)
            assertEquals(UpdateStatus.WAITING_FOR_PLAYBACK, attempt.block(InstallStage.COMMIT))
            playback = playback.copy(sessionId = 1, recording = true)
            assertEquals(UpdateStatus.WAITING_FOR_PLAYBACK, attempt.block(InstallStage.COMMIT))
        }
        assertTrue(charges.isEmpty())
    }

    @Test
    fun disabledTimeLimitAndUnlimitedDeferralsAllowIndefinitePlayback() = runBlocking {
        settings = settings.copy(playbackLimitHours = 0, maxPlaybackDeferrals = 0)
        assertEquals(UpdateStatus.WAITING_FOR_PLAYBACK, guard(4).block(InstallStage.BEFORE_DOWNLOAD))
        settings = settings.copy(maxPlaybackDeferrals = 4)
        assertNull(guard(4).block(InstallStage.BEFORE_DOWNLOAD))
        assertEquals(listOf(PlaybackDeferrals(4, true)), charges)
    }

    @Test
    fun recordingAndUnknownPlaybackNeverSpendOrBypassTheLimit() = runBlocking {
        playback = playback.copy(status = SiloraPlaybackStatus.UNKNOWN)
        assertEquals(UpdateStatus.WAITING_FOR_PLAYBACK, guard(3).block(InstallStage.BEFORE_DOWNLOAD))
        playback = playback.copy(status = SiloraPlaybackStatus.PLAYING, recording = true)
        for (wait in listOf(true, false)) {
            settings = settings.copy(waitUntilPlaybackStops = wait)
            assertEquals(UpdateStatus.WAITING_FOR_PLAYBACK, guard(3).block(InstallStage.BEFORE_DOWNLOAD))
        }
        playback = playback.copy(recording = false)
        assertNull(guard(3).block(InstallStage.COMMIT))
        assertTrue(charges.isEmpty())
    }

    @Test
    fun noVisibleHostLosingTheHostAndWorkerCancellationCannotApprovePlayback() = runBlocking {
        val attempt = guard()
        assertEquals(UpdateStatus.WAITING_FOR_PLAYBACK, attempt.block(InstallStage.VERIFIED))
        val host = warnings.attach()
        val pending = async(start = CoroutineStart.UNDISPATCHED) { attempt.block(InstallStage.VERIFIED) }
        val stale = checkNotNull(warning)
        host.close()
        assertEquals(UpdateStatus.WAITING_FOR_PLAYBACK, pending.await())
        assertNull(warning)
        warnings.attach().use {
            val next = async(start = CoroutineStart.UNDISPATCHED) { guard().block(InstallStage.VERIFIED) }
            warnings.respond(stale.id, defer = false)
            assertFalse(next.isCompleted)
            next.cancelAndJoin()
            assertNull(warning)
        }
        assertTrue(charges.isEmpty())
    }
}
