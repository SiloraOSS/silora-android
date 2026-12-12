package org.siloserver.silo.common.ui.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.siloserver.silo.common.settings.UiStyle

val VideoClubPaper = Color(0xFFF5E6CD)
val VideoClubInk = Color(0xFF18283B)
private val Tomato = Color(0xFFC4715D)
private val RackEdge = Color(0xFF63778A)
private val RackFace = Color(0xFF30455B)
private val Jacket = Color(0xFF182C42)

val isVideoClub: Boolean
    @Composable get() = LocalUiStyle.current == UiStyle.VideoClub

private fun Modifier.clubStripe(width: Int, inset: Int = 0) = drawBehind {
    val stripe = width.dp.toPx()
    val x = if (layoutDirection == LayoutDirection.Ltr) inset.dp.toPx() else size.width - inset.dp.toPx() - stripe
    drawRect(Tomato, Offset(x, 0f), Size(stripe, size.height))
}

fun Modifier.videoClubSectionTab(): Modifier = this
    .background(RackFace, RoundedCornerShape(2.dp))
    .border(1.dp, RackEdge, RoundedCornerShape(2.dp))
    .clubStripe(4)
    .padding(start = 12.dp, end = 9.dp, top = 2.dp, bottom = 2.dp)

/** Each bay extends into the gutter so adjacent cases share the same shelf. */
@Composable
fun VideoClubShelfLip() {
    Spacer(Modifier.fillMaxWidth().height(5.dp).drawBehind {
        val overhang = 10.dp.toPx()
        val width = size.width + 2 * overhang
        drawRect(RackFace, Offset(-overhang, 0f), Size(width, size.height))
        drawRect(RackEdge, Offset(-overhang, 0f), Size(width, 1.dp.toPx()))
        drawRect(VideoClubInk, Offset(-overhang, size.height - 1.dp.toPx()), Size(width, 1.dp.toPx()))
    })
}

/** Paper and empty holders take identical space as remote focus moves. */
fun Modifier.videoClubLabel(selected: Boolean): Modifier = this
    .fillMaxWidth()
    .then(if (selected) Modifier.background(VideoClubPaper, RoundedCornerShape(2.dp)).clubStripe(3) else Modifier)
    .padding(start = 8.dp, end = 5.dp, top = 3.dp, bottom = 3.dp)

fun Modifier.videoClubJacket(): Modifier = this
    .background(Jacket, RoundedCornerShape(5.dp))
    .border(1.dp, RackEdge, RoundedCornerShape(5.dp))
    .clubStripe(3, inset = 5)
    .padding(start = 17.dp, end = 12.dp, top = 10.dp, bottom = 12.dp)
