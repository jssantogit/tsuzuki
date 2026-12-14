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
import kotlinx.coroutines.withTimeoutOrNull
import tachiyomi.domain.tsuzuki.catalog.diagnostics.recordCatalogProjection
import tachiyomi.domain.tsuzuki.catalog.diagnostics.recordCatalogProviderResult
import tachiyomi.domain.tsuzuki.catalog.diagnostics.recordCatalogProviderSet
import tachiyomi.domain.tsuzuki.catalog.diagnostics.recordCatalogRenderReady
import tachiyomi.domain.tsuzuki.catalog.diagnostics.toCatalogDiagnosticOutcome
import tachiyomi.domain.tsuzuki.catalog.interactor.SearchDuplicateEvidence
import tachiyomi.domain.tsuzuki.catalog.interactor.SearchIntegrations
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPage
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPresentationProjection
import tachiyomi.domain.tsuzuki.catalog.model.CatalogQuery
import tachiyomi.domain.tsuzuki.catalog.model.CatalogSort
import tachiyomi.domain.tsuzuki.catalog.model.collapseFastCatalogPresentationWithGroups
import tachiyomi.domain.tsuzuki.catalog.model.deduplicateCatalogItemsAcrossSectionsWithGroups
import tachiyomi.domain.tsuzuki.catalog.model.harmonizeCatalogTitlesAcrossSections
import tachiyomi.domain.tsuzuki.catalog.model.mergeCatalogItemsByVerifiedIdentity
import tachiyomi.domain.tsuzuki.catalog.model.prioritizeCatalogSearchResults
import tachiyomi.domain.tsuzuki.catalog.model.retainCorroboratedPresentationScores
import tachiyomi.domain.tsuzuki.catalog.model.safeExternalIdsOrNull
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttribute
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttributeValue
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticEventName
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticOutcome
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticStage
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSubsystem
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticTrace
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticWorkflow
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticRecorder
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
    data class OpenBibliographicPreview(val item: CatalogItem) : TsuzukiSearchEvent

    data class LibraryFeedback(val success: Boolean) : TsuzukiSearchEvent

    data object OpenTitleFailed : TsuzukiSearchEvent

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
    private val diagnosticRecorder: StructuredDiagnosticRecorder,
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
            searchIntegrations.detailRatingChanges.collectLatest {
                val current = _state.value
                _state.value = current.withDetailRatings()
            }
        }
        viewModelScope.launch {
            registry.observeChanges().collectLatest {
                loadDiscover()
            }
        }
    }

    private fun SearchState.withDetailRatings(): SearchState = when (this) {
        is SearchState.Results -> copy(items = searchIntegrations.projectDetailRatings(items))
        is SearchState.Discover -> copy(
            blocks = blocks.map { block ->
                block.copy(items = searchIntegrations.projectDetailRatings(block.items))
            },
        )
        else -> this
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
            val activeSearchProviders = registry.searchProviders()
            val trace = DiagnosticTrace.start(
                recorder = diagnosticRecorder,
                workflow = DiagnosticWorkflow.CATALOG_SEARCH,
                subsystem = DiagnosticSubsystem.CATALOG,
            )
            trace.recordCatalogProviderSet(
                providerIds = activeSearchProviders.map { it.integrationId.value },
                stage = DiagnosticStage.SEARCH,
            )
            trace.recordCatalogProviderSet(
                providerIds = registry.ratingsProviders().map { it.integrationId.value },
                stage = DiagnosticStage.LOOKUP,
            )
            if (activeSearchProviders.isEmpty()) {
                trace.child().event(
                    subsystem = DiagnosticSubsystem.CATALOG,
                    name = DiagnosticEventName.WORKFLOW_COMPLETED,
                    stage = DiagnosticStage.COMPLETE,
                    outcome = DiagnosticOutcome.EMPTY,
                )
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
                    executeCatalogSearchPresentation(
                        searchIntegrations,
                        diagnosticRecorder,
                        trace,
                        normalized,
                        RATING_PUBLICATION_WINDOW_MS,
                    ) { ordered ->
                        withContext(Dispatchers.Main.immediate) {
                            if (generation == operationGeneration) {
                                if (ordered.isEmpty()) {
                                    _state.value = SearchState.Empty(normalized)
                                } else {
                                    trace.recordCatalogRenderReady(diagnosticRecorder, ordered)
                                    _state.value = SearchState.Results(normalized, ordered).withDetailRatings()
                                }
                            }
                        }
                    }
                }
            } catch (error: CancellationException) {
                trace.child().event(
                    subsystem = DiagnosticSubsystem.CATALOG,
                    name = DiagnosticEventName.WORKFLOW_COMPLETED,
                    stage = DiagnosticStage.COMPLETE,
                    outcome = error.toCatalogDiagnosticOutcome(),
                )
                throw error
            } catch (error: Throwable) {
                trace.child().event(
                    subsystem = DiagnosticSubsystem.CATALOG,
                    name = DiagnosticEventName.WORKFLOW_COMPLETED,
                    stage = DiagnosticStage.COMPLETE,
                    outcome = error.toCatalogDiagnosticOutcome(),
                )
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
            } catch (_: Throwable) {
                // A detail navigation failure is not a search failure. Keep the current results.
                if (item.provider.equals("anilist", ignoreCase = true) && item.safeExternalIdsOrNull() != null) {
                    eventChannel.send(TsuzukiSearchEvent.OpenBibliographicPreview(item))
                } else {
                    eventChannel.send(TsuzukiSearchEvent.OpenTitleFailed)
                }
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
        val trace = DiagnosticTrace.start(
            recorder = diagnosticRecorder,
            workflow = DiagnosticWorkflow.CATALOG_DISCOVER,
            subsystem = DiagnosticSubsystem.CATALOG,
        )
        trace.recordCatalogProviderSet(
            providerIds = providers.map { it.integrationId.value },
            stage = DiagnosticStage.SEARCH,
        )
        if (providers.isEmpty()) {
            trace.child().event(
                subsystem = DiagnosticSubsystem.CATALOG,
                name = DiagnosticEventName.WORKFLOW_COMPLETED,
                stage = DiagnosticStage.COMPLETE,
                outcome = DiagnosticOutcome.EMPTY,
            )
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
                val snapshotSignals = Channel<Unit>(Channel.CONFLATED)

                suspend fun publishSnapshot() {
                    val published = snapshot
                    withContext(Dispatchers.Main.immediate) {
                        if (generation == operationGeneration) {
                            trace.recordCatalogRenderReady(
                                diagnosticRecorder,
                                published.blocks.flatMap(DiscoverBlock::items),
                            )
                            _state.value = published.withDetailRatings()
                        }
                    }
                }

                suspend fun publishVisibleSnapshot() {
                    val ordered = rawBlocks.values.sortedBy { it.kind.ordinal }
                    val harmonized = harmonizeCatalogTitlesAcrossSections(
                        ordered.map(DiscoverBlock::items),
                    )
                    val verifiedProjection = deduplicateCatalogItemsAcrossSectionsWithGroups(harmonized)
                    val verifiedSections = verifiedProjection.sections
                    val preProjectionItems = verifiedSections.flatten()
                    val refreshedGroups = verifiedProjection.groups.map { group ->
                        val representative = preProjectionItems.firstOrNull {
                            it.provider == group.representative.provider &&
                                it.providerId == group.representative.providerId
                        } ?: group.representative
                        group.copy(representative = representative)
                    }
                    trace.recordCatalogProjection(
                        recorder = diagnosticRecorder,
                        inputItems = harmonized.flatten(),
                        projection = CatalogPresentationProjection(preProjectionItems, refreshedGroups),
                        stage = DiagnosticStage.MATCH,
                    )
                    val recoveredItems = retainCorroboratedPresentationScores(
                        CatalogPresentationProjection(preProjectionItems, refreshedGroups),
                        harmonized.flatten(),
                    )
                    val projection = collapseFastCatalogPresentationWithGroups(recoveredItems)
                    trace.recordCatalogProjection(
                        recorder = diagnosticRecorder,
                        inputItems = recoveredItems,
                        projection = projection,
                        stage = DiagnosticStage.RECONCILE,
                    )
                    val visibleItems = retainCorroboratedPresentationScores(projection, recoveredItems)
                        .associateBy { it.provider to it.providerId }
                    val deduplicated = verifiedSections.map { rows ->
                        rows.mapNotNull { visibleItems[it.provider to it.providerId] }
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
                    snapshotSignals.trySend(Unit)
                    Unit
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
                        // Hidden rows can still contribute identity and ratings to a visible group.
                        // Reproject raw shelves in one coalesced batch instead of regrouping per row.
                        snapshotSignals.trySend(Unit)
                        Unit
                    }

                coroutineScope {
                    val snapshotPublisher = launch {
                        var publishedFirstSnapshot = false
                        for (signal in snapshotSignals) {
                            if (publishedFirstSnapshot) {
                                delay(RATING_PUBLICATION_WINDOW_MS)
                            } else {
                                publishedFirstSnapshot = true
                            }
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
                                    trace = trace,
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
                                    trace = trace,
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
                                    trace = trace,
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
                                    trace = trace,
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
                                    trace = trace,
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
                    // Publish one final full projection after all base and enrichment jobs have settled.
                    snapshotSignals.close()
                    snapshotPublisher.cancelAndJoin()
                    publicationGate.withLock { publishVisibleSnapshot() }
                }
            }
            trace.child().event(
                subsystem = DiagnosticSubsystem.CATALOG,
                name = DiagnosticEventName.WORKFLOW_COMPLETED,
                stage = DiagnosticStage.COMPLETE,
                outcome = DiagnosticOutcome.SUCCEEDED,
            )
        } catch (error: CancellationException) {
            trace.child().event(
                subsystem = DiagnosticSubsystem.CATALOG,
                name = DiagnosticEventName.WORKFLOW_COMPLETED,
                stage = DiagnosticStage.COMPLETE,
                outcome = error.toCatalogDiagnosticOutcome(),
            )
            throw error
        } catch (error: Throwable) {
            trace.child().event(
                subsystem = DiagnosticSubsystem.CATALOG,
                name = DiagnosticEventName.WORKFLOW_COMPLETED,
                stage = DiagnosticStage.COMPLETE,
                outcome = error.toCatalogDiagnosticOutcome(),
            )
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
        trace: DiagnosticTrace,
        onPartial: suspend (DiscoverBlock) -> Unit = {},
        request: suspend (DiscoveryProvider) -> Result<CatalogPage>,
    ): DiscoverBlock = coroutineScope {
        val providerItems = MutableList<List<CatalogItem>?>(providers.size) { null }
        val pending = providers.mapIndexed { index, provider ->
            async {
                val startedAtNanos = System.nanoTime()
                val items = try {
                    val result = discoveryRequestGate.withPermit {
                        request(provider)
                    }
                    val error = result.exceptionOrNull()
                    if (error is CancellationException) throw error
                    val providerItems = result.getOrElse { emptyPage() }.items
                    trace.recordCatalogProviderResult(
                        providerId = provider.integrationId.value,
                        stage = DiagnosticStage.SEARCH,
                        outcome = when {
                            error != null -> error.toCatalogDiagnosticOutcome()
                            providerItems.isEmpty() -> DiagnosticOutcome.EMPTY
                            else -> DiagnosticOutcome.SUCCEEDED
                        },
                        candidateCount = providerItems.size,
                        durationMillis = (System.nanoTime() - startedAtNanos).div(1_000_000L).coerceAtLeast(0L),
                        queryIndex = kind.ordinal,
                    )
                    providerItems
                } catch (error: CancellationException) {
                    trace.recordCatalogProviderResult(
                        providerId = provider.integrationId.value,
                        stage = DiagnosticStage.SEARCH,
                        outcome = error.toCatalogDiagnosticOutcome(),
                        candidateCount = 0,
                        durationMillis = (System.nanoTime() - startedAtNanos).div(1_000_000L).coerceAtLeast(0L),
                        queryIndex = kind.ordinal,
                    )
                    throw error
                } catch (error: Throwable) {
                    trace.recordCatalogProviderResult(
                        providerId = provider.integrationId.value,
                        stage = DiagnosticStage.SEARCH,
                        outcome = error.toCatalogDiagnosticOutcome(),
                        candidateCount = 0,
                        durationMillis = (System.nanoTime() - startedAtNanos).div(1_000_000L).coerceAtLeast(0L),
                        queryIndex = kind.ordinal,
                    )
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

private fun CatalogItem.hasAdditionalRatingEvidenceComparedTo(previous: CatalogItem): Boolean =
    externalIds != previous.externalIds ||
        title != previous.title ||
        titles != previous.titles ||
        authors != previous.authors ||
        artists != previous.artists ||
        startDate != previous.startDate

/** Same native acquisition, identity reconciliation and rating projection used by interactive Search. */
internal suspend fun executeCatalogSearchPresentation(
    searchIntegrations: SearchIntegrations,
    diagnosticRecorder: StructuredDiagnosticRecorder,
    trace: DiagnosticTrace,
    normalized: String,
    ratingPublicationWindowMillis: Long = 80L,
    targetFilter: ((CatalogItem) -> Boolean)? = null,
    enrichmentBudgetMillis: Long? = null,
    onBaseReady: suspend () -> Unit = {},
    onIdentityRows: (suspend (List<CatalogItem>) -> Unit)? = null,
    onDuplicateEvidence: (suspend (SearchDuplicateEvidence) -> Unit)? = null,
    onResults: suspend (List<CatalogItem>) -> Unit,
): Boolean {
    suspend fun publishResults(items: List<CatalogItem>) {
        val projection = collapseFastCatalogPresentationWithGroups(items)
        trace.recordCatalogProjection(
            recorder = diagnosticRecorder,
            inputItems = items,
            projection = projection,
            stage = DiagnosticStage.RECONCILE,
        )
        val recovered = retainCorroboratedPresentationScores(projection, items)
        val rated = if (recovered == projection.items) {
            recovered
        } else {
            searchIntegrations.refreshProjectedRatings(recovered)
        }
        val ordered = prioritizeCatalogSearchResults(normalized, rated)
        onResults(ordered)
    }

    val nativeItems = searchIntegrations.executeBaseProgressivelyWithNativeRows(
        query = CatalogQuery(query = normalized, sort = CatalogSort.RELEVANCE),
    ) { partialItems ->
        val visible = targetFilter?.let(partialItems::filter) ?: partialItems
        if (visible.isNotEmpty()) {
            publishResults(visible)
        }
    }
    val baseItems = targetFilter?.let(nativeItems::filter) ?: nativeItems
    // Identity consumers receive only verified merges, before any visual suppression.
    onIdentityRows?.invoke(searchIntegrations.consolidateEnrichedResults(baseItems))
    onBaseReady()
    if (baseItems.isEmpty()) {
        trace.child().event(
            subsystem = DiagnosticSubsystem.CATALOG,
            name = DiagnosticEventName.WORKFLOW_COMPLETED,
            stage = DiagnosticStage.COMPLETE,
            outcome = DiagnosticOutcome.EMPTY,
            attributes = mapOf(
                DiagnosticAttribute.ITEM_COUNT to DiagnosticAttributeValue.Number(0),
            ),
        )
        onResults(emptyList())
        return true
    }

    // Native details and ratings remain independent. Serialize evidence updates;
    // never mutate the published list and never reorder the native candidate indices.
    suspend fun enrich(): Unit = coroutineScope {
        val candidates = baseItems.toMutableList()
        var details = SearchDuplicateEvidence()
        val publicationGate = Mutex()
        var ratingsStarted = false
        suspend fun publish() {
            val rows = if (ratingsStarted || details.details.isNotEmpty()) {
                searchIntegrations.consolidateEnrichedResults(candidates, details.details)
            } else {
                candidates.toList()
            }
            if (onIdentityRows != null) {
                val identityRows = if (ratingsStarted || details.details.isNotEmpty()) {
                    rows
                } else {
                    searchIntegrations.consolidateEnrichedResults(rows)
                }
                onIdentityRows(identityRows)
            }
            val projected = if (details.details.isEmpty() && details.creatorAliases.isEmpty()) {
                CatalogPresentationProjection(rows, emptyList())
            } else {
                searchIntegrations.projectSearchResultsWithGroups(rows, details)
            }
            if (details.details.isNotEmpty() || details.creatorAliases.isNotEmpty()) {
                trace.recordCatalogProjection(
                    recorder = diagnosticRecorder,
                    inputItems = rows,
                    projection = projected,
                    stage = DiagnosticStage.MATCH,
                )
            }
            val recovered = retainCorroboratedPresentationScores(projected, rows)
            publishResults(
                if (recovered == projected.items) {
                    recovered
                } else {
                    searchIntegrations.refreshProjectedRatings(recovered)
                },
            )
        }
        publish()
        // Native identity changes must be reflected immediately. Rating-only
        // updates can arrive in bursts; coalesce their expensive full projection.
        val ratingSignals = Channel<Unit>(Channel.CONFLATED)
        val ratingPublisher = launch {
            var publishedFirstUpdate = false
            for (signal in ratingSignals) {
                if (publishedFirstUpdate) {
                    delay(ratingPublicationWindowMillis)
                } else {
                    publishedFirstUpdate = true
                }
                publicationGate.withLock { publish() }
            }
        }
        val duplicateEvidenceJob = launch {
            // Visual suppression cannot remove a native candidate from evidence acquisition.
            // The domain interactor independently bounds native details and creator alias calls.
            val fetched = searchIntegrations.fetchSearchDuplicateEvidence(
                items = baseItems,
                onDetailsReady = { partial ->
                    publicationGate.withLock {
                        details = partial
                        ratingSignals.trySend(Unit)
                    }
                },
                trace = trace,
            )
            onDuplicateEvidence?.invoke(fetched)
            publicationGate.withLock {
                details = fetched
                publish()
            }
        }
        val enriched = searchIntegrations.enrichRatingsProgressively(baseItems) { index, item ->
            if (index !in candidates.indices) return@enrichRatingsProgressively
            publicationGate.withLock {
                candidates[index] = item
                ratingsStarted = true
                ratingSignals.trySend(Unit)
            }
        }
        publicationGate.withLock {
            enriched.forEachIndexed { index, item -> candidates[index] = item }
            ratingsStarted = true
        }
        duplicateEvidenceJob.join()

        // Native details can supply the year, creator or explicit rating-provider
        // mapping that a sparse search row lacked. Re-run ratings only for rows whose
        // verified detail actually improved those matching inputs.
        if (details.details.isNotEmpty()) {
            val detailEnriched = searchIntegrations.enrichSearchRatingMetadata(candidates, details.details)
            val refreshRows = detailEnriched.mapIndexedNotNull { index, item ->
                item.takeIf {
                    !it.hasIdentityConflict && it.hasAdditionalRatingEvidenceComparedTo(candidates[index])
                }?.let { index to it }
            }
            if (refreshRows.isNotEmpty()) {
                val targetIndices = refreshRows.map { it.first }
                val targetIndexSet = targetIndices.toHashSet()
                val refreshed = searchIntegrations.enrichRatingsProgressively(
                    items = refreshRows.map { it.second },
                    additionalCandidates = detailEnriched.filterIndexed { index, _ -> index !in targetIndexSet },
                ) { index, item ->
                    val targetIndex = targetIndices[index]
                    publicationGate.withLock {
                        candidates[targetIndex] = item
                        ratingSignals.trySend(Unit)
                    }
                }
                publicationGate.withLock {
                    refreshed.forEachIndexed { index, item ->
                        candidates[targetIndices[index]] = item
                    }
                    ratingsStarted = true
                    publish()
                }
            }
        }

        // The final immutable snapshot always contains all ratings, including
        // changes that arrived inside the last coalescing window.
        ratingSignals.close()
        ratingPublisher.cancelAndJoin()
        publicationGate.withLock { publish() }
    }

    val complete = if (enrichmentBudgetMillis == null) {
        enrich()
        true
    } else {
        require(enrichmentBudgetMillis > 0)
        withTimeoutOrNull(enrichmentBudgetMillis) {
            enrich()
            true
        } == true
    }
    trace.child().event(
        subsystem = DiagnosticSubsystem.CATALOG,
        name = DiagnosticEventName.WORKFLOW_COMPLETED,
        stage = DiagnosticStage.COMPLETE,
        outcome = if (complete) DiagnosticOutcome.SUCCEEDED else DiagnosticOutcome.PARTIAL,
        attributes = mapOf(
            DiagnosticAttribute.ITEM_COUNT to DiagnosticAttributeValue.Number(baseItems.size.toLong()),
        ),
    )
    return complete
}
