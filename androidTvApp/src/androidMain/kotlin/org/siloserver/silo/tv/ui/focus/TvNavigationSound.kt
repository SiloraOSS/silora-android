package org.siloserver.silo.tv.ui.focus

import android.view.SoundEffectConstants
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

internal val LocalTvNavigationSoundsMuted = staticCompositionLocalOf { false }

/** Feedback for D-pad moves consumed by app handlers before Compose moves focus. */
internal fun View.playTvNavigationSound(direction: FocusDirection) {
    val effect = when (direction) {
        FocusDirection.Up -> SoundEffectConstants.NAVIGATION_UP
        FocusDirection.Down -> SoundEffectConstants.NAVIGATION_DOWN
        FocusDirection.Left -> SoundEffectConstants.NAVIGATION_LEFT
        FocusDirection.Right -> SoundEffectConstants.NAVIGATION_RIGHT
        else -> return
    }
    playSoundEffect(effect)
}

/** Compose and app-handled D-pad moves both play effects through this host view. */
@Composable
internal fun ApplyTvNavigationSoundPolicy() {
    if (!LocalTvNavigationSoundsMuted.current) return
    val view = LocalView.current
    DisposableEffect(view) {
        val wasEnabled = view.isSoundEffectsEnabled
        view.isSoundEffectsEnabled = false
        onDispose { view.isSoundEffectsEnabled = wasEnabled }
    }
}

@Composable
internal fun TvNavigationDialog(
    onDismissRequest: () -> Unit,
    properties: DialogProperties = DialogProperties(),
    content: @Composable () -> Unit,
) {
    Dialog(onDismissRequest = onDismissRequest, properties = properties) {
        ApplyTvNavigationSoundPolicy()
        content()
    }
}
