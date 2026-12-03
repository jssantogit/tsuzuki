package eu.kanade.tachiyomi.ui.tsuzuki.collections

import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.tsuzuki.collections.CollectionBrowseEditorTarget
import eu.kanade.presentation.tsuzuki.collections.CollectionRowsScreen
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.ui.tsuzuki.detail.CanonicalTitleScreen
import tachiyomi.domain.tsuzuki.collections.model.CollectionDisplayMode
import tachiyomi.domain.tsuzuki.home.model.HomeCollectionBrowse
import tachiyomi.domain.tsuzuki.home.model.HomeFolderTile
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import eu.kanade.presentation.tsuzuki.collections.CollectionBrowseScreen as CollectionBrowseScreenContent
import eu.kanade.presentation.tsuzuki.collections.CollectionsScreen as CollectionsScreenContent
import eu.kanade.presentation.tsuzuki.collections.FolderCatalogScreen as FolderCatalogScreenContent

class CollectionBrowseScreen(
    private val collectionId: String,
    private val initialFolderId: String? = null,
) : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val screenModel = metroViewModel<CollectionBrowseScreenModel>()
        val state by screenModel.state.collectAsStateWithLifecycle()

        LaunchedEffect(collectionId) {
            screenModel.bind(collectionId)
        }

        var selectedFolderId by rememberSaveable(collectionId, initialFolderId) { mutableStateOf(initialFolderId) }
        var allSelected by rememberSaveable(collectionId, initialFolderId) { mutableStateOf(initialFolderId == null) }
        var adminTarget by remember { mutableStateOf<CollectionBrowseEditorTarget?>(null) }
        val target = adminTarget
        if (target != null) {
            val adminModel = metroViewModel<CollectionsScreenModel>()
            val adminState by adminModel.state.collectAsStateWithLifecycle()
            BackHandler { adminTarget = null }
            CollectionsScreenContent(
                state = adminState,
                navigateUp = { adminTarget = null },
                onAction = adminModel::dispatch,
                onImportRequest = {},
                onExportRequest = {},
                onDismissTransferState = adminModel::clearTransferState,
                onOpenCollection = {},
                directEditor = target,
                onCloseDirectEditor = { adminTarget = null },
            )
            return
        }

        val collection = (state as? CollectionBrowseScreenState.Ready)?.collection
        if (collection != null && collection.displayMode == CollectionDisplayMode.TABS &&
            collection.folders.isNotEmpty()
        ) {
            val selectFolder: (String) -> Unit = {
                selectedFolderId = it
                allSelected = false
            }
            if (collection.showAllTab && allSelected) {
                CollectionRowsContent(
                    collection = collection,
                    onCreateFolder = { adminTarget = CollectionBrowseEditorTarget.CreateFolder(collectionId) },
                    onEditFolder = { folderId ->
                        adminTarget = CollectionBrowseEditorTarget.EditFolder(collectionId, folderId)
                    },
                    onSelectFolder = selectFolder,
                    onSelectAll = { allSelected = true },
                )
                return
            }
            val activeFolder = collection.folders.firstOrNull { it.folderId == selectedFolderId }
                ?: collection.folders.first()
            FolderBrowseContent(
                collectionId = collectionId,
                folderId = activeFolder.folderId,
                folderTabs = collection.folders,
                collectionTitle = collection.title,
                onSelectFolder = selectFolder,
                onSelectAll = if (collection.showAllTab) ({ allSelected = true }) else null,
                onCreateFolder = { adminTarget = CollectionBrowseEditorTarget.CreateFolder(collectionId) },
                onEditFolder = {
                    adminTarget =
                        CollectionBrowseEditorTarget.EditFolder(collectionId, activeFolder.folderId)
                },
            )
            return
        }

        if (collection != null && collection.displayMode == CollectionDisplayMode.ROWS &&
            collection.folders.isNotEmpty()
        ) {
            CollectionRowsContent(
                collection = collection,
                onCreateFolder = { adminTarget = CollectionBrowseEditorTarget.CreateFolder(collectionId) },
                onEditFolder = { folderId ->
                    adminTarget = CollectionBrowseEditorTarget.EditFolder(collectionId, folderId)
                },
            )
            return
        }

        CollectionBrowseScreenContent(
            state = state,
            onCreateFolder = { adminTarget = CollectionBrowseEditorTarget.CreateFolder(collectionId) },
            onEditFolder = { folderId ->
                adminTarget = CollectionBrowseEditorTarget.EditFolder(collectionId, folderId)
            },
            navigateUp = navigator::pop,
            onFolder = { folderId ->
                navigator.push(
                    FolderCatalogScreen(
                        collectionId = collectionId,
                        folderId = folderId,
                    ),
                )
            },
        )
    }
}

class FolderCatalogScreen(
    private val collectionId: String,
    private val folderId: String,
) : Screen() {

    @Composable
    override fun Content() {
        FolderBrowseContent(collectionId, folderId)
    }
}

class DirectListScreen(
    private val collectionId: String,
    private val folderId: String,
    private val listId: String,
) : Screen() {
    @Composable
    override fun Content() {
        FolderBrowseContent(collectionId, folderId, listId)
    }
}

@Composable
private fun CollectionRowsContent(
    collection: HomeCollectionBrowse,
    onCreateFolder: () -> Unit,
    onEditFolder: (String) -> Unit,
    onSelectFolder: ((String) -> Unit)? = null,
    onSelectAll: (() -> Unit)? = null,
) {
    val navigator = LocalNavigator.currentOrThrow
    val screenModel = metroViewModel<FolderCatalogScreenModel>()
    var reload by remember(collection.collectionId) { mutableStateOf(0) }
    val flow = remember(collection.collectionId, reload) { screenModel.observeRows(collection.collectionId) }
    val state by flow.collectAsStateWithLifecycle(initialValue = CollectionRowsProjection.Loading)
    CollectionRowsScreen(
        collection = collection,
        state = state,
        onRetryProjection = { reload += 1 },
        onSelectFolder = onSelectFolder,
        onSelectAll = onSelectAll,
        navigateUp = navigator::pop,
        onCreateFolder = onCreateFolder,
        onEditFolder = onEditFolder,
        onFolder = { folderId ->
            if (onSelectFolder != null) {
                onSelectFolder(folderId)
            } else {
                navigator.push(FolderCatalogScreen(collection.collectionId, folderId))
            }
        },
        onList = { folderId, listId ->
            navigator.push(DirectListScreen(collection.collectionId, folderId, listId))
        },
        preview = screenModel::previewList,
        onCatalogItem = screenModel::openCatalogItem,
        onSaveCatalogItem = { screenModel.saveCatalogItem(it) },
    )
    ObserveFolderCatalogEvents(screenModel)
}

@Composable
private fun FolderBrowseContent(
    collectionId: String,
    folderId: String,
    preferredListId: String? = null,
    folderTabs: List<HomeFolderTile> = emptyList(),
    collectionTitle: String? = null,
    onSelectFolder: ((String) -> Unit)? = null,
    onSelectAll: (() -> Unit)? = null,
    onCreateFolder: (() -> Unit)? = null,
    onEditFolder: (() -> Unit)? = null,
) {
    val navigator = LocalNavigator.currentOrThrow
    val screenModel = metroViewModel<FolderCatalogScreenModel>()
    val state by screenModel.state.collectAsStateWithLifecycle()

    LaunchedEffect(collectionId, folderId, preferredListId) {
        screenModel.bind(
            collectionId = collectionId,
            folderId = folderId,
            preferredListId = preferredListId,
        )
    }

    val ready = state as? FolderCatalogScreenState.Ready
    val visibleState = if (ready != null && ready.folder.folderId != folderId) {
        FolderCatalogScreenState.Loading
    } else {
        state
    }
    FolderCatalogScreenContent(
        state = visibleState,
        navigateUp = navigator::pop,
        onChildFolder = { childFolderId ->
            navigator.push(
                FolderCatalogScreen(
                    collectionId = collectionId,
                    folderId = childFolderId,
                ),
            )
        },
        onSelectList = screenModel::selectList,
        onCatalogItem = screenModel::openCatalogItem,
        onSaveCatalogItem = { screenModel.saveCatalogItem(it) },
        onLoadMore = screenModel::loadMore,
        onRetry = screenModel::retry,
        preferredListId = preferredListId,
        folderTabs = folderTabs,
        selectedFolderId = folderId,
        collectionTitle = collectionTitle,
        onSelectFolder = onSelectFolder,
        onSelectAll = onSelectAll,
        onCreateFolder = onCreateFolder,
        onEditFolder = onEditFolder,
    )

    ObserveFolderCatalogEvents(screenModel)
}

@Composable
private fun ObserveFolderCatalogEvents(screenModel: FolderCatalogScreenModel) {
    val navigator = LocalNavigator.currentOrThrow
    val context = LocalContext.current
    val savedMessage = stringResource(MR.strings.manga_added_library)
    val failedMessage = stringResource(MR.strings.tsuzuki_details_library_error)
    LaunchedEffect(screenModel) {
        screenModel.events.collect { event ->
            when (event) {
                is FolderCatalogEvent.LibraryFeedback -> {
                    Toast.makeText(
                        context,
                        if (event.success) savedMessage else failedMessage,
                        Toast.LENGTH_SHORT,
                    ).show()
                }
                is FolderCatalogEvent.OpenCanonicalTitle -> {
                    navigator.push(
                        CanonicalTitleScreen(event.canonicalTitleId),
                    )
                }
            }
        }
    }
}
