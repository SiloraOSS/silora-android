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

private const val GlowStrength = .60f
private val GlowSpread = 8.dp

// Approximate the preview's shadow on older TVs without an offscreen blur.
// The overlapping layers give 60% strength about 32% opacity at the track edge.
private val glowLayers = listOf(
    GlowSpread to GlowStrength * .032f,
    GlowSpread * .81f to GlowStrength * .032f,
    GlowSpread * .65f to GlowStrength * .067f,
    GlowSpread * .48f to GlowStrength * .081f,
    GlowSpread * .32f to GlowStrength * .149f,
    GlowSpread * .16f to GlowStrength * .259f,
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
