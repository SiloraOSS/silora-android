package org.siloserver.silo.common.livetv

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class MultiviewSportsTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val store = LiveTvStore(context.getSharedPreferences("sports-mv", 0), context.filesDir,
        "local", "local", "viewer", DefaultIdentityTransitionBarrier(), 0)
    private val http = OkHttpClient.Builder().addInterceptor { error("Browsing must not make a provider request") }.build()

    private fun guide(
        host: String,
        user: String,
        limit: Int? = null,
        transport: LiveTransport = LiveTransport.MpegTs,
        enabled: Boolean = true,
    ): PlaylistGuide {
        val login = ProviderLogin("https://$host.invalid", user, "example")
        return PlaylistGuide(LivePlaylist(login, "Sports", enabled, limit, transport),
            XtreamProvider(login.address, login.username, login.password, http), store)
    }

    private fun sources(vararg guides: PlaylistGuide) =
        MultiviewSources(guides.associateBy { it.key }, store::saveConnectionLimit, emptyList(), emptyMap(), emptyList())

    @Test fun aliasesAndKnownLimitsAreCheckedLocallyWithoutBorrowingAnotherTile() {
        val first = guide("local", "one", 3)
        val mirror = guide("mirror", "one", 2)
        val second = guide("other", "two", 1)
        val hls = guide("other", "three", transport = LiveTransport.Hls)
        val disabled = guide("other", "four", enabled = false)
        val unknown = guide("other", "five")
        val catalog = sources(first, mirror, second, hls, disabled, unknown)
        assertTrue(hls.key in catalog.sportsSources)
        assertFalse(hls.key in catalog.keys)
        assertFalse(disabled.key in catalog.sportsSources)
        val a = LiveChannel(1, "Regional", playlist = first.key)
        val b = LiveChannel(2, "Alternate", playlist = mirror.key)
        val c = a.copy(playlist = second.key)
        val next = LiveChannel(3, "Arena", playlist = first.key)
        val playing = listOf(a, b, c)
        assertEquals(MultiviewProblem.Duplicate, catalog.sportsProblem(a.copy(playlist = mirror.key), playing))
        assertEquals(MultiviewProblem.Duplicate, catalog.sportsProblem(a, playing, a.key))
        assertNull(catalog.sportsProblem(c, listOf(a, b)))
        assertEquals(MultiviewProblem.OtherPlaylist, catalog.sportsProblem(next.copy(playlist = hls.key), playing))
        assertEquals(MultiviewProblem.OtherPlaylist, catalog.sportsProblem(next.copy(playlist = disabled.key), playing))
        assertEquals(MultiviewProblem.Full, catalog.sportsProblem(next, playing))
        assertEquals(MultiviewProblem.Full, catalog.sportsProblem(next, playing, c.key))
        assertNull(catalog.sportsProblem(next, playing, b.key))
        assertEquals(MultiviewProblem.NotReady, catalog.sportsProblem(next, playing, ChannelKey(first.key, 77)))
        val other = next.copy(playlist = second.key)
        assertEquals(MultiviewProblem.SingleConnection, catalog.sportsProblem(other, playing))
        assertNull(catalog.sportsProblem(other, playing, c.key))
        assertNull(catalog.sportsProblem(other.copy(playlist = unknown.key), playing))
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun explicitSelectionsUseTheExistingOwnerAndFailureOnlyReleasesTheTarget() = runTest {
        val guide = guide("local", "one", limit = 4)
        val catalog = sources(guide)
        val (primary, home, away, fight, next) = (1L..5L).map { LiveChannel(it, "Feed $it", playlist = guide.key) }
        val view = LiveMultiview<AutoCloseable>()
        val open = mutableSetOf<ChannelKey>()
        var active = 1
        var polls = 0
        view.begin(primary.key, this, { true }, {
            MultiviewAccount(guide.key, null, 4) {
                polls++
                XtreamConnections(4, active)
            }
        }, capacity = { 4 }) { channel, _ ->
            open.add(channel.key)
            AutoCloseable { open.remove(channel.key) }
        }
        fun playing() = listOf(primary) + view.slots.map { it.channel }
        repeat(8) { assertNull(catalog.sportsProblem(home, playing())) }
        assertEquals(0, polls)
        for (feed in listOf(home, away, fight)) {
            assertNull(catalog.sportsProblem(feed, playing()))
            view.add(feed)
            advanceUntilIdle()
        }
        assertEquals(3, polls)
        assertEquals(setOf(home.key, away.key, fight.key), open)
        assertEquals(MultiviewProblem.Full, catalog.sportsProblem(next, playing()))
        // Another device occupies the available connection while we drain.
        assertNull(catalog.sportsProblem(next, playing(), away.key))
        active = 4
        view.add(next, replaceKey = away.key)
        advanceUntilIdle()
        assertEquals(MultiviewProblem.Full, view.problem)
        assertEquals(setOf(home.key, fight.key), open)
        active = 3
        view.add(next)
        advanceUntilIdle()
        assertEquals(5, polls)
        assertNull(view.problem)
        assertEquals(setOf(home.key, fight.key, next.key), open)
        view.close()
        assertTrue(open.isEmpty())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun changedEventDuringAccountCheckDoesNotOpenTheReusedSlot() = runTest {
        val guide = guide("local", "one", limit = 4)
        val (primary, survivor, old, game) = (1L..4L).map { LiveChannel(it, "Feed $it", playlist = guide.key) }
        guide.catalog = listOf(primary, survivor, old, game)
        var current = sources(guide)
        val view = LiveMultiview<AutoCloseable>()
        val opened = mutableSetOf<ChannelKey>()
        val polled = CompletableDeferred<Unit>()
        val reply = CompletableDeferred<XtreamConnections>()
        var defer = false
        view.begin(primary.key, this, { true }, {
            MultiviewAccount(guide.key, null, 4) {
                if (defer) {
                    polled.complete(Unit)
                    reply.await()
                } else XtreamConnections(4, 1)
            }
        }, capacity = { 4 }) { channel, _ ->
            opened.add(channel.key)
            AutoCloseable { opened.remove(channel.key) }
        }
        view.add(survivor)
        advanceUntilIdle()
        view.add(old)
        advanceUntilIdle()
        defer = true
        view.add(game, replaceKey = old.key, stillCurrent = current.sportsCheck(game) { current })
        polled.await()
        // Same stream ID, different event while the old tile drains and the account check is pending.
        val changed = game.copy(name = "Another game")
        guide.catalog = listOf(primary, survivor, old, changed)
        reply.complete(XtreamConnections(4, 2))
        advanceUntilIdle()
        assertEquals(MultiviewProblem.ListingChanged, view.problem)
        assertEquals(setOf(survivor.key), opened)
        assertEquals(listOf(survivor.key), view.slots.map { it.channel.key })

        // A new selection survives an ordinary source wrapper rebuild, but not a removed playlist.
        val check = current.sportsCheck(changed) { current }
        current = sources(guide)
        view.add(changed, stillCurrent = check)
        advanceUntilIdle()
        assertNull(view.problem)
        assertEquals(setOf(survivor.key, changed.key), opened)
        current = sources()
        assertFalse(check())
        view.close()
        assertTrue(opened.isEmpty())
    }

    @Test fun scorePrivacyPreservesOrdinaryChannelAndTeamNames() {
        for (name in listOf("US ABC Baltimore MD", "US FOX Rapid City SD", "WIN Sports+", "UD Las Palmas")) {
            assertEquals(name, name.sportsDisplayText(true))
            assertEquals(name, LiveChannel(1, name).sportsDisplayName(true, "Live channel"))
        }
        for (result in listOf("Vega by MD", "Knight via UD", "Vega (SD)", "Vega UD 12", "Vega SD over Knight")) {
            assertEquals("", result.sportsDisplayText(true))
        }
    }

    @Test fun activeAndOriginalNamesAreRedactedOnlyForPresentation() {
        val channel = LiveChannel(42, "Team A 3–2 Team B", playlist = "local", originalName = "A wins by TKO")
        assertEquals("Channel", channel.sportsDisplayName(true, "Channel"))
        assertEquals("", channel.providerName.sportsDisplayText(true))
        assertEquals(channel.name, channel.sportsDisplayName(false, "Channel"))
        assertEquals("Arena", "Arena".sportsDisplayText(true))
        assertEquals("A wins by TKO", channel.providerName)
    }
}
