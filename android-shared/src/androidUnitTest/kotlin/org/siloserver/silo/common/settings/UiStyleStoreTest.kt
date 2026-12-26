package org.siloserver.silo.common.settings

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.siloserver.silo.common.store.AccountLocalData
import org.siloserver.silo.common.store.AccountScopedKeys
import org.siloserver.silo.network.AccountSignIn
import org.siloserver.silo.network.AndroidServerRegistry
import org.siloserver.silo.network.EncryptedTokenManagerImpl
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class UiStyleStoreTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val prefs = context.getSharedPreferences(UiStyleStore.PREFS_NAME, Context.MODE_PRIVATE)
    private val registryPrefs = context.getSharedPreferences("test_ui_style_registry", Context.MODE_PRIVATE)
    private val registry = AndroidServerRegistry(registryPrefs)
    private val tokens = EncryptedTokenManagerImpl(registryPrefs, registry)
    private val store = UiStyleStore(context, registry)

    @Test
    fun profilesInheritTheLegacyStyleUntilTheyChooseTheirOwn() = runTest {
        prefs.edit().putString("ui_style", "pokemon_yellow").commit()
        val server = registry.addOrUpdate("https://first.example")
        val account = signIn(server, "viewer")

        assertEquals(UiStyle.Pokemon, store.currentStyle())
        store.select(UiStyle.Default)
        assertEquals(UiStyle.Default, store.currentStyle())

        registry.setProfileId(server, "second-profile")
        assertEquals(UiStyle.Pokemon, store.currentStyle())
        store.select(UiStyle.Sigma)

        val reopenedRegistry = AndroidServerRegistry(registryPrefs)
        val reopened = UiStyleStore(context, reopenedRegistry)
        assertEquals(UiStyle.Sigma, reopened.currentStyle())
        reopenedRegistry.setAccountProfileId(account, "shared-id")
        assertEquals(UiStyle.Default, reopened.currentStyle())
        assertEquals("pokemon_yellow", prefs.getString("ui_style", null))
    }

    @Test
    fun styleObserverFollowsSelectionAndSwitchesAcrossAccountsAndServers() = runTest {
        val firstServer = registry.addOrUpdate("https://first.example")
        val firstAccount = signIn(firstServer, "first")
        val observed = mutableListOf<UiStyle>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            store.style.collect { observed += it }
        }
        runCurrent()

        store.select(UiStyle.Sigma)
        shadowOf(Looper.getMainLooper()).idle()
        runCurrent()
        assertEquals(listOf(UiStyle.Default, UiStyle.Sigma), observed)

        signIn(firstServer, "second")
        runCurrent()
        assertEquals(UiStyle.Default, observed.last())
        store.select(UiStyle.HiFi)
        shadowOf(Looper.getMainLooper()).idle()
        runCurrent()
        assertEquals(UiStyle.HiFi, observed.last())

        val secondServer = registry.addOrUpdate("https://second.example")
        signIn(secondServer, "first")
        runCurrent()
        assertEquals(UiStyle.Default, observed.last())

        registry.switchToAccount(firstServer, firstAccount)
        runCurrent()
        // Switching accounts closes the last profile until the viewer selects it again.
        assertEquals(UiStyle.Default, observed.last())
        registry.setProfileId(firstServer, "shared-id")
        runCurrent()
        assertEquals(UiStyle.Sigma, observed.last())

        registry.setProfileId(firstServer, "second-profile")
        runCurrent()
        assertEquals(UiStyle.Default, observed.last())
    }

    @Test
    fun incompleteIdentityCannotOverwriteTheLegacyFallback() = runTest {
        store.select(UiStyle.HiFi)
        assertEquals(UiStyle.Default, store.currentStyle())
        assertTrue(prefs.all.isEmpty())

        prefs.edit().putString("ui_style", "pokemon").commit()
        val server = registry.addOrUpdate("https://first.example")
        store.select(UiStyle.Sigma)
        signIn(server, "viewer")
        registry.setProfileId(server, null)
        store.select(UiStyle.HiFi)

        assertEquals(UiStyle.SiloraRed, store.currentStyle())
        assertEquals(mapOf("ui_style" to "pokemon"), prefs.all)
    }

    @Test
    fun accountCleanupRemovesOnlyTheDepartedAccountsStyles() = runTest {
        prefs.edit().putString("ui_style", "silo").commit()
        val server = registry.addOrUpdate("https://first.example")
        val firstAccount = signIn(server, "first")
        store.select(UiStyle.Sigma)
        signIn(server, "second")
        store.select(UiStyle.HiFi)

        assertTrue(tokens.signOutAccount(server, firstAccount))
        AccountLocalData(context, registry).reconcile(dropSettledLegacy = true)

        assertFalse(prefs.all.keys.any { firstAccount in AccountScopedKeys.accountIdsIn(it) })
        assertEquals(UiStyle.HiFi, store.currentStyle())
        assertEquals("silo", prefs.getString("ui_style", null))
    }

    private suspend fun signIn(serverId: String, username: String): String {
        val account = requireNotNull(
            tokens.replaceAccountSession(
                serverId = serverId,
                accessToken = "test-access",
                refreshToken = "test-refresh",
                expiresIn = 3600,
                account = AccountSignIn(serverUserId = username, username = username),
            ),
        )
        registry.setProfileId(serverId, "shared-id")
        return account
    }
}
