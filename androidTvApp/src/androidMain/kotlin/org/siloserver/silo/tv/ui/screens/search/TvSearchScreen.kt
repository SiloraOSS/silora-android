package org.siloserver.silo.tv.ui.screens.search

import androidx.compose.ui.platform.LocalLayoutDirection
import org.siloserver.silo.common.i18n.LocaleFormat
import org.siloserver.silo.common.i18n.UiText
import org.siloserver.silo.common.i18n.text
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Icon as M3Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.snapshotFlow
import org.siloserver.silo.common.requests.rememberRequestRouter
import org.siloserver.silo.tv.ui.focus.TvReturnTarget
import org.siloserver.silo.tv.ui.focus.TvReturnTargetSaver
import org.siloserver.silo.tv.ui.focus.TvReturnRelocation
import org.siloserver.silo.tv.ui.focus.TvReturnResolution
import org.siloserver.silo.tv.ui.focus.resolveTvReturnTarget
import org.siloserver.silo.tv.ui.focus.TvFocusAcquisitionBudgetMillis
import org.siloserver.silo.tv.ui.focus.TvObservedFocusResult
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import org.siloserver.silo.tv.ui.focus.requestFocusUntilObserved
import org.siloserver.silo.tv.ui.focus.claimFocusOrReport
import org.siloserver.silo.tv.ui.focus.TvFrameRelocationMaxAttempts
import org.siloserver.silo.tv.ui.focus.TvContentInitialFocusMaxAttempts
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.graphics.Color
import androidx.activity.compose.BackHandler
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.siloserver.silo.tv.data.preferences.TvSearchKeyboardStore
import org.siloserver.silo.tv.data.preferences.TvSearchKeyboardMode
import kotlinx.coroutines.awaitCancellation
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Button
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import org.siloserver.silo.model.catalog.BrowseItem
import org.siloserver.silo.common.requests.RequestSearchPreferences
import org.siloserver.silo.common.search.RecentSearchesStore
import org.siloserver.silo.model.feature.RequestsFeatureStore
import org.siloserver.silo.model.request.RequestMediaResult
import org.siloserver.silo.model.request.RequestMediaType
import org.siloserver.silo.model.request.withoutLibraryTitles
import org.siloserver.silo.tv.ui.components.TvHideStockImeOnDispose
import org.siloserver.silo.tv.ui.components.TvCatalogGrid
import org.siloserver.silo.tv.ui.components.TvFilterChip
import org.siloserver.silo.tv.ui.components.TvHeroToggleIconButton
import org.siloserver.silo.tv.ui.components.TvSectionHeader
import org.siloserver.silo.tv.ui.components.tvOutlinedTextFieldColors
import org.siloserver.silo.tv.ui.screens.requests.TvRequestCard
import org.siloserver.silo.tv.ui.screens.requests.filterTvRequestResults
import org.siloserver.silo.tv.ui.shell.ReportGridMenuScroll
import org.siloserver.silo.tv.ui.shell.TvTopMenuLayout
import org.siloserver.silo.tv.ui.theme.ElevatedSurface
import org.siloserver.silo.tv.ui.theme.Spacing
import org.siloserver.silo.tv.ui.theme.inLayout
import org.siloserver.silo.viewmodel.RequestSearchViewModel
import kotlinx.coroutines.delay
import org.koin.compose.koinInject
import org.siloserver.silo.common.ui.OnViewerAccessChanged
import org.siloserver.silo.network.AccessChangeSignals
import org.koin.compose.viewmodel.koinViewModel
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.res.pluralStringResource
import org.siloserver.silo.common.R as CommonR
import androidx.annotation.StringRes
import org.siloserver.silo.common.i18n.stringResourceWithNames

internal fun shouldFocusSearchField(
    hasEnteredSearch: Boolean,
    hasResults: Boolean,
    explicitFieldRequest: Boolean,
): Boolean = explicitFieldRequest || (!hasEnteredSearch && !hasResults)

@OptIn(
    ExperimentalTvMaterial3Api::class,
    kotlinx.coroutines.ExperimentalCoroutinesApi::class,
    ExperimentalLayoutApi::class,
    ExperimentalComposeUiApi::class,
)
@Composable
fun TvSearchScreen(
    onResultClick: (BrowseItem) -> Unit,
    onOpenRequestDetail: (mediaType: String, tmdbId: Int) -> Unit,
    onOpenLibraryItem: (contentId: String) -> Unit,
    onOpenPersonDetail: (personId: Long) -> Unit,
    onMenuHiddenFraction: (Float) -> Unit,
    searchFieldFocusRequester: FocusRequester? = null,
    searchEntryRequest: Int = 0,
    backToSearchFieldRequest: Int = 0,
    onSearchFieldFocusChanged: (Boolean) -> Unit = {},
    onInputOverlayChanged: (Boolean) -> Unit = {},
    viewModel: TvSearchViewModel = koinViewModel(),
    requestSearchViewModel: RequestSearchViewModel = koinViewModel(),
) {
    val state by viewModel.uiState.collectAsState()
    val keyboardStore: TvSearchKeyboardStore = koinInject()
    val keyboardMode by keyboardStore.mode.collectAsState(initial = keyboardStore.currentMode)
    val autoOpenKeyboard by keyboardStore.autoOpenKeyboard.collectAsState(initial = keyboardStore.currentAutoOpenKeyboard)
    var inputValue by rememberSaveable(stateSaver = TextFieldValue.Saver) {
        mutableStateOf(TextFieldValue(state.query, TextRange(state.query.length)))
    }
    LaunchedEffect(state.query) {
        if (inputValue.text != state.query) inputValue = TextFieldValue(state.query, TextRange(state.query.length))
    }
    fun updateInput(value: TextFieldValue) {
        inputValue = limitTvSearchInput(value)
        if (viewModel.uiState.value.query != inputValue.text) viewModel.onQueryChanged(inputValue.text)
    }
    OnViewerAccessChanged(koinInject<AccessChangeSignals>(), viewModel.accessChanges) { viewModel.refreshForAccessChange() }
    val requestState by requestSearchViewModel.uiState.collectAsState()
    val requestsFeatureStore: RequestsFeatureStore = koinInject()
    val requestsEnabled by requestsFeatureStore.isEnabled.collectAsState()
    val requestPreferences: RequestSearchPreferences = koinInject()
    val requestsFirst by requestPreferences.requestsFirst.collectAsState(initial = requestPreferences.isRequestsFirst())
    val recentSearchesStore: RecentSearchesStore = koinInject()
    val recentSearches by recentSearchesStore.recent.collectAsState(initial = recentSearchesStore.current())
    val showRecentSearches = state.query.isBlank() && recentSearches.isNotEmpty()
    val firstRecentSearchFocusRequester = remember { FocusRequester() }
    val firstResultFocusRequester = remember { FocusRequester() }
    val firstRequestResultFocusRequester = remember { FocusRequester() }
    val firstPersonFocusRequester = remember { FocusRequester() }
    val peopleRowEntryFocusRequester = remember { FocusRequester() }
    // One requester per section, addressed by index rather than pinned to the
    // first card. The two sections are separate focus containers, so a single
    // shared requester could not name a position in both.
    val restoreCatalogFocusRequester = remember { FocusRequester() }
    val restoreRequestFocusRequester = remember { FocusRequester() }
    val restorePeopleFocusRequester = remember { FocusRequester() }

    // Search is a root tab, like Calendar: "a target exists" cannot mean
    // "returning", because browsing a result and re-selecting Search would look
    // identical. The click is the signal, the lifecycle says when.
    var returnTarget by rememberSaveable(stateSaver = TvReturnTargetSaver) {
        mutableStateOf<TvReturnTarget?>(null)
    }
    var returnPending by rememberSaveable { mutableStateOf(false) }
    // One refresh per return, and a hard ceiling on how many times a return may
    // stand down waiting for content. Both exist because this effect is keyed
    // on state its own body changes.
    var returnRefreshed by rememberSaveable { mutableStateOf(false) }
    var returnStandDowns by remember { mutableIntStateOf(0) }
    var resumeGeneration by remember { mutableIntStateOf(0) }
    TvSearchResumeSignal { resumeGeneration++ }
    var focusedReturnItemId by remember { mutableStateOf<String?>(null) }
    var restoreCatalogIndex by remember { mutableIntStateOf(-1) }
    var restoreRequestIndex by remember { mutableIntStateOf(-1) }
    var restorePeopleIndex by remember { mutableIntStateOf(-1) }

    var pendingSearchFocus by remember { mutableStateOf(false) }
    var scrollHeaderIntoView by remember { mutableIntStateOf(0) }


    val recordReturn: (String, String, Int, Int) -> Unit = { sectionId, itemId, sectionIndex, itemIndex ->
        recentSearchesStore.record(viewModel.uiState.value.query)
        returnPending = true
        returnRefreshed = false
        returnStandDowns = 0
        // Consumed, not deferred. Merely holding the submit handoff back until
        // the return finishes means it becomes eligible the moment restoration
        // clears returnPending — and then steals focus off the card that was
        // just restored. Opening something ends that handoff's claim outright.
        pendingSearchFocus = false
        returnTarget = TvReturnTarget(
            sectionId = sectionId,
            itemId = itemId,
            sectionIndex = sectionIndex,
            itemIndex = itemIndex,
        )
    }
    val feedbackActionFocusRequester = remember { FocusRequester() }
    val firstFilterChipFocusRequester = remember { FocusRequester() }
    val internalSearchFieldFocusRequester = remember { FocusRequester() }
    val searchGridState = rememberLazyGridState()
    ReportGridMenuScroll(searchGridState, onMenuHiddenFraction)
    val requestResultsRowState = rememberLazyListState()
    val activeSearchFieldFocusRequester = searchFieldFocusRequester ?: internalSearchFieldFocusRequester
    val keyboardController = LocalSoftwareKeyboardController.current
    val firstKeyboardKeyFocusRequester = remember { FocusRequester() }
    var hasEnteredSearch by rememberSaveable { mutableStateOf(false) }
    var lastSearchEntryRequest by rememberSaveable { mutableIntStateOf(0) }
    var keyboardState by remember { mutableStateOf(TvSearchKeyboardState()) }
    val isKeyboardOpen = keyboardState.keyboardOpen
    val appKeyboardOpen = isKeyboardOpen && keyboardMode == TvSearchKeyboardMode.App
    val setKeyboardOpen: (Boolean) -> Unit = { keyboardState = TvSearchKeyboardState(keyboardOpen = it) }

    // Back pressed while the keyboard is up goes to the IME, not to this
    // screen: the IME hides itself and consumes the key, so the BackHandler
    // below never runs. Left alone, the field stayed editable after that Back,
    // the text field swallowed D-pad Down as a caret move, and the viewer was
    // stuck on the field. Follow the real IME instead: once it has appeared
    // and then goes away, the field is closed, whatever closed it.
    val imeVisible = WindowInsets.isImeVisible
    LaunchedEffect(imeVisible, isKeyboardOpen, keyboardMode) {
        if (keyboardMode == TvSearchKeyboardMode.System) {
            keyboardState = keyboardState.onImeVisibilityChanged(imeVisible)
        }
    }
    LaunchedEffect(keyboardMode) {
        setKeyboardOpen(false)
        keyboardController?.hide()
    }

    // Back closes the keyboard rather than leaving the screen.
    //
    // Without this, Back from a raised keyboard fell through to the shell and
    // popped Search entirely — so the only way to put the keyboard away was
    // also the way out, and anyone reaching for the mic lost the screen instead.
    BackHandler(enabled = isKeyboardOpen) {
        setKeyboardOpen(false)
        keyboardController?.hide()
        // Back from a raised keyboard must answer synchronously, so this is the
        // single-shot claim; losing it silently would strand the viewer with
        // the keyboard gone and nothing focused.
        activeSearchFieldFocusRequester.claimFocusOrReport(
            target = "search_field",
            action = "keyboard_dismissed",
        )
    }
    // Which REGION holds focus. A screen-wide flag cannot answer the question
    // these claims actually ask. requestFocusUntilObserved tests isFocused()
    // before it ever calls requestFocus, so "something on the search screen has
    // focus" made every claim below a no-op the moment the screen owned focus
    // at all — which is always, once you are on it. Back from a result never
    // returned to the field, and a submitted search never handed you its
    // results, because in both cases the flag was already true.
    var focusedRegion by remember { mutableStateOf<TvSearchFocusRegion?>(null) }
    val setFocusedRegion: (TvSearchFocusRegion, Boolean) -> Unit = { region, focused ->
        if (focused) {
            focusedRegion = region
        } else if (focusedRegion == region) {
            focusedRegion = null
        }
    }
    val requestMediaType = state.mediaType.toRequestMediaType()
    val matchingRequestResults = requestState.results
        .filterTvRequestResults()
        .filter { state.mediaType.allowsRequestResult(it) }
        .filter { state.showAudiobooks || it.mediaType != RequestMediaType.Audiobook }
    val visibleRequestResults = matchingRequestResults.withoutLibraryTitles()
    // Every match is already in the library results, so there is nothing to say here.
    val onlyLibraryRequestMatches = matchingRequestResults.isNotEmpty() && visibleRequestResults.isEmpty()
    val canSearchRequests = requestsEnabled && state.query.trim().length >= 2
    val shouldShowRequestSection = canSearchRequests &&
        (visibleRequestResults.isNotEmpty() ||
            requestState.isLoading ||
            requestState.error != null ||
            (requestState.hasSubmittedQuery && !onlyLibraryRequestMatches))
    val requestSectionFirst = requestsFirst && shouldShowRequestSection
    val requestSearchSettled = !canSearchRequests ||
        (requestState.hasSubmittedQuery && requestState.submittedQuery == state.query.trim() &&
            requestState.mediaType == requestMediaType && !requestState.isLoading)
    val requestSectionGridIndex = remember(requestSectionFirst, state.items) {
        if (requestSectionFirst) {
            1
        } else {
            // Header, then the deduplicated library grid (or its empty state).
            1 + state.items.distinctBy { it.contentId }.size.coerceAtLeast(1)
        }
    }
    val jumpTargetId = visibleRequestResults.firstOrNull()
        ?.takeIf { shouldShowRequestSection && !requestSectionFirst && requestSearchSettled }
        ?.let { tvSearchRequestItemId(it.mediaType, it.tmdbId) }
    var jumpToRequests by remember(state.query, requestMediaType, jumpTargetId) { mutableStateOf(false) }
    fun submitCurrentSearch() {
        setKeyboardOpen(false)
        keyboardController?.hide()
        pendingSearchFocus = true
        val query = viewModel.uiState.value.query.trim()
        recentSearchesStore.record(query)
        if (requestsEnabled && query.length >= 2) {
            requestSearchViewModel.onMediaTypeChanged(requestMediaType)
            requestSearchViewModel.onQueryChanged(query)
            requestSearchViewModel.search()
        }
        viewModel.submitSearch()
    }
    var voiceUnavailable by remember { mutableStateOf(false) }
    val voiceSearch = rememberTvVoiceSearch(
        prompt = stringResource(CommonR.string.search_voicePromptTv),
        onResult = { spoken ->
            val query = spoken.take(TV_SEARCH_QUERY_MAX_LENGTH)
            voiceUnavailable = false
            updateInput(TextFieldValue(query, TextRange(query.length)))
            submitCurrentSearch()
        },
        onUnavailable = { voiceUnavailable = true },
    )
    fun startVoiceSearch() {
        pendingSearchFocus = false
        setKeyboardOpen(false)
        keyboardController?.hide()
        voiceSearch.start()
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    val reportInputOverlay by rememberUpdatedState(onInputOverlayChanged)
    LaunchedEffect(appKeyboardOpen) {
        reportInputOverlay(appKeyboardOpen)
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP || event == Lifecycle.Event.ON_PAUSE) {
                setKeyboardOpen(false)
                keyboardController?.hide()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            reportInputOverlay(false)
        }
    }
    // Match the displayed section order when moving down from the filters.
    val firstContentFocusRequester = when {
        showRecentSearches -> firstRecentSearchFocusRequester
        requestSectionFirst && visibleRequestResults.isNotEmpty() -> firstRequestResultFocusRequester
        state.people.isNotEmpty() -> peopleRowEntryFocusRequester
        state.items.isNotEmpty() -> firstResultFocusRequester
        state.error != null -> feedbackActionFocusRequester
        visibleRequestResults.isNotEmpty() -> firstRequestResultFocusRequester
        else -> null
    }

    LaunchedEffect(requestsEnabled, state.query, requestMediaType) {
        val query = state.query.trim()
        if (!requestsEnabled || query.length < 2) {
            requestSearchViewModel.onQueryChanged("")
            return@LaunchedEffect
        }
        // Same query as the view model already answered. This effect re-runs on
        // every re-entry, a Back out of a request detail included — and there
        // the results are BOTH still on screen and genuinely stale, because
        // creating a request in the detail changes the status these cards show.
        //
        // So refresh rather than skip, and refresh in place rather than through
        // the ordinary path, which blanks the row before refetching: a viewer
        // would watch it empty and refill, and a return restoration would lose
        // the card it was aiming at partway through.
        // An identical request search already in flight is answered here too:
        // voice submits immediately, before this query-change effect runs.
        val alreadyAnswered = requestState.submittedQuery == query &&
            requestState.mediaType == requestMediaType &&
            requestState.error == null
        // Nothing to do: the answer on screen is for this exact query. Staleness
        // after a return is handled by the restoration effect, which is the only
        // place that knows a return happened — this effect is keyed on the query
        // and cannot tell a re-entry from a recomposition.
        if (alreadyAnswered) return@LaunchedEffect
        delay(300)
        requestSearchViewModel.onMediaTypeChanged(requestMediaType)
        requestSearchViewModel.onQueryChanged(query)
        requestSearchViewModel.search()
    }

    LaunchedEffect(activeSearchFieldFocusRequester) {
        val hasResults = state.items.isNotEmpty() || visibleRequestResults.isNotEmpty()
        if (shouldFocusSearchField(hasEnteredSearch, hasResults, explicitFieldRequest = false)) {
            requestFocusUntilObserved(
                maxAttempts = TvContentInitialFocusMaxAttempts,
                awaitAttempt = { withFrameNanos { } },
                requestFocus = activeSearchFieldFocusRequester::requestFocus,
                isFocused = { focusedRegion == TvSearchFocusRegion.Field },
            )
        }
        hasEnteredSearch = true
    }
    // Only selecting Search opens the keyboard automatically. Consume the
    // shell's request so Back from a detail or a dismissed keyboard cannot
    // reopen it when this screen is restored.
    LaunchedEffect(searchEntryRequest) {
        if (searchEntryRequest <= lastSearchEntryRequest) return@LaunchedEffect
        lastSearchEntryRequest = searchEntryRequest
        if (!autoOpenKeyboard) return@LaunchedEffect
        pendingSearchFocus = false
        returnPending = false
        returnTarget = null
        searchGridState.scrollToItem(0)
        requestFocusUntilObserved(
            maxAttempts = TvContentInitialFocusMaxAttempts,
            awaitAttempt = { withFrameNanos { } },
            requestFocus = activeSearchFieldFocusRequester::requestFocus,
            isFocused = { focusedRegion == TvSearchFocusRegion.Field },
        )
        if (focusedRegion == TvSearchFocusRegion.Field) setKeyboardOpen(true)
    }
    // Return restoration. Deliberately separate from the pendingSearchFocus
    // handoff above: that one belongs to an explicit search submission, and
    // this screen goes out of its way NOT to jump focus when results merely
    // appear, because doing so yanks the viewer out of text entry mid-query.
    // A return is the one case where moving focus onto a result is what was
    // asked for.
    LaunchedEffect(
        resumeGeneration,
        state.isLoading,
        state.isLoadingMore,
        state.items,
        state.people,
        state.isLoadingPeople,
        visibleRequestResults,
        requestSearchSettled,
    ) {
        // Deliberately NOT gated on requestSearchSettled. A catalog return has
        // no reason to wait for the request row, and a request return is held
        // by the section's own completeness below — which is what makes that
        // flag mean something instead of being unreachable.
        if (!returnPending || state.isLoading) return@LaunchedEffect

        // Opening a request detail can create a request, which changes the
        // status these cards show — so a return is exactly when this row is
        // stale, and it is stale whether or not the screen stayed composed.
        // In place, so the cards a restoration is aiming at stay put.
        //
        // ONCE per return. Refreshing flips requestSearchSettled, which is a
        // key of this very effect, so an unguarded call relaunches the effect
        // and refreshes again — forever, whenever resolution does not finish
        // on the first pass.
        //
        // Skipped while an error is showing: there the query-keyed effect owns
        // recovery and runs a full search, and two refetches racing would have
        // one cancel the other and blank the row underneath the restoration.
        if (!returnRefreshed &&
            canSearchRequests &&
            requestState.hasSubmittedQuery &&
            !requestState.isLoading &&
            requestState.error == null
        ) {
            returnRefreshed = true
            requestSearchViewModel.refreshInPlace()
            // A request card must be resolved against the REFRESHED row.
            // Preserved results still contain it, so it would otherwise match
            // Exact, take focus and disarm before the response lands — and if
            // that response drops the card, focus goes with it. Incomplete
            // only yields Pending when the target is ABSENT, so completeness
            // alone does not hold this back. A catalog target is unaffected by
            // the request row and carries on immediately.
            if (returnTarget?.sectionId == TvSearchRequestSectionId) return@LaunchedEffect
        }
        // The same holds on the relaunch the refresh itself triggers: until the
        // response lands, the preserved row can still hold a card it drops (a
        // title that reached the library leaves this row). Leaving the row out
        // makes the target absent while incomplete, so it waits as Pending
        // under the usual bounds instead of matching Exact.
        val awaitingRequestRefresh = returnRefreshed &&
            requestState.isLoading &&
            returnTarget?.sectionId == TvSearchRequestSectionId

        val sections = tvSearchReturnSections(
            catalogItems = state.items,
            requestResults = if (awaitingRequestRefresh) emptyList() else visibleRequestResults,
            // More pages can still arrive, so a target beyond the loaded
            // results is not yet absent.
            catalogComplete = !state.hasMore,
            requestsComplete = requestSearchSettled,
            people = state.people,
            peopleComplete = !state.isLoadingPeople,
        )
        fun resolve(final: Boolean) = resolveTvReturnTarget(
            target = returnTarget,
            sections = sections,
            // A library item and a requestable title are different things even
            // when they are the same film, and namespacing already means an id
            // cannot appear in the other section. Following would only buy
            // pointless waits.
            relocation = TvReturnRelocation.SameSectionOnly,
            treatAbsenceAsFinal = final,
        )

        var resolution = resolve(final = false)
        if (resolution is TvReturnResolution.Pending) {
            // Not loaded yet is not the same as not there, and consuming the
            // target on the difference loses a return that was about to become
            // possible. Search does not page TOWARD a target the way the flat
            // surfaces do, but work already in flight deserves the wait.
            //
            // If content arrives first this coroutine is cancelled and the
            // effect re-resolves against it, which is the outcome we want; the
            // delay only elapses when nothing came.
            delay(TvSearchReturnPendingBudgetMillis)
            // Still fetching. Standing down WITHOUT consuming is the safe move:
            // a timer expiring is not evidence that nothing is coming, and no
            // latency figure would make it one. This effect is keyed on the
            // very signals that change when the fetch lands, so it re-runs and
            // resolves properly then.
            //
            // Bounded all the same. A fetch that never completes would
            // otherwise leave the screen armed for good, and an armed return
            // keeps suppressing the explicit-submit handoff — so the failure
            // would outlive the return and quietly break ordinary searching.
            if (requestState.isLoading || state.isLoadingMore || state.isLoadingPeople) {
                val settled = withTimeoutOrNull(TvSearchReturnInFlightBudgetMillis) {
                    snapshotFlow { requestState.isLoading || state.isLoadingMore || state.isLoadingPeople }
                        .first { !it }
                } != null
                returnStandDowns++
                // Absolute, not per-attempt. A timeout that restarts with the
                // effect bounds one stuck fetch and nothing else — a sequence
                // of quick successful ones would keep re-arming it while the
                // return never resolved and went on suppressing the ordinary
                // submit handoff.
                if (!settled || returnStandDowns >= TvSearchReturnMaxStandDowns) {
                    returnTarget = null
                    returnPending = false
                }
                return@LaunchedEffect
            }
            resolution = resolve(final = true)
        }
        val located = resolution as? TvReturnResolution.Located

        if (located == null) {
            returnTarget = null
            returnPending = false
            return@LaunchedEffect
        }

        // The grid restores its viewport on Back. Only reposition it when the
        // resolved target is outside that viewport (for example after a refresh).
        suspend fun revealReturnItem(index: Int) {
            val layout = snapshotFlow { searchGridState.layoutInfo }.first { it.totalItemsCount > 0 }
            if (layout.visibleItemsInfo.none { it.index == index }) searchGridState.scrollToItem(index)
        }

        // Observed on the CARD, not the region. A return is a claim on one
        // specific item, so "some result has focus" is the same too-coarse test
        // this file just removed everywhere else: any already-focused card in
        // the region satisfied it and the saved card was never requested, which
        // is precisely the case a return exists to serve.
        when (located.sectionId) {
            TvSearchCatalogSectionId -> {
                restoreCatalogIndex = located.itemIndex
                revealReturnItem(located.itemIndex + 1 + if (requestSectionFirst) 1 else 0)
                requestFocusUntilObserved(
                    maxAttempts = TvFrameRelocationMaxAttempts,
                    awaitAttempt = { androidx.compose.runtime.withFrameNanos { } },
                    requestFocus = restoreCatalogFocusRequester::requestFocus,
                    isFocused = { focusedReturnItemId == located.itemId },
                )
            }
            TvSearchPeopleSectionId -> {
                restorePeopleIndex = located.itemIndex
                // Requests-first moves people below the header with the request row.
                revealReturnItem(if (requestSectionFirst) 1 else 0)
                requestFocusUntilObserved(
                    maxAttempts = TvFrameRelocationMaxAttempts,
                    awaitAttempt = { androidx.compose.runtime.withFrameNanos { } },
                    requestFocus = restorePeopleFocusRequester::requestFocus,
                    isFocused = { focusedReturnItemId == located.itemId },
                )
            }
            TvSearchRequestSectionId -> {
                restoreRequestIndex = located.itemIndex
                revealReturnItem(requestSectionGridIndex)
                requestFocusUntilObserved(
                    maxAttempts = TvFrameRelocationMaxAttempts,
                    awaitAttempt = { androidx.compose.runtime.withFrameNanos { } },
                    requestFocus = restoreRequestFocusRequester::requestFocus,
                    isFocused = { focusedReturnItemId == located.itemId },
                )
            }
        }

        // Confirmed by watching focus hold the card, not by having asked.
        withTimeoutOrNull(TvFocusAcquisitionBudgetMillis) {
            snapshotFlow { focusedReturnItemId }
                .transformLatest { id ->
                    if (id == located.itemId) {
                        delay(TvSearchReturnSettleMillis)
                        emit(Unit)
                    }
                }
                .first()
        }

        returnTarget = null
        returnPending = false
        restoreCatalogIndex = -1
        restoreRequestIndex = -1
        restorePeopleIndex = -1
    }

    // A native keyboard must never remain over the next screen after Search exits.
    TvHideStockImeOnDispose()
    LaunchedEffect(scrollHeaderIntoView) {
        if (scrollHeaderIntoView > 0) searchGridState.animateScrollToItem(0)
    }
    LaunchedEffect(jumpToRequests, requestSectionGridIndex, jumpTargetId) {
        if (!jumpToRequests || jumpTargetId == null) return@LaunchedEffect
        val result = withTimeoutOrNull(TvFocusAcquisitionBudgetMillis) {
            searchGridState.scrollToItem(requestSectionGridIndex)
            // The row may still be scrolled to a card visited earlier.
            requestResultsRowState.scrollToItem(0)
            requestFocusUntilObserved(
                maxAttempts = TvFrameRelocationMaxAttempts,
                awaitAttempt = { withFrameNanos { } },
                requestFocus = firstRequestResultFocusRequester::requestFocus,
                isFocused = { focusedReturnItemId == jumpTargetId },
            )
        }
        if (result != TvObservedFocusResult.Focused) {
            searchGridState.scrollToItem(0)
            requestFocusUntilObserved(
                maxAttempts = TvFrameRelocationMaxAttempts,
                awaitAttempt = { withFrameNanos { } },
                requestFocus = firstFilterChipFocusRequester::requestFocus,
                isFocused = { focusedRegion == TvSearchFocusRegion.Chips },
            )
        }
        jumpToRequests = false
    }
    // The shell's counter stays raised after it is handled, and this effect
    // relaunches whenever the screen re-enters composition — a Back out of a
    // result included. Remember which request was handled so a return does not
    // replay it, scroll to the top and pull focus off the card being restored.
    var handledBackToSearchFieldRequest by rememberSaveable {
        mutableIntStateOf(backToSearchFieldRequest)
    }
    LaunchedEffect(backToSearchFieldRequest) {
        if (backToSearchFieldRequest == handledBackToSearchFieldRequest) return@LaunchedEffect
        handledBackToSearchFieldRequest = backToSearchFieldRequest
        searchGridState.animateScrollToItem(0)
        requestFocusUntilObserved(
            maxAttempts = TvFrameRelocationMaxAttempts,
            awaitAttempt = { androidx.compose.runtime.withFrameNanos { } },
            requestFocus = activeSearchFieldFocusRequester::requestFocus,
            isFocused = { focusedRegion == TvSearchFocusRegion.Field },
        )
    }
    LaunchedEffect(
        pendingSearchFocus,
        returnPending,
        state.isLoading,
        requestSearchSettled,
        state.items.size,
        state.people.size,
        state.isLoadingPeople,
        visibleRequestResults.size,
        requestsFirst,
    ) {
        if (!pendingSearchFocus || state.isLoading) return@LaunchedEffect
        // Wait for the preferred section on an explicit submission. Otherwise
        // a faster library lookup would skip the request row as it arrives.
        if ((requestsFirst || state.items.isEmpty()) && !requestSearchSettled) return@LaunchedEffect
        if (!requestSectionFirst && state.isLoadingPeople) delay(TvSearchPeopleHandoffWaitMillis)
        // A return outranks a stale submit. Submitting, walking down to a card
        // that the reset had not yet cleared, and opening it leaves this armed
        // on a retained composition — and on the way back both effects would
        // otherwise be eligible, one aiming at the restored card and the other
        // at the first result.
        if (returnPending) return@LaunchedEffect
        // With library-first ordering, keep its recovery action ahead of the
        // request footer. Requests-first instead lands on the leading row.
        val postSearchTarget = when {
            requestSectionFirst && visibleRequestResults.isNotEmpty() -> firstRequestResultFocusRequester
            state.people.isNotEmpty() -> firstPersonFocusRequester
            state.items.isNotEmpty() -> firstResultFocusRequester
            state.error != null -> feedbackActionFocusRequester
            visibleRequestResults.isNotEmpty() -> firstRequestResultFocusRequester
            else -> firstFilterChipFocusRequester
        }
        val postSearchRegion = when {
            requestSectionFirst && visibleRequestResults.isNotEmpty() -> TvSearchFocusRegion.RequestResults
            state.people.isNotEmpty() -> TvSearchFocusRegion.People
            state.items.isNotEmpty() -> TvSearchFocusRegion.CatalogResults
            state.error != null -> TvSearchFocusRegion.Feedback
            visibleRequestResults.isNotEmpty() -> TvSearchFocusRegion.RequestResults
            else -> TvSearchFocusRegion.Chips
        }
        requestFocusUntilObserved(
            maxAttempts = TvContentInitialFocusMaxAttempts,
            awaitAttempt = { withFrameNanos { } },
            requestFocus = postSearchTarget::requestFocus,
            isFocused = { focusedRegion == postSearchRegion },
        )
        // Consumed AFTER the attempt, not before. This effect is keyed on the
        // flag, so clearing it first relaunched the effect and cancelled the
        // request at its first frame await — the handoff never actually ran.
        // While it is in flight a key change (a page landing) simply retries;
        // recordReturn still clears it outright when a card is opened.
        pendingSearchFocus = false
    }
    // Note: we deliberately do NOT auto-jump focus to the first result when
    // it appears. Doing so during the debounced as-you-type search yanks
    // focus out of text entry mid-keystroke. Instead, the explicit
    // focusProperties wired below give the user three reliable handoffs:
    //   • search field —DOWN→ first chip
    //   • first chip   —DOWN→ first card (when results exist)
    //   • first card   —UP→   first chip
    // Only an explicit Search submission hands focus to the results.

    @Composable
    fun PeopleRow() {
        TvSearchPeopleRow(
            people = state.people,
            firstItemFocusRequester = firstPersonFocusRequester,
            entryFocusRequester = peopleRowEntryFocusRequester,
            restoreItemIndex = restorePeopleIndex,
            restoreItemFocusRequester = restorePeopleFocusRequester,
            // Follow the chosen section order. Spatial DOWN finds the catalog
            // card beneath this person when the grid has titles.
            cardModifier = Modifier.focusProperties {
                up = if (requestSectionFirst && visibleRequestResults.isNotEmpty()) {
                    firstRequestResultFocusRequester
                } else firstFilterChipFocusRequester
                when {
                    state.items.isNotEmpty() -> Unit
                    state.error != null -> down = feedbackActionFocusRequester
                    !requestSectionFirst && visibleRequestResults.isNotEmpty() -> down = firstRequestResultFocusRequester
                }
            },
            onItemFocusChanged = { person, _, focused ->
                // Identity-guarded like the other sections.
                val id = tvSearchPersonItemId(person.id)
                if (focused) {
                    focusedReturnItemId = id
                    focusedRegion = TvSearchFocusRegion.People
                    // Only library-first keeps people in the header.
                    if (!requestSectionFirst) scrollHeaderIntoView++
                } else if (focusedReturnItemId == id) {
                    focusedReturnItemId = null
                    if (focusedRegion == TvSearchFocusRegion.People) {
                        focusedRegion = null
                    }
                }
            },
            onPersonClick = { person, index ->
                recordReturn(
                    TvSearchPeopleSectionId,
                    tvSearchPersonItemId(person.id),
                    2,
                    index,
                )
                onOpenPersonDetail(person.id)
            },
        )
    }

    @Composable
    fun RequestSection() {
        TvRequestSearchSection(
            query = state.query,
            requestsEnabled = requestsEnabled,
            isLoading = requestState.isLoading,
            error = requestState.error?.text(),
            hasSubmittedQuery = requestState.hasSubmittedQuery,
            results = visibleRequestResults,
            rowState = requestResultsRowState,
            shouldShow = shouldShowRequestSection,
            firstItemFocusRequester = firstRequestResultFocusRequester,
            restoreItemIndex = restoreRequestIndex,
            restoreItemFocusRequester = restoreRequestFocusRequester,
            onItemFocusChanged = { item, _, focused ->
                // Identity-guarded for the same reason as the catalog
                // cards above: a late false from the card that just
                // lost focus must not clear the region the new one set.
                val id = tvSearchRequestItemId(item.mediaType, item.tmdbId)
                if (focused) {
                    focusedReturnItemId = id
                    focusedRegion = TvSearchFocusRegion.RequestResults
                } else if (focusedReturnItemId == id) {
                    focusedReturnItemId = null
                    if (focusedRegion == TvSearchFocusRegion.RequestResults) {
                        focusedRegion = null
                    }
                }
            },
            onItemClicked = { item, index ->
                recordReturn(
                    TvSearchRequestSectionId,
                    tvSearchRequestItemId(item.mediaType, item.tmdbId),
                    1,
                    index,
                )
            },
            // The leading row returns UP to filters. A footer uses spatial
            // search into the library grid, whose first card may be offscreen.
            cardModifier = Modifier.focusProperties {
                when {
                    requestSectionFirst -> {
                        up = firstFilterChipFocusRequester
                        if (state.people.isNotEmpty()) down = firstPersonFocusRequester
                        else if (state.items.isEmpty() && state.error != null) down = feedbackActionFocusRequester
                    }
                    state.items.isNotEmpty() -> Unit
                    state.error != null -> up = feedbackActionFocusRequester
                    state.people.isNotEmpty() -> up = peopleRowEntryFocusRequester
                    else -> up = firstFilterChipFocusRequester
                }
            },
            onOpenRequestDetail = onOpenRequestDetail,
            onOpenLibraryItem = onOpenLibraryItem,
        )
    }

    val platformInputInterceptor = remember(keyboardMode) {
        PlatformTextInputInterceptor { request, nextHandler ->
            if (keyboardMode == TvSearchKeyboardMode.System) nextHandler.startInputMethod(request)
            else awaitCancellation()
        }
    }
    InterceptPlatformTextInput(interceptor = platformInputInterceptor) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .onPreviewKeyEvent { event ->
                // Physical typing also works while a key in the dock has focus.
                val native = event.nativeKeyEvent
                val canType = keyboardMode == TvSearchKeyboardMode.App &&
                    (appKeyboardOpen || focusedRegion == TvSearchFocusRegion.Field)
                if (!canType || native.isCtrlPressed || native.isAltPressed) return@onPreviewKeyEvent false
                val codePoint = native.unicodeChar
                val backspace = native.keyCode == android.view.KeyEvent.KEYCODE_DEL
                val printable = Character.isValidCodePoint(codePoint) && codePoint > 0 && !Character.isISOControl(codePoint)
                if (!backspace && !printable) return@onPreviewKeyEvent false
                if (native.action == android.view.KeyEvent.ACTION_DOWN) {
                    updateInput(if (backspace) deleteTvSearchText(inputValue)
                    else insertTvSearchText(inputValue, String(Character.toChars(codePoint))))
                }
                true
            },
    ) {
        TvCatalogGrid(
            items = state.items,
            // Reset searches keep the existing grid stable and report progress
            // in the pinned status line. Only pagination owns a grid spinner.
            isLoading = state.isLoadingMore,
            hasMore = state.hasMore,
            onItemClick = { },
            onBrowseItemClick = { item ->
                recordReturn(
                    TvSearchCatalogSectionId,
                    tvSearchCatalogItemId(item.contentId),
                    0,
                    state.items.indexOfFirst { it.contentId == item.contentId },
                )
                onResultClick(item)
            },
            onLoadMore = viewModel::loadMore,
            // Reaching the request footer should not itself load another library page.
            autoLoadMore = requestSectionFirst ||
                (!jumpToRequests && focusedRegion != TvSearchFocusRegion.RequestResults),
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            gridState = searchGridState,
            minCellWidth = 132.dp,
            contentPadding = PaddingValues(
                start = Spacing.safeArea,
                top = Spacing.sm,
                bottom = Spacing.xxxl,
                end = 24.dp,
            ),
            horizontalSpacing = 14.dp,
            verticalSpacing = 20.dp,
            firstItemFocusRequester = firstResultFocusRequester,
            restoreItemIndex = restoreCatalogIndex,
            restoreItemFocusRequester = restoreCatalogFocusRequester,
            onItemFocusedAtIndex = { item, _, focused ->
                // Guarded on item IDENTITY, not just the region. These callbacks
                // are per card, and Compose can deliver the newly focused card
                // before the outgoing one reports false — a bare region flag
                // would then be cleared by the card that just lost focus, right
                // after the new one set it. Recycling an outgoing item has the
                // same shape. A stale false whose id is no longer the focused
                // one is ignored here.
                val id = tvSearchCatalogItemId(item.contentId)
                if (focused) {
                    focusedReturnItemId = id
                    focusedRegion = TvSearchFocusRegion.CatalogResults
                } else if (focusedReturnItemId == id) {
                    focusedReturnItemId = null
                    if (focusedRegion == TvSearchFocusRegion.CatalogResults) {
                        focusedRegion = null
                    }
                }
            },
            // All columns in the first row enter People at its current position.
            firstRowUpFocusRequester = peopleRowEntryFocusRequester.takeIf { state.people.isNotEmpty() },
            firstItemCardModifier = Modifier.focusProperties {
                if (state.people.isEmpty()) {
                    up = if (requestSectionFirst && visibleRequestResults.isNotEmpty()) {
                        firstRequestResultFocusRequester
                    } else firstFilterChipFocusRequester
                }
            },
            header = {
                SearchStage(
                    query = state.query,
                    mediaType = state.mediaType,
                    availableMediaTypes = state.availableMediaTypes,
                    resultStatus = searchStatusText(
                        query = state.query,
                        total = state.total,
                        isSearching = state.isLoading,
                        error = state.error,
                        isPartialCount = state.mediaType == TvSearchMediaType.All && state.hasMore,
                        isEstimatedCount = !state.totalExact,
                        hasPeople = state.people.isNotEmpty(),
                    ),
                    searchFieldFocusRequester = activeSearchFieldFocusRequester,
                    firstFilterChipFocusRequester = firstFilterChipFocusRequester,
                    firstContentFocusRequester = firstContentFocusRequester,
                    onSearchFieldFocusChanged = { focused ->
                        setFocusedRegion(TvSearchFocusRegion.Field, focused)
                        if (focused && !returnPending) scrollHeaderIntoView++
                        onSearchFieldFocusChanged(focused)
                    },
                    onChipsFocusChanged = { focused ->
                        setFocusedRegion(TvSearchFocusRegion.Chips, focused)
                    },
                    inputValue = inputValue,
                    onInputChanged = ::updateInput,
                    onClearQuery = {
                        // Move focus before clearing removes the button. The
                        // selected keyboard opens for the next query.
                        pendingSearchFocus = false
                        activeSearchFieldFocusRequester.claimFocusOrReport(
                            target = "search_field",
                            action = "query_cleared",
                        )
                        updateInput(TextFieldValue(""))
                        setKeyboardOpen(true)
                    },
                    onSearch = ::submitCurrentSearch,
                    appKeyboardMode = keyboardMode == TvSearchKeyboardMode.App,
                    firstKeyboardKeyFocusRequester = firstKeyboardKeyFocusRequester,
                    voiceSearchAvailable = voiceSearch.isAvailable,
                    voiceUnavailableMessage = if (voiceUnavailable) {
                        stringResource(CommonR.string.search_voiceUnavailableTv)
                    } else {
                        null
                    },
                    onVoiceSearch = ::startVoiceSearch,
                    onMediaTypeChanged = viewModel::onMediaTypeChanged,
                    onJumpToRequests = if (jumpTargetId != null) {
                        {
                            pendingSearchFocus = false
                            setKeyboardOpen(false)
                            keyboardController?.hide()
                            jumpToRequests = true
                        }
                    } else null,
                    isKeyboardOpen = isKeyboardOpen,
                    onKeyboardOpenChanged = setKeyboardOpen,
                    peopleRow = {
                        if (showRecentSearches) {
                            TvRecentSearchesRow(
                                queries = recentSearches,
                                firstItemFocusRequester = firstRecentSearchFocusRequester,
                                upFocusRequester = firstFilterChipFocusRequester,
                                onFocusChanged = { focused ->
                                    setFocusedRegion(TvSearchFocusRegion.RecentSearches, focused)
                                },
                                onSelect = { query ->
                                    // The row leaves with the empty query, so
                                    // park focus on the filters first; the
                                    // submit handoff then moves it to results.
                                    firstFilterChipFocusRequester.claimFocusOrReport(
                                        target = "search_filter_chips",
                                        action = "recent_search_selected",
                                    )
                                    updateInput(TextFieldValue(query, TextRange(query.length)))
                                    submitCurrentSearch()
                                },
                                onClearAll = {
                                    firstFilterChipFocusRequester.claimFocusOrReport(
                                        target = "search_filter_chips",
                                        action = "recent_searches_cleared",
                                    )
                                    recentSearchesStore.clear()
                                },
                            )
                        } else if (!requestSectionFirst) {
                            PeopleRow()
                        }
                    },
                )
            },
            beforeItems = if (requestSectionFirst) {
                {
                    Column {
                        RequestSection()
                        PeopleRow()
                    }
                }
            } else null,
            footer = if (!requestSectionFirst) { { RequestSection() } } else null,
            emptyState = {
                when {
                    state.query.isBlank() -> SearchFeedbackMessage(
                        title = stringResource(CommonR.string.search_library),
                        body = stringResource(availableMediaDescription(state.availableMediaTypes)),
                    )
                    state.isLoading -> Box(modifier = Modifier.height(64.dp))
                    state.error != null -> SearchFeedbackMessage(
                        title = stringResource(CommonR.string.search_error),
                        body = state.error?.text().orEmpty(),
                        actionLabel = stringResource(CommonR.string.common_tryAgain),
                        actionFocusRequester = feedbackActionFocusRequester,
                        actionUpFocusRequester = when {
                            state.people.isNotEmpty() -> peopleRowEntryFocusRequester
                            requestSectionFirst && visibleRequestResults.isNotEmpty() -> firstRequestResultFocusRequester
                            else -> firstFilterChipFocusRequester
                        },
                        onActionFocusChanged = { focused ->
                            setFocusedRegion(TvSearchFocusRegion.Feedback, focused)
                            // Coming back UP from the request row, the button
                            // is only just on screen and the field, chips and
                            // error title are still under the top menu. The
                            // header is item zero; bring the whole thing back.
                            if (focused && !requestSectionFirst) scrollHeaderIntoView++
                        },
                        onAction = viewModel::submitSearch,
                    )
                    // The people row above is the answer; the status line
                    // already says no titles matched.
                    state.people.isNotEmpty() -> Unit
                    else -> SearchFeedbackMessage(
                        title = stringResourceWithNames(CommonR.string.search_noMatches, state.query),
                        body = stringResource(CommonR.string.search_noMatchesBody),
                    )
                }
            },
        )
        if (appKeyboardOpen) {
            TvSearchKeyboard(
                firstKeyFocusRequester = firstKeyboardKeyFocusRequester,
                fieldFocusRequester = activeSearchFieldFocusRequester,
                onInsert = { updateInput(insertTvSearchText(inputValue, it)) },
                onBackspace = { updateInput(deleteTvSearchText(inputValue)) },
                onClear = { updateInput(TextFieldValue()) },
                onSearch = ::submitCurrentSearch,
            )
        }
    }
    }
}

@Composable
private fun TvRequestSearchSection(
    query: String,
    requestsEnabled: Boolean,
    isLoading: Boolean,
    error: String?,
    hasSubmittedQuery: Boolean,
    results: List<RequestMediaResult>,
    rowState: LazyListState,
    shouldShow: Boolean,
    firstItemFocusRequester: FocusRequester,
    /** Applied to every card, so UP is routed the same from any position in the row. */
    cardModifier: Modifier,
    restoreItemIndex: Int = -1,
    restoreItemFocusRequester: FocusRequester? = null,
    onItemFocusChanged: (RequestMediaResult, Int, Boolean) -> Unit = { _, _, _ -> },
    onItemClicked: (RequestMediaResult, Int) -> Unit = { _, _ -> },
    onOpenRequestDetail: (mediaType: String, tmdbId: Int) -> Unit,
    onOpenLibraryItem: (contentId: String) -> Unit,
) {
    val router = rememberRequestRouter(org.koin.compose.koinInject(), onOpenLibraryItem, onOpenRequestDetail)
    if (!requestsEnabled || query.trim().length < 2 || !shouldShow) return

    // This section is a full-span item inside TvCatalogGrid, so the
    // grid's own contentPadding already supplies the safe-area gutter. Adding
    // it again here is what pushed this header out of line with the result
    // grid above it.
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = Spacing.md, bottom = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        TvSectionHeader(title = stringResource(CommonR.string.search_requests_title))
        when {
            results.isNotEmpty() -> {
                LazyRow(
                    state = rowState,
                    // A LazyRow clips along its scroll axis, so a focused card
                    // scaling up at index zero lost its left edge against the
                    // row's bounds. Let the row bleed into the grid gutter and
                    // pad the content back by the same amount, the way the
                    // home rails span the full width — the first card then has
                    // room to grow without being cut off.
                    modifier = Modifier
                        .bleedStart(Spacing.safeArea)
                        .focusGroup(),
                    horizontalArrangement = Arrangement.spacedBy(20.dp),
                    contentPadding = PaddingValues(
                        start = Spacing.safeArea,
                        end = Spacing.safeArea,
                        top = 12.dp,
                        bottom = 12.dp,
                    ),
                ) {
                    itemsIndexed(
                        results,
                        key = { _, item -> "${item.mediaType}-${item.tmdbId}" },
                        contentType = { _, _ -> "request-search-result" },
                    ) { index, item ->
                        val isRestoreTarget = restoreItemFocusRequester != null &&
                            index == restoreItemIndex
                        TvRequestCard(
                            result = item,
                            onClick = {
                                onItemClicked(item, index)
                                router.openResult(item)
                            },
                            // The restore target wins the slot when it is this
                            // card: index zero can be both, and two requesters
                            // on one node is one requester too many.
                            focusRequester = if (isRestoreTarget) {
                                restoreItemFocusRequester
                            } else {
                                firstItemFocusRequester.takeIf { index == 0 }
                            },
                            cardModifier = cardModifier
                                .onFocusChanged { onItemFocusChanged(item, index, it.hasFocus) },
                        )
                    }
                }
            }
            isLoading -> RequestSearchFeedbackRow(stringResource(CommonR.string.search_requests_checking), showProgress = true)
            error != null -> RequestSearchFeedbackRow(error)
            hasSubmittedQuery -> RequestSearchFeedbackRow(stringResource(CommonR.string.search_requests_empty))
        }
    }
}

/**
 * Lets a scrolling row extend [amount] before the start of the slot it was given,
 * so content padded back in by the same amount can overflow (scale, glow)
 * into that space without being clipped by the row's own bounds.
 */
internal fun Modifier.bleedStart(amount: Dp): Modifier = layout { measurable, constraints ->
    val extra = amount.roundToPx()
    val widened = constraints.copy(
        minWidth = if (constraints.hasBoundedWidth) constraints.minWidth + extra else constraints.minWidth,
        maxWidth = if (constraints.hasBoundedWidth) constraints.maxWidth + extra else constraints.maxWidth,
    )
    val placeable = measurable.measure(widened)
    layout((placeable.width - extra).coerceAtLeast(0), placeable.height) {
        placeable.placeRelative(-extra, 0)
    }
}

@Composable
private fun RequestSearchFeedbackRow(
    message: String,
    showProgress: Boolean = false,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showProgress) {
            CircularProgressIndicator(modifier = Modifier.size(22.dp))
        }
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = Color.White.copy(alpha = 0.68f),
        )
    }
}

@OptIn(ExperimentalTvMaterial3Api::class, ExperimentalFoundationApi::class)
/**
 * The focus regions a claim on this screen can aim at.
 *
 * Each claim is observed on the region it actually asked for, so moving focus
 * WITHIN the screen — field to results, results back to field — is a state the
 * arrival test can distinguish. A single screen-wide hasFocus could not.
 */
private enum class TvSearchFocusRegion { Field, Chips, RecentSearches, People, CatalogResults, RequestResults, Feedback }

@Composable
private fun SearchStage(
    query: String,
    mediaType: TvSearchMediaType,
    availableMediaTypes: List<TvSearchMediaType>,
    resultStatus: String?,
    searchFieldFocusRequester: FocusRequester,
    firstFilterChipFocusRequester: FocusRequester,
    firstContentFocusRequester: FocusRequester?,
    onSearchFieldFocusChanged: (Boolean) -> Unit,
    onChipsFocusChanged: (Boolean) -> Unit,
    inputValue: TextFieldValue,
    onInputChanged: (TextFieldValue) -> Unit,
    onClearQuery: () -> Unit,
    onSearch: () -> Unit,
    appKeyboardMode: Boolean,
    firstKeyboardKeyFocusRequester: FocusRequester,
    voiceSearchAvailable: Boolean,
    voiceUnavailableMessage: String?,
    onVoiceSearch: () -> Unit,
    onMediaTypeChanged: (TvSearchMediaType) -> Unit,
    onJumpToRequests: (() -> Unit)?,
    isKeyboardOpen: Boolean,
    onKeyboardOpenChanged: (Boolean) -> Unit,
    peopleRow: @Composable () -> Unit = {},
) {
    val layoutDirection = LocalLayoutDirection.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val mediaTypes = availableMediaTypes
    val fieldShape = RoundedCornerShape(14.dp)
    val clearButtonFocusRequester = remember { FocusRequester() }
    val voiceButtonFocusRequester = remember { FocusRequester() }
    val canClear = query.isNotEmpty()
    val fieldRightFocusRequester = when {
        voiceSearchAvailable -> voiceButtonFocusRequester
        canClear -> clearButtonFocusRequester
        else -> null
    }
    var selectArmed by remember { mutableStateOf(false) }

    // Wait for the editable field to compose before asking the system IME
    // to show, for both automatic opening and an explicit OK press.
    LaunchedEffect(isKeyboardOpen, appKeyboardMode) {
        if (isKeyboardOpen && !appKeyboardMode) {
            withFrameNanos { }
            keyboardController?.show()
        }
    }

    // Rendered as the grid's header item, so the grid's contentPadding already
    // provides the horizontal gutters. Insetting again here put the field and
    // chips a full gutter to the right of the result cards beneath them.
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                top = TvTopMenuLayout.contentTopInset - 12.dp,
                bottom = Spacing.sm,
            ),
        verticalArrangement = Arrangement.spacedBy(Spacing.sm),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(
            value = inputValue,
            onValueChange = onInputChanged,
            // System mode stays read-only until the keyboard opens. App mode stays editable
            // for physical keyboards; its host blocks the platform input session.
            readOnly = !appKeyboardMode && !isKeyboardOpen,
            singleLine = true,
            placeholder = {
                Text(
                    text = stringResource(searchFieldPrompt(mediaTypes)),
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color.White.copy(alpha = 0.56f),
                )
            },
            leadingIcon = {
                M3Icon(
                    imageVector = Icons.Filled.Search,
                    contentDescription = null,
                    tint = Color.White.copy(alpha = 0.72f),
                    modifier = Modifier.size(20.dp),
                )
            },
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Text,
                imeAction = ImeAction.Search,
            ),
            keyboardActions = KeyboardActions(
                onSearch = {
                    // Submitting is the end of typing. Put the IME away here,
                    // explicitly: focus later moving to a result does not
                    // reliably dismiss it on TV, and a keyboard left standing
                    // over the grid was the most-reported oddity of this
                    // screen. Flip the open flag too so the field is read-only
                    // again and Back/D-pad go to the screen, not the IME.
                    onKeyboardOpenChanged(false)
                    keyboardController?.hide()
                    onSearch()
                },
            ),
            textStyle = MaterialTheme.typography.bodyLarge.copy(color = Color.White),
            shape = fieldShape,
            modifier = Modifier
                .width(520.dp)
                .height(52.dp)
                // Pin DOWN to the chip rail so the user can always step from
                // the search field onto the All/Movies/Series filters,
                // regardless of whether result cards are also rendered below.
                .focusRequester(searchFieldFocusRequester)
                .onFocusChanged { state ->
                    onSearchFieldFocusChanged(state.isFocused)
                    // Leaving the field puts it back to read-only, so returning
                    // to it later does not silently raise the keyboard again.
                    if (!state.isFocused) {
                        selectArmed = false
                        if (!appKeyboardMode && isKeyboardOpen) onKeyboardOpenChanged(false)
                    }
                }
                // Focus alone never reopens the keyboard. Select opens it
                // manually; the optional automatic opening belongs to the
                // shell's explicit Search entry request.
                .onPreviewKeyEvent { event ->
                    val opensKeyboard = event.key == Key.DirectionCenter || event.key == Key.Enter
                    when {
                        event.type == KeyEventType.KeyDown && opensKeyboard && !isKeyboardOpen -> {
                            selectArmed = true
                            true
                        }
                        event.type == KeyEventType.KeyUp && opensKeyboard && !isKeyboardOpen -> {
                            if (selectArmed) {
                                selectArmed = false
                                onKeyboardOpenChanged(true)
                            }
                            true
                        }
                        appKeyboardMode && event.key == Key.DirectionDown && isKeyboardOpen -> {
                            if (event.type == KeyEventType.KeyDown) firstKeyboardKeyFocusRequester.claimFocusOrReport(
                                target = "search_keyboard", action = "field_down",
                            )
                            true
                        }
                        appKeyboardMode && event.key == Key.DirectionUp && isKeyboardOpen -> true
                        event.key.inLayout(layoutDirection) == Key.DirectionRight && (!isKeyboardOpen || appKeyboardMode) &&
                            fieldRightFocusRequester != null -> {
                            if (event.type == KeyEventType.KeyDown) {
                                fieldRightFocusRequester.claimFocusOrReport(
                                    target = if (voiceSearchAvailable) "search_voice_button" else "search_clear_button",
                                    action = "field_right",
                                )
                            }
                            true
                        }
                        // DOWN has to be taken from the field. With the
                        // keyboard closed and a query in the field, the
                        // read-only text field still swallows Down
                        // (caret-to-end), so `focusProperties { down = … }`
                        // never gets a chance and the user is stuck on the
                        // field after a search — nothing below is reachable.
                        // Taking it in the preview phase fixes that; UP already
                        // belongs to the shell.
                        event.type == KeyEventType.KeyDown &&
                            event.key == Key.DirectionDown &&
                            !isKeyboardOpen -> {
                            firstFilterChipFocusRequester.claimFocusOrReport(
                                target = "search_first_filter_chip",
                                action = "field_down",
                            )
                        }
                        else -> false
                    }
                }
                .focusProperties {
                    down = if (appKeyboardMode && isKeyboardOpen) firstKeyboardKeyFocusRequester else firstFilterChipFocusRequester
                    fieldRightFocusRequester?.let { end = it }
                    if (appKeyboardMode && isKeyboardOpen) up = FocusRequester.Cancel
                },
            colors = tvOutlinedTextFieldColors(
                focusedContainerColor = ElevatedSurface,
                unfocusedContainerColor = Color.White.copy(alpha = 0.055f),
                focusedBorderColor = Color.White.copy(alpha = 0.94f),
                unfocusedBorderColor = Color.White.copy(alpha = 0.12f),
            ),
        )
        if (voiceSearchAvailable) {
            TvHeroToggleIconButton(
                selected = false,
                selectedContainerColor = Color.Transparent,
                selectedContentColor = Color.White,
                icon = Icons.Filled.Mic,
                contentDescription = stringResource(CommonR.string.search_voice),
                onClick = onVoiceSearch,
                modifier = Modifier
                    .focusRequester(voiceButtonFocusRequester)
                    .focusProperties {
                        start = searchFieldFocusRequester
                        if (canClear) end = clearButtonFocusRequester
                        if (appKeyboardMode && isKeyboardOpen) up = FocusRequester.Cancel
                    },
                downFocusRequester = if (appKeyboardMode && isKeyboardOpen) firstKeyboardKeyFocusRequester else firstFilterChipFocusRequester,
            )
        }
        if (canClear) {
            TvHeroToggleIconButton(
                selected = false,
                selectedContainerColor = Color.Transparent,
                selectedContentColor = Color.White,
                icon = Icons.Filled.Close,
                contentDescription = stringResource(CommonR.string.search_clear),
                onClick = onClearQuery,
                modifier = Modifier
                    .focusRequester(clearButtonFocusRequester)
                    .focusProperties {
                        start = if (voiceSearchAvailable) voiceButtonFocusRequester else searchFieldFocusRequester
                        if (appKeyboardMode && isKeyboardOpen) up = FocusRequester.Cancel
                    },
                downFocusRequester = if (appKeyboardMode && isKeyboardOpen) firstKeyboardKeyFocusRequester else firstFilterChipFocusRequester,
            )
        }
        }

        voiceUnavailableMessage?.let { message ->
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                color = Color.White.copy(alpha = 0.72f),
            )
        }

        // The shell falls back to the top menu when UP fails, so every
        // control in this row has an explicit route to the search field.
        val searchControlModifier = Modifier
            .focusProperties { up = searchFieldFocusRequester }
            .onPreviewKeyEvent { event ->
                // The preferred card may be outside the lazy viewport. Let Compose
                // search for a reachable result when the explicit request fails.
                event.type == KeyEventType.KeyDown && event.key == Key.DirectionDown &&
                    firstContentFocusRequester?.claimFocusOrReport(
                        target = "search_first_content",
                        action = "chip_down",
                    ) == true
            }
        val searchControlPadding = PaddingValues(horizontal = 22.dp, vertical = 8.dp)
        val searchControlTextStyle = MaterialTheme.typography.labelMedium.copy(
            fontSize = 14.sp,
            lineHeight = 18.sp,
        )
        LazyRow(
            modifier = Modifier
                .onFocusChanged { onChipsFocusChanged(it.hasFocus) }
                .focusRestorer(firstFilterChipFocusRequester),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(end = Spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            itemsIndexed(
                mediaTypes,
                contentType = { _, _ -> "media-type-chip" },
            ) { index, type ->
                TvFilterChip(
                    text = stringResource(type.label),
                    selected = mediaType == type,
                    onClick = { onMediaTypeChanged(type) },
                    modifier = searchControlModifier.then(
                        if (index == 0) Modifier.focusRequester(firstFilterChipFocusRequester) else Modifier,
                    ),
                    contentPadding = searchControlPadding,
                    textStyle = searchControlTextStyle,
                )
            }
            if (onJumpToRequests != null) {
                item(key = "jump-to-requests") {
                    TvFilterChip(
                        text = stringResource(CommonR.string.silora_search_jump_to_requests),
                        selected = false,
                        onClick = onJumpToRequests,
                        modifier = searchControlModifier,
                        contentPadding = searchControlPadding,
                        textStyle = searchControlTextStyle,
                    )
                }
            }
        }

        peopleRow()

        // An empty minimum line keeps the header stable while allowing the
        // actual typography to grow at accessibility text scales.
        Text(
            text = resultStatus.orEmpty(),
            style = MaterialTheme.typography.bodySmall,
            color = Color.White.copy(alpha = 0.62f),
            minLines = 1,
        )
    }
}

/** Recent queries for this profile, newest first, ending with Clear all. */
@Composable
private fun TvRecentSearchesRow(
    queries: List<String>,
    firstItemFocusRequester: FocusRequester,
    upFocusRequester: FocusRequester,
    onFocusChanged: (Boolean) -> Unit,
    onSelect: (String) -> Unit,
    onClearAll: () -> Unit,
) {
    val chipModifier = Modifier.focusProperties { up = upFocusRequester }
    val chipPadding = PaddingValues(horizontal = 22.dp, vertical = 8.dp)
    val chipTextStyle = MaterialTheme.typography.labelMedium.copy(fontSize = 14.sp, lineHeight = 18.sp)
    Column(verticalArrangement = Arrangement.spacedBy(Spacing.xs)) {
        Text(
            text = stringResource(CommonR.string.silora_search_recent_title),
            style = MaterialTheme.typography.titleSmall,
            color = Color.White.copy(alpha = 0.72f),
        )
        LazyRow(
            modifier = Modifier
                .onFocusChanged { onFocusChanged(it.hasFocus) }
                .focusRestorer(firstItemFocusRequester),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(end = Spacing.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            itemsIndexed(queries, key = { _, query -> "recent:$query" }) { index, query ->
                TvFilterChip(
                    text = query,
                    selected = false,
                    onClick = { onSelect(query) },
                    modifier = chipModifier.then(
                        if (index == 0) Modifier.focusRequester(firstItemFocusRequester) else Modifier,
                    ),
                    contentPadding = chipPadding,
                    textStyle = chipTextStyle,
                )
            }
            item(key = "recent-clear-all") {
                TvFilterChip(
                    text = stringResource(CommonR.string.silora_search_recent_clear),
                    selected = false,
                    onClick = onClearAll,
                    modifier = chipModifier,
                    contentPadding = chipPadding,
                    textStyle = chipTextStyle,
                )
            }
        }
    }
}

@Composable
private fun SearchFeedbackMessage(
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    actionLabel: String? = null,
    actionFocusRequester: FocusRequester? = null,
    actionUpFocusRequester: FocusRequester? = null,
    onActionFocusChanged: (Boolean) -> Unit = {},
    onAction: (() -> Unit)? = null,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.Top,
    ) {
        M3Icon(
            imageVector = Icons.Filled.Search,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.34f),
            modifier = Modifier
                .padding(top = 2.dp)
                .size(28.dp),
        )

        Column(
            verticalArrangement = Arrangement.spacedBy(Spacing.xs),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onBackground,
            )
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium,
                color = Color.White.copy(alpha = 0.62f),
            )

            if (actionLabel != null && onAction != null) {
                Button(
                    onClick = onAction,
                    modifier = Modifier
                        .padding(top = Spacing.sm)
                        .onFocusChanged { onActionFocusChanged(it.isFocused) }
                        .then(
                            if (actionFocusRequester != null) {
                                Modifier.focusRequester(actionFocusRequester)
                            } else {
                                Modifier
                            },
                        )
                        .then(
                            if (actionUpFocusRequester != null) {
                                Modifier.focusProperties { up = actionUpFocusRequester }
                            } else {
                                Modifier
                            },
                        ),
                    contentPadding = PaddingValues(horizontal = 24.dp, vertical = 10.dp),
                ) {
                    Text(actionLabel, style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

/** The media types the search covers, as one whole message per combination the chips allow. */
private enum class TvSearchScope { Library, Video, Audiobooks, VideoAndAudiobooks }

/**
 * Video search always offers Movies and Series together (both need a video
 * library), so the scope is decided by video and audiobooks alone.
 */
private fun searchScope(mediaTypes: List<TvSearchMediaType>): TvSearchScope {
    val video = TvSearchMediaType.Movies in mediaTypes || TvSearchMediaType.Series in mediaTypes
    val audiobooks = TvSearchMediaType.Audiobooks in mediaTypes
    return when {
        video && audiobooks -> TvSearchScope.VideoAndAudiobooks
        video -> TvSearchScope.Video
        audiobooks -> TvSearchScope.Audiobooks
        else -> TvSearchScope.Library
    }
}

@StringRes
private fun searchFieldPrompt(mediaTypes: List<TvSearchMediaType>): Int = when (searchScope(mediaTypes)) {
    TvSearchScope.Library -> CommonR.string.search_library
    TvSearchScope.Video -> CommonR.string.search_prompt_video
    TvSearchScope.Audiobooks -> CommonR.string.search_prompt_audiobooks
    TvSearchScope.VideoAndAudiobooks -> CommonR.string.search_prompt_videoAndAudiobooks
}

@StringRes
private fun availableMediaDescription(mediaTypes: List<TvSearchMediaType>): Int = when (searchScope(mediaTypes)) {
    TvSearchScope.Library -> CommonR.string.search_scope_library
    TvSearchScope.Video -> CommonR.string.search_scope_video
    TvSearchScope.Audiobooks -> CommonR.string.search_scope_audiobooks
    TvSearchScope.VideoAndAudiobooks -> CommonR.string.search_scope_videoAndAudiobooks
}

@Composable
private fun searchStatusText(
    query: String,
    total: Int,
    isSearching: Boolean,
    error: UiText?,
    isPartialCount: Boolean,
    isEstimatedCount: Boolean = false,
    hasPeople: Boolean = false,
): String? = when {
    query.isBlank() -> null
    isSearching -> stringResource(CommonR.string.search_searching)
    error != null -> stringResource(CommonR.string.search_updateFailed)
    total == 0 && hasPeople -> stringResource(CommonR.string.search_noMatchingTitles)
    total == 0 -> stringResource(CommonR.string.search_empty)
    isEstimatedCount && !isPartialCount -> pluralStringResource(CommonR.plurals.search_resultAbout, total, total, LocaleFormat.integer(total))
    isPartialCount && total != 1 -> pluralStringResource(CommonR.plurals.search_resultPartial, total, total, LocaleFormat.integer(total))
    else -> pluralStringResource(CommonR.plurals.search_result, total, total)
}

/*
 * Search stays a live discovery surface: the field and filters are pinned,
 * while the grid below is the only scrolling region. This keeps the user's
 * query visible and avoids racing the platform IME with scroll corrections.
 *
 * TV_SEARCH_QUERY_MAX_LENGTH lives in TvSearchInputRules.kt (shared with
 * TvRequestsScreen); a private duplicate here collided with it.
 */

/** Only movies and series can be requested, so Audiobooks offers both, as All does. */
private fun TvSearchMediaType.toRequestMediaType(): String = when (this) {
    TvSearchMediaType.All, TvSearchMediaType.Audiobooks -> RequestMediaType.All
    TvSearchMediaType.Movies -> RequestMediaType.Movie
    TvSearchMediaType.Series -> RequestMediaType.Series
}

private fun TvSearchMediaType.allowsRequestResult(item: RequestMediaResult): Boolean =
    when (this) {
        TvSearchMediaType.All, TvSearchMediaType.Audiobooks -> true
        TvSearchMediaType.Movies -> item.mediaType == RequestMediaType.Movie
        TvSearchMediaType.Series -> item.mediaType == RequestMediaType.Series
    }

/**
 * Fires when this destination resumes — a Back out of a result, and also an
 * app foregrounding. Composition identity cannot answer this: a Back during
 * the outgoing transition can leave the screen composed.
 */
@Composable
private fun TvSearchResumeSignal(onResume: () -> Unit) {
    val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val currentOnResume by rememberUpdatedState(onResume)
    androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) currentOnResume()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }
}

/** How long a not-yet-loaded target waits on work already in flight. */
private const val TvSearchReturnPendingBudgetMillis: Long = 1_200L

/**
 * How long a return waits on a fetch that is genuinely still running before it
 * gives up and disarms. Long, because the wait itself is harmless and the only
 * thing it guards against is a request that never returns at all.
 */
private const val TvSearchReturnInFlightBudgetMillis: Long = 10_000L

/** How long the post-search handoff waits for people before it moves on. */
private const val TvSearchPeopleHandoffWaitMillis: Long = 600L

/** How many times a return may stand down before it gives up for good. */
private const val TvSearchReturnMaxStandDowns: Int = 4

/** Focus must hold the card this long to count as arrived rather than passing. */
private const val TvSearchReturnSettleMillis: Long = 120L
