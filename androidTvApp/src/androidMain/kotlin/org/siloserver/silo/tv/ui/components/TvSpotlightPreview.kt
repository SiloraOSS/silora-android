package org.siloserver.silo.tv.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import org.siloserver.silo.common.R as CommonR
import org.siloserver.silo.common.ui.components.DefaultArtworkKind
import org.siloserver.silo.common.ui.components.ThumbhashImage
import org.siloserver.silo.common.ui.components.WatchProgressBar
import org.siloserver.silo.common.ui.components.WatchProgressBarDefaults

/** Focus lives on the source card. Preview art and text add no remote stops. */
@Composable
internal fun TvSpotlightArtwork(
    url: String?,
    thumbhash: String?,
    mediaType: String?,
    modifier: Modifier = Modifier,
    progress: Float? = null,
) {
    Box(modifier.clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surface)) {
        ThumbhashImage(
            url = url,
            thumbhash = thumbhash,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            defaultArtwork = DefaultArtworkKind.forItemType(mediaType),
            modifier = Modifier.fillMaxSize(),
        )
        if (progress != null) WatchProgressBar(progress, height = WatchProgressBarDefaults.TvHeight)
    }
}

@Composable
internal fun TvSpotlightCopy(
    content: TvMarqueeContent,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    playAction: TvMediaCardActions? = null,
    detailLine: String? = null,
    playActionModifier: Modifier = Modifier,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val body = MaterialTheme.typography.bodyMedium.copy(color = muted)
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 12.dp),
    ) {
        Text(
            text = content.title,
            style = if (compact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineLarge,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        TvFactsRow(
            tokens = content.badges.map { TvHeroFactToken.TextToken(it) } + content.metaParts,
            style = body,
            ratingsDropFirst = true,
            modifier = Modifier.fillMaxWidth(),
        )
        if (content.isEpisode && content.source.title != content.title) {
            Text(
                content.source.title,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        content.synopsis?.let {
            Text(it, style = body, maxLines = if (compact) 5 else 4, overflow = TextOverflow.Ellipsis)
        }
        detailLine?.takeIf { it.isNotBlank() }?.let {
            Text(it, style = body, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        playAction?.onPlay?.let { play ->
            TvHeroActionPill(
                label = playAction.playLabel ?: stringResource(CommonR.string.cardMenu_play),
                onClick = play,
                icon = Icons.Default.PlayArrow,
                modifier = playActionModifier,
            )
        }
    }
}

@Composable
internal fun TvSpotlightHomeHero(
    content: TvMarqueeContent,
    playAction: TvMediaCardActions?,
    modifier: Modifier = Modifier,
    detailLine: String? = null,
    playActionModifier: Modifier = Modifier,
) {
    val item = content.source
    // A series poster is portrait art and cannot reveal an unwatched still.
    val seriesPoster = item.seriesPosterUrl?.takeIf { it.isNotBlank() }
    BoxWithConstraints(modifier) {
        val posterWidth = (maxHeight * (2f / 3f)).coerceAtMost(maxWidth * 0.39f)
        Row(
            modifier = Modifier.fillMaxSize(),
            horizontalArrangement = Arrangement.spacedBy(22.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TvSpotlightArtwork(
                url = seriesPoster ?: content.posterUrl ?: content.backdropUrl,
                thumbhash = when {
                    seriesPoster != null -> item.seriesPosterThumbhash
                    content.posterUrl != null -> content.posterThumbhash
                    else -> content.backdropThumbhash
                },
                mediaType = item.type,
                progress = item.progressFraction(),
                modifier = Modifier.width(posterWidth).fillMaxHeight(),
            )
            TvSpotlightCopy(
                content = content,
                modifier = Modifier.weight(1f).padding(end = 6.dp),
                playAction = playAction,
                detailLine = detailLine,
                playActionModifier = playActionModifier,
            )
        }
    }
}
