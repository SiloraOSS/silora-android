package org.siloserver.silo.common.livetv

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.source.preload.DefaultPreloadManager
import androidx.media3.exoplayer.source.preload.PreloadException
import androidx.media3.exoplayer.source.preload.PreloadManagerListener
import androidx.media3.exoplayer.source.preload.TargetPreloadStatusControl
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

internal const val PRELOAD_LEAD_MS = 7_500L
private const val PRELOAD_TARGET_MS = 2_750L
private const val PRELOAD_TIMEOUT_MS = 9_000L

// Never transfer a prepared source to a skip, a restart, a paused continuation,
// a different provider minute or an archive that changed from growing to complete.
internal fun GuideProgram.matchesPreload(request: ReplayRequest, openedAt: Long, now: Long, days: Int): Boolean =
    !request.paused && request.positionMs == 0L && request.program.canOpenArchive(days, now) &&
        request.program.start == start && request.program.end == end && request.program.archiveStart == archiveStart &&
        (end > openedAt) == (end > now)

// A time target alone doesn't bound a malformed or unusually high-bitrate stream.
// Fail a speculative load promptly. Once adopted, the usual replay retry policy
// and playback budget apply to the very same source, including future seeks.
@UnstableApi
class ReplayPreloadLimit(private val limit: Int) : DefaultLoadErrorHandlingPolicy() {
    @Volatile private var preparing = true
    private var bytes = 0

    fun adopt() { preparing = false }

    fun wrap(source: DataSource): DataSource = object : DataSource by source {
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val count = source.read(buffer, offset, length)
            if (preparing && count > 0) {
                bytes += count
                if (bytes > limit) throw IOException("Catch-up preload limit reached")
            }
            return count
        }
    }

    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
        if (preparing) C.TIME_UNSET else super.getRetryDelayMsFor(loadErrorInfo)
}

// The normal player and preloader must agree on archive times, growth, TS
// seeking and URL masking. Only the speculative load has an extra byte limit.
@UnstableApi
class ReplayMedia(
    http: OkHttpClient,
    provider: XtreamProvider,
    channel: LiveChannel,
    val program: GuideProgram,
    val window: ReplayWindow,
    val openedAt: Long,
    val trace: ChannelTrace?,
    item: MediaItem,
    private val limit: ReplayPreloadLimit? = null,
) {
    val transport: ChannelTransport
    val source: MediaSource

    init {
        val growing = program.end > openedAt
        val url = provider.replayUrl(channel, window.recording(program, openedAt))
        transport = if (!growing) ChannelTransport(http, url, trace)
        else ChannelTransport(http, url, trace) { source, changeAddress ->
            GrowingReplaySource(source, program.end, trace) { previous ->
                val now = clockSeconds()
                // Allow for the recorder lagging the clock when the last response opened.
                val fresh = ReplayWindow.forTarget(program, (previous - program.start - 30L) * 1000, now)
                changeAddress(provider.replayUrl(channel, fresh.recording(program, now)))
            }
        }
        val data = if (limit == null) transport else DataSource.Factory { limit.wrap(transport.createDataSource()) }
        // Only completed recordings can trust a final duration.
        val factory = ProgressiveMediaSource.Factory(data, replayExtractors(window, program.takeUnless { growing }))
        if (limit != null) {
            factory.setLoadErrorHandlingPolicy(limit)
        } else if (!growing && !program.hasArchive) {
            // A manual attempt can reach an absent recording. Stop on the first
            // failed open, but retain normal recovery after playback starts.
            factory.setLoadErrorHandlingPolicy(object : DefaultLoadErrorHandlingPolicy() {
                override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long =
                    if (loadErrorInfo.loadEventInfo.bytesLoaded == 0L) C.TIME_UNSET
                    else super.getRetryDelayMsFor(loadErrorInfo)
            })
        }
        source = factory.createMediaSource(item)
    }

    fun adopt() {
        limit?.adopt()
        trace?.handoff()
    }
}

@UnstableApi
class ReplayHandoff(
    val media: ReplayMedia,
    val player: ExoPlayer,
    val manager: DefaultPreloadManager,
    val source: MediaSource,
)

// Main thread, scoped to one tuned channel and provider. An unclaimed preload
// owns its transport. A handoff moves that ownership to the new player.
@UnstableApi
class ReplayPreloader(private val scope: CoroutineScope, private val preferSurroundSound: Boolean = false) {
    private class Pending(
        val media: ReplayMedia,
        val builder: DefaultPreloadManager.Builder,
        val manager: DefaultPreloadManager,
        val source: MediaSource,
    ) {
        var ready = false
        var transfer: ReplayRequest? = null
    }

    private var pending: Pending? = null
    val hasPending: Boolean get() = pending != null
    private var expiry: Job? = null

    fun prepare(context: Context, media: ReplayMedia, budget: Int, size: LiveBufferSize) {
        cancel("replaced")
        val goal = TargetPreloadStatusControl<Int, DefaultPreloadManager.PreloadStatus> {
            DefaultPreloadManager.PreloadStatus.specifiedRangeLoaded(PRELOAD_TARGET_MS)
        }
        var manager: DefaultPreloadManager? = null
        try {
            val builder = DefaultPreloadManager.Builder(context, goal)
                .setRenderersFactory(standardLiveRenderers(context))
                .setTrackSelectorFactory { LiveAudioTrackSelector(it, preferSurroundSound) }
                .setLoadControl(replayLoadControl(budget, size))
            manager = builder.build()
            manager.add(media.source, 0)
            val source = checkNotNull(manager.getMediaSource(media.source.mediaItem))
            val candidate = Pending(media, builder, manager, source)
            pending = candidate
            manager.addListener(object : PreloadManagerListener {
                override fun onCompleted(mediaItem: MediaItem) {
                    if (pending !== candidate) return
                    candidate.ready = true
                    media.trace?.preload("ready")
                }

                override fun onError(exception: PreloadException) {
                    if (pending === candidate) cancel("failed")
                }
            })
            expiry = scope.launch {
                delay(PRELOAD_TIMEOUT_MS)
                if (pending === candidate) cancel("expired")
            }
            media.trace?.preload("start")
            manager.invalidate()
        } catch (_: RuntimeException) {
            // No media URL or exception details in diagnostics.
            if (pending != null) cancel("failed") else {
                media.transport.cancel()
                manager?.release()
                media.trace?.preload("failed")
            }
        }
    }

    fun continueWith(request: ReplayRequest, days: Int) {
        val candidate = pending ?: return
        val media = candidate.media
        if (candidate.ready && media.program.matchesPreload(request, media.openedAt, clockSeconds(), days)) {
            candidate.transfer = request
        } else cancel("unavailable")
    }

    fun take(request: ReplayRequest?): ReplayHandoff? {
        val candidate = pending ?: return null
        if (request == null || request !== candidate.transfer) {
            cancel("changed")
            return null
        }
        // Only build the compatible player after the old player has released
        // its audio output. Even a paused second player can disrupt passthrough.
        val player = try {
            candidate.builder.buildExoPlayer()
        } catch (_: RuntimeException) {
            cancel("failed")
            return null
        }
        detach()
        candidate.media.adopt()
        return ReplayHandoff(candidate.media, player, candidate.manager, candidate.source)
    }

    fun leave() {
        if (pending?.transfer == null) cancel("exit")
    }

    private fun detach() {
        expiry?.cancel()
        expiry = null
        pending?.manager?.clearListeners()
        pending = null
    }

    fun cancel(reason: String) {
        val candidate = pending ?: return
        detach()
        candidate.media.transport.cancel()
        candidate.manager.release()
        candidate.media.trace?.preload(reason)
    }
}
