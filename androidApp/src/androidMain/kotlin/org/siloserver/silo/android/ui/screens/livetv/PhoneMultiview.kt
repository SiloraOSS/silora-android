package org.siloserver.silo.android.ui.screens.livetv

import android.app.ActivityManager
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import kotlinx.coroutines.delay
import org.siloserver.silo.common.livetv.LiveMultiview
import org.siloserver.silo.common.livetv.MultiviewProblem

// Device class limits additions. Actual system pressure can change after
// admission, including while a provider check is still pending.
@Composable
internal fun WatchMultiviewMemory(context: Context, group: LiveMultiview<*>) {
    if (group.reserved == null) return
    LaunchedEffect(group) {
        val manager = context.getSystemService(ActivityManager::class.java) ?: return@LaunchedEffect
        val info = ActivityManager.MemoryInfo()
        while (group.reserved != null) {
            manager.getMemoryInfo(info)
            if (info.lowMemory) {
                group.remove(MultiviewProblem.Resources)
                break
            }
            delay(2_000L)
        }
    }
}
