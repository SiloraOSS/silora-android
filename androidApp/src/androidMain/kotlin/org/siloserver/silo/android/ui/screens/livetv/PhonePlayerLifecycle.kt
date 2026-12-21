package org.siloserver.silo.android.ui.screens.livetv

import android.app.Activity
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
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleStartEffect
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.siloserver.silo.android.ui.screens.audiobook.LocalAudiobookSession
import org.siloserver.silo.android.ui.screens.settings.PhoneUpdates
import org.siloserver.silo.common.pip.SiloPictureInPictureCoordinator
import org.siloserver.silo.common.pip.SiloPictureInPicturePlaybackState
import org.siloserver.silo.common.pip.SiloPictureInPictureSurface
import org.siloserver.silo.common.settings.PlayerSettingsStore
import kotlin.math.roundToInt

/** PiP stays STARTED. Release on stop, disposal or screen off, including a locked floating player. */
@Composable
internal fun PhonePlaybackLifecycle(
    playback: PhonePlayback,
    catalog: PhoneLiveCatalog,
    profileSelectionRequired: StateFlow<Boolean>? = null,
) {
    val book = LocalAudiobookSession.current
    val scope = rememberCoroutineScope()
    LifecycleStartEffect(playback, catalog, profileSelectionRequired) {
        val context = playback.context
        val power = context.getSystemService(PowerManager::class.java)
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        var starting: Job? = null
        fun stop() {
            starting?.cancel()
            starting = null
            playback.stop()
        }
        // A profile change can precede route disposal. Retire the entire
        // group, including an in-flight check or retry, on the old identity.
        val identity = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            catalog.awaitIdentityChange()
            stop()
        }
        fun unlocked() = power?.isInteractive != false && keyguard?.isKeyguardLocked != true
        fun startIfUnlocked() {
            if (!identity.isActive || starting != null || !unlocked()) return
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
        // One owner follows the selected channel through PiP, replay restoration,
        // reconnects and Multiview promotion. An unavailable tune has exhausted retries.
        val registration = PhoneUpdates.trackPlayback {
            playback.session?.let { !it.unavailable }
                ?: (starting?.isActive == true && profileSelectionRequired?.value != true)
        }
        onStopOrDispose {
            registration.close()
            identity.cancel()
            context.unregisterReceiver(receiver)
            stop()
        }
    }
}

internal class PhonePip(val inPip: Boolean, val beforeAdd: () -> Unit)

@Composable
internal fun phonePictureInPicture(tune: PhoneTune?, videoBounds: Rect?, multiview: Boolean): PhonePip {
    val activity = LocalActivity.current
    val coordinator: SiloPictureInPictureCoordinator = koinInject()
    val settings: PlayerSettingsStore = koinInject()
    val enabled by settings.pictureInPictureEnabledFlow.collectAsState(initial = false)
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
    return rememberPhonePip(activity, coordinator, state, multiview)
}

@Composable
internal fun rememberPhonePip(
    activity: Activity?,
    coordinator: SiloPictureInPictureCoordinator,
    state: SiloPictureInPicturePlaybackState,
    multiview: Boolean,
): PhonePip {
    val surface = SiloPictureInPictureSurface.Mobile
    val inPip by coordinator.isInPictureInPictureMode.collectAsState()
    var published by remember(activity, coordinator) { mutableStateOf<SiloPictureInPicturePlaybackState?>(null) }
    // Home can arrive before recomposition. Clear both Android auto-entry and
    // the activity's manual entry path in the same event that confirms an add.
    val clear: () -> Unit = remember(activity, coordinator) {
        {
            if (published != null) {
                coordinator.clearPlaybackState(activity, surface)
                published = null
            }
        }
    }
    // Observing the cleared state also restores PiP after an add rejected
    // synchronously, when the player never had a second slot to observe.
    val next = state.takeUnless { multiview }
    if (published != next) SideEffect {
        if (next == null) clear()
        else {
            coordinator.updatePlaybackState(activity, surface, next)
            published = next
        }
    }
    DisposableEffect(clear) { onDispose(clear) }
    return remember(inPip, clear) { PhonePip(inPip, clear) }
}
