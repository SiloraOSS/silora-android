package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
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

    @Test fun accountSharesLoginAndIsolatesEachProfilesChannels() = runBlocking {
        val first = store("a", "1", "default")
        first.save(login)
        first.toggle(login, channel)
        val second = store("a", "1", "second")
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

    @Test fun signingOutRemovesAllProfileDataAndRejectsLateWrites() = runBlocking {
        val registry = AndroidServerRegistry(prefs, transitions)
        val tokens = EncryptedTokenManagerImpl(prefs, registry, transitions)
        val server = registry.addOrUpdate("https://silo.example")
        tokens.replaceAccountSession(serverId = server, accessToken = "test", refreshToken = "refresh", expiresIn = 3600)
        val account = requireNotNull(registry.activeAccountId.value)
        val first = store(server, account, "first")
        first.save(login)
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
        assertNull(store(server, account, "first").login())
        for (profile in listOf("first", "second")) {
            assertEquals(emptyMap(), store(server, account, profile).favorites(login))
        }
    }
}
