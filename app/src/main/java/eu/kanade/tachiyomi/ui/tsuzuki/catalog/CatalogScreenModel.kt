package eu.kanade.tachiyomi.ui.tsuzuki.catalog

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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tachiyomi.domain.tsuzuki.catalog.diagnostics.recordCatalogProjection
import tachiyomi.domain.tsuzuki.catalog.diagnostics.recordCatalogProviderResult
import tachiyomi.domain.tsuzuki.catalog.diagnostics.recordCatalogProviderSet
import tachiyomi.domain.tsuzuki.catalog.diagnostics.recordCatalogRenderReady
import tachiyomi.domain.tsuzuki.catalog.diagnostics.toCatalogDiagnosticOutcome
import tachiyomi.domain.tsuzuki.catalog.interactor.GetDiscoverFeed
import tachiyomi.domain.tsuzuki.catalog.interactor.SearchCatalog
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPresentationProjection
import tachiyomi.domain.tsuzuki.catalog.model.DiscoverFeed
import tachiyomi.domain.tsuzuki.catalog.model.collapseFastCatalogPresentationWithGroups
import tachiyomi.domain.tsuzuki.catalog.model.deduplicateCatalogItemsAcrossSectionsWithGroups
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
import tachiyomi.domain.tsuzuki.integration.IntegrationRegistry
import tachiyomi.domain.tsuzuki.library.interactor.AddCatalogItemToLibrary
import tachiyomi.domain.tsuzuki.model.LibraryStatus
import tachiyomi.domain.tsuzuki.repository.CanonicalLibraryRepository
import tachiyomi.domain.tsuzuki.repository.CanonicalTitleRepository

@Immutable
sealed interface LibraryActionState {
    data object Idle : LibraryActionState
    data object Saving : LibraryActionState
    data class Saved(val canonicalTitleId: String) : LibraryActionState
    data class Error(val error: Throwable) : LibraryActionState
}

@Immutable
sealed interface DiscoverState {
    data object Loading : DiscoverState
    data class Success(val feed: DiscoverFeed) : DiscoverState
    data class Degraded(val feed: DiscoverFeed) : DiscoverState
    data class Error(val error: Throwable) : DiscoverState
}

@Immutable
sealed interface SearchState {
    data object Idle : SearchState
    data object Loading : SearchState
    data class Success(val items: List<CatalogItem>) : SearchState
    data object Empty : SearchState
    data class Error(val error: Throwable) : SearchState
}

@Immutable
sealed interface CatalogScreenState {
    val searchQuery: String
    val selectedItem: CatalogItem?
    val discoverState: DiscoverState
    val searchState: SearchState
    val libraryActionState: LibraryActionState

    val isSearching: Boolean get() = searchQuery.isNotBlank()

    @Immutable
    data class Loading(
        override val searchQuery: String = "",
        override val selectedItem: CatalogItem? = null,
        override val discoverState: DiscoverState = DiscoverState.Loading,
        override val searchState: SearchState = SearchState.Idle,
        override val libraryActionState: LibraryActionState = LibraryActionState.Idle,
    ) : CatalogScreenState

    @Immutable
    data class Success(
        override val searchQuery: String = "",
        override val selectedItem: CatalogItem? = null,
        override val discoverState: DiscoverState = DiscoverState.Loading,
        override val searchState: SearchState = SearchState.Idle,
        override val libraryActionState: LibraryActionState = LibraryActionState.Idle,
        val discoverFeed: DiscoverFeed? = null,
        val searchResults: List<CatalogItem> = emptyList(),
    ) : CatalogScreenState

    @Immutable
    data class Empty(
        override val searchQuery: String = "",
        override val selectedItem: CatalogItem? = null,
        override val discoverState: DiscoverState = DiscoverState.Loading,
        override val searchState: SearchState = SearchState.Idle,
        override val libraryActionState: LibraryActionState = LibraryActionState.Idle,
        val message: String? = null,
    ) : CatalogScreenState

    @Immutable
    data class Degraded(
        override val searchQuery: String = "",
        override val selectedItem: CatalogItem? = null,
        override val discoverState: DiscoverState = DiscoverState.Loading,
        override val searchState: SearchState = SearchState.Idle,
        override val libraryActionState: LibraryActionState = LibraryActionState.Idle,
        val discoverFeed: DiscoverFeed,
        val reason: String? = null,
    ) : CatalogScreenState

    @Immutable
    data class Error(
        override val searchQuery: String = "",
        override val selectedItem: CatalogItem? = null,
        override val discoverState: DiscoverState = DiscoverState.Loading,
        override val searchState: SearchState = SearchState.Idle,
        override val libraryActionState: LibraryActionState = LibraryActionState.Idle,
        val error: Throwable? = null,
        val message: String? = null,
    ) : CatalogScreenState
}

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class CatalogScreenModel(
    private val searchCatalog: SearchCatalog,
    private val getDiscoverFeed: GetDiscoverFeed,
    private val addCatalogItemToLibrary: AddCatalogItemToLibrary,
    private val canonicalTitleRepository: CanonicalTitleRepository,
    private val canonicalLibraryRepository: CanonicalLibraryRepository,
    private val integrationRegistry: IntegrationRegistry,
    private val diagnosticRecorder: StructuredDiagnosticRecorder,
    private val computationDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {

    private val searchQueryFlow = MutableStateFlow("")
    private val selectedItemFlow = MutableStateFlow<CatalogItem?>(null)
    private val discoverStateFlow = MutableStateFlow<DiscoverState>(DiscoverState.Loading)
    private val searchStateFlow = MutableStateFlow<SearchState>(SearchState.Idle)
    private val libraryActionStateFlow = MutableStateFlow<LibraryActionState>(LibraryActionState.Idle)

    private var discoverJob: Job? = null
    private var searchJob: Job? = null
    private var previewJob: Job? = null
    private var searchGeneration = 0L

    val state: StateFlow<CatalogScreenState> = combine(
        searchQueryFlow,
        selectedItemFlow,
        discoverStateFlow,
        searchStateFlow,
        libraryActionStateFlow,
    ) { query, selected, discover, search, libraryAction ->
        computeState(query, selected, discover, search, libraryAction)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = CatalogScreenState.Loading(),
    )

    init {
        loadDiscover()
    }

    fun loadDiscover(): Job {
        discoverJob?.cancel()
        return viewModelScope.launch {
            refreshDiscover()
        }
    }

    suspend fun refreshDiscover() {
        discoverStateFlow.value = DiscoverState.Loading
        val trace = DiagnosticTrace.start(
            recorder = diagnosticRecorder,
            workflow = DiagnosticWorkflow.CATALOG_DISCOVER,
            subsystem = DiagnosticSubsystem.CATALOG,
        )
        val discoveryProviderIds = integrationRegistry.discoveryProviders().map { it.integrationId.value }
        trace.recordCatalogProviderSet(
            providerIds = discoveryProviderIds,
            stage = DiagnosticStage.SEARCH,
            selectedProviderIds = discoveryProviderIds.firstOrNull()?.let { setOf(it) }.orEmpty(),
        )
        var completionOutcome = DiagnosticOutcome.SUCCEEDED
        try {
            val startedAtNanos = System.nanoTime()
            val baseFeed = getDiscoverFeed.awaitBase()
            val trendingError = baseFeed.trending.exceptionOrNull()
            val popularError = baseFeed.popular.exceptionOrNull()
            val trendingItems = baseFeed.trending.getOrNull()?.items.orEmpty()
            val popularItems = baseFeed.popular.getOrNull()?.items.orEmpty()
            val baseCount = trendingItems.size + popularItems.size
            discoveryProviderIds.firstOrNull()?.let { providerId ->
                val durationMillis = (System.nanoTime() - startedAtNanos).div(1_000_000L).coerceAtLeast(0L)
                trace.recordCatalogProviderResult(
                    providerId = providerId,
                    stage = DiagnosticStage.SEARCH,
                    outcome = when {
                        trendingError != null -> trendingError.toCatalogDiagnosticOutcome()
                        trendingItems.isEmpty() -> DiagnosticOutcome.EMPTY
                        else -> DiagnosticOutcome.SUCCEEDED
                    },
                    candidateCount = trendingItems.size,
                    durationMillis = durationMillis,
                    queryIndex = 0,
                )
                trace.recordCatalogProviderResult(
                    providerId = providerId,
                    stage = DiagnosticStage.SEARCH,
                    outcome = when {
                        popularError != null -> popularError.toCatalogDiagnosticOutcome()
                        popularItems.isEmpty() -> DiagnosticOutcome.EMPTY
                        else -> DiagnosticOutcome.SUCCEEDED
                    },
                    candidateCount = popularItems.size,
                    durationMillis = durationMillis,
                    queryIndex = 1,
                )
            }
            if (baseFeed.isDegraded) completionOutcome = DiagnosticOutcome.PARTIAL
            publishDiscover(baseFeed, trace)
            if (!baseFeed.isCompleteFailure) {
                try {
                    publishDiscover(getDiscoverFeed.enrich(baseFeed), trace)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // Catalog content is already visible; enrichment is best-effort.
                    completionOutcome = DiagnosticOutcome.PARTIAL
                }
            } else {
                completionOutcome = DiagnosticOutcome.FAILED
            }
            trace.child().event(
                subsystem = DiagnosticSubsystem.CATALOG,
                name = DiagnosticEventName.WORKFLOW_COMPLETED,
                stage = DiagnosticStage.COMPLETE,
                outcome = completionOutcome,
                attributes = mapOf(
                    DiagnosticAttribute.ITEM_COUNT to DiagnosticAttributeValue.Number(baseCount.toLong()),
                ),
            )
        } catch (e: CancellationException) {
            trace.child().event(
                subsystem = DiagnosticSubsystem.CATALOG,
                name = DiagnosticEventName.WORKFLOW_COMPLETED,
                stage = DiagnosticStage.COMPLETE,
                outcome = e.toCatalogDiagnosticOutcome(),
            )
            throw e
        } catch (e: Throwable) {
            trace.child().event(
                subsystem = DiagnosticSubsystem.CATALOG,
                name = DiagnosticEventName.WORKFLOW_COMPLETED,
                stage = DiagnosticStage.COMPLETE,
                outcome = e.toCatalogDiagnosticOutcome(),
            )
            discoverStateFlow.value = DiscoverState.Error(e)
        }
    }

    fun updateSearchQuery(query: String) {
        searchQueryFlow.value = query
        searchJob?.cancel()
        val generation = ++searchGeneration

        if (query.isBlank()) {
            searchStateFlow.value = SearchState.Idle
            return
        }

        searchStateFlow.value = SearchState.Loading
        searchJob = viewModelScope.launch {
            delay(SEARCH_DEBOUNCE_MILLIS)
            executeSearch(query, generation)
        }
    }

    fun search(query: String = searchQueryFlow.value): Job {
        searchJob?.cancel()
        val generation = ++searchGeneration
        val job = viewModelScope.launch {
            executeSearch(query, generation)
        }
        searchJob = job
        return job
    }

    suspend fun executeSearch(query: String) {
        val generation = ++searchGeneration
        executeSearch(query, generation)
    }

    private suspend fun executeSearch(
        query: String,
        generation: Long,
    ) {
        if (!isCurrentSearch(query, generation, allowUnpublishedQuery = true)) return
        searchQueryFlow.value = query
        if (query.isBlank()) {
            if (generation == searchGeneration) searchStateFlow.value = SearchState.Idle
            return
        }
        searchStateFlow.value = SearchState.Loading
        val trace = DiagnosticTrace.start(
            recorder = diagnosticRecorder,
            workflow = DiagnosticWorkflow.CATALOG_SEARCH,
            subsystem = DiagnosticSubsystem.CATALOG,
        )
        val searchProviderIds = integrationRegistry.searchProviders().map { it.integrationId.value }
        val selectedSearchProviderIds = searchProviderIds.firstOrNull()?.let { setOf(it) }.orEmpty()
        trace.recordCatalogProviderSet(
            providerIds = searchProviderIds,
            stage = DiagnosticStage.SEARCH,
            selectedProviderIds = selectedSearchProviderIds,
        )
        trace.recordCatalogProviderSet(
            providerIds = integrationRegistry.ratingsProviders().map { it.integrationId.value },
            stage = DiagnosticStage.LOOKUP,
        )
        try {
            val startedAtNanos = System.nanoTime()
            val result = try {
                searchCatalog.awaitBase(query = query)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                searchProviderIds.firstOrNull()?.let { providerId ->
                    trace.recordCatalogProviderResult(
                        providerId = providerId,
                        stage = DiagnosticStage.SEARCH,
                        outcome = e.toCatalogDiagnosticOutcome(),
                        candidateCount = 0,
                        durationMillis = (System.nanoTime() - startedAtNanos).div(1_000_000L).coerceAtLeast(0L),
                    )
                }
                throw e
            }
            val baseError = result.exceptionOrNull()
            val basePage = result.getOrNull()
            searchProviderIds.firstOrNull()?.let { providerId ->
                trace.recordCatalogProviderResult(
                    providerId = providerId,
                    stage = DiagnosticStage.SEARCH,
                    outcome = when {
                        baseError != null -> baseError.toCatalogDiagnosticOutcome()
                        basePage?.items.isNullOrEmpty() -> DiagnosticOutcome.EMPTY
                        else -> DiagnosticOutcome.SUCCEEDED
                    },
                    candidateCount = basePage?.items?.size ?: 0,
                    durationMillis = (System.nanoTime() - startedAtNanos).div(1_000_000L).coerceAtLeast(0L),
                )
            }
            result.fold(
                onSuccess = { page ->
                    if (!isCurrentSearch(query, generation)) return@fold
                    if (page.items.isEmpty()) {
                        trace.child().event(
                            subsystem = DiagnosticSubsystem.CATALOG,
                            name = DiagnosticEventName.WORKFLOW_COMPLETED,
                            stage = DiagnosticStage.COMPLETE,
                            outcome = DiagnosticOutcome.EMPTY,
                            attributes = mapOf(
                                DiagnosticAttribute.ITEM_COUNT to DiagnosticAttributeValue.Number(0),
                            ),
                        )
                        searchStateFlow.value = SearchState.Empty
                    } else {
                        val rawItems = page.items.toMutableList()
                        val initialProjection = withContext(computationDispatcher) {
                            searchCatalog.projectEnriched(rawItems.toList())
                        }
                        trace.recordCatalogProjection(
                            recorder = diagnosticRecorder,
                            inputItems = rawItems.toList(),
                            projection = initialProjection,
                            stage = DiagnosticStage.SEARCH,
                        )
                        if (!isCurrentSearch(query, generation)) return@fold
                        trace.recordCatalogRenderReady(diagnosticRecorder, initialProjection.items)
                        searchStateFlow.value = SearchState.Success(initialProjection.items)
                        try {
                            val enriched = coroutineScope {
                                val projectionSignals = Channel<Unit>(Channel.CONFLATED)
                                val projectionPublisher = launch {
                                    var publishedFirstProjection = false
                                    for (signal in projectionSignals) {
                                        if (publishedFirstProjection) {
                                            delay(CATALOG_PROJECTION_WINDOW_MS)
                                        } else {
                                            publishedFirstProjection = true
                                        }
                                        if (isCurrentSearch(query, generation)) {
                                            val snapshot = rawItems.toList()
                                            val projection = withContext(computationDispatcher) {
                                                searchCatalog.projectEnriched(snapshot)
                                            }
                                            trace.recordCatalogProjection(
                                                recorder = diagnosticRecorder,
                                                inputItems = snapshot,
                                                projection = projection,
                                                stage = DiagnosticStage.RECONCILE,
                                            )
                                            if (isCurrentSearch(query, generation)) {
                                                trace.recordCatalogRenderReady(diagnosticRecorder, projection.items)
                                                searchStateFlow.value = SearchState.Success(projection.items)
                                            }
                                        }
                                    }
                                }
                                try {
                                    searchCatalog.enrichProgressively(page) { index, item ->
                                        if (!isCurrentSearch(query, generation)) return@enrichProgressively
                                        if (index in rawItems.indices) {
                                            if (rawItems[index] != item) {
                                                rawItems[index] = item
                                                projectionSignals.trySend(Unit)
                                            }
                                        }
                                    }
                                } finally {
                                    projectionSignals.close()
                                    projectionPublisher.cancelAndJoin()
                                }
                            }
                            if (isCurrentSearch(query, generation)) {
                                val finalProjection = withContext(computationDispatcher) {
                                    searchCatalog.projectEnriched(enriched.items)
                                }
                                trace.recordCatalogProjection(
                                    recorder = diagnosticRecorder,
                                    inputItems = enriched.items,
                                    projection = finalProjection,
                                    stage = DiagnosticStage.RECONCILE,
                                )
                                if (isCurrentSearch(query, generation)) {
                                    trace.recordCatalogRenderReady(diagnosticRecorder, finalProjection.items)
                                    searchStateFlow.value = SearchState.Success(finalProjection.items)
                                }
                            }
                            trace.child().event(
                                subsystem = DiagnosticSubsystem.CATALOG,
                                name = DiagnosticEventName.WORKFLOW_COMPLETED,
                                stage = DiagnosticStage.COMPLETE,
                                outcome = DiagnosticOutcome.SUCCEEDED,
                                attributes = mapOf(
                                    DiagnosticAttribute.ITEM_COUNT to
                                        DiagnosticAttributeValue.Number(enriched.items.size.toLong()),
                                ),
                            )
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Throwable) {
                            // Keep the fast catalog result if optional enrichment fails.
                            trace.child().event(
                                subsystem = DiagnosticSubsystem.CATALOG,
                                name = DiagnosticEventName.WORKFLOW_COMPLETED,
                                stage = DiagnosticStage.COMPLETE,
                                outcome = DiagnosticOutcome.PARTIAL,
                                attributes = mapOf(
                                    DiagnosticAttribute.ITEM_COUNT to
                                        DiagnosticAttributeValue.Number(rawItems.size.toLong()),
                                ),
                            )
                        }
                    }
                },
                onFailure = { error ->
                    trace.child().event(
                        subsystem = DiagnosticSubsystem.CATALOG,
                        name = DiagnosticEventName.WORKFLOW_COMPLETED,
                        stage = DiagnosticStage.COMPLETE,
                        outcome = error.toCatalogDiagnosticOutcome(),
                    )
                    if (isCurrentSearch(query, generation)) {
                        searchStateFlow.value = SearchState.Error(error)
                    }
                },
            )
        } catch (e: CancellationException) {
            trace.child().event(
                subsystem = DiagnosticSubsystem.CATALOG,
                name = DiagnosticEventName.WORKFLOW_COMPLETED,
                stage = DiagnosticStage.COMPLETE,
                outcome = e.toCatalogDiagnosticOutcome(),
            )
            throw e
        } catch (e: Throwable) {
            trace.child().event(
                subsystem = DiagnosticSubsystem.CATALOG,
                name = DiagnosticEventName.WORKFLOW_COMPLETED,
                stage = DiagnosticStage.COMPLETE,
                outcome = e.toCatalogDiagnosticOutcome(),
            )
            if (isCurrentSearch(query, generation)) {
                searchStateFlow.value = SearchState.Error(e)
            }
        }
    }

    private fun isCurrentSearch(
        query: String,
        generation: Long,
        allowUnpublishedQuery: Boolean = false,
    ): Boolean = generation == searchGeneration &&
        (allowUnpublishedQuery || searchQueryFlow.value == query)

    fun clearSearch() {
        searchJob?.cancel()
        searchGeneration++
        searchQueryFlow.value = ""
        searchStateFlow.value = SearchState.Idle
    }

    fun openPreview(item: CatalogItem) {
        previewJob?.cancel()
        selectedItemFlow.value = item
        libraryActionStateFlow.value = LibraryActionState.Idle
        previewJob = viewModelScope.launch {
            try {
                val canonicalTitle = item.localMembershipIdentities().mapNotNull { (provider, externalId) ->
                    canonicalTitleRepository.getByExternalIdentity(provider, externalId)
                }.distinctBy { it.id }.singleOrNull()
                val libraryEntry = canonicalTitle?.let { canonicalLibraryRepository.get(it.id) }
                if (selectedItemFlow.value == item && canonicalTitle != null && libraryEntry != null) {
                    libraryActionStateFlow.value = LibraryActionState.Saved(canonicalTitle.id)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Membership lookup is best-effort; explicit add remains idempotent.
            }
        }
    }

    fun dismissPreview() {
        previewJob?.cancel()
        selectedItemFlow.value = null
        libraryActionStateFlow.value = LibraryActionState.Idle
    }

    fun addToLibrary(
        item: CatalogItem,
        status: LibraryStatus = LibraryStatus.PLANNING,
    ): Job {
        libraryActionStateFlow.value = LibraryActionState.Saving
        return viewModelScope.launch {
            try {
                val result = addCatalogItemToLibrary.execute(item, status)
                libraryActionStateFlow.value = LibraryActionState.Saved(result.title.id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                libraryActionStateFlow.value = LibraryActionState.Error(e)
            }
        }
    }

    private suspend fun publishDiscover(feed: DiscoverFeed, trace: DiagnosticTrace) {
        val presentedFeed = if (feed.isCompleteFailure) {
            feed
        } else {
            withContext(computationDispatcher) { collapseDiscoverFeedForPresentation(feed, trace) }
        }
        if (presentedFeed.isCompleteFailure) {
            val error = presentedFeed.trending.exceptionOrNull()
                ?: presentedFeed.popular.exceptionOrNull()
                ?: IllegalStateException("Complete feed failure")
            discoverStateFlow.value = DiscoverState.Error(error)
        } else if (presentedFeed.isDegraded) {
            discoverStateFlow.value = DiscoverState.Degraded(presentedFeed)
        } else {
            discoverStateFlow.value = DiscoverState.Success(presentedFeed)
        }
    }

    /**
     * Deduplicate across visible shelves without changing provider IDs or canonical identity.
     * Verified crosswalks are applied first; close title variants are a presentation-only collapse.
     */
    private fun collapseDiscoverFeedForPresentation(
        feed: DiscoverFeed,
        trace: DiagnosticTrace,
    ): DiscoverFeed {
        val sourceSections = listOf(
            feed.trending.getOrNull()?.items.orEmpty(),
            feed.popular.getOrNull()?.items.orEmpty(),
        )
        val sourceItems = sourceSections.flatten()
        val sectionProjection = deduplicateCatalogItemsAcrossSectionsWithGroups(sourceSections)
        val sections = sectionProjection.sections.map(getDiscoverFeed::refreshProjectedRatings)
        val preProjectionItems = sections.flatten()
        val refreshedGroups = sectionProjection.groups.map { group ->
            val representative = preProjectionItems.firstOrNull {
                it.provider == group.representative.provider && it.providerId == group.representative.providerId
            } ?: group.representative
            group.copy(representative = representative)
        }
        trace.recordCatalogProjection(
            recorder = diagnosticRecorder,
            inputItems = sourceItems,
            projection = CatalogPresentationProjection(preProjectionItems, refreshedGroups),
            stage = DiagnosticStage.MATCH,
        )
        val projection = collapseFastCatalogPresentationWithGroups(preProjectionItems)
        trace.recordCatalogProjection(
            recorder = diagnosticRecorder,
            inputItems = preProjectionItems,
            projection = projection,
            stage = DiagnosticStage.RECONCILE,
        )
        val visibleIdentities = projection.items.mapTo(mutableSetOf()) { it.provider to it.providerId }
        val presented = feed.copy(
            trending = feed.trending.map { page ->
                page.copy(items = sections[0].filter { (it.provider to it.providerId) in visibleIdentities })
            },
            popular = feed.popular.map { page ->
                page.copy(items = sections[1].filter { (it.provider to it.providerId) in visibleIdentities })
            },
        )
        val renderReadyItems = presented.trending.getOrNull()?.items.orEmpty() +
            presented.popular.getOrNull()?.items.orEmpty()
        trace.recordCatalogRenderReady(diagnosticRecorder, renderReadyItems)
        return presented
    }

    private companion object {
        const val SEARCH_DEBOUNCE_MILLIS = 400L
        const val CATALOG_PROJECTION_WINDOW_MS = 80L
    }

    private fun computeState(
        query: String,
        selected: CatalogItem?,
        discover: DiscoverState,
        search: SearchState,
        libraryAction: LibraryActionState,
    ): CatalogScreenState {
        return if (query.isNotBlank()) {
            when (search) {
                is SearchState.Idle, is SearchState.Loading -> CatalogScreenState.Loading(
                    searchQuery = query,
                    selectedItem = selected,
                    discoverState = discover,
                    searchState = search,
                    libraryActionState = libraryAction,
                )
                is SearchState.Success -> CatalogScreenState.Success(
                    searchQuery = query,
                    selectedItem = selected,
                    discoverState = discover,
                    searchState = search,
                    libraryActionState = libraryAction,
                    searchResults = search.items,
                )
                is SearchState.Empty -> CatalogScreenState.Empty(
                    searchQuery = query,
                    selectedItem = selected,
                    discoverState = discover,
                    searchState = search,
                    libraryActionState = libraryAction,
                    message = "No results found for \"$query\"",
                )
                is SearchState.Error -> CatalogScreenState.Error(
                    searchQuery = query,
                    selectedItem = selected,
                    discoverState = discover,
                    searchState = search,
                    libraryActionState = libraryAction,
                    error = search.error,
                    message = search.error.message ?: "Failed to search catalog",
                )
            }
        } else {
            when (discover) {
                is DiscoverState.Loading -> CatalogScreenState.Loading(
                    searchQuery = query,
                    selectedItem = selected,
                    discoverState = discover,
                    searchState = search,
                    libraryActionState = libraryAction,
                )
                is DiscoverState.Success -> CatalogScreenState.Success(
                    searchQuery = query,
                    selectedItem = selected,
                    discoverState = discover,
                    searchState = search,
                    libraryActionState = libraryAction,
                    discoverFeed = discover.feed,
                )
                is DiscoverState.Degraded -> CatalogScreenState.Degraded(
                    searchQuery = query,
                    selectedItem = selected,
                    discoverState = discover,
                    searchState = search,
                    libraryActionState = libraryAction,
                    discoverFeed = discover.feed,
                    reason = "Some catalog sections could not be loaded",
                )
                is DiscoverState.Error -> CatalogScreenState.Error(
                    searchQuery = query,
                    selectedItem = selected,
                    discoverState = discover,
                    searchState = search,
                    libraryActionState = libraryAction,
                    error = discover.error,
                    message = discover.error.message ?: "Failed to load discover feed",
                )
            }
        }
    }
}

private fun CatalogItem.localMembershipIdentities(): List<Pair<String, String>> {
    if (!provider.equals("anilist", ignoreCase = true)) {
        return listOf(provider to providerId)
    }
    val safeIds = safeExternalIdsOrNull() ?: return emptyList()
    return identityEvidence.asSequence()
        .filter { evidence ->
            evidence.sourceProvider.equals("anilist", ignoreCase = true) &&
                evidence.sourceWorkId == providerId &&
                !evidence.targetProvider.equals("anilist", ignoreCase = true)
        }
        .map { evidence -> evidence.targetProvider to evidence.targetWorkId }
        .filter { (provider, externalId) -> safeIds[provider] == externalId }
        .distinct()
        .sortedBy { it.first }
        .toList()
}
