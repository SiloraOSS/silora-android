package org.siloserver.silo.common.ui.theme

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.siloserver.silo.common.overlays.CardOverlayVariant
import org.siloserver.silo.common.overlays.WatchStatusContent
import org.siloserver.silo.common.overlays.WatchStatusMetrics
import org.siloserver.silo.common.settings.UiStyle
import org.siloserver.silo.overlays.CardWatchStatus

val HiFiIvory = Color(0xFFEFEBDD)
val HiFiAmber = Color(0xFFE1AD62)
private val Metal = Color(0xFF424541)
private val Glass = Color(0xFF111715)
private val Muted = Color(0xFFB8BCAF)
val isHiFi: Boolean
    @Composable get() = LocalUiStyle.current == UiStyle.HiFi

/** The bezel and smoked display form one passive surface around live artwork and metadata. */
fun Modifier.hiFiFaceplate(): Modifier = this
    .background(Brush.verticalGradient(listOf(Metal, Color(0xFF2B2D2B))), RoundedCornerShape(5.dp))
    .border(1.dp, Color(0xFF62645B), RoundedCornerShape(5.dp))
    .drawBehind {
        // Fine machining lines are confined to the metal rim.
        val bevel = 5.dp.toPx()
        for (i in 1..3) {
            val y = bevel * i / 4
            drawLine(Color.White.copy(alpha = 0.05f), Offset(bevel, y), Offset(size.width - bevel, y))
            drawLine(Color.Black.copy(alpha = 0.10f), Offset(bevel, size.height - y), Offset(size.width - bevel, size.height - y))
        }
    }
    .padding(5.dp)
    .clip(RoundedCornerShape(2.dp))
    .background(Brush.verticalGradient(listOf(Color(0xFF22302A), Glass)))

/** The needle shows the selected cover's position in the current shelf. */
@Composable
fun HiFiTuningScale(index: Int, count: Int, modifier: Modifier = Modifier) {
    Canvas(modifier.fillMaxWidth().height(12.dp)) {
        val start = 2.dp.toPx()
        val span = (size.width - start * 2).coerceAtLeast(0f)
        val intervals = (span / 8.dp.toPx()).toInt().coerceIn(1, 80)
        val rule = Color(0xFF758174)
        drawLine(rule, Offset(start, size.height), Offset(start + span, size.height))
        for (tick in 0..intervals) {
            val x = start + span * tick / intervals
            val h = if (tick % 5 == 0) 7.dp else 3.dp
            drawLine(rule, Offset(x, size.height - h.toPx()), Offset(x, size.height))
        }
        if (count > 0 && index in 0 until count) {
            val fraction = index.toFloat() / (count - 1).coerceAtLeast(1)
            val x = start + span * if (layoutDirection == LayoutDirection.Ltr) fraction else (1f - fraction)
            drawLine(HiFiAmber, Offset(x, 0f), Offset(x, size.height), 2.dp.toPx())
        }
    }
}

/** Keep the track's minimum space, but let localized episode counts measure at their full width. */
@Composable
fun HiFiWatchStatus(status: CardWatchStatus, isTv: Boolean = false) {
    val slot = 26.dp
    Box(Modifier.sizeIn(minWidth = slot, minHeight = slot), contentAlignment = Alignment.CenterEnd) {
        val metrics = WatchStatusMetrics(slot, slot, CardOverlayVariant.Poster, isTv, LocalConfiguration.current.fontScale)
        WatchStatusContent(status, metrics)
    }
}

@Composable
fun HiFiTrackLine(
    title: String,
    secondary: String?,
    ordinal: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    leading: (@Composable () -> Unit)? = null,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(
        modifier.fillMaxWidth()
            .background(if (selected) Color(0xFF323C35) else Color(0xFF222725))
            .padding(horizontal = 12.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(Modifier.size(5.dp).background(if (selected) HiFiAmber else Metal, CircleShape))
        BasicText(ordinal, style = TextStyle(color = Muted, fontFamily = FontFamily.Monospace, fontSize = 13.sp))
        leading?.invoke()
        Column(Modifier.weight(1f)) {
            BasicText(title, style = TextStyle(color = HiFiIvory, fontSize = 17.sp, lineHeight = 21.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium),
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!secondary.isNullOrBlank()) BasicText(secondary, style = TextStyle(color = Muted, fontSize = 13.sp,
                lineHeight = 17.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        trailing?.invoke()
    }
}

/** The lamp changes paint only. D-pad target positions stay fixed. */
fun Modifier.hiFiPilot(lit: Boolean): Modifier = drawBehind {
    val x = if (layoutDirection == LayoutDirection.Ltr) 3.dp.toPx() else size.width - 3.dp.toPx()
    drawCircle(if (lit) HiFiAmber else Metal, radius = 2.5.dp.toPx(), center = Offset(x, 9.dp.toPx()))
}.padding(start = 11.dp)
