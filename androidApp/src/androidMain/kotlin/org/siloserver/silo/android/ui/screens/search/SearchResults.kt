package org.siloserver.silo.android.ui.screens.search

import org.siloserver.silo.viewmodel.DetailSeeds
import org.siloserver.silo.common.i18n.LocaleFormat
import org.siloserver.silo.model.catalog.seriesHeroBackdrop
import org.siloserver.silo.common.cards.LocalEpisodeSpoilerPrefs
import org.siloserver.silo.model.settings.EpisodeSpoilers

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.siloserver.silo.android.ui.components.BoxSetCard
import org.siloserver.silo.android.ui.components.MediaCard
import org.siloserver.silo.android.ui.components.MediaGridDefaults
import org.siloserver.silo.android.ui.components.cardCaption
import org.siloserver.silo.android.ui.components.rememberBrowseItemCardActions
import org.siloserver.silo.common.ui.components.DeferImagePresentationWhileScrolling
import org.siloserver.silo.model.catalog.BrowseItem
import org.siloserver.silo.model.catalog.CatalogBoxSet
import org.siloserver.silo.model.catalog.Person
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import kotlinx.coroutines.flow.first
import org.siloserver.silo.common.R as CommonR

private const val RequestFooterKey = "search-request-footer"

/**
 * Displays search results in a vertical grid of media cards.
 *
 * Supports infinite scroll to load additional results.
 *
 * @param results The search result items to display.
 * @param boxSets Box sets matching the query, shown first, in the grid's own columns.
 * @param people Cast and crew matching the query, shown above the titles.
 * @param total Total number of matching results.
 * @param isSearching Whether a search request is in flight.
 * @param hasMore Whether more results are available.
 * @param onItemClick Callback with content ID when a result card is tapped.
 * @param onPersonClick Callback with person ID when a person is tapped.
 * @param onLoadMore Callback to load the next page of results.
 * @param modifier Compose modifier.
 */
@Composable
fun SearchResults(
    results: List<BrowseItem>,
    boxSets: List<CatalogBoxSet> = emptyList(),
    people: List<Person>,
    total: Int,
    totalExact: Boolean = true,
    isSearching: Boolean,
    hasMore: Boolean,
    onItemClick: (String) -> Unit,
    onBoxSetClick: (CatalogBoxSet) -> Unit = {},
    onPersonClick: (Long) -> Unit,
    onLoadMore: () -> Unit,
    modifier: Modifier = Modifier,
    bottomContentInset: Dp = 0.dp,
    footer: (@Composable () -> Unit)? = null,
    header: (@Composable () -> Unit)? = null,
    showJumpToRequests: Boolean = false,
) {
    val gridState = rememberLazyGridState()
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    var jumpToRequests by remember { mutableStateOf(false) }
    val requestFooterVisible by remember {
        derivedStateOf {
            val layout = gridState.layoutInfo
            layout.visibleItemsInfo.any {
                it.key == RequestFooterKey && it.offset.y + it.size.height <= layout.viewportEndOffset
            }
        }
    }
    val canJumpToRequests = showJumpToRequests && footer != null && !isSearching
    val showRequestButton = canJumpToRequests && !requestFooterVisible

    LaunchedEffect(canJumpToRequests, jumpToRequests) {
        if (!jumpToRequests) return@LaunchedEffect
        try {
            if (!canJumpToRequests) return@LaunchedEffect
            // The request footer is the last item once the library search settles.
            gridState.animateScrollToItem(gridState.layoutInfo.totalItemsCount - 1)
            // Loading another library page here would insert titles above the footer
            // and move the section away again. Resume pagination on the next scroll.
            snapshotFlow { gridState.isScrollInProgress }.first { it }
        } finally {
            jumpToRequests = false
        }
    }

    // Scrolling the results is a clear signal the user is done typing: get the
    // keyboard out of the way so more of the grid is visible.
    LaunchedEffect(gridState.isScrollInProgress) {
        if (gridState.isScrollInProgress) {
            keyboardController?.hide()
            focusManager.clearFocus()
        }
    }

    // Trigger load more when scrolled near bottom. Keyed on the flags: a
    // keyless remember would freeze their first-composition values inside the
    // derived lambda (they are plain params, not snapshot state).
    val shouldLoadMore by remember(hasMore, isSearching) {
        derivedStateOf {
            val lastVisible = gridState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0
            val totalItems = gridState.layoutInfo.totalItemsCount
            hasMore && !isSearching && lastVisible >= totalItems - 6
        }
    }

    LaunchedEffect(shouldLoadMore, jumpToRequests) {
        if (shouldLoadMore && !jumpToRequests) onLoadMore()
    }

    val gridCellMinWidth = MediaGridDefaults.scaledPosterGridMinWidth
    DeferImagePresentationWhileScrolling(gridState) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(gridCellMinWidth),
        state = gridState,
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp + bottomContentInset),
        horizontalArrangement = Arrangement.spacedBy(MediaGridDefaults.PosterGridHorizontalSpacing),
        verticalArrangement = Arrangement.spacedBy(MediaGridDefaults.PosterGridVerticalSpacing),
        modifier = modifier,
    ) {
        if (header != null) {
            item(span = { GridItemSpan(maxLineSpan) }, contentType = "search-header") {
                header()
            }
        }
        if (boxSets.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }, contentType = "search-section-title") {
                Text(
                    text = stringResource(CommonR.string.search_boxSets),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 2.dp, vertical = 4.dp),
                )
            }
            // One collection can come from two libraries; each opens its own.
            items(
                items = boxSets,
                key = { "box-set:${it.libraryId}:${it.id}" },
                contentType = { "search-box-set" },
            ) { boxSet ->
                BoxSetCard(
                    boxSet = boxSet,
                    onClick = { onBoxSetClick(boxSet) },
                    width = gridCellMinWidth,
                )
            }
        }

        if (people.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }, contentType = "search-people") {
                SearchPeopleRow(
                    people = people,
                    onPersonClick = onPersonClick,
                    modifier = Modifier.padding(horizontal = 2.dp, vertical = 4.dp),
                )
            }
        }

        // A people- or collections-only answer has no titles to count.
        val showResultCount = results.isNotEmpty() || (people.isEmpty() && boxSets.isEmpty())
        if (showResultCount || showRequestButton) {
            item(span = { GridItemSpan(maxLineSpan) }, contentType = "search-result-count") {
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
                    horizontalArrangement = if (showResultCount) Arrangement.SpaceBetween else Arrangement.End,
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    if (showResultCount) {
                        Text(
                            text = if (totalExact) {
                                pluralStringResource(CommonR.plurals.search_result, total, total)
                            } else {
                                pluralStringResource(CommonR.plurals.search_resultAbout, total, total, LocaleFormat.integer(total))
                            },
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(end = 8.dp, top = 4.dp, bottom = 4.dp),
                        )
                    }
                    if (showRequestButton) {
                        TextButton(
                            onClick = { jumpToRequests = true },
                            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp),
                        ) {
                            Text(
                                text = stringResource(CommonR.string.silora_search_jump_to_requests),
                                style = MaterialTheme.typography.labelMedium,
                            )
                            Spacer(Modifier.width(4.dp))
                            Icon(Icons.Filled.ArrowDownward, contentDescription = null, modifier = Modifier.size(16.dp))
                        }
                    }
                }
            }
        }

        items(
            items = results,
            key = { it.contentId },
            contentType = { item -> item.type },
        ) { item ->
            val (actions, userState, positionSeconds) = rememberBrowseItemCardActions(item)
            val spoilerPrefs = LocalEpisodeSpoilerPrefs.current
            val hideArtwork = EpisodeSpoilers.hidesBrowseArtwork(item, spoilerPrefs, userState.played, positionSeconds = positionSeconds)
            // An episode opens on its series page: hand off the series
            // backdrop when the card carries it. It is never a still.
            val seriesBackdrop = item.seriesHeroBackdrop()
            val hideDetailArtwork = seriesBackdrop == null &&
                EpisodeSpoilers.hidesBrowseArtwork(item, spoilerPrefs, userState.played, selectBackdrop = true, positionSeconds = positionSeconds)
            val caption = item.cardCaption()
            MediaCard(
                hideArtwork = hideArtwork,
                hideDetailArtwork = hideDetailArtwork,
                title = caption.title,
                posterUrl = item.posterUrl,
                posterThumbhash = item.posterThumbhash,
                detailBackdropUrl = seriesBackdrop?.url ?: item.backdropUrl,
                detailBackdropThumbhash = if (seriesBackdrop != null) seriesBackdrop.thumbhash else item.backdropThumbhash,
                subtitle = caption.episode ?: caption.years,
                subtitleMaxLines = if (caption.episode != null) 1 else Int.MAX_VALUE,
                type = item.type,
                userState = userState,
                onClick = {
                    DetailSeeds.offer(item)
                    onItemClick(item.contentId)
                },
                width = gridCellMinWidth,
                overlay = org.siloserver.silo.overlays.OverlayDataExtractor.fromBrowseItem(item),
                actions = actions,
            )
        }

        if (footer != null) {
            item(key = RequestFooterKey, span = { GridItemSpan(maxLineSpan) }, contentType = "search-footer") {
                footer()
            }
        }

        // Loading indicator
        if (isSearching && results.isNotEmpty()) {
            item(span = { GridItemSpan(maxLineSpan) }, contentType = "search-loading") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator(
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
    }
}
