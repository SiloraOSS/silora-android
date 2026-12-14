package org.siloserver.silo.common.ui.theme

import androidx.compose.ui.graphics.Color

/** Colors shared by the phone and TV overlays. A null palette uses the upstream player colors. */
open class PlayerOsdColors(val palette: UiStylePalette?) {
    val Paper = palette?.text ?: Color(0xFFEDEDED)
    val OverlayText = palette?.text ?: Color.White
    val Highlight = palette?.focusOutline ?: Color.White
    val Graphite = palette?.mutedText ?: Paper.copy(alpha = 0.60f)
    val Faint = palette?.mutedText?.copy(alpha = 0.72f) ?: Paper.copy(alpha = 0.38f)
    val FocusFill = palette?.focusedSurface ?: Paper
    val Ink = palette?.onFocusedSurface ?: Color(0xFF0B0B0C)
    val InkMuted = Ink.copy(alpha = if (palette == null) 0.58f else 0.72f)
    val FocusOutline = palette?.focusOutline
    val Accent = palette?.accent ?: Paper
    val Progress = palette?.watchProgressFill ?: palette?.focusOutline ?: Paper
    // Dim the video without tinting the picture or lifting black letterbox bars.
    val VideoScrim = Color.Black
    val Scrim = palette?.background ?: Color.Black
    val Smoke = (palette?.chrome ?: Color(0xFF131417)).copy(alpha = 0.955f)
    val Card = palette?.surface ?: Color(0xFF17181B)
    val Chip = palette?.raised ?: Color.White.copy(alpha = 0.10f)
}
