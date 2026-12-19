package org.siloserver.silo.android.ui.screens.livetv

import android.os.SystemClock
import androidx.media3.common.util.UnstableApi
import org.siloserver.silo.common.livetv.GuideProgram
import org.siloserver.silo.common.livetv.LIVE_REWIND_STEP_MS
import org.siloserver.silo.common.livetv.ProgramSeekRange
import org.siloserver.silo.common.livetv.ProgramSeekSource
import org.siloserver.silo.common.livetv.ReplayRequest
import org.siloserver.silo.common.livetv.adjacent
import org.siloserver.silo.common.livetv.seekLimit

/** A snapshot of the scheduled program and the clocks of the currently attached transport. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class PhoneProgram(
    private val playback: PhonePlayback,
    private val programs: List<GuideProgram>,
    private val nowMs: Long = System.currentTimeMillis(),
) {
    val tune = playback.session
    private val replay = tune?.replay
    val recorded = replay != null
    private val days = playback.guide.days(playback.channel)
    private val now = nowMs / 1000
    private val position = tune?.engine?.currentPosition ?: 0L
    private val delay = tune?.liveDelay
    val behindMs = delay?.manualAt(SystemClock.elapsedRealtime()) ?: 0L
    private val adaptiveMs = delay?.adaptiveMs ?: 0L
    private val broadcastMs = nowMs - adaptiveMs - behindMs
    val show = replay?.program ?: programs.firstOrNull { broadcastMs / 1000L in it.start until it.end }
    val next = programs.firstOrNull { it.start > (show?.start ?: (broadcastMs / 1000L)) }
    val durationMs = show?.let { (it.end - it.start) * 1_000L } ?: 0L
    val offsetMs = when {
        replay != null && tune != null -> (tune.interruptedAtMs ?: tune.window.position(position)).coerceIn(0L, durationMs)
        show != null -> (broadcastMs - show.start * 1000).coerceIn(0L, durationMs)
        else -> 0L
    }
    private val hls = tune?.usingHls == true && playback.options.timeshift
    private val retained = if (recorded || tune == null || !tune.canSeek) null else if (hls) {
        (0L until tune.engine.duration).takeUnless { it.isEmpty() }
    } else tune.timeshift?.seekablePositions(position, behindMs + adaptiveMs)
    private val origin = broadcastMs - position

    private fun range(program: GuideProgram) = ProgramSeekRange(
        program, nowMs, retained?.let { origin + it.first }, days,
        latestLocalMs = retained?.let { origin + it.last } ?: nowMs, adaptiveDelayMs = adaptiveMs,
    )

    private val currentRange = show?.let(::range)
    private val ready = tune?.rendered == true && tune.status == null
    // A provider estimate or a seekable snapshot is required. EPG length alone is not seekability.
    private val limit = if (tune != null && replay != null && tune.canSeek) {
        val length = tune.window.duration(tune.engine.duration, tune.engine.bufferedPosition)
        replay.program.seekLimit(length, now, offsetMs)
    } else 0L
    val liveMark = currentRange?.last?.takeIf { currentRange.airing }
    val canSeek = ready && if (recorded) limit > 0L else currentRange?.canSeek == true
    val canRestart = ready && if (recorded) limit > 0L else currentRange?.source(0L).canStart()
    val canReturn = recorded || (ready && behindMs > 0L)

    private fun ProgramSeekSource?.canStart() = when (this) {
        ProgramSeekSource.Archive, ProgramSeekSource.Local -> true
        else -> false
    }

    private val previous = show?.adjacent(programs, false)?.takeIf { ready }
    private val previousSource = previous?.let { range(it).source(0L) }
    val previousProgram = previous?.takeIf { previousSource.canStart() }
    val nextProgram = show?.adjacent(programs, true)?.takeIf { ready && range(it).source(0L).canStart() }
    // Stay on the same broadcast when its archive flag changes. A complete local
    // recording already covers Previous, even if the provider has no replay.
    val previousArchiveAt = previous?.start?.takeIf { !recorded && previousSource != ProgramSeekSource.Local }

    fun constrain(offset: Long): Long {
        if (recorded) return offset.coerceIn(0L, limit)
        return currentRange?.constrain(offset, offset > offsetMs) ?: offsetMs
    }

    private fun refresh(): PhoneProgram? {
        if (playback.session !== tune || tune == null) return null
        return PhoneProgram(playback, programs).takeIf { it.ready && it.show?.start == show?.start }
    }

    // The edge moves while a finger is down. Remember the viewer's intent, not an old timestamp.
    fun seek(offset: Long, liveEdge: Boolean = false): Boolean {
        val latest = refresh() ?: return false
        if (liveEdge) return latest.returnToLive()
        if (!latest.canSeek) return false
        val target = latest.constrain(offset)
        if (recorded) {
            tune?.seekReplay(target)
            return true
        }
        return latest.seekProgram(latest.currentRange ?: return false, target)
    }

    fun jump(forward: Boolean) {
        val latest = refresh() ?: return
        val program = (if (forward) latest.nextProgram else latest.previousProgram) ?: return
        latest.seekProgram(latest.range(program), 0L)
    }

    private fun seekProgram(range: ProgramSeekRange, target: Long): Boolean {
        if (tune == null || playback.session !== tune || !ready) return false
        when (range.source(target)) {
            ProgramSeekSource.Live -> return returnToLive()
            ProgramSeekSource.Local -> {
                if (localSeek(range.behindLiveMs(target))) return true
                // The writer can evict the oldest packet between sampling and release.
                if (range.copy(oldestLocalMs = null).source(target) != ProgramSeekSource.Archive) return false
            }
            ProgramSeekSource.Archive -> Unit
            null -> return false
        }
        playback.open(range.program.continueAt(target, now, paused = !tune.playing))
        return true
    }

    private fun localSeek(behind: Long): Boolean {
        if (recorded || tune == null || playback.session !== tune || !ready) return false
        val target = position + behindMs - behind
        if (retained == null || target !in retained) return false
        if (!hls && tune.timeshift?.contains(target, behind + adaptiveMs) != true) return false
        tune.seekLocal(target, behind)
        return true
    }

    // Keep the gesture's advertised interval. Never silently turn a 15-second tap into a
    // 75-second provider rewind when neither memory nor the archive covers the target.
    private fun skipTarget(forward: Boolean) =
        if (forward) playback.options.forward.durationMs else -LIVE_REWIND_STEP_MS

    private fun archiveTarget(delta: Long): ReplayRequest? {
        val current = show ?: return null
        val time = broadcastMs + delta
        val program = if (time / 1000 in current.start until current.end) current
            else current.adjacent(programs, delta > 0) ?: return null
        val target = time - program.start * 1000
        val archive = range(program).copy(oldestLocalMs = null)
        if (archive.source(target) != ProgramSeekSource.Archive) return null
        return program.continueAt(target, now, paused = tune?.playing == false)
    }

    private fun canSkip(forward: Boolean): Boolean {
        if (!ready) return false
        val delta = skipTarget(forward)
        if (recorded) {
            if (!canSeek) return false
            if (!forward) return offsetMs > 0L
            return offsetMs < limit || (offsetMs + delta >= durationMs && nextProgram != null)
        }
        if (forward && behindMs <= delta) return canReturn
        return (retained != null && position + delta in retained) || archiveTarget(delta) != null
    }

    val canBack = canSkip(false)
    val canForward = canSkip(true)

    fun skip(forward: Boolean): Boolean {
        val latest = refresh() ?: return false
        if (!latest.canSkip(forward)) return false
        val active = latest.tune ?: return false
        val delta = latest.skipTarget(forward)
        if (latest.replay != null) {
            val target = latest.replay.copy(positionMs = latest.offsetMs).step(delta)
            val nextOffset = target.nextProgramOffsetMs(latest.nowMs)
            if (nextOffset != null && latest.nextProgram != null) active.continuePlayback(nextOffset)
            else active.seekReplay(latest.constrain(target.positionMs))
        } else {
            val desired = latest.behindMs - delta
            if (desired <= 0L) return latest.returnToLive()
            if (!latest.localSeek(desired)) playback.open(latest.archiveTarget(delta) ?: return false)
        }
        return true
    }

    fun returnToLive(): Boolean {
        if (!canReturn || playback.session !== tune) return false
        if (!localSeek(0L)) playback.open()
        return true
    }
}
