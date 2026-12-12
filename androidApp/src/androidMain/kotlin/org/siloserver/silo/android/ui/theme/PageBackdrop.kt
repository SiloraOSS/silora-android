package org.siloserver.silo.android.ui.theme

import androidx.compose.foundation.background
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import org.siloserver.silo.common.ui.theme.LocalUiStyle
import org.siloserver.silo.common.ui.theme.hasIndependentBackdrop
import org.siloserver.silo.common.ui.theme.independentBackdrop
import org.siloserver.silo.common.ui.theme.palette

/**
 * The signed-in page canvas, matching iOS `SiloPageBackdrop`
 * (silo-apple `iosApp/iosApp/Extensions/ViewExtensions.swift`).
 *
 * [SiloPageBackground] already carried iOS's #111111 base, but Android painted
 * it flat while iOS lays two static washes over it: a broad off-centre
 * highlight and a top-to-bottom shade. Both are deliberately near-invisible in
 * isolation — together they stop a full-screen charcoal fill from reading as a
 * dead slab. The tinted styles use their own colors for the same layers.
 */
private val PageBackdropHighlightRadius = 520.dp

@Composable
fun Modifier.siloPageBackdrop(): Modifier {
    val background = MaterialTheme.colorScheme.background
    val style = LocalUiStyle.current
    if (style.hasIndependentBackdrop) return this.background(background).independentBackdrop(style, background)
    val palette = style.palette
    val highlightRadiusPx = with(LocalDensity.current) { PageBackdropHighlightRadius.toPx() }
    return drawWithCache {
        val highlight = Brush.radialGradient(
            0.00f to (palette?.raised?.copy(alpha = 0.64f) ?: Color.White.copy(alpha = 0.035f)),
            0.36f to (palette?.raised?.copy(alpha = 0.32f) ?: Color.White.copy(alpha = 0.018f)),
            1.00f to Color.Transparent,
            center = Offset(size.width * 0.46f, size.height * 0.42f),
            radius = highlightRadiusPx,
        )
        val shade = Brush.verticalGradient(
            0.00f to (palette?.chrome?.copy(alpha = 0.55f) ?: Color.White.copy(alpha = 0.012f)),
            0.45f to Color.Transparent,
            1.00f to Color.Black.copy(alpha = if (palette != null) 0.16f else 0.045f),
        )
        onDrawBehind {
            drawRect(color = background)
            drawRect(brush = highlight)
            drawRect(brush = shade)
        }
    }
}
