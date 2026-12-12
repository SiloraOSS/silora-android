package org.siloserver.silo.common.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.dp
import org.siloserver.silo.common.settings.UiStyle

/** These styles draw their own backdrop over a flat base, independent of the artwork tint. */
val UiStyle.hasIndependentBackdrop: Boolean
    get() = this == UiStyle.MidnightCinema || this == UiStyle.Aurora ||
        this == UiStyle.Blueprint || this == UiStyle.SiloraAmber

@Composable
fun Modifier.independentBackdrop(style: UiStyle, background: Color, overArtwork: Boolean = false): Modifier = when (style) {
    UiStyle.SiloraAmber -> amberGlassWall(overArtwork)
    UiStyle.MidnightCinema -> midnightCinemaBackdrop(background)
    UiStyle.Aurora -> auroraBackdrop()
    UiStyle.Blueprint -> blueprintBackdrop()
    else -> this
}

private fun Modifier.auroraBackdrop(): Modifier = drawWithCache {
    // Broad light columns fade into the background on both axes.
    val radius = (size.height * 0.49f).coerceAtLeast(1f)
    val tealCenter = Offset(size.width * 0.33f, size.height * 0.05f)
    val blueCenter = Offset(size.width * 0.72f, size.height * 0.08f)
    val tealWidth = (size.width * 0.32f).coerceAtLeast(1f) / radius
    val blueWidth = (size.width * 0.30f).coerceAtLeast(1f) / radius
    val teal = Color(0xFF61DDBB)
    val blue = Color(0xFF5B99D6)
    val tealLight = Brush.radialGradient(
        0f to teal.copy(alpha = 0.18f),
        0.44f to teal.copy(alpha = 0.09f),
        1f to Color.Transparent,
        center = tealCenter,
        radius = radius,
    )
    val blueLight = Brush.radialGradient(
        0f to blue.copy(alpha = 0.15f),
        0.45f to blue.copy(alpha = 0.07f),
        1f to Color.Transparent,
        center = blueCenter,
        radius = radius,
    )
    onDrawBehind {
        rotate(16f, pivot = tealCenter) {
            scale(tealWidth, 1f, pivot = tealCenter) {
                drawCircle(brush = tealLight, radius = radius, center = tealCenter)
            }
        }
        rotate(16f, pivot = blueCenter) {
            scale(blueWidth, 1f, pivot = blueCenter) {
                drawCircle(brush = blueLight, radius = radius, center = blueCenter)
            }
        }
    }
}

private fun Modifier.blueprintBackdrop(): Modifier = drawWithCache {
    val spacing = 28.dp.toPx().coerceAtLeast(1f)
    val grid = Path().apply {
        val left = (size.width % spacing) / 2f
        val top = (size.height % spacing) / 2f
        for (column in 0..(size.width / spacing).toInt()) {
            val x = left + column * spacing
            moveTo(x, 0f)
            lineTo(x, size.height)
        }
        for (row in 0..(size.height / spacing).toInt()) {
            val y = top + row * spacing
            moveTo(0f, y)
            lineTo(size.width, y)
        }
    }
    val edge = Color(0xFF88ACC9).copy(alpha = 0.22f)
    val sideFade = Brush.horizontalGradient(
        0f to edge, 0.26f to Color.Transparent, 0.74f to Color.Transparent, 1f to edge,
    )
    val topAndBottomFade = Brush.verticalGradient(
        0f to edge, 0.18f to Color.Transparent, 0.82f to Color.Transparent, 1f to edge,
    )
    val stroke = Stroke(width = 0.7.dp.toPx())
    onDrawBehind {
        drawPath(grid, sideFade, style = stroke)
        drawPath(grid, topAndBottomFade, style = stroke)
    }
}
