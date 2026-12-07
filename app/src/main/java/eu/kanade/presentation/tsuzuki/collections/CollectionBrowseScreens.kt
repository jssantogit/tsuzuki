package eu.kanade.presentation.tsuzuki.collections

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.theme.ambient.AmbientArtworkScope
import eu.kanade.presentation.tsuzuki.components.CatalogViewFilterSheet
import eu.kanade.presentation.tsuzuki.components.CatalogViewFilters
import eu.kanade.presentation.tsuzuki.components.DefaultSkinCard
import eu.kanade.presentation.tsuzuki.components.DefaultSkinHeldAction
import eu.kanade.presentation.tsuzuki.components.DefaultSkinHeldMenuHost
import eu.kanade.presentation.tsuzuki.components.DefaultSkinPanelTabs
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSecondaryButton
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSecondaryHeader
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSectionLabel
import eu.kanade.presentation.tsuzuki.components.DefaultSkinShape
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSpacing
import eu.kanade.presentation.tsuzuki.components.DefaultSkinTextField
import eu.kanade.presentation.tsuzuki.components.DefaultSkinToolbarAction
import eu.kanade.presentation.tsuzuki.components.TsuzukiDefaultSkinCover
import eu.kanade.presentation.tsuzuki.components.TsuzukiDefaultSkinCoverSize
import eu.kanade.presentation.tsuzuki.components.defaultSkinCanvas
import eu.kanade.presentation.tsuzuki.components.defaultSkinColors
import eu.kanade.presentation.tsuzuki.components.defaultSkinFilterState
import eu.kanade.presentation.tsuzuki.components.defaultSkinHeldMenuClickable
import eu.kanade.presentation.tsuzuki.components.defaultSkinWorkGridColumnCount
import eu.kanade.tachiyomi.ui.tsuzuki.collections.CollectionBrowseScreenState
import eu.kanade.tachiyomi.ui.tsuzuki.collections.FolderCatalogContent
import eu.kanade.tachiyomi.ui.tsuzuki.collections.FolderCatalogScreenState
import kotlinx.coroutines.flow.first
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Add
import mihon.icons.materialsymbols.rounded.BookmarkAdd
import mihon.icons.materialsymbols.rounded.Edit
import mihon.icons.materialsymbols.rounded.FilterList
import mihon.icons.materialsymbols.rounded.Folder
import mihon.icons.materialsymbols.rounded.Search
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.preferredDisplayTitle
import tachiyomi.domain.tsuzuki.collections.model.CollectionDisplayMode
import tachiyomi.domain.tsuzuki.collections.model.CollectionList
import tachiyomi.domain.tsuzuki.home.model.HomeFolderBrowse
import tachiyomi.domain.tsuzuki.home.model.HomeFolderTile
import tachiyomi.domain.tsuzuki.integration.model.metadataStartYear
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun CollectionBrowseScreen(
    state: CollectionBrowseScreenState,
    navigateUp: () -> Unit,
    onFolder: (folderId: String) -> Unit,
    modifier: Modifier = Modifier,
    onCreateFolder: (() -> Unit)? = null,
    onEditFolder: ((String) -> Unit)? = null,
) {
    AmbientArtworkScope("collection-directory") {
        val title = (state as? CollectionBrowseScreenState.Ready)?.collection?.title
            ?: stringResource(MR.strings.tsuzuki_collection_title)
        BrowseScaffold(
            navigateUp,
            modifier,
            statusTitle = title,
            actions = {
                if (state is CollectionBrowseScreenState.Ready) {
                    onCreateFolder?.let { create ->
                        DefaultSkinToolbarAction(onClick = create) {
                            Icon(MaterialSymbols.Rounded.Add, stringResource(MR.strings.tsuzuki_collections_new_folder))
                        }
                    }
                }
            },
        ) { contentModifier ->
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
                        LazyColumn(
                            modifier = contentModifier,
                            contentPadding = PaddingValues(
                                horizontal = DefaultSkinSpacing.PageHorizontal,
                                vertical = 12.dp,
                            ),
                            verticalArrangement = Arrangement.spacedBy(DefaultSkinSpacing.Group),
                        ) {
                            item(key = "folder_count") {
                                DefaultSkinSectionLabel(
                                    pluralStringResource(
                                        MR.plurals.tsuzuki_collections_admin_folder_count,
                                        state.collection.folders.size,
                                        state.collection.folders.size,
                                    ),
                                )
                            }
                            item(key = "folder_directory") {
                                BrowseFolderDirectory(state.collection.folders, onFolder, onEditFolder)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FolderRowsContent(
    folder: HomeFolderBrowse,
    preview: suspend (CollectionList) -> FolderCatalogContent,
    onChildFolder: (String) -> Unit,
    onOpenList: (String) -> Unit,
    onCatalogItem: (CatalogItem) -> Unit,
    onSaveCatalogItem: ((CatalogItem) -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val enabledLists = folder.lists.filter { it.enabled && it.deletedAt == null }
        .sortedWith(compareBy({ it.sortOrder }, { it.id }))
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (folder.childFolders.isNotEmpty()) {
            item(key = "child_folders") {
                Column(Modifier.padding(horizontal = DefaultSkinSpacing.PageHorizontal)) {
                    DefaultSkinSectionLabel(stringResource(MR.strings.tsuzuki_browse_folders))
                    BrowseFolderDirectory(folder.childFolders, onChildFolder)
                }
            }
        }
        if (enabledLists.isEmpty() && folder.childFolders.isEmpty()) {
            item(key = "empty") {
                Text(
                    text = stringResource(MR.strings.tsuzuki_folder_no_lists),
                    modifier = Modifier.padding(horizontal = DefaultSkinSpacing.PageHorizontal),
                    color = defaultSkinColors().secondary,
                )
            }
        }
        items(enabledLists, key = { it.id }) { list ->
            CollectionCatalogPreview(
                list = list,
                preview = preview,
                onOpenList = { onOpenList(list.id) },
                onCatalogItem = onCatalogItem,
                onSaveCatalogItem = onSaveCatalogItem,
            )
        }
    }
}

@Composable
private fun CollectionCatalogPreview(
    list: CollectionList,
    preview: suspend (CollectionList) -> FolderCatalogContent,
    onOpenList: () -> Unit,
    onCatalogItem: (CatalogItem) -> Unit,
    onSaveCatalogItem: ((CatalogItem) -> Unit)?,
) {
    val colors = defaultSkinColors()
    var content by remember(list) { mutableStateOf<FolderCatalogContent>(FolderCatalogContent.Loading) }
    var retry by remember(list) { mutableStateOf(0) }
    LaunchedEffect(list, retry) {
        content = FolderCatalogContent.Loading
        content = preview(list)
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = DefaultSkinSpacing.PageHorizontal),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.weight(1f)) {
                DefaultSkinSectionLabel(list.title)
            }
            DefaultSkinSecondaryButton(
                text = stringResource(MR.strings.tsuzuki_details_view_all),
                onClick = onOpenList,
            )
        }
        when (val state = content) {
            FolderCatalogContent.Idle -> Unit
            FolderCatalogContent.Loading -> BrowseLoading(Modifier.fillMaxWidth().heightIn(min = 120.dp))
            is FolderCatalogContent.Error -> Box(
                Modifier.padding(horizontal = DefaultSkinSpacing.PageHorizontal),
            ) {
                DefaultSkinSecondaryButton(
                    text = stringResource(MR.strings.action_retry),
                    onClick = { retry += 1 },
                )
            }
            is FolderCatalogContent.Content -> {
                if (state.items.isEmpty()) {
                    Text(
                        stringResource(MR.strings.tsuzuki_catalog_empty),
                        modifier = Modifier.padding(horizontal = DefaultSkinSpacing.PageHorizontal),
                        color = colors.secondary,
                    )
                } else {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = DefaultSkinSpacing.PageHorizontal),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        items(state.items, key = { "${it.provider}:${it.providerId}" }) { item ->
                            Box(Modifier.width(112.dp)) {
                                CatalogGridItem(
                                    item = item,
                                    onClick = { onCatalogItem(item) },
                                    onSave = onSaveCatalogItem?.let { save -> { save(item) } },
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
    onSaveCatalogItem: ((CatalogItem) -> Unit)? = null,
    preview: (suspend (CollectionList) -> FolderCatalogContent)? = null,
    onOpenList: ((String) -> Unit)? = null,
    onCreateFolder: (() -> Unit)? = null,
    onEditFolder: (() -> Unit)? = null,
    onSelectAll: (() -> Unit)? = null,
) {
    val ready = state as? FolderCatalogScreenState.Ready
    val requestedList = preferredListId ?: ready?.preferredListId
    val direct = requestedList != null
    val rows = !direct && ready?.folder?.displayMode == CollectionDisplayMode.ROWS &&
        preview != null && onOpenList != null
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
    AmbientArtworkScope(listOf(ready?.folder?.folderId, requestedList, filters)) {
        val colors = defaultSkinColors()
        val filterItems = (ready?.content as? FolderCatalogContent.Content)?.items.orEmpty()
        BrowseScaffold(
            navigateUp,
            modifier,
            statusTitle = title,
            overlayContent = {
                if (showFilters) {
                    CatalogViewFilterSheet(filterItems, filters, { filters = it }, { showFilters = false })
                }
            },
            actions = {
                onCreateFolder?.let { create ->
                    DefaultSkinToolbarAction(onClick = create) {
                        Icon(MaterialSymbols.Rounded.Add, stringResource(MR.strings.tsuzuki_collections_new_folder))
                    }
                }
                onEditFolder?.let { edit ->
                    DefaultSkinToolbarAction(onClick = edit) {
                        Icon(MaterialSymbols.Rounded.Edit, stringResource(MR.strings.tsuzuki_collections_edit))
                    }
                }
                if (ready != null && !rows) {
                    DefaultSkinToolbarAction(
                        onClick = {
                            showSearch = !showSearch
                            if (!showSearch) query = ""
                        },
                        filled = colors.isProgressive,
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
            Column(contentModifier) {
                Box(Modifier.fillMaxWidth().weight(1f)) {
                    when (state) {
                        FolderCatalogScreenState.Loading -> BrowseLoading(Modifier.fillMaxSize())
                        FolderCatalogScreenState.Missing, is FolderCatalogScreenState.Error -> BrowseMessage(
                            stringResource(
                                if (direct) {
                                    MR.strings.tsuzuki_direct_list_unavailable
                                } else {
                                    MR.strings.tsuzuki_folder_unavailable
                                },
                            ),
                            Modifier.fillMaxSize(),
                        )
                        is FolderCatalogScreenState.Ready -> if (rows && preview != null && onOpenList != null) {
                            FolderRowsContent(
                                folder = state.folder,
                                preview = preview,
                                onChildFolder = onChildFolder,
                                onOpenList = onOpenList,
                                onCatalogItem = onCatalogItem,
                                onSaveCatalogItem = onSaveCatalogItem,
                                modifier = Modifier.fillMaxSize(),
                            )
                        } else {
                            FolderCatalogReady(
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
                                Modifier.fillMaxSize(),
                                onSaveCatalogItem,
                                onSelectAll,
                            )
                        }
                    }
                }
            }
        }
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
    onSaveCatalogItem: ((CatalogItem) -> Unit)?,
    onSelectAll: (() -> Unit)?,
) {
    val colors = defaultSkinColors()
    val direct = state.preferredListId != null
    val enabledLists = state.folder.lists.filter { it.enabled && it.deletedAt == null }
        .sortedWith(compareBy({ it.sortOrder }, { it.id }))
    val gridState = rememberLazyGridState()
    LaunchedEffect(state.folder.folderId, state.selectedListId, state.selectedAll) {
        gridState.scrollToItem(0)
    }
    val page = state.content as? FolderCatalogContent.Content
    val visibleItems = page?.items.orEmpty().filter { filters.matches(it, query) }
    LaunchedEffect(state.folder.folderId, state.selectedListId, state.selectedAll, page, filters, query) {
        if (page == null || !page.hasMore || page.isLoadingMore || page.pageLoadFailed ||
            !page.autoLoadAllowed || visibleItems.isEmpty() || filters.active || query.isNotBlank()
        ) {
            return@LaunchedEffect
        }
        snapshotFlow {
            val layout = gridState.layoutInfo
            val last = layout.visibleItemsInfo.lastOrNull()?.index ?: -1
            layout.totalItemsCount > 0 && last >= (layout.totalItemsCount - 6).coerceAtLeast(0)
        }.first { it }
        onLoadMore()
    }
    BoxWithConstraints(modifier) {
        LazyVerticalGrid(
            state = gridState,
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
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        DefaultSkinSectionLabel(stringResource(MR.strings.tsuzuki_browse_folders))
                        BrowseFolderDirectory(state.folder.childFolders, onChildFolder)
                    }
                }
            }
            if (state.showListSelector) {
                item(key = "list_selector", span = { GridItemSpan(maxLineSpan) }) {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        DefaultSkinSectionLabel(stringResource(MR.strings.tsuzuki_browse_lists))
                        val allLabel = stringResource(MR.strings.all)
                        val tabs = buildList<Pair<String?, String>> {
                            if (state.showAllTab && onSelectAll != null) add(null to allLabel)
                            enabledLists.forEach { add(it.id to it.title) }
                        }
                        val selectedIndex = tabs.indexOfFirst { (id, _) ->
                            if (id == null) state.selectedAll else !state.selectedAll && id == state.selectedListId
                        }
                        val selectTab: (String?) -> Unit = { id ->
                            if (id == null) onSelectAll?.invoke() else onSelectList(id)
                        }
                        if (tabs.size in 2..3 && tabs.all { it.second.length <= 16 }) {
                            DefaultSkinPanelTabs(
                                labels = tabs.map { it.second },
                                selectedIndex = selectedIndex,
                                onSelect = { index -> selectTab(tabs[index].first) },
                            )
                        } else {
                            LazyRow(
                                modifier = Modifier.selectableGroup(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                items(tabs, key = { (id, _) -> id?.let { "list:$it" } ?: "all" }) { (id, title) ->
                                    val selected = if (id == null) {
                                        state.selectedAll
                                    } else {
                                        !state.selectedAll && id == state.selectedListId
                                    }
                                    Box(
                                        modifier = Modifier.widthIn(max = 240.dp)
                                            .heightIn(min = 48.dp)
                                            .clip(DefaultSkinShape.Pill)
                                            .background(if (selected) colors.surfaceMuted else Color.Transparent)
                                            .selectable(selected, role = Role.Tab, onClick = { selectTab(id) })
                                            .padding(horizontal = 14.dp, vertical = 10.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            text = title,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = if (selected) colors.foreground else colors.secondary,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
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
                    if (visibleItems.isEmpty() && !content.isLoadingMore && !content.pageLoadFailed) {
                        item(key = "empty", span = { GridItemSpan(maxLineSpan) }) {
                            val filtered = filters.active || query.isNotBlank()
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                Text(
                                    stringResource(
                                        if (filtered && content.hasMore) {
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
                            CatalogGridItem(
                                item = item,
                                onClick = { onCatalogItem(item) },
                                onSave = onSaveCatalogItem?.let { save -> { save(item) } },
                            )
                        }
                    }
                    if (content.hasMore || content.pageLoadFailed || content.isLoadingMore) {
                        item(key = "load_more", span = { GridItemSpan(maxLineSpan) }) {
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                when {
                                    content.isLoadingMore -> CircularProgressIndicator(Modifier.size(28.dp))
                                    content.pageLoadFailed -> DefaultSkinSecondaryButton(
                                        text = stringResource(MR.strings.action_retry),
                                        onClick = onRetry,
                                    )
                                    else -> DefaultSkinSecondaryButton(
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
}

@Composable
private fun BrowseScaffold(
    navigateUp: () -> Unit,
    modifier: Modifier,
    statusTitle: String,
    actions: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {},
    overlayContent: @Composable () -> Unit = {},
    content: @Composable (Modifier) -> Unit,
) {
    val colors = defaultSkinColors()
    DefaultSkinHeldMenuHost {
        Scaffold(
            modifier = if (colors.isProgressive) modifier.defaultSkinCanvas(colors) else modifier,
            containerColor = colors.canvasContainer,
            contentColor = colors.foreground,
            topBar = {
                DefaultSkinSecondaryHeader(
                    title = statusTitle,
                    onBack = navigateUp,
                    modifier = Modifier
                        .background(if (colors.isProgressive) Color.Transparent else colors.canvasContainer)
                        .statusBarsPadding().padding(horizontal = 16.dp),
                    actions = actions,
                )
            },
        ) { padding ->
            val canvas = if (colors.isProgressive) Modifier else Modifier.defaultSkinCanvas(colors)
            Box(Modifier.fillMaxSize().padding(padding).then(canvas)) {
                content(Modifier.fillMaxSize())
            }
        }
        overlayContent()
    }
}

@Composable
private fun BrowseFolderDirectory(
    folders: List<HomeFolderTile>,
    onFolder: (String) -> Unit,
    onEditFolder: ((String) -> Unit)? = null,
) {
    val colors = defaultSkinColors()
    DefaultSkinCard(modifier = Modifier.fillMaxWidth()) {
        Column {
            folders.forEachIndexed { index, folder ->
                key(folder.folderId) {
                    if (index > 0) {
                        HorizontalDivider(
                            modifier = Modifier.padding(horizontal = 12.dp),
                            color = colors.outline.copy(alpha = 0.5f),
                        )
                    }
                    BrowseFolderRow(
                        folder = folder,
                        onClick = { onFolder(folder.folderId) },
                        onEdit = onEditFolder?.let { edit -> { edit(folder.folderId) } },
                    )
                }
            }
        }
    }
}

@Composable
private fun BrowseFolderRow(
    folder: HomeFolderTile,
    onClick: () -> Unit,
    onEdit: (() -> Unit)?,
) {
    val colors = defaultSkinColors()
    val coverFile = rememberCollectionArtworkFile(folder.coverAssetId)
    val actions = if (onEdit == null) {
        emptyList()
    } else {
        listOf(
            CollectionsAdminMenuAction(
                title = stringResource(MR.strings.tsuzuki_collections_edit),
                icon = MaterialSymbols.Rounded.Edit,
                onClick = onEdit,
            ),
        )
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .collectionsHeldMenuClickable(onClick, stringResource(MR.strings.tsuzuki_collections_actions), actions)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (coverFile != null) {
            CollectionArtworkImage(coverFile, Modifier.size(48.dp))
        } else {
            Icon(
                imageVector = MaterialSymbols.Rounded.Folder,
                contentDescription = null,
                tint = colors.secondary,
                modifier = Modifier.size(26.dp),
            )
        }
        Text(
            text = folder.title,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = FontWeight.Medium,
            color = colors.foreground,
        )
    }
}

@Composable
internal fun CatalogGridItem(item: CatalogItem, onClick: () -> Unit, onSave: (() -> Unit)?) {
    val colors = defaultSkinColors()
    val title = item.preferredDisplayTitle()
    val saveLabel = stringResource(MR.strings.add_to_library)
    Box(
        modifier = Modifier.fillMaxWidth(),
        contentAlignment = Alignment.TopCenter,
        propagateMinConstraints = false,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth()
                .defaultSkinHeldMenuClickable(
                    onClick = onClick,
                    longClickLabel = saveLabel,
                    actions = onSave?.let {
                        listOf(DefaultSkinHeldAction(saveLabel, MaterialSymbols.Rounded.BookmarkAdd, it))
                    }.orEmpty(),
                ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TsuzukiDefaultSkinCover(
                data = item.coverUrl,
                contentDescription = title,
                size = TsuzukiDefaultSkinCoverSize.Grid,
            )
            Text(
                title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
                color = colors.foreground,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            metadataStartYear(item.startDate)?.let { year ->
                Text(
                    year,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.secondary,
                    maxLines = 1,
                )
            }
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
