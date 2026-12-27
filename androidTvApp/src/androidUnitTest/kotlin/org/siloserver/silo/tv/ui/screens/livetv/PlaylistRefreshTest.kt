package org.siloserver.silo.tv.ui.screens.livetv

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.livetv.PlaylistRefreshes
import org.siloserver.silo.network.DefaultIdentityTransitionBarrier

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [35])
class PlaylistRefreshTest {
    @get:Rule val ui = createAndroidComposeRule<ComponentActivity>()

    @Test fun startupSurvivesNavigationButResetsWhenTheActivityStoreIsCleared() {
        val context = ui.activity.applicationContext
        val store = LiveTvStore(context.getSharedPreferences("startup", 0), context.filesDir,
            "server", "account", "profile", DefaultIdentityTransitionBarrier(), 0)
        val coordinator = PlaylistRefreshes()
        val entry = mutableStateOf<ViewModelStoreOwner?>(null)
        val starts = mutableListOf<Boolean>()
        ui.setContent {
            entry.value?.let { owner ->
                CompositionLocalProvider(LocalViewModelStoreOwner provides owner) {
                    val session = playlistVisitSession()
                    LaunchedEffect(owner) { starts += coordinator.beginVisit(store, session = session) }
                }
            }
        }
        fun visit() {
            val owner = object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() }
            ui.runOnIdle { entry.value = owner }
            ui.runOnIdle { entry.value = null }
            ui.runOnIdle { owner.viewModelStore.clear() }
        }
        visit()
        visit()
        // Simulate finishing the activity while the DVR coordinator survives.
        ui.runOnIdle { ui.activity.viewModelStore.clear() }
        visit()
        assertEquals(listOf(true, false, true), starts)
    }
}
