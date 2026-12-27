package org.siloserver.silo.tv.ui.screens.player

import androidx.compose.foundation.border
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import org.siloserver.silo.common.ui.theme.LocalUiStyle
import org.siloserver.silo.common.ui.theme.PlayerOsdColors
import org.siloserver.silo.common.ui.theme.UiStylePalette
import org.siloserver.silo.common.ui.theme.palette
import org.siloserver.silo.tv.ui.theme.InterFamily
import org.siloserver.silo.tv.ui.theme.startTextAlign

private val LocalTvPlayerChrome = staticCompositionLocalOf { TvPlayerColors(null) }

internal val TvPlayerChrome: TvPlayerColors
    @Composable get() = LocalTvPlayerChrome.current

internal val TvPlayerType: TvPlayerTypography
    @Composable get() = if (LocalLayoutDirection.current == LayoutDirection.Rtl) TvPlayerChrome.mirroredTypography else TvPlayerChrome.typography

@Composable
internal fun ProvideTvPlayerChrome(content: @Composable () -> Unit) {
    val palette = LocalUiStyle.current.palette
    val colors = remember(palette) { TvPlayerColors(palette) }
    CompositionLocalProvider(LocalTvPlayerChrome provides colors, content = content)
}

@Composable
internal fun Modifier.playerFocusBorder(focused: Boolean, shape: Shape): Modifier {
    val outline = TvPlayerChrome.FocusOutline
    return if (focused && outline != null) border(2.dp, outline, shape) else this
}

internal class TvPlayerColors(palette: UiStylePalette?) : PlayerOsdColors(palette) {
    val ProgressGlow = Progress.takeIf { FocusOutline != null }
    val PanelGlass = (palette?.chrome ?: Color(0xFF1A1A1A)).copy(alpha = 0.88f)
    val GlassStroke = palette?.border ?: Color.White.copy(alpha = 0.14f)
    val PillGlass = (palette?.raised ?: Color(0xFF2C2C2C)).copy(alpha = 0.72f)
    val SeekGlass = (palette?.surface ?: Color(0xFF181818)).copy(alpha = 0.75f)
    val SelectedTab = palette?.raised ?: Color.White.copy(alpha = 0.16f)
    val PanelStroke = palette?.border ?: Color.White.copy(alpha = 0.10f)
    val ButtonRest = palette?.raised?.copy(alpha = 0.92f) ?: Color.Black.copy(alpha = 0.35f)
    val ButtonRing = palette?.border ?: Color.White.copy(alpha = 0.22f)
    val Selected = palette?.raised ?: Color.White.copy(alpha = 0.075f)

    /** Destructive: bright red text at rest, a red fill on focus. */
    val Stop = Color(0xFFFF453A)
    val StopText = Color(0xFFFF6961)
    val StopRest = Stop.copy(alpha = 0.12f)

    /** Lifts text off a bright picture where the shade behind it is light. */
    val TextShadow = Shadow(color = Color.Black.copy(alpha = 0.55f), offset = Offset(0f, 1f), blurRadius = 4f)

    val SideInset = 48.dp
    val BottomInset = 26.dp
    val typography = TvPlayerTypography(this, LayoutDirection.Ltr.startTextAlign)
    val mirroredTypography = TvPlayerTypography(this, LayoutDirection.Rtl.startTextAlign)
}

/**
 * Text that is read meets the TV app's 14sp floor. The two exceptions are
 * chrome at tvOS half scale, approved as is: the
 * uppercase eyebrow above titles and sections, and the SDH/FORCED chips.
 */
internal class TvPlayerTypography(colors: PlayerOsdColors, startAlign: TextAlign) {
    private val base = TextStyle(
        fontFamily = InterFamily,
        color = colors.Paper,
        textDirection = TextDirection.Content,
        textAlign = startAlign,
    )

    val Eyebrow = base.copy(
        fontSize = 11.sp,
        lineHeight = 14.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.14.em,
        color = colors.Graphite,
    )
    val Title = base.copy(fontSize = 27.sp, lineHeight = 33.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.018).em)
    val Time = base.copy(fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum")
    val ButtonLabel = base.copy(fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold)
    val ButtonValue = ButtonLabel.copy(fontWeight = FontWeight.Medium)
    val Tab = base.copy(fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold)
    val Row = base.copy(fontSize = 15.sp, lineHeight = 20.sp, fontWeight = FontWeight.Medium)
    val RowDetail = base.copy(fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium, color = colors.Graphite)
    /** A row's value. Not tabular: Inter's tnum also widens hyphens ("X - Large"). */
    val Value = RowDetail

    /** Columns of times and counts that must line up, such as chapter starts. */
    val Figures = RowDetail.copy(fontFeatureSettings = "tnum")
    val Chip = base.copy(
        fontSize = 9.sp,
        lineHeight = 11.sp,
        fontWeight = FontWeight.Bold,
        letterSpacing = 0.07.em,
        color = colors.Paper.copy(alpha = 0.78f),
    )
    val DialogTitle = base.copy(fontSize = 21.sp, lineHeight = 26.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.01).em)
    val ConfirmTitle = base.copy(fontSize = 24.sp, lineHeight = 30.sp, fontWeight = FontWeight.Bold, letterSpacing = (-0.015).em)
    val Body = base.copy(fontSize = 15.sp, lineHeight = 22.sp, color = colors.Graphite)
    val Button = base.copy(fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold)
}
