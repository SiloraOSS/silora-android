package org.siloserver.silo.common.ui.theme

import android.graphics.Bitmap
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asImageBitmap
import org.siloserver.silo.common.settings.UiStyle

/** Static white noise with variable alpha, repeated at native pixel size. */
internal val GrainBrush by lazy {
    val side = 96
    val pixels = IntArray(side * side)
    var state = 0x9E3779B9.toInt()
    for (i in pixels.indices) {
        state = state * 1_664_525 + 1_013_904_223
        val alpha = (state ushr 24) and 0xFF
        pixels[i] = (alpha shl 24) or 0x00FFFFFF
    }
    val tile = Bitmap.createBitmap(pixels, side, side, Bitmap.Config.ARGB_8888).asImageBitmap()
    ShaderBrush(ImageShader(tile, TileMode.Repeated, TileMode.Repeated))
}

/** Apply after the panel fill, inside its clip and below its labels and icons. */
@Composable
fun Modifier.settingsPanelGrain(visible: Boolean = true): Modifier {
    if (!visible) return this
    if (LocalUiStyle.current == UiStyle.SiloraAmber) return amberGlassControl()
    if (LocalUiStyle.current != UiStyle.MidnightCinema) return this
    return drawBehind { drawRect(GrainBrush, alpha = 0.075f) }
}
