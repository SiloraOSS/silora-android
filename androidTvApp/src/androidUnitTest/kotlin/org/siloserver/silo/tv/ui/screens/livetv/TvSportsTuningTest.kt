package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LivePlaylist
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.PlaylistGuide
import org.siloserver.silo.common.livetv.ProviderLogin
import org.siloserver.silo.common.livetv.SportsBoard
import org.siloserver.silo.common.livetv.SportsGuideState
import org.siloserver.silo.common.livetv.XtreamProvider
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class TvSportsTuningTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun timedPlaylistMatchTunesDuringAnUnrelatedScan() {
        val noon = LocalDate.now().atTime(12, 0).atZone(ZoneId.systemDefault()).withZoneSameInstant(ZoneOffset.UTC)
        val kickoff = noon.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'", Locale.ROOT))
        checkTuneDuringRefresh("NFL B 15: Lions vs Vikings $kickoff", replaceOtherCatalog = true)
    }

    @Test fun untimedPlaylistMatchKeepsItsCheckedCompetitionDuringRefresh() {
        checkTuneDuringRefresh("NFL B 15: Lions vs Vikings")
    }

    @Test fun namedEventWithoutAProviderZoneTunesWhileOtherListingsChange() {
        checkTuneDuringRefresh("NFL B 15: 20:20 SNF Lions at Vikings", replaceOtherCatalog = true)
    }

    private fun checkTuneDuringRefresh(name: String, replaceOtherCatalog: Boolean = false) {
        val store = LiveTvStore(ui.activity.getSharedPreferences("sports-tuning", 0), ui.activity.filesDir,
            "server", "account", "profile", DefaultIdentityTransitionBarrier(), 0)
        val http = OkHttpClient.Builder().addInterceptor { error("Unexpected provider request") }.build()
        fun source(host: String): PlaylistGuide {
            val login = ProviderLogin("https://$host.invalid", "viewer", "example")
            return PlaylistGuide(LivePlaylist(login), XtreamProvider(login.address, login.username, login.password, http), store)
        }
        val sports = source("sports").apply { catalog = listOf(LiveChannel(15, name)) }
        val other = source("other")
        val sources = listOf(sports, other).associateBy { it.key }
        runBlocking { store.savePlaylists(emptyList(), sources.values.map { it.playlist }) }

        // Hold only the unrelated reader on the next full scan.
        val block = AtomicBoolean()
        val scanning = CountDownLatch(1)
        val release = CountDownLatch(1)
        val rows = listOf(LiveChannel(15, "Local news"))
        val held = object : List<LiveChannel> by rows {
            override fun iterator(): Iterator<LiveChannel> {
                if (block.get()) {
                    scanning.countDown()
                    check(release.await(20, TimeUnit.SECONDS))
                }
                return rows.iterator()
            }
        }
        other.catalog = if (replaceOtherCatalog) listOf(LiveChannel(15, "Weather")) else held
        val guide = SportsGuideState()
        lateinit var board: SportsBoard
        ui.setContent {
            val current = guide.observe(sources)
            SideEffect { board = current }
        }
        ui.waitUntil(10_000) { board.cards.size == 1 }
        val plays = mutableListOf<ChannelKey>()
        try {
            ui.runOnIdle {
                block.set(true)
                if (replaceOtherCatalog) other.catalog = held
                guide.refresh()
            }
            ui.waitUntil(5_000) {
                ui.waitForIdle()
                scanning.count == 0L
            }
            ui.runOnIdle { guide.open(board.cards.single()) }
            ui.runOnIdle {
                val feed = assertNotNull(board.details).feeds.single()
                guide.tune(feed) { plays.add(it.key) }
            }
            ui.waitUntil(5_000) {
                ui.waitForIdle()
                plays.isNotEmpty()
            }
            assertEquals(listOf(ChannelKey(sports.key, 15)), plays)
        } finally {
            release.countDown()
        }
        ui.runOnIdle { assertEquals(1, plays.size) }
    }
}
