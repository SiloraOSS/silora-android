package org.siloserver.silo.updates

import android.content.ComponentName
import android.content.Context
import androidx.annotation.MainThread
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.Closeable
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class SiloraPlaybackStatus { IDLE, PLAYING, UNKNOWN }

data class PlaybackSnapshot(
    val status: SiloraPlaybackStatus,
    val recording: Boolean,
    val durationMillis: Long,
    val sessionId: Long,
)

fun interface SiloraPlaybackReader {
    suspend fun read(): SiloraPlaybackStatus
    suspend fun snapshot(): PlaybackSnapshot = PlaybackSnapshot(read(), false, 0L, 0L)
    suspend fun isRecording(): Boolean = false
}

/** An open install offer hides on resume without invoking either dismissal action. */
internal fun UpdatePrompt.forPlayback(showing: UpdatePrompt?, playback: SiloraPlaybackStatus): UpdatePrompt? =
    takeIf { playback == SiloraPlaybackStatus.IDLE || this == showing && this != UpdatePrompt.UPDATE_AVAILABLE }

internal suspend fun SiloraPlaybackReader.automaticInstallBlock(
    method: InstallMethod,
    readSettings: () -> UpdateSettings,
    canUseStandard: () -> Boolean,
    isSnoozed: () -> Boolean,
    onPlaying: suspend (PlaybackSnapshot, UpdateSettings) -> UpdateStatus? = { _, _ ->
        UpdateStatus.WAITING_FOR_PLAYBACK
    },
): UpdateStatus? {
    val playback = if (readSettings().waitUntilPlaybackStops) snapshot() else null
    val recording = playback?.recording ?: isRecording()
    // The user can change update preferences while the media session is connecting.
    val current = readSettings()
    return when {
        !current.automatic || !current.interval.enabled || current.method != method || isSnoozed() ->
            UpdateStatus.AVAILABLE
        method == InstallMethod.STANDARD && !canUseStandard() -> UpdateStatus.NEEDS_INSTALL_PERMISSION
        recording -> UpdateStatus.WAITING_FOR_PLAYBACK
        !current.waitUntilPlaybackStops || playback?.status == SiloraPlaybackStatus.IDLE -> null
        playback?.status == SiloraPlaybackStatus.PLAYING -> onPlaying(playback, current)
        else -> UpdateStatus.WAITING_FOR_PLAYBACK
    }
}

private fun playing(state: Int, playWhenReady: Boolean): Boolean =
    playWhenReady && (state == Player.STATE_READY || state == Player.STATE_BUFFERING)

/** One continuous visit can include overlapping owners, player changes and buffering.
 * A recording may block an install but must never add time to that visit. */
internal class PlaybackSessions(private val nowMillis: () -> Long) {
    private val owners = mutableMapOf<Any, () -> Boolean>()
    private val recordings = mutableSetOf<Any>()
    private var servicePlaying = false
    private var startedAt: Long? = null
    private var sessionId = 0L

    fun track(active: () -> Boolean): Closeable {
        // During a handoff, retiring an earlier registration must never clear its successor.
        val token = Any()
        owners[token] = active
        refresh()
        return Closeable { if (owners.remove(token) != null) refresh() }
    }

    fun trackRecording(): Closeable {
        val token = Any()
        recordings.add(token)
        return Closeable { recordings.remove(token) }
    }

    fun isRecording(): Boolean = recordings.isNotEmpty()

    fun serviceChanged(playing: Boolean) {
        servicePlaying = playing
        refresh()
    }

    fun refresh(): Boolean {
        val active = servicePlaying || owners.values.any { it() }
        if (!active) {
            startedAt = null
        } else if (startedAt == null) {
            startedAt = nowMillis()
            sessionId++
        }
        return active
    }

    fun snapshot(fallback: SiloraPlaybackStatus = SiloraPlaybackStatus.IDLE): PlaybackSnapshot {
        val status = if (refresh()) SiloraPlaybackStatus.PLAYING else fallback
        val start = startedAt
        return PlaybackSnapshot(
            status = status,
            recording = isRecording(),
            durationMillis = if (start == null) 0L else nowMillis() - start,
            sessionId = if (start == null) 0L else sessionId,
        )
    }
}

/** Main-thread only. A cold process never inherits the previous player's age. */
object UpdatePlayback {
    private val sessions = PlaybackSessions { System.nanoTime() / 1_000_000L }

    @MainThread
    fun track(active: () -> Boolean): Closeable = sessions.track(active)

    /** A registered player became available or stopped without closing its screen. */
    @MainThread
    fun playbackChanged() {
        sessions.refresh()
    }

    @MainThread
    fun trackRecording(): Closeable = sessions.trackRecording()

    @MainThread
    fun isRecording(): Boolean = sessions.isRecording()

    @MainThread
    fun isActive(): Boolean = sessions.refresh() || isRecording()

    @MainThread
    internal fun snapshot(fallback: SiloraPlaybackStatus = SiloraPlaybackStatus.IDLE) = sessions.snapshot(fallback)

    // Observe the real service player from Application startup, even for audio with
    // no video screen. There is no controller binding or polling between checks.
    @MainThread
    fun observePlayer(players: StateFlow<Player?>) {
        CoroutineScope(Dispatchers.Main.immediate).launch {
            var previous: Player? = null
            val listener = object : Player.Listener {
                override fun onEvents(player: Player, events: Player.Events) {
                    if (player !== previous) return
                    if (events.contains(Player.EVENT_PLAYBACK_STATE_CHANGED) ||
                        events.contains(Player.EVENT_PLAY_WHEN_READY_CHANGED)
                    ) {
                        sessions.serviceChanged(playing(player.playbackState, player.playWhenReady))
                    }
                }
            }
            players.collect { player ->
                previous?.removeListener(listener)
                previous = player
                player?.addListener(listener)
                sessions.serviceChanged(player != null && playing(player.playbackState, player.playWhenReady))
            }
        }
    }
}

/** Read the actual player state, including buffering with the intent to play. */
@androidx.annotation.OptIn(UnstableApi::class)
class SiloraMediaSession(context: Context) : SiloraPlaybackReader {
    private val context = context.applicationContext

    override suspend fun isRecording(): Boolean = withContext(Dispatchers.Main.immediate) {
        UpdatePlayback.isRecording()
    }

    override suspend fun read(): SiloraPlaybackStatus {
        val current = snapshot()
        return if (current.recording) SiloraPlaybackStatus.PLAYING else current.status
    }

    override suspend fun snapshot(): PlaybackSnapshot = withContext(Dispatchers.Main.immediate) {
        val current = UpdatePlayback.snapshot()
        if (current.recording || current.status == SiloraPlaybackStatus.PLAYING) return@withContext current
        // An owner or recording may have appeared while MediaController was connecting.
        UpdatePlayback.snapshot(readService())
    }

    private suspend fun readService(): SiloraPlaybackStatus =
        try {
            withTimeoutOrNull(5_000) {
                val token = SessionToken(context, ComponentName(context.packageName, SERVICE_CLASS))
                val future = MediaController.Builder(context, token).buildAsync()
                try {
                    val controller = suspendCancellableCoroutine<MediaController> { continuation ->
                        future.addListener({
                            if (continuation.isActive) {
                                try {
                                    continuation.resume(future.get())
                                } catch (error: Exception) {
                                    continuation.resumeWithException(error)
                                }
                            }
                        }, { it.run() })
                    }
                    if (!controller.isConnected) SiloraPlaybackStatus.UNKNOWN
                    else if (playing(controller.playbackState, controller.playWhenReady)) SiloraPlaybackStatus.PLAYING
                    else SiloraPlaybackStatus.IDLE
                } finally {
                    // Also releases a controller that connects after a timeout/cancellation.
                    MediaController.releaseFuture(future)
                }
            } ?: SiloraPlaybackStatus.UNKNOWN
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // Missing/old service, rejected connection or dead process is not proof of idle.
            SiloraPlaybackStatus.UNKNOWN
        }

    companion object {
        const val SERVICE_CLASS = "org.siloserver.silo.common.player.SiloPlaybackService"

        @MainThread
        fun status(playbackState: Int, playWhenReady: Boolean): SiloraPlaybackStatus {
            // A paused queue without a video owner can outlive its screen.
            return if (playing(playbackState, playWhenReady) || UpdatePlayback.isActive()) {
                SiloraPlaybackStatus.PLAYING
            } else {
                SiloraPlaybackStatus.IDLE
            }
        }
    }
}
