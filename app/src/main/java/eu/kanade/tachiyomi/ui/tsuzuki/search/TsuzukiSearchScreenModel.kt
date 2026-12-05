package eu.kanade.tachiyomi.ui.tsuzuki.search

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import tachiyomi.domain.tsuzuki.catalog.interactor.SearchDuplicateEvidence
import tachiyomi.domain.tsuzuki.catalog.interactor.SearchIntegrations
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPage
import tachiyomi.domain.tsuzuki.catalog.model.CatalogQuery
import tachiyomi.domain.tsuzuki.catalog.model.CatalogSort
import tachiyomi.domain.tsuzuki.catalog.model.collapseCorroboratedSearchDuplicates
import tachiyomi.domain.tsuzuki.catalog.model.collapseFastCatalogPresentation
import tachiyomi.domain.tsuzuki.catalog.model.deduplicateCatalogItemsAcrossSections
import tachiyomi.domain.tsuzuki.catalog.model.harmonizeCatalogTitlesAcrossSections
import tachiyomi.domain.tsuzuki.catalog.model.mergeCatalogItemsByVerifiedIdentity
import tachiyomi.domain.tsuzuki.catalog.model.prioritizeCatalogSearchResults
import tachiyomi.domain.tsuzuki.integration.DiscoveryProvider
import tachiyomi.domain.tsuzuki.integration.IntegrationRegistry
import tachiyomi.domain.tsuzuki.interactor.MaterializeCanonicalTitleFromCatalog
import tachiyomi.domain.tsuzuki.library.interactor.AddCatalogItemToLibrary

@Immutable
sealed interface SearchState {
    data object Loading : SearchState

    data class NeedsIntegration(
        val recentSearches: List<String> = emptyList(),
    ) : SearchState

    data class Discover(
        val recentSearches: List<String>,
        val blocks: List<DiscoverBlock>,
    ) : SearchState

    data class Results(
        val query: String,
        val items: List<CatalogItem>,
    ) : SearchState

    data class Empty(
        val query: String,
    ) : SearchState

    data class Error(
        val query: String?,
        val error: Throwable,
    ) : SearchState
}

@Immutable
data class DiscoverBlock(
    val kind: DiscoverKind,
    val items: List<CatalogItem>,
)

enum class DiscoverKind {
    TRENDING,
    POPULAR,
    TOP_RATED,
    FAVORITES,
    RECENTLY_UPDATED,
}

sealed interface TsuzukiSearchEvent {
    data class LibraryFeedback(val success: Boolean) : TsuzukiSearchEvent

    data class OpenCanonicalTitle(
        val canonicalTitleId: String,
    ) : TsuzukiSearchEvent
}

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class TsuzukiSearchScreenModel(
    private val searchIntegrations: SearchIntegrations,
    private val registry: IntegrationRegistry,
    private val searchPreferences: TsuzukiSearchPreferences,
    private val materializeCanonicalTitleFromCatalog: MaterializeCanonicalTitleFromCatalog,
    private val addCatalogItemToLibrary: AddCatalogItemToLibrary,
    private val computationDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {

    private val _state = MutableStateFlow<SearchState>(SearchState.Loading)
    val state: StateFlow<SearchState> = _state.asStateFlow()

    private val eventChannel = Channel<TsuzukiSearchEvent>(Channel.BUFFERED)
    val events = eventChannel.receiveAsFlow()

    private var operation: Job? = null
    private var operationGeneration = 0L

    // Shared by every Discover block so a single screen load cannot fan out provider requests without a bound.
    private val discoveryRequestGate = Semaphore(DISCOVER_NETWORK_CONCURRENCY)

    init {
        loadDiscover()
        viewModelScope.launch {
            registry.observeChanges().collectLatest {
                loadDiscover()
            }
        }
    }

    fun search(query: String): Job {
        operation?.cancel()
        val generation = ++operationGeneration
        val normalized = query.trim()
        operation = viewModelScope.launch {
            registry.awaitReady()
            if (generation != operationGeneration) return@launch
            if (normalized.isEmpty()) {
                loadDiscoverNow(generation)
                return@launch
            }

            searchPreferences.recordSearch(normalized)
            if (registry.searchProviders().isEmpty()) {
                if (generation == operationGeneration) {
                    _state.value = SearchState.NeedsIntegration(
                        recentSearches = searchPreferences.getRecentSearches(),
                    )
                }
                return@launch
            }

            _state.value = SearchState.Loading
            try {
                // Keep provider decoding, normalization, identity reconciliation and ratings
                // projection off the UI thread. Only immutable snapshots cross back to Main.
                withContext(computationDispatcher) {
                    suspend fun publishResults(
                        items: List<CatalogItem>,
                        evidence: SearchDuplicateEvidence = SearchDuplicateEvidence(),
                    ) {
                        val grouped = collapseFastCatalogPresentation(items, evidence.details)
                        val ordered = prioritizeCatalogSearchResults(normalized, grouped)
                        withContext(Dispatchers.Main.immediate) {
                            if (generation == operationGeneration) {
                                _state.value = SearchState.Results(normalized, ordered)
                            }
                        }
                    }

                    val baseItems = searchIntegrations.executeBaseProgressivelyWithNativeRows(
                        query = CatalogQuery(query = normalized, sort = CatalogSort.RELEVANCE),
                    ) { partialItems ->
                        if (partialItems.isNotEmpty()) {
                            publishResults(collapseCorroboratedSearchDuplicates(partialItems))
                        }
                    }
                    if (baseItems.isEmpty()) {
                        withContext(Dispatchers.Main.immediate) {
                            if (generation == operationGeneration) {
                                _state.value = SearchState.Empty(normalized)
                            }
                        }
                        return@withContext
                    }

                    // Native details and ratings remain independent. Serialize evidence updates;
                    // never mutate the published list and never reorder the native candidate indices.
                    coroutineScope {
                        val candidates = baseItems.toMutableList()
                        var details = SearchDuplicateEvidence()
                        val publicationGate = Mutex()
                        var ratingsStarted = false
                        suspend fun publish() {
                            val rows = if (ratingsStarted) {
                                searchIntegrations.consolidateEnrichedResults(candidates)
                            } else {
                                candidates.toList()
                            }
                            publishResults(searchIntegrations.projectSearchResults(rows, details), details)
                        }
                        publish()
                        // Native identity changes must be reflected immediately. Rating-only
                        // updates can arrive in bursts; coalesce their expensive full projection.
                        val ratingSignals = Channel<Unit>(Channel.CONFLATED)
                        val ratingPublisher = launch {
                            for (signal in ratingSignals) {
                                delay(RATING_PUBLICATION_WINDOW_MS)
                                publicationGate.withLock { publish() }
                            }
                        }
                        launch {
                            val fetched = searchIntegrations.fetchSearchDuplicateEvidence(baseItems) { partial ->
                                publicationGate.withLock {
                                    details = partial
                                    publish()
                                }
                            }
                            publicationGate.withLock {
                                details = fetched
                                publish()
                            }
                        }
                        val enriched = searchIntegrations.enrichRatingsProgressively(baseItems) { index, item ->
                            if (index !in candidates.indices) return@enrichRatingsProgressively
                            publicationGate.withLock {
                                val identityChanged = candidates[index].externalIds != item.externalIds ||
                                    candidates[index].hasIdentityConflict != item.hasIdentityConflict
                                candidates[index] = item
                                ratingsStarted = true
                                if (identityChanged) {
                                    publish()
                                } else {
                                    ratingSignals.trySend(Unit)
                                }
                            }
                        }
                        // The final immutable snapshot always contains all ratings, including
                        // changes that arrived inside the last coalescing window.
                        ratingSignals.close()
                        ratingPublisher.cancelAndJoin()
                        publicationGate.withLock {
                            enriched.forEachIndexed { index, item -> candidates[index] = item }
                            ratingsStarted = true
                            publish()
                        }
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                if (generation == operationGeneration) {
                    _state.value = SearchState.Error(normalized, error)
                }
            }
        }
        return operation!!
    }

    fun loadDiscover(): Job {
        operation?.cancel()
        val generation = ++operationGeneration
        operation = viewModelScope.launch {
            loadDiscoverNow(generation)
        }
        return operation!!
    }

    private val librarySaveGate = Mutex()

    fun saveResult(item: CatalogItem): Job = viewModelScope.launch {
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
        eventChannel.send(TsuzukiSearchEvent.LibraryFeedback(success))
    }

    fun openResult(item: CatalogItem): Job? {
        val materializer = materializeCanonicalTitleFromCatalog ?: return null
        return viewModelScope.launch {
            try {
                val title = materializer.execute(item)
                eventChannel.send(
                    TsuzukiSearchEvent.OpenCanonicalTitle(title.id),
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                _state.value = SearchState.Error(
                    query = null,
                    error = error,
                )
            }
        }
    }

    fun clearRecentSearches() {
        searchPreferences.clear()
        loadDiscover()
    }

    private suspend fun loadDiscoverNow(generation: Long) {
        registry.awaitReady()
        if (generation != operationGeneration) return
        val recentSearches = searchPreferences.getRecentSearches()
        val providers = registry.discoveryProviders()
        if (providers.isEmpty()) {
            _state.value = if (
                recentSearches.isEmpty() &&
                registry.searchProviders().isEmpty()
            ) {
                SearchState.NeedsIntegration()
            } else {
                SearchState.Discover(
                    recentSearches = recentSearches,
                    blocks = emptyList(),
                )
            }
            return
        }

        if (generation != operationGeneration) return
        _state.value = SearchState.Discover(
            recentSearches = recentSearches,
            blocks = emptyList(),
        )
        try {
            withContext(computationDispatcher) {
                val publicationGate = Mutex()
                // Keep raw provider rows for stable enrichment indices; the published snapshot is deduplicated.
                val rawBlocks = mutableMapOf<DiscoverKind, DiscoverBlock>()
                var snapshot = SearchState.Discover(recentSearches, emptyList())
                val ratingSignals = Channel<Unit>(Channel.CONFLATED)

                suspend fun publishSnapshot() {
                    val published = snapshot
                    withContext(Dispatchers.Main.immediate) {
                        if (generation == operationGeneration) _state.value = published
                    }
                }

                suspend fun publishVisibleSnapshot() {
                    val ordered = rawBlocks.values.sortedBy { it.kind.ordinal }
                    val harmonized = harmonizeCatalogTitlesAcrossSections(
                        ordered.map(DiscoverBlock::items),
                    )
                    val verifiedSections = deduplicateCatalogItemsAcrossSections(harmonized)
                    val visibleIds = collapseFastCatalogPresentation(verifiedSections.flatten())
                        .map { it.provider to it.providerId }.toSet()
                    val deduplicated = verifiedSections.map { rows ->
                        rows.filter { (it.provider to it.providerId) in visibleIds }
                    }
                    snapshot = SearchState.Discover(
                        recentSearches = recentSearches,
                        blocks = ordered.mapIndexedNotNull { index, block ->
                            deduplicated[index].takeIf { it.isNotEmpty() }?.let { items ->
                                block.copy(items = searchIntegrations.refreshProjectedRatings(items))
                            }
                        },
                    )
                    publishSnapshot()
                }

                suspend fun publishBlock(block: DiscoverBlock) = publicationGate.withLock {
                    if (block.items.isEmpty()) {
                        rawBlocks.remove(block.kind)
                    } else {
                        rawBlocks[block.kind] = block
                    }
                    publishVisibleSnapshot()
                }

                suspend fun publishItem(kind: DiscoverKind, index: Int, item: CatalogItem) =
                    publicationGate.withLock {
                        val block = rawBlocks[kind] ?: return@withLock
                        if (index !in block.items.indices) return@withLock
                        val previous = block.items[index]
                        val updated = item.copy(titles = item.titles + previous.titles)
                        rawBlocks[kind] = block.copy(
                            items = block.items.toMutableList().apply {
                                this[index] = updated
                            },
                        )
                        val identityChanged = previous.externalIds != updated.externalIds ||
                            previous.hasIdentityConflict != updated.hasIdentityConflict ||
                            previous.title != updated.title ||
                            previous.titles != updated.titles ||
                            previous.format != updated.format ||
                            previous.startDate != updated.startDate ||
                            previous.authors != updated.authors ||
                            previous.artists != updated.artists ||
                            previous.coverUrl != updated.coverUrl ||
                            previous.chapterCount != updated.chapterCount ||
                            previous.volumeCount != updated.volumeCount
                        if (identityChanged) {
                            publishVisibleSnapshot()
                        } else {
                            // Even a hidden row may contribute ratings to a visible verified group.
                            // Reproject the raw shelves, never replace a merged card with one raw row.
                            ratingSignals.trySend(Unit)
                        }
                    }

                coroutineScope {
                    val ratingPublisher = launch {
                        for (signal in ratingSignals) {
                            delay(RATING_PUBLICATION_WINDOW_MS)
                            publicationGate.withLock { publishVisibleSnapshot() }
                        }
                    }
                    val completedBlocks = Channel<DiscoverBlock>(DISCOVER_REQUEST_COUNT)
                    val baseJobs = listOf(
                        launch {
                            completedBlocks.send(
                                discoverBlock(
                                    kind = DiscoverKind.TRENDING,
                                    providers = providers,
                                    onPartial = { block ->
                                        if (block.items.isNotEmpty()) {
                                            publishBlock(block)
                                        }
                                    },
                                ) { provider ->
                                    provider.trending(offset = 0, limit = DISCOVER_LIMIT)
                                },
                            )
                        },
                        launch {
                            completedBlocks.send(
                                discoverBlock(
                                    kind = DiscoverKind.POPULAR,
                                    providers = providers,
                                    onPartial = { block ->
                                        if (block.items.isNotEmpty()) {
                                            publishBlock(block)
                                        }
                                    },
                                ) { provider ->
                                    provider.popular(offset = 0, limit = DISCOVER_LIMIT)
                                },
                            )
                        },
                        launch {
                            completedBlocks.send(
                                discoverBlock(
                                    kind = DiscoverKind.TOP_RATED,
                                    providers = providers,
                                    onPartial = { block ->
                                        if (block.items.isNotEmpty()) {
                                            publishBlock(block)
                                        }
                                    },
                                ) { provider ->
                                    provider.topRated(offset = 0, limit = DISCOVER_LIMIT)
                                },
                            )
                        },
                        launch {
                            completedBlocks.send(
                                discoverBlock(
                                    kind = DiscoverKind.FAVORITES,
                                    providers = providers,
                                    onPartial = { block ->
                                        if (block.items.isNotEmpty()) {
                                            publishBlock(block)
                                        }
                                    },
                                ) { provider ->
                                    provider.favorites(offset = 0, limit = DISCOVER_LIMIT)
                                },
                            )
                        },
                        launch {
                            completedBlocks.send(
                                discoverBlock(
                                    kind = DiscoverKind.RECENTLY_UPDATED,
                                    providers = providers,
                                    onPartial = { block ->
                                        if (block.items.isNotEmpty()) {
                                            publishBlock(block)
                                        }
                                    },
                                ) { provider ->
                                    provider.recentlyUpdated(offset = 0, limit = DISCOVER_LIMIT)
                                },
                            )
                        },
                    )
                    val enrichmentJobs = mutableListOf<Job>()
                    repeat(baseJobs.size) {
                        val block = completedBlocks.receive()
                        if (block.items.isNotEmpty()) {
                            publishBlock(block)
                            enrichmentJobs += launch {
                                val enriched = searchIntegrations.enrichRatingsProgressively(block.items) {
                                        index,
                                        item,
                                    ->
                                    publishItem(block.kind, index, item)
                                }
                                publishBlock(block.copy(items = enriched))
                            }
                        }
                    }
                    baseJobs.forEach { it.join() }
                    enrichmentJobs.forEach { it.join() }
                    // Each completed block has published its final full projection.
                    ratingSignals.close()
                    ratingPublisher.cancelAndJoin()
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            if (generation == operationGeneration) {
                _state.value = SearchState.Error(
                    query = null,
                    error = error,
                )
            }
        }
    }

    private suspend fun discoverBlock(
        kind: DiscoverKind,
        providers: List<DiscoveryProvider>,
        onPartial: suspend (DiscoverBlock) -> Unit = {},
        request: suspend (DiscoveryProvider) -> Result<CatalogPage>,
    ): DiscoverBlock = coroutineScope {
        val providerItems = MutableList<List<CatalogItem>?>(providers.size) { null }
        val pending = providers.mapIndexed { index, provider ->
            async {
                val items = try {
                    val result = discoveryRequestGate.withPermit {
                        request(provider)
                    }
                    val error = result.exceptionOrNull()
                    if (error is CancellationException) throw error
                    result.getOrElse { emptyPage() }.items
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Throwable) {
                    emptyList()
                }
                index to items
            }
        }.toMutableList()

        var block = DiscoverBlock(kind = kind, items = emptyList())
        while (pending.isNotEmpty()) {
            val (completed, result) = awaitNext(pending)
            pending.remove(completed)
            val (index, items) = result
            providerItems[index] = items
            block = DiscoverBlock(
                kind = kind,
                items = providerItems
                    .filterNotNull()
                    .flatten()
                    .let(::mergeCatalogItemsByVerifiedIdentity),
            )
            onPartial(block)
        }
        block
    }

    private suspend fun <T> awaitNext(
        pending: List<Deferred<T>>,
    ): Pair<Deferred<T>, T> = select {
        pending.forEach { deferred ->
            deferred.onAwait { value -> deferred to value }
        }
    }

    private fun emptyPage() = CatalogPage(
        items = emptyList(),
        hasNextPage = false,
    )

    private companion object {
        const val RATING_PUBLICATION_WINDOW_MS = 80L
        const val DISCOVER_LIMIT = 20
        const val DISCOVER_REQUEST_COUNT = 5
        const val DISCOVER_NETWORK_CONCURRENCY = 4
    }
}
