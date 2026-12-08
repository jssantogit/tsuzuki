package eu.kanade.presentation.tsuzuki.collections

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.tsuzuki.components.DefaultSkinChoiceChip
import eu.kanade.presentation.tsuzuki.components.DefaultSkinShape
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSpacing
import eu.kanade.presentation.tsuzuki.components.defaultSkinColors
import eu.kanade.tachiyomi.ui.tsuzuki.collections.CollectionDraftPreviewState
import eu.kanade.tachiyomi.ui.tsuzuki.collections.CollectionFilterLookupKey
import eu.kanade.tachiyomi.ui.tsuzuki.collections.CollectionFilterLookupState
import eu.kanade.tachiyomi.ui.tsuzuki.collections.CollectionFolderDraft
import eu.kanade.tachiyomi.ui.tsuzuki.collections.CollectionFolderUiModel
import eu.kanade.tachiyomi.ui.tsuzuki.collections.CollectionListDraft
import eu.kanade.tachiyomi.ui.tsuzuki.collections.CollectionUiModel
import eu.kanade.tachiyomi.ui.tsuzuki.collections.CollectionsAction
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Add
import mihon.icons.materialsymbols.rounded.ContentCopy
import mihon.icons.materialsymbols.rounded.Delete
import mihon.icons.materialsymbols.rounded.Edit
import mihon.icons.materialsymbols.rounded.Folder
import sh.calvin.reorderable.ReorderableItem
import sh.calvin.reorderable.rememberReorderableLazyListState
import tachiyomi.domain.tsuzuki.collections.capability.CollectionProviderDescriptor
import tachiyomi.domain.tsuzuki.collections.capability.ProviderQueryCapabilities
import tachiyomi.domain.tsuzuki.collections.model.CollectionDisplayMode
import tachiyomi.domain.tsuzuki.collections.model.CollectionList
import tachiyomi.domain.tsuzuki.collections.model.CollectionOrigin
import tachiyomi.domain.tsuzuki.collections.model.CollectionTileFormat
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import java.util.UUID

@Composable
internal fun CollectionEditorScreen(
    graph: CollectionUiModel?,
    providerDescriptors: List<CollectionProviderDescriptor> = emptyList(),
    providerCapabilities: Map<String, ProviderQueryCapabilities> = emptyMap(),
    draftPreviewState: CollectionDraftPreviewState = CollectionDraftPreviewState.Idle,
    filterLookupStates: Map<CollectionFilterLookupKey, CollectionFilterLookupState> = emptyMap(),
    onFilterLookup: (String, String, String) -> Unit = { _, _, _ -> },
    onAction: (CollectionsAction) -> Unit,
    onDelete: (DeleteTarget) -> Unit,
    onClose: () -> Unit,
) {
    val collection = graph?.collection
    var displayMode by rememberSaveable(collection?.id) {
        mutableStateOf(collection?.displayMode ?: CollectionDisplayMode.ROWS)
    }
    var showAllTab by rememberSaveable(collection?.id) { mutableStateOf(collection?.showAllTab ?: true) }
    var landscapeMode by rememberSaveable(collection?.id) { mutableStateOf(collection?.landscapeMode ?: false) }
    var title by remember(collection?.id) { mutableStateOf(collection?.title.orEmpty()) }
    var draftFolders by remember(collection?.id) { mutableStateOf(emptyList<DraftFolderEntry>()) }
    var folderEditor by remember(collection?.id) { mutableStateOf<CollectionFolderEditorRoute?>(null) }

    val rootFolders = graph?.folders
        ?.filter { it.depth == 0 }
        .orEmpty()
    var displayedFolders by remember(rootFolders) { mutableStateOf(rootFolders) }

    folderEditor?.let { route ->
        when (route) {
            CollectionFolderEditorRoute.NewDraft -> {
                FolderEditorScreen(
                    collectionId = null,
                    parentFolderId = null,
                    existing = null,
                    initialDraft = null,
                    providerDescriptors = providerDescriptors,
                    providerCapabilities = providerCapabilities,
                    draftPreviewState = draftPreviewState,
                    filterLookupStates = filterLookupStates,
                    onFilterLookup = onFilterLookup,
                    onSubmitDraft = { draft ->
                        draftFolders = draftFolders + DraftFolderEntry(
                            key = UUID.randomUUID().toString(),
                            draft = draft,
                        )
                        folderEditor = null
                    },
                    onAction = onAction,
                    onDelete = onDelete,
                    onClose = { folderEditor = null },
                )
            }

            is CollectionFolderEditorRoute.EditDraft -> {
                val entry = draftFolders.firstOrNull { it.key == route.key }
                if (entry == null) {
                    folderEditor = null
                } else {
                    FolderEditorScreen(
                        collectionId = null,
                        parentFolderId = null,
                        existing = null,
                        initialDraft = entry.draft,
                        providerDescriptors = providerDescriptors,
                        providerCapabilities = providerCapabilities,
                        draftPreviewState = draftPreviewState,
                        filterLookupStates = filterLookupStates,
                        onFilterLookup = onFilterLookup,
                        onSubmitDraft = { draft ->
                            draftFolders = draftFolders.map {
                                if (it.key == route.key) it.copy(draft = draft) else it
                            }
                            folderEditor = null
                        },
                        onAction = onAction,
                        onDelete = onDelete,
                        onClose = { folderEditor = null },
                    )
                }
            }

            CollectionFolderEditorRoute.NewPersisted -> {
                val collectionId = collection?.id
                if (collectionId == null) {
                    folderEditor = null
                } else {
                    FolderEditorScreen(
                        collectionId = collectionId,
                        parentFolderId = null,
                        existing = null,
                        initialDraft = null,
                        onSubmitDraft = null,
                        providerDescriptors = providerDescriptors,
                        providerCapabilities = providerCapabilities,
                        draftPreviewState = draftPreviewState,
                        filterLookupStates = filterLookupStates,
                        onFilterLookup = onFilterLookup,
                        onAction = onAction,
                        onDelete = onDelete,
                        onClose = { folderEditor = null },
                    )
                }
            }

            is CollectionFolderEditorRoute.EditPersisted -> {
                val model = graph?.folders?.firstOrNull { it.folder.id == route.folderId }
                if (model == null) {
                    folderEditor = null
                } else {
                    FolderEditorScreen(
                        collectionId = model.folder.collectionId,
                        parentFolderId = model.folder.parentFolderId,
                        existing = model,
                        initialDraft = null,
                        onSubmitDraft = null,
                        providerDescriptors = providerDescriptors,
                        providerCapabilities = providerCapabilities,
                        draftPreviewState = draftPreviewState,
                        filterLookupStates = filterLookupStates,
                        onFilterLookup = onFilterLookup,
                        onAction = onAction,
                        onDelete = onDelete,
                        onClose = { folderEditor = null },
                    )
                }
            }
        }
        return
    }

    BackHandler(onBack = onClose)

    val listState = rememberLazyListState()
    val persistentMode = collection != null
    val folderCount = if (persistentMode) displayedFolders.size else draftFolders.size
    val reorderableState = rememberReorderableLazyListState(listState) { from, to ->
        val fromIndex = from.index - COLLECTION_EDITOR_HEADER_ITEMS
        val toIndex = to.index - COLLECTION_EDITOR_HEADER_ITEMS
        if (persistentMode) {
            if (fromIndex in displayedFolders.indices && toIndex in displayedFolders.indices) {
                displayedFolders = displayedFolders.toMutableList().apply {
                    add(toIndex, removeAt(fromIndex))
                }
            }
        } else if (fromIndex in draftFolders.indices && toIndex in draftFolders.indices) {
            draftFolders = draftFolders.toMutableList().apply {
                add(toIndex, removeAt(fromIndex))
            }
        }
    }

    CollectionsAdminEditorPage(
        title = stringResource(
            if (persistentMode) {
                MR.strings.tsuzuki_collections_admin_edit_collection
            } else {
                MR.strings.tsuzuki_collections_admin_new_collection
            },
        ),
        onBack = onClose,
        footerLabel = stringResource(
            if (persistentMode) {
                MR.strings.tsuzuki_collections_admin_save_changes
            } else {
                MR.strings.tsuzuki_collections_admin_create_collection
            },
        ),
        footerEnabled = title.isNotBlank(),
        onFooterClick = {
            if (persistentMode) {
                if (title.trim() != collection.title || collection.coverAssetId != null ||
                    displayMode != collection.displayMode || showAllTab != collection.showAllTab ||
                    landscapeMode != collection.landscapeMode
                ) {
                    onAction(
                        CollectionsAction.RenameCollection(
                            collection = collection,
                            title = title.trim(),
                            displayMode = displayMode,
                            showAllTab = showAllTab,
                            landscapeMode = landscapeMode,
                        ),
                    )
                }
            } else {
                onAction(
                    CollectionsAction.CreateCollection(
                        title = title.trim(),
                        folders = draftFolders.map(DraftFolderEntry::draft),
                        displayMode = displayMode,
                        showAllTab = showAllTab,
                        landscapeMode = landscapeMode,
                    ),
                )
            }
            onClose()
        },
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            state = listState,
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                start = 20.dp,
                end = 20.dp,
                top = 12.dp,
                bottom = 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(DefaultSkinSpacing.Group),
        ) {
            item(key = "basic") {
                Column(verticalArrangement = Arrangement.spacedBy(DefaultSkinSpacing.Group)) {
                    CollectionsAdminNameField(
                        value = title,
                        onValueChange = { title = it },
                        label = stringResource(MR.strings.tsuzuki_collections_admin_collection_name),
                    )
                    EditorSectionLabel(stringResource(MR.strings.tsuzuki_collection_display_mode))
                    CollectionSettingSwitchPill(
                        startLabel = stringResource(MR.strings.tsuzuki_collection_display_rows),
                        endLabel = stringResource(MR.strings.tsuzuki_collection_display_tabs),
                        checked = displayMode == CollectionDisplayMode.TABS,
                        onCheckedChange = { checked ->
                            displayMode = if (checked) CollectionDisplayMode.TABS else CollectionDisplayMode.ROWS
                        },
                    )
                    if (displayMode == CollectionDisplayMode.TABS) {
                        CollectionSettingSwitchPill(
                            startLabel = stringResource(MR.strings.tsuzuki_collection_show_all_tab),
                            checked = showAllTab,
                            onCheckedChange = { showAllTab = it },
                        )
                    }
                    EditorSectionLabel(stringResource(MR.strings.tsuzuki_collection_home_layout))
                    CollectionSettingSwitchPill(
                        startLabel = stringResource(MR.strings.tsuzuki_collection_home_landscape_mode),
                        checked = landscapeMode,
                        onCheckedChange = { landscapeMode = it },
                    )
                    Text(
                        text = stringResource(MR.strings.tsuzuki_collection_home_landscape_mode_summary),
                        style = MaterialTheme.typography.bodySmall,
                        color = defaultSkinColors().secondary,
                    )
                }
            }

            item(key = "folders_header") {
                CollectionsAdminSectionHeader(
                    title = stringResource(MR.strings.tsuzuki_collections_admin_folders),
                    actionLabel = stringResource(MR.strings.tsuzuki_collections_admin_add_folder),
                    addAction = true,
                    onAction = {
                        folderEditor = if (persistentMode) {
                            CollectionFolderEditorRoute.NewPersisted
                        } else {
                            CollectionFolderEditorRoute.NewDraft
                        }
                    },
                )
            }

            if (folderCount == 0) {
                item(key = "empty_folders") {
                    val colors = defaultSkinColors()
                    CollectionsAdminSurface {
                        Text(
                            text = stringResource(MR.strings.tsuzuki_collections_no_folders),
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                            color = colors.secondary,
                            style = MaterialTheme.typography.bodyMedium,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    }
                }
            }

            if (persistentMode) {
                items(
                    items = displayedFolders,
                    key = { it.folder.id },
                ) { model ->
                    val reorderEnabled = displayedFolders.size > 1
                    ReorderableItem(
                        state = reorderableState,
                        key = model.folder.id,
                        enabled = reorderEnabled,
                    ) { isDragging ->
                        EditorFolderCard(
                            title = model.folder.title,
                            listCount = model.lists.size,
                            coverAssetId = model.folder.coverAssetId,
                            deleteLabel = stringResource(
                                if (model.folder.origin == CollectionOrigin.SYSTEM) {
                                    MR.strings.tsuzuki_collections_hide
                                } else {
                                    MR.strings.action_delete
                                },
                            ),
                            isDragging = isDragging,
                            reorderHandleModifier = if (reorderEnabled) {
                                Modifier.longPressDraggableHandle(
                                    onDragStopped = {
                                        val original = rootFolders.map { it.folder.id }
                                        val displayed = displayedFolders.map { it.folder.id }
                                        if (displayed != original) {
                                            onAction(
                                                CollectionsAction.ReorderFolders(
                                                    collectionId = collection.id,
                                                    parentFolderId = null,
                                                    orderedFolderIds = displayed,
                                                ),
                                            )
                                        }
                                    },
                                )
                            } else {
                                Modifier
                            },
                            onEdit = {
                                folderEditor = CollectionFolderEditorRoute.EditPersisted(model.folder.id)
                            },
                            onDelete = {
                                onDelete(
                                    DeleteTarget(
                                        action = CollectionsAction.DeleteFolder(model.folder.id),
                                        systemOwned = model.folder.origin == CollectionOrigin.SYSTEM,
                                    ),
                                )
                            },
                        )
                    }
                }
            } else {
                items(
                    items = draftFolders,
                    key = DraftFolderEntry::key,
                ) { entry ->
                    val reorderEnabled = draftFolders.size > 1
                    ReorderableItem(
                        state = reorderableState,
                        key = entry.key,
                        enabled = reorderEnabled,
                    ) { isDragging ->
                        EditorFolderCard(
                            title = entry.draft.title,
                            listCount = entry.draft.lists.size,
                            coverAssetId = entry.draft.coverAssetId,
                            deleteLabel = stringResource(MR.strings.tsuzuki_collections_admin_remove_draft),
                            isDragging = isDragging,
                            reorderHandleModifier = if (reorderEnabled) {
                                Modifier.longPressDraggableHandle()
                            } else {
                                Modifier
                            },
                            onEdit = {
                                folderEditor = CollectionFolderEditorRoute.EditDraft(entry.key)
                            },
                            onDelete = {
                                draftFolders = draftFolders.filterNot { it.key == entry.key }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun FolderEditorScreen(
    collectionId: String?,
    parentFolderId: String?,
    existing: CollectionFolderUiModel?,
    initialDraft: CollectionFolderDraft?,
    onSubmitDraft: ((CollectionFolderDraft) -> Unit)?,
    providerDescriptors: List<CollectionProviderDescriptor> = emptyList(),
    providerCapabilities: Map<String, ProviderQueryCapabilities> = emptyMap(),
    draftPreviewState: CollectionDraftPreviewState = CollectionDraftPreviewState.Idle,
    filterLookupStates: Map<CollectionFilterLookupKey, CollectionFilterLookupState> = emptyMap(),
    onFilterLookup: (String, String, String) -> Unit = { _, _, _ -> },
    onAction: (CollectionsAction) -> Unit,
    onDelete: (DeleteTarget) -> Unit,
    onClose: () -> Unit,
) {
    val editingPersisted = existing != null
    val creatingPersisted = existing == null && collectionId != null && onSubmitDraft == null
    val titleSeed = existing?.folder?.title ?: initialDraft?.title.orEmpty()
    val artwork = rememberCollectionArtworkPicker(existing?.folder?.coverAssetId ?: initialDraft?.coverAssetId)
    var tileFormat by rememberSaveable(existing?.folder?.id, initialDraft) {
        mutableStateOf(existing?.folder?.tileFormat ?: initialDraft?.tileFormat ?: CollectionTileFormat.WIDE)
    }
    var hideTitle by rememberSaveable(existing?.folder?.id, initialDraft) {
        mutableStateOf(existing?.folder?.hideTitle ?: initialDraft?.hideTitle ?: false)
    }
    var title by remember(existing?.folder?.id, initialDraft) { mutableStateOf(titleSeed) }
    var draftLists by remember(existing?.folder?.id, initialDraft) {
        mutableStateOf(
            initialDraft?.lists.orEmpty().map { draft ->
                DraftListEntry(
                    key = UUID.randomUUID().toString(),
                    draft = draft,
                )
            },
        )
    }
    var listEditor by remember(existing?.folder?.id, initialDraft) {
        mutableStateOf<FolderListEditorTarget?>(null)
    }

    val persistentLists = existing?.lists.orEmpty()
    var displayedLists by remember(persistentLists) { mutableStateOf(persistentLists) }

    BackHandler(onBack = onClose)

    listEditor?.let { target ->
        val initial = when (target) {
            FolderListEditorTarget.New -> ListEditorState.empty()
            is FolderListEditorTarget.EditDraft -> ListEditorState.fromDraft(draftLists[target.index].draft)
            is FolderListEditorTarget.EditPersisted -> ListEditorState.from(target.list)
        }
        ListBuilderScreen(
            mode = if (target is FolderListEditorTarget.New) ListBuilderMode.CREATE else ListBuilderMode.EDIT,
            initial = initial,
            providerDescriptors = providerDescriptors,
            providerCapabilities = providerCapabilities,
            previewState = draftPreviewState,
            filterLookupStates = filterLookupStates,
            onFilterLookup = onFilterLookup,
            onPreviewDraft = { draft ->
                onAction(CollectionsAction.PreviewDraftChanged(draft))
            },
            onClose = { listEditor = null },
            onConfirm = { draft ->
                when (target) {
                    FolderListEditorTarget.New -> {
                        if (editingPersisted) {
                            onAction(
                                CollectionsAction.CreateList(
                                    collectionId = requireNotNull(collectionId),
                                    folderId = existing.folder.id,
                                    draft = draft,
                                ),
                            )
                        } else {
                            draftLists = draftLists + DraftListEntry(
                                key = UUID.randomUUID().toString(),
                                draft = draft,
                            )
                        }
                    }

                    is FolderListEditorTarget.EditDraft -> {
                        draftLists = draftLists.mapIndexed { index, current ->
                            if (index == target.index) current.copy(draft = draft) else current
                        }
                    }

                    is FolderListEditorTarget.EditPersisted -> {
                        onAction(CollectionsAction.UpdateList(target.list, draft))
                    }
                }
                listEditor = null
            },
        )
    }
    if (listEditor != null) return

    val listState = rememberLazyListState()
    val renderedListCount = if (editingPersisted) displayedLists.size else draftLists.size
    val reorderableState = rememberReorderableLazyListState(listState) { from, to ->
        val fromIndex = from.index - FOLDER_EDITOR_HEADER_ITEMS
        val toIndex = to.index - FOLDER_EDITOR_HEADER_ITEMS
        if (editingPersisted) {
            if (fromIndex in displayedLists.indices && toIndex in displayedLists.indices) {
                displayedLists = displayedLists.toMutableList().apply {
                    add(toIndex, removeAt(fromIndex))
                }
            }
        } else if (fromIndex in draftLists.indices && toIndex in draftLists.indices) {
            draftLists = draftLists.toMutableList().apply {
                add(toIndex, removeAt(fromIndex))
            }
        }
    }

    val screenTitle = when {
        editingPersisted -> stringResource(MR.strings.tsuzuki_collections_admin_edit_folder)
        parentFolderId != null -> stringResource(MR.strings.tsuzuki_collections_admin_new_subfolder)
        else -> stringResource(MR.strings.tsuzuki_collections_admin_new_folder)
    }

    CollectionsAdminEditorPage(
        title = screenTitle,
        onBack = onClose,
        footerLabel = stringResource(
            if (editingPersisted) {
                MR.strings.tsuzuki_collections_admin_save_changes
            } else {
                MR.strings.tsuzuki_collections_admin_create_folder
            },
        ),
        footerEnabled = title.isNotBlank() && !artwork.busy,
        onFooterClick = {
            val normalizedTitle = title.trim()
            when {
                editingPersisted -> {
                    if (normalizedTitle != existing.folder.title ||
                        artwork.assetId != existing.folder.coverAssetId || tileFormat != existing.folder.tileFormat ||
                        hideTitle != existing.folder.hideTitle
                    ) {
                        onAction(
                            CollectionsAction.RenameFolder(
                                folder = existing.folder,
                                title = normalizedTitle,
                                coverAssetId = artwork.assetId,
                                tileFormat = tileFormat,
                                hideTitle = hideTitle,
                            ),
                        )
                    }
                }

                creatingPersisted -> {
                    onAction(
                        CollectionsAction.CreateFolder(
                            collectionId = requireNotNull(collectionId),
                            parentFolderId = parentFolderId,
                            title = normalizedTitle,
                            lists = draftLists.map(DraftListEntry::draft),
                            coverAssetId = artwork.assetId,
                            tileFormat = tileFormat,
                            hideTitle = hideTitle,
                        ),
                    )
                }

                else -> {
                    onSubmitDraft?.invoke(
                        CollectionFolderDraft(
                            title = normalizedTitle,
                            lists = draftLists.map(DraftListEntry::draft),
                            coverAssetId = artwork.assetId,
                            tileFormat = tileFormat,
                            hideTitle = hideTitle,
                        ),
                    )
                }
            }
            if (editingPersisted || creatingPersisted) onClose()
        },
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            state = listState,
            contentPadding = androidx.compose.foundation.layout.PaddingValues(
                start = 20.dp,
                end = 20.dp,
                top = 12.dp,
                bottom = 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            item(key = "basic") {
                Column(
                    modifier = Modifier.padding(bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(DefaultSkinSpacing.Group),
                ) {
                    CollectionsAdminNameField(
                        value = title,
                        onValueChange = { title = it },
                        label = stringResource(MR.strings.tsuzuki_collections_admin_folder_name),
                    )
                    CollectionArtworkEditor(artwork)
                    EditorSectionLabel(stringResource(MR.strings.tsuzuki_collection_tile_title))
                    CollectionSettingSwitchPill(
                        startLabel = stringResource(MR.strings.tsuzuki_collection_tile_title_show),
                        endLabel = stringResource(MR.strings.tsuzuki_collection_tile_title_hide),
                        checked = hideTitle,
                        onCheckedChange = { hideTitle = it },
                    )
                    EditorSectionLabel(stringResource(MR.strings.tsuzuki_collection_tile_format))
                    Row(horizontalArrangement = Arrangement.spacedBy(DefaultSkinSpacing.ActionGap)) {
                        CollectionTileFormat.entries.forEach { format ->
                            DefaultSkinChoiceChip(
                                text = stringResource(
                                    when (format) {
                                        CollectionTileFormat.WIDE -> MR.strings.tsuzuki_collection_tile_wide
                                        CollectionTileFormat.SQUARE -> MR.strings.tsuzuki_collection_tile_square
                                        CollectionTileFormat.POSTER -> MR.strings.tsuzuki_collection_tile_poster
                                    },
                                ),
                                selected = tileFormat == format,
                                onClick = { tileFormat = format },
                            )
                        }
                    }
                }
            }

            item(key = "lists_header") {
                CollectionsAdminSectionHeader(
                    title = stringResource(MR.strings.tsuzuki_collections_admin_lists),
                    actionLabel = stringResource(MR.strings.tsuzuki_collections_admin_add_list),
                    addAction = true,
                    onAction = { listEditor = FolderListEditorTarget.New },
                )
            }

            if (renderedListCount == 0) {
                item(key = "empty_lists") {
                    val colors = defaultSkinColors()
                    CollectionsAdminSurface {
                        Text(
                            text = stringResource(MR.strings.tsuzuki_collections_admin_no_lists),
                            modifier = Modifier.fillMaxWidth().padding(16.dp),
                            color = colors.secondary,
                            style = MaterialTheme.typography.bodyMedium,
                            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                        )
                    }
                }
            }

            if (editingPersisted) {
                items(
                    items = displayedLists,
                    key = CollectionList::id,
                ) { list ->
                    val reorderEnabled = displayedLists.size > 1
                    ReorderableItem(
                        state = reorderableState,
                        key = list.id,
                        enabled = reorderEnabled,
                    ) { isDragging ->
                        EditorListCard(
                            title = list.title,
                            deleteLabel = stringResource(
                                if (list.origin == CollectionOrigin.SYSTEM) {
                                    MR.strings.tsuzuki_collections_hide
                                } else {
                                    MR.strings.action_delete
                                },
                            ),
                            isDragging = isDragging,
                            reorderHandleModifier = if (reorderEnabled) {
                                Modifier.longPressDraggableHandle(
                                    onDragStopped = {
                                        val original = persistentLists.map(CollectionList::id)
                                        val displayed = displayedLists.map(CollectionList::id)
                                        if (displayed != original) {
                                            onAction(
                                                CollectionsAction.ReorderLists(
                                                    folderId = existing.folder.id,
                                                    orderedListIds = displayed,
                                                ),
                                            )
                                        }
                                    },
                                )
                            } else {
                                Modifier
                            },
                            onEdit = {
                                listEditor = FolderListEditorTarget.EditPersisted(list)
                            },
                            onDuplicate = {
                                onAction(CollectionsAction.DuplicateList(list.id))
                            },
                            onDelete = {
                                onDelete(
                                    DeleteTarget(
                                        action = CollectionsAction.DeleteList(list.id),
                                        systemOwned = list.origin == CollectionOrigin.SYSTEM,
                                    ),
                                )
                            },
                        )
                    }
                }
            } else {
                items(
                    items = draftLists,
                    key = DraftListEntry::key,
                ) { entry ->
                    val index = draftLists.indexOfFirst { it.key == entry.key }
                    val draft = entry.draft
                    val copiedDraftTitle = stringResource(
                        MR.strings.tsuzuki_collections_admin_copy_name,
                        draft.title,
                    )
                    val reorderEnabled = draftLists.size > 1
                    ReorderableItem(
                        state = reorderableState,
                        key = entry.key,
                        enabled = reorderEnabled,
                    ) { isDragging ->
                        EditorListCard(
                            title = draft.title,
                            deleteLabel = stringResource(MR.strings.tsuzuki_collections_admin_remove_draft),
                            isDragging = isDragging,
                            reorderHandleModifier = if (reorderEnabled) {
                                Modifier.longPressDraggableHandle()
                            } else {
                                Modifier
                            },
                            onEdit = {
                                listEditor = FolderListEditorTarget.EditDraft(index)
                            },
                            onDuplicate = {
                                draftLists = draftLists.toMutableList().apply {
                                    add(
                                        index + 1,
                                        DraftListEntry(
                                            key = UUID.randomUUID().toString(),
                                            draft = draft.copy(title = copiedDraftTitle),
                                        ),
                                    )
                                }
                            },
                            onDelete = {
                                draftLists = draftLists.toMutableList().apply {
                                    removeAt(index)
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun EditorFolderCard(
    title: String,
    listCount: Int,
    coverAssetId: String?,
    deleteLabel: String,
    isDragging: Boolean,
    reorderHandleModifier: Modifier,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    EditorCompactCard(
        title = title,
        subtitle = pluralStringResource(
            MR.plurals.tsuzuki_collections_admin_list_count,
            if (listCount == 0) 2 else listCount,
            listCount,
        ),
        leadingIcon = MaterialSymbols.Rounded.Folder,
        coverAssetId = coverAssetId,
        menuLabel = stringResource(MR.strings.tsuzuki_collections_admin_folder_actions),
        isDragging = isDragging,
        reorderHandleModifier = reorderHandleModifier,
        onEdit = onEdit,
        actions = listOf(
            CollectionsAdminMenuAction(
                title = stringResource(MR.strings.tsuzuki_collections_admin_edit_folder),
                icon = MaterialSymbols.Rounded.Edit,
                onClick = onEdit,
            ),
            CollectionsAdminMenuAction(
                title = deleteLabel,
                icon = MaterialSymbols.Rounded.Delete,
                onClick = onDelete,
            ),
        ),
    )
}

@Composable
private fun EditorListCard(
    title: String,
    deleteLabel: String,
    isDragging: Boolean,
    reorderHandleModifier: Modifier,
    onEdit: () -> Unit,
    onDuplicate: () -> Unit,
    onDelete: () -> Unit,
) {
    val colors = defaultSkinColors()
    val actions = listOf(
        CollectionsAdminMenuAction(
            title = stringResource(MR.strings.tsuzuki_collections_admin_edit_list),
            icon = MaterialSymbols.Rounded.Edit,
            onClick = onEdit,
        ),
        CollectionsAdminMenuAction(
            title = stringResource(MR.strings.tsuzuki_collections_duplicate),
            icon = MaterialSymbols.Rounded.ContentCopy,
            onClick = onDuplicate,
        ),
        CollectionsAdminMenuAction(
            title = deleteLabel,
            icon = MaterialSymbols.Rounded.Delete,
            onClick = onDelete,
        ),
    )
    Column {
        Row(
            modifier = Modifier.fillMaxWidth()
                .collectionsHeldMenuClickable(
                    onClick = onEdit,
                    menuLabel = stringResource(MR.strings.tsuzuki_collections_admin_list_actions),
                    actions = actions,
                )
                .background(if (isDragging) colors.surface else Color.Transparent, DefaultSkinShape.Card)
                .heightIn(min = 48.dp)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                CollectionListIcon,
                contentDescription = null,
                tint = colors.secondary,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = colors.foreground,
                modifier = Modifier.weight(1f),
            )
            CollectionsAdminReorderHandle(reorderHandleModifier)
        }
        HorizontalDivider(
            modifier = Modifier.padding(horizontal = 8.dp),
            color = colors.outline.copy(alpha = 0.35f),
        )
    }
}

@Composable
private fun EditorCompactCard(
    title: String,
    leadingIcon: ImageVector,
    menuLabel: String,
    isDragging: Boolean,
    reorderHandleModifier: Modifier,
    onEdit: () -> Unit,
    actions: List<CollectionsAdminMenuAction>,
    subtitle: String? = null,
    coverAssetId: String? = null,
) {
    val colors = defaultSkinColors()
    val coverFile = rememberCollectionArtworkFile(coverAssetId)
    CollectionsAdminSurface(
        isDragging = isDragging,
        onClick = onEdit,
        menuLabel = menuLabel,
        actions = actions,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().heightIn(min = 68.dp).padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (coverFile != null) {
                CollectionArtworkImage(coverFile, Modifier.size(48.dp))
            } else {
                Icon(
                    leadingIcon,
                    contentDescription = null,
                    tint = colors.secondary,
                    modifier = Modifier.size(24.dp),
                )
            }
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.foreground,
                )
                subtitle?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.secondary,
                    )
                }
            }
            CollectionsAdminReorderHandle(reorderHandleModifier)
        }
    }
}

@Composable
private fun EditorSectionHeader(
    title: String,
    actionLabel: String,
    onAction: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        EditorSectionLabel(title)
        Spacer(modifier = Modifier.weight(1f))
        androidx.compose.material3.TextButton(onClick = onAction) {
            Icon(
                imageVector = MaterialSymbols.Rounded.Add,
                contentDescription = null,
            )
            Text(
                text = actionLabel,
                modifier = Modifier.padding(start = 6.dp),
            )
        }
    }
}

@Composable
internal fun EditorSectionLabel(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun CollectionSettingSwitchPill(
    startLabel: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    endLabel: String? = null,
) {
    val colors = defaultSkinColors()
    Surface(
        shape = DefaultSkinShape.Pill,
        color = colors.surfaceMuted,
        contentColor = colors.foreground,
        border = BorderStroke(1.dp, colors.outline),
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(DefaultSkinSpacing.ActionGap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = startLabel,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Medium,
            )
            Switch(
                checked = checked,
                onCheckedChange = onCheckedChange,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = colors.onAccent,
                    checkedTrackColor = colors.accent,
                    checkedBorderColor = colors.accent,
                    uncheckedThumbColor = colors.foreground,
                    uncheckedTrackColor = colors.surface,
                    uncheckedBorderColor = colors.outline,
                ),
            )
            endLabel?.let { label ->
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}

@Composable
internal fun EditorSurface(
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceVariant,
        ),
        shape = MaterialTheme.shapes.extraLarge,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            content = content,
        )
    }
}

@Composable
private fun EditorEmptyCard(
    title: String,
    body: String,
) {
    EditorSurface {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            text = body,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

@Composable
internal fun EditorBottomBar(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface,
        ),
        shape = MaterialTheme.shapes.extraLarge,
    ) {
        Button(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            enabled = enabled,
            onClick = onClick,
        ) {
            Text(label)
        }
    }
}

private fun editorCountLabel(
    count: Int,
    singular: String,
): String = if (count == 1) {
    "1 $singular"
} else {
    "$count ${singular}s"
}

private data class DraftFolderEntry(
    val key: String,
    val draft: CollectionFolderDraft,
)

private data class DraftListEntry(
    val key: String,
    val draft: CollectionListDraft,
)

private sealed interface CollectionFolderEditorRoute {
    data object NewDraft : CollectionFolderEditorRoute
    data class EditDraft(val key: String) : CollectionFolderEditorRoute
    data object NewPersisted : CollectionFolderEditorRoute
    data class EditPersisted(val folderId: String) : CollectionFolderEditorRoute
}

private sealed interface FolderListEditorTarget {
    data object New : FolderListEditorTarget
    data class EditDraft(val index: Int) : FolderListEditorTarget
    data class EditPersisted(val list: CollectionList) : FolderListEditorTarget
}

private const val COLLECTION_EDITOR_HEADER_ITEMS = 2
private const val FOLDER_EDITOR_HEADER_ITEMS = 3
