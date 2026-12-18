package org.siloserver.silo.common.livetv

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PlaylistRefreshesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val transitions = DefaultIdentityTransitionBarrier()
    private fun store(profile: String, account: String = "one") = LiveTvStore(
        context.getSharedPreferences("updates", 0), context.filesDir, "server", account, profile,
        transitions, transitions.generation.value,
    )
    private val owner = store("first")
    private val login = ProviderLogin("https://provider.example", "viewer", "test")
    private val playlist = LivePlaylist(login)
    private val off = PlaylistUpdatePolicy(0, 0)
    private val groups = AtomicInteger()
    private val channels = AtomicInteger()
    private val guides = AtomicInteger()
    @Volatile private var now = System.currentTimeMillis()
    @Volatile private var fail: PlaylistUpdate? = null
    @Volatile private var guideId = "news"
    @Volatile private var onGuide: () -> Unit = {}
    private val client = OkHttpClient.Builder().addInterceptor { chain ->
        val url = chain.request().url
        val body = when {
            url.encodedPath == "/xmltv.php" -> {
                guides.incrementAndGet()
                onGuide()
                if (fail == PlaylistUpdate.Guide) throw IOException()
                """<tv><programme channel="$guideId" start="20991213000000" stop="20991213010000">
                    <title>Evening News</title></programme></tv>"""
            }
            url.queryParameter("action") == "get_live_streams" -> {
                channels.incrementAndGet()
                """[{"stream_id":20,"name":"News","epg_channel_id":"$guideId"}]"""
            }
            url.queryParameter("action") == "get_live_categories" -> {
                groups.incrementAndGet()
                if (fail == PlaylistUpdate.Channels) throw IOException()
                """[{"category_id":"1","category_name":"Local"}]"""
            }
            else -> """{"user_info":{"auth":1}}"""
        }
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
            .code(200).message("OK").body(body.toResponseBody()).build()
    }.build()
    private val provider = XtreamProvider(login.address, login.username, login.password, client)
    private fun session() = PlaylistRefreshes { now }

    private suspend fun PlaylistRefreshes.visit(store: LiveTvStore = owner) =
        check(store, playlist, context.cacheDir, provider, startup = beginVisit(store))

    private fun assertRequests(catalog: Int, guide: Int) {
        assertEquals(catalog, groups.get(), "categories")
        assertEquals(catalog, channels.get(), "channel list")
        assertEquals(guide, guides.get(), "XMLTV")
    }

    private suspend fun initial(policy: PlaylistUpdatePolicy): PlaylistRefreshes {
        owner.savePlaylists(emptyList(), listOf(playlist))
        owner.saveUpdatePolicy(playlist, policy)
        val updates = session()
        updates.visit()
        assertRequests(1, 1)
        val times = checkNotNull(owner.fullUpdateTimes(playlist))
        now = maxOf(checkNotNull(times.channelsMillis), checkNotNull(times.guideMillis))
        return updates
    }

    @Test fun offAllowsSetupAndManualWorkButSkipsReentryRestartAndDisabledPlaylists() = runBlocking {
        val updates = initial(off)
        now += 72 * 3_600_000L
        updates.visit()
        session().visit()
        assertRequests(1, 1)
        updates.refresh(owner, playlist, context.cacheDir, PlaylistUpdate.Guide, provider)
        assertRequests(1, 2)
        val disabled = playlist.copy(enabled = false)
        owner.savePlaylists(listOf(playlist), listOf(disabled))
        updates.check(owner, disabled, context.cacheDir, provider, startup = true, missingCatalog = true)
        updates.refresh(owner, disabled, context.cacheDir, PlaylistUpdate.Channels, provider)
        assertRequests(1, 2)
    }

    @Test fun startupRunsOncePerAccountAcrossProfilesAndIndependentlyForEachTimer() = runBlocking {
        val updates = initial(off)
        owner.saveUpdatePolicy(playlist, off.copy(channelsOnStart = true))
        updates.visit(store("second"))
        assertRequests(1, 1)
        val restarted = session()
        restarted.visit(store("second"))
        restarted.visit()
        assertTrue(restarted.beginVisit(store("first", "two")))
        assertFalse(restarted.beginVisit(store("other", "two")))
        assertRequests(2, 1)
        owner.saveUpdatePolicy(playlist, off.copy(guideOnStart = true))
        session().visit()
        assertRequests(2, 2)
    }

    @Test fun bothUpdatesKeepTheLastSuccessfulReport() = runBlocking {
        val policy = PlaylistUpdatePolicy(16, 16)
        val updates = initial(policy)
        updates.visit()
        assertRequests(1, 1)
        assertEquals(PlaylistUpdateReport(PlaylistUpdateStatus.Updated, channels = 1),
            updates.report(owner, playlist, PlaylistUpdate.Channels))
        assertEquals(PlaylistUpdateReport(PlaylistUpdateStatus.Updated, sources = 1, checked = 1),
            updates.report(owner, playlist, PlaylistUpdate.Guide))
    }

    @Test fun changingTheRangeHonorsOffAndKeepsTheOldIndexUntilAValidReplacement() = runBlocking {
        val updates = initial(off)
        val before = owner.guideTimes(playlist)
        val shorter = off.copy(guideDays = 1)
        owner.saveUpdatePolicy(playlist, shorter)
        updates.visit()
        assertRequests(1, 1)
        owner.saveUpdatePolicy(playlist, shorter.copy(guideHours = 16))
        // This fixture only contains a listing in 2099, outside the new window.
        updates.visit()
        assertRequests(1, 2)
        assertEquals(PlaylistUpdateStatus.Failed, updates.status(owner, playlist, PlaylistUpdate.Guide))
        assertEquals(before, owner.guideTimes(playlist))
        assertEquals("Evening News", owner.openGuide(playlist)?.use { it.programs("news").single().title })
    }

    @Test fun changingPastDaysOnlyRefreshesTheGuideAndHonorsOff() = runBlocking {
        val updates = initial(off)
        val shorter = off.copy(pastDays = 1)
        owner.saveUpdatePolicy(playlist, shorter)
        updates.visit()
        assertRequests(1, 1)
        owner.saveUpdatePolicy(playlist, shorter.copy(guideHours = 24))
        updates.visit()
        assertRequests(1, 2)
        assertEquals(PlaylistUpdateStatus.Updated, updates.status(owner, playlist, PlaylistUpdate.Guide))
    }

    @Test fun intervalsUseSeparateLastSuccessTimesAcrossRestart() = runBlocking {
        initial(PlaylistUpdatePolicy(1, 6))
        val updates = session()
        val times = checkNotNull(owner.fullUpdateTimes(playlist))
        now = checkNotNull(times.channelsMillis) + 3_600_000L - 1
        updates.visit()
        assertRequests(1, 1)
        now++
        updates.visit()
        assertRequests(2, 1)
        owner.saveUpdatePolicy(playlist, PlaylistUpdatePolicy(24, 6))
        now = checkNotNull(times.guideMillis) + 6 * 3_600_000L
        updates.visit()
        assertRequests(2, 2)
    }

    @Test fun failureKeepsPriorDataBacksOffAndAllowsManualRetryWithoutBlockingTheOtherUpdate() = runBlocking {
        val updates = initial(PlaylistUpdatePolicy(1, 1))
        val before = checkNotNull(owner.fullUpdateTimes(playlist))
        fail = PlaylistUpdate.Guide
        now += 3_600_000L
        updates.visit()
        assertRequests(2, 2)
        assertEquals(PlaylistUpdateStatus.Failed, updates.status(owner, playlist, PlaylistUpdate.Guide))
        assertEquals(before.guideMillis, owner.fullUpdateTimes(playlist)?.guideMillis)
        owner.saveUpdatePolicy(playlist, PlaylistUpdatePolicy(0, 1))
        now += 59_999L
        updates.visit()
        assertRequests(2, 2)
        now++
        updates.visit()
        assertRequests(2, 3)
        now += 60_000L
        updates.visit()
        assertRequests(2, 3)
        fail = null
        updates.refresh(owner, playlist, context.cacheDir, PlaylistUpdate.Guide, provider)
        assertRequests(2, 4)
        assertEquals(PlaylistUpdateStatus.Updated, updates.status(owner, playlist, PlaylistUpdate.Guide))
        fail = PlaylistUpdate.Channels
        owner.saveUpdatePolicy(playlist, off.copy(channelsOnStart = true, guideOnStart = true))
        val next = session()
        next.visit()
        assertEquals(PlaylistUpdateStatus.Failed, next.status(owner, playlist, PlaylistUpdate.Channels))
        assertEquals(PlaylistUpdateStatus.Updated, next.status(owner, playlist, PlaylistUpdate.Guide))
        assertEquals(5, guides.get())
    }

    @Test fun simultaneousManualAndScheduledGuideRefreshShareOneDownload() = runBlocking {
        val updates = initial(PlaylistUpdatePolicy(0, 1))
        now += 3_600_000L
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        onGuide = {
            entered.complete(Unit)
            if (!release.await(10, TimeUnit.SECONDS)) throw IOException()
        }
        val scheduled = async { updates.visit() }
        val manual = try {
            withTimeout(10_000) { entered.await() }
            // Run through the first suspension so the manual caller has joined the pending request.
            async(start = CoroutineStart.UNDISPATCHED) {
                updates.refresh(owner, playlist, context.cacheDir, PlaylistUpdate.Guide, provider)
            }
        } finally {
            release.countDown()
        }
        scheduled.await()
        manual.await()
        assertRequests(1, 2)
    }

    @Test fun bothDailyUpdatesUseNewMappingsAndShareTheFirstVisitAcrossProfiles() = runBlocking {
        val updates = initial(PlaylistUpdatePolicy())
        now += 24 * 3_600_000L
        guideId = "replacement"
        updates.visit()
        assertRequests(2, 2)
        checkNotNull(owner.openGuide(playlist)).use { index ->
            assertEquals("replacement", index.ids[20L])
            assertEquals("Evening News", index.programs(20L).single().title)
        }

        owner.saveUpdatePolicy(playlist, off.copy(guideOnStart = true))
        val next = session()
        next.beginVisit(owner, listOf(playlist))
        // Leave before work starts. The first completed check consumes the trigger.
        next.check(store("second"), playlist, context.cacheDir, provider, startup = false)
        next.check(owner, playlist, context.cacheDir, provider, startup = false)
        assertRequests(2, 3)
    }
}
