package org.siloserver.silo.common.ui.theme

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.scale

/** An upper-right projector pool that fades into the dark space under the artwork. */
fun Modifier.midnightCinemaBackdrop(background: Color): Modifier = drawWithCache {
    val center = Offset(size.width * 0.79f, size.height * 0.21f)
    val radius = (size.height * 0.38f).coerceAtLeast(1f)
    val horizontalScale = (size.width * 0.40f).coerceAtLeast(1f) / radius
    val glow = Brush.radialGradient(
        0f to Color(0xFFB29874).copy(alpha = 0.27f),
        0.43f to Color(0xFF967A56).copy(alpha = 0.13f),
        1f to Color.Transparent,
        center = center,
        radius = radius,
    )
    val fade = Brush.verticalGradient(
        0.25f to Color.Transparent,
        0.62f to background,
        1f to background,
    )
    onDrawBehind {
        scale(scaleX = horizontalScale, scaleY = 1f, pivot = center) {
            drawCircle(brush = glow, radius = radius, center = center)
        }
        drawRect(fade)
    }
}
