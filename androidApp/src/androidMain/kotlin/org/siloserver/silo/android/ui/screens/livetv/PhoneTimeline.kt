package org.siloserver.silo.android.ui.screens.livetv

import android.text.format.DateUtils
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.siloserver.silo.android.R
import org.siloserver.silo.android.ui.screens.player.PlayerChrome
import org.siloserver.silo.android.ui.screens.player.PlayerType

internal fun elapsedLabel(ms: Long): String = DateUtils.formatElapsedTime(ms.coerceAtLeast(0) / 1000)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PhoneTimeline(program: PhoneProgram, panel: PhonePanel, compact: Boolean = false) {
    val show = program.show ?: return
    val duration = program.durationMs.coerceAtLeast(1L)
    var target by remember(program.tune, show.start) { mutableStateOf<Long?>(null) }
    DisposableEffect(program.tune, show.start) { onDispose { panel.scrubbing = false } }
    val position = target ?: program.offsetMs
    val remaining = duration - position
    val preview = stringResource(R.string.phone_live_seek_time, elapsedLabel(position), elapsedLabel(duration))
    val label = stringResource(R.string.phone_live_timeline)
    val middle = when {
        target != null -> preview
        program.behindMs >= 1000L -> stringResource(R.string.phone_live_shift, elapsedLabel(program.behindMs))
        remaining < 60_000L -> stringResource(R.string.phone_live_remaining_short)
        else -> stringResource(R.string.phone_live_remaining, (remaining + 59_999L) / 60_000L)
    }
    val accent = PlayerChrome.Progress
    val ink = PlayerChrome.Paper
    val summary = Modifier.semantics {
        contentDescription = label
        stateDescription = preview
    }
    val height = if (compact) 40.dp else 48.dp
    Box(Modifier.fillMaxWidth().height(height)) {
        // Share the full program scale with the touch target even when only the last minute is stored.
        Canvas(Modifier.fillMaxWidth().height(if (compact) 18.dp else 24.dp).padding(horizontal = 6.dp)) {
            val start = if (layoutDirection == LayoutDirection.Ltr) 0f else size.width
            fun point(ms: Long) = Offset(start + (size.width - start * 2) * (ms.toFloat() / duration).coerceIn(0f, 1f), center.y)
            val line = 3.5.dp.toPx()
            drawLine(ink.copy(alpha = .25f), point(0), point(duration), line, StrokeCap.Round)
            drawLine(accent, point(0), point(position), line, StrokeCap.Round)
            program.liveMark?.let { edge ->
                if (edge - position > 1000L || target != null) {
                    val tick = Offset(0f, 5.dp.toPx())
                    drawLine(Color(0xFFFF646E), point(edge) - tick, point(edge) + tick, 2.dp.toPx(), StrokeCap.Round)
                }
            }
            if (target != null) drawCircle(accent.copy(alpha = .27f), 12.dp.toPx(), point(position))
            drawCircle(accent, if (target != null) 8.dp.toPx() else 5.5.dp.toPx(), point(position))
        }
        Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(horizontal = 3.dp, vertical = 2.dp)) {
            Text(clockLabel(show.start), style = PlayerType.Time, color = PlayerChrome.Graphite, maxLines = 1)
            Text(middle, Modifier.weight(1f).padding(horizontal = 4.dp), style = PlayerType.Time,
                color = if (target != null) accent else ink, textAlign = TextAlign.Center, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
            Text(clockLabel(show.end), style = PlayerType.Time, color = PlayerChrome.Graphite, maxLines = 1)
        }
        // Material handles touch slop, cancellation and accessibility. Commit just once on release.
        Slider(
            value = position.toFloat(),
            valueRange = 0f..duration.toFloat(),
            enabled = program.canSeek,
            onValueChange = {
                panel.scrubbing = true
                target = program.constrain(it.toLong())
            },
            onValueChangeFinished = {
                target?.let(program::seek)
                target = null
                panel.scrubbing = false
                panel.restartTimer()
            },
            thumb = { Spacer(Modifier.size(12.dp)) },
            track = { Spacer(Modifier.fillMaxWidth()) },
            modifier = Modifier.matchParentSize().then(summary),
        )
    }
}
