package org.siloserver.silo.tv.ui.screens.livetv

import android.text.format.DateUtils
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.common.AudioAttributes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import org.siloserver.silo.common.livetv.standardLiveRenderers
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.dvr.DvrController
import org.siloserver.silo.tv.dvr.DvrMedia
import org.siloserver.silo.tv.dvr.DvrRecording
import org.siloserver.silo.tv.ui.focus.TvNavigationDialog
import org.siloserver.silo.updates.UpdatePlayback

internal class DvrPlayTarget(val recording: DvrRecording, val growing: Boolean, val damaged: Boolean)

/** Local playback never requests guide, Timeshift or catch-up media. The growing playlist
 * stays on the same timeline when the writer commits its last range. */
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
internal fun DvrPlayback(controls: DvrController, target: DvrPlayTarget, initial: Long, allowed: () -> Boolean, close: () -> Unit) {
    val id = target.recording.id
    val library by controls.library.collectAsStateWithLifecycle()
    val media = library.recordings[id]?.let { if (target.growing) it else target.recording }
    val airing = library.airing(id)
    if (media == null || airing == null || !media.playable || !controls.current) {
        LaunchedEffect(Unit) { close() }
        return
    }
    val context = LocalContext.current
    val focus = remember { FocusRequester() }
    var position by remember { mutableLongStateOf(initial) }
    var player by remember { mutableStateOf<ExoPlayer?>(null) }
    var playing by remember { mutableStateOf(true) }
    var ended by remember { mutableStateOf(false) }
    var buffering by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var controlsAt by remember { mutableLongStateOf(android.os.SystemClock.elapsedRealtime()) }
    var visible by remember { mutableStateOf(true) }
    fun show() {
        visible = true
        controlsAt = android.os.SystemClock.elapsedRealtime()
    }
    fun pausePlay() {
        show()
        if (ended) {
            player?.seekTo(0)
            ended = false
            playing = true
        } else playing = !playing
        player?.playWhenReady = playing
    }
    LifecycleResumeEffect(controls, id) {
        if (!allowed() || !controls.current) return@LifecycleResumeEffect onPauseOrDispose { }
        val engine = ExoPlayer.Builder(context, standardLiveRenderers(context)).build()
        val handle = UpdatePlayback.track { true }
        // A growing writer publishes full parts up to its final commit. Its
        // last immutable index then belongs only to this playback session.
        val finalized by lazy { controls.runtime.repository.media(controls.owner, id) }
        val source = DvrMedia.source(controls.runtime.storage, airing.destination,
            snapshot = {
                val item = controls.library.value.recordings[id]
                when {
                    !controls.current || item == null -> null
                    !target.growing -> target.recording
                    item.summary == null -> item
                    else -> finalized?.takeIf { controls.current }
                }
            },
            active = { target.growing && controls.library.value.airing(id)?.active == true },
            recordingId = id)
        val events = object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) { failed = true }
            override fun onPlaybackStateChanged(state: Int) {
                buffering = state == Player.STATE_BUFFERING
                if (state == Player.STATE_ENDED) {
                    ended = true
                    playing = false
                    show()
                }
            }
        }
        engine.addListener(events)
        engine.setAudioAttributes(AudioAttributes.DEFAULT, true)
        engine.setMediaSource(source, position)
        engine.playWhenReady = playing
        engine.prepare()
        player = engine
        onPauseOrDispose {
            if (engine.currentPosition > 0L || !buffering) position = engine.currentPosition.coerceAtLeast(0)
            // A shortened playback view must not erase a bookmark beyond a broken part.
            if (!target.damaged || target.recording.resumeMs < media.durationMs)
                controls.resume(id, if (ended) 0 else position)
            player = null
            engine.removeListener(events)
            engine.release()
            handle.close()
            playing = false
        }
    }
    DisposableEffect(Unit) { onDispose { player?.pause() } }
    LaunchedEffect(player) {
        val engine = player ?: return@LaunchedEffect
        var checkpoint = position
        while (isActive) {
            if (engine.playbackState == Player.STATE_READY || engine.playbackState == Player.STATE_ENDED) {
                position = engine.currentPosition.coerceAtLeast(0)
                if (!ended && kotlin.math.abs(position - checkpoint) >= 10_000L) {
                    if (!target.damaged || target.recording.resumeMs < media.durationMs) controls.resume(id, position)
                    checkpoint = position
                }
            }
            if (playing && android.os.SystemClock.elapsedRealtime() - controlsAt > 4_000) visible = false
            delay(250)
        }
    }
    BackHandler(onBack = close)
    TvNavigationDialog(close, androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black).focusRequester(focus).onPreviewKeyEvent {
            val key = it.nativeKeyEvent
            val down = key.action == KeyEvent.ACTION_DOWN
            when (key.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_REWIND,
                KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                    if (down) {
                        show()
                        val back = key.keyCode == KeyEvent.KEYCODE_DPAD_LEFT || key.keyCode == KeyEvent.KEYCODE_MEDIA_REWIND
                        position = (position + if (back) -15_000L else 15_000L).coerceIn(0L, (media.durationMs - 1).coerceAtLeast(0))
                        ended = false
                        player?.seekTo(position)
                    }
                    true
                }
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                    if (down && key.repeatCount == 0 &&
                        !(key.keyCode == KeyEvent.KEYCODE_MEDIA_PLAY && playing ||
                            key.keyCode == KeyEvent.KEYCODE_MEDIA_PAUSE && !playing)) pausePlay()
                    true
                }
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> { show(); true }
                else -> false
            }
        }.focusable().semantics { onClick { pausePlay(); true } }) {
            AndroidView(
                factory = { PlayerView(it).apply { useController = false; isFocusable = false } },
                modifier = Modifier.fillMaxSize(),
                update = { it.player = player; it.keepScreenOn = playing && !failed },
                onRelease = { it.player = null },
            )
            if (visible || !playing || buffering || failed) {
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color.Black.copy(alpha = .93f))))
                    .padding(horizontal = 44.dp, vertical = 30.dp)) {
                    Text(airing.program.title, color = Color.White, style = MaterialTheme.typography.headlineSmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    LinearProgressIndicator(progress = { (position.toFloat() / media.durationMs).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp), color = MaterialTheme.colorScheme.primary)
                    Row(Modifier.fillMaxWidth()) {
                        val label = when {
                            failed -> R.string.dvr_play_error
                            ended -> R.string.dvr_ended
                            buffering && airing.active && media.durationMs - position < 6_000 -> R.string.dvr_following
                            buffering -> R.string.dvr_loading_media
                            playing -> R.string.dvr_pause_hint
                            else -> R.string.dvr_play_hint
                        }
                        Text(stringResource(label), Modifier.weight(1f), color = Color.White)
                        Text(DateUtils.formatElapsedTime(position / 1000) + " / " +
                            DateUtils.formatElapsedTime(media.durationMs / 1000), color = Color.White)
                    }
                }
            }
        }
        LaunchedEffect(focus) { focus.requestFocus() }
    }
}
