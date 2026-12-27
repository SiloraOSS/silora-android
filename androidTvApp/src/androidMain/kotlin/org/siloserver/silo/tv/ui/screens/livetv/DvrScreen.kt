package org.siloserver.silo.tv.ui.screens.livetv

import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalOnBackPressedDispatcherOwner
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.MaterialTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.siloserver.silo.tv.dvr.DvrAiring
import org.siloserver.silo.tv.dvr.DvrControls
import org.siloserver.silo.tv.dvr.DvrIssue
import org.siloserver.silo.tv.dvr.DvrPage
import org.siloserver.silo.tv.dvr.DvrProgram
import org.siloserver.silo.tv.dvr.DvrRule
import org.siloserver.silo.tv.dvr.DvrStatus
import org.siloserver.silo.tv.dvr.hasStarted

/** The owner and all titles, draft dates and search strings live only for this visit. */
private sealed interface DvrView {
    data object Library : DvrView
    data object Setup : DvrView
    data object Add : DvrView
    data class Record(val page: DvrPage.Record) : DvrView
    data class Details(val id: String) : DvrView
    data class Rule(val id: String) : DvrView
    data class Extend(val airing: DvrAiring) : DvrView
    data class Edit(
        val program: DvrProgram,
        val series: Boolean = false,
        val airing: DvrAiring? = null,
        val rule: DvrRule? = null,
    ) : DvrView
}

internal class DvrOperation(private val scope: CoroutineScope) {
    var busy by mutableStateOf(false)
        private set
    var issue by mutableStateOf(DvrIssue.None)
    // Consecutive saves can fail for the same reason without an intervening frame.
    var rejected by mutableIntStateOf(0)
        private set

    fun run(onSuccess: () -> Unit = {}, block: suspend () -> DvrIssue) {
        if (busy) return
        busy = true
        issue = DvrIssue.None
        scope.launch {
            try {
                issue = block()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                // Provider errors can contain credentials. Only show a local failure reason.
                issue = DvrIssue.Storage
            } finally {
                busy = false
            }
            if (issue == DvrIssue.None) onSuccess() else rejected++
        }
    }
}

@Composable
internal fun DvrScreen(
    controls: DvrControls,
    page: DvrPage,
    onPlay: (target: DvrPlayTarget, positionMs: Long) -> Unit,
    onClose: () -> Unit,
    playbackShowing: Boolean = false,
    shelf: DvrShelf = remember(controls, page) { DvrShelf() },
    previewSpace: Dp = 0.dp,
    onRecordingSettings: ((DvrShelf) -> Unit)? = null,
) = key(controls, page) {
    val library by controls.library.collectAsStateWithLifecycle()
    val stack = remember {
        mutableStateListOf(when (page) {
            DvrPage.Library -> DvrView.Library
            DvrPage.Setup -> DvrView.Setup
            is DvrPage.Details -> DvrView.Details(page.id)
            is DvrPage.Record -> DvrView.Record(page)
            is DvrPage.Schedule -> DvrView.Edit(page.program, page.series)
        })
    }
    val route = stack.last()
    val setup = library.settings.destination == null && (route is DvrView.Record || route is DvrView.Edit)
    val view = if (setup) DvrView.Setup else route
    fun back() {
        if (stack.size > 1) stack.removeAt(stack.lastIndex) else onClose()
    }
    fun showResult(id: String, rule: Boolean) {
        while (stack.size > 1 && stack.last() !is DvrView.Rule) stack.removeAt(stack.lastIndex)
        if (stack.last() is DvrView.Rule && rule) stack.removeAt(stack.lastIndex)
        if (stack.lastOrNull() !is DvrView.Library && stack.lastOrNull() !is DvrView.Rule) stack.clear()
        stack.add(if (rule) DvrView.Rule(id) else DvrView.Details(id))
    }
    DvrScene(view) {
        val scope = rememberCoroutineScope()
        val operation = remember { DvrOperation(scope) }
        val backDispatcher = LocalOnBackPressedDispatcherOwner.current?.onBackPressedDispatcher
        BackHandler { if (!operation.busy) back() }
        // The library shares the guide window with the preview. Its full-screen
        // submenus cover the player without moving it or reopening the stream.
        Box(Modifier.fillMaxSize().zIndex(if (view == DvrView.Library) 0f else 1f)
            .background(MaterialTheme.colorScheme.background)
            .onPreviewKeyEvent { operation.busy }
            .dismissGuideDialogOnBack { backDispatcher?.onBackPressed() ?: back() }) {
            when (view) {
                DvrView.Library -> DvrLibraryScreen(
                    shelf, library, controls::overlap,
                    onDetails = { stack.add(DvrView.Details(it)) },
                    onRule = { stack.add(DvrView.Rule(it)) },
                    onAdd = { stack.add(DvrView.Add) },
                    onSetup = { onRecordingSettings?.invoke(shelf) },
                    previewSpace = previewSpace,
                    storageSummary = dvrStorageSummary(library.settings.destination),
                )
                DvrView.Setup -> DvrSettingsScreen(controls, library.settings, operation,
                    onSaved = { if (!setup) back() }, onCancel = ::back)
                DvrView.Add -> DvrAddSchedule(controls, onCancel = ::back, onCurrent = {
                    stack.add(DvrView.Record(DvrPage.Record(it.channel, it)))
                }, onEdit = { program, series -> stack.add(DvrView.Edit(program, series)) })
                is DvrView.Record -> {
                    val active = library.airings.find { it.active && it.program.channel.same(view.page.channel) }
                    if (active != null) {
                        LaunchedEffect(active.id) { showResult(active.id, false) }
                    } else {
                        DvrRecordNow(controls, view.page, library.settings, operation,
                            onSaved = { showResult(it, false) }, onCancel = ::back)
                    }
                }
                is DvrView.Details -> {
                    val airing = library.airing(view.id)
                    if (airing == null || airing.hidden || airing.status == DvrStatus.Skipped) {
                        LaunchedEffect(view.id) { back() }
                    } else {
                        DvrDetails(controls, library, airing, operation, playbackShowing, onPlay,
                            onExtend = { stack.add(DvrView.Extend(airing)) },
                            onEdit = { stack.add(DvrView.Edit(airing.program, airing = airing)) },
                            onRule = { stack.add(DvrView.Rule(it)) },
                            onSetup = { stack.add(DvrView.Setup) },
                            onBack = ::back)
                    }
                }
                is DvrView.Rule -> {
                    val rule = library.rules.find { it.id == view.id }
                    if (rule == null) {
                        LaunchedEffect(view.id) { back() }
                    } else {
                        DvrRuleDetails(controls, library, rule, operation,
                            onEdit = { stack.add(DvrView.Edit(rule.program, rule.series, rule = rule)) },
                            onDetails = { stack.add(DvrView.Details(it)) },
                            onBack = ::back)
                    }
                }
                is DvrView.Extend -> {
                    val active = library.airing(view.airing.id)
                    if (active == null || !active.active || active.status == DvrStatus.Finishing) {
                        LaunchedEffect(operation.busy) { if (!operation.busy) back() }
                    } else {
                        DvrExtend(controls, active, operation, ::back)
                    }
                }
                is DvrView.Edit -> {
                    val airing = view.airing?.let { library.airing(it.id) }
                    val rule = view.rule?.let { original -> library.rules.find { it.id == original.id } }
                    // Never recreate a cancelled timer or detach an airing that has begun.
                    if (view.airing != null && (airing == null || !airing.pending || library.hasStarted(airing)) ||
                        view.rule != null && rule == null) {
                        LaunchedEffect(operation.busy) { if (!operation.busy) back() }
                    } else {
                        DvrTimerEditor(controls, library, view.program, view.series, airing, rule,
                            operation, onCancel = ::back, onSaved = ::showResult)
                    }
                }
            }
        }
    }
}

@Composable
private fun DvrScene(view: DvrView, content: @Composable () -> Unit) = key(view) {
    CompositionLocalProvider(LocalDvrEditorFlow provides (view != DvrView.Library), content = content)
}
