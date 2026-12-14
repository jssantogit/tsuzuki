package eu.kanade.tachiyomi.ui.tsuzuki.catalog

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.catalog.cache.RatingEnrichmentCache
import tachiyomi.domain.tsuzuki.catalog.interactor.GetDiscoverFeed
import tachiyomi.domain.tsuzuki.catalog.interactor.SearchCatalog
import tachiyomi.domain.tsuzuki.catalog.interactor.SearchIntegrations
import tachiyomi.domain.tsuzuki.catalog.model.CatalogError
import tachiyomi.domain.tsuzuki.catalog.model.CatalogIdentityEvidence
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPage
import tachiyomi.domain.tsuzuki.catalog.model.CatalogQuery
import tachiyomi.domain.tsuzuki.catalog.model.CatalogScore
import tachiyomi.domain.tsuzuki.diagnostics.NoOpStructuredDiagnosticRecorder
import tachiyomi.domain.tsuzuki.integration.ChapterEvidenceProvider
import tachiyomi.domain.tsuzuki.integration.DiscoveryProvider
import tachiyomi.domain.tsuzuki.integration.IntegrationId
import tachiyomi.domain.tsuzuki.integration.IntegrationRegistry
import tachiyomi.domain.tsuzuki.integration.MetadataProvider
import tachiyomi.domain.tsuzuki.integration.RatingsProvider
import tachiyomi.domain.tsuzuki.integration.SearchProvider
import tachiyomi.domain.tsuzuki.integration.TrackingProvider
import tachiyomi.domain.tsuzuki.integration.model.CatalogRatingMatch
import tachiyomi.domain.tsuzuki.integration.model.ExternalRating
import tachiyomi.domain.tsuzuki.integration.model.IntegrationCapability
import tachiyomi.domain.tsuzuki.interactor.MaterializeCanonicalTitle
import tachiyomi.domain.tsuzuki.interactor.MaterializeCanonicalTitleFromCatalog
import tachiyomi.domain.tsuzuki.library.interactor.AddCatalogItemToLibrary
import tachiyomi.domain.tsuzuki.library.model.CanonicalLibraryItem
import tachiyomi.domain.tsuzuki.model.CanonicalIdentityState
import tachiyomi.domain.tsuzuki.model.CanonicalLibraryEntry
import tachiyomi.domain.tsuzuki.model.CanonicalTitle
import tachiyomi.domain.tsuzuki.model.ExternalIdentity
import tachiyomi.domain.tsuzuki.model.LibraryStatus
import tachiyomi.domain.tsuzuki.repository.CanonicalLibraryRepository
import tachiyomi.domain.tsuzuki.repository.CanonicalTitleRepository
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
class CatalogScreenModelTest {

    private val testDispatcher = StandardTestDispatcher()

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createScreenModel(
        provider: CatalogCapabilityProvider,
        ratingProviders: List<RatingsProvider> = emptyList(),
        tsuzukiRatingsEnabled: Boolean = false,
        titleRepository: FakeCanonicalTitleRepository = FakeCanonicalTitleRepository(),
        libraryRepository: CanonicalLibraryRepository = FakeCanonicalLibraryRepository(),
        addCatalogItemToLibrary: AddCatalogItemToLibrary = createFakeAddCatalogItemToLibrary(
            titleRepository = titleRepository,
            libraryRepository = libraryRepository,
        ),
        computationDispatcher: CoroutineDispatcher = testDispatcher,
    ): CatalogScreenModel {
        val integrationRegistry = registry(provider, ratingProviders, tsuzukiRatingsEnabled)
        val searchIntegrations = SearchIntegrations(
            registry = integrationRegistry,
            diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
            ratingEnrichmentCache = RatingEnrichmentCache(CoroutineScope(testDispatcher)),
        )
        return CatalogScreenModel(
            searchCatalog = SearchCatalog(integrationRegistry, searchIntegrations),
            getDiscoverFeed = GetDiscoverFeed(integrationRegistry, searchIntegrations),
            addCatalogItemToLibrary = addCatalogItemToLibrary,
            canonicalTitleRepository = titleRepository,
            canonicalLibraryRepository = libraryRepository,
            integrationRegistry = integrationRegistry,
            diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
            computationDispatcher = computationDispatcher,
        )
    }

    private fun createFakeAddCatalogItemToLibrary(
        titleRepository: FakeCanonicalTitleRepository = FakeCanonicalTitleRepository(),
        libraryRepository: CanonicalLibraryRepository = FakeCanonicalLibraryRepository(),
    ): AddCatalogItemToLibrary {
        val materializeCanonicalTitle = MaterializeCanonicalTitle(repository = titleRepository)
        val materializeFromCatalog = MaterializeCanonicalTitleFromCatalog(
            materializeCanonicalTitle,
            mockk(relaxed = true),
        )
        return AddCatalogItemToLibrary(
            materializeCanonicalTitleFromCatalog = materializeFromCatalog,
            canonicalLibraryRepository = libraryRepository,
        )
    }

    @Test
    fun `initial loading transitions to successful Discover`() = runTest(testDispatcher) {
        val fakeProvider = FakeCatalogProvider(
            trendingResult = Result.success(CatalogPage(listOf(CatalogItem("fake", "1", "Trending Title")), false)),
            popularResult = Result.success(CatalogPage(listOf(CatalogItem("fake", "2", "Popular Title")), false)),
        )
        val screenModel = createScreenModel(fakeProvider)

        screenModel.state.value.shouldBeInstanceOf<CatalogScreenState.Loading>()
        screenModel.state.value.discoverState.shouldBeInstanceOf<DiscoverState.Loading>()

        advanceUntilIdle()

        val state = screenModel.state.value
        state.shouldBeInstanceOf<CatalogScreenState.Success>()
        val feed = state.discoverFeed
        feed shouldNotBe null
        feed?.trending?.getOrThrow()?.items?.first()?.title shouldBe "Trending Title"
        feed?.popular?.getOrThrow()?.items?.first()?.title shouldBe "Popular Title"
        state.discoverState.shouldBeInstanceOf<DiscoverState.Success>()
    }

    @Test
    fun `discover collapses close title variants across shelves before publishing`() = runTest(testDispatcher) {
        val trending = CatalogItem(
            provider = "mal",
            providerId = "one-piece",
            title = "One Piece",
            format = tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat.MANGA,
        )
        val duplicate = trending.copy(provider = "kitsu", providerId = "one-piece-alt", title = "One Pice")
        val episode = trending.copy(
            provider = "bangumi",
            providerId = "episode-a",
            title = "One Piece: Episode A",
            startDate = "2020-01-01",
        )
        val fakeProvider = FakeCatalogProvider(
            trendingResult = Result.success(CatalogPage(listOf(trending), false)),
            popularResult = Result.success(CatalogPage(listOf(duplicate, episode), false)),
        )
        val screenModel = createScreenModel(fakeProvider)
        advanceUntilIdle()

        val state = screenModel.state.value
        state.shouldBeInstanceOf<CatalogScreenState.Success>()
        val feed = requireNotNull(state.discoverFeed)
        feed.trending.getOrThrow().items.map { it.providerId } shouldBe listOf("one-piece")
        feed.popular.getOrThrow().items.map { it.providerId } shouldBe listOf("episode-a")
    }

    @Test
    fun `discover recomputes aggregate after verified cross shelf merge`() = runTest(testDispatcher) {
        val mal = CatalogItem(
            provider = "mal",
            providerId = "m1",
            title = "One Piece",
            score = CatalogScore(provider = "mal", value = 8.4, maxValue = 10.0),
            externalIds = mapOf("kitsu" to "k1"),
        )
        val kitsu = CatalogItem(
            provider = "kitsu",
            providerId = "k1",
            title = "One Piece",
            score = CatalogScore(provider = "kitsu", value = 80.0, maxValue = 100.0),
            externalIds = mapOf("mal" to "m1"),
        )
        val fakeProvider = FakeCatalogProvider(
            trendingResult = Result.success(CatalogPage(listOf(mal), false)),
            popularResult = Result.success(CatalogPage(listOf(kitsu), false)),
        )
        val screenModel = createScreenModel(
            provider = fakeProvider,
            ratingProviders = listOf(EmptyRatingsProvider("mal"), EmptyRatingsProvider("kitsu")),
            tsuzukiRatingsEnabled = true,
        )
        advanceUntilIdle()

        val state = screenModel.state.value
        state.shouldBeInstanceOf<CatalogScreenState.Success>()
        val feed = requireNotNull(state.discoverFeed)
        val merged = feed.trending.getOrThrow().items.single()
        merged.scores.map(CatalogScore::provider) shouldBe listOf("mal", "kitsu")
        merged.tsuzukiRating?.sourceCount shouldBe 2
        merged.tsuzukiRating?.value shouldBe 8.2
        feed.popular.getOrThrow().items shouldBe emptyList()
    }

    @Test
    fun `successful Search transitions to Success with results`() = runTest(testDispatcher) {
        val fakeProvider = FakeCatalogProvider(
            searchResult = Result.success(CatalogPage(listOf(CatalogItem("fake", "10", "Chainsaw Man")), false)),
        )
        val screenModel = createScreenModel(fakeProvider)
        advanceUntilIdle()

        screenModel.search("Chainsaw")
        advanceUntilIdle()

        val state = screenModel.state.value
        state.shouldBeInstanceOf<CatalogScreenState.Success>()
        state.searchState.shouldBeInstanceOf<SearchState.Success>()
        state.searchResults.size shouldBe 1
        state.searchResults.first().title shouldBe "Chainsaw Man"
    }

    @Test
    fun `search collapses compatible works before rating enrichment and keeps distinct titles`() = runTest(
        testDispatcher,
    ) {
        val enrichmentGate = CompletableDeferred<Unit>()
        val onePiece = CatalogItem(
            provider = "kitsu",
            providerId = "38",
            title = "One Piece",
            format = tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat.MANGA,
            startDate = "1997-07-22",
            authors = listOf("Eiichiro Oda"),
            externalIds = mapOf("mal" to "21"),
        )
        val duplicate = onePiece.copy(
            provider = "mal",
            providerId = "21",
            title = "ONE PIECE",
            externalIds = emptyMap(),
        )
        val episode = onePiece.copy(
            provider = "bangumi",
            providerId = "episode-a",
            title = "One Piece: Episode A",
            startDate = "2020-01-01",
        )
        val fakeProvider = FakeCatalogProvider(
            searchResult = Result.success(CatalogPage(listOf(onePiece, duplicate, episode), false)),
        )
        val blockingRatings = object : RatingsProvider {
            override val integrationId = IntegrationId("mal")
            override suspend fun ratings(externalId: String): Result<List<ExternalRating>> = Result.success(emptyList())
            override suspend fun ratingFor(item: CatalogItem): Result<CatalogRatingMatch?> {
                enrichmentGate.await()
                return Result.success(null)
            }
        }
        val screenModel = createScreenModel(fakeProvider, ratingProviders = listOf(blockingRatings))
        advanceUntilIdle()

        val searchJob = screenModel.search("One Piece")
        runCurrent()
        val immediate = screenModel.state.value
        immediate.shouldBeInstanceOf<CatalogScreenState.Success>()
        immediate.searchResults.map { it.providerId } shouldBe listOf("38", "episode-a")
        searchJob.isCompleted shouldBe false

        enrichmentGate.complete(Unit)
        advanceUntilIdle()
        val complete = screenModel.state.value
        complete.shouldBeInstanceOf<CatalogScreenState.Success>()
        complete.searchResults.map { it.providerId } shouldBe listOf("38", "episode-a")
    }

    @Test
    fun `typing a query triggers debounced search without submit`() = runTest(testDispatcher) {
        val fakeProvider = FakeCatalogProvider(
            searchResult = Result.success(
                CatalogPage(listOf(CatalogItem("fake", "10", "Chainsaw Man")), false),
            ),
        )
        val screenModel = createScreenModel(fakeProvider)
        advanceUntilIdle()

        screenModel.updateSearchQuery("Chainsaw")
        advanceUntilIdle()

        val state = screenModel.state.value
        state.shouldBeInstanceOf<CatalogScreenState.Success>()
        state.searchResults.map { it.title } shouldBe listOf("Chainsaw Man")
        fakeProvider.searchQueries shouldBe listOf("Chainsaw")
    }

    @Test
    fun `typing a newer query cancels the pending debounced search`() = runTest(testDispatcher) {
        val fakeProvider = FakeCatalogProvider(
            searchResult = Result.success(
                CatalogPage(listOf(CatalogItem("fake", "20", "One Piece")), false),
            ),
        )
        val screenModel = createScreenModel(fakeProvider)
        advanceUntilIdle()

        screenModel.updateSearchQuery("Dragon")
        screenModel.updateSearchQuery("One Piece")
        advanceUntilIdle()

        fakeProvider.searchQueries shouldBe listOf("One Piece")
        val state = screenModel.state.value
        state.shouldBeInstanceOf<CatalogScreenState.Success>()
        state.searchResults.map { it.title } shouldBe listOf("One Piece")
    }

    @Test
    fun `search publishes base results before rating enrichment completes`() = runTest(testDispatcher) {
        val enrichmentGate = CompletableDeferred<Unit>()
        val fakeProvider = FakeCatalogProvider(
            searchResult = Result.success(
                CatalogPage(listOf(CatalogItem("fake", "10", "Chainsaw Man")), false),
            ),
        )
        val blockingRatingsProvider = object : RatingsProvider {
            override val integrationId = IntegrationId("mal")

            override suspend fun ratings(externalId: String) = Result.success(emptyList<ExternalRating>())

            override suspend fun ratingFor(item: CatalogItem): Result<CatalogRatingMatch?> {
                enrichmentGate.await()
                return Result.success(null)
            }
        }
        val screenModel = createScreenModel(
            provider = fakeProvider,
            ratingProviders = listOf(blockingRatingsProvider),
        )
        advanceUntilIdle()

        val searchJob = screenModel.search("Chainsaw")
        runCurrent()

        val visibleState = screenModel.state.value
        visibleState.shouldBeInstanceOf<CatalogScreenState.Success>()
        visibleState.searchResults.map { it.title } shouldBe listOf("Chainsaw Man")
        searchJob.isCompleted shouldBe false

        enrichmentGate.complete(Unit)
        advanceUntilIdle()
        searchJob.isCompleted shouldBe true
    }

    @Test
    fun `late results from an older search never replace the newer query`() = runTest(testDispatcher) {
        val oldGate = CompletableDeferred<Unit>()
        val provider = object : CatalogCapabilityProvider {
            override val integrationId = IntegrationId("fake")

            override suspend fun search(query: CatalogQuery): Result<CatalogPage> {
                return when (query.query) {
                    "Alpha" -> {
                        withContext(NonCancellable) { oldGate.await() }
                        Result.success(CatalogPage(listOf(CatalogItem("fake", "a", "Alpha")), false))
                    }
                    "Beta" -> Result.success(CatalogPage(listOf(CatalogItem("fake", "b", "Beta")), false))
                    else -> Result.success(CatalogPage(emptyList(), false))
                }
            }

            override suspend fun trending(offset: Int, limit: Int): Result<CatalogPage> =
                Result.success(CatalogPage(emptyList(), false))

            override suspend fun popular(offset: Int, limit: Int): Result<CatalogPage> =
                Result.success(CatalogPage(emptyList(), false))

            override suspend fun recentlyUpdated(offset: Int, limit: Int): Result<CatalogPage> =
                Result.success(CatalogPage(emptyList(), false))
        }
        val screenModel = createScreenModel(provider)
        advanceUntilIdle()

        val oldSearch = screenModel.search("Alpha")
        runCurrent()
        val newSearch = screenModel.search("Beta")
        runCurrent()

        val newest = screenModel.state.value
        newest.shouldBeInstanceOf<CatalogScreenState.Success>()
        newest.searchQuery shouldBe "Beta"
        newest.searchResults.map { it.title } shouldBe listOf("Beta")
        newSearch.isCompleted shouldBe true

        oldGate.complete(Unit)
        advanceUntilIdle()

        val finalState = screenModel.state.value
        finalState.shouldBeInstanceOf<CatalogScreenState.Success>()
        finalState.searchQuery shouldBe "Beta"
        finalState.searchResults.map { it.title } shouldBe listOf("Beta")
        oldSearch.isCompleted shouldBe true
    }

    @Test
    fun `clearing search while initial presentation is queued never restores stale results`() = runTest(
        testDispatcher,
    ) {
        var holdProjection = false
        val pending = ArrayDeque<Runnable>()
        val dispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                if (holdProjection) {
                    pending.addLast(block)
                } else {
                    testDispatcher.dispatch(context, block)
                }
            }
        }
        val provider = FakeCatalogProvider(
            searchResult = Result.success(
                CatalogPage(listOf(CatalogItem("fake", "a", "Alpha")), false),
            ),
        )
        val screenModel = createScreenModel(provider, computationDispatcher = dispatcher)
        advanceUntilIdle()

        holdProjection = true
        val oldSearch = launch { screenModel.executeSearch("Alpha") }
        runCurrent()
        pending.size shouldBe 1
        oldSearch.isCompleted shouldBe false

        screenModel.clearSearch()
        holdProjection = false
        pending.removeFirst().run()
        advanceUntilIdle()

        oldSearch.isCompleted shouldBe true
        val finalState = screenModel.state.value
        finalState.searchQuery shouldBe ""
        finalState.searchState.shouldBeInstanceOf<SearchState.Idle>()
        (finalState as? CatalogScreenState.Success)?.searchResults.orEmpty() shouldBe emptyList()
    }

    @Test
    fun `search publishes each enriched item without waiting for the whole page`() = runTest(testDispatcher) {
        val secondRatingGate = CompletableDeferred<Unit>()
        val fakeProvider = FakeCatalogProvider(
            searchResult = Result.success(
                CatalogPage(
                    listOf(
                        CatalogItem(
                            provider = "fake",
                            providerId = "1",
                            title = "Work One",
                            externalIds = mapOf("mal" to "m1"),
                        ),
                        CatalogItem(
                            provider = "fake",
                            providerId = "2",
                            title = "Work Two",
                            externalIds = mapOf("mal" to "m2"),
                        ),
                    ),
                    false,
                ),
            ),
        )
        val ratings = object : RatingsProvider {
            override val integrationId = IntegrationId("mal")

            override suspend fun ratings(externalId: String): Result<List<ExternalRating>> =
                Result.success(emptyList())

            override suspend fun ratingFor(item: CatalogItem): Result<CatalogRatingMatch?> {
                val externalId = item.externalIds["mal"] ?: return Result.success(null)
                if (externalId == "m2") secondRatingGate.await()
                return Result.success(
                    CatalogRatingMatch(
                        externalId = externalId,
                        rating = ExternalRating(
                            providerId = "mal",
                            label = "MAL",
                            value = if (externalId == "m1") 8.1 else 8.2,
                            scaleMax = 10.0,
                        ),
                    ),
                )
            }
        }
        val screenModel = createScreenModel(fakeProvider, ratingProviders = listOf(ratings))
        advanceUntilIdle()

        val searchJob = screenModel.search("Work")
        runCurrent()

        val partial = screenModel.state.value
        partial.shouldBeInstanceOf<CatalogScreenState.Success>()
        partial.searchResults[0].scores.map { it.provider } shouldBe listOf("mal")
        partial.searchResults[1].scores shouldBe emptyList()
        searchJob.isCompleted shouldBe false

        secondRatingGate.complete(Unit)
        advanceUntilIdle()

        val complete = screenModel.state.value
        complete.shouldBeInstanceOf<CatalogScreenState.Success>()
        complete.searchResults.map { item -> item.scores.single().value } shouldBe listOf(8.1, 8.2)
        searchJob.isCompleted shouldBe true
    }

    @Test
    fun `empty Search result transitions to Empty state`() = runTest(testDispatcher) {
        val fakeProvider = FakeCatalogProvider(
            searchResult = Result.success(CatalogPage(emptyList(), false)),
        )
        val screenModel = createScreenModel(fakeProvider)
        advanceUntilIdle()

        screenModel.search("NonexistentTitleXYZ")
        advanceUntilIdle()

        val state = screenModel.state.value
        state.shouldBeInstanceOf<CatalogScreenState.Empty>()
        state.searchState.shouldBeInstanceOf<SearchState.Empty>()
    }

    @Test
    fun `search provider error transitions to Error state`() = runTest(testDispatcher) {
        val fakeProvider = FakeCatalogProvider(
            searchResult = Result.failure(CatalogError.RateLimitExceeded(retryAfterSeconds = 60)),
        )
        val screenModel = createScreenModel(fakeProvider)
        advanceUntilIdle()

        screenModel.search("SpamQuery")
        advanceUntilIdle()

        val state = screenModel.state.value
        state.shouldBeInstanceOf<CatalogScreenState.Error>()
        val searchState = state.searchState
        searchState.shouldBeInstanceOf<SearchState.Error>()
        searchState.error.shouldBeInstanceOf<CatalogError.RateLimitExceeded>()
    }

    @Test
    fun `partial Discover degradation transitions to Degraded state`() = runTest(testDispatcher) {
        val fakeProvider = FakeCatalogProvider(
            trendingResult = Result.failure(CatalogError.NetworkError(RuntimeException("Trending offline"))),
            popularResult = Result.success(CatalogPage(listOf(CatalogItem("fake", "2", "Popular Survives")), false)),
        )
        val screenModel = createScreenModel(fakeProvider)
        advanceUntilIdle()

        val state = screenModel.state.value
        state.shouldBeInstanceOf<CatalogScreenState.Degraded>()
        state.discoverState.shouldBeInstanceOf<DiscoverState.Degraded>()
        state.discoverFeed.isDegraded shouldBe true
        state.discoverFeed.isCompleteFailure shouldBe false
        state.discoverFeed.trending.isFailure shouldBe true
        state.discoverFeed.popular.isSuccess shouldBe true
    }

    @Test
    fun `complete Discover failure transitions to Error state`() = runTest(testDispatcher) {
        val fakeProvider = FakeCatalogProvider(
            trendingResult = Result.failure(CatalogError.NetworkError(RuntimeException("Trending offline"))),
            popularResult = Result.failure(CatalogError.HttpError(503, "Service unavailable")),
        )
        val screenModel = createScreenModel(fakeProvider)
        advanceUntilIdle()

        val state = screenModel.state.value
        state.shouldBeInstanceOf<CatalogScreenState.Error>()
        state.discoverState.shouldBeInstanceOf<DiscoverState.Error>()
    }

    @Test
    fun `item selection and preview remains ephemeral with no writes or materialization`() = runTest(
        testDispatcher,
    ) {
        val fakeProvider = FakeCatalogProvider(
            popularResult = Result.success(CatalogPage(listOf(CatalogItem("fake", "99", "Monster")), false)),
        )
        val libraryRepository = FakeCanonicalLibraryRepository()
        val titleRepository = FakeCanonicalTitleRepository()
        val addInteractor = createFakeAddCatalogItemToLibrary(
            titleRepository = titleRepository,
            libraryRepository = libraryRepository,
        )
        val screenModel = createScreenModel(
            provider = fakeProvider,
            titleRepository = titleRepository,
            libraryRepository = libraryRepository,
            addCatalogItemToLibrary = addInteractor,
        )
        advanceUntilIdle()

        val previewItem = CatalogItem(
            provider = "fake",
            providerId = "99",
            title = "Monster",
            synopsis = "A psychological thriller",
        )

        screenModel.openPreview(previewItem)
        advanceUntilIdle()
        screenModel.state.value.selectedItem shouldBe previewItem
        screenModel.state.value.libraryActionState shouldBe LibraryActionState.Idle
        titleRepository.titles.isEmpty() shouldBe true
        libraryRepository.entries.isEmpty() shouldBe true

        screenModel.dismissPreview()
        advanceUntilIdle()
        screenModel.state.value.selectedItem shouldBe null
        titleRepository.titles.isEmpty() shouldBe true
        libraryRepository.entries.isEmpty() shouldBe true
    }

    @Test
    fun `explicit addToLibrary materializes canonical title and writes membership`() = runTest(testDispatcher) {
        val fakeProvider = FakeCatalogProvider()
        val titleRepository = FakeCanonicalTitleRepository()
        val libraryRepository = FakeCanonicalLibraryRepository()
        val addInteractor = createFakeAddCatalogItemToLibrary(
            titleRepository = titleRepository,
            libraryRepository = libraryRepository,
        )
        val screenModel = createScreenModel(
            provider = fakeProvider,
            titleRepository = titleRepository,
            libraryRepository = libraryRepository,
            addCatalogItemToLibrary = addInteractor,
        )
        advanceUntilIdle()

        val item = CatalogItem("kitsu", "123", "Death Note")
        screenModel.openPreview(item)
        screenModel.state.value.libraryActionState shouldBe LibraryActionState.Idle

        screenModel.addToLibrary(item)
        advanceUntilIdle()

        val state = screenModel.state.value
        state.libraryActionState.shouldBeInstanceOf<LibraryActionState.Saved>()
        val savedId = (state.libraryActionState as LibraryActionState.Saved).canonicalTitleId
        libraryRepository.entries.containsKey(savedId) shouldBe true
        libraryRepository.entries[savedId]?.status shouldBe LibraryStatus.PLANNING
    }

    @Test
    fun `reopening preview reflects persisted library membership`() = runTest(testDispatcher) {
        val fakeProvider = FakeCatalogProvider()
        val titleRepository = FakeCanonicalTitleRepository()
        val libraryRepository = FakeCanonicalLibraryRepository()
        val addInteractor = createFakeAddCatalogItemToLibrary(
            titleRepository = titleRepository,
            libraryRepository = libraryRepository,
        )
        val screenModel = createScreenModel(
            provider = fakeProvider,
            titleRepository = titleRepository,
            libraryRepository = libraryRepository,
            addCatalogItemToLibrary = addInteractor,
        )
        advanceUntilIdle()

        val item = CatalogItem("kitsu", "123", "Death Note")
        screenModel.openPreview(item)
        advanceUntilIdle()
        screenModel.state.value.libraryActionState shouldBe LibraryActionState.Idle

        screenModel.addToLibrary(item)
        advanceUntilIdle()
        screenModel.state.value.libraryActionState.shouldBeInstanceOf<LibraryActionState.Saved>()

        screenModel.dismissPreview()
        screenModel.openPreview(item)
        advanceUntilIdle()

        screenModel.state.value.libraryActionState.shouldBeInstanceOf<LibraryActionState.Saved>()
    }

    @Test
    fun anilistPreviewFindsExistingMembershipThroughIndependentMalCrosswalk() = runTest(testDispatcher) {
        val fakeProvider = FakeCatalogProvider()
        val titleRepository = FakeCanonicalTitleRepository()
        val libraryRepository = FakeCanonicalLibraryRepository()
        val existingTitle = CanonicalTitle(
            id = "canonical-mal",
            displayTitle = "MAL title",
            identityState = CanonicalIdentityState.RESOLVED,
            createdAt = 1000L,
            updatedAt = 1000L,
        )
        titleRepository.insert(existingTitle)
        titleRepository.addExternalIdentity(
            ExternalIdentity(
                canonicalTitleId = existingTitle.id,
                provider = "mal",
                externalId = "123",
                verified = true,
                createdAt = 1000L,
            ),
        )
        val existingEntry = CanonicalLibraryEntry(
            canonicalTitleId = existingTitle.id,
            status = LibraryStatus.PLANNING,
            favorite = true,
            addedAt = 1000L,
            updatedAt = 1000L,
        )
        libraryRepository.upsert(existingEntry)
        val screenModel = createScreenModel(
            provider = fakeProvider,
            titleRepository = titleRepository,
            libraryRepository = libraryRepository,
        )
        advanceUntilIdle()

        val item = CatalogItem(
            provider = "anilist",
            providerId = "3",
            title = "AniList title",
            externalIds = mapOf("mal" to "123"),
            identityEvidence = listOf(CatalogIdentityEvidence("anilist", "3", "mal", "123")),
        )
        screenModel.openPreview(item)
        advanceUntilIdle()

        screenModel.state.value.libraryActionState.shouldBeInstanceOf<LibraryActionState.Saved>()
        val savedState = screenModel.state.value.libraryActionState as LibraryActionState.Saved
        savedState.canonicalTitleId shouldBe existingTitle.id
        titleRepository.identities.map { it.provider to it.externalId } shouldBe listOf("mal" to "123")
    }

    @Test
    fun `repeated addToLibrary reports already-added without duplicate membership`() = runTest(testDispatcher) {
        val fakeProvider = FakeCatalogProvider()
        val titleRepository = FakeCanonicalTitleRepository()
        val libraryRepository = FakeCanonicalLibraryRepository()
        val addInteractor = createFakeAddCatalogItemToLibrary(
            titleRepository = titleRepository,
            libraryRepository = libraryRepository,
        )
        val screenModel = createScreenModel(
            provider = fakeProvider,
            titleRepository = titleRepository,
            libraryRepository = libraryRepository,
            addCatalogItemToLibrary = addInteractor,
        )
        advanceUntilIdle()

        val item = CatalogItem("kitsu", "123", "Death Note")
        screenModel.openPreview(item)

        screenModel.addToLibrary(item)
        advanceUntilIdle()
        val firstState = screenModel.state.value
        firstState.libraryActionState.shouldBeInstanceOf<LibraryActionState.Saved>()
        val firstId = (firstState.libraryActionState as LibraryActionState.Saved).canonicalTitleId

        screenModel.addToLibrary(item)
        advanceUntilIdle()
        val secondState = screenModel.state.value
        secondState.libraryActionState.shouldBeInstanceOf<LibraryActionState.Saved>()
        val secondId = (secondState.libraryActionState as LibraryActionState.Saved).canonicalTitleId

        firstId shouldBe secondId
        libraryRepository.entries.size shouldBe 1
    }

    @Test
    fun `addToLibrary transitions to error state on failure`() = runTest(testDispatcher) {
        val fakeProvider = FakeCatalogProvider()
        val failingInteractor = AddCatalogItemToLibrary(
            materializeCanonicalTitleFromCatalog = MaterializeCanonicalTitleFromCatalog(
                MaterializeCanonicalTitle(FakeCanonicalTitleRepository()),
                mockk(relaxed = true),
            ),
            canonicalLibraryRepository = object : CanonicalLibraryRepository {
                override suspend fun get(canonicalTitleId: String): CanonicalLibraryEntry? = null
                override fun getAllAsFlow(): Flow<List<CanonicalLibraryEntry>> = MutableStateFlow(emptyList())
                override fun getAllItemsAsFlow(): Flow<List<CanonicalLibraryItem>> = MutableStateFlow(emptyList())
                override suspend fun upsert(entry: CanonicalLibraryEntry) = throw RuntimeException("Disk full")
                override suspend fun remove(canonicalTitleId: String) {}
            },
        )
        val screenModel = createScreenModel(
            provider = fakeProvider,
            addCatalogItemToLibrary = failingInteractor,
        )
        advanceUntilIdle()

        val item = CatalogItem("kitsu", "123", "Death Note")
        screenModel.addToLibrary(item)
        advanceUntilIdle()

        val state = screenModel.state.value
        state.libraryActionState.shouldBeInstanceOf<LibraryActionState.Error>()
        (state.libraryActionState as LibraryActionState.Error).error.message shouldBe "Disk full"
    }

    @Test
    fun `cancellation exception is propagated and preserves coroutine cancellation`() = runTest(testDispatcher) {
        val cancellingProvider = object : CatalogCapabilityProvider {
            override val integrationId = IntegrationId("fake")

            override suspend fun search(query: CatalogQuery): Result<CatalogPage> {
                throw CancellationException("Search coroutine cancelled")
            }

            override suspend fun trending(offset: Int, limit: Int): Result<CatalogPage> {
                throw CancellationException("Trending coroutine cancelled")
            }

            override suspend fun popular(offset: Int, limit: Int): Result<CatalogPage> {
                return Result.success(CatalogPage(emptyList(), false))
            }

            override suspend fun recentlyUpdated(offset: Int, limit: Int): Result<CatalogPage> {
                return Result.success(CatalogPage(emptyList(), false))
            }
        }

        val screenModel = createScreenModel(cancellingProvider)

        shouldThrow<CancellationException> {
            screenModel.executeSearch("ThrowCancellation")
        }

        shouldThrow<CancellationException> {
            screenModel.refreshDiscover()
        }
    }

    private interface CatalogCapabilityProvider : SearchProvider, DiscoveryProvider

    private fun registry(
        provider: CatalogCapabilityProvider,
        ratingProviders: List<RatingsProvider> = emptyList(),
        tsuzukiRatingsEnabled: Boolean = false,
    ) = object : IntegrationRegistry {
        override fun isGlobalCapabilityActive(
            integrationId: IntegrationId,
            capability: IntegrationCapability,
        ): Boolean =
            tsuzukiRatingsEnabled &&
                integrationId.value == "tsuzuki" &&
                capability == IntegrationCapability.RATINGS

        override fun searchProviders(): List<SearchProvider> = listOf(provider)
        override fun discoveryProviders(): List<DiscoveryProvider> = listOf(provider)
        override fun metadataProviders(): List<MetadataProvider> = emptyList()
        override fun chapterEvidenceProviders(): List<ChapterEvidenceProvider> = emptyList()
        override fun ratingsProviders(): List<RatingsProvider> = ratingProviders
        override fun trackingProviders(): List<TrackingProvider> = emptyList()
    }

    private class FakeCatalogProvider(
        var searchResult: Result<CatalogPage> = Result.success(CatalogPage(emptyList(), false)),
        var trendingResult: Result<CatalogPage> = Result.success(CatalogPage(emptyList(), false)),
        var popularResult: Result<CatalogPage> = Result.success(CatalogPage(emptyList(), false)),
    ) : CatalogCapabilityProvider {
        override val integrationId = IntegrationId("fake")
        val searchQueries = mutableListOf<String?>()

        override suspend fun search(query: CatalogQuery): Result<CatalogPage> {
            searchQueries += query.query
            return searchResult
        }

        override suspend fun trending(offset: Int, limit: Int): Result<CatalogPage> = trendingResult

        override suspend fun popular(offset: Int, limit: Int): Result<CatalogPage> = popularResult

        override suspend fun recentlyUpdated(offset: Int, limit: Int): Result<CatalogPage> =
            Result.success(CatalogPage(emptyList(), false))
    }

    private class EmptyRatingsProvider(id: String) : RatingsProvider {
        override val integrationId = IntegrationId(id)

        override suspend fun ratings(externalId: String): Result<List<ExternalRating>> =
            Result.success(emptyList())
    }

    private class FakeCanonicalTitleRepository : CanonicalTitleRepository {
        val titles = mutableMapOf<String, CanonicalTitle>()
        val identities = mutableListOf<ExternalIdentity>()

        override suspend fun getById(id: String): CanonicalTitle? = titles[id]
        override fun getByIdAsFlow(id: String): Flow<CanonicalTitle?> = MutableStateFlow(titles[id])

        override suspend fun getByExternalIdentity(provider: String, externalId: String): CanonicalTitle? {
            val titleId = identities
                .firstOrNull { it.provider == provider && it.externalId == externalId }
                ?.canonicalTitleId
            return titleId?.let(titles::get)
        }

        override suspend fun getOrCreateByExternalIdentity(
            title: CanonicalTitle,
            identity: ExternalIdentity,
        ): CanonicalTitle {
            getByExternalIdentity(identity.provider, identity.externalId)?.let { return it }
            titles[title.id] = title
            identities += identity
            return title
        }

        override suspend fun insert(title: CanonicalTitle) {
            titles[title.id] = title
        }

        override suspend fun addExternalIdentity(identity: ExternalIdentity) {
            identities += identity
        }
    }

    private class FakeCanonicalLibraryRepository : CanonicalLibraryRepository {
        val entries = mutableMapOf<String, CanonicalLibraryEntry>()

        override suspend fun get(canonicalTitleId: String): CanonicalLibraryEntry? = entries[canonicalTitleId]

        override fun getAllAsFlow(): Flow<List<CanonicalLibraryEntry>> = MutableStateFlow(entries.values.toList())

        override fun getAllItemsAsFlow(): Flow<List<CanonicalLibraryItem>> = MutableStateFlow(emptyList())

        override suspend fun upsert(entry: CanonicalLibraryEntry) {
            entries[entry.canonicalTitleId] = entry
        }

        override suspend fun remove(canonicalTitleId: String) {
            entries.remove(canonicalTitleId)
        }
    }
}
