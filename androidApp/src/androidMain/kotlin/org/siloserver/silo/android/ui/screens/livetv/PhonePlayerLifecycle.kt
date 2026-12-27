package org.siloserver.silo.android.ui.screens.livetv

import android.app.Activity
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Rect
import android.os.PowerManager
import androidx.activity.ComponentActivity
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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.core.app.PictureInPictureModeChangedInfo
import androidx.core.content.ContextCompat
import androidx.core.util.Consumer
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LifecycleStartEffect
import java.io.IOException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.koin.compose.koinInject
import org.siloserver.silo.android.R
import org.siloserver.silo.android.ui.screens.audiobook.LocalAudiobookSession
import org.siloserver.silo.android.ui.screens.settings.PhoneUpdates
import org.siloserver.silo.common.pip.SiloPictureInPictureCoordinator
import org.siloserver.silo.common.pip.SiloPictureInPicturePlaybackState
import org.siloserver.silo.common.pip.SiloPictureInPictureSurface
import org.siloserver.silo.common.settings.PlayerSettingsStore
import kotlin.math.roundToInt

/** On Android 8 the window can lose its PiP flag before onStop when X is
 * pressed. Expansion resumes the activity. Only remember confirmed PiP
 * entry for this started interval, never an attempted launch. */
internal class PhonePipVisit(private val activity: ComponentActivity) :
    DefaultLifecycleObserver, Consumer<PictureInPictureModeChangedInfo>, AutoCloseable {
    var entered = activity.isInPictureInPictureMode
        private set

    init {
        activity.addOnPictureInPictureModeChangedListener(this)
        activity.lifecycle.addObserver(this)
    }

    override fun accept(value: PictureInPictureModeChangedInfo) {
        if (value.isInPictureInPictureMode || activity.lifecycle.currentState == Lifecycle.State.RESUMED) {
            entered = value.isInPictureInPictureMode
        }
    }

    override fun onResume(owner: LifecycleOwner) {
        entered = activity.isInPictureInPictureMode
    }

    override fun close() {
        activity.lifecycle.removeObserver(this)
        activity.removeOnPictureInPictureModeChangedListener(this)
    }
}

/** PiP stays STARTED. Only a foreground session that has already played
 * can outlive the screen. Other tunes retain the release-and-restore path. */
@Composable
internal fun PhonePlaybackLifecycle(
    playback: PhonePlayback,
    catalog: PhoneLiveCatalog,
    profileSelectionRequired: StateFlow<Boolean>? = null,
    ui: PhonePlaybackUi? = null,
) {
    val book = LocalAudiobookSession.current
    val activity = LocalActivity.current
    val audio = if (playback.options.backgroundAudio) koinInject<PhoneLiveAudio>() else null
    DisposableEffect(playback, activity) {
        onDispose {
            // Disposing a route while the Activity stays visible is an exit.
            // A system-destroyed Activity can leave a listening service behind.
            val visible = (activity as? LifecycleOwner)?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED)
            if (playback.attached(ui) && (activity?.isFinishing == true ||
                    (visible == true && !activity.isChangingConfigurations))) {
                audio?.release(playback)
                playback.stop()
            }
        }
    }
    val scope = rememberCoroutineScope()
    LifecycleStartEffect(playback, catalog, profileSelectionRequired) {
        val context = playback.context
        val power = context.getSystemService(PowerManager::class.java)
        val keyguard = context.getSystemService(KeyguardManager::class.java)
        var starting: Job? = null
        fun stop(keepAudio: Boolean = false, exit: Boolean = false) {
            starting?.cancel()
            starting = null
            if (!playback.attached(ui)) return
            if (keepAudio && audio != null) {
                // A failed or finished source is never a resume request. A
                // screen change must not start a new retry cycle on its own.
                val failed = playback.session?.takeIf { it.unavailable && !playback.pictures.active }
                if (failed != null) {
                    audio.unavailable(playback, catalog.store, failed.status ?: R.string.phone_live_unavailable)
                    return
                }
                if (audio.hide(playback)) return
            }
            audio?.release(playback)
            if (exit) playback.end() else playback.stop()
        }
        // A profile change can precede route disposal. Retire the entire
        // group, including an in-flight check or retry, on the old identity.
        val identity = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            catalog.awaitIdentityChange()
            stop()
        }
        fun unlocked() = power?.isInteractive != false && keyguard?.isKeyguardLocked != true
        fun startIfUnlocked() {
            if (!identity.isActive || starting != null || !unlocked() || playback.finished) return
            starting = scope.launch {
                // Navigation removes this route before clearing the flag if a picker is needed.
                // A return that keeps the same profile can continue without another onStart.
                profileSelectionRequired?.first { !it }
                // A different screen may have disabled or replaced the playlist
                // while this catalog was stopped. Verify before opening a socket.
                if (audio != null) {
                    val current = try {
                        catalog.store.isCurrent(playback.guide.playlist)
                    } catch (_: IOException) {
                        false
                    }
                    if (!current) {
                        audio.unavailable(playback, catalog.store, R.string.phone_live_playlist_unavailable)
                        return@launch
                    }
                }
                if (!unlocked()) {
                    starting = null
                    return@launch
                }
                if (!playback.attached(ui) || playback.finished || !catalog.store.identityCurrent ||
                    profileSelectionRequired?.value == true) return@launch
                audio?.beforeStart(playback)
                if (playback.finished) return@launch
                if (audio != null && profileSelectionRequired != null) {
                    launch(start = CoroutineStart.UNDISPATCHED) {
                        audio.active.collectLatest { session ->
                            if (session?.playback !== playback && !playback.finished) {
                                audio.guardAccess(playback, catalog.store, profileSelectionRequired)
                            }
                        }
                    }
                }
                book?.stop()
                playback.setAudioOnly(false)
                if (!playback.start()) {
                    audio?.unavailable(playback, catalog.store, R.string.phone_live_recording_unavailable)
                    return@launch
                }
                if (audio != null && profileSelectionRequired != null) {
                    audio.remotePlayback().distinctUntilChanged().collectLatest { casting ->
                        if (casting) return@collectLatest
                        snapshotFlow {
                            !playback.pictures.active && playback.session?.run { activelyPlaying && hasAudio } == true
                        }.collect { ready ->
                            if (ready && playback.attached(ui) && unlocked()) {
                                audio.publish(playback, catalog.store, profileSelectionRequired)
                            }
                        }
                    }
                }
            }
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    Intent.ACTION_SCREEN_OFF -> stop(keepAudio = true)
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
        val pip = if (audio != null && activity is ComponentActivity) PhonePipVisit(activity) else null
        startIfUnlocked()
        // One owner follows the selected channel through PiP, replay restoration,
        // reconnects and Multiview promotion. An unavailable tune has exhausted retries.
        fun watching() = playback.multiview.slots.any { it.tile != null } ||
            (playback.session?.let { !it.unavailable }
                ?: (starting?.isActive == true && profileSelectionRequired?.value != true))
        val registration = PhoneUpdates.trackPlayback(::watching)
        val changes = if (PhoneUpdates.available) scope.launch {
            snapshotFlow { watching() }.collect { PhoneUpdates.playbackChanged() }
        } else null
        onStopOrDispose {
            changes?.cancel()
            registration.close()
            identity.cancel()
            context.unregisterReceiver(receiver)
            pip?.close()
            val closingPip = activity != null && (activity.isInPictureInPictureMode || pip?.entered == true) &&
                unlocked() && !activity.isChangingConfigurations && !playback.hidden
            stop(keepAudio = !closingPip && activity?.isFinishing != true, exit = closingPip && audio != null)
        }
    }
}

// Never reuse PlayerActivity's library actions, auto-enter state or window flag.
internal val LocalLivePictureInPicture = staticCompositionLocalOf<SiloPictureInPictureCoordinator> {
    error("Live TV requires a Picture in Picture host")
}

internal class PhonePip(val inPip: Boolean, val beforeAdd: () -> Unit)

@Composable
internal fun phonePictureInPicture(tune: PhoneTune?, videoBounds: Rect?, multiview: Boolean): PhonePip {
    val activity = LocalActivity.current
    val coordinator = LocalLivePictureInPicture.current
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
