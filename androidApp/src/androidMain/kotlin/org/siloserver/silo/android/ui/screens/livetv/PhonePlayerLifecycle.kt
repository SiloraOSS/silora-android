package org.siloserver.silo.android.ui.screens.livetv

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Rect
import android.os.PowerManager
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleStartEffect
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.siloserver.silo.android.ui.screens.audiobook.LocalAudiobookSession
import org.siloserver.silo.common.pip.SiloPictureInPictureCoordinator
import org.siloserver.silo.common.pip.SiloPictureInPicturePlaybackState
import org.siloserver.silo.common.pip.SiloPictureInPictureSurface
import org.siloserver.silo.common.settings.PlayerSettingsStore
import kotlin.math.roundToInt

/** PiP stays STARTED. Release on stop, disposal or screen off, including a locked floating player. */
@Composable
internal fun PhonePlaybackLifecycle(playback: PhonePlayback, profileSelectionRequired: StateFlow<Boolean>? = null) {
    val book = LocalAudiobookSession.current
    val scope = rememberCoroutineScope()
    LifecycleStartEffect(playback, profileSelectionRequired) {
        val context = playback.context
        val power = context.getSystemService(PowerManager::class.java)
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        var starting: Job? = null
        fun stop() {
            starting?.cancel()
            starting = null
            playback.stop()
        }
        fun unlocked() = power?.isInteractive != false && keyguard?.isKeyguardLocked != true
        fun startIfUnlocked() {
            if (starting != null || !unlocked()) return
            starting = scope.launch {
                // Navigation removes this route before clearing the flag if a picker is needed.
                // A return that keeps the same profile can continue without another onStart.
                profileSelectionRequired?.first { !it }
                if (!unlocked()) {
                    starting = null
                    return@launch
                }
                book?.stop()
                playback.start()
            }
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    Intent.ACTION_SCREEN_OFF -> stop()
                    Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> startIfUnlocked()
                }
            }
        }
        val filter = IntentFilter(Intent.ACTION_SCREEN_OFF).apply {
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        // System UI can send USER_PRESENT from a different UID after onStart ran
        // under the keyguard. Keep this filter limited to protected system actions.
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        startIfUnlocked()
        onStopOrDispose {
            context.unregisterReceiver(receiver)
            stop()
        }
    }
}

@Composable
internal fun phonePictureInPicture(tune: PhoneTune?, videoBounds: Rect?): Boolean {
    val activity = LocalActivity.current
    val coordinator: SiloPictureInPictureCoordinator = koinInject()
    val settings: PlayerSettingsStore = koinInject()
    val enabled by settings.pictureInPictureEnabledFlow.collectAsState(initial = false)
    val inPip by coordinator.isInPictureInPictureMode.collectAsState()
    val surface = SiloPictureInPictureSurface.Mobile
    val size = tune?.videoSize?.takeIf {
        it.width > 0 && it.height > 0 && it.pixelWidthHeightRatio.isFinite() && it.pixelWidthHeightRatio > 0f
    }
    val state = SiloPictureInPicturePlaybackState(
        enabled = enabled,
        videoActive = tune != null && tune.rendered && !tune.unavailable && size != null,
        isPlaying = tune?.activelyPlaying == true,
        videoWidth = size?.let { (it.width * it.pixelWidthHeightRatio).roundToInt() } ?: 0,
        videoHeight = size?.height ?: 0,
        sourceRectHint = videoBounds,
        usePlaybackServiceActions = false,
    )
    LaunchedEffect(activity, coordinator, state) {
        coordinator.updatePlaybackState(activity, surface, state)
    }
    DisposableEffect(activity, coordinator) {
        onDispose { coordinator.clearPlaybackState(activity, surface) }
    }
    return inPip
}
