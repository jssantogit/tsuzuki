package eu.kanade.tachiyomi.ui.tsuzuki.collections

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.mergeCatalogItemsByVerifiedIdentity
import tachiyomi.domain.tsuzuki.collections.execution.CollectionCacheMode
import tachiyomi.domain.tsuzuki.collections.execution.CollectionExecutionCachePolicy
import tachiyomi.domain.tsuzuki.collections.execution.ExecuteCollectionList
import tachiyomi.domain.tsuzuki.collections.execution.ExecuteCollectionListRequest
import tachiyomi.domain.tsuzuki.collections.execution.ExecuteCollectionListResult
import tachiyomi.domain.tsuzuki.collections.execution.ResidualPageCursor
import tachiyomi.domain.tsuzuki.collections.model.CollectionDisplayMode
import tachiyomi.domain.tsuzuki.collections.model.CollectionList
import tachiyomi.domain.tsuzuki.collections.scheduler.QuerySchedulePriority
import tachiyomi.domain.tsuzuki.home.interactor.GetConfiguredHomeSections
import tachiyomi.domain.tsuzuki.home.model.HomeCollectionBrowse
import tachiyomi.domain.tsuzuki.home.model.HomeFolderBrowse
import tachiyomi.domain.tsuzuki.interactor.MaterializeCanonicalTitleFromCatalog
import tachiyomi.domain.tsuzuki.library.interactor.AddCatalogItemToLibrary

@Immutable
sealed interface CollectionBrowseScreenState {
    data object Loading : CollectionBrowseScreenState

    data class Ready(
        val collection: HomeCollectionBrowse,
    ) : CollectionBrowseScreenState

    data object Missing : CollectionBrowseScreenState

    data class Error(
        val message: String,
    ) : CollectionBrowseScreenState
}

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class CollectionBrowseScreenModel(
    private val getConfiguredHomeSections: GetConfiguredHomeSections,
) : ViewModel() {

    private val collectionId = MutableStateFlow<String?>(null)

    val state: StateFlow<CollectionBrowseScreenState> = collectionId
        .flatMapLatest { id ->
            if (id == null) {
                flowOf(CollectionBrowseScreenState.Loading)
            } else {
                getConfiguredHomeSections.subscribeCollection(
                    collectionId = id,
                ).map { collection ->
                    if (collection == null) {
                        CollectionBrowseScreenState.Missing
                    } else {
                        CollectionBrowseScreenState.Ready(collection)
                    }
                }
            }
        }
        .catch { error ->
            if (error is CancellationException) throw error
            emit(
                CollectionBrowseScreenState.Error(
                    error.message ?: "Failed to load Collection",
                ),
            )
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = CollectionBrowseScreenState.Loading,
        )

    fun bind(collectionId: String) {
        if (this.collectionId.value != collectionId) {
            this.collectionId.value = collectionId
        }
    }
}

@Immutable
sealed interface FolderCatalogContent {
    data object Idle : FolderCatalogContent
    data object Loading : FolderCatalogContent

    data class Content(
        val items: List<CatalogItem>,
        val nextCursor: ResidualPageCursor?,
        val isLoadingMore: Boolean = false,
        val pageLoadFailed: Boolean = false,
        val autoLoadAllowed: Boolean = true,
        val hasMore: Boolean = nextCursor != null,
    ) : FolderCatalogContent

    data class Error(
        val message: String,
    ) : FolderCatalogContent
}

@Immutable
sealed interface FolderCatalogScreenState {
    data object Loading : FolderCatalogScreenState

    data class Ready(
        val folder: HomeFolderBrowse,
        val selectedListId: String?,
        val content: FolderCatalogContent,
        val preferredListId: String? = null,
        val selectedAll: Boolean = false,
    ) : FolderCatalogScreenState {
        val showListSelector: Boolean
            get() = preferredListId == null && folder.displayMode == CollectionDisplayMode.TABS &&
                folder.lists.count { it.enabled && it.deletedAt == null } > 1
        val showAllTab: Boolean
            get() = showListSelector && folder.showAllTab
    }

    data object Missing : FolderCatalogScreenState

    data class Error(
        val message: String,
    ) : FolderCatalogScreenState
}

sealed interface FolderCatalogEvent {
    data class LibraryFeedback(val success: Boolean) : FolderCatalogEvent

    data class OpenCanonicalTitle(
        val canonicalTitleId: String,
    ) : FolderCatalogEvent
}

private data class FolderAggregatePage(
    val items: List<CatalogItem> = emptyList(),
    val nextCursor: ResidualPageCursor? = ResidualPageCursor(),
    val failed: Boolean = false,
)

/** Interleave independent source order; collapse only the domain's verified identities. */
internal fun mergeFolderCatalogPages(pages: List<List<CatalogItem>>): List<CatalogItem> {
    val interleaved = buildList {
        for (index in 0 until (pages.maxOfOrNull { it.size } ?: 0)) {
            pages.forEach { page -> page.getOrNull(index)?.let { add(it) } }
        }
    }
    return mergeCatalogItemsByVerifiedIdentity(interleaved)
}

private data class FolderBrowseRequest(
    val collectionId: String,
    val folderId: String,
    val preferredListId: String?,
)

private sealed interface FolderBrowseProjection {
    data object Loading : FolderBrowseProjection
    data object Missing : FolderBrowseProjection

    data class Ready(
        val folder: HomeFolderBrowse,
        val preferredListId: String?,
    ) : FolderBrowseProjection

    data class Error(
        val message: String,
    ) : FolderBrowseProjection
}

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class FolderCatalogScreenModel(
    private val getConfiguredHomeSections: GetConfiguredHomeSections,
    private val executeCollectionList: ExecuteCollectionList,
    private val materializeCanonicalTitleFromCatalog: MaterializeCanonicalTitleFromCatalog,
    private val addCatalogItemToLibrary: AddCatalogItemToLibrary,
) : ViewModel() {

    private val request = MutableStateFlow<FolderBrowseRequest?>(null)
    private val selectedListId = MutableStateFlow<String?>(null)
    private val selectedAll = MutableStateFlow(false)
    private var aggregateDefinitions = emptyList<CollectionList>()
    private var aggregatePages = emptyMap<String, FolderAggregatePage>()
    private val content = MutableStateFlow<FolderCatalogContent>(FolderCatalogContent.Idle)
    private val eventChannel = Channel<FolderCatalogEvent>(Channel.BUFFERED)
    private var listJob: Job? = null
    private var activeListDefinition: CollectionList? = null
    private val librarySaveGate = Mutex()
    private val previewGate = Semaphore(2)

    val events = eventChannel.receiveAsFlow()

    private val projection: StateFlow<FolderBrowseProjection> = request
        .flatMapLatest { request ->
            if (request == null) {
                flowOf(FolderBrowseProjection.Loading)
            } else {
                getConfiguredHomeSections.subscribeFolder(
                    collectionId = request.collectionId,
                    folderId = request.folderId,
                ).map { folder ->
                    if (folder == null) {
                        FolderBrowseProjection.Missing
                    } else {
                        FolderBrowseProjection.Ready(folder, request.preferredListId)
                    }
                }
            }
        }
        .catch { error ->
            if (error is CancellationException) throw error
            emit(
                FolderBrowseProjection.Error(
                    error.message ?: "Failed to load Folder",
                ),
            )
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = FolderBrowseProjection.Loading,
        )

    val state: StateFlow<FolderCatalogScreenState> = combine(
        projection,
        selectedListId,
        content,
        selectedAll,
    ) { projection, selectedListId, content, selectedAll ->
        when (projection) {
            FolderBrowseProjection.Loading -> FolderCatalogScreenState.Loading
            FolderBrowseProjection.Missing -> FolderCatalogScreenState.Missing
            is FolderBrowseProjection.Error -> FolderCatalogScreenState.Error(projection.message)
            is FolderBrowseProjection.Ready -> FolderCatalogScreenState.Ready(
                folder = projection.folder,
                selectedListId = selectedListId,
                content = content,
                preferredListId = projection.preferredListId,
                selectedAll = selectedAll,
            )
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = FolderCatalogScreenState.Loading,
    )

    init {
        viewModelScope.launch {
            projection.collectLatest { projection ->
                if (projection !is FolderBrowseProjection.Ready) {
                    listJob?.cancel()
                    clearAggregate()
                    selectedListId.value = null
                    content.value = FolderCatalogContent.Idle
                    return@collectLatest
                }

                if (projection.preferredListId == null && projection.folder.displayMode == CollectionDisplayMode.ROWS) {
                    listJob?.cancel()
                    clearAggregate()
                    selectedListId.value = null
                    content.value = FolderCatalogContent.Idle
                    return@collectLatest
                }

                val enabledLists = projection.folder.lists
                    .filter { it.enabled && it.deletedAt == null }
                    .sortedWith(compareBy({ it.sortOrder }, { it.id }))
                if (selectedAll.value) {
                    if (projection.preferredListId == null && projection.folder.showAllTab && enabledLists.size > 1) {
                        if (aggregateDefinitions != enabledLists) {
                            listJob?.cancel()
                            loadAll(enabledLists)
                        }
                        return@collectLatest
                    }
                    clearAggregate()
                }
                val current = selectedListId.value
                if (current == null && projection.preferredListId == null && projection.folder.showAllTab &&
                    enabledLists.size > 1
                ) {
                    selectAll()
                    return@collectLatest
                }
                val target = if (projection.preferredListId != null) {
                    enabledLists.firstOrNull { it.id == projection.preferredListId }?.id
                } else {
                    current?.takeIf { currentId -> enabledLists.any { it.id == currentId } }
                        ?: enabledLists.firstOrNull()?.id
                }

                if (target == null) {
                    listJob?.cancel()
                    clearAggregate()
                    selectedListId.value = null
                    content.value = FolderCatalogContent.Idle
                } else if (target != current || content.value is FolderCatalogContent.Idle ||
                    activeListDefinition != enabledLists.firstOrNull { it.id == target }
                ) {
                    selectedListId.value = target
                    loadList(
                        listId = target,
                        append = false,
                    )
                }
            }
        }
    }

    fun observeRows(collectionId: String) = getConfiguredHomeSections.subscribeCollectionRows(collectionId)

    /** First-page preview only. The full list owns its own pagination and selection. */
    suspend fun previewList(list: CollectionList): FolderCatalogContent = previewGate.withPermit {
        if (!list.enabled || list.deletedAt != null) return@withPermit FolderCatalogContent.Idle
        try {
            val result = executeCollectionList.execute(
                ExecuteCollectionListRequest(
                    listId = list.id,
                    pageSize = 12,
                    cursor = ResidualPageCursor(),
                    cachePolicy = CollectionExecutionCachePolicy(mode = CollectionCacheMode.CACHE_FIRST),
                    priority = QuerySchedulePriority.VISIBLE,
                ),
            )
            if (result is ExecuteCollectionListResult.Page && result.list == list) {
                FolderCatalogContent.Content(
                    items = result.page.items.distinctBy { it.provider to it.providerId }.take(12),
                    nextCursor = result.page.nextCursor,
                )
            } else {
                FolderCatalogContent.Error("Collection preview unavailable")
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            FolderCatalogContent.Error(error.message ?: "Collection preview failed")
        }
    }

    fun bind(
        collectionId: String,
        folderId: String,
        preferredListId: String? = null,
    ) {
        val next = FolderBrowseRequest(collectionId, folderId, preferredListId)
        if (request.value != next) {
            listJob?.cancel()
            clearAggregate()
            selectedListId.value = null
            content.value = FolderCatalogContent.Idle
            request.value = next
        }
    }

    fun selectList(listId: String) {
        if (request.value?.preferredListId != null) return
        val folder = (projection.value as? FolderBrowseProjection.Ready)?.folder ?: return
        if (folder.displayMode != CollectionDisplayMode.TABS) return
        if (folder.lists.none { it.id == listId && it.enabled && it.deletedAt == null }) return
        if (selectedListId.value == listId && content.value !is FolderCatalogContent.Error) return

        clearAggregate()
        selectedListId.value = listId
        loadList(
            listId = listId,
            append = false,
        )
    }

    fun loadMore() {
        val current = content.value as? FolderCatalogContent.Content ?: return
        if (!current.hasMore || current.isLoadingMore || current.pageLoadFailed || listJob?.isActive == true) return
        if (selectedAll.value) {
            loadAll(aggregateDefinitions, append = true)
            return
        }
        val listId = selectedListId.value ?: return
        loadList(
            listId = listId,
            append = true,
        )
    }

    fun retry() {
        if (listJob?.isActive == true) return
        if (selectedAll.value) {
            loadAll(aggregateDefinitions, retryFailed = true)
            return
        }
        val listId = selectedListId.value ?: return
        val current = content.value as? FolderCatalogContent.Content
        loadList(
            listId = listId,
            append = current?.pageLoadFailed == true && current.nextCursor != null,
        )
    }

    fun selectAll() {
        if (request.value?.preferredListId != null || selectedAll.value) return
        val folder = (projection.value as? FolderBrowseProjection.Ready)?.folder ?: return
        if (folder.displayMode != CollectionDisplayMode.TABS || !folder.showAllTab) return
        val lists = folder.lists.filter { it.enabled && it.deletedAt == null }
            .sortedWith(compareBy({ it.sortOrder }, { it.id }))
        if (lists.size < 2) return
        listJob?.cancel()
        selectedListId.value = null
        selectedAll.value = true
        loadAll(lists)
    }

    private fun clearAggregate() {
        selectedAll.value = false
        activeListDefinition = null
        aggregateDefinitions = emptyList()
        aggregatePages = emptyMap()
    }

    private fun loadAll(
        lists: List<CollectionList>,
        append: Boolean = false,
        retryFailed: Boolean = false,
    ) {
        if (!selectedAll.value || lists.size < 2) return
        val executingRequest = request.value
        val existing = content.value as? FolderCatalogContent.Content
        if (!append && !retryFailed) {
            aggregateDefinitions = lists
            aggregatePages = lists.associate { it.id to FolderAggregatePage() }
        }
        val pages = aggregatePages.toMutableMap()
        val targets = lists.filter { list ->
            val page = pages[list.id] ?: return@filter false
            page.nextCursor != null && if (retryFailed) page.failed else !page.failed
        }
        if (targets.isEmpty()) return
        content.value = if (append || retryFailed) {
            existing?.copy(isLoadingMore = true, pageLoadFailed = false) ?: FolderCatalogContent.Loading
        } else {
            FolderCatalogContent.Loading
        }
        val job = viewModelScope.launch {
            for ((index, list) in targets.withIndex()) {
                val before = requireNotNull(pages[list.id])
                val cursor = requireNotNull(before.nextCursor)
                val result = try {
                    executeCollectionList.execute(
                        ExecuteCollectionListRequest(
                            listId = list.id,
                            pageSize = CATALOG_PAGE_SIZE,
                            cursor = cursor,
                            cachePolicy = CollectionExecutionCachePolicy(mode = CollectionCacheMode.CACHE_FIRST),
                            priority = QuerySchedulePriority.VISIBLE,
                        ),
                    )
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    null
                }
                currentCoroutineContext().ensureActive()
                if (request.value != executingRequest || !selectedAll.value || aggregateDefinitions != lists) {
                    return@launch
                }
                pages[list.id] = if (result is ExecuteCollectionListResult.Page && result.list == list &&
                    result.page.nextCursor != cursor
                ) {
                    FolderAggregatePage(
                        items = before.items + result.page.items,
                        nextCursor = result.page.nextCursor,
                    )
                } else {
                    before.copy(failed = true)
                }
                aggregatePages = pages.toMap()
                val items = mergeFolderCatalogPages(lists.map { pages[it.id]?.items.orEmpty() })
                val loading = index < targets.lastIndex
                content.value = FolderCatalogContent.Content(
                    items = items,
                    nextCursor = null,
                    isLoadingMore = loading,
                    hasMore = pages.values.any { it.nextCursor != null },
                    pageLoadFailed = !loading && pages.values.any { it.failed },
                    autoLoadAllowed = !append || items.size > existing?.items.orEmpty().size,
                )
            }
        }
        listJob = job
        job.invokeOnCompletion {
            if (listJob === job) listJob = null
        }
    }

    fun saveCatalogItem(item: CatalogItem): Job = viewModelScope.launch {
        val success = librarySaveGate.withLock {
            try {
                addCatalogItemToLibrary.execute(item)
                true
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                false
            }
        }
        eventChannel.send(FolderCatalogEvent.LibraryFeedback(success))
    }

    fun openCatalogItem(item: CatalogItem) {
        viewModelScope.launch {
            try {
                val title = materializeCanonicalTitleFromCatalog.execute(item)
                eventChannel.send(FolderCatalogEvent.OpenCanonicalTitle(title.id))
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                // Navigation materialization must fail closed without destabilizing browse.
            }
        }
    }

    private fun loadList(
        listId: String,
        append: Boolean,
    ) {
        listJob?.cancel()
        val definition = (projection.value as? FolderBrowseProjection.Ready)?.folder?.lists
            ?.firstOrNull { it.id == listId && it.enabled && it.deletedAt == null } ?: return
        activeListDefinition = definition

        val existing = content.value as? FolderCatalogContent.Content
        val cursor = if (append) {
            existing?.nextCursor ?: return
        } else {
            ResidualPageCursor()
        }

        content.value = if (append) {
            requireNotNull(existing).copy(isLoadingMore = true, pageLoadFailed = false)
        } else {
            FolderCatalogContent.Loading
        }

        fun failure(message: String): FolderCatalogContent = if (append && existing != null) {
            existing.copy(isLoadingMore = false, pageLoadFailed = true)
        } else {
            FolderCatalogContent.Error(message)
        }

        val executingRequest = request.value
        val job = viewModelScope.launch {
            try {
                val result = executeCollectionList.execute(
                    ExecuteCollectionListRequest(
                        listId = listId,
                        pageSize = CATALOG_PAGE_SIZE,
                        cursor = cursor,
                        cachePolicy = CollectionExecutionCachePolicy(
                            mode = CollectionCacheMode.CACHE_FIRST,
                        ),
                        priority = QuerySchedulePriority.VISIBLE,
                    ),
                )

                currentCoroutineContext().ensureActive()
                if (request.value != executingRequest || selectedListId.value != listId ||
                    activeListDefinition != definition
                ) {
                    return@launch
                }

                content.value = when (result) {
                    is ExecuteCollectionListResult.Page -> {
                        if (result.list != definition) {
                            content.value = failure("Collection definition changed during execution")
                            return@launch
                        }
                        val items = if (append) {
                            (existing?.items.orEmpty() + result.page.items)
                                .distinctBy { item -> "${item.provider}:${item.providerId}" }
                        } else {
                            result.page.items
                        }
                        val nextCursor = result.page.nextCursor
                        if (nextCursor != null && nextCursor == cursor) {
                            failure("Collection pagination cursor did not advance")
                        } else {
                            FolderCatalogContent.Content(
                                items = items,
                                nextCursor = nextCursor,
                                autoLoadAllowed = !append || items.size > existing?.items.orEmpty().size,
                            )
                        }
                    }
                    is ExecuteCollectionListResult.DefinitionUnavailable ->
                        failure(result.reason)
                    is ExecuteCollectionListResult.ProviderUnavailable ->
                        failure(
                            "Provider '${result.providerId}' is unavailable",
                        )
                    is ExecuteCollectionListResult.UnsupportedGlobalSort ->
                        failure(
                            "This List sort is unavailable for the provider",
                        )
                    is ExecuteCollectionListResult.UnsupportedResidual ->
                        failure(result.reasons.joinToString(separator = "; "))
                    ExecuteCollectionListResult.CacheMiss ->
                        failure("No cached data is available")
                    is ExecuteCollectionListResult.ProviderFailure ->
                        failure(
                            result.cause.message ?: "Provider request failed",
                        )
                    is ExecuteCollectionListResult.PaginationInvariantFailure ->
                        failure(result.reason)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                if (request.value == executingRequest && selectedListId.value == listId &&
                    activeListDefinition == definition
                ) {
                    content.value = failure(error.message ?: "Collection List execution failed")
                }
            }
        }

        listJob = job
        job.invokeOnCompletion {
            if (listJob === job) {
                listJob = null
            }
        }
    }

    private companion object {
        const val CATALOG_PAGE_SIZE = 30
    }
}
