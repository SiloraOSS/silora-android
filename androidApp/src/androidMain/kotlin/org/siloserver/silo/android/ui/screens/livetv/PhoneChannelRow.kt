package org.siloserver.silo.android.ui.screens.livetv

import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.History
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import org.siloserver.silo.android.R
import org.siloserver.silo.common.livetv.GuideGenre
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.PlaylistGuide
import org.siloserver.silo.common.livetv.displayName
import org.siloserver.silo.common.livetv.listings
import org.siloserver.silo.common.livetv.progressAt
import org.siloserver.silo.common.R as CommonR

@Composable
internal fun PhoneChannelRow(
    channel: LiveChannel,
    guide: PlaylistGuide,
    number: Int?,
    playlistName: String?,
    favorite: Boolean,
    now: Long,
    onOpen: () -> Unit,
    onHold: () -> Unit,
) {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    // The clock marks channel capability. Reserve requests to verify individual recordings
    // for the selected channel, especially when its listings come from an external guide.
    val archive = guide.days(channel) > 0 && guide.schedules.enabledIds.isNotEmpty()
    val listings = if (lifecycle.isAtLeast(Lifecycle.State.STARTED)) {
        guide.schedules.listings(channel, days = 0, browsingAt = now)
    } else null
    val program = listings?.programs?.firstOrNull { now >= it.start && now < it.end }
    val title = when {
        program != null -> program.title.trim().ifBlank { stringResource(R.string.phone_live_schedule_untitled) }
        listings?.api == null -> ""
        else -> stringResource(R.string.phone_live_schedule_missing)
    }
    val colors = MaterialTheme.colorScheme
    val tint = if (guide.playlist.genreColors) program?.genre?.rowTint() else null
    // Match the TV guide's focus shading on colored rows. The thin bar alone shows elapsed time.
    val background = if (tint == null) Color.Transparent else colors.onBackground.copy(alpha = .05f).compositeOver(tint)
    Column(
        Modifier.fillMaxWidth().background(background)
            .combinedClickable(
                role = Role.Button,
                onClickLabel = stringResource(R.string.phone_live_open_schedule),
                onLongClickLabel = stringResource(R.string.phone_live_channel_options),
                onClick = onOpen,
                onLongClick = onHold,
            ),
    ) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 75.dp).padding(horizontal = 17.dp, vertical = 7.dp),
            horizontalArrangement = Arrangement.spacedBy(11.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (number != null) {
                Text(
                    number.toString(), Modifier.widthIn(min = 16.dp), fontSize = 13.sp,
                    color = colors.onSurfaceVariant, textAlign = TextAlign.Center, maxLines = 1,
                )
            }
            PhoneChannelLogo(channel, guide, Modifier.size(51.dp, 40.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    channel.displayName, color = colors.onBackground, fontWeight = FontWeight.SemiBold,
                    fontSize = 16.sp, lineHeight = 22.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                Text(
                    title, Modifier.padding(top = 2.dp),
                    color = if (program != null) liveAccent else colors.onSurfaceVariant,
                    fontSize = 14.sp, lineHeight = 21.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                if (playlistName != null) {
                    Text(
                        playlistName, color = colors.onSurfaceVariant, fontSize = 12.sp, lineHeight = 16.sp,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (favorite || archive) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (favorite) Icon(
                        Icons.Rounded.Favorite, stringResource(CommonR.string.detail_favorite),
                        Modifier.size(16.dp), liveAccent,
                    )
                    if (archive) Icon(
                        Icons.Rounded.History, stringResource(R.string.phone_live_row_archive),
                        Modifier.size(18.dp), colors.onSurfaceVariant,
                    )
                }
            }
        }
        Box(Modifier.fillMaxWidth().height(2.dp), contentAlignment = Alignment.BottomStart) {
            if (program == null) {
                HorizontalDivider(color = liveRule)
            } else {
                val elapsed = program.progressAt((now - program.start) * 1_000L)
                Spacer(Modifier.fillMaxWidth().height(2.dp).background(liveRule))
                Spacer(Modifier.fillMaxWidth(elapsed).height(2.dp).background(liveProgress))
            }
        }
    }
}

// Same program genres and hues as the TV guide, with a light wash over the phone's themed background.
private fun GuideGenre.rowTint() = when (this) {
    GuideGenre.Sports -> Color(0xFF045331)
    GuideGenre.News -> Color(0xFF064A89)
    GuideGenre.Movies -> Color(0xFF593183)
    GuideGenre.Children -> Color(0xFF703907)
    GuideGenre.Documentary -> Color(0xFF044D57)
    GuideGenre.Music -> Color(0xFF752148)
    GuideGenre.Entertainment -> Color(0xFFB43C28)
}.copy(alpha = .28f)
