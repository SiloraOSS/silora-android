package org.siloserver.silo.common.livetv

import android.app.Application
import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.TrackGroup
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.FixedTrackSelection
import java.time.Duration
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import org.siloserver.silo.common.player.PlaybackBufferDeviceProfile
import org.siloserver.silo.common.player.PlaybackBufferPolicy

@androidx.annotation.OptIn(UnstableApi::class)
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class LiveLoadControlTest {
    private val budget = 96 * 1024 * 1024
    private val timeline = SinglePeriodTimeline(
        C.TIME_UNSET, false, true, false, null, MediaItem.fromUri("https://live.invalid/channel.ts"),
    )

    private fun params(aheadMs: Int, stallMs: Long? = null, speed: Float = 1f, play: Boolean = true) = LoadControl.Parameters(
        PlayerId.UNSET, timeline, MediaSource.MediaPeriodId(timeline.getUidOfPeriod(0)),
        0L, aheadMs * 1000L, speed, play, stallMs != null, C.TIME_UNSET, stallMs ?: C.TIME_UNSET,
    )

    @Test fun audioOnlyTransitionsRetainASyncSampleWithoutRaisingTheBudget() {
        val size = LiveBufferSize.Default
        val small = 24 * 1024 * 1024
        val normal = LiveLoadControl(size, small, mobile = true)
        val optIn = LiveLoadControl(size, small, mobile = true, retainKeyframe = true)
        assertEquals(normal.byteLimit, optIn.byteLimit)
        assertEquals(0L, optIn.getBackBufferDurationUs(PlayerId.UNSET))
        assertFalse(normal.retainBackBufferFromKeyframe(PlayerId.UNSET))
        assertTrue(optIn.retainBackBufferFromKeyframe(PlayerId.UNSET))
        val group = LiveLoadControl(size, budget, mobile = true, retainKeyframe = true)
        val tile = assertNotNull(group.reserveTile(lowMemory = false, decoderInstances = 2))
        assertTrue(tile.loadControl.retainBackBufferFromKeyframe(PlayerId.UNSET))
        assertFalse(replayLoadControl(small, size).retainBackBufferFromKeyframe(PlayerId.UNSET))
        assertTrue(replayLoadControl(small, size, retainKeyframe = true).retainBackBufferFromKeyframe(PlayerId.UNSET))
    }

    @Test fun selectedDelayStartsAtTuneAndCountsTimeAlreadySpentPreparing() = runTest {
        assertEquals(listOf(0, 1, 2, 3, 4, 5, 10, 15, 20), LivePlaybackBuffer.entries.filterNot { it == LivePlaybackBuffer.Smart }.map { it.seconds })
        for (option in LivePlaybackBuffer.entries) {
            val before = testScheduler.currentTime
            option.awaitStart(SystemClock.elapsedRealtime() - 400)
            assertEquals((option.seconds * 1000L - 400).coerceAtLeast(0), testScheduler.currentTime - before)
        }
        val before = testScheduler.currentTime
        LivePlaybackBuffer.Three.awaitStart(SystemClock.elapsedRealtime() - 4_000)
        assertEquals(before, testScheduler.currentTime)
    }

    @Test fun smartStartsAtFifteenSecondsQueuedOrThreeSecondsFromTune() = runTest {
        val smart = LivePlaybackBuffer.Smart
        assertTrue(smart.awaitStart(SystemClock.elapsedRealtime()) {
            if (testScheduler.currentTime < 1_800L) 14_999L else 15_000L
        })
        assertEquals(1_800L, testScheduler.currentTime)
        assertFalse(smart.awaitStart(SystemClock.elapsedRealtime() - 2_500L) { 12_000L })
        assertEquals(2_300L, testScheduler.currentTime)
    }

    @Test fun fixedDelaysDoNotStartEarlyWithAFullQueue() = runTest {
        assertFalse(LivePlaybackBuffer.Three.awaitStart(SystemClock.elapsedRealtime()) { 18_000L })
        assertEquals(3_000L, testScheduler.currentTime)
        assertFalse(LivePlaybackBuffer.Four.awaitStart(SystemClock.elapsedRealtime()) { 18_000L })
        assertEquals(7_000L, testScheduler.currentTime)
    }

    @Test fun leavingATuneCancelsItsWaitAndTheNextTuneGetsItsOwnClock() = runTest {
        val starts = mutableListOf<Long>()
        fun tune(buffer: LivePlaybackBuffer) = launch {
            buffer.awaitStart(SystemClock.elapsedRealtime())
            starts.add(testScheduler.currentTime)
        }
        val first = tune(LivePlaybackBuffer.Smart)
        delay(2_000)
        assertTrue(starts.isEmpty())
        first.cancel()
        tune(LivePlaybackBuffer.Three)
        delay(2_999)
        assertTrue(starts.isEmpty())
        delay(6_000)
        assertEquals(listOf(5_000L), starts)
    }

    @Test fun localSeekAndRebufferKeepTheirOwnThresholdsAfterStartup() {
        val control = LiveLoadControl(LiveBufferSize.Default, budget)
        control.onPrepared(PlayerId.UNSET)
        assertTrue(control.shouldStartPlayback(params(0)))
        assertFalse(control.shouldStartPlayback(params(999)))
        assertTrue(control.shouldStartPlayback(params(1000)))
        assertFalse(control.shouldStartPlayback(params(1999, 1)))
        assertTrue(control.shouldStartPlayback(params(2000, 1)))
        control.onReleased(PlayerId.UNSET)
    }

    private fun LiveLoadControl.selectTracks(
        audio: Boolean = true, picture: Boolean = true, state: LoadControl.Parameters = params(1_026),
    ) {
        val video = TrackGroup("video", Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build())
        val stereo = TrackGroup("audio", Format.Builder().setSampleMimeType(MimeTypes.AUDIO_AAC).build())
        onTracksSelected(state, TrackGroupArray(video, stereo),
            arrayOf(if (picture) FixedTrackSelection(video, 0) else null, if (audio) FixedTrackSelection(stereo, 0) else null))
    }

    @Test fun carouselAudioUsesTheStartupReserveOnceForAnImmediateRendererRestart() {
        val primary = LiveLoadControl(LiveBufferSize.Default, budget)
        val reservation = assertNotNull(primary.reserveTile(false, 4))
        val tile = reservation.loadControl
        tile.onPrepared(PlayerId.UNSET)
        val bytes = tile.byteLimit
        tile.selectTracks(audio = false)
        tile.requestCarouselAudio(true)
        ShadowSystemClock.advanceBy(Duration.ofMillis(30))
        tile.selectTracks()
        val stall = SystemClock.elapsedRealtime()
        ShadowSystemClock.advanceBy(Duration.ofMillis(55))
        assertTrue(tile.shouldStartPlayback(params(1_026, stall)))
        assertFalse(tile.shouldStartPlayback(params(1_999, stall)))
        assertTrue(tile.shouldStartPlayback(params(2_000, stall)))
        assertEquals(bytes, tile.byteLimit)
        assertEquals(budget, primary.byteLimit + tile.byteLimit)
        tile.onReleased(PlayerId.UNSET)
        reservation.close()
    }

    @Test fun carouselMeasuresRendererReadinessFromTheStartOfTheHandoffStall() {
        val primary = LiveLoadControl(LiveBufferSize.Default, budget)
        val reservation = assertNotNull(primary.reserveTile(false, 4))
        val tile = reservation.loadControl
        tile.onPrepared(PlayerId.UNSET)
        fun restart(beforeStall: Long, afterStall: Long): Boolean {
            tile.requestCarouselAudio(true)
            tile.selectTracks(state = params(1_046))
            ShadowSystemClock.advanceBy(Duration.ofMillis(beforeStall))
            val stall = SystemClock.elapsedRealtime()
            ShadowSystemClock.advanceBy(Duration.ofMillis(afterStall))
            return tile.shouldStartPlayback(params(1_297, stall))
        }
        // Measured switching from AC-3 to AAC on SHIELD. The audio sink
        // became ready 262 ms after selection but only 224 ms into the stall.
        assertTrue(restart(38, 224))
        assertFalse(restart(251, 1))
        assertFalse(restart(38, 251))
        tile.onReleased(PlayerId.UNSET)
        reservation.close()
    }

    @Test fun carouselRequiresASelectionWithAudioAndANewStallWithinBothDeadlines() {
        val primary = LiveLoadControl(LiveBufferSize.Default, budget)
        val reservation = assertNotNull(primary.reserveTile(false, 4))
        val tile = reservation.loadControl
        tile.onPrepared(PlayerId.UNSET)
        fun now() = SystemClock.elapsedRealtime()
        fun request() = tile.requestCarouselAudio(true)
        tile.selectTracks()
        assertFalse(tile.shouldStartPlayback(params(1_500, now())))
        request()
        tile.selectTracks(audio = false)
        assertFalse(tile.shouldStartPlayback(params(1_500, now())))
        request()
        ShadowSystemClock.advanceBy(Duration.ofMillis(300))
        tile.selectTracks()
        assertFalse(tile.shouldStartPlayback(params(1_500, now())))
        request()
        tile.selectTracks()
        val stall = now()
        ShadowSystemClock.advanceBy(Duration.ofMillis(300))
        assertFalse(tile.shouldStartPlayback(params(1_500, stall)))
        request()
        tile.selectTracks(state = params(1_100, now()))
        assertFalse(tile.shouldStartPlayback(params(1_500, now())))
        request()
        tile.selectTracks()
        assertFalse(tile.shouldStartPlayback(params(1_500, now() - 1)))
        request()
        tile.selectTracks()
        assertFalse(tile.shouldStartPlayback(params(1_500, now() + 1)))
        request()
        tile.selectTracks()
        tile.selectTracks(audio = false)
        assertFalse(tile.shouldStartPlayback(params(1_500, now())))
        tile.onReleased(PlayerId.UNSET)
        reservation.close()
    }

    @Test fun carouselLeavesRealStallsPausedPlayersAndNonSecondaryPlayersAlone() {
        for (mobile in listOf(false, true)) {
            val primary = LiveLoadControl(LiveBufferSize.Default, budget, mobile = mobile)
            val reservation = assertNotNull(primary.reserveTile(false, 4))
            val tile = reservation.loadControl
            tile.onPrepared(PlayerId.UNSET)
            fun restart(aheadMs: Int, speed: Float = 1f, play: Boolean = true): Boolean {
                tile.requestCarouselAudio(true)
                tile.selectTracks()
                return tile.shouldStartPlayback(params(aheadMs, SystemClock.elapsedRealtime(), speed, play))
            }
            assertFalse(restart(749))
            assertFalse(tile.shouldStartPlayback(params(1_500, SystemClock.elapsedRealtime())))
            assertFalse(restart(1_100, play = false))
            assertFalse(restart(1_100, speed = 1.1f))
            assertEquals(!mobile, restart(1_000))
            tile.requestCarouselAudio(true)
            tile.selectTracks()
            reservation.promote()
            assertFalse(tile.shouldStartPlayback(params(1_500, SystemClock.elapsedRealtime())))
            assertFalse(restart(1_500))
            tile.onReleased(PlayerId.UNSET)
        }
    }

    @Test fun carouselHandoffRequiresAnUninterruptedRequestAndAPlayingPictureWithReserve() {
        val primary = LiveLoadControl(LiveBufferSize.Default, budget)
        val reservation = assertNotNull(primary.reserveTile(false, 4))
        val tile = reservation.loadControl
        tile.onPrepared(PlayerId.UNSET)
        fun restart() = tile.shouldStartPlayback(params(1_500, SystemClock.elapsedRealtime()))
        for (state in listOf(params(749), params(1_100, play = false), params(1_100, speed = 1.1f))) {
            tile.requestCarouselAudio(true)
            tile.selectTracks(state = state)
            assertFalse(restart())
        }
        tile.requestCarouselAudio(true)
        tile.selectTracks(picture = false)
        assertFalse(restart())
        tile.requestCarouselAudio(true)
        tile.requestCarouselAudio(false)
        tile.selectTracks()
        assertFalse(restart())
        tile.requestCarouselAudio(true)
        tile.selectTracks()
        tile.requestCarouselAudio(false)
        assertFalse(restart())
        tile.requestCarouselAudio(true)
        tile.selectTracks()
        tile.selectTracks()
        assertFalse(restart())
        tile.onReleased(PlayerId.UNSET)
        reservation.close()
    }

    @Test fun carouselCanFinishFillingTheStartupReserveOnlyDuringTheSameImmediateRestart() {
        val primary = LiveLoadControl(LiveBufferSize.Default, budget)
        val reservation = assertNotNull(primary.reserveTile(false, 4))
        val tile = reservation.loadControl
        tile.onPrepared(PlayerId.UNSET)
        fun startHandoff(): Long {
            tile.requestCarouselAudio(true)
            tile.selectTracks(state = params(981))
            val stall = SystemClock.elapsedRealtime()
            assertFalse(tile.shouldStartPlayback(params(980, stall)))
            ShadowSystemClock.advanceBy(Duration.ofMillis(18))
            assertFalse(tile.shouldStartPlayback(params(999, stall)))
            return stall
        }
        val same = startHandoff()
        ShadowSystemClock.advanceBy(Duration.ofMillis(12))
        assertTrue(tile.shouldStartPlayback(params(1_000, same)))
        assertFalse(tile.shouldStartPlayback(params(1_001, same)))

        val expired = startHandoff()
        ShadowSystemClock.advanceBy(Duration.ofMillis(240))
        assertFalse(tile.shouldStartPlayback(params(1_300, expired)))
        val changed = startHandoff()
        assertFalse(tile.shouldStartPlayback(params(1_300, changed + 1)))
        val cancelled = startHandoff()
        tile.requestCarouselAudio(false)
        assertFalse(tile.shouldStartPlayback(params(1_300, cancelled)))
        assertTrue(tile.shouldStartPlayback(params(2_000, cancelled)))
        tile.onReleased(PlayerId.UNSET)
        reservation.close()
    }

    @Test fun memoryLimitStopsLoadingEvenWhileTheStartupTimerRuns() {
        val control = LiveLoadControl(LiveBufferSize.Small, C.DEFAULT_BUFFER_SEGMENT_SIZE)
        control.onPrepared(PlayerId.UNSET)
        val allocator = control.getAllocator(PlayerId.UNSET)
        assertTrue(control.shouldContinueLoading(params(3_000)))
        val allocation = allocator.allocate()
        assertFalse(control.shouldContinueLoading(params(3_000)))
        allocator.release(allocation)
        control.onReleased(PlayerId.UNSET)
    }

    @Test fun multiviewLeavesRewindIntactAndRejectsInsufficientDeviceResources() {
        val remaining = budget - timeshiftBytes(budget)
        val control = LiveLoadControl(LiveBufferSize.Default, remaining)
        assertNull(control.reserveTile(lowMemory = true, decoderInstances = 2))
        for (instances in listOf(null, -1, 0, 1)) {
            assertNull(control.reserveTile(lowMemory = false, decoderInstances = instances))
        }
        assertNull(LiveLoadControl(LiveBufferSize.Default, remaining - 1).reserveTile(false, 2))
        val tile = assertNotNull(control.reserveTile(false, 2))
        assertEquals(24 * 1024 * 1024, tile.primaryBytes)
        assertEquals(budget, tile.primaryBytes + tile.secondaryBytes + timeshiftBytes(budget))
        assertNull(control.reserveTile(false, 2))
        assertNull(tile.loadControl.reserveTile(false, 2))
        tile.close()

        val next = assertNotNull(control.reserveTile(false, 2))
        tile.close()
        assertNull(control.reserveTile(false, 2))
        next.close()
    }

    @Test fun mobileAndTvOnlyOfferThePicturesTheyCanReserve() {
        fun checkCapacity(
            expected: Int,
            decoders: Int?,
            lowRam: Boolean = false,
            pressure: Boolean = false,
            mobile: Boolean = true,
        ) {
            val primary = LiveLoadControl(LiveBufferSize.Default, budget, mobile = mobile)
            assertEquals(expected, primary.tileCapacity(pressure, decoders, lowRam))
            val tiles = List(expected - 1) {
                assertNull(primary.tileLimit(pressure, decoders, 0, lowRam))
                assertNotNull(primary.reserveTile(pressure, decoders, lowRam))
            }
            assertNotNull(primary.tileLimit(pressure, decoders, 0, lowRam))
            assertNull(primary.reserveTile(pressure, decoders, lowRam))
            tiles.forEach { it.close() }
            assertEquals(budget, primary.byteLimit)
        }

        checkCapacity(1, null)
        checkCapacity(1, 1, lowRam = true)
        checkCapacity(1, 4, lowRam = true, mobile = false)
        checkCapacity(1, 4, lowRam = true, pressure = true)
        checkCapacity(1, 4, pressure = true)
        checkCapacity(2, 4, lowRam = true)
        checkCapacity(2, 2)
        checkCapacity(3, 3)
        checkCapacity(4, 16)
    }

    @Test fun addOnlySuggestsDisablingTimeshiftWhenTheNextPictureWouldFitWithoutIt() {
        val rewind = timeshiftBytes(budget)
        val primary = LiveLoadControl(LiveBufferSize.Default, budget - rewind, mobile = true)
        assertNull(primary.tileLimit(false, 4, rewind))
        val second = assertNotNull(primary.reserveTile(false, 4))
        assertEquals(LiveTileLimit.Timeshift, primary.tileLimit(false, 4, rewind))
        assertEquals(LiveTileLimit.BufferMemory, primary.tileLimit(false, 4, 0))
        assertEquals(LiveTileLimit.BufferMemory, primary.tileLimit(false, 4, 24 * 1024 * 1024 - 1))
        assertEquals(LiveTileLimit.Decoders, primary.tileLimit(false, 2, rewind))
        assertEquals(LiveTileLimit.Unknown, primary.tileLimit(false, null, rewind))
        assertEquals(LiveTileLimit.MemoryPressure, primary.tileLimit(true, 4, rewind))
        assertNull(primary.reserveTile(false, 4))
        second.close()
        assertNull(primary.tileLimit(false, 4, rewind))

        val full = LiveLoadControl(LiveBufferSize.Default, budget, mobile = true)
        val extra = List(3) { assertNotNull(full.reserveTile(false, 4)) }
        assertEquals(LiveTileLimit.Maximum, full.tileLimit(false, 4, 0))
        extra.forEach { it.close() }
    }

    @Test fun lowRamPhoneSharesItsActualBudgetOnlyIfQueuedSamplesFitAndRetainsPolicyAfterPromotion() {
        val device = PlaybackBufferDeviceProfile(heapLimitMb = 96, isLowRamDevice = true)
        val bytes = PlaybackBufferPolicy.forConditions(device).targetBufferBytes
        val primary = LiveLoadControl(LiveBufferSize.Default, bytes, mobile = true)
        primary.onPrepared(PlayerId.UNSET)
        val pool = primary.getAllocator(PlayerId.UNSET)
        val queued = List(bytes / 2 / C.DEFAULT_BUFFER_SEGMENT_SIZE) { pool.allocate() }
        val excess = pool.allocate()
        assertEquals(1, primary.tileCapacity(false, 4, lowRamDevice = true))
        assertEquals(LiveTileLimit.BufferMemory, primary.tileLimit(false, 4, 0, lowRamDevice = true))
        assertNull(primary.reserveTile(false, 4, lowRamDevice = true))
        pool.release(excess)
        assertEquals(2, primary.tileCapacity(false, 4, lowRamDevice = true))
        val second = assertNotNull(primary.reserveTile(false, 4, lowRamDevice = true))
        assertEquals(LiveTileLimit.LowRam, primary.tileLimit(false, 4, 0, lowRamDevice = true))
        assertEquals(bytes, second.primaryBytes + second.secondaryBytes)
        assertEquals(bytes / 2, second.primaryBytes)
        assertNull(primary.reserveTile(false, 4, lowRamDevice = true))
        queued.forEach { pool.release(it) }
        primary.onReleased(PlayerId.UNSET)
        second.promote()
        val survivor = second.loadControl
        assertEquals(bytes, survivor.byteLimit)
        assertEquals(2, survivor.tileCapacity(false, 4, lowRamDevice = true))
        val next = assertNotNull(survivor.reserveTile(false, 4, lowRamDevice = true))
        next.close()
        assertEquals(bytes, survivor.byteLimit)
    }

    @Test fun splitRespectsQueuedSamplesAndRestoresTheSurvivingPlayerWithoutReprepare() {
        val segment = C.DEFAULT_BUFFER_SEGMENT_SIZE
        val half = 24 * 1024 * 1024
        val primary = LiveLoadControl(LiveBufferSize.Large, 2 * half + 2 * segment)
        primary.onPrepared(PlayerId.UNSET)
        val pool = primary.getAllocator(PlayerId.UNSET)
        val queued = List(half / segment + 2) { pool.allocate() }
        val excess = pool.allocate()
        assertNull(primary.reserveTile(false, 2))
        pool.release(excess)
        val tile = assertNotNull(primary.reserveTile(false, 2))
        assertEquals(half + 2 * segment, tile.primaryBytes)
        assertEquals(half, tile.secondaryBytes)
        assertFalse(primary.shouldContinueLoading(params(3_000)))
        assertTrue(primary.shouldStartPlayback(params(500, 1)))
        val secondary = tile.loadControl
        secondary.onPrepared(PlayerId.UNSET)
        assertFalse(secondary.shouldContinueLoading(params(30_000)))
        assertTrue(secondary.shouldContinueLoading(params(5_000)))
        secondary.onReleased(PlayerId.UNSET)
        tile.close()
        assertTrue(primary.shouldContinueLoading(params(69_999)))
        assertFalse(primary.shouldContinueLoading(params(70_000)))
        assertFalse(primary.shouldStartPlayback(params(500, 1)))
        queued.forEach { pool.release(it) }
        primary.onReleased(PlayerId.UNSET)
    }

    @Test fun promotedSecondTileCanGrowAgainWithoutReopeningTheStream() {
        val primary = LiveLoadControl(LiveBufferSize.Default, budget / 2)
        primary.onPrepared(PlayerId.UNSET)
        val tile = assertNotNull(primary.reserveTile(false, 2))
        val secondary = tile.loadControl
        secondary.onPrepared(PlayerId.UNSET)
        assertFalse(secondary.shouldStartPlayback(params(50)))
        assertTrue(secondary.shouldStartPlayback(params(1_000)))
        assertTrue(secondary.shouldContinueLoading(params(29_999)))
        assertFalse(secondary.shouldContinueLoading(params(30_000)))
        val pool = secondary.getAllocator(PlayerId.UNSET)
        val queued = List(tile.secondaryBytes / C.DEFAULT_BUFFER_SEGMENT_SIZE) { pool.allocate() }
        assertFalse(secondary.shouldContinueLoading(params(3_000)))
        assertTrue(secondary.shouldStartPlayback(params(500, 1)))
        primary.onReleased(PlayerId.UNSET)
        tile.promote()
        assertFalse(secondary.shouldStartPlayback(params(500, 1)))
        assertTrue(secondary.shouldContinueLoading(params(3_000)))
        assertTrue(secondary.shouldContinueLoading(params(49_999)))
        assertFalse(secondary.shouldContinueLoading(params(50_000)))
        val next = assertNotNull(secondary.reserveTile(false, 2))
        tile.close()
        assertFalse(secondary.shouldContinueLoading(params(3_000)))
        next.close()
        queued.forEach { pool.release(it) }
        secondary.onReleased(PlayerId.UNSET)
    }

    @Test fun capacityRechecksAllQueuesAndDecoderLimitsBeforeEveryAddition() {
        val primary = LiveLoadControl(LiveBufferSize.Default, budget)
        assertEquals(1, primary.tileCapacity(false, null))
        assertEquals(1, primary.tileCapacity(true, 8))
        assertEquals(3, primary.tileCapacity(false, 3))
        assertEquals(4, primary.tileCapacity(false, 16))
        val second = assertNotNull(primary.reserveTile(false, 4))
        val third = assertNotNull(primary.reserveTile(false, 4))
        assertNull(primary.reserveTile(false, 3))
        assertNull(primary.reserveTile(true, 4))
        assertNull(second.loadControl.reserveTile(false, 4))
        second.loadControl.onPrepared(PlayerId.UNSET)
        val pool = second.loadControl.getAllocator(PlayerId.UNSET)
        val queued = List(budget / 4 / C.DEFAULT_BUFFER_SEGMENT_SIZE) { pool.allocate() }
        val extra = pool.allocate()
        assertEquals(3, primary.tileCapacity(false, 4))
        assertNull(primary.reserveTile(false, 4))
        pool.release(extra)
        assertEquals(4, primary.tileCapacity(false, 4))
        val fourth = assertNotNull(primary.reserveTile(false, 4))
        assertNull(primary.reserveTile(false, 8))
        assertEquals(budget / 4, primary.byteLimit)
        for (tile in listOf(second, third, fourth)) assertEquals(budget / 4, tile.secondaryBytes)
        queued.forEach { pool.release(it) }
        second.loadControl.onReleased(PlayerId.UNSET)
        fourth.close()
        third.close()
        second.close()
        assertEquals(budget, primary.byteLimit)
    }

    @Test fun promotedControlRetainsOtherReservationsAndTheirSharedBudget() {
        val primary = LiveLoadControl(LiveBufferSize.Default, budget)
        val second = assertNotNull(primary.reserveTile(false, 4))
        val third = assertNotNull(primary.reserveTile(false, 4))
        val fourth = assertNotNull(primary.reserveTile(false, 4))
        third.promote()
        val next = third.loadControl
        assertEquals(budget / 3, next.byteLimit)
        assertEquals(budget, next.byteLimit + second.secondaryBytes + fourth.secondaryBytes)
        assertNull(next.reserveTile(false, 3))
        val added = assertNotNull(next.reserveTile(false, 4))
        third.close()
        assertEquals(budget / 4, next.byteLimit)
        assertNull(next.reserveTile(false, 4))
        second.promote()
        assertEquals(budget, second.loadControl.byteLimit + fourth.secondaryBytes + added.secondaryBytes)
        fourth.close()
        assertEquals(budget / 2, second.loadControl.byteLimit)
        added.close()
        assertEquals(budget, second.loadControl.byteLimit)
    }

    @Test fun allFourMaximumsWorkIndependentlyOfLiveAndCatchUpStartup() {
        assertEquals(listOf(30, 50, 70, 90), LiveBufferSize.entries.map { it.seconds })
        for (size in LiveBufferSize.entries) {
            val live = LiveLoadControl(size, budget)
            val replay = replayLoadControl(budget, size)
            for (control in listOf(live, replay)) {
                control.onPrepared(PlayerId.UNSET)
                if (control === live) {
                    assertTrue(control.shouldStartPlayback(params(0)))
                } else {
                    assertFalse(control.shouldStartPlayback(params(999)))
                    assertTrue(control.shouldStartPlayback(params(1000)))
                }
                assertTrue(control.shouldContinueLoading(params(size.durationMs - 1)))
                assertFalse(control.shouldContinueLoading(params(size.durationMs)))
                control.onReleased(PlayerId.UNSET)
            }
        }
    }

    @Test fun replayHistoryReservesSpaceForForwardPlaybackAndCapsAtTwoMinutes() {
        val mib = 1024 * 1024
        assertEquals(0, replayHistoryMs(24 * mib))
        assertEquals(46_000, replayHistoryMs(96 * mib))
        assertEquals(120_000, replayHistoryMs(192 * mib))
    }
}
