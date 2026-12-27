package org.siloserver.silo.common.livetv

import android.app.Application
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.StuckPlayerException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import java.lang.reflect.Proxy
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@UnstableApi
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class ReplaySessionTest {
    private val decode = PlaybackException("decode", null, PlaybackException.ERROR_CODE_DECODING_FAILED)
    private val timeout = PlaybackException("timeout", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT)

    @Test fun reconnectUsesTheLastGoodClockAndOnlySkipsTwiceEvenIfReadyFires() = runTest {
        Recording(this, start = 0L).use { recording ->
            val session = recording.session
            session.onSeek(604_500)
            recording.local = 605_000
            advanceTimeBy(501)
            recording.local = 392_605 // 6:32.605 on the program clock instead of 10:05
            advanceTimeBy(501)
            session.onError(true, decode)
            assertEquals(605_000L, session.recoveryPositionMs)
            assertEquals(listOf(0L), recording.opens)
            recording.reconnect()
            session.onError(false, decode)
            assertTrue(session.onReady())
            session.onError(true, decode)
            session.onError(false, decode)
            assertEquals(listOf(0L, 605_000L, 635_000L, 665_000L), recording.opens)
            assertEquals(2, recording.events.count { it == ReplayEvent.Skipping })
            assertIs<ReplayEvent.Interrupted>(recording.events.last())
        }
    }

    @Test fun transientFailureDuringReconnectRetriesWholeRecordingWithoutSkipping() = runTest {
        Recording(this).use { recording ->
            recording.session.onError(true, decode)
            recording.reconnect()
            recording.session.onError(false, timeout)
            recording.session.onError(false, timeout)
            assertEquals(listOf(605_000L, 605_000L, 605_000L), recording.opens)
            assertEquals(0L, recording.window.startMs)
            assertIs<ReplayEvent.Interrupted>(recording.events.last())
        }
    }

    @Test fun reconnectCanGetStuckOnTheSameDecodedFrameBeforeReady() = runTest {
        val stuck = PlaybackException(
            "stall", StuckPlayerException(StuckPlayerException.STUCK_BUFFERING_NOT_LOADING, 4_000),
            PlaybackException.ERROR_CODE_FAILED_RUNTIME_CHECK,
        )
        Recording(this, start = 634_402).use { recording ->
            recording.session.onError(true, decode)
            recording.reconnect()
            recording.session.onError(true, stuck)
            assertEquals(ReplayEvent.Skipping, recording.events.last())
            assertEquals(listOf(634_402L, 634_402L, 664_402L), recording.opens)
        }
        Recording(this).use { recording ->
            recording.session.onError(true, decode)
            recording.reconnect()
            recording.session.onError(false, stuck)
            assertEquals(listOf(605_000L, 605_000L, 605_000L), recording.opens)
        }
    }

    @Test fun deliberateRewindDisarmsTheAutomaticSteps() = runTest {
        Recording(this).use { recording ->
            recording.session.onError(true, decode)
            recording.reconnect()
            recording.session.seek(123_000)
            recording.session.onReady()
            recording.session.onError(true, decode)
            assertEquals(listOf(605_000L, 605_000L, 123_000L), recording.opens)
            assertEquals(123_000L, recording.session.recoveryPositionMs)
            assertIs<ReplayEvent.Interrupted>(recording.events.last())
        }
    }

    @Test fun onlyAnExplicitSeekToLiveUsesTheSeekCallback() = runTest {
        val now = clockSeconds()
        val show = GuideProgram(now - 180, now + 1620, "News", "", "2026-12-26:16-00")
        Recording(this, start = 0L, show = show).use { recording ->
            var returns = 0
            recording.session.seek(90_000L) { returns++ }
            assertEquals(0, returns)
            recording.session.seek(179_999L) { returns++ }
            assertEquals(1, returns)
            assertTrue(recording.events.isEmpty())
            assertEquals(listOf(0L, 90_000L), recording.opens)
        }
        Recording(this, start = 0L, show = show).use { recording ->
            recording.session.seek(179_999L)
            assertEquals(ReplayEvent.Live, recording.events.single())
        }
        Recording(this, start = 0L, show = show).use { recording ->
            recording.local = 179_999L
            recording.session.onEnded(played = true)
            assertEquals(ReplayEvent.Live, recording.events.single())
        }
    }

    @Test fun lastFractionOfASecondStillCountsAsTheEndOfACompletedShow() = runTest {
        Recording(this, start = 0L).use { recording ->
            recording.session.onSeek(3_598_700)
            recording.local = 3_599_050
            recording.session.onError(true, decode)
            assertEquals(ReplayEvent.Next, recording.events.single())
        }
    }

    @Test fun repeatedParserErrorStopsAtOneMinuteUntilTheViewerSelectsReconnectAgain() = runTest {
        val parser = PlaybackException("parse", null, PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED)
        Recording(this, start = 0L).use { recording ->
            recording.session.onSeek(271_201)
            recording.local = 271_201
            recording.session.onError(true, parser)
            recording.reconnect()
            repeat(3) { recording.session.onError(false, parser) }
            assertEquals(listOf(0L, 271_201L, 301_201L, 331_201L), recording.opens)
            assertEquals(300_000L, recording.window.startMs)
            recording.reconnect()
            recording.session.onError(false, parser)
            assertEquals(361_201L, recording.opens.last())
            assertEquals(360_000L, recording.window.startMs)
        }
    }

    @Test fun sustainedPlaybackEndsThePreviousReconnectAttempt() = runTest {
        Recording(this, start = 0L).use { recording ->
            recording.session.onSeek(605_000)
            recording.local = 605_000
            recording.session.onError(true, decode)
            recording.reconnect()
            recording.session.onReady()
            repeat(12) {
                recording.local += 500
                advanceTimeBy(501)
            }
            recording.session.onError(true, decode)
            assertEquals(611_000L, recording.session.recoveryPositionMs)
            assertIs<ReplayEvent.Interrupted>(recording.events.last())
            assertEquals(listOf(0L, 605_000L), recording.opens)
        }
    }

    // Use real archive source construction and transport ownership, but never
    // start a loader. Drive the exact order of player callbacks under test.
    private class Recording(
        scope: CoroutineScope,
        start: Long = 605_000L,
        show: GuideProgram = GuideProgram(100, 3700, "Test", "", "2026-12-17:21-35"),
    ) : AutoCloseable {
        private val http = OkHttpClient()
        private val provider = XtreamProvider("https://test.invalid", "user", "test", http)
        private val tune = LiveTune(scope, LiveMultiview<AutoCloseable>()) {}
        val events = mutableListOf<ReplayEvent>()
        val opens = mutableListOf<Long>()
        var window = ReplayWindow()
        var local = 0L
        private val player = Proxy.newProxyInstance(
            ExoPlayer::class.java.classLoader, arrayOf(ExoPlayer::class.java),
        ) { _, method, args ->
            when (method.name) {
                "isPlaying", "isCurrentMediaItemSeekable", "getPlayWhenReady" -> true
                "getPlaybackState" -> Player.STATE_READY
                "getCurrentPosition", "getBufferedPosition" -> local
                "getDuration" -> 3_600_000L - window.startMs
                "setMediaSource" -> {
                    local = args[1] as Long
                    opens.add(window.position(local))
                }
                "prepare" -> Unit
                else -> error(method.name)
            }
        } as ExoPlayer
        val session = ReplaySession(
            scope, player, tune, ReplayRequest(show, start), 0, null, null, null, { true }, { false },
            source = { next, now ->
                assertNull(tune.transport)
                window = next
                ReplayMedia(http, provider, LiveChannel(1, "Test"), show, next, now, null, MediaItem.fromUri(channelUri))
            },
            onEvent = { events.add(it) },
        ).apply {
            start()
            onReady()
        }

        fun reconnect() = checkNotNull(assertIs<ReplayEvent.Interrupted>(events.last()).reconnect).invoke()

        override fun close() {
            session.close()
            tune.close()
        }
    }
}
