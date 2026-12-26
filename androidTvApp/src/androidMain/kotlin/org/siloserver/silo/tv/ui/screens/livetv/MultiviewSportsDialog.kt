package org.siloserver.silo.tv.ui.screens.livetv

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import org.siloserver.silo.tv.ui.focus.TvNavigationDialog
import androidx.compose.ui.window.DialogProperties
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.livetv.ChannelKey
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.MultiviewProblem
import org.siloserver.silo.common.livetv.PlaylistGuide
import org.siloserver.silo.common.livetv.SportsGuideState
import org.siloserver.silo.tv.R

internal fun MultiviewProblem.sportsHint() = when (this) {
    MultiviewProblem.Duplicate -> CommonR.string.sports_already_playing
    MultiviewProblem.OtherPlaylist -> CommonR.string.sports_unsupported_transport
    MultiviewProblem.Full, MultiviewProblem.SingleConnection -> CommonR.string.sports_connection_limit
    MultiviewProblem.Resources -> R.string.live_mv_resources
    MultiviewProblem.Busy -> R.string.live_mv_busy
    else -> R.string.live_mv_not_ready
}

/** The existing video surfaces and audio owner stay mounted behind the picker. */
@Composable
internal fun MultiviewSportsDialog(
    state: SportsGuideState,
    sources: Map<String, PlaylistGuide>,
    showLogos: Boolean,
    onBack: () -> Unit,
    hiddenChannels: Set<ChannelKey>,
    unavailable: (LiveChannel) -> Int?,
    onSelect: (LiveChannel) -> Unit,
) {
    TvNavigationDialog(onDismissRequest = onBack, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Box(Modifier.fillMaxSize().padding(horizontal = 36.dp, vertical = 22.dp).clip(RoundedCornerShape(16.dp))) {
            TvSportsGuide(state, sources, showLogos, onBack, unavailable = unavailable,
                hiddenChannels = hiddenChannels, play = onSelect)
        }
    }
}
