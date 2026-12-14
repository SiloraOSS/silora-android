package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.network.AndroidServerRegistry
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier
import org.siloserver.silo.network.EncryptedTokenManagerImpl
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LiveTvStoreTest {
    private val prefs = ApplicationProvider.getApplicationContext<Context>().getSharedPreferences("live-tv-test", 0)
    private val transitions = DefaultIdentityTransitionBarrier()
    private val login = ProviderLogin("https://provider.example", "member", "test-secret")
    private val channel = LiveChannel(20L, "News")
    private fun store(server: String, account: String, profile: String) =
        LiveTvStore(prefs, ApplicationProvider.getApplicationContext<Context>().filesDir, server, account, profile, transitions, transitions.generation.value)

    @Test fun allChannelsUsesProviderOrderAndKeepsUnlistedStreams() = runBlocking {
        val rows = """[
            {"stream_id":"20","name":"Sports","epg_channel_id":"sports"},
            {"stream_id":2,"name":"News","stream_icon":"news.png"},
            {"stream_id":20,"name":"Duplicate"},
            {"stream_id":0,"name":"Invalid"}
        ]"""
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("OK").body(rows.toResponseBody()).build()
        }.build()
        val lineup = XtreamProvider(login.address, login.username, login.password, http).guideLineup()
        assertEquals(listOf(LiveChannel(20, "Sports"), LiveChannel(2, "News")), lineup.channels)
        assertEquals("sports", lineup.guideIds[20])
        assertEquals("https://provider.example/news.png", lineup.logos[2]?.url)
        val first = store("a", "1", "default")
        first.cacheAllChannels(login, lineup.channels)
        assertEquals(lineup.channels, store("a", "1", "second").cachedChannels(login))
        assertNull(store("a", "2", "default").cachedChannels(login))
        assertNull(first.cachedChannels(login, LiveGroup("all", "Provider group")))
    }

    @Test fun accountSharesLoginAndIsolatesEachProfilesChannels() = runBlocking {
        val first = store("a", "1", "default")
        first.save(login)
        first.dismissGuideHelp()
        first.toggle(login, channel)
        val second = store("a", "1", "second")
        assertEquals(false, second.guideHelpDismissed())
        assertEquals(true, store("a", "1", "default").guideHelpDismissed())
        assertEquals(login.password, second.login()?.password)
        assertEquals(emptyMap(), second.favorites(login))
        second.toggle(login, LiveChannel(30L, "Sports"))

        assertEquals(mapOf(20L to "News"), store("a", "1", "default").favorites(login))
        assertEquals(mapOf(30L to "Sports"), second.favorites(login))
        for (other in listOf(store("a", "2", "default"), store("b", "1", "default"))) {
            assertNull(other.login())
            assertEquals(emptyMap(), other.favorites(login))
        }
        assertEquals(emptyMap(), first.toggle(login, channel))
        assertEquals(mapOf(30L to "Sports"), second.favorites(login))
    }

    @Test fun bulkFavoritesOnlyChangeRowsInTheEditedGroup() = runBlocking {
        val first = store("a", "1", "default")
        val outside = LiveChannel(10, "Outside")
        val sports = LiveChannel(30, "Sports")
        first.toggle(login, outside)
        val initial = first.toggle(login, channel)
        val edit = GuideEditor.Favorites(listOf(channel, sports), 0, initial.keys)
        edit.horizontal(right = false)
        assertEquals(initial, first.favorites(login))
        edit.horizontal(right = true)
        edit.select()
        assertEquals(mapOf(10L to "Outside", 30L to "Sports"), first.saveFavorites(login, edit))
        assertEquals(emptyMap(), store("a", "1", "other").favorites(login))
    }

    @Test fun savedMovesFollowStreamIdsInOnlyOneCategoryAndProfile() = runBlocking {
        val channels = listOf(channel, LiveChannel(21, "West"), LiveChannel(22, "East"))
        val edit = GuideEditor.Reorder(channels, 0)
        edit.select()
        edit.horizontal(right = true)
        assertEquals(listOf(21L, 22L, 20L), edit.channels.map { it.id })
        edit.horizontal(right = false)
        assertEquals(false, edit.changed)
        edit.moveTo(1)
        edit.moveTo(2)
        edit.select()
        val first = store("a", "1", "default")
        first.saveChannelOrder(login, "group-7", edit.channels)
        val reopened = store("a", "1", "default")
        val order = reopened.channelOrder(login, "group-7")
        assertEquals(listOf(21L, 22L, 20L), order)
        val fresh = listOf(LiveChannel(32, "New"), channel, LiveChannel(22, "Renamed"))
        assertEquals(listOf(fresh[2], channel, fresh[0]), fresh.inGuideOrder(order))
        assertEquals(emptyList(), reopened.channelOrder(login, "all"))
        assertEquals(emptyList(), reopened.channelOrder(login, "favorites"))
        assertEquals(emptyList(), store("a", "1", "other").channelOrder(login, "group-7"))
        assertEquals(emptyList(), reopened.channelOrder(ProviderLogin(login.address, "other", "test"), "group-7"))
    }

    @Test fun updatingAPasswordKeepsFavoritesAndDifferentLineupsDoNotReuseStreamIds() = runBlocking {
        val store = store("a", "1", "default")
        store.toggle(login, channel)
        val updated = ProviderLogin("https://provider.example/player_api.php", "member", "updated")
        store.save(updated)
        assertEquals(updated.password, store.login()?.password)
        assertEquals(mapOf(20L to "News"), store.favorites(updated))
        assertEquals(emptyMap(), store.favorites(ProviderLogin(login.address, "other", "test")))
        assertEquals(emptyMap(), store.favorites(ProviderLogin("https://other.example", "member", "test")))
    }

    @Test fun lineupIsSharedByProfilesAndScopedToTheAccountAndProvider() = runBlocking {
        val first = store("a", "1", "first")
        val second = store("a", "1", "second")
        val group = LiveGroup("20", "Local")
        first.cacheGroups(login, listOf(group))
        first.cacheChannels(login, group, listOf(channel))
        assertEquals(listOf(group), second.cachedGroups(login))
        assertEquals(listOf(channel), second.cachedChannels(login, group))
        assertNull(store("a", "2", "first").cachedGroups(login))
        assertNull(store("b", "1", "first").cachedGroups(login))
        assertNull(first.cachedChannels(ProviderLogin(login.address, "other", "pw"), group))
        first.cacheGroups(login, emptyList())
        first.cacheChannels(login, group, emptyList())
        assertEquals(emptyList(), second.cachedGroups(login))
        assertEquals(emptyList(), second.cachedChannels(login, group))
    }

    @Test fun favoritesReuseGroupLogosAcrossProfilesAndDropReplacedArtwork() = runBlocking {
        val first = store("a", "1", "first")
        val second = store("a", "1", "second")
        val group = LiveGroup("g", "Locals")
        val icon = ChannelLogo("https://images.example/news.png")
        val news = channel.copy(logo = icon)
        val signed = LiveChannel(31, "Sports", ChannelLogo("https://images.example/sport?token=private", false))
        first.cacheChannels(login, group, listOf(news, signed))
        assertEquals(mapOf(channel.id to icon), second.cachedLogos(login))
        assertEquals(emptyMap(), store("a", "2", "second").cachedLogos(login))
        second.cacheLogos(login, mapOf(news.id to icon, signed.id to signed.logo!!))
        assertEquals(mapOf(channel.id to icon), first.cachedLogos(login))
        first.cacheChannels(login, group, listOf(channel))
        assertEquals(emptyMap(), second.cachedLogos(login))
    }

    @Test fun historyKeepsTwentyUniqueChannelsPerProfileAndLineup() = runBlocking {
        val first = store("a", "1", "first")
        for (id in 1L..22L) first.recordChannel(login, LiveChannel(id, "Channel $id"))
        first.recordChannel(login, channel.copy(logo = ChannelLogo("https://images.example/private", false)))
        val reopened = store("a", "1", "first")
        val saved = reopened.recentChannels(ProviderLogin(login.address, login.username, "changed"))
        assertEquals(channel, saved.first())
        assertEquals(listOf(20L) + (22L downTo 3L).filterNot { it == 20L }, saved.map { it.id })
        assertEquals(emptyList(), store("a", "1", "second").recentChannels(login))
        assertEquals(emptyList(), store("a", "2", "first").recentChannels(login))
        assertEquals(emptyList(), reopened.recentChannels(ProviderLogin(login.address, "other", "test")))
        assertEquals(emptyMap(), reopened.favorites(login))
    }

    @Test fun signingOutRemovesAllProfileDataAndRejectsLateWrites() = runBlocking {
        val registry = AndroidServerRegistry(prefs, transitions)
        val tokens = EncryptedTokenManagerImpl(prefs, registry, transitions)
        val server = registry.addOrUpdate("https://silo.example")
        tokens.replaceAccountSession(serverId = server, accessToken = "test", refreshToken = "refresh", expiresIn = 3600)
        val account = requireNotNull(registry.activeAccountId.value)
        val first = store(server, account, "first")
        first.save(login)
        first.recordChannel(login, channel)
        first.toggle(login, channel)
        store(server, account, "second").toggle(login, channel)
        val group = LiveGroup("20", "Local")
        first.cacheGroups(login, listOf(group))
        first.cacheChannels(login, group, listOf(channel))
        tokens.signOutCurrentServer()
        org.siloserver.silo.common.store.ServerScopedJsonStatePurger(
            ApplicationProvider.getApplicationContext<Context>().filesDir,
        ).deleteAccountsExcept(registry.accounts.value.map { it.localAccountId }.toSet())
        assertNull(store(server, account, "first").cachedGroups(login))
        assertNull(store(server, account, "first").cachedChannels(login, group))
        assertFailsWith<CancellationException> { first.cacheGroups(login, listOf(group)) }
        assertFailsWith<CancellationException> { first.save(login) }
        assertFailsWith<CancellationException> { first.toggle(login, channel) }
        assertFailsWith<CancellationException> { first.recordChannel(login, channel) }
        assertEquals(emptyList(), store(server, account, "first").recentChannels(login))
        assertNull(store(server, account, "first").login())
        for (profile in listOf("first", "second")) {
            assertEquals(emptyMap(), store(server, account, profile).favorites(login))
        }
    }
}
