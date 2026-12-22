package org.siloserver.silo.common.ui.theme

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.Image
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import org.siloserver.silo.common.R
import org.siloserver.silo.common.settings.UiStyle

val LocalUiStyle = compositionLocalOf { UiStyle.Default }

data class UiStylePalette(
    val background: Color,
    val chrome: Color,
    val surface: Color,
    val raised: Color,
    val border: Color,
    val text: Color,
    val mutedText: Color,
    val accent: Color,
    val onAccent: Color,
    val focusedSurface: Color,
    val focusOutline: Color,
    val link: Color,
    val focusContentOverride: Color? = null,
    val backdropHighlight: Color = focusOutline,
    val accentOutline: Color? = null,
    val hasFocusGlow: Boolean = true,
    val hasWatchProgressGlow: Boolean = false,
    val watchProgressFill: Color? = null,
) {
    val onFocusedSurface: Color get() = focusContentOverride ?: text
}

// Slate blue for large highlights, with a lighter accent for small indicators.
private val SiloraBluePalette = UiStylePalette(
    background = Color(0xFF0B1021),
    chrome = Color(0xFF111B2E),
    surface = Color(0xFF17263C),
    raised = Color(0xFF223754),
    border = Color(0xFF384C68),
    text = Color(0xFFF1F4FA),
    mutedText = Color(0xFFBAC9DA),
    accent = Color(0xFF94ADC9),
    onAccent = Color(0xFF0B1536),
    focusedSurface = Color(0xFF344D70),
    focusOutline = Color(0xFFA0C3E8),
    link = Color(0xFFAAC0D9),
)

// A dark green variation of the SigmaStreams palette for phone and TV.
private val SigmaPalette = UiStylePalette(
    background = Color(0xFF101615),
    chrome = Color(0xFF151F1C),
    surface = Color(0xFF1B2A24),
    raised = Color(0xFF293D32),
    border = Color(0xFF43594D),
    text = Color(0xFFEDF3EE),
    mutedText = Color(0xFFB6C9BD),
    accent = Color(0xFF95AF9E),
    onAccent = Color(0xFF111E17),
    focusedSurface = Color(0xFF355044),
    focusOutline = Color(0xFFA6C9AE),
    link = Color(0xFF7BBCE5),
    hasWatchProgressGlow = true,
    watchProgressFill = Color(0xFF86AD73),
)

// The Silora mark's indigo facets shade the plum surfaces. Its light facet
// (#B59AF4) is the focus outline and thumbnail progress color.
private val SiloraPurplePalette = UiStylePalette(
    background = Color(0xFF140E20),
    chrome = Color(0xFF1C142A),
    surface = Color(0xFF251B36),
    raised = Color(0xFF322348),
    border = Color(0xFF53426E),
    text = Color(0xFFF4EFFA),
    mutedText = Color(0xFFCDBEDE),
    accent = Color(0xFFAE98D6),
    onAccent = Color(0xFF1B112D),
    focusedSurface = Color(0xFF4C386B),
    focusOutline = Color(0xFFB59AF4),
    link = Color(0xFFC6B0F6),
)

private val BatmanComicPalette = UiStylePalette(
    background = Color(0xFF101823),
    chrome = Color(0xFF152131),
    surface = Color(0xFF1B293C),
    raised = Color(0xFF253750),
    border = Color(0xFF40546E),
    text = Color(0xFFF5F2EB),
    mutedText = Color(0xFFC2CAD5),
    accent = Color(0xFFDAB06A),
    onAccent = Color(0xFF211A0E),
    focusedSurface = Color(0xFF344A66),
    focusOutline = Color(0xFFE9BC60),
    link = Color(0xFFF1CF8C),
)

private val BatmanDarkKnightPalette = UiStylePalette(
    background = Color(0xFF0D1012),
    chrome = Color(0xFF14191D),
    surface = Color(0xFF1D2429),
    raised = Color(0xFF283138),
    border = Color(0xFF4B5961),
    text = Color(0xFFF1F3F3),
    mutedText = Color(0xFFBFC9CE),
    accent = Color(0xFFA8BAC2),
    onAccent = Color(0xFF10181C),
    focusedSurface = Color(0xFF3D4850),
    focusOutline = Color(0xFFBDCDD4),
    link = Color(0xFFC6D4DA),
)

private val JokerPalette = UiStylePalette(
    background = Color(0xFF120F17),
    chrome = Color(0xFF1B1721),
    surface = Color(0xFF242132),
    raised = Color(0xFF32283D),
    border = Color(0xFF5B4A62),
    text = Color(0xFFF1EEE6),
    mutedText = Color(0xFFCBC1CD),
    accent = Color(0xFFAFCC83),
    onAccent = Color(0xFF202615),
    focusedSurface = Color(0xFF562B40),
    focusOutline = Color(0xFFBCDC90),
    link = Color(0xFFF4999D),
    accentOutline = Color(0xFF8E3949),
)

// Warm charcoal and coral highlights echo the Silora Red prism.
private val SiloraRedPalette = UiStylePalette(
    background = Color(0xFF15100F),
    chrome = Color(0xFF201513),
    surface = Color(0xFF2C1B18),
    raised = Color(0xFF3D231E),
    border = Color(0xFF663831),
    text = Color(0xFFFFF6ED),
    mutedText = Color(0xFFD9C6BC),
    accent = Color(0xFFE45B43),
    onAccent = Color(0xFF250D0B),
    focusedSurface = Color(0xFF8F251C),
    focusOutline = Color(0xFFFF6D4F),
    link = Color(0xFFFF9A83),
)

private val PikachuYellow = Color(0xFFF2CA4D)
private val PokeBallRed = Color(0xFFC63A2B)
private val PokemonControlText = Color(0xFF21180A)

private val PokemonPalette = UiStylePalette(
    background = Color(0xFF16140F),
    chrome = Color(0xFF211B10),
    surface = Color(0xFF2C2415),
    raised = Color(0xFF58451B),
    border = Color(0xFF665127),
    text = Color(0xFFFFF7E5),
    mutedText = Color(0xFFD9CCAA),
    accent = PikachuYellow,
    onAccent = PokemonControlText,
    focusedSurface = PikachuYellow,
    focusOutline = PokeBallRed,
    link = Color(0xFFF7D872),
    focusContentOverride = PokemonControlText,
    backdropHighlight = PikachuYellow,
    accentOutline = PokeBallRed,
    watchProgressFill = PikachuYellow,
)

private val SeahawksPalette = UiStylePalette(
    background = Color(0xFF071727),
    chrome = Color(0xFF002244),
    surface = Color(0xFF132C43),
    raised = Color(0xFF203D56),
    border = Color(0xFF496176),
    text = Color(0xFFF1F4F5),
    mutedText = Color(0xFFC0CAD0),
    accent = Color(0xFF69BE28),
    onAccent = Color(0xFF10200A),
    focusedSurface = Color(0xFF274C6D),
    focusOutline = Color(0xFFA5ACAF),
    link = Color(0xFFACD88E),
    watchProgressFill = Color(0xFF88B66A),
)

private val AmberHoney = Color(0xFFFFCE85)
private val SiloraAmberPalette = UiStylePalette(
    background = Color(0xFF1B120F),
    chrome = Color(0xFF281A13),
    surface = Color(0xFF382317),
    raised = Color(0xFF493020),
    border = Color(0xFF845E3B),
    text = Color(0xFFFFF4E1),
    mutedText = Color(0xFFF2DEC5),
    accent = Color(0xFFE9AC63),
    onAccent = Color(0xFF29190C),
    focusedSurface = Color(0xFF4C2B15),
    focusOutline = AmberHoney,
    link = Color(0xFFFFD898),
    accentOutline = AmberHoney,
    watchProgressFill = Color(0xFFD8A166),
)

private val HiFiPalette = UiStylePalette(
    background = Color(0xFF161818),
    chrome = Color(0xFF202221),
    surface = Color(0xFF262928),
    raised = Color(0xFF343735),
    border = Color(0xFF555A56),
    text = HiFiIvory,
    mutedText = Color(0xFFB7BAB2),
    accent = Color(0xFFCEC8B8),
    onAccent = Color(0xFF222421),
    focusedSurface = Color(0xFF414541),
    focusOutline = HiFiIvory,
    link = Color(0xFFDAC8AA),
    backdropHighlight = Color(0xFF53554C),
    hasFocusGlow = false,
    watchProgressFill = Color(0xFFB49B76),
)

private val VideoClubPalette = UiStylePalette(
    background = Color(0xFF0D1928),
    chrome = Color(0xFF122235),
    surface = Color(0xFF192D44),
    raised = Color(0xFF263C53),
    border = Color(0xFF4E6277),
    text = VideoClubPaper,
    mutedText = Color(0xFFCAD0D1),
    accent = Color(0xFFE39B82),
    onAccent = VideoClubInk,
    focusedSurface = Color(0xFF344B62),
    focusOutline = VideoClubPaper,
    link = Color(0xFFF0B29B),
    backdropHighlight = Color(0xFF40566E),
    hasFocusGlow = false,
    watchProgressFill = Color(0xFFD78D74),
)

private val CinemaIvory = Color(0xFFFFE8BC)
private val MidnightCinemaPalette = UiStylePalette(
    background = Color(0xFF0A0908),
    chrome = Color(0xFF191613),
    surface = Color(0xFF201C18),
    raised = Color(0xFF302A24),
    border = Color(0xFF554B3F),
    text = Color(0xFFF6F1E9),
    mutedText = Color(0xFFCCC1B3),
    accent = Color(0xFFE8D5AE),
    onAccent = Color(0xFF211B14),
    focusedSurface = Color(0xFF463C31),
    focusOutline = CinemaIvory,
    link = Color(0xFFE2CCA8),
    accentOutline = CinemaIvory,
)

private val AuroraMint = Color(0xFFACF5D6)
private val AuroraPalette = UiStylePalette(
    background = Color(0xFF091517),
    chrome = Color(0xFF102126),
    surface = Color(0xFF14282C),
    raised = Color(0xFF1B3539),
    border = Color(0xFF3F655F),
    text = Color(0xFFF0F8F5),
    mutedText = Color(0xFFB8D2CB),
    accent = Color(0xFF8DDEC4),
    onAccent = Color(0xFF102824),
    focusedSurface = Color(0xFF24534F),
    focusOutline = AuroraMint,
    link = Color(0xFF9DE8D4),
    accentOutline = AuroraMint,
)

private val BlueprintIce = Color(0xFFBDDFFF)
private val BlueprintPalette = UiStylePalette(
    background = Color(0xFF111B27),
    chrome = Color(0xFF162333),
    surface = Color(0xFF1C2B3C),
    raised = Color(0xFF25364A),
    border = Color(0xFF476179),
    text = Color(0xFFF1F6FC),
    mutedText = Color(0xFFB8CCDF),
    accent = Color(0xFFA6C9E8),
    onAccent = Color(0xFF142434),
    focusedSurface = Color(0xFF314D68),
    focusOutline = BlueprintIce,
    link = Color(0xFFC4DFFF),
    accentOutline = BlueprintIce,
    hasFocusGlow = false,
)

private val SpotlightPalette = UiStylePalette(
    background = Color(0xFF091722),
    chrome = Color(0xFF10232E),
    surface = Color(0xFF142C38),
    raised = Color(0xFF1C3947),
    border = Color(0xFF3A5967),
    text = Color(0xFFF2F8FA),
    mutedText = Color(0xFFB9CDD6),
    accent = Color(0xFF7CE1EC),
    onAccent = Color(0xFF0A1E27),
    focusedSurface = Color(0xFF214A5B),
    focusOutline = Color(0xFF89ECFA),
    link = Color(0xFF9AEAF5),
    accentOutline = Color(0xFF89ECFA),
)

val UiStyle.usesSiloArtwork: Boolean
    get() = this == UiStyle.Silo

@get:DrawableRes
private val UiStyle.themedSiloraWordmark: Int?
    get() = when (this) {
        UiStyle.SiloraBlue -> R.drawable.ui_style_silora_blue_wordmark
        UiStyle.SiloraPurple -> R.drawable.ui_style_silora_purple_wordmark
        UiStyle.BatmanComic -> R.drawable.ui_style_batman_comic_wordmark
        UiStyle.BatmanDarkKnight -> R.drawable.ui_style_batman_dark_knight_wordmark
        UiStyle.Joker -> R.drawable.ui_style_joker_wordmark
        UiStyle.SiloraRed -> R.drawable.ui_style_silora_red_wordmark
        UiStyle.Pokemon -> R.drawable.ui_style_pokemon_wordmark
        UiStyle.Seahawks -> R.drawable.ui_style_seahawks_wordmark
        UiStyle.SiloraAmber -> R.drawable.ui_style_silora_amber_wordmark
        UiStyle.VideoClub -> R.drawable.ui_style_video_club_wordmark
        UiStyle.HiFi -> R.drawable.ui_style_hi_fi_wordmark
        UiStyle.MidnightCinema -> R.drawable.ui_style_midnight_cinema_wordmark
        UiStyle.Aurora -> R.drawable.ui_style_aurora_wordmark
        UiStyle.Blueprint -> R.drawable.ui_style_blueprint_wordmark
        else -> null
    }

@get:DrawableRes
val UiStyle.profileButtonArtwork: Int?
    get() = when (this) {
        UiStyle.BatmanComic -> R.drawable.ui_style_batman_emblem
        UiStyle.Pokemon -> R.drawable.ui_style_poke_ball
        else -> null
    }

val UiStyle.palette: UiStylePalette?
    get() = when (this) {
        UiStyle.Default, UiStyle.Silo -> null
        UiStyle.SiloraBlue -> SiloraBluePalette
        UiStyle.Sigma -> SigmaPalette
        UiStyle.SiloraPurple -> SiloraPurplePalette
        UiStyle.BatmanComic -> BatmanComicPalette
        UiStyle.BatmanDarkKnight -> BatmanDarkKnightPalette
        UiStyle.Joker -> JokerPalette
        UiStyle.SiloraRed -> SiloraRedPalette
        UiStyle.Pokemon -> PokemonPalette
        UiStyle.Seahawks -> SeahawksPalette
        UiStyle.SiloraAmber -> SiloraAmberPalette
        UiStyle.VideoClub -> VideoClubPalette
        UiStyle.HiFi -> HiFiPalette
        UiStyle.MidnightCinema -> MidnightCinemaPalette
        UiStyle.Aurora -> AuroraPalette
        UiStyle.Blueprint -> BlueprintPalette
        UiStyle.Spotlight -> SpotlightPalette
    }

@get:StringRes
val UiStyle.labelRes: Int
    get() = when (this) {
        UiStyle.Default -> R.string.silora_ui_style_default
        UiStyle.Silo -> R.string.silora_ui_style_silo
        UiStyle.SiloraBlue -> R.string.silora_ui_style_silora_blue
        UiStyle.Sigma -> R.string.silora_ui_style_sigma
        UiStyle.SiloraPurple -> R.string.silora_ui_style_silora_purple
        UiStyle.BatmanComic -> R.string.silora_ui_style_batman_comic
        UiStyle.BatmanDarkKnight -> R.string.silora_ui_style_batman_dark_knight
        UiStyle.Joker -> R.string.silora_ui_style_joker
        UiStyle.SiloraRed -> R.string.silora_ui_style_silora_red
        UiStyle.Pokemon -> R.string.silora_ui_style_pokemon
        UiStyle.Seahawks -> R.string.silora_ui_style_seahawks
        UiStyle.SiloraAmber -> R.string.silora_ui_style_silora_amber
        UiStyle.VideoClub -> R.string.silora_ui_style_video_club
        UiStyle.HiFi -> R.string.silora_ui_style_hi_fi
        UiStyle.MidnightCinema -> R.string.silora_ui_style_midnight_cinema
        UiStyle.Aurora -> R.string.silora_ui_style_aurora
        UiStyle.Blueprint -> R.string.silora_ui_style_blueprint
        UiStyle.Spotlight -> R.string.silora_ui_style_spotlight
    }

@Composable
fun UiStyleArtwork(
    style: UiStyle,
    modifier: Modifier = Modifier,
) {
    val (artwork, description) = when (style) {
        UiStyle.Silo -> R.drawable.ui_style_silo_reference to R.string.silora_ui_style_silo_artwork
        UiStyle.Sigma -> R.drawable.ui_style_sigma_wordmark to R.string.silora_ui_style_sigma_brand
        UiStyle.BatmanComic -> R.drawable.ui_style_batman_emblem to R.string.silora_ui_style_batman_emblem
        UiStyle.Pokemon -> R.drawable.ui_style_poke_ball to R.string.silora_ui_style_poke_ball
        else -> (style.themedSiloraWordmark ?: return) to R.string.silora_app_name
    }
    Image(painterResource(artwork), stringResource(description), modifier, contentScale = ContentScale.Fit)
}

@Composable
fun UiWordmark(
    @DrawableRes siloraWordmark: Int,
    modifier: Modifier = Modifier,
    useHeaderArtwork: Boolean = false,
) {
    val style = LocalUiStyle.current
    if (style == UiStyle.Sigma || (useHeaderArtwork && style.usesSiloArtwork)) {
        UiStyleArtwork(style, modifier)
        return
    }
    val artwork = if (useHeaderArtwork || style == UiStyle.SiloraRed) style.themedSiloraWordmark else null
    Image(
        painter = painterResource(artwork ?: siloraWordmark),
        contentDescription = stringResource(R.string.silora_app_name),
        modifier = modifier,
        contentScale = ContentScale.Fit,
    )
}
