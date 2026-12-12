package org.siloserver.silo.common.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.LayoutDirection
import org.siloserver.silo.common.settings.UiStyle

/** A static wash behind settings content for tinted styles. */
@Composable
fun Modifier.uiStyleSettingsBackdrop(): Modifier {
    val style = LocalUiStyle.current
    val palette = style.palette ?: return this
    if (style == UiStyle.MidnightCinema) return midnightCinemaBackdrop(palette.background)
    if (style.hasBatmanBackdrop) return batmanBackdrop()
    return drawWithCache {
        val width = size.width
        val height = size.height
        val wash = Brush.radialGradient(
            0f to palette.raised.copy(alpha = 0.48f),
            0.58f to palette.chrome.copy(alpha = 0.34f),
            1f to Color.Transparent,
            center = Offset(width * 0.82f, height * 0.58f),
            radius = size.maxDimension.coerceAtLeast(1f) * 0.86f,
        )
        val upperCurve = Path().apply {
            moveTo(width * 0.12f, height)
            cubicTo(width * 0.50f, height * 0.98f, width * 0.73f, height * 0.59f, width, height * 0.40f)
            lineTo(width, height)
            close()
        }
        val lowerCurve = Path().apply {
            moveTo(width * 0.41f, height)
            cubicTo(width * 0.63f, height * 0.96f, width * 0.82f, height * 0.72f, width, height * 0.64f)
            lineTo(width, height)
            close()
        }
        val upperLight = Brush.linearGradient(
            colors = listOf(palette.backdropHighlight.copy(alpha = 0.07f), Color.Transparent),
            start = Offset(width, height * 0.40f),
            end = Offset(width * 0.32f, height),
        )
        val lowerLight = Brush.linearGradient(
            colors = listOf(palette.backdropHighlight.copy(alpha = 0.05f), Color.Transparent),
            start = Offset(width, height * 0.64f),
            end = Offset(width * 0.52f, height),
        )
        val horizontalDirection = if (layoutDirection == LayoutDirection.Rtl) -1f else 1f
        onDrawBehind {
            scale(horizontalDirection, 1f) {
                drawRect(wash)
                drawPath(upperCurve, upperLight)
                drawPath(lowerCurve, lowerLight)
            }
        }
    }
}
