package org.siloserver.silo.android.ui.screens.livetv

import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import org.siloserver.silo.common.livetv.GuideProgram
import org.siloserver.silo.common.livetv.ProgramSeekRange
import org.siloserver.silo.common.livetv.ProgramSeekSource

/** The clock describes the program under the playhead, including when it belongs to yesterday. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class PhoneProgram(
    private val playback: PhonePlayback,
    private val programs: List<GuideProgram>,
    val nowMs: Long = System.currentTimeMillis(),
) {
    val tune = playback.session
    private val elapsed = SystemClock.elapsedRealtime()
    private val position = tune?.engine?.currentPosition ?: 0L
    private val delay = tune?.liveDelay
    val behindMs = delay?.manualAt(elapsed) ?: 0L
    private val adaptiveMs = delay?.adaptiveMs ?: 0L
    private val broadcastMs = nowMs - adaptiveMs - behindMs
    val show = programs.firstOrNull { broadcastMs / 1000L in it.start until it.end }
    val next = programs.firstOrNull { it.start > broadcastMs / 1000L }
    val durationMs = show?.let { (it.end - it.start) * 1_000L } ?: 0L
    val offsetMs = show?.let { (broadcastMs - it.start * 1000).coerceIn(0L, durationMs) } ?: 0L
    private val hls = tune?.usingHls == true && playback.options.timeshift
    private val retained = if (tune == null || !tune.canSeek) null else if (hls) {
        (0L until tune.engine.duration).takeUnless { it.isEmpty() }
    } else tune.timeshift?.seekablePositions(position, behindMs + adaptiveMs)
    private val origin = broadcastMs - position
    private fun range(program: GuideProgram) = ProgramSeekRange(
        program, nowMs, retained?.let { origin + it.first }, archiveDays = 0,
        latestLocalMs = retained?.let { origin + it.last } ?: nowMs, adaptiveDelayMs = adaptiveMs,
    )
    private val currentRange = show?.let(::range)
    private val ready = tune?.rendered == true && tune.status == null
    val liveMark = currentRange?.last?.takeIf { currentRange.airing }
    val canSeek = ready && currentRange?.canSeek == true
    val canRestart = ready && currentRange?.source(0L) == ProgramSeekSource.Local
    val canReturn = ready && behindMs > 0L
    val canBack = ready && retained != null && position - 15_000L in retained
    val canForward = canReturn && (retained != null || behindMs <= playback.options.forward.durationMs)

    fun constrain(offset: Long) = currentRange?.constrain(offset, offset > offsetMs) ?: offsetMs

    // Re-read the writer and decoder at release. A drag may last longer than the retained data.
    fun seek(offset: Long): Boolean {
        val latest = PhoneProgram(playback, programs)
        if (latest.tune !== tune || !latest.ready || latest.show?.start != show?.start) return false
        val range = latest.currentRange ?: return false
        val target = latest.constrain(offset)
        return when (range.source(target)) {
            ProgramSeekSource.Local -> latest.localSeek(range.behindLiveMs(target))
            ProgramSeekSource.Live -> latest.returnToLive()
            else -> false
        }
    }

    private fun localSeek(behind: Long): Boolean {
        if (tune == null || playback.session !== tune || !ready) return false
        val target = position + behindMs - behind
        if (retained == null || target !in retained) return false
        if (!hls && tune.timeshift?.contains(target, behind + adaptiveMs) != true) return false
        tune.seekLocal(target, behind)
        return true
    }

    fun skip(forward: Boolean): Boolean {
        val latest = PhoneProgram(playback, programs)
        if (latest.tune !== tune || !latest.ready) return false
        val desired = latest.behindMs + if (forward) -playback.options.forward.durationMs else 15_000L
        return if (desired <= 0L) latest.returnToLive() else latest.localSeek(desired)
    }

    fun returnToLive(): Boolean {
        if (!canReturn || playback.session !== tune) return false
        if (!localSeek(0L)) playback.open()
        return true
    }
}
