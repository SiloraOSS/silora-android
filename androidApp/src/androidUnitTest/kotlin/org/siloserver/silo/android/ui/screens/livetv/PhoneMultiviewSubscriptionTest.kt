package org.siloserver.silo.android.ui.screens.livetv

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.PlaylistRefreshes
import org.siloserver.silo.common.livetv.ProviderLogin
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PhoneMultiviewSubscriptionTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val store = LiveTvStore(context.getSharedPreferences("phone-mv", 0), context.filesDir,
        "local", "local", "viewer", DefaultIdentityTransitionBarrier(), 0)
    private val login = ProviderLogin("https://example.test", "viewer", "test")
    private var accountRequests = 0
    private val http = OkHttpClient.Builder().addInterceptor { chain ->
        val body = when {
            chain.request().url.queryParameter("action") == "get_live_categories" -> "[]"
            ++accountRequests == 1 -> """{"user_info":{"auth":1,"max_connections":"1","active_cons":"0"}}"""
            else -> """{"user_info":{"auth":1,"active_cons":"1"}}"""
        }
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
            .code(200).message("OK").body(body.toResponseBody()).build()
    }.build()

    @Test fun setupLimitSurvivesEditsAndMissingCountsButNotAChangedLogin() = runBlocking {
        val catalog = PhoneLiveCatalog(store, PlaylistRefreshes(), context.cacheDir, http)
        val item = catalog.save(null, login, "First")
        val key = item.key
        assertEquals(1, catalog.multiviewSources(emptyList()).cap(key))
        catalog.save(item, login, "Renamed")
        val sources = catalog.multiviewSources(emptyList())
        sources.saveLimit(key, 2)
        assertEquals(1, accountRequests)
        val counts = requireNotNull(sources.account(key)).check()
        assertEquals(2, accountRequests)
        assertEquals(1, counts.limit)
        assertEquals(1, counts.active)
        assertEquals(1, sources.cap(key))
        val other = catalog.save(catalog.playlists.single(), login.copy(username = "second"), "Other")
        assertNull(catalog.multiviewSources(emptyList()).cap(other.key))
    }

    @Test fun limitEditorCountsEveryPlayingAliasButKeepsOtherSubscribersSeparate() = runBlocking {
        val catalog = PhoneLiveCatalog(store, PlaylistRefreshes(), context.cacheDir, http)
        val a = catalog.save(null, login, "First")
        val b = catalog.save(null, login.copy(address = "https://mirror.test"), "Second")
        val c = catalog.save(null, login.copy(username = "second"), "Other")
        val sources = catalog.multiviewSources(emptyList())
        val channels = listOf(LiveChannel(1, "A", playlist = a.key), LiveChannel(2, "B", playlist = b.key),
            LiveChannel(1, "C", playlist = c.key))
        assertEquals(channels.take(2), sources.occupiedChannels(b.key, channels))
        assertEquals(channels.takeLast(1), sources.occupiedChannels(c.key, channels))
        assertFalse(sources.allConnectionsInUse(channels.take(2)))
        // The other subscription has no known limit yet. Browsing must not probe it.
        assertFalse(sources.allConnectionsInUse(channels))
        sources.saveLimit(c.key, 1)
        assertTrue(sources.allConnectionsInUse(channels))
        assertTrue(sources.allConnectionsInUse(listOf(channels[1], channels[2])))
        sources.saveLimit(c.key, 2)
        assertFalse(sources.allConnectionsInUse(channels))
        assertEquals(3, accountRequests)
    }
}
