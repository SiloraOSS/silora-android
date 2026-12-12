package org.siloserver.silo.common.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.siloserver.silo.common.settings.UiStyle

val UiStyle.buttonCorner: Dp?
    get() = if (this == UiStyle.Blueprint) 4.dp else null

/** Resolve the button's shape without changing the size or focus of its control. */
@Composable
fun uiStyleButtonShape(defaultShape: Shape): Shape =
    LocalUiStyle.current.buttonCorner?.let { RoundedCornerShape(it) } ?: defaultShape
