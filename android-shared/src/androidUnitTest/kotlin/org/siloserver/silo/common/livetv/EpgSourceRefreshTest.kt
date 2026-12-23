package org.siloserver.silo.common.livetv

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.IOException
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.asResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Pipe
import okio.buffer
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class EpgSourceRefreshTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val transitions = DefaultIdentityTransitionBarrier()
    private val store = LiveTvStore(
        context.getSharedPreferences("epg-refresh", 0), context.filesDir, "server", "account", "profile",
        transitions, transitions.generation.value,
    )
    private val login = ProviderLogin("https://provider.example", "member", "password")
    private val playlist = LivePlaylist(login)
    private val builtIn = EpgSource.PROVIDER
    private val local = checkNotNull(EpgSource.external("Local", "https://local.example/feed"))
    private val both = listOf(builtIn, local)
    private val requests = ConcurrentLinkedQueue<String>()
    @Volatile private var now = System.currentTimeMillis()
    @Volatile private var invalid = false
    @Volatile private var onLocal: () -> Unit = {}
    private val session = PlaylistRefreshes { now }
    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        val request = chain.request()
        val source = when (request.url.encodedPath) {
            "/xmltv.php" -> builtIn
            "/feed" -> local
            else -> throw IOException("Unexpected catalog or subscription request")
        }
        requests.add(source.id)
        if (source == local) onLocal()
        val title = if (source.isProvider) "Provider" else "Local"
        val body = if (invalid && source == local) "<tv><programme" else
            """<tv><programme channel="news" start="20991213000000" stop="20991213010000">
                <title>$title ${requests.count { it == source.id }}</title></programme></tv>"""
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
            .code(200).message("OK").body(body.toResponseBody()).build()
    }.build()
    private val provider = XtreamProvider(login.address, login.username, login.password, http)

    private suspend fun configure(sources: List<EpgSource>) {
        store.saveEpgSources(playlist, store.epgSources(playlist), sources)
        session.sourcesChanged(store, playlist)
    }

    private suspend fun setup(sources: List<EpgSource> = both) {
        store.savePlaylists(emptyList(), listOf(playlist))
        val lineup = GuideLineup(mapOf(7L to "news"), emptyMap(), listOf(LiveChannel(7L, "News")))
        store.saveCatalog(playlist, PlaylistCatalog(emptyList(), lineup))
        store.saveUpdatePolicy(playlist, PlaylistUpdatePolicy(0, 1))
        configure(sources)
    }

    private suspend fun checkDue(damaged: Set<String> = emptySet()) =
        session.check(store, playlist, context.cacheDir, provider, startup = false, damagedSources = damaged)

    private suspend fun title(source: EpgSource) =
        store.openGuide(playlist, source = source)?.use { it.programs(7L).single().title }

    private fun assertRequests(primary: Int, external: Int) {
        assertEquals(primary, requests.count { it == builtIn.id })
        assertEquals(external, requests.count { it == local.id })
    }

    @Test fun listingsAdvanceWhileBothSourcesAreStillStreaming() = runBlocking {
        setup()
        val feeds = listOf(Pipe(65536), Pipe(65536))
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            val feed = if (request.url.encodedPath == "/xmltv.php") feeds.first() else feeds.last()
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(feed.source.buffer().asResponseBody(null, -1)).build()
        }.build()
        val streaming = XtreamProvider(login.address, login.username, login.password, client)
        val request = async { session.refresh(store, playlist, context.cacheDir, PlaylistUpdate.Guide, streaming) }
        fun report() = session.report(store, playlist, PlaylistUpdate.Guide)
        val listing = """<programme channel="news" start="20990101000000" stop="20990101010000"><title>News</title></programme>"""
        val outputs = feeds.map { it.sink.buffer() }
        try {
            // Pad past the XML reader's buffer, leaving both documents open.
            outputs.forEach { it.writeUtf8("<tv>$listing").writeUtf8(" ".repeat(16384)).flush() }
            withTimeout(10_000) { while (report().listings < 2) delay(25) }
            assertEquals(PlaylistUpdateReport(PlaylistUpdateStatus.Updating, sources = 2, listings = 2), report())
            // Fetched listings include unmapped channels, even though the index drops them.
            outputs.first().writeUtf8(listing.replace("news", "other"))
            outputs.forEach { it.writeUtf8("</tv>") }
        } finally {
            outputs.forEach { it.close() }
        }
        request.await()
        assertEquals(PlaylistUpdateReport(PlaylistUpdateStatus.Updated, sources = 2, checked = 2, listings = 3), report())
    }

    @Test fun aMissingFeedBacksOffWithoutDelayingTheOtherFeedsScheduledUpdate() = runBlocking {
        setup(listOf(builtIn))
        checkDue()
        val due = checkNotNull(store.guideTimes(playlist)[builtIn]) + 3_600_000L
        configure(both)
        now = due - 10_000
        invalid = true
        checkDue()
        assertRequests(1, 1)
        assertNull(title(local))
        now = due
        checkDue()
        assertRequests(2, 1)
        assertEquals("Provider 2", title(builtIn))
        assertEquals(setOf(local.id), session.failedSources(store, playlist))
        // The provider was refreshed at the simulated hour mark. Disable
        // periodic requests to isolate just the missing feed's setup retry.
        store.saveUpdatePolicy(playlist, PlaylistUpdatePolicy(0, 0))
        invalid = false
        now += 49_999
        checkDue()
        assertRequests(2, 1)
        now++
        checkDue()
        assertRequests(2, 2)
        assertEquals("Local 2", title(local))
        assertTrue(session.failedSources(store, playlist).isEmpty())
    }

    @Test fun aBrokenReplacementKeepsItsOldGuideAndRepairOnlyFetchesTheDamagedSource() = runBlocking {
        setup()
        checkDue()
        val before = store.guideTimes(playlist)[local]
        invalid = true
        checkDue(damaged = both.map { it.id }.toSet())
        assertRequests(2, 2)
        assertEquals("Provider 2", title(builtIn))
        assertEquals("Local 1", title(local))
        assertEquals(before, store.guideTimes(playlist)[local])
        assertEquals(setOf(local.id), session.failedSources(store, playlist))
        now = System.currentTimeMillis() + 90_000L
        invalid = false
        checkDue(damaged = setOf(local.id))
        assertRequests(2, 3)
        assertEquals("Local 3", title(local))
        assertTrue(session.failedSources(store, playlist).isEmpty())
    }

    @Test fun cancellingTheOnlyReaderPreservesTheLastGuideAndAllowsAnImmediateRetry() = runBlocking {
        setup(listOf(builtIn.copy(enabled = false), local))
        checkDue()
        val saved = store.guideTimes(playlist)
        val entered = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        onLocal = {
            entered.complete(Unit)
            if (!release.await(15, TimeUnit.SECONDS)) throw IOException("Stalled")
        }
        val replacement = async { checkDue(damaged = setOf(local.id)) }
        try {
            withTimeout(10_000) {
                entered.await()
                replacement.cancelAndJoin()
            }
        } finally {
            release.countDown()
        }
        assertEquals("Local 1", title(local))
        assertEquals(saved, store.guideTimes(playlist))
        assertTrue(session.failedSources(store, playlist).isEmpty())

        onLocal = {}
        checkDue(damaged = setOf(local.id))
        assertRequests(0, 3)
        assertEquals("Local 3", title(local))
    }

    @Test fun priorityAndVisibilityChangesReuseFreshFilesAndManualUpdatesSkipDisabledSources() = runBlocking {
        setup()
        checkDue()
        now = System.currentTimeMillis() + 1_000L
        configure(both.reversed())
        checkDue()
        assertRequests(1, 1)
        configure(listOf(local, builtIn.copy(enabled = false)))
        session.refresh(store, playlist, context.cacheDir, PlaylistUpdate.Guide, provider)
        assertRequests(1, 2)
        configure(both.map { it.copy(enabled = false) })
        session.refresh(store, playlist, context.cacheDir, PlaylistUpdate.Guide, provider)
        assertRequests(1, 2)
        configure(both)
        now = System.currentTimeMillis() + 1_000L
        checkDue()
        assertRequests(1, 2)
        assertEquals("Provider 1", title(builtIn))
        assertEquals("Local 2", title(local))
    }

    @Test fun slowPreferredSourceCannotBlockItsSiblingOrPublishAfterBeingDisabled() = runBlocking {
        setup(both.reversed())
        val started = CompletableDeferred<Unit>()
        val release = CountDownLatch(1)
        onLocal = {
            started.complete(Unit)
            if (!release.await(15, TimeUnit.SECONDS)) throw IOException("Stalled")
        }
        val request = async { checkDue() }
        try {
            withTimeout(10_000L) {
                started.await()
                while (session.report(store, playlist, PlaylistUpdate.Guide).checked == 0) delay(25)
            }
            assertEquals("Provider 1", title(builtIn))
            assertEquals(PlaylistUpdateReport(PlaylistUpdateStatus.Updating, sources = 2, checked = 1, listings = 1),
                session.report(store, playlist, PlaylistUpdate.Guide))
            configure(listOf(local.copy(enabled = false), builtIn))
        } finally {
            release.countDown()
        }
        request.join()
        assertEquals(PlaylistUpdateReport(), session.report(store, playlist, PlaylistUpdate.Guide))
        configure(both)
        assertNull(title(local))
        assertEquals("Provider 1", title(builtIn))
        assertRequests(1, 1)
    }
}
