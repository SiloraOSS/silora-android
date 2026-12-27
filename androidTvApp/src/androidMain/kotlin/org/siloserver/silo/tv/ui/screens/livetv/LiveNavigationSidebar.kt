package org.siloserver.silo.tv.ui.screens.livetv

import android.view.KeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LiveTv
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VideoLibrary
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.layout
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.LocalTextStyle
import androidx.tv.material3.MaterialTheme
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.ui.components.TvNavigationGlowRadius
import org.siloserver.silo.tv.ui.components.TvNavigationSurface
import org.siloserver.silo.tv.ui.shell.TvLibraryTabType
import org.siloserver.silo.tv.ui.shell.TvProfileAvatar
import org.siloserver.silo.tv.ui.shell.TvRootDestination

internal val LiveIconWidth = 68.dp
internal val LiveNavigationWidth = 184.dp

@Composable
internal fun LiveNavigationSidebar(
    navigation: LiveNavigation,
    width: () -> Dp,
    expanded: Boolean,
    onCategories: () -> Unit,
    onFocused: () -> Unit,
    onGuide: () -> Unit,
    onSearch: () -> Unit,
    onSports: () -> Unit,
    onRecordings: (() -> Unit)? = null,
) {
    val liveFocus = remember { FocusRequester() }
    val profileFocus = remember { FocusRequester() }
    var returningFromProfile by remember { mutableStateOf(false) }
    LaunchedEffect(expanded, navigation.profileOpen) {
        if (expanded && !navigation.profileOpen) {
            val target = if (returningFromProfile) profileFocus else liveFocus
            target.requestFocus()
        }
        returningFromProfile = navigation.profileOpen
    }
    val colors = MaterialTheme.colorScheme
    val spacing = Arrangement.spacedBy(5.dp)
    Column(
        Modifier.fillMaxHeight()
            .layout { measurable, constraints ->
                // Read the slide during layout so the shortcuts don't recompose every frame.
                val visible = width().roundToPx()
                val rail = constraints.constrainWidth(
                    visible.coerceIn(LiveIconWidth.roundToPx(), LiveNavigationWidth.roundToPx()),
                )
                val child = measurable.measure(constraints.copy(minWidth = rail, maxWidth = rail))
                layout(child.width, child.height) {
                    // A fast second Left can request focus before the icons reach the screen.
                    if (visible > 0 || expanded) child.placeRelative((visible - rail).coerceAtMost(0), 0)
                }
            }
            .background(colors.surfaceVariant)
            .padding(horizontal = 12.dp).padding(bottom = 20.dp)
            .onFocusChanged { if (it.hasFocus) onFocused() }
            .focusGroup()
            .onPreviewKeyEvent {
                val event = it.nativeKeyEvent
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> true
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) onCategories()
                        true
                    }
                    else -> false
                }
            },
        verticalArrangement = spacing,
    ) {
        // Reserve the footer first. All eleven shortcuts fit at 540dp, and
        // shorter viewports can scroll the destinations without shrinking Profile.
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState(), enabled = expanded)
                .padding(top = 20.dp, bottom = TvNavigationGlowRadius),
            verticalArrangement = spacing,
        ) {
            Shortcut(
                stringResource(CommonR.string.topBar_search), Icons.Filled.Search, expanded, onSearch,
                Modifier.onPreviewKeyEvent {
                    it.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_UP
                },
            )
            Shortcut(
                stringResource(R.string.live_tv), Icons.Filled.LiveTv, expanded, onGuide,
                Modifier.focusRequester(liveFocus),
                active = true,
            )
            Shortcut(stringResource(CommonR.string.sports_guide), Icons.Filled.EmojiEvents, expanded, onSports)
            if (onRecordings != null) {
                Shortcut(stringResource(R.string.dvr_recordings), Icons.Filled.VideoLibrary, expanded, onRecordings)
            }
            for (root in navigation.roots) {
                val (label, icon) = when (root) {
                    TvRootDestination.Home -> CommonR.string.topBar_home to Icons.Filled.Home
                    TvRootDestination.ForYou -> CommonR.string.topBar_forYou to Icons.Filled.AutoAwesome
                    TvRootDestination.Calendar -> CommonR.string.topBar_calendar to Icons.Filled.CalendarMonth
                    is TvRootDestination.LibraryType -> when (root.type) {
                        TvLibraryTabType.Movies, TvLibraryTabType.Series -> root.type.titleRes to root.type.icon
                        else -> continue
                    }
                }
                Shortcut(stringResource(label), icon, expanded, { navigation.onRoot(root) })
            }
        }
        Box(Modifier.fillMaxWidth().height(1.dp).background(colors.onSurfaceVariant.copy(alpha = .18f)))
        Shortcut(stringResource(CommonR.string.menu_settings), Icons.Filled.Settings, expanded, navigation.onSettings)
        Shortcut(
            stringResource(CommonR.string.topBar_profileFallback), null, expanded, navigation.onProfile,
            Modifier.focusRequester(profileFocus).onPreviewKeyEvent {
                it.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_DOWN
            },
        ) {
            TvProfileAvatar(navigation.account, Modifier.size(26.dp).background(colors.surface, CircleShape))
        }
    }
}

@Composable
private fun Shortcut(
    label: String,
    icon: ImageVector?,
    expanded: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    active: Boolean = false,
    avatar: (@Composable () -> Unit)? = null,
) {
    var focused by remember { mutableStateOf(false) }
    TvNavigationSurface(
        selected = active,
        focused = focused,
        modifier = modifier.fillMaxWidth().height(38.dp)
            .semantics {
                contentDescription = label
                selected = active
            }
            .onFocusChanged { focused = it.isFocused }
            .clickable(
                enabled = expanded,
                role = Role.Button,
                interactionSource = null,
                indication = null,
                onClick = onClick,
            ),
    ) {
        val style = LocalTextStyle.current
        Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(44.dp), contentAlignment = Alignment.Center) {
                if (icon != null) {
                    Icon(icon, null, Modifier.size(20.dp), tint = style.color)
                } else {
                    avatar?.invoke()
                }
            }
            // Size the label once while the icons are showing. Only the reveal changes
            // width during the slide, so auto-size never searches again for each frame.
            Box(
                Modifier.clipToBounds()
                    .wrapContentWidth(Alignment.Start, unbounded = true)
                    .width(LiveNavigationWidth - LiveIconWidth)
                    .then(if (expanded) Modifier else Modifier.clearAndSetSemantics {}),
            ) {
                BasicText(
                    label, Modifier.padding(end = 7.dp),
                    style = style,
                    autoSize = TextAutoSize.StepBased(minFontSize = 14.sp, maxFontSize = 17.sp),
                    maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
