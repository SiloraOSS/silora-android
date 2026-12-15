package org.siloserver.silo.tv.ui.screens.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.koin.compose.koinInject
import org.siloserver.silo.tv.R
import org.siloserver.silo.tv.data.preferences.LiveTvShortcutAction
import org.siloserver.silo.tv.data.preferences.TvRemoteButton
import org.siloserver.silo.tv.data.preferences.TvRemoteShortcutAction
import org.siloserver.silo.tv.data.preferences.TvRemoteShortcutsStore
import org.siloserver.silo.tv.ui.theme.Spacing

@Composable
internal fun TvRemoteShortcutsSettingsPane(
    listState: LazyListState,
    firstFocusRequester: FocusRequester,
    liveTvEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val store: TvRemoteShortcutsStore = koinInject()
    val mappings by store.mappings.collectAsState(initial = store.currentMappings)
    var editingButton by remember { mutableStateOf<TvRemoteButton?>(null) }
    var editingLiveButton by remember(liveTvEnabled) { mutableStateOf<TvRemoteButton?>(null) }
    val live by store.liveMappings.collectAsState(initial = store.currentLiveMappings)

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        state = listState,
        verticalArrangement = Arrangement.spacedBy(10.dp),
        contentPadding = PaddingValues(bottom = Spacing.xxxl),
    ) {
        item {
            SettingsGroup("During video playback") {
                TvRemoteButton.entries.forEachIndexed { index, button ->
                    SettingsValueRow(
                        label = button.label,
                        value = mappings.getValue(button).label,
                        onClick = { editingButton = button },
                        focusRequester = firstFocusRequester.takeIf { index == 0 },
                    )
                }
                SettingsFooterText(
                    "Hold a button to use its shortcut while the playback controls are hidden. " +
                        "Short presses keep their usual action. Menus and dialogs keep their normal navigation. " +
                        "These shortcuts are saved for this profile on this TV.",
                )
            }
        }
        item {
            SettingsGroup("Reset") {
                SettingsActionRow(label = "Reset video shortcuts", onClick = store::reset)
                SettingsFooterText("Restore every button to Default behavior for this profile on this TV.")
            }
        }
        if (liveTvEnabled) {
            item {
                SettingsGroup(stringResource(R.string.live_tv_shortcut_section)) {
                    TvRemoteButton.entries.forEach { button ->
                        SettingsValueRow(
                            label = button.label,
                            value = liveShortcutLabel(button, live.getValue(button)),
                            onClick = { editingLiveButton = button },
                        )
                    }
                    SettingsActionRow(label = stringResource(R.string.live_tv_shortcut_reset), onClick = store::resetLive)
                    SettingsFooterText(stringResource(R.string.live_tv_shortcut_help))
                }
            }
        }
    }

    editingButton?.let { button ->
        TvSettingsPickerSheet(
            title = button.label,
            options = TvRemoteShortcutAction.entries.map { PickerOption(it.id, it.label, it.description) },
            selectedId = mappings.getValue(button).id,
            onSelect = { id ->
                store.setAction(button, TvRemoteShortcutAction.fromId(id))
                editingButton = null
            },
            onDismiss = { editingButton = null },
        )
    }
    editingLiveButton?.let { button ->
        TvSettingsPickerSheet(
            title = button.label,
            options = LiveTvShortcutAction.entries.map { PickerOption(it.id, liveShortcutLabel(button, it)) },
            selectedId = live.getValue(button).id,
            onSelect = { id ->
                store.setLiveAction(button, LiveTvShortcutAction.fromId(id))
                editingLiveButton = null
            },
            onDismiss = { editingLiveButton = null },
        )
    }
}

@Composable
private fun liveShortcutLabel(button: TvRemoteButton, action: LiveTvShortcutAction): String {
    if (action == LiveTvShortcutAction.Default) {
        val defaultAction = action.resolve(button)
        if (defaultAction != null) {
            return stringResource(R.string.live_tv_shortcut_default_action, stringResource(defaultAction.label))
        }
    }
    return stringResource(action.label)
}
