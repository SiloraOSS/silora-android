package org.siloserver.silo.tv.ui.components

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.unit.dp
import org.siloserver.silo.common.ui.marquee.rememberReduceMotion

@Composable
internal fun Modifier.videoClubCoverLift(enabled: Boolean, focused: Boolean): Modifier {
    if (!enabled || rememberReduceMotion()) return this
    val lift = animateDpAsState(if (focused) 5.dp else 0.dp, tween(140), label = "rental-case-lift")
    // Leave the focus rectangle in its grid slot. Moving the node itself lets
    // D-pad Down see an adjacent, resting cover as a candidate below it.
    return drawWithContent {
        translate(top = -lift.value.toPx()) { this@drawWithContent.drawContent() }
    }
}
