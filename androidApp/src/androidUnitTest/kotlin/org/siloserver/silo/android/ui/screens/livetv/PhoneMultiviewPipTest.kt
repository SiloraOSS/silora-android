package org.siloserver.silo.android.ui.screens.livetv

import android.app.Activity
import android.app.Application
import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.siloserver.silo.common.pip.SiloPictureInPictureCoordinator
import org.siloserver.silo.common.pip.SiloPictureInPicturePlaybackState
import org.siloserver.silo.common.pip.SiloPictureInPictureSurface

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PhoneMultiviewPipTest {
    @get:Rule
    val compose = createComposeRule()

    class Host : Activity() {
        lateinit var params: PictureInPictureParams
        override fun setPictureInPictureParams(params: PictureInPictureParams) {
            this.params = params
        }
    }

    private val coordinator = SiloPictureInPictureCoordinator()
    private val mobile = SiloPictureInPictureSurface.Mobile
    private val live = SiloPictureInPicturePlaybackState(
        videoActive = true,
        isPlaying = true,
        usePlaybackServiceActions = false,
    )
    private lateinit var host: Host
    private lateinit var pip: PhonePip
    private var state by mutableStateOf(live)
    private var multiview by mutableStateOf(false)
    private var visible by mutableStateOf(true)

    private fun start() {
        host = Robolectric.buildActivity(Host::class.java).setup().get()
        shadowOf(host.packageManager).setSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE, true)
        compose.setContent {
            if (visible) pip = rememberPhonePip(host, coordinator, state, multiview)
        }
    }

    private fun assertBlocked() {
        assertFalse(host.params.isAutoEnterEnabled)
        assertFalse(coordinator.enterPictureInPictureIfEligible(host, mobile))
        assertFalse(coordinator.enterPictureInPictureOnRequest(host, mobile))
    }

    @Test
    fun confirmingAnAddBlocksHomeImmediatelyEvenBeforeTheNextFrame() {
        start()
        compose.runOnIdle {
            assertTrue(host.params.isAutoEnterEnabled)
            pip.beforeAdd()
            assertBlocked()
            multiview = true
        }
        compose.runOnIdle {
            assertBlocked()
            state = live.copy(videoWidth = 4, videoHeight = 3)
        }
        compose.runOnIdle {
            assertBlocked()
            multiview = false
        }
        compose.runOnIdle {
            assertTrue(host.params.isAutoEnterEnabled)
            assertTrue(coordinator.canOfferPictureInPicture(host, mobile))
            visible = false
        }
        compose.runOnIdle { assertBlocked() }
    }

    @Test
    fun immediateRefusalRestoresEligibilityEvenWithoutAChangeInPlayerOrSlotCount() {
        start()
        compose.runOnIdle {
            pip.beforeAdd()
            assertBlocked()
        }
        compose.runOnIdle { assertTrue(host.params.isAutoEnterEnabled) }
    }

    @Test
    fun leavingMultiviewUsesTheCurrentPreferenceAndActualPlayback() {
        start()
        compose.runOnIdle {
            pip.beforeAdd()
            multiview = true
        }
        compose.runOnIdle {
            state = live.copy(enabled = false)
            multiview = false
        }
        compose.runOnIdle {
            assertBlocked()
            state = live.copy(isPlaying = false)
        }
        compose.runOnIdle {
            assertFalse(host.params.isAutoEnterEnabled)
            assertFalse(coordinator.enterPictureInPictureIfEligible(host, mobile))
        }
    }
}
