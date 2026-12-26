package org.siloserver.silo.tv.dvr

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.IOException
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.common.livetv.ChannelGroupLayout
import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.EpgAssignment
import org.siloserver.silo.common.livetv.EpgSource
import org.siloserver.silo.common.livetv.GuideLineup
import org.siloserver.silo.common.livetv.GuideProgram
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LivePlaylist
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.PlaylistCatalog
import org.siloserver.silo.common.livetv.PlaylistRefreshes
import org.siloserver.silo.common.livetv.PlaylistUpdate
import org.siloserver.silo.common.livetv.PlaylistUpdatePolicy
import org.siloserver.silo.common.livetv.ProviderLogin
import org.siloserver.silo.common.livetv.ScheduleEntry
import org.siloserver.silo.common.livetv.XtreamProvider
import org.siloserver.silo.common.livetv.clockSeconds
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DvrGuideTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val barrier = DefaultIdentityTransitionBarrier()
    private val store = LiveTvStore(context.getSharedPreferences("guide", 0), context.filesDir,
        "server", "account", "profile", barrier, barrier.generation.value)
    private val login = ProviderLogin("https://fixture.example", "fixture", "test")
    private val playlist = LivePlaylist(login, "Lineup")
    private val channel = DvrChannel(playlist.key, 1, "Station", playlist.name)
    private val first = LiveChannel(1, "Station")
    private val second = LiveChannel(2, "Another")
    private val catalog = PlaylistCatalog(emptyList(), GuideLineup(
        mapOf(1L to "one", 2L to "two"), emptyMap(), listOf(first, second),
    ))
    private val now = clockSeconds()
    private val show = DvrProgram(channel, now + 3600, now + 5400, "A Match")
    private val next = show.copy(start = show.start + 86400, end = show.end + 86400)
    private val rule = DvrRule(show, now)
    private val settings = DvrSettings(DvrDestination())
    private val library = DvrSchedule.saveRule(DvrLibrary(settings), rule, listOf(show), now)
    private val policy = PlaylistUpdatePolicy(channelsHours = 0, guideHours = 1)
    private val requests = AtomicInteger()
    private val externalRequests = AtomicInteger()
    private val unexpected = AtomicInteger()
    private val date = DateTimeFormatter.ofPattern("yyyyMMddHHmmss", Locale.US).withZone(ZoneOffset.UTC)
    @Volatile private var wall = System.currentTimeMillis()
    @Volatile private var fail = false
    @Volatile private var feed = listOf(show)
    @Volatile private var onDownload: () -> Unit = {}

    private val client = OkHttpClient.Builder().addInterceptor { chain ->
        val url = chain.request().url
        when (url.encodedPath) {
            "/xmltv.php" -> requests.incrementAndGet()
            "/extra.xml" -> externalRequests.incrementAndGet()
            else -> {
                unexpected.incrementAndGet()
                throw IOException("Unexpected request")
            }
        }
        onDownload()
        if (fail) throw IOException("Offline")
        val xml = feed.joinToString("", prefix = "<tv>", postfix = "</tv>") { row ->
            val start = date.format(Instant.ofEpochSecond(row.start))
            val end = date.format(Instant.ofEpochSecond(row.end))
            """<programme channel="one" start="$start" stop="$end"><title>${row.title}</title></programme>"""
        }
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
            .code(200).message("OK").body(xml.toResponseBody()).build()
    }.build()
    private fun reader() = DvrGuide(store, context.cacheDir, PlaylistRefreshes { wall }) {
        XtreamProvider(it.address, it.username, it.password, client)
    }

    private suspend fun setup(initial: PlaylistUpdatePolicy = policy) {
        store.savePlaylists(emptyList(), listOf(playlist))
        store.saveCatalog(playlist, catalog)
        store.saveUpdatePolicy(playlist, initial)
    }

    // The on-disk file uses the host clock. A frozen test clock from before
    // the write would signal a backwards clock adjustment to the update policy.
    private suspend fun afterWrite(elapsedMillis: Long = 0) {
        wall = requireNotNull(store.guideTimes(playlist)[EpgSource.PROVIDER]) + elapsedMillis
    }

    @Test fun closedSeriesSharesOneRefreshAndAddsNewAiringBeyondInitialDayOnce() = runBlocking {
        setup()
        val draft = DvrSchedule.saveRule(library, rule.copy(id = dvrId(), weekdays = (1..5).toSet()), listOf(show), now)
        val initial = reader().load(draft, now, refresh = true)
        val one = initial.apply(draft, now)
        assertEquals(1, requests.get())
        assertEquals(show.start, one.airings.single().program.start)
        val written = requireNotNull(store.guideTimes(playlist)[EpgSource.PROVIDER])
        assertEquals((written + 999) / 1000 + 3600, initial.nextCheck)
        // A new reader has no in-memory refresh history and uses persisted file times.
        afterWrite(3_599_999)
        reader().load(one, now, refresh = true)
        assertEquals(1, requests.get())
        feed = listOf(show, next, next)
        afterWrite(3_600_000)
        val updated = reader().load(one, now, refresh = true)
        assertEquals(2, requests.get())
        val both = updated.apply(one, now)
        assertEquals(listOf(show.start, next.start), both.airings.map { it.program.start })
        assertTrue(both.rules.all { it.through == next.end })
        assertEquals(both, updated.apply(both, now))
        assertEquals(0, unexpected.get())
    }

    @Test fun offMeansNoBackgroundDownloadIncludingSetupEvenWithOnStartEnabled() = runBlocking {
        setup(policy.copy(guideHours = 0, guideOnStart = true))
        val guide = reader()
        val missing = guide.load(library, now, refresh = true)
        assertNull(missing.nextCheck)
        assertEquals(DvrIssue.GuideStale, missing.apply(library, now).rules.single().issue)
        assertEquals(0, requests.get())
        assertEquals(DvrIssue.None, guide.update(playlist.key))
        assertEquals(1, requests.get())
        afterWrite(2 * 86_400_000L)
        feed = listOf(show, next)
        val cached = reader().load(library, now, refresh = true)
        assertNull(cached.nextCheck)
        assertEquals(show.end, cached.apply(library, now).rules.single().through)
        assertEquals(1, requests.get())
        assertEquals(0, unexpected.get())
    }

    @Test fun backgroundCheckWithMissingCatalogNeverStartsPlaylistSetup() = runBlocking {
        store.savePlaylists(emptyList(), listOf(playlist))
        store.saveUpdatePolicy(playlist, policy)
        val snapshot = reader().load(library, now, refresh = true)
        val state = snapshot.apply(library, now)
        assertEquals(DvrIssue.GuideStale, state.rules.single().issue)
        assertEquals(library.airings, state.airings)
        assertTrue(assertNotNull(snapshot.nextCheck) > now)
        assertEquals(0, requests.get())
        assertEquals(0, unexpected.get())
    }

    @Test fun foregroundAndClosedAppShareInFlightDownloadAndStartupStillRuns() = runBlocking {
        setup()
        val waiting = CountDownLatch(1)
        val release = CountDownLatch(1)
        onDownload = {
            waiting.countDown()
            check(release.await(10, TimeUnit.SECONDS))
        }
        val visits = PlaylistRefreshes { wall }
        val provider = XtreamProvider(login.address, login.username, login.password, client)
        val guide = DvrGuide(store, context.cacheDir, visits) { provider }
        val worker = async(Dispatchers.IO) { guide.load(library, now, refresh = true) }
        try {
            assertTrue(waiting.await(10, TimeUnit.SECONDS))
            // Enter refresh synchronously up to its first suspension, joining the worker.
            val manual = async(start = CoroutineStart.UNDISPATCHED) {
                visits.refresh(store, playlist, context.cacheDir, PlaylistUpdate.Guide, provider)
            }
            release.countDown()
            manual.await()
            assertEquals(show.end, worker.await().apply(library, now).rules.single().through)
            assertEquals(1, requests.get())
            assertTrue(visits.beginVisit(store, listOf(playlist)))
            assertEquals(0, unexpected.get())
        } finally {
            release.countDown()
        }
    }

    @Test fun newerXmlCorrectionReplacesTheWholeOldNativeRow() = runBlocking {
        setup()
        val old = GuideProgram(show.start, show.end, show.title, "")
        store.cacheSchedule(ChannelKey(playlist.key, 1), ScheduleEntry(listOf(old), now - 60))
        val shifted = show.copy(start = show.start + 600, end = show.end + 600)
        feed = listOf(shifted)
        val guide = reader()
        val current = guide.load(library, now, refresh = true).apply(library, now)
        assertEquals(shifted.start, guide.programs(channel, now).single().start)
        assertEquals(shifted.start, current.airings.single().program.start)
        assertEquals(library.airings.single().id, current.airings.single().id)
        assertEquals(1, requests.get())
        assertEquals(0, unexpected.get())
    }

    @Test fun failedRefreshKeepsKnownTimersAndAShorterHorizonDoesNotRemoveThem() = runBlocking {
        setup()
        feed = listOf(show, next)
        val known = reader().load(library, now, refresh = true).apply(library, now)
        assertEquals(2, known.airings.size)
        afterWrite(2 * 3_600_000L)
        fail = true
        val failed = reader().load(known, now, refresh = true).apply(known, now)
        assertEquals(known.airings, failed.airings)
        assertEquals(DvrIssue.GuideStale, failed.rules.single().issue)
        assertEquals(next.end, failed.rules.single().through)
        fail = false
        store.saveUpdatePolicy(playlist, policy.copy(guideDays = 1))
        val shorter = reader().load(failed, now, refresh = true).apply(failed, now)
        assertEquals(show.end, shorter.rules.single().through)
        assertEquals(known.airings, shorter.airings)
        assertEquals(0, unexpected.get())
    }

    @Test fun selectedSourcesKeepIndependentTimersAndInactiveRulesDoNotDownload() = runBlocking {
        setup()
        reader().load(library, now, refresh = true)
        afterWrite()
        val provider = EpgSource.PROVIDER
        val extra = requireNotNull(EpgSource.external("Extra", "https://extra.example/extra.xml"))
        store.saveEpgSources(playlist, listOf(provider), listOf(provider, extra))
        reader().load(library, now, refresh = true)
        assertEquals(1, requests.get())
        assertEquals(1, externalRequests.get())
        afterWrite(2 * 3_600_000L)
        val suspended = library.copy(rules = listOf(rule.copy(suspended = true)))
        assertNull(reader().load(suspended, now, refresh = true).nextCheck)
        val manual = DvrSchedule.save(DvrLibrary(settings), DvrAiring(show, DvrDestination(), now), now)
        assertNull(reader().load(manual, now, refresh = true).nextCheck)
        val disabled = playlist.copy(enabled = false)
        store.savePlaylists(listOf(playlist), listOf(disabled))
        assertNull(reader().load(library, now, refresh = true).nextCheck)
        assertEquals(1, requests.get())
        assertEquals(1, externalRequests.get())
        assertEquals(0, unexpected.get())
    }

    @Test fun correctedGuideRowsRemainOnTheChosenChannelAndRespectHiddenSearchPreference() = runBlocking {
        setup()
        feed = listOf(show.copy(start = now - 300, end = now + 100), show)
        val guide = reader()
        assertEquals(DvrIssue.None, guide.update(playlist.key))
        store.assignEpg(ChannelKey(playlist.key, 2), EpgAssignment(1, "one", "Station"))
        store.saveGroupLayouts(mapOf(playlist.key to ChannelGroupLayout(hiddenChannels = setOf(1L))))
        val selected = guide.channels().single()
        assertEquals(2L, selected.id)
        assertTrue(guide.programs(selected, now).all { it.channel == selected })
        val hits = guide.search("match", now)
        assertEquals(listOf(show.start, now - 300), hits.map { it.start })
        assertTrue(hits.all { it.channel.id == 2L })
        store.saveSearchIncludesHiddenChannels(true)
        assertEquals(4, guide.search("match", now).size)
        val mapped = rule.copy(program = show.copy(channel = selected))
        val timers = DvrSchedule.saveRule(DvrLibrary(settings), mapped, guide.programs(selected, now), now)
        store.assignEpg(ChannelKey(playlist.key, 2), null)
        val reset = guide.load(timers, now).apply(timers, now)
        assertEquals(DvrIssue.GuideStale, reset.rules.single().issue)
        assertEquals(timers.airings, reset.airings)
        assertTrue(reset.airings.all { it.program.channel.id == 2L })
        assertEquals(1, requests.get())
        assertEquals(0, unexpected.get())
    }

    @Test fun passwordRotationPreservesCoverageButReusingStreamIdOnAnotherLoginDoesNot() = runBlocking {
        setup()
        val guide = reader()
        assertEquals(DvrIssue.None, guide.update(playlist.key))
        val rotated = playlist.copy(login = login.copy(password = "changed"))
        store.savePlaylists(listOf(playlist), listOf(rotated))
        assertEquals(show.start, guide.programs(channel, now).single().start)
        val other = playlist.copy(login = login.copy(username = "second"))
        store.savePlaylists(listOf(rotated), listOf(rotated, other))
        store.saveCatalog(other, catalog)
        assertEquals(DvrIssue.None, guide.update(other.key))
        val result = guide.search("match", now)
        assertEquals(listOf("Lineup", "Lineup (2)"), result.map { it.channel.source })
        assertEquals(listOf(rotated.key, other.key), result.map { it.channel.playlist })
        store.removePlaylist(listOf(rotated, other), rotated)
        val missing = guide.load(library, now, refresh = true)
        assertTrue(missing.rows.isEmpty())
        assertNull(missing.nextCheck)
        assertEquals(library, missing.apply(library, now))
        assertEquals(2, requests.get())
        assertEquals(0, unexpected.get())
    }
}
