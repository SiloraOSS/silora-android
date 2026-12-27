package org.siloserver.silo.tv.ui.screens.livetv

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.ui.components.TvNavigationGlowRadius
import org.siloserver.silo.tv.ui.components.TvSelectToShowImeHost
import org.siloserver.silo.tv.ui.components.marquee.TvMarqueeField
import org.siloserver.silo.tv.ui.focus.TvNavigationDialog

internal data class DvrFocus(val label: String, val value: String?, val help: String?)
internal val LocalDvrFocus = compositionLocalOf<((DvrFocus?) -> Unit)?> { null }

// Storage and confirmations are shared with regular Settings and the Live TV guide.
// Only open their two-pane variants from a DVR editor.
internal val LocalDvrEditorFlow = compositionLocalOf { false }

@Composable
internal fun DvrDivider() {
    Box(Modifier.fillMaxWidth().height(1.dp).background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = .18f)))
}

/** Keep controls and the footer in one focus order. A long form scrolls independently of Save and Cancel. */
@Composable
internal fun DvrPanel(
    title: String,
    caption: String,
    feedback: DvrOperation? = null,
    busyMessage: Int = R.string.dvr_working,
    summary: @Composable ColumnScope.() -> Unit = {},
    footer: (@Composable ColumnScope.(FocusRequester) -> Unit)? = null,
    scroll: Boolean = true,
    requestInitialFocus: Boolean = true,
    actions: @Composable ColumnScope.(FocusRequester) -> Unit,
) {
    val first = remember { FocusRequester() }
    val colors = MaterialTheme.colorScheme
    val type = MaterialTheme.typography
    var focus by remember { mutableStateOf<DvrFocus?>(null) }
    val report = remember { { item: DvrFocus? -> focus = item } }
    val rail = rememberScrollState()
    val focusManager = LocalFocusManager.current
    // Geometric focus search can jump across a clipped form row straight into the
    // pinned footer. Use the rendered order for long forms, leaving Left/Right to
    // the time editor and lazy result lists to their own focus search.
    val order = if (!scroll || footer == null) Modifier else Modifier.focusProperties {
        onExit = {
            if (requestedFocusDirection == FocusDirection.Next || requestedFocusDirection == FocusDirection.Previous) {
                cancelFocusChange()
            }
        }
    }.focusGroup().onPreviewKeyEvent { event ->
        if (rail.maxValue == 0 || event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
        when (event.key) {
            Key.DirectionDown -> focusManager.moveFocus(FocusDirection.Next)
            Key.DirectionUp -> focusManager.moveFocus(FocusDirection.Previous)
            else -> return@onPreviewKeyEvent false
        }
        true
    }
    val details = rememberScrollState()
    // Give controls (especially the clock) priority over paging a long description.
    Row(Modifier.fillMaxSize().background(colors.background).onKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
        val page = details.viewportSize * .8f
        when (event.key) {
            Key.DirectionRight -> details.dispatchRawDelta(page) > 0
            Key.DirectionLeft -> details.dispatchRawDelta(-page) < 0
            else -> false
        }
    }) {
        Column(Modifier.fillMaxHeight().fillMaxWidth(.365f).background(colors.surfaceVariant).then(order)
            .padding(start = 16.dp, end = 10.dp, top = 24.dp, bottom = 18.dp)) {
            Text(caption, Modifier.padding(start = 10.dp, end = 10.dp, bottom = 14.dp),
                color = colors.onSurface, style = type.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
            DvrDivider()
            CompositionLocalProvider(LocalDvrFocus provides report) {
                val scrolling = if (scroll) Modifier.verticalScroll(rail) else Modifier
                Column(Modifier.weight(1f).fillMaxWidth().padding(vertical = 6.dp).then(scrolling)
                    .padding(TvNavigationGlowRadius),
                    verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    actions(first)
                }
                if (footer != null) {
                    DvrDivider()
                    Column(Modifier.fillMaxWidth().padding(horizontal = TvNavigationGlowRadius, vertical = 6.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp)) { footer(first) }
                }
            }
        }
        Box(Modifier.fillMaxHeight().width(1.dp).background(colors.onSurfaceVariant.copy(alpha = .18f)))
        val item = focus
        LaunchedEffect(item?.label) { details.scrollTo(0) }
        Column(Modifier.weight(1f).fillMaxHeight().verticalScroll(details)
            .padding(start = 20.dp, top = 26.dp, end = 34.dp, bottom = 26.dp),
            verticalArrangement = Arrangement.spacedBy(9.dp)) {
            Text(stringResource(R.string.dvr_editor_section, caption), color = colors.onSurfaceVariant, style = type.labelLarge)
            Text(item?.label ?: title, color = colors.onBackground, style = type.headlineMedium,
                maxLines = 3, overflow = TextOverflow.Ellipsis)
            item?.value?.takeIf { it.isNotBlank() }?.let { Text(it, color = colors.onSurface, style = type.bodyLarge) }
            if (feedback?.busy == true) DvrHint(stringResource(busyMessage))
            if (feedback != null) DvrNotice(dvrIssueText(feedback.issue))
            if (item?.help != null) Text(item.help, style = type.bodyLarge, color = colors.onSurfaceVariant)
            DvrDivider()
            if (title != caption && title != item?.label) {
                Text(title, style = type.titleMedium, color = colors.onSurface, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            summary()
        }
    }
    if (requestInitialFocus) LaunchedEffect(first) { first.requestFocus() }
}

@Composable
internal fun DvrSaveCancel(
    cancel: () -> Unit,
    first: FocusRequester? = null,
    help: String? = null,
    save: (() -> Unit)? = null,
) {
    if (save != null) DvrRow(stringResource(R.string.dvr_save), first = first, icon = Icons.Filled.Check,
        help = help, onClick = save)
    DvrRow(stringResource(R.string.dvr_cancel), icon = Icons.Filled.Close, onClick = cancel)
}

@Composable
internal fun DvrEditorDialog(
    title: String,
    onBack: () -> Unit,
    summary: @Composable ColumnScope.() -> Unit = {},
    footer: @Composable ColumnScope.(FocusRequester) -> Unit = { DvrSaveCancel(onBack) },
    scroll: Boolean = true,
    actions: @Composable ColumnScope.(FocusRequester) -> Unit,
) {
    TvNavigationDialog(onDismissRequest = onBack, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        DvrPanel(title, title, summary = summary, footer = footer, scroll = scroll, actions = actions)
    }
}

@Composable
internal fun DvrTextEditor(
    label: String,
    initialValue: String,
    onDismiss: () -> Unit,
    keyboardType: KeyboardType = KeyboardType.Text,
    errorMessage: String? = null,
    onConfirm: (String) -> Unit,
) {
    var value by remember { mutableStateOf(initialValue) }
    val submit = { if (value.isNotBlank()) onConfirm(value.trim()) }
    DvrEditorDialog(label, onDismiss, summary = {
        if (errorMessage != null) DvrNotice(errorMessage)
        DvrHint(value)
    }, footer = { DvrSaveCancel(onDismiss, save = submit.takeIf { value.isNotBlank() }) }) { first ->
        val report = LocalDvrFocus.current
        TvSelectToShowImeHost {
            TvMarqueeField(value, { value = it }, Icons.Filled.Edit, label,
                keyboardType = keyboardType, imeAction = ImeAction.Done, onImeAction = submit,
                navigationStyle = true, focusRequester = first,
                onFocusChange = { if (it) report?.invoke(null) })
        }
    }
}
