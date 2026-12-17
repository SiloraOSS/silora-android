package org.siloserver.silo.tv.ui.screens.livetv

import android.app.ActivityManager
import android.content.Context
import androidx.media3.common.util.UnstableApi
import org.siloserver.silo.common.player.PlaybackBufferDeviceProfile
import org.siloserver.silo.common.player.PlaybackBufferPolicy

@UnstableApi
internal fun tvPlaybackBudget(context: Context): Int {
    val manager = context.getSystemService(ActivityManager::class.java)
    val device = PlaybackBufferDeviceProfile(
        heapLimitMb = (Runtime.getRuntime().maxMemory() / (1024 * 1024)).toInt(),
        isLowRamDevice = manager?.isLowRamDevice == true,
        totalRamBytes = manager?.let { ActivityManager.MemoryInfo().apply { it.getMemoryInfo(this) }.totalMem } ?: 0L,
    )
    return PlaybackBufferPolicy.forConditions(device).targetBufferBytes
}
