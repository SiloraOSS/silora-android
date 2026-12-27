package org.siloserver.silo.tv.ui.screens.player

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** Apply before the track's clip. Match the start-aligned fill's pixel bounds in either direction. */
internal fun Modifier.seekbarGlow(color: Color?, progress: Float, first: Float = 0f): Modifier {
    if (color == null || progress <= first) return this
    return drawBehind {
        val start = (size.width * first).roundToInt().toFloat()
        val end = (size.width * progress).roundToInt().toFloat()
        if (layoutDirection == LayoutDirection.Rtl) {
            drawSeekbarGlow(color, size.width - end, size.width - start)
        } else {
            drawSeekbarGlow(color, start, end)
        }
    }
}

// Approximate the subtle shadow on older TVs without an offscreen blur. The layers
// combine to about 21% opacity at the track edge and fade to 1% at 6dp.
private val glowLayers = listOf(
    6.2.dp to .012f, 5.dp to .012f, 4.dp to .025f,
    3.dp to .030f, 2.dp to .054f, 1.dp to .090f,
)

/** Expand vertically only so each played segment keeps its own ends and chapter gaps. */
internal fun DrawScope.drawSeekbarGlow(color: Color?, start: Float, end: Float) {
    if (color == null || end <= start) return
    for ((spread, alpha) in glowLayers) {
        val outset = spread.toPx()
        val height = size.height + 2 * outset
        drawRoundRect(
            color = color,
            alpha = alpha,
            topLeft = Offset(start, -outset),
            size = Size(end - start, height),
            cornerRadius = CornerRadius(height / 2),
        )
    }
}
