package org.siloserver.silo.tv.ui.screens.livetv

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import org.siloserver.silo.tv.data.preferences.PlayerOsdStyle
import org.siloserver.silo.tv.ui.screens.player.TvPlayerChrome

internal enum class LivePlayerPanel { Hidden, Banner, Tools }

internal val LocalPlayerOsdStyle = staticCompositionLocalOf { PlayerOsdStyle.Refined }

private val visibilityFade = spring<Float>(stiffness = Spring.StiffnessMediumLow)
private const val PanelSwapMillis = 220

// Classic has separate gradients for the banner and tools. Move the stops
// between those two profiles without fading the whole backdrop in between.
private fun classicGradient(scrim: Color, bannerFadeEnd: Float, tools: Float): Brush {
    if (tools == 1f) return Brush.verticalGradient(
        0f to Color.Transparent, .3f to scrim.copy(alpha = .70f), 1f to scrim.copy(alpha = .94f),
    )
    return Brush.verticalGradient(
        0f to Color.Transparent,
        lerp(bannerFadeEnd, .3f, tools) to scrim.copy(alpha = .70f),
        lerp(.5f, 1f, tools) to scrim.copy(alpha = lerp(.84f, .94f, tools)),
        1f to scrim.copy(alpha = lerp(.95f, .94f, tools)),
    )
}

@Composable
internal fun rememberLivePlayerPanels(state: LiveBannerState, enabled: Boolean = true): Transition<LivePlayerPanel> {
    val visibility = remember(state) { MutableTransitionState(LivePlayerPanel.Hidden) }
    val panel = state.panel
    visibility.targetState = when {
        !enabled || panel == LiveBanner.Hidden || panel == LiveBanner.ShortcutStatistics -> LivePlayerPanel.Hidden
        // Keep the tools' focus requesters mounted for statistics opened from that row.
        panel.showingTools -> LivePlayerPanel.Tools
        else -> LivePlayerPanel.Banner
    }
    return rememberTransition(visibility, label = "Live TV panels")
}

@Composable
internal fun BoxScope.LivePlayerPanels(
    panels: Transition<LivePlayerPanel>,
    style: PlayerOsdStyle,
    banner: @Composable () -> Unit,
    tools: @Composable () -> Unit,
) {
    // Only opening or dismissing the entire OSD fades the background. Swapping
    // panels moves its top edge while keeping the bottom of the picture dim.
    val opacity = panels.animateFloat(transitionSpec = { visibilityFade }, label = "Live TV backdrop") {
        if (it == LivePlayerPanel.Hidden) 0f else 1f
    }
    val classic = style == PlayerOsdStyle.Classic
    val toolsProgress = if (classic) panels.animateFloat(
        transitionSpec = { tween(PanelSwapMillis) }, label = "Classic tools gradient",
    ) { if (it == LivePlayerPanel.Tools) 1f else 0f } else null
    // A direct shortcut or dismissal uses the visible panel's own gradient.
    fun toolsFraction(): Float = when {
        panels.currentState == LivePlayerPanel.Hidden -> if (panels.targetState == LivePlayerPanel.Tools) 1f else 0f
        panels.targetState == LivePlayerPanel.Hidden -> if (panels.currentState == LivePlayerPanel.Tools) 1f else 0f
        else -> toolsProgress?.value ?: 0f
    }
    val scrim = TvPlayerChrome.VideoScrim
    panels.AnimatedContent(
        contentAlignment = Alignment.BottomCenter,
        modifier = Modifier.align(Alignment.BottomCenter).drawWithCache {
            val header = (108.dp.toPx() / size.height).coerceAtMost(.65f)
            val body = 1f - header
            val gradient = if (classic) {
                classicGradient(scrim, (25.dp.toPx() / size.height).coerceAtMost(.5f), toolsFraction())
            } else Brush.verticalGradient(
                0f to Color.Transparent,
                header * .4f to scrim.copy(alpha = .15f),
                header to scrim.copy(alpha = .60f),
                header + body * .28f to scrim.copy(alpha = .80f),
                header + body * .82f to scrim.copy(alpha = .93f),
                1f to scrim.copy(alpha = .965f),
            )
            onDrawBehind { drawRect(gradient, alpha = opacity.value) }
        }.layout { measurable, constraints ->
            // Give the fade room above the title without squeezing long listings or track pickers.
            val content = measurable.measure(constraints)
            val space = if (classic) lerp(36f, 60f, toolsFraction()).dp else 100.dp
            val lead = if (content.height == 0) 0 else minOf(space.roundToPx(), constraints.maxHeight - content.height)
            layout(content.width, content.height + lead) { content.place(0, lead) }
        },
        transitionSpec = {
            if (initialState == LivePlayerPanel.Hidden || targetState == LivePlayerPanel.Hidden) {
                (fadeIn(visibilityFade) togetherWith fadeOut(visibilityFade)).using(null)
            } else {
                val entering = fadeIn(tween(160, delayMillis = 60))
                val leaving = fadeOut(tween(160))
                val swap = if (targetState == LivePlayerPanel.Tools) {
                    (entering + slideInVertically(tween(PanelSwapMillis)) { it / 4 }) togetherWith leaving
                } else {
                    entering togetherWith (leaving + slideOutVertically(tween(PanelSwapMillis)) { it / 4 })
                }
                swap.using(SizeTransform(clip = false) { _, _ -> tween(PanelSwapMillis) })
            }
        },
    ) { panel ->
        when (panel) {
            LivePlayerPanel.Banner -> CompositionLocalProvider(LocalPlayerOsdStyle provides style, content = banner)
            LivePlayerPanel.Tools -> tools()
            LivePlayerPanel.Hidden -> Unit
        }
    }
}
