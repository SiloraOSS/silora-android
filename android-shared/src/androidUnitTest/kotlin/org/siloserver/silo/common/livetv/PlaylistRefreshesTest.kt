package org.siloserver.silo.common.livetv

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
    private val accountChecks = AtomicInteger()
    private val groups = AtomicInteger()
    private val channels = AtomicInteger()
    private val guides = AtomicInteger()
    @Volatile private var now = System.currentTimeMillis()
    @Volatile private var fail: PlaylistUpdate? = null
    @Volatile private var accountResponse: String? =
        """{"user_info":{"auth":1,"status":"Active","exp_date":2100000000,"max_connections":3}}"""
    @Volatile private var guideId = "news"
    @Volatile private var channelName = "News"
    @Volatile private var onChannels: () -> Unit = {}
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
                onChannels()
                """[{"stream_id":20,"name":"$channelName","epg_channel_id":"$guideId"}]"""
            }
            url.queryParameter("action") == "get_live_categories" -> {
                groups.incrementAndGet()
                if (fail == PlaylistUpdate.Channels) throw IOException()
                """[{"category_id":"1","category_name":"Local"}]"""
            }
            url.encodedPath == "/player_api.php" && url.queryParameter("action") == null -> {
                accountChecks.incrementAndGet()
                accountResponse ?: throw IOException()
            }
            else -> throw IOException("Unexpected request")
        }
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
            .code(200).message("OK").body(body.toResponseBody()).build()
    }.build()
    private val provider = XtreamProvider(login.address, login.username, login.password, client)
    private fun session() = PlaylistRefreshes { now }

    private suspend fun PlaylistRefreshes.visit(store: LiveTvStore = owner) =
        check(store, playlist, context.cacheDir, provider, startup = beginVisit(store))

    private suspend fun PlaylistRefreshes.openSports() =
        check(owner, playlist, context.cacheDir, provider, startup = false, sports = true)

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

    @Test fun subscriptionDetailsReuseThePlaylistAccountRequestAndSurviveReentry() = runBlocking {
        owner.savePlaylists(emptyList(), listOf(playlist))
        owner.saveUpdatePolicy(playlist, off)
        assertNull(owner.cachedSubscription(playlist))
        val updates = session()
        updates.visit()
        val active = XtreamSubscription(SubscriptionStatus.ACTIVE, 2_100_000_000L, 3)
        assertEquals(active, owner.cachedSubscription(playlist))
        assertEquals(1, accountChecks.get())

        accountResponse = """{"user_info":{"auth":1,"status":"Active","exp_date":2200000000,"max_connections":2}}"""
        now += 72 * 3_600_000L
        val reopened = store("second")
        session().visit(reopened)
        updates.refresh(reopened, playlist, context.cacheDir, PlaylistUpdate.Guide, provider)
        repeat(3) { assertEquals(active, reopened.cachedSubscription(playlist)) }
        assertRequests(1, 2)
        assertEquals(1, accountChecks.get())

        updates.refresh(reopened, playlist, context.cacheDir, PlaylistUpdate.Channels, provider)
        assertEquals(XtreamSubscription(SubscriptionStatus.ACTIVE, 2_200_000_000L, 2), owner.cachedSubscription(playlist))
        assertEquals(2, accountChecks.get())
    }

    @Test fun networkFailureKeepsSavedDetailsButConfirmedExpiryReplacesThemEvenWhenChannelsFail() = runBlocking {
        val updates = initial(off)
        suspend fun failedUpdate() = assertFailsWith<ProviderFailure> {
            updates.refresh(owner, playlist, context.cacheDir, PlaylistUpdate.Channels, provider)
        }.problem

        accountResponse = null
        assertEquals(ProviderProblem.PROVIDER, failedUpdate())
        assertEquals(XtreamSubscription(SubscriptionStatus.ACTIVE, 2_100_000_000L, 3), owner.cachedSubscription(playlist))
        accountResponse = """{"user_info":{"auth":1,"status":"Expired","exp_date":1700000000,"max_connections":1}}"""
        assertEquals(ProviderProblem.LOGIN, failedUpdate())
        assertEquals(XtreamSubscription(SubscriptionStatus.EXPIRED, 1_700_000_000L, 1), owner.cachedSubscription(playlist))
        assertEquals(3, accountChecks.get())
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

    @Test fun activitySessionsRunStartupOnceEachWithTheSameProcessCoordinator() = runBlocking {
        val updates = initial(off)
        owner.saveUpdatePolicy(playlist, off.copy(channelsOnStart = true, guideOnStart = true))
        val secondProfile = store("second")
        suspend fun visit(session: PlaylistRefreshes.Session, store: LiveTvStore): Boolean {
            val first = updates.beginVisit(store, listOf(playlist), session)
            updates.check(store, playlist, context.cacheDir, provider, startup = false)
            return first
        }

        val first = PlaylistRefreshes.Session()
        assertTrue(visit(first, owner))
        assertFalse(visit(first, secondProfile))
        assertRequests(2, 2)

        // Finishing the activity ends the session even when DVR keeps the process alive.
        val next = PlaylistRefreshes.Session()
        assertTrue(visit(next, secondProfile))
        assertFalse(visit(next, owner))
        assertRequests(3, 3)
    }

    @Test fun olderCheckCannotConsumePendingUpdatesFromANewActivity() = runBlocking {
        val updates = initial(off)
        owner.saveUpdatePolicy(playlist, off.copy(channelsOnStart = true, guideOnStart = true))
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        onChannels = {
            entered.complete(Unit)
            if (!release.await(10, TimeUnit.SECONDS)) throw IOException()
        }
        val enabled = listOf(playlist)
        assertTrue(updates.beginVisit(owner, enabled, PlaylistRefreshes.Session()))
        val checking = async { updates.check(owner, playlist, context.cacheDir, provider, startup = false) }
        val next = PlaylistRefreshes.Session()
        try {
            withTimeout(10_000) { entered.await() }
            assertTrue(updates.beginVisit(owner, enabled, next))
        } finally {
            release.countDown()
        }
        checking.await()
        assertRequests(2, 2)

        // The second guide was dismissed before its check started. A later visit
        // in that same activity still owes both updates, even with intervals Off.
        assertFalse(updates.beginVisit(owner, enabled, next))
        updates.check(owner, playlist, context.cacheDir, provider, startup = false)
        updates.check(owner, playlist, context.cacheDir, provider, startup = false)
        assertRequests(3, 3)
    }

    @Test fun sportsUsesTheAgeOfEachFileAndRespectsOffWithoutChangingRegularChecks() = runBlocking {
        val updates = initial(PlaylistUpdatePolicy())
        val times = checkNotNull(owner.fullUpdateTimes(playlist))
        now = minOf(checkNotNull(times.channelsMillis), checkNotNull(times.guideMillis)) + 239_999
        updates.openSports()
        assertRequests(1, 1)

        now = checkNotNull(times.channelsMillis) + 240_000
        updates.visit()
        assertRequests(1, 1)
        owner.saveUpdatePolicy(playlist, off.copy(channelsHours = 24))
        updates.openSports()
        assertRequests(2, 1)
        now = checkNotNull(times.guideMillis) + 240_000
        owner.saveUpdatePolicy(playlist, off.copy(guideHours = 24))
        updates.openSports()
        assertRequests(2, 2)

        owner.saveUpdatePolicy(playlist, off.copy(channelsOnStart = true, guideOnStart = true))
        val next = session()
        next.beginVisit(owner, listOf(playlist))
        next.openSports()
        assertRequests(2, 2)
        next.visit()
        assertRequests(3, 3)
    }

    @Test fun sportsPublishesTheNewLineupBeforeXmltvAndKeepsTheOldGuideUntilReplacement() = runBlocking {
        val updates = initial(PlaylistUpdatePolicy())
        val before = checkNotNull(owner.fullUpdateTimes(playlist))
        val guideRevision = updates.revision(owner, playlist, PlaylistUpdate.Guide)
        val channelRevision = updates.revision(owner, playlist, PlaylistUpdate.Channels)
        now += 240_000
        channelName = "NFL B 15: 20:20 SNF Lions at Vikings"
        guideId = "football"
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        onGuide = {
            entered.complete(Unit)
            if (!release.await(10, TimeUnit.SECONDS)) throw IOException()
        }
        val refresh = async { updates.openSports() }
        try {
            withTimeout(10_000) { entered.await() }
            assertEquals(channelRevision + 1, updates.revision(owner, playlist, PlaylistUpdate.Channels))
            assertEquals(guideRevision, updates.revision(owner, playlist, PlaylistUpdate.Guide))
            assertEquals(before.guideMillis, owner.fullUpdateTimes(playlist)?.guideMillis)
            assertEquals("Evening News", owner.openGuide(playlist)?.use { it.programs(20L).single().title })
            val source = PlaylistGuide(playlist, provider, owner)
            source.catalogLoaded(checkNotNull(owner.cachedCatalog(playlist)).lineup)
            source.schedules.restoreIndex(playlist)
            try {
                val at = now / 1000
                val matches = discoverSportsEvents(emptyList(), listOf(source.sportsInput().search),
                    at - 3600, at + 3600, at)
                assertEquals(channelName, matches.listings.single().feeds.single().channel.name)
            } finally {
                source.schedules.closeIndex()
            }
        } finally {
            release.countDown()
        }
        refresh.await()
        assertEquals(guideRevision + 1, updates.revision(owner, playlist, PlaylistUpdate.Guide))
        assertEquals("football", owner.openGuide(playlist)?.use { it.ids[20L] })
        assertRequests(2, 2)
    }

    @Test fun openingAndReopeningSportsCanRefreshChannelsDuringOneSlowGuideDownload() = runBlocking {
        val updates = initial(PlaylistUpdatePolicy(24, 1))
        val source = PlaylistGuide(playlist, provider, owner)
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        onGuide = {
            entered.complete(Unit)
            if (!release.await(10, TimeUnit.SECONDS)) throw IOException()
        }
        now += 3_600_000
        val regular = async { updates.visit() }
        val reader = launch { source.observeSportsChecks(updates, context.cacheDir) }
        suspend fun openWith(name: String) {
            val revision = updates.revision(owner, playlist, PlaylistUpdate.Channels)
            channelName = name
            source.requestSportsCheck()
            withTimeout(3_000) {
                while (updates.revision(owner, playlist, PlaylistUpdate.Channels) == revision) delay(10)
            }
            assertEquals(channelName, owner.cachedCatalog(playlist)?.lineup?.channels?.single()?.name)
            assertEquals(PlaylistUpdateStatus.Updating, updates.status(owner, playlist, PlaylistUpdate.Guide))
        }
        try {
            withTimeout(10_000) { entered.await() }
            assertRequests(1, 2)
            openWith("NFL B 05: 13:00 Colts vs Titans")
            now += 240_000
            openWith("NFL B 05: 13:00 Giants vs Patriots")
            // Closing the sports reader cannot cancel the scheduled download.
            reader.cancelAndJoin()
        } finally {
            release.countDown()
            reader.cancel()
        }
        regular.await()
        assertEquals(PlaylistUpdateStatus.Updated, updates.status(owner, playlist, PlaylistUpdate.Guide))
        assertRequests(3, 2)
    }

    @Test fun bothUpdatesKeepTheLastSuccessfulReport() = runBlocking {
        val policy = PlaylistUpdatePolicy(16, 16)
        val updates = initial(policy)
        updates.visit()
        assertRequests(1, 1)
        assertEquals(PlaylistUpdateReport(PlaylistUpdateStatus.Updated, channels = 1),
            updates.report(owner, playlist, PlaylistUpdate.Channels))
        assertEquals(PlaylistUpdateReport(PlaylistUpdateStatus.Updated, sources = 1, checked = 1, listings = 1),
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
            assertEquals(0, updates.report(owner, playlist, PlaylistUpdate.Guide).listings)
            // Run through the first suspension so the manual caller has joined the pending request.
            async(start = CoroutineStart.UNDISPATCHED) {
                updates.refresh(owner, playlist, context.cacheDir, PlaylistUpdate.Guide, provider)
            }
        } finally {
            release.countDown()
        }
        scheduled.await()
        manual.await()
        assertEquals(1, updates.report(owner, playlist, PlaylistUpdate.Guide).listings)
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
