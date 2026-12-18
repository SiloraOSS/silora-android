package org.siloserver.silo.common.pip

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class PictureInPictureActionsTest {
    class Host : Activity() {
        lateinit var params: PictureInPictureParams
        override fun setPictureInPictureParams(params: PictureInPictureParams) {
            this.params = params
        }
    }

    @Test
    fun movingBetweenLibraryAndLiveTvReplacesActionsAndClearsAutoEntry() {
        val host = Robolectric.buildActivity(Host::class.java).setup().get()
        shadowOf(host.packageManager).setSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE, true)
        val coordinator = SiloPictureInPictureCoordinator()
        val phone = SiloPictureInPictureSurface.Mobile
        val library = SiloPictureInPicturePlaybackState(videoActive = true, isPlaying = true)
        val live = library.copy(usePlaybackServiceActions = false)

        coordinator.updatePlaybackState(host, phone, library)
        assertEquals(3, host.params.actions.size)
        coordinator.updatePlaybackState(host, phone, live)
        assertTrue(host.params.actions.isEmpty())
        assertTrue(host.params.isAutoEnterEnabled)
        coordinator.updatePlaybackState(host, phone, live.copy(isPlaying = false))
        assertFalse(host.params.isAutoEnterEnabled)
        coordinator.updatePlaybackState(host, phone, live)
        coordinator.clearPlaybackState(host, phone)
        assertFalse(host.params.isAutoEnterEnabled)
        assertFalse(coordinator.enterPictureInPictureIfEligible(host, phone))
        coordinator.updatePlaybackState(host, phone, library)
        assertEquals(3, host.params.actions.size)
    }
}
