package org.siloserver.silo.common.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.res.imageResource
import org.siloserver.silo.common.R
import org.siloserver.silo.common.settings.UiStyle

private val LocalAmberCrystals = staticCompositionLocalOf<Brush?> { null }

@Composable
fun ProvideUiStyle(style: UiStyle, content: @Composable () -> Unit) {
    val crystals = if (style == UiStyle.SiloraAmber) {
        val tile = ImageBitmap.imageResource(R.drawable.ui_style_amber_control)
        remember(tile) { ShaderBrush(ImageShader(tile, TileMode.Mirror, TileMode.Mirror)) }
    } else null
    CompositionLocalProvider(LocalUiStyle provides style, LocalAmberCrystals provides crystals, content = content)
}

/** A flat amber pane with two cut corners and one tapered glint along the upper bevel. */
@Composable
fun Modifier.amberGlassWall(overArtwork: Boolean = false): Modifier {
    if (LocalUiStyle.current != UiStyle.SiloraAmber) return this
    return drawWithCache {
        val width = size.width
        val height = size.height
        val edge = size.minDimension
        val upperBevel = Path().apply {
            moveTo(width - edge * 0.47f, 0f)
            lineTo(width, 0f)
            lineTo(width, edge * 0.235f)
            lineTo(width - edge * 0.12f, edge * 0.20f)
            close()
        }
        val glint = Path().apply {
            moveTo(width - edge * 0.40f, edge * 0.04f)
            lineTo(width - edge * 0.12f, edge * 0.20f)
            lineTo(width - edge * 0.045f, edge * 0.222f)
            lineTo(width - edge * 0.12f, edge * 0.193f)
            close()
        }
        val lowerBevel = Path().apply {
            moveTo(0f, height - edge * 0.26f)
            lineTo(edge * 0.23f, height)
            lineTo(0f, height)
            close()
        }
        val strength = if (overArtwork) 0.45f else 1f
        val honey = Color(0xFFE9AC63)
        onDrawBehind {
            drawRect(Color(0xFFCB742C), alpha = 0.12f * strength)
            drawPath(upperBevel, honey, alpha = 0.15f * strength)
            drawPath(glint, Color(0xFFFFDEA3), alpha = 0.48f * strength)
            drawPath(lowerBevel, honey, alpha = 0.11f * strength)
        }
    }
}

/** Paint inside the existing silhouette, above its fill and below the label, ripple and focus ring. */
@Composable
fun Modifier.amberGlassControl(
    shape: Shape = RectangleShape,
    visible: Boolean = true,
    base: Color = Color.Unspecified,
): Modifier {
    val crystals = LocalAmberCrystals.current ?: return this
    if (!visible) return this
    return drawWithCache {
        val outline = shape.createOutline(size, layoutDirection, this)
        onDrawBehind {
            if (base != Color.Unspecified) drawOutline(outline, base)
            drawOutline(outline, crystals, alpha = 0.27f)
        }
    }
}
