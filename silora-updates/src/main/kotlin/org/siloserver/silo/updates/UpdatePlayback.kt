package org.siloserver.silo.updates

import android.content.ComponentName
import android.content.Context
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

enum class SiloraPlaybackStatus { IDLE, PLAYING, UNKNOWN }

fun interface SiloraPlaybackReader {
    suspend fun read(): SiloraPlaybackStatus
}

/** An open install offer hides on resume without invoking either dismissal action. */
internal fun UpdatePrompt.forPlayback(showing: UpdatePrompt?, playback: SiloraPlaybackStatus): UpdatePrompt? =
    takeIf { playback == SiloraPlaybackStatus.IDLE || this == showing && this != UpdatePrompt.UPDATE_AVAILABLE }

internal suspend fun SiloraPlaybackReader.automaticInstallBlock(
    method: InstallMethod,
    readSettings: () -> UpdateSettings,
    canUseStandard: () -> Boolean,
    isSnoozed: () -> Boolean,
): UpdateStatus? {
    val initial = readSettings()
    val playbackBlocked = initial.waitUntilPlaybackStops && read() != SiloraPlaybackStatus.IDLE
    // The user can change update preferences while the media session is connecting.
    val current = if (initial.waitUntilPlaybackStops) readSettings() else initial
    return when {
        !current.automatic || !current.interval.enabled || current.method != method || isSnoozed() ->
            UpdateStatus.AVAILABLE
        method == InstallMethod.STANDARD && !canUseStandard() -> UpdateStatus.NEEDS_INSTALL_PERMISSION
        current.waitUntilPlaybackStops && playbackBlocked -> UpdateStatus.WAITING_FOR_PLAYBACK
        else -> null
    }
}

/**
 * Video screens own Up Next, including the server request for the next shuffle pick.
 * Register for the screen's lifetime so a worker in a cold process sees no stale handoff.
 * Registration and sampling both run on the player's main thread.
 */
object UpNextPlayback {
    private val players = mutableListOf<(Boolean) -> Boolean>()

    fun track(continues: (streamEnded: Boolean) -> Boolean): java.io.Closeable {
        players.add(continues)
        return java.io.Closeable { players.remove(continues) }
    }

    internal fun continues(streamEnded: Boolean) = players.any { it(streamEnded) }
}

/** Read the actual player state, including buffering with the intent to play. */
@androidx.annotation.OptIn(UnstableApi::class)
class SiloraMediaSession(context: Context) : SiloraPlaybackReader {
    private val context = context.applicationContext

    override suspend fun read(): SiloraPlaybackStatus = withContext(Dispatchers.Main.immediate) {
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
                    else status(controller.playbackState, controller.playWhenReady)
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
    }

    companion object {
        const val SERVICE_CLASS = "org.siloserver.silo.common.player.SiloPlaybackService"

        fun status(playbackState: Int, playWhenReady: Boolean): SiloraPlaybackStatus {
            val playing = playWhenReady && (playbackState == Player.STATE_READY || playbackState == Player.STATE_BUFFERING)
            val continuing = UpNextPlayback.continues(streamEnded = playbackState == Player.STATE_ENDED)
            return if (playing || continuing) SiloraPlaybackStatus.PLAYING else SiloraPlaybackStatus.IDLE
        }
    }
}
