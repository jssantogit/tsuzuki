package eu.kanade.presentation.tsuzuki.collections

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.tsuzuki.components.CatalogViewFilterSheet
import eu.kanade.presentation.tsuzuki.components.CatalogViewFilters
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSecondaryButton
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSecondaryHeader
import eu.kanade.presentation.tsuzuki.components.DefaultSkinTextField
import eu.kanade.presentation.tsuzuki.components.DefaultSkinToolbarAction
import eu.kanade.presentation.tsuzuki.components.TsuzukiDefaultSkinCover
import eu.kanade.presentation.tsuzuki.components.TsuzukiDefaultSkinCoverSize
import eu.kanade.presentation.tsuzuki.components.defaultSkinColors
import eu.kanade.presentation.tsuzuki.components.defaultSkinFilterState
import eu.kanade.presentation.tsuzuki.components.defaultSkinWorkGridColumnCount
import eu.kanade.tachiyomi.ui.tsuzuki.collections.CollectionBrowseScreenState
import eu.kanade.tachiyomi.ui.tsuzuki.collections.FolderCatalogContent
import eu.kanade.tachiyomi.ui.tsuzuki.collections.FolderCatalogScreenState
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.FilterList
import mihon.icons.materialsymbols.rounded.Search
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.integration.model.metadataStartYear
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun CollectionBrowseScreen(
    state: CollectionBrowseScreenState,
    navigateUp: () -> Unit,
    onFolder: (folderId: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val title = (state as? CollectionBrowseScreenState.Ready)?.collection?.title
        ?: stringResource(MR.strings.tsuzuki_collection_title)
    BrowseScaffold(navigateUp, modifier, statusTitle = title) { contentModifier ->
        when (state) {
            CollectionBrowseScreenState.Loading -> BrowseLoading(contentModifier)
            CollectionBrowseScreenState.Missing, is CollectionBrowseScreenState.Error -> BrowseMessage(
                stringResource(MR.strings.tsuzuki_collection_unavailable),
                contentModifier,
            )
            is CollectionBrowseScreenState.Ready -> {
                if (state.collection.folders.isEmpty()) {
                    BrowseMessage(stringResource(MR.strings.tsuzuki_collection_empty), contentModifier)
                } else {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(2),
                        modifier = contentModifier,
                        contentPadding = PaddingValues(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(state.collection.folders, key = { it.folderId }) { folder ->
                            FolderTile(folder, { onFolder(folder.folderId) }, width = null)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun FolderCatalogScreen(
    state: FolderCatalogScreenState,
    navigateUp: () -> Unit,
    onChildFolder: (folderId: String) -> Unit,
    onSelectList: (listId: String) -> Unit,
    onCatalogItem: (CatalogItem) -> Unit,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
    preferredListId: String? = null,
) {
    val ready = state as? FolderCatalogScreenState.Ready
    val requestedList = preferredListId ?: ready?.preferredListId
    val direct = requestedList != null
    val title = if (direct) {
        ready?.folder?.lists?.firstOrNull { it.id == requestedList }?.title
            ?: stringResource(MR.strings.tsuzuki_direct_list_title)
    } else {
        ready?.folder?.title ?: stringResource(MR.strings.tsuzuki_folder_title)
    }
    var query by remember(ready?.folder?.folderId) { mutableStateOf("") }
    var showSearch by remember(ready?.folder?.folderId) { mutableStateOf(false) }
    var filters by remember(ready?.folder?.folderId) { mutableStateOf(CatalogViewFilters()) }
    var showFilters by remember(ready?.folder?.folderId) { mutableStateOf(false) }
    val colors = defaultSkinColors()
    val filterItems = (ready?.content as? FolderCatalogContent.Content)?.items.orEmpty()
    BrowseScaffold(
        navigateUp,
        modifier,
        statusTitle = title,
        actions = {
            if (ready != null) {
                DefaultSkinToolbarAction(
                    onClick = {
                        showSearch = !showSearch
                        if (!showSearch) query = ""
                    },
                    filled = false,
                ) {
                    Icon(MaterialSymbols.Rounded.Search, stringResource(MR.strings.tsuzuki_library_search))
                }
                DefaultSkinToolbarAction(
                    onClick = { showFilters = true },
                    modifier = Modifier.defaultSkinFilterState(filters.active),
                    emphasized = filters.active,
                ) {
                    Icon(
                        MaterialSymbols.Rounded.FilterList,
                        stringResource(MR.strings.tsuzuki_library_filters),
                        tint = if (filters.active) colors.onAccent else colors.foreground,
                    )
                }
            }
        },
    ) { contentModifier ->
        when (state) {
            FolderCatalogScreenState.Loading -> BrowseLoading(contentModifier)
            FolderCatalogScreenState.Missing, is FolderCatalogScreenState.Error -> BrowseMessage(
                stringResource(
                    if (direct) MR.strings.tsuzuki_direct_list_unavailable else MR.strings.tsuzuki_folder_unavailable,
                ),
                contentModifier,
            )
            is FolderCatalogScreenState.Ready -> FolderCatalogReady(
                state,
                query,
                showSearch,
                filters,
                { query = it },
                {
                    query = ""
                    filters = CatalogViewFilters()
                },
                onChildFolder,
                onSelectList,
                onCatalogItem,
                onLoadMore,
                onRetry,
                contentModifier,
            )
        }
    }
    if (showFilters) {
        CatalogViewFilterSheet(filterItems, filters, { filters = it }, { showFilters = false })
    }
}

@Composable
private fun FolderCatalogReady(
    state: FolderCatalogScreenState.Ready,
    query: String,
    showSearch: Boolean,
    filters: CatalogViewFilters,
    onQueryChange: (String) -> Unit,
    onClearView: () -> Unit,
    onChildFolder: (String) -> Unit,
    onSelectList: (String) -> Unit,
    onCatalogItem: (CatalogItem) -> Unit,
    onLoadMore: () -> Unit,
    onRetry: () -> Unit,
    modifier: Modifier,
) {
    val colors = defaultSkinColors()
    val direct = state.preferredListId != null
    val enabledLists = state.folder.lists.filter { it.enabled }.sortedWith(compareBy({ it.sortOrder }, { it.id }))
    BoxWithConstraints(modifier) {
        LazyVerticalGrid(
            columns = GridCells.Fixed(defaultSkinWorkGridColumnCount(maxWidth)),
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (showSearch) {
                item(key = "folder_search", span = { GridItemSpan(maxLineSpan) }) {
                    DefaultSkinTextField(
                        value = query,
                        onValueChange = onQueryChange,
                        modifier = Modifier.fillMaxWidth(),
                        label = stringResource(MR.strings.tsuzuki_library_search),
                        placeholder = stringResource(MR.strings.tsuzuki_library_search),
                        showLabel = false,
                    )
                }
            }
            if (!direct && state.folder.childFolders.isNotEmpty()) {
                item(key = "child_folders", span = { GridItemSpan(maxLineSpan) }) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                        items(state.folder.childFolders, key = { it.folderId }) { child ->
                            FolderTile(child, { onChildFolder(child.folderId) })
                        }
                    }
                }
            }
            if (state.showListSelector) {
                item(key = "list_selector", span = { GridItemSpan(maxLineSpan) }) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(24.dp)) {
                        items(enabledLists, key = { it.id }) { list ->
                            val selected = state.selectedListId == list.id
                            Column(
                                modifier = Modifier.width(IntrinsicSize.Min).heightIn(min = 48.dp)
                                    .selectable(selected, role = Role.Tab, onClick = { onSelectList(list.id) }),
                                verticalArrangement = Arrangement.Bottom,
                            ) {
                                Text(
                                    list.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                    color = if (selected) {
                                        colors.foreground
                                    } else {
                                        colors.secondary
                                    },
                                    modifier = Modifier.padding(vertical = 12.dp),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Box(
                                    Modifier.fillMaxWidth().height(2.dp).background(
                                        if (selected) {
                                            colors.foreground
                                        } else {
                                            androidx.compose.ui.graphics.Color.Transparent
                                        },
                                    ),
                                )
                            }
                        }
                    }
                }
            }
            when (val content = state.content) {
                FolderCatalogContent.Idle -> item(key = "idle", span = { GridItemSpan(maxLineSpan) }) {
                    Text(
                        stringResource(
                            if (direct) {
                                MR.strings.tsuzuki_direct_list_unavailable
                            } else {
                                MR.strings.tsuzuki_folder_no_lists
                            },
                        ),
                        style = MaterialTheme.typography.bodyMedium,
                        color = colors.secondary,
                    )
                }
                FolderCatalogContent.Loading -> item(key = "loading", span = { GridItemSpan(maxLineSpan) }) {
                    BrowseLoading(Modifier.fillMaxWidth().padding(24.dp))
                }
                is FolderCatalogContent.Error -> item(key = "error", span = { GridItemSpan(maxLineSpan) }) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            stringResource(MR.strings.tsuzuki_catalog_error),
                            color = colors.secondary,
                        )
                        DefaultSkinSecondaryButton(text = stringResource(MR.strings.action_retry), onClick = onRetry)
                    }
                }
                is FolderCatalogContent.Content -> {
                    val visibleItems = content.items.filter { filters.matches(it, query) }
                    if (visibleItems.isEmpty()) {
                        item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                            val filtered = filters.active || query.isNotBlank()
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text(
                                    stringResource(
                                        if (filtered && content.nextCursor != null) {
                                            MR.strings.tsuzuki_browse_filtered_page_empty
                                        } else if (filtered) {
                                            MR.strings.tsuzuki_browse_filtered_empty
                                        } else {
                                            MR.strings.tsuzuki_catalog_empty
                                        },
                                    ),
                                    color = colors.secondary,
                                    style = MaterialTheme.typography.bodyMedium,
                                    textAlign = TextAlign.Center,
                                )
                                if (filtered) {
                                    DefaultSkinSecondaryButton(
                                        text = stringResource(MR.strings.tsuzuki_browse_clear_view),
                                        onClick = onClearView,
                                    )
                                }
                            }
                        }
                    } else {
                        items(visibleItems, key = { "${it.provider}:${it.providerId}" }) { item ->
                            CatalogGridItem(item, { onCatalogItem(item) })
                        }
                    }
                    if (content.nextCursor != null) {
                        item(key = "load_more", span = { GridItemSpan(maxLineSpan) }) {
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                DefaultSkinSecondaryButton(
                                    text = stringResource(MR.strings.tsuzuki_catalog_load_more),
                                    onClick = onLoadMore,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BrowseScaffold(
    navigateUp: () -> Unit,
    modifier: Modifier,
    statusTitle: String,
    actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {},
    content: @Composable (Modifier) -> Unit,
) {
    val colors = defaultSkinColors()
    Scaffold(
        modifier = modifier,
        containerColor = colors.canvas,
        contentColor = colors.foreground,
        topBar = {
            DefaultSkinSecondaryHeader(
                title = statusTitle,
                onBack = navigateUp,
                modifier = Modifier.background(colors.canvas).statusBarsPadding().padding(horizontal = 16.dp),
                actions = actions,
            )
        },
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).background(colors.canvas)) {
            content(Modifier.fillMaxSize())
        }
    }
}

@Composable
private fun CatalogGridItem(item: CatalogItem, onClick: () -> Unit) {
    val colors = defaultSkinColors()
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.TopCenter,
        propagateMinConstraints = false,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth()
                .clickable(role = Role.Button, onClick = onClick),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TsuzukiDefaultSkinCover(
                data = item.coverUrl,
                contentDescription = item.title,
                size = TsuzukiDefaultSkinCoverSize.Grid,
            )
            Text(
                item.title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = colors.foreground,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                metadataStartYear(item.startDate).orEmpty(),
                style = MaterialTheme.typography.bodySmall,
                color = colors.secondary,
                maxLines = 1,
            )
        }
    }
}

@Composable
private fun BrowseLoading(modifier: Modifier = Modifier) {
    Box(modifier, contentAlignment = Alignment.Center) {
        CircularProgressIndicator(color = defaultSkinColors().accent)
    }
}

@Composable
private fun BrowseMessage(message: String, modifier: Modifier = Modifier) {
    val colors = defaultSkinColors()
    Box(modifier.padding(24.dp), contentAlignment = Alignment.Center) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyLarge,
            color = colors.secondary,
            textAlign = TextAlign.Center,
        )
    }
}
