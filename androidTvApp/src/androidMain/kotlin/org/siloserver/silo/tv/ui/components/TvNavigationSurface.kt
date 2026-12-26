package org.siloserver.silo.tv.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Glow
import androidx.tv.material3.LocalTextStyle
import androidx.tv.material3.Surface
import androidx.tv.material3.SurfaceDefaults
import org.siloserver.silo.common.ui.theme.LocalUiStyle
import org.siloserver.silo.common.ui.theme.amberGlassControl
import org.siloserver.silo.common.ui.theme.palette
import org.siloserver.silo.common.ui.theme.uiStyleButtonShape
import org.siloserver.silo.tv.ui.theme.ChromeSelectedBorder
import org.siloserver.silo.tv.ui.theme.ChromeSelectedFill
import org.siloserver.silo.tv.ui.theme.FocusedContainer
import org.siloserver.silo.tv.ui.theme.FocusedContent
import org.siloserver.silo.tv.ui.theme.SiloOnSurface
import org.siloserver.silo.tv.ui.theme.navRailLabel

/** Top menu tabs and Live TV rows share focus and selection, independently of their layout. */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun TvNavigationSurface(
    selected: Boolean,
    focused: Boolean,
    onClick: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
    onLongClick: (() -> Unit)? = null,
    interactionSource: MutableInteractionSource? = null,
    content: @Composable BoxScope.() -> Unit,
) {
    val shape = uiStyleButtonShape(RoundedCornerShape(percent = 50))
    val palette = LocalUiStyle.current.palette
    val fill = when {
        focused -> FocusedContainer
        selected -> ChromeSelectedFill
        else -> Color.Transparent
    }
    val label = when {
        focused -> FocusedContent
        selected -> palette?.text ?: SiloOnSurface
        else -> palette?.mutedText ?: SiloOnSurface.copy(alpha = 0.62f)
    }
    val border = Border(
        border = BorderStroke(1.dp, if (selected && !focused) ChromeSelectedBorder else Color.Transparent),
        shape = shape,
    )
    val focusBorder = Border(
        border = BorderStroke(1.dp, palette?.focusOutline ?: Color.Transparent),
        shape = shape,
    )
    val focusGlow = palette?.takeIf { it.hasFocusGlow }?.let {
        Glow(it.focusOutline.copy(alpha = 0.12f), 6.dp)
    } ?: Glow.None
    val body: @Composable BoxScope.() -> Unit = {
        if (focused || selected) Box(Modifier.matchParentSize().amberGlassControl(shape))
        val weight = if (focused || selected) FontWeight.SemiBold else FontWeight.Medium
        CompositionLocalProvider(LocalTextStyle provides navRailLabel.copy(color = label, fontWeight = weight)) {
            content()
        }
    }

    // The sliding rail owns its clickable modifier so collapsing it disables input
    // without applying a disabled surface's extra dimming.
    if (onClick == null) {
        Surface(
            modifier = modifier,
            shape = shape,
            colors = SurfaceDefaults.colors(containerColor = fill, contentColor = label),
            border = if (focused) focusBorder else border,
            glow = if (focused) focusGlow else Glow.None,
            content = body,
        )
        return
    }
    Surface(
        onClick = onClick,
        onLongClick = onLongClick,
        interactionSource = interactionSource,
        shape = ClickableSurfaceDefaults.shape(shape = shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = fill,
            contentColor = label,
            focusedContainerColor = FocusedContainer,
            focusedContentColor = FocusedContent,
            pressedContainerColor = FocusedContainer,
            pressedContentColor = FocusedContent,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
        border = ClickableSurfaceDefaults.border(border = border, focusedBorder = focusBorder),
        glow = ClickableSurfaceDefaults.glow(focusedGlow = focusGlow),
        modifier = modifier,
        content = body,
    )
}
