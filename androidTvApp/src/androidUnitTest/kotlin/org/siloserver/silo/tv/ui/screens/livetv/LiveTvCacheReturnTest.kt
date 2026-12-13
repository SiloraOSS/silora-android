package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.semantics.SemanticsActions
import androidx.test.core.app.ApplicationProvider
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier
import kotlin.test.assertTrue

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class LiveTvCacheReturnTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun returnOpensGroupsAndFavoritesWhileProviderIsBlocked() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("lineup-test", 0)
        val transitions = DefaultIdentityTransitionBarrier()
        fun store() = LiveTvStore(prefs, context.filesDir, "server", "account", "profile", transitions, 0)
        val login = ProviderLogin("https://test.invalid", "viewer", "example")
        val group = LiveGroup("7", "Sports")
        val channel = LiveChannel(42, "Match channel")
        runBlocking {
            store().save(login)
            store().cacheGroups(login, listOf(group))
            store().cacheChannels(login, group, listOf(channel))
            store().toggle(login, LiveChannel(11, "Favorite channel"))
        }
        val pending = CountDownLatch(1)
        val release = CountDownLatch(1)
        val http = OkHttpClient.Builder().addInterceptor {
            pending.countDown()
            release.await(45, TimeUnit.SECONDS)
            throw IOException("Test provider offline")
        }.build()
        val reopened = store()
        ui.setContent {
            TvLiveScreen(reopened) { XtreamProvider(it.address, it.username, it.password, http) }
        }
        try {
            awaitText("Sports")
            assertTrue(pending.await(3, TimeUnit.SECONDS))
            ui.onNodeWithText("Favorites").performSemanticsAction(SemanticsActions.OnClick)
            awaitText("Favorite channel")
            ui.runOnUiThread { ui.activity.onBackPressedDispatcher.onBackPressed() }
            ui.onNodeWithText("Sports").performSemanticsAction(SemanticsActions.OnClick)
            awaitText("Match channel")
            release.countDown()
            awaitText("Showing the saved lineup. The provider could not refresh it.")
            ui.onNodeWithText("Match channel").assertIsDisplayed()
        } finally {
            release.countDown()
        }
    }

    private fun awaitText(text: String) {
        ui.waitUntil(10_000) { ui.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty() }
        ui.onNodeWithText(text).assertIsDisplayed()
    }
}
