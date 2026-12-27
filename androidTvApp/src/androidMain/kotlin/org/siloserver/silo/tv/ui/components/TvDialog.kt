package org.siloserver.silo.tv.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import org.siloserver.silo.tv.ui.focus.TvNavigationDialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.LocalContentColor
import androidx.tv.material3.Text
import org.siloserver.silo.common.ui.theme.LocalUiStyle
import org.siloserver.silo.common.ui.theme.palette
import org.siloserver.silo.common.ui.theme.UiStylePalette
import org.siloserver.silo.tv.ui.focus.TvContentInitialFocusMaxAttempts
import org.siloserver.silo.tv.ui.focus.requestFocusUntilObserved
import org.siloserver.silo.tv.ui.focus.tvModalFocusBoundary
import org.siloserver.silo.tv.ui.screens.player.TvPlayerChrome
import org.siloserver.silo.tv.ui.screens.player.TvPlayerType

/** How a dialog button reads: the safe way out, the recommended action, or a destructive one. */
enum class TvDialogActionStyle { Default, Primary, Destructive }

data class TvDialogAction(
    val label: String,
    val onClick: () -> Unit,
    val style: TvDialogActionStyle = TvDialogActionStyle.Default,
)

/** The one TV dialog surface: an opaque card with a hairline over a deep scrim. */
internal object TvDialogDefaults {
    val Scrim = Color.Black.copy(alpha = 0.78f)
    val Shape: Shape = RoundedCornerShape(22.dp)
    val Width = 470.dp
}

/** The card every TV dialog and content modal is drawn on. */
@Composable
internal fun Modifier.tvDialogSurface(
    shape: Shape = TvDialogDefaults.Shape,
    stylePalette: UiStylePalette? = null,
): Modifier = this
    .shadow(elevation = 30.dp, shape = shape, ambientColor = Color.Black, spotColor = Color.Black)
    .clip(shape)
    .background(stylePalette?.surface ?: TvPlayerChrome.Card)
    .border(1.dp, stylePalette?.border ?: TvPlayerChrome.PanelStroke, shape)

/**
 * The one TV confirmation and alert: a title, what happens, and a row of
 * buttons in the order given. Focus starts on the first [TvDialogActionStyle.Default]
 * action — the safe way out — so a stray Select never runs the destructive
 * one; pass [initialFocusIndex] to choose another, or null when the
 * dialog content places focus itself.
 *
 * Drawn in its own window. Callers already inside a Popup or an in-window
 * overlay use [TvDialogCard] directly so they keep their own window.
 */
@Composable
fun TvDialog(
    title: String,
    onDismissRequest: () -> Unit,
    actions: List<TvDialogAction>,
    modifier: Modifier = Modifier,
    message: String? = null,
    initialFocusIndex: Int? = defaultTvDialogFocusIndex(actions),
    width: Dp = TvDialogDefaults.Width,
    reserveActionSpace: Boolean = false,
    useNavigationActions: Boolean = false,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    BackHandler(onBack = onDismissRequest)
    TvNavigationDialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(TvDialogDefaults.Scrim),
            contentAlignment = Alignment.Center,
        ) {
            TvDialogCard(
                title = title,
                actions = actions,
                modifier = modifier,
                message = message,
                initialFocusIndex = initialFocusIndex,
                width = width,
                reserveActionSpace = reserveActionSpace,
                useNavigationActions = useNavigationActions,
                content = content,
            )
        }
    }
}

/** The safe way out: the first Default-style action, else the first action. */
fun defaultTvDialogFocusIndex(actions: List<TvDialogAction>): Int =
    actions.indexOfFirst { it.style == TvDialogActionStyle.Default }.coerceAtLeast(0)

/**
 * [TvDialog]'s card without a window: title, message, optional [content],
 * and the buttons, with focus contained and placed on [initialFocusIndex].
 */
@Composable
fun TvDialogCard(
    title: String,
    actions: List<TvDialogAction>,
    modifier: Modifier = Modifier,
    message: String? = null,
    initialFocusIndex: Int? = defaultTvDialogFocusIndex(actions),
    width: Dp = TvDialogDefaults.Width,
    reserveActionSpace: Boolean = false,
    useNavigationActions: Boolean = false,
    content: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val initialFocus = remember { FocusRequester() }
    var focusedIndex by remember { mutableIntStateOf(-1) }
    // A dialog window or focusable popup hands focus to its first control on
    // its own, so ask for the intended button until that button holds it.
    LaunchedEffect(initialFocusIndex) {
        if (initialFocusIndex == null) return@LaunchedEffect
        requestFocusUntilObserved(
            maxAttempts = TvContentInitialFocusMaxAttempts,
            awaitAttempt = { withFrameNanos { } },
            requestFocus = initialFocus::requestFocus,
            isFocused = { focusedIndex == initialFocusIndex },
        )
    }

    val palette = if (useNavigationActions) LocalUiStyle.current.palette else null
    Column(
        modifier = modifier
            .width(width)
            .tvDialogSurface(stylePalette = palette)
            .tvModalFocusBoundary()
            .padding(start = 32.dp, end = 32.dp, top = 30.dp, bottom = 28.dp),
    ) {
        Text(text = title, style = TvPlayerType.ConfirmTitle,
            maxLines = if (useNavigationActions) 2 else Int.MAX_VALUE,
            overflow = if (useNavigationActions) TextOverflow.Ellipsis
                else TextOverflow.Clip)
        if (!message.isNullOrBlank()) {
            Text(text = message, style = TvPlayerType.Body, modifier = Modifier.padding(top = 8.dp))
        }
        if (content != null) {
            // Measure the actions first for scrollable content. A short body still wraps.
            val body = if (reserveActionSpace) Modifier.weight(1f, fill = false) else Modifier
            Column(
                modifier = body.padding(top = 16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                content = content,
            )
        }
        if (actions.isNotEmpty()) {
            // Four guide actions, including Back to guide, should fit before focus moves.
            val compact = useNavigationActions && actions.size >= 4
            // Keep every action at its natural width. The focused button scrolls
            // into view even with longer translations or larger accessibility text.
            val overflow = if (useNavigationActions) Modifier.horizontalScroll(rememberScrollState())
                .padding(TvNavigationGlowRadius) else Modifier
            Row(
                modifier = Modifier.padding(top = 24.dp).then(overflow),
                horizontalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 12.dp),
            ) {
                actions.forEachIndexed { index, action ->
                    val focus = Modifier
                        .then(if (index == initialFocusIndex) Modifier.focusRequester(initialFocus) else Modifier)
                        .onFocusChanged { state ->
                            if (state.isFocused) focusedIndex = index
                            else if (focusedIndex == index) focusedIndex = -1
                        }
                    if (palette != null && action.style == TvDialogActionStyle.Default) {
                        TvNavigationSurface(
                            selected = false,
                            focused = focusedIndex == index,
                            onClick = action.onClick,
                            modifier = focus.height(44.dp).semantics { role = Role.Button },
                        ) {
                            Text(action.label, color = LocalContentColor.current, maxLines = 1,
                                fontSize = if (compact) TvPlayerType.Button.fontSize else TextUnit.Unspecified,
                                modifier = Modifier.align(Alignment.Center).padding(horizontal = if (compact) 14.dp else 24.dp))
                        }
                    } else {
                        TvDialogButton(action.label, action.onClick, focus, action.style, compact = compact)
                    }
                }
            }
        }
    }
}

/**
 * A dialog button. At rest it is a quiet capsule (destructive: bright red on
 * a red tint, legible on the dark card); focused, it fills Paper, or red for
 * a destructive action, so the button you are on is never in doubt.
 */
@Composable
fun TvDialogButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    style: TvDialogActionStyle = TvDialogActionStyle.Default,
    enabled: Boolean = true,
    compact: Boolean = false,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val destructive = style == TvDialogActionStyle.Destructive
    val (fill, textColor) = when {
        isFocused && destructive -> TvPlayerChrome.Stop to Color.White
        isFocused -> TvPlayerChrome.FocusFill to TvPlayerChrome.Ink
        destructive -> TvPlayerChrome.StopRest to TvPlayerChrome.StopText
        else -> Color.White.copy(alpha = 0.08f) to TvPlayerChrome.Paper
    }
    val shape = RoundedCornerShape(22.dp)
    Box(
        modifier = modifier
            .height(44.dp)
            .then(
                if (isFocused) {
                    Modifier.shadow(elevation = 12.dp, shape = shape, ambientColor = Color.Black, spotColor = Color.Black)
                } else {
                    Modifier
                },
            )
            .clip(shape)
            .background(fill)
            .clickable(
                enabled = enabled,
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .alpha(if (enabled) 1f else 0.4f)
            .padding(horizontal = if (compact) 14.dp else 26.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = label, style = TvPlayerType.Button, color = textColor, maxLines = 1)
    }
}

/** Fade cut lines at the edges and draw the thumb in the card's end padding. */
@Composable
internal fun Modifier.tvDialogScrollIndicators(state: ScrollState): Modifier {
    val chrome = TvPlayerChrome
    return drawWithCache {
        val fade = 20.dp.toPx().coerceAtMost(size.height / 3)
        val clear = chrome.Card.copy(alpha = 0f)
        val top = Brush.verticalGradient(listOf(chrome.Card, clear), endY = fade)
        val bottom = Brush.verticalGradient(listOf(clear, chrome.Card), startY = size.height - fade)
        val width = 3.dp.toPx()
        val inset = 12.dp.toPx()
        val x = if (layoutDirection == LayoutDirection.Ltr) size.width + inset else -inset - width
        val radius = CornerRadius(width / 2)
        onDrawWithContent {
            drawContent()
            if (state.maxValue <= 0 || size.height <= 0f) return@onDrawWithContent
            if (state.canScrollBackward) drawRect(top)
            if (state.canScrollForward) drawRect(bottom)
            val thumb = (size.height * size.height / (size.height + state.maxValue))
                .coerceAtLeast(20.dp.toPx()).coerceAtMost(size.height)
            val y = (size.height - thumb) * state.value / state.maxValue
            drawRoundRect(chrome.PanelStroke, Offset(x, 0f), Size(width, size.height), radius)
            drawRoundRect(chrome.Graphite, Offset(x, y), Size(width, thumb), radius)
        }
    }
}
