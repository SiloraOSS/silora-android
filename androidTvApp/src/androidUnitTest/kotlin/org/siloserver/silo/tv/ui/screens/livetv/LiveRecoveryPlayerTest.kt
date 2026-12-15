package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.data.preferences.LiveBufferSize
import org.siloserver.silo.tv.data.preferences.LivePlaybackBuffer

// Count actual HTTP requests, including any retries hidden inside the media loader.
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35], qualifiers = "w960dp-h540dp-land-television-mdpi")
class LiveRecoveryPlayerTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun persistentOutageStopsAfterSixRequests() {
        checkRequests(timeshift = false, responses = List(6) { 503 })
    }

    @Test fun timeshiftRetriesTemporaryFailureThenStopsOnRejection() {
        checkRequests(timeshift = true, responses = listOf(503, 403))
    }

    @Test fun adaptiveBufferingStopsRetryingOnRejection() {
        checkRequests(timeshift = false, responses = listOf(503, 403), adaptive = true)
    }

    private fun checkRequests(timeshift: Boolean, responses: List<Int>, adaptive: Boolean = false) {
        val requests = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/live/") { exchange ->
            exchange.use { it.sendResponseHeaders(responses.getOrElse(requests.getAndIncrement()) { 403 }, -1) }
        }
        server.start()
        try {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val store = LiveTvStore(context.getSharedPreferences("recovery", 0), context.filesDir,
                "server", "test", "profile", DefaultIdentityTransitionBarrier(), 0)
            val provider = XtreamProvider("http://127.0.0.1:${server.address.port}", "test", "test")
            val schedules = GuideSchedules(provider, store)
            val banner = LiveBannerState()
            val visible = mutableStateOf(true)
            ui.setContent {
                if (visible.value) LiveChannelPlayer(
                    provider, LiveChannel(1, "Test"), null, schedules, false, banner, emptyList(),
                    {}, {}, Modifier, 0, timeshift, LiveBufferSize.Default, LivePlaybackBuffer.Default, adaptive,
                    null, {}, {}, {},
                )
            }
            val unavailable = context.getString(R.string.live_tv_preview_unavailable, "Test")
            ui.waitUntil(10_000) {
                ui.mainClock.advanceTimeBy(250)
                ui.onAllNodes(hasText(unavailable)).fetchSemanticsNodes().isNotEmpty()
            }
            ui.mainClock.advanceTimeBy(20_000)
            ui.waitForIdle()
            assertEquals(responses.size, requests.get())
            visible.value = false
            ui.waitForIdle()
        } finally {
            server.stop(0)
        }
    }
}
