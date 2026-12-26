package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.common.livetv.ChannelLogo
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.LiveGroup
import org.siloserver.silo.common.livetv.LivePlaylist
import org.siloserver.silo.common.livetv.LiveTransport
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.MultiviewSources
import org.siloserver.silo.common.livetv.PlaylistGuide
import org.siloserver.silo.common.livetv.ProviderLogin
import org.siloserver.silo.common.livetv.XtreamProvider
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class MultiviewSourcesTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val store = LiveTvStore(context.getSharedPreferences("mv-sources", 0), context.filesDir,
        "local", "local", "viewer", DefaultIdentityTransitionBarrier(), 0)
    private val login = ProviderLogin("https://example.test", "member", "original")

    private fun guide(login: ProviderLogin, verified: Int? = null): PlaylistGuide {
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .request(chain.request())
                .body("""{"user_info":{"auth":1,"max_connections":"1","active_cons":"0"}}""".toResponseBody())
                .build()
        }.build()
        val provider = XtreamProvider(login.address, login.username, login.password, http)
        return PlaylistGuide(LivePlaylist(login, "Sports", verifiedConnections = verified), provider, store)
    }

    @Test fun namedGroupsReachBeyondTheAllChannelsLimitAndKeepPlaylistArtwork() = runBlocking {
        val guide = guide(login)
        val group = LiveGroup("late", "Sports")
        val last = LiveChannel(99_999, "Final", groupId = group.id)
        val rows = List(ALL_CHANNELS_LIMIT) { LiveChannel(it.toLong(), "News", groupId = "first") } + last
        val logo = ChannelLogo("https://example.test/league.png")
        guide.loadLogos(mapOf(last.id to logo))
        val result = guide.multiviewChannels(store, group, rows, retry = false)
        assertEquals(listOf(last.copy(playlist = guide.key, logo = logo)), result)
        assertEquals(ALL_CHANNELS_LIMIT, guide.multiviewChannels(store, null, rows, retry = false).size)
    }

    @Test fun missingCategoryIdsLoadOnlyGroupMetadataAndReuseCachedNames() = runBlocking {
        val calls = mutableListOf<String?>()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val url = chain.request().url
            calls += url.queryParameter("action")
            assertEquals("seven", url.queryParameter("category_id"))
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""[{"stream_id":17,"name":"Concert"}]""".toResponseBody()).build()
        }.build()
        val playlist = LivePlaylist(login)
        store.savePlaylists(emptyList(), listOf(playlist))
        val guide = PlaylistGuide(playlist, XtreamProvider(login.address, login.username, login.password, http), store)
        val group = LiveGroup("seven", "Music")
        val rows = listOf(LiveChannel(17, "Concert"))
        repeat(2) {
            val loaded = guide.multiviewChannels(store, group, rows, retry = false)
            assertEquals(listOf(rows.single().copy(playlist = playlist.key)), loaded)
        }
        assertEquals(listOf<String?>("get_live_streams"), calls)
    }

    @Test fun hlsPlaylistCannotBeAddedAsATileButStillCountsForSharedLimits() {
        val first = guide(login, verified = 3)
        val alias = guide(login.copy(address = "https://mirror.test"), verified = 2)
        val hls = PlaylistGuide(alias.playlist.copy(transport = LiveTransport.Hls), alias.provider, store)
        val sources = MultiviewSources(listOf(first, hls).associateBy { it.key }, store::saveConnectionLimit,
            emptyList(), emptyMap(), emptyList()) {}
        assertEquals(listOf(first.key), sources.keys)
        assertNull(sources.provider(hls.key))
        assertNull(sources.account(hls.key))
        assertEquals(2, sources.cap(first.key))
        assertNotEquals(sources.name(first.key), sources.name(hls.key))
    }

    @Test fun aliasesShareTheLowestVerifiedAndReportedLimitsTransitively() = runBlocking {
        val primary = guide(login, verified = 4)
        val mirror = guide(login.copy(address = "https://mirror.test"))
        val rotated = guide(login.copy(address = "http://Mirror.test.:8080/path", username = "MEMBER",
            password = "updated"), verified = 2)
        val different = guide(login.copy(username = "second"))
        val another = guide(login.copy(address = "https://another.test", password = "unrelated"))
        val guides = listOf(primary, rotated, different, mirror, another)
        store.savePlaylists(emptyList(), guides.map { it.playlist })
        val sources = MultiviewSources(guides.associateBy { it.key }, store::saveConnectionLimit, emptyList(), emptyMap(), emptyList()) {}
        assertEquals(sources.subscription(primary.key), sources.subscription(mirror.key))
        assertEquals(sources.subscription(primary.key), sources.subscription(rotated.key))
        assertNotEquals(sources.subscription(primary.key), sources.subscription(different.key))
        assertNotEquals(sources.subscription(primary.key), sources.subscription(another.key))
        assertEquals(2, sources.verified(primary.key))
        assertEquals(2, sources.cap(mirror.key))
        assertNull(sources.cap(different.key))

        sources.saveLimit(rotated.key, null)
        assertEquals(4, sources.verified(mirror.key))
        assertNull(store.playlists().first { it.key == rotated.key }.verifiedConnections)
        mirror.provider.connections()
        assertEquals(1, sources.cap(primary.key))
        assertEquals(1, sources.cap(rotated.key))
        assertNull(sources.cap(different.key))
    }

    @Test fun qualifiedPhoneRowsReuseTheFullCatalogAndFilterCombinedGroupsByPlaylist() {
        val first = guide(login)
        val other = guide(login.copy(username = "other"))
        val group = listOf(LiveChannel(1, "Sports", playlist = first.key))
        val sameId = group.first().copy(playlist = other.key)
        val sources = MultiviewSources(mapOf(first.key to first), store::saveConnectionLimit, group,
            emptyMap(), emptyList(), qualifiedRows = true)
        assertSame(group, sources.lineup(first.key).group)

        val catalog = listOf(sameId, sameId.copy(id = 2))
        val guides = listOf(first, other).associateBy { it.key }
        val loaded = MultiviewSources(guides, store::saveConnectionLimit, group,
            mapOf(sameId.key to sameId.name), group, qualifiedRows = true)
        assertTrue(loaded.lineup(other.key).loading)
        other.catalog = catalog
        assertSame(catalog, loaded.lineup(other.key).group)
        assertEquals(listOf(sameId), loaded.lineup(other.key).favorites)
        assertTrue(loaded.lineup(other.key).recent.isEmpty())

        val mixed = MultiviewSources(guides, store::saveConnectionLimit, group + sameId,
            emptyMap(), emptyList(), qualifiedRows = true)
        assertEquals(group, mixed.lineup(first.key).group)
        assertEquals(listOf(sameId), mixed.lineup(other.key).group)
    }

    @Test fun aSecondPlaylistCanLoadAfterOpeningWithoutMixingIdsNamesOrLogos() {
        val first = guide(login)
        val other = guide(login.copy(username = "other"))
        val one = LiveChannel(1, "Sports", playlist = first.key)
        val two = one.copy(playlist = other.key)
        val logo = ChannelLogo("https://other.test/sports.png")
        other.loadLogos(mapOf(1L to logo))
        var requested: String? = null
        val sources = MultiviewSources(listOf(first, other).associateBy { it.key }, store::saveConnectionLimit, listOf(one),
            mapOf(one.key to one.name, two.key to two.name), listOf(two, one)) { requested = it }

        assertEquals(listOf(first.key, other.key), sources.keys)
        assertNotEquals(sources.name(first.key), sources.name(other.key))
        assertSame(other.provider, sources.provider(other.key))
        assertNull(sources.provider("missing"))
        assertEquals(listOf(one), sources.lineup(first.key).group)
        assertFalse(sources.lineup(first.key).allChannels)
        assertNull(requested)
        sources.load(other.key)
        assertEquals(other.key, requested)
        assertTrue(sources.lineup(other.key).loading)
        other.catalog = listOf(LiveChannel(1, "Sports"))
        val loaded = sources.lineup(other.key)
        assertTrue(loaded.allChannels)
        assertFalse(loaded.loading)
        assertEquals(listOf(two.copy(logo = logo)), loaded.group)
        assertEquals(loaded.group, loaded.favorites)
        assertEquals(loaded.group, loaded.recent)
        other.catalog = other.catalog.orEmpty() + LiveChannel(2, "Weather")
        val filtered = MultiviewSources(listOf(first, other).associateBy { it.key }, store::saveConnectionLimit,
            listOf(one, two), mapOf(one.key to one.name, two.key to two.name), listOf(two, one),
            allChannelsLimit = 1, hiddenChannels = setOf(two.key))
        assertEquals(listOf(one), filtered.lineup(first.key).group)
        assertEquals(listOf(2L), filtered.lineup(other.key).group.map { it.id })
        assertTrue(filtered.lineup(other.key).favorites.isEmpty())
        assertTrue(filtered.lineup(other.key).recent.isEmpty())
        sources.load(null)
        assertNull(requested)
    }
}
