package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import android.content.Context
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.core.view.allViews
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.SilenceMediaSource
import androidx.media3.ui.PlayerView
import androidx.test.core.app.ApplicationProvider
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.time.Duration
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLog
import org.siloserver.silo.common.livetv.ChannelTrace
import org.siloserver.silo.common.livetv.GuideListings
import org.siloserver.silo.common.livetv.GuideProgram
import org.siloserver.silo.common.livetv.GuideSchedules
import org.siloserver.silo.common.livetv.LiveBufferSize
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveForwardSkip
import org.siloserver.silo.common.livetv.LivePlaybackBuffer
import org.siloserver.silo.common.livetv.LivePlaybackDelay
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.ProgramSeekRange
import org.siloserver.silo.common.livetv.ProgramSeekSource
import org.siloserver.silo.common.livetv.ReplayMedia
import org.siloserver.silo.common.livetv.ReplayPreloadLimit
import org.siloserver.silo.common.livetv.ReplayPreloader
import org.siloserver.silo.common.livetv.ReplayRequest
import org.siloserver.silo.common.livetv.ReplayWindow
import org.siloserver.silo.common.livetv.XtreamProvider
import org.siloserver.silo.common.livetv.clockSeconds
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier
import org.siloserver.silo.tv.BuildConfig
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.data.preferences.LiveTvShortcutAction
import org.siloserver.silo.tv.data.preferences.TvRemoteButton
import org.siloserver.silo.updates.SiloraMediaSession
import org.siloserver.silo.updates.UpdatePlayback

// Count actual HTTP requests, including any retries hidden inside the media loader.
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land-television-mdpi")
class LiveRecoveryPlayerTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @androidx.annotation.OptIn(UnstableApi::class)
    @Composable
    private fun LiveControls(
        now: Long,
        programs: List<GuideProgram>,
        banner: LiveBannerState,
        delay: LivePlaybackDelay,
        oldestLocalMs: Long? = null,
        replay: GuideProgram? = null,
        onLive: () -> Unit = {},
        onRecord: (() -> Unit)? = null,
        onProgramSeek: (ProgramSeekRange, Long) -> Unit = { _, _ -> },
    ) {
        NowPlayingBanner(
            LiveChannel(1, "Test"), null, GuideListings(programs, null), programs,
            null, 24f, true, true, banner, rememberScrollState(), emptyList(), {}, 3, replay, delay, {},
            timeshift = null, hlsRewind = false, adaptiveBuffering = true, forwardSkip = LiveForwardSkip.Thirty,
            showAudioCodec = false, onLocalSeek = { _, _ -> },
            programRange = { ProgramSeekRange(it, now * 1000, oldestLocalMs, 3, adaptiveDelayMs = delay.adaptiveMs) },
            onProgramSeek = onProgramSeek, window = ReplayWindow(), onSeek = {}, onReconnect = null,
            bufferedSeek = { false }, onNextProgram = {}, onLive = onLive, onRecord = onRecord,
        )
    }

    @Test fun previousProgramRechecksAtThePlaybackBoundaryUnlessTimeshiftHasTheStart() {
        val now = clockSeconds()
        val earlier = GuideProgram(now - 1845, now - 45, "Earlier", "", "2026-12-18:16-00")
        val current = GuideProgram(earlier.end, now + 1755, "News", "")
        val banner = LiveBannerState().apply { panel = LiveBanner.Controls }
        var delay by mutableStateOf(LivePlaybackDelay(adaptiveMs = 90_000))
        var previous by mutableStateOf(earlier.copy(archiveStart = null))
        var oldest by mutableStateOf((now - 120) * 1000)
        ui.setContent { LiveControls(now, listOf(previous, current), banner, delay, oldest) }
        val button = ui.onNode(hasContentDescription(ui.activity.getString(R.string.live_tv_previous_program)))
        ui.runOnIdle {
            assertNull(banner.previousArchiveAt)
            delay = LivePlaybackDelay()
        }
        button.assertIsNotEnabled()
        ui.runOnIdle {
            assertEquals(earlier.start, banner.previousArchiveAt)
            previous = earlier
        }
        button.assertIsEnabled()
        ui.runOnIdle {
            assertEquals(earlier.start, banner.previousArchiveAt)
            previous = earlier.copy(archiveStart = null)
            oldest = earlier.start * 1000
        }
        button.assertIsEnabled()
        ui.runOnIdle { assertNull(banner.previousArchiveAt) }
    }

    @Test fun replayShowsUpNextAndCanReturnToAnUnconfirmedShowAfterPrevious() {
        val now = clockSeconds()
        val earlier = GuideProgram(now - 7320, now - 3720, "Earlier", "", "2026-12-23:15-00", true)
        val show = GuideProgram(earlier.end, now - 120, "Weeknight", "", "2026-12-23:16-00")
        val current = GuideProgram(show.end, now + 3480, "Current", "", "2026-12-23:17-00")
        val banner = LiveBannerState().apply { panel = LiveBanner.Controls }
        var replay by mutableStateOf(show)
        ui.setContent {
            LiveControls(now, listOf(earlier, show, current), banner, LivePlaybackDelay(), replay = replay) { range, offset ->
                assertEquals(0L, offset)
                assertEquals(ProgramSeekSource.Archive, range.sourceForJump(offset))
                replay = range.program
            }
        }
        val previous = ui.activity.getString(R.string.live_tv_previous_program)
        val next = ui.activity.getString(R.string.live_tv_next_program)
        ui.onNode(hasContentDescription(previous)).assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
        ui.onNodeWithText("Earlier").assertExists()
        ui.onNodeWithText("· Weeknight", substring = true).assertExists()
        ui.runOnIdle { banner.panel = LiveBanner.ReplayInfo }
        ui.onNodeWithText("· Weeknight", substring = true).assertExists()
        ui.runOnIdle { banner.panel = LiveBanner.Controls }
        ui.onNode(hasContentDescription(next)).assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
        ui.onNodeWithText("Weeknight").assertExists()
        ui.onNodeWithText("· Current", substring = true).assertExists()
    }

    @Test fun goLiveAfterRestartKeepsTheExpandedBannerThroughoutTheRetune() {
        val now = clockSeconds()
        val show = GuideProgram(now - 1800, now + 1800, "News", "Compact description", "2026-12-26:16-00", true)
        var replay by mutableStateOf<ReplayRequest?>(null)
        var banner by mutableStateOf(LiveBannerState().apply { panel = LiveBanner.Controls })
        ui.setContent {
            LiveControls(now, listOf(show), banner, LivePlaybackDelay(), replay = replay?.program,
                onProgramSeek = { range, offset ->
                    val request = ReplayRequest(range.program, offset)
                    banner = banner.forPlaybackChange(replay, request)
                    replay = request
                },
                onLive = {
                    banner = banner.forPlaybackChange(replay, null, goLive = true)
                    replay = null
                })
        }
        val restart = ui.onNode(hasContentDescription("Restart"))
        restart.assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
        val catchUp = ui.runOnIdle {
            assertEquals(show, replay?.program)
            assertEquals(LiveBanner.Info, banner.forPlaybackChange(replay, null).panel)
            banner.panel = LiveBanner.Controls
            banner
        }
        val goLive = ui.onNode(hasContentDescription("Go live"))
        goLive.performSemanticsAction(SemanticsActions.RequestFocus)
        goLive.assertIsFocused()
        val top = restart.fetchSemanticsNode().boundsInRoot.top
        ui.mainClock.autoAdvance = false
        try {
            goLive.performSemanticsAction(SemanticsActions.OnClick)
            repeat(20) {
                ui.mainClock.advanceTimeByFrame()
                // Replacing the banner restarts its fade even if the final panel is correct.
                assertSame(catchUp, banner)
                assertEquals(LiveBanner.Controls, banner.panel)
                assertEquals(top, restart.fetchSemanticsNode().boundsInRoot.top, 1f)
                ui.onNodeWithText("Compact description").assertDoesNotExist()
            }
        } finally {
            ui.mainClock.autoAdvance = true
        }
        ui.onNodeWithText("LIVE").assertExists()
        goLive.assertDoesNotExist()
        ui.runOnIdle {
            assertNull(replay)
            assertEquals(LiveControl.PlayPause, banner.control)
        }
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    @Test fun confirmingCatchUpSeekToLiveKeepsControlsThroughTuningAndUntilTimeout() {
        val context = ui.activity
        val store = LiveTvStore(context.getSharedPreferences("seek-to-live", 0), context.filesDir,
            "server", "test", "profile", DefaultIdentityTransitionBarrier(), 0)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val release = CountDownLatch(1)
        server.createContext("/") { exchange -> exchange.use { release.await(15, TimeUnit.SECONDS) } }
        server.start()
        try {
            val provider = XtreamProvider("http://127.0.0.1:${server.address.port}", "test", "test", liveTvHttpClient())
            val schedules = GuideSchedules(provider, store)
            val now = clockSeconds()
            val show = GuideProgram(now - 180, now + 1620, "News", "", "2026-12-26:16-00", true)
            var replay by mutableStateOf<ReplayRequest?>(ReplayRequest(show))
            val original = LiveBannerState().apply { panel = LiveBanner.Controls }
            var banner by mutableStateOf(original)
            var visible by mutableStateOf(true)
            ui.setContent {
                if (visible) LiveChannelPlayer(
                    provider, LiveChannel(1, "Test"), null, schedules, true, banner, emptyList(),
                    {}, {}, Modifier, 3, false, LiveBufferSize.Default, LivePlaybackBuffer.None,
                    false, replay, { error("Changed program") }, { keepControls ->
                        banner = banner.forPlaybackChange(replay, null, keepControls)
                        replay = null
                    }, onStep = {},
                )
            }
            // Supply a seekable timeline without depending on a provider or a video decoder.
            fun startPlayback() {
                val engine = ui.runOnIdle {
                    val view = context.window.decorView.allViews.filterIsInstance<PlayerView>().single()
                    (view.player as ExoPlayer).apply {
                        setMediaSource(SilenceMediaSource.Factory().setDurationUs(180_000_000L).createMediaSource())
                        prepare()
                    }
                }
                ui.waitUntil(5_000) {
                    shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(10))
                    ui.runOnUiThread {
                        engine.playerError?.let { throw it }
                        engine.isCurrentMediaItemSeekable && engine.isPlaying
                    }
                }
            }
            fun press(code: Int) = ui.runOnIdle {
                context.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
                context.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
            }
            startPlayback()
            press(KeyEvent.KEYCODE_DPAD_UP)
            repeat(18) { press(KeyEvent.KEYCODE_DPAD_RIGHT) }
            ui.runOnIdle { assertEquals(179_999L, banner.seekTarget) }
            press(KeyEvent.KEYCODE_DPAD_CENTER)
            ui.runOnIdle {
                assertNull(replay)
                assertEquals(LiveBanner.Controls, banner.panel)
                assertSame(original, banner)
                assertNull(banner.seekTarget)
            }
            ui.mainClock.advanceTimeBy(6_000)
            ui.onNodeWithText("LIVE").assertExists()
            ui.onNode(hasContentDescription("Restart")).assertExists()
            startPlayback()
            ui.onNode(hasContentDescription("Pause")).assertIsFocused()
            ui.mainClock.advanceTimeBy(4_000)
            ui.runOnIdle { assertEquals(LiveBanner.Controls, banner.panel) }
            ui.mainClock.advanceTimeBy(1_200)
            ui.runOnIdle {
                assertEquals(LiveBanner.Hidden, banner.panel)
                visible = false
            }
            ui.waitForIdle()
        } finally {
            release.countDown()
            server.stop(0)
        }
    }

    @Test fun liveControlsIgnoreAutomaticDelayEvenBeyondTheForwardInterval() {
        val now = clockSeconds()
        val show = GuideProgram(now - 1800, now + 1800, "News", "", "2026-12-16:16-00")
        val banner = LiveBannerState().apply { panel = LiveBanner.Controls }
        var delay by mutableStateOf(LivePlaybackDelay(adaptiveMs = 90_000))
        var recordings = 0
        var liveReturns = 0
        var configured by mutableStateOf(false)
        ui.setContent {
            LiveControls(now, listOf(show), banner, delay,
                onLive = {
                    liveReturns++
                    delay = delay.afterSeek(0, 0)
                },
                onRecord = if (configured) ({ recordings++ }) else null,
            )
        }
        val status = ui.onNodeWithText("LIVE")
        val goLive = ui.onNode(hasText("Go live") and hasContentDescription("Go live"))
        val record = ui.onNode(hasText("Record") and hasContentDescription("Record"))
        val forward = ui.onNode(hasContentDescription(ui.activity.getString(R.string.live_tv_forward, 30)))
        val behind = ui.onNodeWithText(ui.activity.getString(R.string.live_tv_behind_live, "00:15"))
        status.assertExists()
        goLive.assertDoesNotExist()
        ui.onNodeWithText("Record").assertDoesNotExist()
        forward.assertIsNotEnabled()
        ui.runOnIdle { configured = true }
        record.assertIsEnabled()
        ui.runOnIdle { delay = delay.afterSeek(15_000, 0) }
        behind.assertExists()
        status.assertDoesNotExist()
        forward.assertIsEnabled()
        record.performSemanticsAction(SemanticsActions.OnClick)
        ui.runOnIdle {
            assertEquals(1, recordings)
            assertEquals(0, liveReturns)
        }
        goLive.assertIsEnabled().performSemanticsAction(SemanticsActions.OnClick)
        behind.assertDoesNotExist()
        status.assertExists()
        goLive.assertDoesNotExist()
        forward.assertIsNotEnabled()
        ui.runOnIdle { assertEquals(1, liveReturns) }
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    @Test fun rejectedPreloadMakesOneRequestAndLeavesNormalHandoffAvailable() {
        val requests = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/timeshift/") { exchange ->
            exchange.use {
                requests.incrementAndGet()
                it.sendResponseHeaders(503, -1)
            }
        }
        server.start()
        val loader = ReplayPreloader(ui.activity.lifecycleScope)
        try {
            val provider = XtreamProvider("http://127.0.0.1:${server.address.port}", "test", "test", liveTvHttpClient())
            val now = clockSeconds()
            val next = GuideProgram(now - 7200, now - 3600, "Next", "", "2026-12-16:09-00", true)
            val trace = checkNotNull(ChannelTrace.create(live = false, debugLogging = true, nerdStatistics = false))
            val media = ReplayMedia(liveTvHttpClient(), provider, LiveChannel(1, "Test"), next, ReplayWindow(), now,
                trace, MediaItem.fromUri("https://live.invalid/channel.ts"), ReplayPreloadLimit(1024 * 1024))
            ui.runOnIdle { loader.prepare(ui.activity, media, tvPlaybackBudget(ui.activity), LiveBufferSize.Default) }
            ui.waitUntil(5_000) {
                // Media3 polls preload failures on its own Android looper.
                if (trace.lastFailure != null) shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(110))
                ShadowLog.getLogsForTag("SiloraReplay").any { it.msg == "preload failed" }
            }
            ui.runOnIdle {
                val request = ReplayRequest(next)
                loader.continueWith(request, 1)
                assertNull(loader.take(request))
            }
            assertEquals("HTTP 503", trace.lastFailure)
            assertEquals(1, requests.get())
        } finally {
            ui.runOnIdle { loader.cancel("exit") }
            server.stop(0)
        }
    }

    @Test fun reconnectIsFocusedAfterFailedArchiveFallbackAndOneOkReopensTheSavedMinute() {
        val paths = ConcurrentLinkedQueue<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/timeshift/") { exchange ->
            exchange.use {
                paths.add(it.requestURI.path)
                it.sendResponseHeaders(404, -1)
            }
        }
        server.start()
        try {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val store = LiveTvStore(context.getSharedPreferences("replay-reconnect", 0), context.filesDir,
                "server", "test", "profile", DefaultIdentityTransitionBarrier(), 0)
            val provider = XtreamProvider("http://127.0.0.1:${server.address.port}", "test", "test", liveTvHttpClient())
            val schedules = GuideSchedules(provider, store)
            val program = GuideProgram(0, 3600, "Replay", "", "1970-01-01:00-00", hasArchive = true)
            val replay = ReplayRequest(program, 1_074_622L)
            val banner = LiveBannerState().apply { hide() }
            val visible = mutableStateOf(true)
            ui.setContent {
                if (visible.value) LiveChannelPlayer(
                    provider, LiveChannel(1, "Test"), null, schedules, true, banner, emptyList(),
                    {}, {}, Modifier, 1, false, LiveBufferSize.Default, LivePlaybackBuffer.Three,
                    false, replay, { error("Changed program") }, { error("Switched to live") }, onStep = {},
                )
            }
            val reconnect = hasContentDescription(context.getString(R.string.live_tv_reconnect))
            fun pressOk() = ui.runOnIdle {
                ui.activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER))
                ui.activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER))
            }
            ui.waitUntil(15_000) {
                ui.mainClock.advanceTimeBy(250)
                ui.onAllNodes(reconnect).fetchSemanticsNodes().isNotEmpty()
            }
            val minute = "/timeshift/test/test/43/1970-01-01:00-17/1.ts"
            assertEquals(minute, paths.first())
            assertEquals("/timeshift/test/test/60/1970-01-01:00-00/1.ts", paths.last())
            val previous = paths.size
            ui.waitForIdle()
            assertEquals(LiveBanner.Controls, banner.panel)
            ui.onNode(reconnect).assertIsFocused()
            ui.onNodeWithText("Restart").assertDoesNotExist()
            ui.onNodeWithText("Start from beginning").assertDoesNotExist()
            ui.onNodeWithText("Go live").assertIsEnabled()
            assertEquals(previous, paths.size)
            pressOk()
            ui.waitUntil(5_000) { paths.size > previous }
            assertEquals(minute, paths.elementAt(previous))
            visible.value = false
            ui.waitForIdle()
        } finally {
            server.stop(0)
        }
    }

    @Test fun hlsFailureFallsBackOnceToTheDirectStream() {
        checkRequests(timeshift = false, responses = listOf(403), hls = true)
    }

    @Test fun persistentOutageStopsAfterSixRequests() {
        checkRequests(timeshift = false, responses = List(6) { 503 })
    }

    @Test fun timeshiftRetriesTemporaryFailureThenStopsOnRejection() {
        checkRequests(timeshift = true, responses = listOf(503, 403))
    }

    @Test fun statsShowLastFailureAndReturnToToolsWithoutRetuning() {
        checkRequests(timeshift = false, responses = listOf(503, 403), stats = true)
    }

    @Test fun adaptiveBufferingStopsRetryingOnRejection() {
        checkRequests(timeshift = false, responses = listOf(503, 403), adaptive = true)
    }

    @Test fun pausedLiveWaitsForPlayAcrossWarmReturns() = checkPausedReturn(replay = false)

    @Test fun pausedCatchUpWaitsForPlayAcrossWarmReturns() = checkPausedReturn(replay = true)

    @androidx.annotation.OptIn(UnstableApi::class)
    private fun checkPausedReturn(replay: Boolean) {
        val requests = AtomicInteger()
        val release = CountDownLatch(1)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext(if (replay) "/timeshift/" else "/live/") { exchange ->
            exchange.use {
                requests.incrementAndGet()
                release.await(15, TimeUnit.SECONDS)
                it.sendResponseHeaders(403, -1)
            }
        }
        val threads = java.util.concurrent.Executors.newCachedThreadPool()
        server.executor = threads
        server.start()
        try {
            val context = ui.activity
            val store = LiveTvStore(context.getSharedPreferences("paused-return", 0), context.filesDir,
                "server", "test", "profile", DefaultIdentityTransitionBarrier(), 0)
            val provider = XtreamProvider("http://127.0.0.1:${server.address.port}", "test", "test", liveTvHttpClient())
            val schedules = GuideSchedules(provider, store)
            val banner = LiveBannerState()
            val recording = if (replay) ReplayRequest(GuideProgram(0, 3600, "Replay", "", "1970-01-01:00-00")) else null
            val channel = LiveChannel(1, "Station")
            var waking by mutableStateOf(false)
            val wake = LiveWakeSession { waking }
            ui.setContent {
                LiveChannelPlayer(provider, channel, null, schedules, true, banner, emptyList(), {}, {}, Modifier,
                    1, false, LiveBufferSize.Default, LivePlaybackBuffer.None, false, recording, {}, {}, wake = wake, onStep = {})
            }
            fun engine() = checkNotNull(context.window.decorView.allViews.filterIsInstance<PlayerView>().single().player)
            fun awaitRequests(count: Int) {
                ui.waitUntil(5_000) {
                    ui.mainClock.advanceTimeBy(100)
                    requests.get() >= count
                }
                assertEquals(count, requests.get())
            }
            awaitRequests(1)
            ui.runOnIdle { engine().pause() }
            repeat(2) {
                ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
                // One normal resume and one standby return where a manual
                // action cancels automatic routing back to the live edge.
                waking = it == 1
                ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
                if (waking) ui.runOnIdle {
                    assertFalse(UpdatePlayback.isActive())
                    assertEquals(1, requests.get())
                    waking = false
                }
                ui.onNodeWithText("Paused").assertExists()
                ui.runOnIdle {
                    assertFalse(engine().playWhenReady)
                    assertEquals(0, engine().mediaItemCount)
                    assertEquals(1, requests.get())
                    assertTrue(UpdatePlayback.isActive())
                }
            }
            ui.runOnIdle { engine().play() }
            awaitRequests(2)
            ui.runOnIdle { assertTrue(engine().playWhenReady) }
        } finally {
            release.countDown()
            server.stop(0)
            threads.shutdownNow()
        }
    }

    @Test fun updateProtectionFollowsTheTuneAcrossPreviewRetuneAndPausedReplay() {
        val release = CountDownLatch(1)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            exchange.use {
                release.await(15, TimeUnit.SECONDS)
                it.sendResponseHeaders(403, -1)
            }
        }
        server.start()
        try {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val store = LiveTvStore(context.getSharedPreferences("update-player", 0), context.filesDir,
                "server", "test", "profile", DefaultIdentityTransitionBarrier(), 0)
            val updates = SiloraMediaSession(context)
            fun activeSession(): Long {
                assertTrue(UpdatePlayback.isActive())
                return runBlocking { updates.snapshot().sessionId }
            }
            val provider = XtreamProvider("http://127.0.0.1:${server.address.port}", "test", "test", liveTvHttpClient())
            val schedules = GuideSchedules(provider, store)
            val banner = LiveBannerState()
            val pickingProfile = MutableStateFlow(true)
            var waking by mutableStateOf(true)
            val wake = LiveWakeSession { waking }
            var visible by mutableStateOf(true)
            var fullscreen by mutableStateOf(false)
            var channel by mutableStateOf(LiveChannel(1, "First"))
            var replay by mutableStateOf<ReplayRequest?>(null)
            ui.setContent {
                if (visible) LiveChannelPlayer(
                    provider, channel, null, schedules, fullscreen, banner, emptyList(),
                    {}, {}, Modifier, 1, true, LiveBufferSize.Default, LivePlaybackBuffer.Three,
                    false, replay, {}, {}, profileSelectionRequired = pickingProfile, wake = wake, onStep = {},
                )
            }
            ui.runOnIdle {
                assertFalse(UpdatePlayback.isActive())
                waking = false
            }
            ui.runOnIdle {
                assertFalse(UpdatePlayback.isActive())
                pickingProfile.value = false
            }
            val previewSession = ui.runOnIdle {
                val id = activeSession()
                fullscreen = true
                id
            }
            ui.runOnIdle {
                assertEquals(previewSession, activeSession())
                channel = LiveChannel(2, "Second")
            }
            ui.runOnIdle {
                assertEquals(previewSession, activeSession())
                replay = ReplayRequest(GuideProgram(0, 3600, "Replay", "", "1970-01-01:00-00"), paused = true)
            }
            ui.runOnIdle {
                assertEquals(previewSession, activeSession())
            }
            // Waking to Home removes this route before its replay can reopen.
            ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
            waking = true
            ui.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
            ui.runOnIdle {
                assertFalse(UpdatePlayback.isActive())
                visible = false
                waking = false
            }
            ui.runOnIdle {
                assertFalse(UpdatePlayback.isActive())
                visible = true
            }
            ui.runOnIdle {
                assertNotEquals(previewSession, activeSession())
                visible = false
            }
            ui.runOnIdle { assertFalse(UpdatePlayback.isActive()) }
        } finally {
            release.countDown()
            server.stop(0)
        }
    }

    @androidx.annotation.OptIn(UnstableApi::class)
    @Test fun liveRemoteSwitchesChannelsAndRunsShortcutsOnlyWithControlsHidden() {
        val release = CountDownLatch(1)
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/live/") { exchange ->
            exchange.use {
                release.await(25, TimeUnit.SECONDS)
                it.sendResponseHeaders(403, -1)
            }
        }
        server.start()
        try {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val store = LiveTvStore(context.getSharedPreferences("remote-player", 0), context.filesDir,
                "server", "test", "profile", DefaultIdentityTransitionBarrier(), 0)
            val provider = XtreamProvider("http://127.0.0.1:${server.address.port}", "test", "test", liveTvHttpClient())
            val previous = LiveChannel(2, "Previous")
            var recent by mutableStateOf(listOf(previous))
            var clearCount = 0
            var banner by mutableStateOf(LiveBannerState().apply { hide() })
            var replay by mutableStateOf<ReplayRequest?>(null)
            val recalled = mutableListOf<LiveChannel>()
            val steps = mutableListOf<Int>()
            val shortcuts = mutableMapOf(TvRemoteButton.Select to LiveTvShortcutAction.NerdStatistics)
            val visible = mutableStateOf(true)
            val focusedWindow = object : WindowInfo { override val isWindowFocused = true }
            val schedules = GuideSchedules(provider, store)
            ui.setContent {
                CompositionLocalProvider(LocalWindowInfo provides focusedWindow) {
                    if (visible.value) LiveChannelPlayer(
                        provider, LiveChannel(1, "Test"), null, schedules, true, banner, recent,
                        {}, { recalled += it }, Modifier, 0, false, LiveBufferSize.Default,
                        LivePlaybackBuffer.Three, false, replay, {}, {},
                        liveShortcutFor = { shortcuts[it] ?: LiveTvShortcutAction.Default },
                        onClearRecents = {
                            clearCount++
                            recent = emptyList()
                        },
                        onStep = {
                            steps += it
                            banner = LiveBannerState()
                        },
                    )
                }
            }
            fun press(code: Int, held: Boolean = false) = ui.runOnIdle {
                val start = SystemClock.uptimeMillis()
                ui.activity.dispatchKeyEvent(KeyEvent(start, start, KeyEvent.ACTION_DOWN, code, 0))
                if (held) ui.activity.dispatchKeyEvent(KeyEvent(start, start + 550, KeyEvent.ACTION_DOWN, code, 1))
                val end = start + if (held) 700 else 100
                ui.activity.dispatchKeyEvent(KeyEvent(start, end, KeyEvent.ACTION_UP, code, 0))
            }
            val select = KeyEvent.KEYCODE_DPAD_CENTER
            val left = KeyEvent.KEYCODE_DPAD_LEFT
            val right = KeyEvent.KEYCODE_DPAD_RIGHT
            val up = KeyEvent.KEYCODE_DPAD_UP
            val down = KeyEvent.KEYCODE_DPAD_DOWN
            val restart = hasText("Restart") and hasContentDescription("Restart")
            // The shortcut is independent of the Player tools button and debug logging.
            val stats = ui.onNodeWithText(context.getString(R.string.live_tv_stats_ahead))
            val tools = ui.onNodeWithText(context.getString(R.string.live_tv_tools))
            val channelName = ui.onNodeWithText("Test")
            fun dismissShortcutStatistics() {
                stats.assertExists()
                channelName.assertDoesNotExist()
                ui.mainClock.autoAdvance = false
                try {
                    ui.runOnIdle {
                        assertEquals(LiveBanner.ShortcutStatistics, banner.panel)
                        banner.back()
                        assertEquals(LiveBanner.Hidden, banner.panel)
                    }
                    // The tools row can flash during the exit even when the final state is Hidden.
                    repeat(6) {
                        ui.mainClock.advanceTimeByFrame()
                        tools.assertDoesNotExist()
                    }
                } finally {
                    ui.mainClock.autoAdvance = true
                }
                stats.assertDoesNotExist()
            }
            press(select, held = true)
            stats.assertExists()
            press(up)
            ui.runOnIdle { assertTrue(steps.isEmpty()) }
            dismissShortcutStatistics()
            press(left, held = true)
            ui.runOnIdle { assertEquals(LiveBanner.Info, banner.panel) }
            ui.onNode(restart).assertDoesNotExist()
            press(left)
            ui.runOnIdle {
                assertEquals(LiveBanner.Controls, banner.panel)
                banner.hide()
            }
            press(up)
            press(up, held = true)
            press(down)
            ui.runOnIdle {
                assertEquals(listOf(1, 1, -1), steps)
                assertEquals(LiveBanner.Info, banner.panel)
            }
            ui.onNode(restart).assertDoesNotExist()
            val compactTop = channelName.fetchSemanticsNode().boundsInRoot.top
            ui.mainClock.autoAdvance = false
            val transitionTops = try {
                press(select)
                // Allow Android to measure the incoming controls between frames.
                // A single clock jump can skip the entire size transition.
                List(20) {
                    ui.mainClock.advanceTimeByFrame()
                    channelName.fetchSemanticsNode().boundsInRoot.top
                }
            } finally {
                ui.mainClock.autoAdvance = true
            }
            ui.onNode(restart).assertExists()
            val controlsTop = channelName.fetchSemanticsNode().boundsInRoot.top
            assertTrue(transitionTops.any { it < compactTop && it > controlsTop },
                "Expected intermediate channel header positions from $compactTop to $controlsTop, got $transitionTops")
            ui.runOnIdle { assertEquals(LiveBanner.Controls, banner.panel) }
            press(up)
            ui.runOnIdle { assertEquals(LiveBanner.Details, banner.panel) }
            press(down)
            press(down)
            ui.runOnIdle {
                assertEquals(LiveBanner.Recent, banner.panel)
                assertEquals(listOf(1, 1, -1), steps)
                steps.clear()
                banner.hide()
                shortcuts[TvRemoteButton.Up] = LiveTvShortcutAction.ProgramDetails
                shortcuts[TvRemoteButton.Down] = LiveTvShortcutAction.None
                shortcuts[TvRemoteButton.Select] = LiveTvShortcutAction.ProgramDetails
            }
            press(up)
            press(down)
            press(down, held = true)
            press(up, held = true)
            ui.runOnIdle {
                assertEquals(listOf(1, -1), steps)
                assertEquals(LiveBanner.Info, banner.panel)
                banner.hide()
            }
            press(right, held = true)
            ui.runOnIdle { assertEquals(listOf(previous), recalled) }
            press(select, held = false)
            ui.runOnIdle { assertEquals(LiveBanner.Controls, banner.panel) }
            press(right, held = true)
            ui.runOnIdle {
                assertEquals(listOf(previous), recalled)
                banner.hide()
            }
            press(select, held = true)
            ui.runOnIdle {
                assertEquals(LiveBanner.Info, banner.panel)
                shortcuts[TvRemoteButton.Select] = LiveTvShortcutAction.NerdStatistics
                banner = LiveBannerState()
                replay = ReplayRequest(GuideProgram(0, 3600, "Replay", "", "1970-01-01:00-00"))
            }
            // The stalled replay lets us check the real player's requested state
            // without needing a decoder. A held media key must act exactly once.
            fun assertPlaying(expected: Boolean) = ui.runOnIdle {
                val view = ui.activity.window.decorView.allViews.filterIsInstance<PlayerView>().single()
                assertEquals(expected, checkNotNull(view.player).playWhenReady)
            }
            assertPlaying(true)
            press(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, held = true)
            assertPlaying(false)
            press(KeyEvent.KEYCODE_MEDIA_PAUSE)
            assertPlaying(false)
            press(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            assertPlaying(true)
            ui.runOnIdle { banner.hide() }
            press(KeyEvent.KEYCODE_MEDIA_PAUSE)
            assertPlaying(false)
            press(KeyEvent.KEYCODE_MEDIA_PLAY)
            press(KeyEvent.KEYCODE_MEDIA_PLAY)
            assertPlaying(true)
            ui.runOnIdle {
                assertEquals(LiveBanner.Hidden, banner.panel)
                banner.panel = LiveBanner.Info
            }
            // A live seek that opens catch-up keeps the automatic timeline. An
            // explicit hold shows compact information about the recording.
            ui.onNode(restart).assertExists()
            press(left, held = true)
            ui.runOnIdle { assertEquals(LiveBanner.ReplayInfo, banner.panel) }
            ui.onNodeWithText("Replay").assertExists()
            ui.onNode(restart).assertDoesNotExist()
            press(select, held = true)
            dismissShortcutStatistics()
            press(left, held = true)
            ui.runOnIdle { assertEquals(LiveBanner.ReplayInfo, banner.panel) }
            press(up)
            ui.runOnIdle {
                assertEquals(LiveBanner.Controls, banner.panel)
                assertEquals(listOf(1, -1), steps)
            }
            // The stalled test stream has no duration. Supply the one-hour seek
            // range and check the timeline stays anchored as focus moves.
            val remaining = ui.onNodeWithText(context.getString(R.string.live_tv_minutes_left, 60))
            val original = remaining.fetchSemanticsNode().boundsInRoot
            ui.runOnIdle { banner.up(0, 3_600_000) }
            ui.onNodeWithText(context.getString(R.string.live_tv_seek_hint)).assertExists()
            assertEquals(original, remaining.fetchSemanticsNode().boundsInRoot)
            press(right, held = true)
            ui.runOnIdle {
                assertEquals(LiveBanner.Seek, banner.panel)
                assertEquals(listOf(previous), recalled)
            }
            press(up)
            ui.runOnIdle { assertEquals(LiveBanner.Details, banner.panel) }
            assertEquals(original, remaining.fetchSemanticsNode().boundsInRoot)
            press(down)
            ui.runOnIdle { assertEquals(LiveBanner.Seek, banner.panel) }
            assertEquals(original, remaining.fetchSemanticsNode().boundsInRoot)
            press(down)
            ui.runOnIdle { assertEquals(LiveBanner.Controls, banner.panel) }
            assertEquals(original, remaining.fetchSemanticsNode().boundsInRoot)
            ui.runOnIdle { banner.hide() }
            press(select)
            ui.runOnIdle {
                assertEquals(LiveBanner.Controls, banner.panel)
                banner.hide()
            }
            press(right, held = true)
            ui.runOnIdle {
                assertEquals(listOf(previous, previous), recalled)
                assertEquals(LiveBanner.Hidden, banner.panel)
                recent = List(19) { LiveChannel(10L + it, "Channel $it") }
            }
            // The final action is outside the channel list, including on catch-up.
            press(select)
            press(down)
            ui.onNodeWithText("Channel 0").assertIsFocused()
            repeat(19) { press(right) }
            val clear = ui.onNodeWithText(context.getString(R.string.live_tv_clear_recents))
            clear.assertIsFocused()
            press(down)
            ui.runOnIdle { assertEquals(LiveBanner.Tools, banner.panel) }
            tools.assertExists()
            ui.onNodeWithText(context.getString(R.string.dvr_record)).assertDoesNotExist()
            ui.onNodeWithText(context.getString(R.string.dvr_recording)).assertDoesNotExist()
            press(up)
            clear.assertIsFocused()
            press(select)
            ui.runOnIdle {
                assertEquals(1, clearCount)
                assertEquals(LiveBanner.Controls, banner.panel)
                assertNull(banner.recentFocus)
                assertEquals(listOf(previous, previous), recalled)
            }
            clear.assertDoesNotExist()
            press(down)
            ui.runOnIdle { assertEquals(LiveBanner.Tools, banner.panel) }
            ui.runOnIdle { visible.value = false }
            ui.waitForIdle()
        } finally {
            release.countDown()
            server.stop(0)
        }
    }

    private fun checkRequests(
        timeshift: Boolean,
        responses: List<Int>,
        adaptive: Boolean = false,
        stats: Boolean = false,
        hls: Boolean = false,
    ) {
        val manifests = AtomicInteger()
        val requests = AtomicInteger()
        val userAgents = ConcurrentLinkedQueue<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/live/") { exchange ->
            exchange.use {
                userAgents.add(it.requestHeaders.getFirst("User-Agent").orEmpty())
                if (it.requestURI.path.endsWith(".m3u8")) {
                    manifests.incrementAndGet()
                    it.sendResponseHeaders(404, -1)
                } else {
                    it.sendResponseHeaders(responses.getOrElse(requests.getAndIncrement()) { 403 }, -1)
                }
            }
        }
        server.start()
        try {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val store = LiveTvStore(context.getSharedPreferences("recovery", 0), context.filesDir,
                "server", "test", "profile", DefaultIdentityTransitionBarrier(), 0)
            val provider = XtreamProvider("http://127.0.0.1:${server.address.port}", "test", "test", liveTvHttpClient())
            val schedules = GuideSchedules(provider, store)
            val banner = LiveBannerState()
            var fullscreen by mutableStateOf(false)
            val visible = mutableStateOf(true)
            ui.setContent {
                if (visible.value) LiveChannelPlayer(
                    provider, LiveChannel(1, "Test"), null, schedules, fullscreen, banner, emptyList(),
                    {}, {}, Modifier, 0, timeshift, LiveBufferSize.Default, LivePlaybackBuffer.Three, adaptive,
                    null, {}, {}, liveHls = hls, nerdStatistics = stats, onStep = {},
                )
            }
            val unavailable = context.getString(R.string.live_tv_preview_unavailable, "Test")
            ui.waitUntil(10_000) {
                ui.mainClock.advanceTimeBy(250)
                ui.onAllNodes(hasText(unavailable)).fetchSemanticsNodes().isNotEmpty()
            }
            ui.runOnIdle {
                assertFalse(UpdatePlayback.isActive()) // No more retries, even with the preview still composed.
                fullscreen = true
                banner.panel = LiveBanner.Tools
            }
            val button = ui.onNodeWithText(context.getString(R.string.live_tv_nerd_statistics))
            if (stats) {
                ui.runOnIdle {
                    repeat(2) {
                        ui.activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT))
                        ui.activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_RIGHT))
                    }
                }
                button.assertIsFocused()
                ui.runOnIdle {
                    ui.activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER))
                    ui.activity.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_DPAD_CENTER))
                }
                ui.runOnIdle { assertEquals(LiveBanner.Statistics, banner.panel) }
                ui.onNodeWithText(context.getString(R.string.live_tv_stats_ahead)).assertExists()
                ui.onNodeWithText("HTTP 403").assertExists()
                ui.onNodeWithText("1").assertExists()
                ui.runOnIdle { banner.back() }
                button.assertIsFocused()
            } else {
                button.assertDoesNotExist()
            }
            ui.mainClock.advanceTimeBy(20_000)
            ui.waitForIdle()
            assertEquals(hls, manifests.get() > 0)
            assertEquals(responses.size, requests.get())
            assertEquals(setOf("Silora TV/${BuildConfig.VERSION_NAME}"), userAgents.toSet())
            visible.value = false
            ui.waitForIdle()
        } finally {
            server.stop(0)
        }
    }
}
