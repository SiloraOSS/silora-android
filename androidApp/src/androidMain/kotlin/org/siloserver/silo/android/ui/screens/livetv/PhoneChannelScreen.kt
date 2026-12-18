package org.siloserver.silo.android.ui.screens.livetv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import org.siloserver.silo.android.R
import org.siloserver.silo.common.livetv.LiveChannel
import org.siloserver.silo.common.livetv.PlaylistGuide
import org.siloserver.silo.common.livetv.clockSeconds
import org.siloserver.silo.common.livetv.listings
import org.siloserver.silo.common.R as CommonR

/** A single clock for all visible rows, independent of the guide refresh interval. */
@Composable
internal fun rememberGuideClock(): State<Long> {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    return produceState(clockSeconds(), lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                value = clockSeconds()
                delay(1000L - System.currentTimeMillis() % 1000L)
            }
        }
    }
}

@Composable
internal fun PhoneChannelScreen(
    catalog: PhoneLiveCatalog,
    channel: LiveChannel,
    guide: PlaylistGuide,
    onFavorite: () -> Unit,
    onBack: () -> Unit,
) {
    BackHandler(onBack = onBack)
    val now by rememberGuideClock()
    val state = rememberPhoneScheduleState()
    val days = guide.days(channel)
    val listings = guide.schedules.listings(channel, days)
    Column(Modifier.fillMaxSize()) {
        ChannelHeader(channel, guide, channel.key in catalog.favorites, onFavorite, onBack)
        if (listings.programs.isEmpty() && listings.api == null) {
            Box(Modifier.fillMaxSize(), Alignment.Center) { CircularProgressIndicator() }
        } else {
            PhoneChannelSchedule(channel, listings.programs, days, now, state, onReplay = null,
                modifier = Modifier.fillMaxSize())
        }
    }
}

@Composable
private fun ChannelHeader(
    channel: LiveChannel,
    guide: PlaylistGuide,
    favorite: Boolean,
    onFavorite: () -> Unit,
    onBack: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(Icons.AutoMirrored.Rounded.ArrowBack, stringResource(CommonR.string.common_navigateBack))
        }
        PhoneChannelLogo(channel, guide, Modifier.size(32.dp))
        Text(channel.name, Modifier.weight(1f).padding(horizontal = 9.dp), fontWeight = FontWeight.SemiBold,
            fontSize = 17.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        IconButton(onClick = onFavorite) {
            Icon(
                if (favorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                stringResource(if (favorite) R.string.phone_live_favorite_remove else R.string.phone_live_favorite_add),
                tint = if (favorite) liveAccent else MaterialTheme.colorScheme.onSurface,
            )
        }
    }
}
