package org.siloserver.silo.tv.ui.screens.livetv

import androidx.compose.runtime.Composable
import androidx.compose.runtime.IntState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first

internal class GuideInactivityTimer(
    private val timeoutMs: Long,
    private val interaction: IntState,
    private val onTimeout: () -> Unit,
) {
    @Composable
    fun Countdown(previewPlaying: Boolean) {
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        val window = LocalWindowInfo.current
        val expand by rememberUpdatedState(onTimeout)
        val playing by rememberUpdatedState(previewPlaying)
        val focused = window.isWindowFocused
        val inputAtStart = interaction.intValue
        LaunchedEffect(lifecycle, window, timeoutMs, interaction, inputAtStart, focused) {
            if (timeoutMs <= 0 || !focused) return@LaunchedEffect
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                delay(timeoutMs)
                // Buffering and reconnects can delay expansion, but never restart the idle period.
                snapshotFlow { playing }.first { it }
                // Input and focus can change before recomposition restarts the effect.
                if (window.isWindowFocused && interaction.intValue == inputAtStart) expand()
            }
        }
    }
}
