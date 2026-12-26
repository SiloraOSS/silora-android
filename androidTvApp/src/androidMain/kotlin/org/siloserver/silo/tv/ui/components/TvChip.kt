package org.siloserver.silo.tv.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Surface
import androidx.tv.material3.Text
import org.siloserver.silo.common.ui.theme.LocalUiStyle
import org.siloserver.silo.common.ui.theme.amberGlassControl
import org.siloserver.silo.common.ui.theme.palette
import org.siloserver.silo.tv.ui.theme.FocusedContainer
import org.siloserver.silo.tv.ui.theme.FocusedContent

/** The fill marks the active filter. The outline follows D-pad focus. */
@Composable
fun TvFilterChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    contentPadding: PaddingValues = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
    textStyle: TextStyle = MaterialTheme.typography.labelLarge,
) {
    TvFilterChip(selected, onClick, modifier, contentPadding) {
        Text(text = text, style = textStyle)
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun TvFilterChip(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
    contentPadding: PaddingValues,
    content: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(100.dp)
    val palette = LocalUiStyle.current.palette
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val fill = if (selected) FocusedContainer else Color.Transparent
    val label = if (selected) FocusedContent else Color.White.copy(alpha = 0.82f)
    val focusRing = Border(
        border = BorderStroke(2.dp, palette?.focusOutline ?: Color.White),
        shape = shape,
        // Keep the entire stroke visible at either end of a scrolling row.
        inset = (-1).dp,
    )
    Surface(
        onClick = onClick,
        interactionSource = interactionSource,
        shape = ClickableSurfaceDefaults.shape(shape = shape),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = fill,
            contentColor = label,
            focusedContainerColor = fill,
            focusedContentColor = label,
            pressedContainerColor = fill,
            pressedContentColor = label,
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f),
        border = ClickableSurfaceDefaults.border(
            border = Border(
                border = BorderStroke(
                    width = if (selected) 0.dp else 1.dp,
                    color = if (selected) Color.Transparent else Color.White.copy(alpha = 0.12f),
                ),
                shape = shape,
            ),
            focusedBorder = focusRing,
            pressedBorder = focusRing,
        ),
        modifier = modifier,
    ) {
        Box(
            modifier = Modifier
                .amberGlassControl(shape)
                .then(
                    if (palette == null && selected && isFocused) {
                        Modifier.border(3.5.dp, Color.Black, shape)
                    } else Modifier
                )
                .padding(contentPadding),
            contentAlignment = Alignment.Center,
        ) {
            content()
        }
    }
}
