package org.siloserver.silo.common.ui.settings

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import kotlin.math.abs
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.ui.marquee.MarqueeColors
import org.siloserver.silo.common.ui.theme.LocalUiStyle
import org.siloserver.silo.common.ui.theme.palette
import org.siloserver.silo.common.ui.theme.uiStyleSettingsBackdrop
import org.siloserver.silo.model.profile.Profile

/**
 * Shared visual tokens for the Theatre Glass & Inline Controls settings
 * redesign across Android Phone, Tablet, and Android TV. The values below
 * describe the Silo defaults. Colored presets supply their own palette.
 */
object TheatreGlassColors {
    /** Deep cinema canvas (`#060608`). */
    val Canvas = Color(0xFF060608)

    /** Single-layer dark translucent glass group surface (`rgba(255,255,255,0.045)`). */
    val Glass: Color
        @Composable get() = LocalUiStyle.current.palette?.surface ?: Color.White.copy(alpha = 0.045f)

    /** Subtle glass hover/pressed tint. */
    val GlassPressed = Color.White.copy(alpha = 0.075f)

    /** Crisp glass border (`rgba(255,255,255,0.068)`). */
    val GlassBorder: Color
        @Composable get() = LocalUiStyle.current.palette?.border ?: Color.White.copy(alpha = 0.068f)

    /** 1dp top specular hairline (`rgba(255,255,255,0.09)`). */
    val TopSpecular = Color.White.copy(alpha = 0.09f)

    /** Internal row divider inside a glass group (`rgba(255,255,255,0.06)`). */
    val Divider = Color.White.copy(alpha = 0.06f)

    /** Primary settings text (`#F4F4F7`). */
    val PrimaryText: Color
        @Composable get() = LocalUiStyle.current.palette?.text ?: Color(0xFFF4F4F7)

    /** Secondary settings text (`rgba(244,244,247,0.76)`). */
    val SecondaryText: Color
        @Composable get() = LocalUiStyle.current.palette?.mutedText ?: Color(0xFFF4F4F7).copy(alpha = 0.76f)

    /** Muted/tertiary text (`rgba(244,244,247,0.68)`). */
    val TertiaryText: Color
        @Composable get() = LocalUiStyle.current.palette?.mutedText ?: Color(0xFFF4F4F7).copy(alpha = 0.68f)

    /** Unified green switch track when ON (`#30D158`) — Phone, Tablet, and TV. */
    val SwitchOn: Color
        @Composable get() = LocalUiStyle.current.palette?.accent ?: Color(0xFF30D158)

    /** Neutral dark switch track when OFF on dark glass. */
    val SwitchOff = Color.White.copy(alpha = 0.16f)

    /** Neutral dark switch track when OFF on a focused white TV platter. */
    val SwitchOffOnFocusedPlatter = Color(0xFF060608).copy(alpha = 0.24f)

    /** Destructive / danger action color (`#FF453A`). */
    val Danger = Color(0xFFFF453A)

    /** Warning / caution banner accent. */
    val Warning = Color(0xFFFF9F0A)

    /** Inline segmented pill container track. */
    val PillTrack = Color.White.copy(alpha = 0.06f)

    /** Inline segmented pill selected fill on dark glass. */
    val PillSelected: Color
        @Composable get() = LocalUiStyle.current.palette?.focusedSurface ?: Color.White.copy(alpha = 0.18f)

    val PillSelectedText: Color
        @Composable get() = LocalUiStyle.current.palette?.onFocusedSurface ?: PrimaryText

    /** Subtle `Custom` device-override badge background. */
    val CustomBadgeBackground = Color.White.copy(alpha = 0.11f)

    /** Android TV single-layer resting row glass fill. */
    val TvRowResting = Color.White.copy(alpha = 0.036f)

    /** Android TV focused row platter (`#F4F4F7`). */
    val TvRowFocused = Color(0xFFF4F4F7)

    /** Text color on the focused Android TV platter. */
    val TvRowFocusedContent = Color(0xFF060608)

    /** Selected left-rail category surface (Tablet & TV). */
    val RailSelected: Color
        @Composable get() = LocalUiStyle.current.palette?.raised ?: Color.White.copy(alpha = 0.10f)
}

private val PROFILE_AMBIENT_PALETTE = listOf(
    Color(0xFFD66834), // Warm Amber Cinema
    Color(0xFF3B82F6), // Sapphire Blue
    Color(0xFF10B981), // Emerald
    Color(0xFF8B5CF6), // Indigo Violet
    Color(0xFFEC4899), // Cinema Rose
    Color(0xFF06B6D4), // Cyan Teal
    Color(0xFFF59E0B), // Golden Ochre
)

/**
 * Deterministic subtle ambient accent derived from the active profile's avatar
 * or name for the account badge.
 */
fun profileAmbientAccentColor(profile: Profile?): Color {
    val seed = profile?.avatar?.takeIf { it.isNotBlank() }
        ?: profile?.name?.takeIf { it.isNotBlank() }
        ?: profile?.id?.takeIf { it.isNotBlank() }
    return profileAmbientAccentColor(seed)
}

/** Deterministic subtle ambient accent from an arbitrary profile seed (avatar/name/id). */
fun profileAmbientAccentColor(seed: String?): Color {
    val clean = seed?.takeIf { it.isNotBlank() } ?: return PROFILE_AMBIENT_PALETTE.first()
    val index = abs(clean.hashCode() % PROFILE_AMBIENT_PALETTE.size)
    return PROFILE_AMBIENT_PALETTE[index]
}

/** Keep Silo's blue glow in the stock style and use the selected Silora backdrop elsewhere. */
@Composable
fun Modifier.theatreGlassCanvas(): Modifier {
    val palette = LocalUiStyle.current.palette ?: return siloGlassCanvas()
    return background(palette.background).uiStyleSettingsBackdrop()
}

private fun Modifier.siloGlassCanvas(): Modifier = drawBehind {
    val accentColor = MarqueeColors.BrandBlue
    val washAlpha = 0.18f
    drawRect(color = TheatreGlassColors.Canvas)
    val radius = (size.maxDimension * 0.72f).coerceAtLeast(1f)
    drawRect(
        brush = Brush.radialGradient(
            colorStops = arrayOf(
                0.0f to accentColor.copy(alpha = washAlpha),
                0.42f to accentColor.copy(alpha = washAlpha * 0.35f),
                1.0f to Color.Transparent,
            ),
            center = Offset(size.width * 0.5f, -size.height * 0.08f),
            radius = radius,
        ),
    )
}

/** Shared legal, source, and Acknowledgements credit entries for Phone, Tablet, and TV. */
object SettingsAcknowledgements {
    const val PRIVACY_POLICY_URL = "https://siloserver.org/privacy"
    const val SOURCE_CODE_URL = "https://github.com/Silo-Server/silo-android"

    data class ServiceCredit(
        val name: String,
        @StringRes val descriptionRes: Int,
        val extraNotice: String? = null,
    )

    val serviceCredits: List<ServiceCredit> = listOf(
        ServiceCredit(
            name = "TMDB",
            descriptionRes = CommonR.string.settings_about_creditTmdb,
            extraNotice = "This product uses the TMDB API but is not endorsed or certified by TMDB.",
        ),
        ServiceCredit(
            name = "IMDb",
            descriptionRes = CommonR.string.settings_about_creditImdb,
        ),
        ServiceCredit(
            name = "Rotten Tomatoes",
            descriptionRes = CommonR.string.settings_about_creditRottenTomatoes,
        ),
        ServiceCredit(
            name = "Common Sense Media & MDBList",
            descriptionRes = CommonR.string.settings_about_creditAdvisoryAges,
        ),
        ServiceCredit(
            name = "OpenSubtitles, SubDL & Subsource",
            descriptionRes = CommonR.string.settings_about_creditSubtitleSearch,
        ),
        ServiceCredit(
            name = "YouTube",
            descriptionRes = CommonR.string.settings_about_creditYouTube,
        ),
        ServiceCredit(
            name = "DiceBear",
            descriptionRes = CommonR.string.settings_about_creditDiceBear,
        ),
    )
}
