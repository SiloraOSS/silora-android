package org.siloserver.silo.tv.ui.screens.livetv

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Event
import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.siloserver.silo.common.livetv.clockSeconds
import org.siloserver.silo.common.ui.theme.LocalUiStyle
import org.siloserver.silo.common.ui.theme.palette
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.dvr.DvrChannel
import org.siloserver.silo.tv.dvr.DvrControls
import org.siloserver.silo.tv.dvr.DvrIssue
import org.siloserver.silo.tv.dvr.DvrProgram
import org.siloserver.silo.tv.ui.components.TvNavigationGlowRadius
import org.siloserver.silo.tv.ui.components.TvSelectToShowImeHost
import org.siloserver.silo.tv.ui.components.marquee.TvMarqueeField
import org.siloserver.silo.tv.ui.components.tvDialogSurface
import org.siloserver.silo.tv.ui.focus.TvNavigationDialog

@Composable
internal fun DvrAddSchedule(
    controls: DvrControls,
    onCurrent: (DvrProgram) -> Unit,
    onEdit: (DvrProgram, Boolean) -> Unit,
) {
    var channels by remember { mutableStateOf(false) }
    var titles by remember { mutableStateOf(false) }
    var selected by remember { mutableStateOf<DvrProgram?>(null) }
    val scope = rememberCoroutineScope()
    val operation = remember { DvrOperation(scope) }
    DvrPanel(stringResource(R.string.dvr_add_schedule), stringResource(R.string.dvr_scheduled), operation, summary = {
        DvrHint(stringResource(R.string.dvr_upcoming_hint))
    }) { first ->
        DvrRow(stringResource(R.string.dvr_add_program), icon = Icons.Filled.Search, first = first) { titles = true }
        DvrRow(stringResource(R.string.dvr_manual), icon = Icons.Filled.Event,
            detail = stringResource(R.string.dvr_no_epg)) { channels = true }
    }
    if (channels) DvrChannelPicker(controls, { channels = false }) {
        channels = false
        onEdit(dvrManualProgram(it, clockSeconds(), ZoneId.systemDefault()), false)
    }
    if (titles) DvrProgramPicker(controls, onDismiss = { titles = false }) { selected = it }
    selected?.let { program ->
        DvrDialog(stringResource(R.string.dvr_what_record), { selected = null }) { first ->
            DvrHint(program.title)
            DvrHint(dvrWindow(program.start, program.end))
            val future = program.start > clockSeconds()
            DvrRow(stringResource(if (future) R.string.dvr_record_airing else R.string.dvr_record_now), first = first) {
                if (program.start <= clockSeconds()) onCurrent(program) else onEdit(program, false)
            }
            if (program.title.isNotBlank()) DvrRow(stringResource(R.string.dvr_record_series)) { onEdit(program, true) }
            DvrRow(stringResource(R.string.dvr_cancel)) { selected = null }
        }
    }
}

@Composable
internal fun DvrChannelPicker(controls: DvrControls, onDismiss: () -> Unit, choose: (DvrChannel) -> Unit) {
    val cached = remember(controls) { mutableStateOf<List<DvrChannel>?>(null) }
    DvrFinder(R.string.dvr_change_channel, R.string.dvr_channel_filter, "", onDismiss,
        query = { term ->
            val rows = cached.value ?: controls.channels().also { cached.value = it }
            if (term.isEmpty()) rows else withContext(Dispatchers.Default) {
                rows.filter { it.name.contains(term, true) || it.source.contains(term, true) }
            }
        },
        result = { channel -> DvrRow(channel.name, detail = channel.source) { choose(channel) } })
}

@Composable
internal fun DvrProgramPicker(
    controls: DvrControls,
    original: DvrProgram? = null,
    onDismiss: () -> Unit,
    choose: (DvrProgram) -> Unit,
) {
    DvrFinder(R.string.dvr_change_airing, R.string.dvr_program_filter, original?.title.orEmpty(), onDismiss,
        requireText = true,
        query = { term ->
            val now = clockSeconds()
            controls.search(term).filter {
                it.end > now && (original == null || original.channel.same(it.channel) && it.start > now)
            }.sortedWith(compareBy<DvrProgram> { it.start <= now }.thenBy { it.start })
        },
        result = { program ->
            DvrRow(program.title, detail = stringResource(R.string.dvr_item_details,
                program.channel.name, program.channel.source, dvrWindow(program.start, program.end))) { choose(program) }
        })
}

@Composable
private fun <T> DvrFinder(
    title: Int,
    placeholder: Int,
    initial: String,
    onDismiss: () -> Unit,
    requireText: Boolean = false,
    query: suspend (String) -> List<T>,
    result: @Composable (T) -> Unit,
) {
    TvNavigationDialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        var input by remember { mutableStateOf(initial) }
        val field = remember { FocusRequester() }
        val focus = LocalFocusManager.current
        val keyboard = LocalSoftwareKeyboardController.current
        Column(Modifier.width(650.dp).fillMaxHeight(.9f).tvDialogSurface(stylePalette = LocalUiStyle.current.palette)
            .padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(stringResource(title), color = MaterialTheme.colorScheme.onSurface,
                style = MaterialTheme.typography.titleLarge)
            TvSelectToShowImeHost {
                TvMarqueeField(input, { input = it }, Icons.Filled.Search, stringResource(placeholder),
                    navigationStyle = true, focusRequester = field, imeAction = ImeAction.Search,
                    onImeAction = {
                        keyboard?.hide()
                        focus.moveFocus(FocusDirection.Down)
                    })
            }
            if (requireText && input.isBlank()) {
                DvrHint(stringResource(R.string.dvr_program_empty))
            } else key(input.trim()) {
                var matches by remember { mutableStateOf<List<T>?>(null) }
                var failed by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) {
                    if (input.isNotEmpty()) delay(225)
                    try {
                        matches = query(input.trim())
                    } catch (cancel: CancellationException) {
                        throw cancel
                    } catch (_: Exception) {
                        failed = true
                    }
                }
                val found = matches
                when {
                    failed -> DvrNotice(dvrIssueText(DvrIssue.Source))
                    found == null -> DvrHint(stringResource(R.string.dvr_working))
                    found.isEmpty() -> DvrHint(stringResource(if (input.isBlank()) R.string.dvr_channel_unavailable
                        else R.string.dvr_no_results))
                    else -> LazyColumn(contentPadding = PaddingValues(TvNavigationGlowRadius),
                        verticalArrangement = Arrangement.spacedBy(5.dp)) {
                        items(found) { result(it) }
                    }
                }
            }
        }
        LaunchedEffect(field) { field.requestFocus() }
    }
}
