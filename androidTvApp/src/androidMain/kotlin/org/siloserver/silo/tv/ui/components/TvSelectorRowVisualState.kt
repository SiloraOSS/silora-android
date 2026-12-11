package org.siloserver.silo.tv.ui.components

import androidx.compose.ui.graphics.Color
import org.siloserver.silo.common.ui.theme.UiStylePalette
import org.siloserver.silo.tv.ui.theme.DarkBackground
import org.siloserver.silo.tv.ui.theme.SiloOnSurface

internal data class TvSelectorRowVisualState(
    val container: Color,
    val content: Color,
    val border: Color,
)

internal fun tvSelectorRowVisualState(
    focused: Boolean,
    selected: Boolean,
    enabled: Boolean,
    focusedContainer: Color = SiloOnSurface,
    focusedContent: Color = DarkBackground,
    palette: UiStylePalette? = null,
): TvSelectorRowVisualState = when {
    // Rows sit on the Skyline glass panel (tvSkylinePanelChrome), so idle and
    // disabled rows are transparent like the cascade's; only focus (inverted
    // capsule) and the current selection (soft tint) paint a fill.
    !enabled -> TvSelectorRowVisualState(
        Color.Transparent,
        (palette?.text ?: SiloOnSurface).copy(alpha = 0.38f),
        Color.Transparent,
    )
    focused -> TvSelectorRowVisualState(
        focusedContainer,
        focusedContent,
        palette?.focusOutline ?: focusedContent.copy(alpha = 0.22f),
    )
    selected -> TvSelectorRowVisualState(
        palette?.chrome ?: SiloOnSurface.copy(alpha = 0.075f),
        palette?.text ?: SiloOnSurface,
        palette?.border ?: SiloOnSurface.copy(alpha = 0.28f),
    )
    else -> TvSelectorRowVisualState(Color.Transparent, palette?.text ?: SiloOnSurface, Color.Transparent)
}
