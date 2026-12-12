package org.siloserver.silo.common.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.siloserver.silo.common.settings.UiStyle

/** Static comic ink or a soft searchlight behind the regular page content. */
@Composable
fun Modifier.batmanBackdrop(): Modifier {
    val style = LocalUiStyle.current
    val palette = style.palette ?: return this
    return when (style) {
        UiStyle.BatmanComic -> comicInk(palette)
        UiStyle.BatmanDarkKnight -> searchlight(palette)
        else -> this
    }
}

private fun Modifier.comicInk(palette: UiStylePalette): Modifier = drawWithCache {
    val width = size.width
    val height = size.height
    val edge = Path().apply {
        moveTo(0f, 0f)
        lineTo(width * 0.68f, 0f)
        lineTo(width * 0.23f, height * 0.27f)
        lineTo(width * 0.45f, height * 0.25f)
        lineTo(0f, height * 0.61f)
        close()
    }
    val blueInk = Brush.linearGradient(
        colors = listOf(palette.raised.copy(alpha = 0.9f), Color.Transparent),
        end = Offset(width * 0.65f, height * 0.53f),
    )
    val spacing = 9.dp.toPx()
    val radius = spacing * 0.23f
    val dots = Path().apply {
        for (row in 0..(height * 0.54f / spacing).toInt()) {
            val y = row * spacing
            val lineWidth = width * 0.44f - y * width * 0.62f / height.coerceAtLeast(1f)
            var x = if (row % 2 == 0) spacing / 2f else 0f
            while (x < lineWidth) {
                addOval(Rect(x - radius, y - radius, x + radius, y + radius))
                x += spacing
            }
        }
    }
    val halftone = Brush.linearGradient(
        colors = listOf(Color.Black.copy(alpha = 0.54f), Color.Transparent),
        end = Offset(width * 0.38f, height * 0.49f),
    )
    val direction = if (layoutDirection == LayoutDirection.Rtl) -1f else 1f
    onDrawBehind {
        scale(direction, 1f) {
            drawPath(edge, blueInk)
            drawPath(dots, halftone)
        }
    }
}

private fun Modifier.searchlight(palette: UiStylePalette): Modifier = drawWithCache {
    val beam = Brush.linearGradient(
        0.32f to Color.Transparent,
        0.47f to palette.focusOutline.copy(alpha = 0.03f),
        0.54f to palette.focusOutline.copy(alpha = 0.115f),
        0.62f to Color.Transparent,
        start = Offset(size.width * 0.1f, 0f),
        end = Offset(size.width * 0.68f, size.height * 0.75f),
    )
    onDrawBehind { drawRect(beam) }
}
