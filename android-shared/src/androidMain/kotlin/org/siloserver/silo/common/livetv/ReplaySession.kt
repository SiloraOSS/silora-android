package org.siloserver.silo.common.livetv

import android.os.SystemClock
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

sealed interface ReplayEvent {
    data object Reconnecting : ReplayEvent
    data object Skipping : ReplayEvent
    data object Live : ReplayEvent
    data object Next : ReplayEvent
    class Interrupted(val ended: Boolean, val reconnect: (() -> Unit)?) : ReplayEvent
}

/**
 * One recording on the player's application thread. Local seeks, provider-minute requests
 * and retries all use the original program clock. The host owns the player and the UI.
 */
@UnstableApi
class ReplaySession(
    private val scope: CoroutineScope,
    private val engine: ExoPlayer,
    private val tune: LiveTune,
    private val replay: ReplayRequest,
    private val historyMs: Long,
    private val trace: ChannelTrace?,
    private val preloader: ReplayPreloader?,
    private val prepared: ReplayMedia?,
    private val current: () -> Boolean,
    private val changingProgram: () -> Boolean,
    private val source: (ReplayWindow, Long) -> ReplayMedia,
    private val onEvent: (ReplayEvent) -> Unit,
) : AutoCloseable {
    private var window = prepared?.window ?: ReplayWindow()
    private var openedAt = prepared?.openedAt ?: clockSeconds()
    private var recovery = ReplayRecovery()
    private var retry: Job? = null
    private var seekCheck: Job? = null
    private var seekTargetMs: Long? = null
    private var resumeAtMs: Long? = null
    private var bufferedSinceMs = 0L
    private var seeking = false
    private var offeredAt: Long? = null
    private var preloadCheck: Job? = null
    private var preloadAttempted = false
    private val checkpoint = ReplayCheckpoint(replay.positionMs, SystemClock.elapsedRealtime())
    private var reconnect: ReplayReconnect? = null
    private val sampling = scope.launch {
        while (true) {
            delay(500L)
            if (current() && !changingProgram() && engine.isPlaying) recordProgress()
        }
    }

    val retrying get() = recovery.attempts > 0 && resumeAtMs != null
    val recoveryPositionMs get() = offeredAt ?: resumeAtMs ?: seekTargetMs ?: checkpoint.positionMs
    private fun position() = window.position(engine.currentPosition)
    private fun duration() = window.duration(engine.duration, engine.bufferedPosition)

    private fun recordProgress() {
        checkpoint.observe(position(), SystemClock.elapsedRealtime())
        if (reconnect?.progressed(checkpoint.positionMs) == true) reconnect = null
    }

    fun cancelPreload(reason: String) {
        preloadCheck?.cancel()
        preloadCheck = null
        preloader?.cancel(reason)
    }

    fun schedulePreload(
        days: Int,
        budget: Int,
        next: suspend (GuideProgram) -> GuideProgram?,
        load: (GuideProgram, Long, ReplayPreloadLimit) -> Unit,
    ) {
        if (preloader == null || preloadAttempted || preloadCheck != null) return
        val connection = tune.transport as? ChannelTransport ?: return
        // Neither EPG time nor an estimated TS duration proves that the
        // old request is closed. Never use a growing snapshot as EOF.
        if (!connection.fullyRead || replay.program.end > openedAt || !engine.isPlaying || engine.isLoading) return
        preloadCheck = scope.launch {
            delay((engine.totalBufferedDuration - PRELOAD_LEAD_MS).coerceAtLeast(0L))
            fun eligible() = current() && tune.transport === connection && connection.fullyRead &&
                engine.isPlaying && !engine.isLoading && !changingProgram() &&
                engine.totalBufferedDuration in 750L..(PRELOAD_LEAD_MS + 250L)
            if (!eligible()) return@launch
            preloadAttempted = true
            val program = withTimeoutOrNull(2_000L) { next(replay.program) } ?: return@launch
            val now = clockSeconds()
            if (!eligible() || !program.canOpenArchive(days, now)) return@launch
            load(program, now, ReplayPreloadLimit(minOf(budget / 8, 8 * 1024 * 1024)))
        }
    }

    fun start() = open(replay.positionMs)

    private fun open(target: Long, wholeRecording: Boolean = false) {
        offeredAt = null
        checkpoint.reset(target, SystemClock.elapsedRealtime())
        cancelPreload("reopen")
        tune.disconnect()
        openedAt = clockSeconds()
        bufferedSinceMs = target
        window = if (wholeRecording) ReplayWindow() else ReplayWindow.forTarget(replay.program, target, openedAt)
        // Completed, whole recordings have no new bytes to wait for. Let
        // Media3 use its normal seek tolerance after a partial URL fails.
        resumeAtMs = target.takeIf { it > 0 && (window.startMs > 0L || replay.program.end > openedAt) }
        trace?.window = window
        trace?.hls = false
        val recording = source(window, openedAt)
        tune.attach(recording.transport)
        engine.setMediaSource(recording.source, window.local(target))
        trace?.sample("window startMs=${window.startMs}", engine)
        engine.prepare()
    }

    // Some panels reject a partial archive or ignore its requested start.
    // Fall back once for this open. A later seek or retry gets its own minute.
    private fun fallback(target: Long): Boolean {
        if (window.startMs == 0L) return false
        seekCheck?.cancel()
        seekTargetMs = null
        trace?.begin("fallback", target)
        open(target, wholeRecording = true)
        return true
    }

    private fun interrupt(positionMs: Long, ended: Boolean, failure: ReplayMediaFailure? = null) {
        reconnect = null
        offeredAt = null
        if (positionMs <= 0L || replay.reachedEnd(clockSeconds(), positionMs)) {
            onEvent(ReplayEvent.Interrupted(ended, null))
            return
        }
        // Capture the program position before a failed source loses its timeline.
        // A normal seek to the current position would be ignored.
        offeredAt = positionMs
        val restart: () -> Unit = reconnect@{
            if (!current() || offeredAt != positionMs || changingProgram()) return@reconnect
            retry?.cancel()
            seekCheck?.cancel()
            seekTargetMs = null
            recovery = ReplayRecovery()
            reconnect = failure?.let { ReplayReconnect(it, positionMs) }
            trace?.begin("manual-reconnect", positionMs)
            trace?.retry()
            onEvent(ReplayEvent.Reconnecting)
            open(positionMs)
        }
        onEvent(ReplayEvent.Interrupted(ended, restart))
    }

    private fun reopen(positionMs: Long, failure: ReplayMediaFailure? = null) {
        if (retry?.isActive == true || changingProgram()) return
        seekCheck?.cancel()
        seekTargetMs = null
        val waitMs = recovery.retryDelayMs(positionMs)
        if (waitMs == null) {
            trace?.sample("exhausted", engine)
            interrupt(positionMs, ended = true, failure = failure)
            return
        }
        trace?.begin("retry${recovery.attempts} waitMs=$waitMs", positionMs)
        onEvent(ReplayEvent.Reconnecting)
        resumeAtMs = positionMs
        retry = scope.launch {
            delay(waitMs)
            if (!current() || resumeAtMs != positionMs || changingProgram()) return@launch
            retry = null
            trace?.retry()
            open(positionMs)
        }
    }

    private fun checkSeekAfterBuffering() {
        val target = seekTargetMs ?: return
        if (engine.playbackState != Player.STATE_READY) return
        seekCheck?.cancel()
        seekCheck = scope.launch {
            // Immediately after seeking, Media3 can still report the requested
            // time until the decoder starts playing the actual TS timestamps.
            val started = SystemClock.elapsedRealtime()
            delay(1_000L)
            if (!current() || engine.playbackState != Player.STATE_READY) return@launch
            seekTargetMs = null
            val elapsed = SystemClock.elapsedRealtime() - started
            if (recovery.missedTarget(target, position(), elapsed)) {
                trace?.sample("miss", engine)
                if (fallback(target)) return@launch
                engine.stop()
                reopen(target)
            }
        }
    }

    fun onSeek(localPositionMs: Long) {
        seeking = engine.playbackState == Player.STATE_BUFFERING
        val target = window.position(localPositionMs)
        reconnect = null
        checkpoint.reset(target, SystemClock.elapsedRealtime())
        trace?.begin("seek", target)
        recovery = ReplayRecovery()
        retry?.cancel()
        resumeAtMs = null
        seekCheck?.cancel()
        if (replay.program.end <= openedAt && window.startMs == 0L) return
        seekTargetMs = target
        checkSeekAfterBuffering()
    }

    /** False if the panel returned the wrong clip and recovery has taken over. */
    fun onReady(): Boolean {
        seeking = false
        val resume = resumeAtMs
        if (window.startMs > 0L && (!engine.isCurrentMediaItemSeekable || duration() <= 0 ||
                duration() > (minOf(replay.program.end, clockSeconds()) - replay.program.start) * 1000 + 60_000)) {
            if (fallback(resume ?: position())) return false
        }
        if (resume != null) {
            // Never play from zero or accept an unseekable live response
            // when the requested portion hasn't become available yet.
            if (!engine.isCurrentMediaItemSeekable || duration() <= resume ||
                position() !in (resume - 1_000L)..(resume + 1_000L)) {
                if (!fallback(resume)) {
                    engine.stop()
                    reopen(resume)
                }
                return false
            }
            resumeAtMs = null
            seekTargetMs = resume
        }
        checkSeekAfterBuffering()
        return true
    }

    fun onBuffering(rendered: Boolean) {
        if (rendered && engine.playWhenReady && !seeking && resumeAtMs == null) trace?.startStall()
    }

    fun onEnded(played: Boolean) {
        val resume = resumeAtMs
        when {
            changingProgram() -> Unit
            resume != null -> if (!fallback(resume)) reopen(resume)
            !played && !replay.program.hasArchive && replay.program.end <= openedAt && position() == 0L ->
                interrupt(0L, ended = false)
            played && replay.ranIntoLive(System.currentTimeMillis(), position(), engine.playWhenReady) -> {
                trace?.sample("caught-up", engine)
                onEvent(ReplayEvent.Live)
            }
            replay.endedEarly(openedAt, clockSeconds(), position()) -> {
                if (tune.transport?.reportedFailure != true) trace?.streamEnded()
                if (engine.isCurrentMediaItemSeekable && engine.currentPosition > 0) {
                    reopen(position())
                } else interrupt(position(), ended = true)
            }
            else -> onEvent(ReplayEvent.Next)
        }
    }

    fun onError(rendered: Boolean, error: PlaybackException) {
        if (!current() || changingProgram()) return
        // Include the last fraction of a second for normal end-of-show
        // handling, but apply the same jump check as the periodic samples.
        if (rendered) recordProgress()
        val target = recoveryPositionMs
        val attempt = reconnect
        val failure = replayMediaFailure(
            error,
            retryingDecoderFrame = attempt?.failure == ReplayMediaFailure.DECODER && rendered &&
                tune.transport?.reportedFailure != true,
        )
        if (attempt != null && failure != null) {
            seekCheck?.cancel()
            seekTargetMs = null
            val next = attempt.next(failure, replay.program, System.currentTimeMillis())
            if (next == null) {
                interrupt(target, ended = false, failure = failure)
            } else {
                // Never reuse buffered bytes from the failed source. open()
                // disconnects it before requesting the new provider minute.
                trace?.begin("recovery-skip", next)
                trace?.retry()
                onEvent(ReplayEvent.Skipping)
                open(next)
            }
            return
        }
        reconnect = null
        when {
            !rendered && prepared != null && tune.transport === prepared.transport -> {
                trace?.preload("retry")
                open(0L)
            }
            (resumeAtMs != null || !rendered) && fallback(target) -> Unit
            rendered && replay.reachedEnd(clockSeconds(), target) -> onEvent(ReplayEvent.Next)
            resumeAtMs != null || (replay.program.end > openedAt && target > 0L && rendered) -> reopen(target, failure)
            else -> interrupt(target, ended = false, failure = failure)
        }
    }

    fun bufferedSeek(target: Long): Boolean {
        // Media3 discards samples before a requested start during preparation.
        // The history budget alone cannot prove those samples were retained.
        bufferedSinceMs = maxOf(bufferedSinceMs, position() - historyMs)
        return target >= bufferedSinceMs && engine.playbackState == Player.STATE_READY && duration() > target &&
            window.contains(target, position(), window.position(engine.bufferedPosition), historyMs)
    }

    // Hosts can handle a deliberate seek to live separately from the archive ending.
    fun seek(target: Long, onLive: () -> Unit = { onEvent(ReplayEvent.Live) }) {
        if (target == position()) return
        reconnect = null
        cancelPreload("seek")
        if (target > position() && replay.program.nearLive(System.currentTimeMillis(), target)) {
            onLive()
        } else if (bufferedSeek(target)) {
            engine.seekTo(window.local(target))
        } else {
            retry?.cancel()
            seekCheck?.cancel()
            recovery = ReplayRecovery()
            seekTargetMs = null
            trace?.begin("network-seek", target)
            open(target)
        }
    }

    override fun close() {
        offeredAt = null
        sampling.cancel()
        preloadCheck?.cancel()
        preloader?.leave()
        retry?.cancel()
        seekCheck?.cancel()
    }
}
