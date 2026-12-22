package org.siloserver.silo.android.ui.screens.livetv

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.compose.runtime.snapshotFlow
import androidx.media3.common.Player
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.siloserver.silo.android.R
import org.siloserver.silo.android.ui.screens.settings.PhoneUpdates
import org.siloserver.silo.common.livetv.LiveTvStore
import org.siloserver.silo.common.player.ActivePlayerHolder

internal data class PhoneAudioState(
    val playing: Boolean,
    val buffering: Boolean,
    val replay: Boolean,
    val interrupted: Boolean,
) {
    val listening get() = playing && !interrupted
}

private fun PhoneTune.controls() = PhoneAudioState(
    playing, playing && !activelyPlaying && !interrupted, replay != null, interrupted,
)

internal class PhoneAudioFailure(val visit: String, val title: Int)

/** Use elapsed time as well as a coroutine timeout. A focus callback or media
 * key can arrive on wake before a delayed task scheduled on uptime. */
internal class PhoneAudioPause {
    private var until = Long.MAX_VALUE
    fun expired(now: Long = SystemClock.elapsedRealtime()) = now >= until

    fun update(paused: Boolean, now: Long = SystemClock.elapsedRealtime()): Long? {
        if (expired(now)) return 0
        if (!paused) {
            until = Long.MAX_VALUE
            return null
        }
        if (until == Long.MAX_VALUE) until = now + 120_000L
        return until - now
    }
}

/** One in-memory capability per selected channel. A retry or archive handoff can
 * replace the tune inside it. A new selection always gets a different token. */
internal class PhoneAudioSession(
    val playback: PhonePlayback,
    val store: LiveTvStore,
    val selectionRequired: StateFlow<Boolean>,
    initial: PhoneAudioState,
) {
    val id = UUID.randomUUID().toString()
    val state = MutableStateFlow(initial)
    val scope = CoroutineScope(Dispatchers.Main.immediate + SupervisorJob())
    val updates = PhoneUpdates.trackPlayback { playback.session?.unavailable == false }
    var foreground: () -> Boolean = { false }
    val pause = PhoneAudioPause()
}

/** Main looper only. The service publishes controls for this exact player.
 * There is no stream URL, player factory or persisted resume intent in the service. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class PhoneLiveAudio(
    private val context: Context,
    private val preferences: PhoneLivePreferences,
    private val library: ActivePlayerHolder,
    val remotePlayback: () -> Flow<Boolean>,
) {
    private val current = MutableStateFlow<PhoneAudioSession?>(null)
    val active = current.asStateFlow()
    private val playing = MutableStateFlow(false)
    val listening = playing.asStateFlow()

    // A terminal network or archive failure closes the slot immediately.
    // The channel screen can show this local resource on its next foreground.
    private val error = MutableStateFlow<PhoneAudioFailure?>(null)
    val failure = error.asStateFlow()

    fun takeFailure(store: LiveTvStore, item: PhoneAudioFailure): Int? {
        if (!store.identityCurrent || !error.compareAndSet(item, null)) return null
        return item.title.takeIf { store.profileVisitKey == item.visit }
    }

    fun recordingUnavailable(playback: PhonePlayback, store: LiveTvStore) {
        if (store.identityCurrent) error.value = PhoneAudioFailure(
            store.profileVisitKey, R.string.phone_live_recording_unavailable,
        )
        release(playback)
        playback.end()
    }

    fun beforeStart(playback: PhonePlayback) {
        val existing = current.value ?: return
        if (existing.playback !== playback || existing.pause.expired()) stop(existing)
    }

    fun returning(store: LiveTvStore): PhonePlayback? {
        val owner = current.value ?: return null
        return owner.playback.takeIf {
            owner.store.sameVisit(store) && valid(owner) && it.hidden
        }
    }

    private fun valid(owner: PhoneAudioSession) =
        current.value === owner && owner.store.identityCurrent && !owner.selectionRequired.value &&
            preferences.enabled.value && preferences.playback.value.backgroundAudio &&
            !owner.playback.finished && !owner.playback.pictures.active

    /** Called only from a started, unlocked screen after actual playback. */
    fun publish(playback: PhonePlayback, store: LiveTvStore, selectionRequired: StateFlow<Boolean>) {
        if (current.value?.playback === playback) return
        val tune = playback.session ?: return
        if (!tune.activelyPlaying || !tune.hasAudio || tune.unavailable || playback.pictures.active || playback.hidden ||
            !playback.options.backgroundAudio || !store.identityCurrent || selectionRequired.value) return
        if (current.value != null || playback.finished) return
        val owner = PhoneAudioSession(playback, store, selectionRequired, tune.controls())
        current.value = owner
        val started = try {
            context.startService(Intent(context, PhoneLiveService::class.java)) != null
        } catch (_: IllegalStateException) {
            false
        } catch (_: SecurityException) {
            false
        }
        if (!started) {
            serviceFailed(owner)
            return
        }
        owner.scope.launch {
            store.awaitIdentityChange()
            stop(owner)
        }
        owner.scope.launch {
            try {
                store.awaitPlaylistRemoval(playback.guide.playlist)
            } catch (_: IOException) {
                // Fail closed if the encrypted account slot becomes unreadable.
            }
            stop(owner)
        }
        owner.scope.launch {
            selectionRequired.first { it }
            stop(owner)
        }
        owner.scope.launch {
            preferences.enabled.first { !it }
            stop(owner)
        }
        owner.scope.launch {
            preferences.playback.first { !it.backgroundAudio }
            stop(owner)
        }
        owner.scope.launch {
            // A remote session owns its own controls. Never send Stop to the receiver.
            remotePlayback().first { it }
            if (playback.hidden) stop(owner) else release(owner)
        }
        owner.scope.launch {
            library.player.collectLatest { player ->
                if (player == null) return@collectLatest
                val listener = object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        if (isPlaying) stop(owner)
                    }
                }
                player.addListener(listener)
                try {
                    if (player.isPlaying) stop(owner)
                    awaitCancellation()
                } finally {
                    player.removeListener(listener)
                }
            }
        }
        owner.scope.launch {
            snapshotFlow {
                if (playback.pictures.active) null
                else playback.session?.takeUnless { it.unavailable || it.missingAudio }?.controls()
            }.collect { state ->
                if (state == null) {
                    if (playback.hidden) {
                        val title = if (playback.session?.missingAudio == true) R.string.phone_live_audio_unavailable
                            else playback.session?.status ?: R.string.phone_live_unavailable
                        error.value = PhoneAudioFailure(store.profileVisitKey, title)
                        stop(owner)
                    } else release(owner)
                } else {
                    owner.state.value = state
                    playing.value = state.listening
                }
            }
        }
        owner.scope.launch {
            snapshotFlow { playback.hidden && playback.session?.resumePaused == true }.collectLatest { paused ->
                val remaining = owner.pause.update(paused) ?: return@collectLatest
                delay(remaining)
                if (owner.pause.expired()) stop(owner)
            }
        }
    }

    fun bind(owner: PhoneAudioSession, foreground: () -> Boolean) {
        if (current.value === owner) owner.foreground = foreground
    }

    fun serviceFailed(owner: PhoneAudioSession) {
        if (owner.playback.hidden) stop(owner) else release(owner)
    }

    /** Never request foreground-service promotion from a background lifecycle callback. */
    fun hide(playback: PhonePlayback): Boolean {
        val owner = current.value ?: return false
        if (owner.playback !== playback || !valid(owner) || !owner.foreground() ||
            playback.session?.unavailable != false) return false
        if (owner.pause.expired()) {
            stop(owner)
            return false
        }
        playback.setAudioOnly(true)
        return true
    }

    fun setPlaying(owner: PhoneAudioSession, playing: Boolean) {
        if (!valid(owner)) return
        if (owner.pause.expired()) return stop(owner)
        val tune = owner.playback.session ?: return
        if (tune.playing != playing) tune.toggle()
    }

    fun stop(owner: PhoneAudioSession) {
        if (current.value !== owner) return
        release(owner)
        owner.playback.end()
    }

    fun release(playback: PhonePlayback) {
        current.value?.takeIf { it.playback === playback }?.let(::release)
    }

    private fun release(owner: PhoneAudioSession) {
        if (current.value !== owner) return
        owner.scope.cancel()
        owner.updates.close()
        owner.foreground = { false }
        playing.value = false
        current.value = null
    }
}
