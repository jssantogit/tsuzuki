package eu.kanade.presentation.tsuzuki.search

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.manga.components.MangaCoverLoadEvent
import eu.kanade.presentation.tsuzuki.components.CatalogViewFilterSheet
import eu.kanade.presentation.tsuzuki.components.CatalogViewFilters
import eu.kanade.presentation.tsuzuki.components.DefaultSkinCard
import eu.kanade.presentation.tsuzuki.components.DefaultSkinChoiceChip
import eu.kanade.presentation.tsuzuki.components.DefaultSkinContextHeader
import eu.kanade.presentation.tsuzuki.components.DefaultSkinFeedbackHost
import eu.kanade.presentation.tsuzuki.components.DefaultSkinHeldAction
import eu.kanade.presentation.tsuzuki.components.DefaultSkinHeldMenuHost
import eu.kanade.presentation.tsuzuki.components.DefaultSkinListActionRow
import eu.kanade.presentation.tsuzuki.components.DefaultSkinListSurface
import eu.kanade.presentation.tsuzuki.components.DefaultSkinPageTitle
import eu.kanade.presentation.tsuzuki.components.DefaultSkinPrimaryButton
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSectionLabel
import eu.kanade.presentation.tsuzuki.components.DefaultSkinShape
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSpacing
import eu.kanade.presentation.tsuzuki.components.DefaultSkinToolbarAction
import eu.kanade.presentation.tsuzuki.components.TsuzukiDefaultSkinCover
import eu.kanade.presentation.tsuzuki.components.TsuzukiDefaultSkinCoverSize
import eu.kanade.presentation.tsuzuki.components.catalogViewFiltersAvailable
import eu.kanade.presentation.tsuzuki.components.catalogViewFormatLabel
import eu.kanade.presentation.tsuzuki.components.defaultSkinColors
import eu.kanade.presentation.tsuzuki.components.defaultSkinFilterState
import eu.kanade.presentation.tsuzuki.components.defaultSkinHeldMenuClickable
import eu.kanade.presentation.tsuzuki.components.defaultSkinSearchHighlight
import eu.kanade.presentation.tsuzuki.integration.IntegrationBrandIcon
import eu.kanade.presentation.tsuzuki.integration.ratingScaleLabel
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.ui.tsuzuki.search.DiscoverBlock
import eu.kanade.tachiyomi.ui.tsuzuki.search.DiscoverKind
import eu.kanade.tachiyomi.ui.tsuzuki.search.SearchState
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.BookmarkAdd
import mihon.icons.materialsymbols.rounded.Delete
import mihon.icons.materialsymbols.rounded.ExpandLess
import mihon.icons.materialsymbols.rounded.ExpandMore
import mihon.icons.materialsymbols.rounded.FilterList
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.deduplicateCatalogItemsAcrossSections
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogScore
import tachiyomi.domain.tsuzuki.catalog.model.preferredDisplayTitle
import tachiyomi.domain.tsuzuki.catalog.model.secondaryNumberedSearchResults
import tachiyomi.domain.tsuzuki.catalog.model.secondaryUnrelatedSearchResults
import tachiyomi.domain.tsuzuki.integration.model.TsuzukiRating
import tachiyomi.domain.tsuzuki.integration.model.metadataStartYear
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun TsuzukiSearchScreen(
    state: SearchState,
    query: String,
    onQueryChange: (String) -> Unit,
    onSearch: (String) -> Unit,
    onRecentSearch: (String) -> Unit,
    onResultClick: (CatalogItem) -> Unit,
    onClearRecent: () -> Unit,
    onRetry: () -> Unit,
    onOpenIntegrations: () -> Unit,
    modifier: Modifier = Modifier,
    onSaveResult: ((CatalogItem) -> Unit)? = null,
) {
    DefaultSkinHeldMenuHost {
        SearchContent(
            state = state,
            query = query,
            onQueryChange = onQueryChange,
            onSearch = onSearch,
            onRecentSearch = onRecentSearch,
            onResultClick = onResultClick,
            onClearRecent = onClearRecent,
            onRetry = onRetry,
            onOpenIntegrations = onOpenIntegrations,
            modifier = modifier,
            onSaveResult = onSaveResult,
        )
    }
}

@Composable
private fun SearchContent(
    state: SearchState,
    query: String,
    onQueryChange: (String) -> Unit,
    onSearch: (String) -> Unit,
    onRecentSearch: (String) -> Unit,
    onResultClick: (CatalogItem) -> Unit,
    onClearRecent: () -> Unit,
    onRetry: () -> Unit,
    onOpenIntegrations: () -> Unit,
    modifier: Modifier,
    onSaveResult: ((CatalogItem) -> Unit)?,
) {
    val colors = defaultSkinColors()
    val observedFormats = remember((state as? SearchState.Results)?.query) { mutableStateListOf<CatalogItemFormat>() }
    val resultItems = (state as? SearchState.Results)?.items.orEmpty()
    var selectedFormat by rememberSaveable((state as? SearchState.Results)?.query) {
        mutableStateOf<CatalogItemFormat?>(null)
    }
    var numberedExpanded by rememberSaveable((state as? SearchState.Results)?.query) { mutableStateOf(false) }
    var unrelatedExpanded by rememberSaveable((state as? SearchState.Results)?.query) { mutableStateOf(false) }
    val currentFormats = resultItems.map { it.format }.distinct()
    var filters by remember { mutableStateOf(CatalogViewFilters()) }
    var showFilters by remember { mutableStateOf(false) }
    var searchFocused by remember { mutableStateOf(false) }
    val feedbackHostState = remember { SnackbarHostState() }
    var awaitingRecentClear by remember { mutableStateOf(false) }
    val recentClearConfirmed = when (state) {
        is SearchState.Discover -> state.recentSearches.isEmpty()
        is SearchState.NeedsIntegration -> state.recentSearches.isEmpty()
        else -> false
    }
    val recentClearedMessage = stringResource(MR.strings.tsuzuki_search_recent_cleared)
    val cancelRecentClearFeedback: () -> Unit = {
        awaitingRecentClear = false
        feedbackHostState.currentSnackbarData?.dismiss()
    }
    LaunchedEffect(awaitingRecentClear, recentClearConfirmed) {
        if (awaitingRecentClear && recentClearConfirmed) {
            // Keep the effect alive until the feedback completes; no success on Loading or Error.
            feedbackHostState.showSnackbar(recentClearedMessage)
            awaitingRecentClear = false
        }
    }
    LaunchedEffect(state) {
        if (state is SearchState.Error || state is SearchState.Results || state is SearchState.Empty) {
            awaitingRecentClear = false
        }
    }
    val filterItems = when (state) {
        is SearchState.Results -> state.items
        is SearchState.Discover -> state.blocks.flatMap { it.items }
        else -> emptyList()
    }

    val filtersAvailable = catalogViewFiltersAvailable(filterItems, filters)
    LaunchedEffect(filtersAvailable) {
        if (!filtersAvailable) showFilters = false
    }

    LaunchedEffect(observedFormats, currentFormats) {
        val additions = currentFormats.filterNot(observedFormats::contains)
        if (observedFormats.isEmpty()) {
            observedFormats.addAll(FORMAT_ORDER.filter(additions::contains))
            observedFormats.addAll(additions.filterNot(FORMAT_ORDER::contains))
        } else {
            observedFormats.addAll(additions)
        }
    }

    val resultGroups = observedFormats.mapNotNull { format ->
        resultItems.filter { it.format == format && filters.matches(it) }
            .takeIf { it.isNotEmpty() }
            ?.let { format to it }
    }

    val effectiveFormat = selectedFormat?.takeIf { selected -> resultGroups.any { it.first == selected } }
    LaunchedEffect(selectedFormat, effectiveFormat, resultGroups.isNotEmpty()) {
        // Do not silently reapply a hidden format after the user changes the advanced filters.
        if (resultGroups.isNotEmpty() && selectedFormat != null && effectiveFormat == null) {
            selectedFormat = null
        }
    }
    Scaffold(
        modifier = modifier,
        containerColor = colors.canvas,
        snackbarHost = { DefaultSkinFeedbackHost(feedbackHostState) },
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
    ) { contentPadding ->
        val listState = rememberLazyListState()
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().statusBarsPadding().padding(contentPadding)
                .testTag("tsuzuki_search_scroll"),
            contentPadding = PaddingValues(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            item(key = "search_header", contentType = "search_header") {
                Column(Modifier.testTag("tsuzuki_search_header"), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    DefaultSkinContextHeader(
                        modifier = Modifier.padding(
                            start = DefaultSkinSpacing.PageHorizontal,
                            end = DefaultSkinSpacing.PageHorizontal,
                            top = 20.dp,
                        ),
                    ) {
                        DefaultSkinPageTitle(
                            text = stringResource(MR.strings.tsuzuki_navigation_search),
                            modifier = Modifier.weight(1f),
                        )
                        if (!searchFocused && filtersAvailable) {
                            SearchFilterAction(active = filters.active, onClick = { showFilters = true })
                        }
                    }
                    SearchField(
                        query = query,
                        onQueryChange = {
                            cancelRecentClearFeedback()
                            onQueryChange(it)
                        },
                        onSearch = {
                            cancelRecentClearFeedback()
                            onSearch(it)
                        },
                        focused = searchFocused,
                        onFocusChange = { searchFocused = it },
                        filtersActive = filters.active,
                        filtersAvailable = filtersAvailable,
                        onShowFilters = { showFilters = true },
                        onClear = {
                            cancelRecentClearFeedback()
                            onQueryChange("")
                            onRetry()
                        },
                        modifier = Modifier.fillMaxWidth().padding(horizontal = DefaultSkinSpacing.PageHorizontal),
                    )
                }
            }
            when (state) {
                SearchState.Loading -> item(key = "loading") {
                    Box(Modifier.fillMaxWidth().heightIn(min = 160.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator(color = colors.foreground, strokeWidth = 2.dp)
                    }
                }
                is SearchState.NeedsIntegration -> needsIntegrationContent(
                    state.recentSearches,
                    {
                        cancelRecentClearFeedback()
                        onRecentSearch(it)
                    },
                    onOpenIntegrations,
                )
                is SearchState.Discover -> {
                    val filteredBlocks = state.blocks.map { block ->
                        block.copy(items = block.items.filter { filters.matches(it) })
                    }
                    val deduplicatedItems = deduplicateCatalogItemsAcrossSections(
                        filteredBlocks.map(DiscoverBlock::items),
                    )
                    val filtered = state.copy(
                        blocks = filteredBlocks.mapIndexedNotNull { index, block ->
                            deduplicatedItems[index].takeIf { it.isNotEmpty() }?.let { items ->
                                block.copy(items = items)
                            }
                        },
                    )
                    discoverContent(
                        filtered,
                        {
                            cancelRecentClearFeedback()
                            onRecentSearch(it)
                        },
                        {
                            awaitingRecentClear = true
                            onClearRecent()
                        },
                        onResultClick,
                        onSaveResult,
                    )
                    if (filters.active && filtered.blocks.isEmpty()) {
                        item(key = "filtered_empty") {
                            MessageContent(message = stringResource(MR.strings.tsuzuki_search_empty))
                        }
                    }
                }
                is SearchState.Results -> {
                    if (filters.active && resultGroups.isEmpty()) {
                        item(key = "filtered_empty") {
                            MessageContent(message = stringResource(MR.strings.tsuzuki_search_empty))
                        }
                    } else {
                        if (resultGroups.size > 1) {
                            item(key = "result_format_selector") {
                                LazyRow(
                                    contentPadding = PaddingValues(horizontal = 20.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    item(key = "all") {
                                        DefaultSkinChoiceChip(
                                            text = stringResource(MR.strings.tsuzuki_search_all_formats),
                                            selected = effectiveFormat == null,
                                            onClick = { selectedFormat = null },
                                        )
                                    }
                                    items(resultGroups, key = { it.first.name }) { (format, _) ->
                                        DefaultSkinChoiceChip(
                                            text = catalogViewFormatLabel(format),
                                            selected = effectiveFormat == format,
                                            onClick = { selectedFormat = format },
                                        )
                                    }
                                }
                            }
                        }
                        val visibleGroups = resultGroups.filter {
                            effectiveFormat == null || it.first == effectiveFormat
                        }
                        val visibleItems = visibleGroups.flatMap { it.second }
                        val secondary = secondaryNumberedSearchResults(state.query, visibleItems)
                        val numberedIds = secondary.map { it.provider to it.providerId }.toSet()
                        val unrelated = secondaryUnrelatedSearchResults(state.query, visibleItems)
                            .filterNot { (it.provider to it.providerId) in numberedIds }
                        val secondaryIds = numberedIds + unrelated.map { it.provider to it.providerId }
                        catalogItems(
                            visibleGroups.mapNotNull { (format, rows) ->
                                rows.filterNot { (it.provider to it.providerId) in secondaryIds }
                                    .takeIf { it.isNotEmpty() }
                                    ?.let { format to it }
                            },
                            state.query,
                            onResultClick,
                            onSaveResult,
                        )
                        if (unrelated.isNotEmpty()) {
                            item(key = "unrelated_results_toggle") {
                                DefaultSkinListSurface(modifier = Modifier.padding(horizontal = 20.dp)) {
                                    DefaultSkinListActionRow(onClick = { unrelatedExpanded = !unrelatedExpanded }) {
                                        Text(
                                            stringResource(MR.strings.tsuzuki_search_unrelated_results, unrelated.size),
                                            modifier = Modifier.weight(1f),
                                            color = colors.foreground,
                                            style = MaterialTheme.typography.bodyLarge,
                                        )
                                        Icon(
                                            if (unrelatedExpanded) {
                                                MaterialSymbols.Rounded.ExpandLess
                                            } else {
                                                MaterialSymbols.Rounded.ExpandMore
                                            },
                                            contentDescription = null,
                                        )
                                    }
                                }
                            }
                            if (unrelatedExpanded) {
                                items(unrelated, key = { "unrelated:${it.provider}:${it.providerId}" }) { result ->
                                    SearchResultRow(
                                        item = result,
                                        highlightQuery = state.query,
                                        onClick = { onResultClick(result) },
                                        onSave = onSaveResult?.let { save -> { save(result) } },
                                        modifier = Modifier.padding(horizontal = 20.dp),
                                    )
                                }
                            }
                        }
                        if (secondary.isNotEmpty()) {
                            item(key = "numbered_results_toggle") {
                                DefaultSkinListSurface(modifier = Modifier.padding(horizontal = 20.dp)) {
                                    DefaultSkinListActionRow(onClick = { numberedExpanded = !numberedExpanded }) {
                                        Text(
                                            stringResource(MR.strings.tsuzuki_search_numbered_results, secondary.size),
                                            modifier = Modifier.weight(1f),
                                            color = colors.foreground,
                                            style = MaterialTheme.typography.bodyLarge,
                                        )
                                        Icon(
                                            if (numberedExpanded) {
                                                MaterialSymbols.Rounded.ExpandLess
                                            } else {
                                                MaterialSymbols.Rounded.ExpandMore
                                            },
                                            contentDescription = null,
                                        )
                                    }
                                }
                            }
                            if (numberedExpanded) {
                                items(secondary, key = { "numbered:${it.provider}:${it.providerId}" }) { result ->
                                    SearchResultRow(
                                        item = result,
                                        highlightQuery = state.query,
                                        onClick = { onResultClick(result) },
                                        onSave = onSaveResult?.let { save -> { save(result) } },
                                        modifier = Modifier.padding(horizontal = 20.dp),
                                    )
                                }
                            }
                        }
                    }
                }
                is SearchState.Empty -> item(key = "empty") {
                    MessageContent(message = stringResource(MR.strings.tsuzuki_search_empty))
                }
                is SearchState.Error -> item(key = "error") {
                    MessageContent(
                        message = stringResource(MR.strings.tsuzuki_search_error),
                        action = stringResource(MR.strings.tsuzuki_search_retry),
                        onAction = { state.query?.let(onSearch) ?: onRetry() },
                    )
                }
            }
        }
    }
    if (showFilters && filtersAvailable) {
        CatalogViewFilterSheet(filterItems, filters, { filters = it }, { showFilters = false })
    }
}

@Composable
private fun SearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    onSearch: (String) -> Unit,
    onClear: () -> Unit,
    focused: Boolean,
    onFocusChange: (Boolean) -> Unit,
    filtersActive: Boolean,
    filtersAvailable: Boolean,
    onShowFilters: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = defaultSkinColors()
    val outline by animateColorAsState(
        targetValue = if (focused) colors.foreground.copy(alpha = 0.5f) else colors.outline,
        label = "searchFieldOutline",
    )
    Surface(
        modifier = modifier.animateContentSize().heightIn(min = 48.dp),
        shape = DefaultSkinShape.Field,
        color = colors.surface,
        contentColor = colors.foreground,
        shadowElevation = 0.dp,
        tonalElevation = 0.dp,
        border = BorderStroke(1.dp, outline),
    ) {
        Column {
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).padding(start = 16.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (!focused) {
                    Icon(
                        painter = painterResource(R.drawable.ic_search_24dp),
                        contentDescription = null,
                        tint = colors.secondary,
                        modifier = Modifier.size(20.dp),
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    modifier = Modifier.weight(1f).onFocusChanged { onFocusChange(it.isFocused) },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.foreground),
                    cursorBrush = SolidColor(colors.foreground),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = { onSearch(query) }),
                    decorationBox = { innerTextField ->
                        Box(contentAlignment = Alignment.CenterStart) {
                            if (query.isBlank()) {
                                Text(
                                    text = stringResource(MR.strings.tsuzuki_search_query_label),
                                    color = colors.secondary,
                                    style = MaterialTheme.typography.bodyLarge,
                                )
                            }
                            innerTextField()
                        }
                    },
                )
                if (!focused && query.isNotEmpty()) {
                    DefaultSkinToolbarAction(onClick = onClear, filled = false) {
                        Icon(
                            painter = painterResource(R.drawable.ic_close_24dp),
                            contentDescription = stringResource(MR.strings.tsuzuki_search_clear),
                            tint = colors.secondary,
                        )
                    }
                }
            }
            if (focused) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 8.dp, bottom = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    DefaultSkinToolbarAction(
                        onClick = { onSearch(query) },
                        enabled = query.isNotBlank(),
                        filled = false,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_search_24dp),
                            contentDescription = stringResource(MR.strings.tsuzuki_navigation_search),
                            tint = if (query.isNotBlank()) colors.foreground else colors.secondary,
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        if (query.isNotEmpty()) {
                            DefaultSkinToolbarAction(onClick = onClear, filled = false) {
                                Icon(
                                    painter = painterResource(R.drawable.ic_close_24dp),
                                    contentDescription = stringResource(MR.strings.tsuzuki_search_clear),
                                    tint = colors.secondary,
                                )
                            }
                        }
                        if (filtersAvailable) {
                            SearchFilterAction(active = filtersActive, onClick = onShowFilters)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SearchFilterAction(active: Boolean, onClick: () -> Unit) {
    val colors = defaultSkinColors()
    DefaultSkinToolbarAction(
        onClick = onClick,
        modifier = Modifier.defaultSkinFilterState(active),
        emphasized = active,
    ) {
        Icon(
            MaterialSymbols.Rounded.FilterList,
            stringResource(MR.strings.tsuzuki_library_filters),
            tint = if (active) colors.onAccent else colors.foreground,
        )
    }
}

private fun LazyListScope.needsIntegrationContent(
    recentSearches: List<String>,
    onRecentSearch: (String) -> Unit,
    onOpenIntegrations: () -> Unit,
) {
    if (recentSearches.isNotEmpty()) {
        item {
            RecentSearches(
                searches = recentSearches,
                onSearch = onRecentSearch,
                onClear = null,
            )
        }
    }
    item {
        val colors = defaultSkinColors()
        DefaultSkinCard(modifier = Modifier.padding(horizontal = DefaultSkinSpacing.PageHorizontal)) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = stringResource(MR.strings.tsuzuki_search_no_integration),
                    color = colors.foreground,
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = stringResource(MR.strings.tsuzuki_search_integration_prompt),
                    color = colors.secondary,
                    style = MaterialTheme.typography.bodyLarge,
                )
                DefaultSkinPrimaryButton(
                    text = stringResource(MR.strings.tsuzuki_search_configure_integrations),
                    onClick = onOpenIntegrations,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                )
            }
        }
    }
}

private fun LazyListScope.discoverContent(
    state: SearchState.Discover,
    onRecentSearch: (String) -> Unit,
    onClearRecent: () -> Unit,
    onResultClick: (CatalogItem) -> Unit,
    onSaveResult: ((CatalogItem) -> Unit)?,
) {
    if (state.recentSearches.isNotEmpty()) {
        item {
            RecentSearches(
                searches = state.recentSearches,
                onSearch = onRecentSearch,
                onClear = onClearRecent,
            )
        }
    }
    items(
        items = state.blocks.filter { it.items.isNotEmpty() },
        key = DiscoverBlock::kind,
    ) { block ->
        DiscoverSection(block = block, onResultClick = onResultClick, onSaveResult = onSaveResult)
    }
}

@Composable
private fun RecentSearches(
    searches: List<String>,
    onSearch: (String) -> Unit,
    onClear: (() -> Unit)?,
) {
    val colors = defaultSkinColors()
    var expanded by rememberSaveable { mutableStateOf(false) }
    val visibleSearches = if (expanded) searches else searches.take(3)
    val canExpand = searches.size > 3
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        DefaultSkinContextHeader(
            modifier = Modifier.padding(horizontal = DefaultSkinSpacing.PageHorizontal),
        ) {
            DefaultSkinSectionLabel(
                text = stringResource(MR.strings.tsuzuki_search_recent),
                modifier = Modifier.weight(1f),
            )
            if (onClear != null) {
                DefaultSkinToolbarAction(onClick = onClear) {
                    Icon(
                        MaterialSymbols.Rounded.Delete,
                        contentDescription = stringResource(MR.strings.tsuzuki_search_clear_recent),
                        tint = colors.secondary,
                    )
                }
            }
        }
        DefaultSkinListSurface(
            modifier = Modifier.padding(horizontal = DefaultSkinSpacing.PageHorizontal),
        ) {
            visibleSearches.forEachIndexed { index, search ->
                DefaultSkinListActionRow(
                    onClick = { onSearch(search) },
                    showDivider = index < visibleSearches.lastIndex || canExpand,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_search_24dp),
                        contentDescription = null,
                        tint = colors.secondary,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = search,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (canExpand) {
                DefaultSkinListActionRow(onClick = { expanded = !expanded }) {
                    Text(
                        text = stringResource(
                            if (expanded) MR.strings.manga_info_collapse else MR.strings.manga_info_expand,
                        ),
                        modifier = Modifier.weight(1f),
                        color = colors.secondary,
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Icon(
                        if (expanded) MaterialSymbols.Rounded.ExpandLess else MaterialSymbols.Rounded.ExpandMore,
                        contentDescription = null,
                        tint = colors.secondary,
                    )
                }
            }
        }
    }
}

@Composable
private fun DiscoverSection(
    block: DiscoverBlock,
    onResultClick: (CatalogItem) -> Unit,
    onSaveResult: ((CatalogItem) -> Unit)?,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        DefaultSkinSectionLabel(
            text = when (block.kind) {
                DiscoverKind.TRENDING -> "Em alta"
                DiscoverKind.POPULAR -> "Populares"
                DiscoverKind.TOP_RATED -> "Mais bem avaliados"
                DiscoverKind.FAVORITES -> "Mais favoritados"
                DiscoverKind.RECENTLY_UPDATED -> "Atualizados recentemente"
            },
            modifier = Modifier.padding(horizontal = 20.dp),
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(
                items = block.items,
                key = { "${it.provider}:${it.providerId}" },
            ) { item ->
                SearchCompactCard(
                    item = item,
                    onClick = { onResultClick(item) },
                    onSave = onSaveResult?.let { save -> { save(item) } },
                )
            }
        }
    }
}

private fun LazyListScope.catalogItems(
    groups: List<Pair<CatalogItemFormat, List<CatalogItem>>>,
    query: String,
    onResultClick: (CatalogItem) -> Unit,
    onSaveResult: ((CatalogItem) -> Unit)?,
) {
    groups.forEach { (format, groupedItems) ->
        item(key = "result_format_$format", contentType = "result_format") {
            DefaultSkinSectionLabel(
                text = catalogViewFormatLabel(format),
                modifier = Modifier.padding(horizontal = 20.dp),
            )
        }
        items(
            items = groupedItems,
            key = { "result:$format:${it.provider}:${it.providerId}" },
            contentType = { "search_result_row" },
        ) { result ->
            SearchResultRow(
                item = result,
                highlightQuery = query,
                onClick = { onResultClick(result) },
                onSave = onSaveResult?.let { save -> { save(result) } },
                modifier = Modifier.padding(horizontal = 20.dp),
            )
        }
    }
}

@Composable
private fun SearchResultRow(
    item: CatalogItem,
    highlightQuery: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onSave: (() -> Unit)? = null,
) {
    val colors = defaultSkinColors()
    val title = item.preferredDisplayTitle()
    val highlightedTitle = remember(title, highlightQuery) { defaultSkinSearchHighlight(title, highlightQuery) }
    DefaultSkinCard(
        modifier = modifier.fillMaxWidth().testTag("search_result_row")
            .searchWorkActions(onClick, onSave),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TsuzukiDefaultSkinCover(
                data = item.coverUrl,
                contentDescription = title,
                modifier = Modifier.width(64.dp),
                size = TsuzukiDefaultSkinCoverSize.Grid,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = highlightedTitle,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.foreground,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = listOfNotNull(metadataStartYear(item.startDate), catalogViewFormatLabel(item.format))
                        .joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.secondary,
                )
                SearchCompactRatings(
                    scores = item.scores.ifEmpty { listOfNotNull(item.score) },
                    tsuzukiRating = item.tsuzukiRating,
                )
            }
        }
    }
}

@Composable
internal fun SearchCompactCard(
    item: CatalogItem,
    onClick: () -> Unit,
    year: String? = null,
    onForegroundLoadEvent: ((MangaCoverLoadEvent) -> Unit)? = null,
    onAtmosphereLoadEvent: ((MangaCoverLoadEvent) -> Unit)? = null,
    highlightQuery: String = "",
    onSave: (() -> Unit)? = null,
) {
    val colors = defaultSkinColors()
    Column(
        modifier = Modifier
            .width(TsuzukiDefaultSkinCoverSize.Standard.width)
            .searchWorkActions(onClick, onSave)
            .testTag("search_compact_card"),
    ) {
        SearchCompactArtwork(
            data = item.coverUrl,
            title = item.preferredDisplayTitle(),
            modifier = Modifier.fillMaxWidth(),
            onForegroundLoadEvent = onForegroundLoadEvent,
            onAtmosphereLoadEvent = onAtmosphereLoadEvent,
        )
        val title = item.preferredDisplayTitle()
        val highlightedTitle = remember(title, highlightQuery) { defaultSkinSearchHighlight(title, highlightQuery) }
        Text(
            text = highlightedTitle,
            color = colors.foreground,
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            minLines = 1,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 8.dp),
        )
        SearchCompactRatings(
            scores = item.scores.ifEmpty { listOfNotNull(item.score) },
            tsuzukiRating = item.tsuzukiRating,
            modifier = Modifier.padding(top = 5.dp),
        )
        year?.let {
            Text(
                text = it,
                style = MaterialTheme.typography.labelSmall,
                color = colors.secondary,
                modifier = Modifier.padding(top = 3.dp),
            )
        }
    }
}

@Composable
private fun Modifier.searchWorkActions(onClick: () -> Unit, onSave: (() -> Unit)?): Modifier {
    val label = stringResource(MR.strings.add_to_library)
    return defaultSkinHeldMenuClickable(
        onClick = onClick,
        longClickLabel = label,
        actions = onSave?.let {
            listOf(DefaultSkinHeldAction(label, MaterialSymbols.Rounded.BookmarkAdd, it))
        }.orEmpty(),
    )
}

@Composable
internal fun SearchCompactArtwork(
    data: String?,
    title: String,
    modifier: Modifier = Modifier,
    onForegroundLoadEvent: ((MangaCoverLoadEvent) -> Unit)? = null,
    // Kept for call-site compatibility; this surface has no decorative second-artwork request.
    @Suppress("UNUSED_PARAMETER")
    onAtmosphereLoadEvent: ((MangaCoverLoadEvent) -> Unit)? = null,
) {
    TsuzukiDefaultSkinCover(
        data = data,
        contentDescription = title,
        modifier = modifier.testTag("search_compact_artwork_frame"),
        size = TsuzukiDefaultSkinCoverSize.Standard,
        foregroundModifier = Modifier.testTag("search_compact_artwork_foreground"),
        onLoadEvent = onForegroundLoadEvent,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SearchCompactRatings(
    scores: List<CatalogScore>,
    tsuzukiRating: TsuzukiRating?,
    modifier: Modifier = Modifier,
) {
    if (scores.isEmpty() && tsuzukiRating == null) return
    val colors = defaultSkinColors()
    val visibleScores = scores.take(if (tsuzukiRating == null) 2 else 1)
    val hiddenCount = (scores.size - visibleScores.size).coerceAtLeast(0)
    FlowRow(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        tsuzukiRating?.let { rating ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Image(
                    painter = painterResource(R.drawable.tsuzuki_rating),
                    contentDescription = "Tsuzuki Rating",
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = String.format(java.util.Locale.US, "%.1f", rating.value),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.foreground,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        visibleScores.forEach { score ->
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IntegrationBrandIcon(providerId = score.provider, size = 16.dp)
                Text(
                    text = ratingScaleLabel(score.provider, score.value, score.maxValue),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.foreground,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        if (hiddenCount > 0) {
            Text(
                text = "+$hiddenCount",
                style = MaterialTheme.typography.labelSmall,
                color = colors.foreground,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

private val FORMAT_ORDER = listOf(
    CatalogItemFormat.MANGA,
    CatalogItemFormat.MANHWA,
    CatalogItemFormat.MANHUA,
    CatalogItemFormat.WEBTOON,
    CatalogItemFormat.ONE_SHOT,
    CatalogItemFormat.NOVEL,
    CatalogItemFormat.DOUJIN,
)

@Composable
private fun MessageContent(
    message: String,
    action: String? = null,
    onAction: (() -> Unit)? = null,
) {
    val colors = defaultSkinColors()
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = message,
            color = colors.secondary,
            style = MaterialTheme.typography.bodyLarge,
        )
        if (action != null && onAction != null) {
            DefaultSkinPrimaryButton(
                text = action,
                onClick = onAction,
                modifier = Modifier.padding(top = 18.dp),
            )
        }
    }
}
