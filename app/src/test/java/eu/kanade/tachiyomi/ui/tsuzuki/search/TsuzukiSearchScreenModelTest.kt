package eu.kanade.tachiyomi.ui.tsuzuki.search

import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.tsuzuki.catalog.cache.RatingEnrichmentCache
import tachiyomi.domain.tsuzuki.catalog.interactor.SearchIntegrations
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPage
import tachiyomi.domain.tsuzuki.catalog.model.CatalogQuery
import tachiyomi.domain.tsuzuki.catalog.model.CatalogScore
import tachiyomi.domain.tsuzuki.catalog.model.CatalogSort
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSubsystem
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticTrace
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticWorkflow
import tachiyomi.domain.tsuzuki.diagnostics.NoOpStructuredDiagnosticRecorder
import tachiyomi.domain.tsuzuki.integration.ChapterEvidenceProvider
import tachiyomi.domain.tsuzuki.integration.DiscoveryProvider
import tachiyomi.domain.tsuzuki.integration.IntegrationId
import tachiyomi.domain.tsuzuki.integration.IntegrationRegistry
import tachiyomi.domain.tsuzuki.integration.MetadataProvider
import tachiyomi.domain.tsuzuki.integration.RatingsProvider
import tachiyomi.domain.tsuzuki.integration.SearchProvider
import tachiyomi.domain.tsuzuki.integration.TrackingProvider
import tachiyomi.domain.tsuzuki.integration.model.ExternalRating
import tachiyomi.domain.tsuzuki.integration.model.IntegrationCapability
import tachiyomi.domain.tsuzuki.interactor.MaterializeCanonicalTitle
import tachiyomi.domain.tsuzuki.interactor.MaterializeCanonicalTitleFromCatalog
import tachiyomi.domain.tsuzuki.model.CanonicalTitle
import tachiyomi.domain.tsuzuki.model.ExternalIdentity
import tachiyomi.domain.tsuzuki.repository.CanonicalTitleRepository
import kotlin.coroutines.ContinuationInterceptor

@OptIn(ExperimentalCoroutinesApi::class)
class TsuzukiSearchScreenModelTest {

    private val dispatcher = StandardTestDispatcher()

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `initial discover waits for registry readiness and loads without a prior search`() = runTest(dispatcher) {
        val registry = DelayedRegistry()
        val model = TsuzukiSearchScreenModel(
            searchIntegrations = SearchIntegrations(
                registry = registry,
                diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
                ratingEnrichmentCache = RatingEnrichmentCache(CoroutineScope(dispatcher)),
            ),
            registry = registry,
            diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
            searchPreferences = TsuzukiSearchPreferences(InMemoryPreferenceStore()),
            materializeCanonicalTitleFromCatalog = MaterializeCanonicalTitleFromCatalog(
                MaterializeCanonicalTitle(FakeCanonicalTitleRepository()),
                mockk(relaxed = true),
            ),
            addCatalogItemToLibrary = mockk(relaxed = true),
            computationDispatcher = dispatcher,
        )

        dispatcher.scheduler.runCurrent()
        model.state.value.shouldBeInstanceOf<SearchState.Loading>()

        registry.release()
        advanceUntilIdle()

        val discover = model.state.value.shouldBeInstanceOf<SearchState.Discover>()
        discover.blocks.map(DiscoverBlock::kind) shouldBe listOf(
            DiscoverKind.TRENDING,
            DiscoverKind.POPULAR,
            DiscoverKind.RECENTLY_UPDATED,
        )
    }

    @Test
    fun `discover omits empty blocks when another provider only supports popular catalog`() = runTest(dispatcher) {
        val registry = object : IntegrationRegistry {
            private val discovery = object : DiscoveryProvider {
                override val integrationId = IntegrationId("mal")

                override suspend fun trending(offset: Int, limit: Int): Result<CatalogPage> =
                    Result.success(CatalogPage(emptyList(), hasNextPage = false))

                override suspend fun popular(offset: Int, limit: Int): Result<CatalogPage> =
                    Result.success(
                        CatalogPage(
                            items = listOf(
                                CatalogItem(
                                    provider = "mal",
                                    providerId = "42",
                                    title = "Monster",
                                ),
                            ),
                            hasNextPage = false,
                        ),
                    )

                override suspend fun recentlyUpdated(offset: Int, limit: Int): Result<CatalogPage> =
                    Result.success(CatalogPage(emptyList(), hasNextPage = false))
            }

            override fun searchProviders(): List<SearchProvider> = emptyList()
            override fun discoveryProviders(): List<DiscoveryProvider> = listOf(discovery)
            override fun metadataProviders(): List<MetadataProvider> = emptyList()
            override fun chapterEvidenceProviders(): List<ChapterEvidenceProvider> = emptyList()
            override fun ratingsProviders(): List<RatingsProvider> = emptyList()
            override fun trackingProviders(): List<TrackingProvider> = emptyList()
        }
        val model = TsuzukiSearchScreenModel(
            searchIntegrations = SearchIntegrations(
                registry = registry,
                diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
                ratingEnrichmentCache = RatingEnrichmentCache(CoroutineScope(dispatcher)),
            ),
            registry = registry,
            diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
            searchPreferences = TsuzukiSearchPreferences(InMemoryPreferenceStore()),
            materializeCanonicalTitleFromCatalog = MaterializeCanonicalTitleFromCatalog(
                MaterializeCanonicalTitle(FakeCanonicalTitleRepository()),
                mockk(relaxed = true),
            ),
            addCatalogItemToLibrary = mockk(relaxed = true),
            computationDispatcher = dispatcher,
        )

        advanceUntilIdle()

        val discover = model.state.value.shouldBeInstanceOf<SearchState.Discover>()
        discover.blocks.map(DiscoverBlock::kind) shouldBe listOf(DiscoverKind.POPULAR)
        discover.blocks.single().items.single().provider shouldBe "mal"
    }

    // A hidden duplicate must not shift the distinct neighbor's index during progressive rating enrichment.
    @Test
    fun `discover immediately groups equal names with sparse metadata across shelves`() = runTest(dispatcher) {
        val trending = CatalogItem(
            provider = "kitsu",
            providerId = "38",
            title = "One Piece",
            format = CatalogItemFormat.MANGA,
            startDate = "1997-07-22",
            authors = listOf("Eiichiro Oda"),
        )
        val duplicate = CatalogItem(
            provider = "bangumi",
            providerId = "3510",
            title = "ONE PIECE",
            format = CatalogItemFormat.MANGA,
            startDate = "1997",
        )
        val distinct = CatalogItem(
            provider = "bangumi",
            providerId = "3511",
            title = "One Piece: Episode A",
            format = CatalogItemFormat.MANGA,
            startDate = "2020",
            authors = listOf("Eiichiro Oda"),
        )
        val kitsu = object : DiscoveryProvider {
            override val integrationId = IntegrationId("kitsu")

            override suspend fun trending(offset: Int, limit: Int): Result<CatalogPage> =
                Result.success(CatalogPage(listOf(trending), hasNextPage = false))

            override suspend fun popular(offset: Int, limit: Int): Result<CatalogPage> =
                Result.success(CatalogPage(emptyList(), hasNextPage = false))

            override suspend fun recentlyUpdated(offset: Int, limit: Int): Result<CatalogPage> =
                Result.success(CatalogPage(emptyList(), hasNextPage = false))
        }
        val bangumi = object : DiscoveryProvider {
            override val integrationId = IntegrationId("bangumi")

            override suspend fun trending(offset: Int, limit: Int): Result<CatalogPage> =
                Result.success(CatalogPage(emptyList(), hasNextPage = false))

            override suspend fun popular(offset: Int, limit: Int): Result<CatalogPage> =
                Result.success(CatalogPage(listOf(duplicate, distinct), hasNextPage = false))

            override suspend fun recentlyUpdated(offset: Int, limit: Int): Result<CatalogPage> =
                Result.success(CatalogPage(emptyList(), hasNextPage = false))
        }
        val registry = object : IntegrationRegistry {
            override fun searchProviders(): List<SearchProvider> = emptyList()
            override fun discoveryProviders(): List<DiscoveryProvider> = listOf(kitsu, bangumi)
            override fun metadataProviders(): List<MetadataProvider> = emptyList()
            override fun chapterEvidenceProviders(): List<ChapterEvidenceProvider> = emptyList()
            override fun ratingsProviders(): List<RatingsProvider> = emptyList()
            override fun trackingProviders(): List<TrackingProvider> = emptyList()
        }
        val model = TsuzukiSearchScreenModel(
            searchIntegrations = SearchIntegrations(
                registry = registry,
                diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
                ratingEnrichmentCache = RatingEnrichmentCache(CoroutineScope(dispatcher)),
            ),
            registry = registry,
            diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
            searchPreferences = TsuzukiSearchPreferences(InMemoryPreferenceStore()),
            materializeCanonicalTitleFromCatalog = MaterializeCanonicalTitleFromCatalog(
                MaterializeCanonicalTitle(FakeCanonicalTitleRepository()),
                mockk(relaxed = true),
            ),
            addCatalogItemToLibrary = mockk(relaxed = true),
            computationDispatcher = dispatcher,
        )

        advanceUntilIdle()

        val discover = model.state.value.shouldBeInstanceOf<SearchState.Discover>()
        discover.blocks.map(DiscoverBlock::kind) shouldBe listOf(
            DiscoverKind.TRENDING,
            DiscoverKind.POPULAR,
        )
        val trendingItems = discover.blocks.first { it.kind == DiscoverKind.TRENDING }.items
        trendingItems.map { it.provider to it.providerId } shouldBe listOf(trending.provider to trending.providerId)
        val popularItems = discover.blocks.first { it.kind == DiscoverKind.POPULAR }.items
        popularItems.map { it.provider to it.providerId } shouldBe listOf(distinct.provider to distinct.providerId)
        popularItems.single().title shouldBe distinct.title
    }

    @Test
    fun `discover enriches Kitsu catalog with enabled MAL rating without MAL catalog row`() = runTest(dispatcher) {
        val kitsu = object : DiscoveryProvider {
            override val integrationId = IntegrationId("kitsu")

            override suspend fun trending(offset: Int, limit: Int): Result<CatalogPage> =
                Result.success(
                    CatalogPage(
                        items = listOf(
                            CatalogItem(
                                provider = "kitsu",
                                providerId = "12",
                                title = "One Piece",
                                score = CatalogScore(
                                    provider = "kitsu",
                                    value = 85.08,
                                    maxValue = 100.0,
                                ),
                                externalIds = mapOf("mal" to "13"),
                            ),
                        ),
                        hasNextPage = false,
                    ),
                )

            override suspend fun popular(offset: Int, limit: Int): Result<CatalogPage> =
                Result.success(CatalogPage(emptyList(), hasNextPage = false))

            override suspend fun recentlyUpdated(offset: Int, limit: Int): Result<CatalogPage> =
                Result.success(CatalogPage(emptyList(), hasNextPage = false))
        }
        val kitsuRatings = object : RatingsProvider {
            override val integrationId = IntegrationId("kitsu")

            override suspend fun ratings(externalId: String): Result<List<ExternalRating>> =
                Result.success(emptyList())
        }
        val malRatings = object : RatingsProvider {
            override val integrationId = IntegrationId("mal")

            override suspend fun ratings(externalId: String): Result<List<ExternalRating>> =
                Result.success(
                    if (externalId == "13") {
                        listOf(
                            ExternalRating(
                                providerId = "mal",
                                label = "MAL",
                                value = 9.21,
                                scaleMax = 10.0,
                            ),
                        )
                    } else {
                        emptyList()
                    },
                )
        }
        val registry = object : IntegrationRegistry {
            override fun searchProviders(): List<SearchProvider> = emptyList()
            override fun discoveryProviders(): List<DiscoveryProvider> = listOf(kitsu)
            override fun metadataProviders(): List<MetadataProvider> = emptyList()
            override fun chapterEvidenceProviders(): List<ChapterEvidenceProvider> = emptyList()
            override fun ratingsProviders(): List<RatingsProvider> = listOf(kitsuRatings, malRatings)
            override fun trackingProviders(): List<TrackingProvider> = emptyList()
        }
        val model = TsuzukiSearchScreenModel(
            searchIntegrations = SearchIntegrations(
                registry = registry,
                diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
                ratingEnrichmentCache = RatingEnrichmentCache(CoroutineScope(dispatcher)),
            ),
            registry = registry,
            diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
            searchPreferences = TsuzukiSearchPreferences(InMemoryPreferenceStore()),
            materializeCanonicalTitleFromCatalog = MaterializeCanonicalTitleFromCatalog(
                MaterializeCanonicalTitle(FakeCanonicalTitleRepository()),
                mockk(relaxed = true),
            ),
            addCatalogItemToLibrary = mockk(relaxed = true),
            computationDispatcher = dispatcher,
        )

        advanceUntilIdle()

        val discover = model.state.value.shouldBeInstanceOf<SearchState.Discover>()
        val trending = discover.blocks.first { it.kind == DiscoverKind.TRENDING }.items.single()
        trending.scores.map(CatalogScore::provider) shouldBe listOf("mal", "kitsu")
        trending.scores.map(CatalogScore::value) shouldBe listOf(9.21, 85.08)
    }

    @Test
    fun `search publishes fast provider results before slow provider completes`() = runTest(dispatcher) {
        val slowRelease = CompletableDeferred<Unit>()
        val registry = object : IntegrationRegistry {
            private val fast = object : SearchProvider {
                override val integrationId = IntegrationId("fast")

                override suspend fun search(query: tachiyomi.domain.tsuzuki.catalog.model.CatalogQuery) =
                    Result.success(
                        CatalogPage(
                            items = listOf(CatalogItem("fast", "1", "Fast result")),
                            hasNextPage = false,
                        ),
                    )
            }
            private val slow = object : SearchProvider {
                override val integrationId = IntegrationId("slow")

                override suspend fun search(
                    query: tachiyomi.domain.tsuzuki.catalog.model.CatalogQuery,
                ): Result<CatalogPage> {
                    slowRelease.await()
                    return Result.success(
                        CatalogPage(
                            items = listOf(CatalogItem("slow", "2", "Slow result")),
                            hasNextPage = false,
                        ),
                    )
                }
            }

            override fun searchProviders(): List<SearchProvider> = listOf(fast, slow)
            override fun discoveryProviders(): List<DiscoveryProvider> = emptyList()
            override fun metadataProviders(): List<MetadataProvider> = emptyList()
            override fun chapterEvidenceProviders(): List<ChapterEvidenceProvider> = emptyList()
            override fun ratingsProviders(): List<RatingsProvider> = emptyList()
            override fun trackingProviders(): List<TrackingProvider> = emptyList()
        }
        val model = TsuzukiSearchScreenModel(
            searchIntegrations = SearchIntegrations(
                registry = registry,
                diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
                ratingEnrichmentCache = RatingEnrichmentCache(CoroutineScope(dispatcher)),
            ),
            registry = registry,
            diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
            searchPreferences = TsuzukiSearchPreferences(InMemoryPreferenceStore()),
            materializeCanonicalTitleFromCatalog = MaterializeCanonicalTitleFromCatalog(
                MaterializeCanonicalTitle(FakeCanonicalTitleRepository()),
                mockk(relaxed = true),
            ),
            addCatalogItemToLibrary = mockk(relaxed = true),
            computationDispatcher = dispatcher,
        )
        dispatcher.scheduler.runCurrent()

        val operation = model.search("work")
        dispatcher.scheduler.runCurrent()

        val partial = model.state.value.shouldBeInstanceOf<SearchState.Results>()
        partial.items.map(CatalogItem::providerId) shouldBe listOf("1")
        operation.isCompleted shouldBe false

        slowRelease.complete(Unit)
        advanceUntilIdle()

        val complete = model.state.value.shouldBeInstanceOf<SearchState.Results>()
        complete.items.map(CatalogItem::providerId) shouldBe listOf("1", "2")
    }

    @Test
    fun `search merges identities discovered after initial results without corrupting indices`() = runTest(dispatcher) {
        val mappingRelease = CompletableDeferred<Unit>()
        fun source(id: String, vararg rows: CatalogItem): SearchProvider = object : SearchProvider {
            override val integrationId = IntegrationId(id)

            override suspend fun search(query: tachiyomi.domain.tsuzuki.catalog.model.CatalogQuery) =
                Result.success(CatalogPage(items = rows.toList(), hasNextPage = false))
        }

        val first = source("kitsu", CatalogItem("kitsu", "fixture-k", "Naruto"))
        val second = source("bangumi", CatalogItem("bangumi", "fixture-b", "NARUTO"))
        val third = source(
            "mal",
            CatalogItem("mal", "fixture-m", "Naruto"),
            CatalogItem("mal", "fixture-sequel", "Naruto Gaiden"),
        )
        val mapper = object : RatingsProvider {
            override val integrationId = IntegrationId("mal")

            override suspend fun resolveExternalIds(item: CatalogItem): Result<Map<String, String>> {
                mappingRelease.await()
                return Result.success(
                    if (item.provider == "kitsu" || item.provider == "bangumi") {
                        mapOf("mal" to "fixture-m")
                    } else {
                        emptyMap()
                    },
                )
            }

            override suspend fun ratings(externalId: String): Result<List<ExternalRating>> =
                Result.success(emptyList())
        }
        val registry = object : IntegrationRegistry {
            override fun searchProviders(): List<SearchProvider> = listOf(first, second, third)
            override fun discoveryProviders(): List<DiscoveryProvider> = emptyList()
            override fun metadataProviders(): List<MetadataProvider> = emptyList()
            override fun chapterEvidenceProviders(): List<ChapterEvidenceProvider> = emptyList()
            override fun ratingsProviders(): List<RatingsProvider> = listOf(mapper)
            override fun trackingProviders(): List<TrackingProvider> = emptyList()
        }
        val model = TsuzukiSearchScreenModel(
            searchIntegrations = SearchIntegrations(
                registry = registry,
                diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
                ratingEnrichmentCache = RatingEnrichmentCache(CoroutineScope(dispatcher)),
            ),
            registry = registry,
            diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
            searchPreferences = TsuzukiSearchPreferences(InMemoryPreferenceStore()),
            materializeCanonicalTitleFromCatalog = MaterializeCanonicalTitleFromCatalog(
                MaterializeCanonicalTitle(FakeCanonicalTitleRepository()),
                mockk(relaxed = true),
            ),
            addCatalogItemToLibrary = mockk(relaxed = true),
            computationDispatcher = dispatcher,
        )
        dispatcher.scheduler.runCurrent()
        val operation = model.search("Naruto")
        dispatcher.scheduler.runCurrent()
        model.state.value.shouldBeInstanceOf<SearchState.Results>().items.map(CatalogItem::title) shouldBe
            listOf("Naruto", "Naruto Gaiden")

        mappingRelease.complete(Unit)
        advanceUntilIdle()
        operation.isCompleted shouldBe true
        val results = model.state.value.shouldBeInstanceOf<SearchState.Results>().items
        results.map(CatalogItem::title) shouldBe listOf("Naruto", "Naruto Gaiden")
        results.first().externalIds["mal"] shouldBe "fixture-m"
        results.first().externalIds["kitsu"] shouldBe "fixture-k"
        results.first().externalIds["bangumi"] shouldBe "fixture-b"
        results.last().providerId shouldBe "fixture-sequel"
    }

    @Test
    fun `search keeps the title group visible when ratings contradict an exact cached crosswalk`() = runTest(
        dispatcher,
    ) {
        val original = CatalogItem(
            provider = "kitsu",
            providerId = "fixture-k",
            title = "Fixture",
            externalIds = mapOf("mal" to "101"),
        )
        val peer = CatalogItem(
            provider = "mal",
            providerId = "101",
            title = "Fixture",
        )
        fun source(item: CatalogItem): SearchProvider = object : SearchProvider {
            override val integrationId = IntegrationId(item.provider)
            override suspend fun search(query: CatalogQuery): Result<CatalogPage> =
                Result.success(CatalogPage(items = listOf(item), hasNextPage = false))
        }
        val mapper = object : RatingsProvider {
            override val integrationId = IntegrationId("bangumi")
            override suspend fun resolveExternalIds(item: CatalogItem): Result<Map<String, String>> =
                Result.success(
                    if (item.provider == "kitsu") {
                        mapOf("mal" to "202", "bangumi" to "fixture-b")
                    } else {
                        emptyMap()
                    },
                )
            override suspend fun ratings(externalId: String): Result<List<ExternalRating>> =
                Result.success(emptyList())
        }
        val registry = object : IntegrationRegistry {
            override fun searchProviders(): List<SearchProvider> = listOf(source(original), source(peer))
            override fun discoveryProviders(): List<DiscoveryProvider> = emptyList()
            override fun metadataProviders(): List<MetadataProvider> = emptyList()
            override fun chapterEvidenceProviders(): List<ChapterEvidenceProvider> = emptyList()
            override fun ratingsProviders(): List<RatingsProvider> = listOf(mapper)
            override fun trackingProviders(): List<TrackingProvider> = emptyList()
        }
        val model = TsuzukiSearchScreenModel(
            searchIntegrations = SearchIntegrations(
                registry = registry,
                diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
                ratingEnrichmentCache = RatingEnrichmentCache(CoroutineScope(dispatcher)),
            ),
            registry = registry,
            diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
            searchPreferences = TsuzukiSearchPreferences(InMemoryPreferenceStore()),
            materializeCanonicalTitleFromCatalog = MaterializeCanonicalTitleFromCatalog(
                MaterializeCanonicalTitle(FakeCanonicalTitleRepository()),
                mockk(relaxed = true),
            ),
            addCatalogItemToLibrary = mockk(relaxed = true),
            computationDispatcher = dispatcher,
        )

        dispatcher.scheduler.runCurrent()
        val operation = model.search("Fixture")
        advanceUntilIdle()

        operation.isCompleted shouldBe true
        val items = model.state.value.shouldBeInstanceOf<SearchState.Results>().items
        // A clean native peer takes precedence over a quarantined representative.
        items.map { it.provider to it.providerId } shouldBe listOf("mal" to "101")
        items.first().hasIdentityConflict shouldBe false
        items.first().externalIds shouldBe mapOf("mal" to "101")
    }

    @Test
    fun `discover progressive rating update retains verified peer identity and credits`() = runTest(dispatcher) {
        val ratingRelease = CompletableDeferred<Unit>()
        val neighborRelease = CompletableDeferred<Unit>()
        val original = CatalogItem(
            provider = "kitsu",
            providerId = "fixture-k",
            title = "Fixture",
            format = CatalogItemFormat.MANGA,
            externalIds = mapOf("mal" to "101"),
        )
        val peer = CatalogItem(
            provider = "bangumi",
            providerId = "fixture-b",
            title = "Fixture",
            format = CatalogItemFormat.MANGA,
            authors = listOf("Fixture Author"),
            startDate = "2001-04-03",
            externalIds = mapOf("kitsu" to "fixture-k"),
        )
        val neighbor = CatalogItem(
            provider = "kitsu",
            providerId = "fixture-neighbor",
            title = "Different work",
            externalIds = mapOf("mal" to "102"),
        )
        val kitsu = object : DiscoveryProvider {
            override val integrationId = IntegrationId("kitsu")
            override suspend fun trending(offset: Int, limit: Int): Result<CatalogPage> =
                Result.success(CatalogPage(listOf(original, neighbor), hasNextPage = false))
            override suspend fun popular(offset: Int, limit: Int): Result<CatalogPage> =
                Result.success(CatalogPage(emptyList(), hasNextPage = false))
            override suspend fun recentlyUpdated(offset: Int, limit: Int): Result<CatalogPage> =
                Result.success(CatalogPage(emptyList(), hasNextPage = false))
        }
        val bangumi = object : DiscoveryProvider {
            override val integrationId = IntegrationId("bangumi")
            override suspend fun trending(offset: Int, limit: Int): Result<CatalogPage> =
                Result.success(CatalogPage(emptyList(), hasNextPage = false))
            override suspend fun popular(offset: Int, limit: Int): Result<CatalogPage> =
                Result.success(CatalogPage(listOf(peer), hasNextPage = false))
            override suspend fun recentlyUpdated(offset: Int, limit: Int): Result<CatalogPage> =
                Result.success(CatalogPage(emptyList(), hasNextPage = false))
        }
        val malRatings = object : RatingsProvider {
            override val integrationId = IntegrationId("mal")
            override suspend fun ratings(externalId: String): Result<List<ExternalRating>> {
                when (externalId) {
                    "101" -> ratingRelease.await()
                    "102" -> neighborRelease.await()
                    else -> error("Unexpected fixture identity")
                }
                return Result.success(listOf(ExternalRating("mal", "MAL", 8.0, 10.0)))
            }
        }
        val registry = object : IntegrationRegistry {
            override fun searchProviders(): List<SearchProvider> = emptyList()
            override fun discoveryProviders(): List<DiscoveryProvider> = listOf(kitsu, bangumi)
            override fun metadataProviders(): List<MetadataProvider> = emptyList()
            override fun chapterEvidenceProviders(): List<ChapterEvidenceProvider> = emptyList()
            override fun ratingsProviders(): List<RatingsProvider> = listOf(malRatings)
            override fun trackingProviders(): List<TrackingProvider> = emptyList()
        }
        val model = TsuzukiSearchScreenModel(
            searchIntegrations = SearchIntegrations(
                registry = registry,
                diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
                ratingEnrichmentCache = RatingEnrichmentCache(CoroutineScope(dispatcher)),
            ),
            registry = registry,
            diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
            searchPreferences = TsuzukiSearchPreferences(InMemoryPreferenceStore()),
            materializeCanonicalTitleFromCatalog = MaterializeCanonicalTitleFromCatalog(
                MaterializeCanonicalTitle(FakeCanonicalTitleRepository()),
                mockk(relaxed = true),
            ),
            addCatalogItemToLibrary = mockk(relaxed = true),
            computationDispatcher = dispatcher,
        )

        fun visibleWork(): CatalogItem = model.state.value.shouldBeInstanceOf<SearchState.Discover>()
            .blocks.flatMap(DiscoverBlock::items).single { it.providerId == "fixture-k" }

        try {
            dispatcher.scheduler.runCurrent()
            visibleWork().externalIds["bangumi"] shouldBe "fixture-b"
            visibleWork().authors shouldBe peer.authors

            ratingRelease.complete(Unit)
            dispatcher.scheduler.advanceTimeBy(200)
            dispatcher.scheduler.runCurrent()

            // Neighbor remains suspended, so the full-shelf completion cannot mask a bad incremental update.
            visibleWork().scores.single().value shouldBe 8.0
            visibleWork().externalIds["bangumi"] shouldBe "fixture-b"
            visibleWork().authors shouldBe peer.authors
            visibleWork().startDate shouldBe peer.startDate
            model.state.value.shouldBeInstanceOf<SearchState.Discover>()
                .blocks.flatMap(DiscoverBlock::items).map { it.providerId } shouldBe
                listOf("fixture-k", "fixture-neighbor")
        } finally {
            ratingRelease.complete(Unit)
            neighborRelease.complete(Unit)
            advanceUntilIdle()
        }
        visibleWork().externalIds["bangumi"] shouldBe "fixture-b"
        visibleWork().authors shouldBe peer.authors
    }

    @Test
    fun `discover hidden verified peer rating updates the visible representative before shelf completes`() = runTest(
        dispatcher,
    ) {
        val ratingRelease = CompletableDeferred<Unit>()
        val neighborRelease = CompletableDeferred<Unit>()
        val original = CatalogItem(
            provider = "kitsu",
            providerId = "fixture-k",
            title = "Fixture",
            format = CatalogItemFormat.MANGA,
            externalIds = mapOf("mal" to "101"),
        )
        val peer = CatalogItem(
            provider = "bangumi",
            providerId = "fixture-b",
            title = "Fixture",
            format = CatalogItemFormat.MANGA,
            authors = listOf("Fixture Author"),
            startDate = "2001-04-03",
            externalIds = mapOf("kitsu" to "fixture-k", "shikimori" to "303"),
        )
        val neighbor = CatalogItem(
            provider = "bangumi",
            providerId = "fixture-neighbor",
            title = "Different work",
            externalIds = mapOf("shikimori" to "304"),
        )
        val kitsu = object : DiscoveryProvider {
            override val integrationId = IntegrationId("kitsu")
            override suspend fun trending(offset: Int, limit: Int): Result<CatalogPage> =
                Result.success(CatalogPage(listOf(original), hasNextPage = false))
            override suspend fun popular(offset: Int, limit: Int): Result<CatalogPage> =
                Result.success(CatalogPage(emptyList(), hasNextPage = false))
            override suspend fun recentlyUpdated(offset: Int, limit: Int): Result<CatalogPage> =
                Result.success(CatalogPage(emptyList(), hasNextPage = false))
        }
        val bangumi = object : DiscoveryProvider {
            override val integrationId = IntegrationId("bangumi")
            override suspend fun trending(offset: Int, limit: Int): Result<CatalogPage> =
                Result.success(CatalogPage(emptyList(), hasNextPage = false))
            override suspend fun popular(offset: Int, limit: Int): Result<CatalogPage> =
                Result.success(CatalogPage(listOf(peer, neighbor), hasNextPage = false))
            override suspend fun recentlyUpdated(offset: Int, limit: Int): Result<CatalogPage> =
                Result.success(CatalogPage(emptyList(), hasNextPage = false))
        }
        val peerRatings = object : RatingsProvider {
            override val integrationId = IntegrationId("shikimori")
            override suspend fun ratings(externalId: String): Result<List<ExternalRating>> {
                when (externalId) {
                    "303" -> ratingRelease.await()
                    "304" -> neighborRelease.await()
                    else -> error("Unexpected fixture identity")
                }
                return Result.success(listOf(ExternalRating("shikimori", "Shikimori", 8.0, 10.0)))
            }
        }
        val registry = object : IntegrationRegistry {
            override fun searchProviders(): List<SearchProvider> = emptyList()
            override fun discoveryProviders(): List<DiscoveryProvider> = listOf(kitsu, bangumi)
            override fun metadataProviders(): List<MetadataProvider> = emptyList()
            override fun chapterEvidenceProviders(): List<ChapterEvidenceProvider> = emptyList()
            override fun ratingsProviders(): List<RatingsProvider> = listOf(peerRatings)
            override fun trackingProviders(): List<TrackingProvider> = emptyList()
        }
        val model = TsuzukiSearchScreenModel(
            searchIntegrations = SearchIntegrations(
                registry = registry,
                diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
                ratingEnrichmentCache = RatingEnrichmentCache(CoroutineScope(dispatcher)),
            ),
            registry = registry,
            diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
            searchPreferences = TsuzukiSearchPreferences(InMemoryPreferenceStore()),
            materializeCanonicalTitleFromCatalog = MaterializeCanonicalTitleFromCatalog(
                MaterializeCanonicalTitle(FakeCanonicalTitleRepository()),
                mockk(relaxed = true),
            ),
            addCatalogItemToLibrary = mockk(relaxed = true),
            computationDispatcher = dispatcher,
        )

        fun visibleWork(): CatalogItem = model.state.value.shouldBeInstanceOf<SearchState.Discover>()
            .blocks.flatMap(DiscoverBlock::items).single { it.providerId == "fixture-k" }

        try {
            dispatcher.scheduler.runCurrent()
            visibleWork().externalIds["bangumi"] shouldBe "fixture-b"
            visibleWork().authors shouldBe peer.authors

            ratingRelease.complete(Unit)
            dispatcher.scheduler.advanceTimeBy(200)
            dispatcher.scheduler.runCurrent()

            // The hidden peer is not a visible card, and its shelf cannot complete yet.
            visibleWork().scores.single().provider shouldBe "shikimori"
            visibleWork().scores.single().value shouldBe 8.0
            visibleWork().externalIds["bangumi"] shouldBe "fixture-b"
            visibleWork().authors shouldBe peer.authors
            visibleWork().startDate shouldBe peer.startDate
            model.state.value.shouldBeInstanceOf<SearchState.Discover>()
                .blocks.flatMap(DiscoverBlock::items).map { it.providerId } shouldBe
                listOf("fixture-k", "fixture-neighbor")
        } finally {
            ratingRelease.complete(Unit)
            neighborRelease.complete(Unit)
            advanceUntilIdle()
        }
        visibleWork().externalIds["bangumi"] shouldBe "fixture-b"
        visibleWork().authors shouldBe peer.authors
    }

    @Test
    fun `discover calculates aggregate from both verified shelves instead of stale representative score`() =
        runTest(dispatcher) {
            val first = CatalogItem(
                provider = "kitsu",
                providerId = "fixture-k",
                title = "Fixture",
                format = CatalogItemFormat.MANGA,
                startDate = "2001-04-03",
                authors = listOf("Fixture Author"),
                score = CatalogScore("kitsu", 80.0, 100.0),
            )
            val peer = CatalogItem(
                provider = "bangumi",
                providerId = "fixture-b",
                title = "Fixture",
                format = CatalogItemFormat.MANGA,
                startDate = first.startDate,
                authors = first.authors,
                externalIds = mapOf("kitsu" to "fixture-k"),
                score = CatalogScore("bangumi", 6.0, 10.0),
            )
            fun discovery(id: String, trending: List<CatalogItem>, popular: List<CatalogItem>) =
                object : DiscoveryProvider {
                    override val integrationId = IntegrationId(id)
                    override suspend fun trending(offset: Int, limit: Int): Result<CatalogPage> =
                        Result.success(CatalogPage(trending, hasNextPage = false))
                    override suspend fun popular(offset: Int, limit: Int): Result<CatalogPage> =
                        Result.success(CatalogPage(popular, hasNextPage = false))
                    override suspend fun recentlyUpdated(offset: Int, limit: Int): Result<CatalogPage> =
                        Result.success(CatalogPage(emptyList(), hasNextPage = false))
                }
            fun ratingProvider(id: String) = object : RatingsProvider {
                override val integrationId = IntegrationId(id)
                override suspend fun ratings(externalId: String): Result<List<ExternalRating>> =
                    Result.success(emptyList())
            }
            val registry = object : IntegrationRegistry {
                override fun searchProviders(): List<SearchProvider> = emptyList()
                override fun discoveryProviders(): List<DiscoveryProvider> = listOf(
                    discovery("kitsu", listOf(first), emptyList()),
                    discovery("bangumi", emptyList(), listOf(peer)),
                )
                override fun metadataProviders(): List<MetadataProvider> = emptyList()
                override fun chapterEvidenceProviders(): List<ChapterEvidenceProvider> = emptyList()
                override fun ratingsProviders(): List<RatingsProvider> =
                    listOf(ratingProvider("kitsu"), ratingProvider("bangumi"))
                override fun trackingProviders(): List<TrackingProvider> = emptyList()
                override fun isGlobalCapabilityActive(
                    integrationId: IntegrationId,
                    capability: IntegrationCapability,
                ): Boolean = integrationId.value == "tsuzuki" && capability == IntegrationCapability.RATINGS
            }
            val model = TsuzukiSearchScreenModel(
                searchIntegrations = SearchIntegrations(
                    registry = registry,
                    diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
                    ratingEnrichmentCache = RatingEnrichmentCache(CoroutineScope(dispatcher)),
                ),
                registry = registry,
                diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
                searchPreferences = TsuzukiSearchPreferences(InMemoryPreferenceStore()),
                materializeCanonicalTitleFromCatalog = MaterializeCanonicalTitleFromCatalog(
                    MaterializeCanonicalTitle(FakeCanonicalTitleRepository()),
                    mockk(relaxed = true),
                ),
                addCatalogItemToLibrary = mockk(relaxed = true),
                computationDispatcher = dispatcher,
            )

            advanceUntilIdle()

            val discover = model.state.value.shouldBeInstanceOf<SearchState.Discover>()
            discover.blocks.map(DiscoverBlock::kind) shouldBe listOf(DiscoverKind.TRENDING)
            val card = discover.blocks.single().items.single()
            card.providerId shouldBe "fixture-k"
            card.externalIds["bangumi"] shouldBe "fixture-b"
            card.scores.map(CatalogScore::provider).toSet() shouldBe setOf("kitsu", "bangumi")
            card.tsuzukiRating?.value shouldBe 7.0
            card.tsuzukiRating?.sourceCount shouldBe 2
        }

    @Test
    fun `exact names stay grouped while bounded native details and conflicting mappings arrive`() = runTest(
        dispatcher,
    ) {
        val releaseRatings = CompletableDeferred<Unit>()
        val releaseDetails = CompletableDeferred<Unit>()
        var detailCalls = 0
        val original = CatalogItem(
            "kitsu",
            "35",
            "Naruto",
            format = CatalogItemFormat.MANGA,
            startDate = "1999",
            authors = listOf("Masashi Kishimoto"),
        )
        val sparse = original.copy(
            provider = "mangaupdates",
            providerId = "17360452316",
            authors = emptyList(),
        )
        fun source(row: CatalogItem): SearchProvider = object : SearchProvider {
            override val integrationId = IntegrationId(row.provider)

            override suspend fun search(query: tachiyomi.domain.tsuzuki.catalog.model.CatalogQuery) =
                Result.success(CatalogPage(items = listOf(row), hasNextPage = false))
        }

        val metadata = object : MetadataProvider {
            override val integrationId = IntegrationId(sparse.provider)

            override suspend fun getDetails(externalId: String): Result<CatalogItem> {
                detailCalls++
                releaseDetails.await()
                return Result.success(
                    sparse.copy(
                        authors = listOf("Kishimoto Masashi"),
                        externalIds = mapOf("mal" to "11"),
                    ),
                )
            }
        }
        val mapper = object : RatingsProvider {
            override val integrationId = IntegrationId("mal")

            override suspend fun resolveExternalIds(item: CatalogItem): Result<Map<String, String>> {
                releaseRatings.await()
                return Result.success(if (item.provider == original.provider) mapOf("mal" to "99") else emptyMap())
            }

            override suspend fun ratings(externalId: String): Result<List<ExternalRating>> =
                Result.success(emptyList())
        }
        val registry = object : IntegrationRegistry {
            override fun searchProviders(): List<SearchProvider> = listOf(source(original), source(sparse))
            override fun discoveryProviders(): List<DiscoveryProvider> = emptyList()
            override fun metadataProviders(): List<MetadataProvider> = listOf(metadata)
            override fun chapterEvidenceProviders(): List<ChapterEvidenceProvider> = emptyList()
            override fun ratingsProviders(): List<RatingsProvider> = listOf(mapper)
            override fun trackingProviders(): List<TrackingProvider> = emptyList()
        }
        val model = TsuzukiSearchScreenModel(
            searchIntegrations = SearchIntegrations(
                registry = registry,
                diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
                ratingEnrichmentCache = RatingEnrichmentCache(CoroutineScope(dispatcher)),
            ),
            registry = registry,
            diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
            searchPreferences = TsuzukiSearchPreferences(InMemoryPreferenceStore()),
            materializeCanonicalTitleFromCatalog = MaterializeCanonicalTitleFromCatalog(
                MaterializeCanonicalTitle(FakeCanonicalTitleRepository()),
                mockk(relaxed = true),
            ),
            addCatalogItemToLibrary = mockk(relaxed = true),
            computationDispatcher = dispatcher,
        )
        dispatcher.scheduler.runCurrent()
        val operation = model.search("Naruto")
        dispatcher.scheduler.runCurrent()
        operation.isCompleted shouldBe false
        val before = model.state.value.shouldBeInstanceOf<SearchState.Results>().items
        before.map(CatalogItem::providerId) shouldBe listOf("35")
        before.single().externalIds["mal"] shouldBe null

        detailCalls shouldBe 1
        releaseDetails.complete(Unit)
        releaseRatings.complete(Unit)
        advanceUntilIdle()
        operation.isCompleted shouldBe true
        detailCalls shouldBe 1
        val after = model.state.value.shouldBeInstanceOf<SearchState.Results>().items
        val visible = after.single()
        // Visual grouping may select either native row, but must not union the conflicting MAL IDs.
        val expected = mapOf("kitsu" to ("35" to "99"), "mangaupdates" to ("17360452316" to "11"))
        val (nativeId, malId) = expected.getValue(visible.provider)
        visible.providerId shouldBe nativeId
        visible.externalIds["mal"] shouldBe malId
        val otherProvider = if (visible.provider == "kitsu") "mangaupdates" else "kitsu"
        visible.externalIds[otherProvider] shouldBe null
    }

    @Test
    fun `discover publishes fast blocks before a slow block completes`() = runTest(dispatcher) {
        val popularRelease = CompletableDeferred<Unit>()
        val registry = object : IntegrationRegistry {
            private val discovery = object : DiscoveryProvider {
                override val integrationId = IntegrationId("fast")

                override suspend fun trending(offset: Int, limit: Int): Result<CatalogPage> =
                    Result.success(
                        CatalogPage(
                            items = listOf(CatalogItem("fast", "trend", "Trending")),
                            hasNextPage = false,
                        ),
                    )

                override suspend fun popular(offset: Int, limit: Int): Result<CatalogPage> {
                    popularRelease.await()
                    return Result.success(
                        CatalogPage(
                            items = listOf(CatalogItem("fast", "popular", "Popular")),
                            hasNextPage = false,
                        ),
                    )
                }

                override suspend fun recentlyUpdated(offset: Int, limit: Int): Result<CatalogPage> =
                    Result.success(CatalogPage(emptyList(), hasNextPage = false))
            }

            override fun searchProviders(): List<SearchProvider> = emptyList()
            override fun discoveryProviders(): List<DiscoveryProvider> = listOf(discovery)
            override fun metadataProviders(): List<MetadataProvider> = emptyList()
            override fun chapterEvidenceProviders(): List<ChapterEvidenceProvider> = emptyList()
            override fun ratingsProviders(): List<RatingsProvider> = emptyList()
            override fun trackingProviders(): List<TrackingProvider> = emptyList()
        }
        val model = TsuzukiSearchScreenModel(
            searchIntegrations = SearchIntegrations(
                registry = registry,
                diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
                ratingEnrichmentCache = RatingEnrichmentCache(CoroutineScope(dispatcher)),
            ),
            registry = registry,
            diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
            searchPreferences = TsuzukiSearchPreferences(InMemoryPreferenceStore()),
            materializeCanonicalTitleFromCatalog = MaterializeCanonicalTitleFromCatalog(
                MaterializeCanonicalTitle(FakeCanonicalTitleRepository()),
                mockk(relaxed = true),
            ),
            addCatalogItemToLibrary = mockk(relaxed = true),
            computationDispatcher = dispatcher,
        )

        dispatcher.scheduler.runCurrent()

        val partial = model.state.value.shouldBeInstanceOf<SearchState.Discover>()
        partial.blocks.map(DiscoverBlock::kind) shouldBe listOf(DiscoverKind.TRENDING)

        popularRelease.complete(Unit)
        advanceUntilIdle()

        val complete = model.state.value.shouldBeInstanceOf<SearchState.Discover>()
        complete.blocks.map(DiscoverBlock::kind) shouldBe listOf(
            DiscoverKind.TRENDING,
            DiscoverKind.POPULAR,
        )
    }

    @Test
    fun `discover publishes a fast provider before a slow sibling in the same block`() = runTest(dispatcher) {
        val slowRelease = CompletableDeferred<Unit>()
        val fast = object : DiscoveryProvider {
            override val integrationId = IntegrationId("fast")

            override suspend fun trending(offset: Int, limit: Int): Result<CatalogPage> =
                Result.success(
                    CatalogPage(
                        items = listOf(CatalogItem("fast", "1", "Fast trending")),
                        hasNextPage = false,
                    ),
                )

            override suspend fun popular(offset: Int, limit: Int): Result<CatalogPage> =
                Result.success(CatalogPage(emptyList(), hasNextPage = false))

            override suspend fun recentlyUpdated(offset: Int, limit: Int): Result<CatalogPage> =
                Result.success(CatalogPage(emptyList(), hasNextPage = false))
        }
        val slow = object : DiscoveryProvider {
            override val integrationId = IntegrationId("slow")

            override suspend fun trending(offset: Int, limit: Int): Result<CatalogPage> {
                slowRelease.await()
                return Result.success(
                    CatalogPage(
                        items = listOf(CatalogItem("slow", "2", "Slow trending")),
                        hasNextPage = false,
                    ),
                )
            }

            override suspend fun popular(offset: Int, limit: Int): Result<CatalogPage> =
                Result.success(CatalogPage(emptyList(), hasNextPage = false))

            override suspend fun recentlyUpdated(offset: Int, limit: Int): Result<CatalogPage> =
                Result.success(CatalogPage(emptyList(), hasNextPage = false))
        }
        val registry = object : IntegrationRegistry {
            override fun searchProviders(): List<SearchProvider> = emptyList()
            override fun discoveryProviders(): List<DiscoveryProvider> = listOf(fast, slow)
            override fun metadataProviders(): List<MetadataProvider> = emptyList()
            override fun chapterEvidenceProviders(): List<ChapterEvidenceProvider> = emptyList()
            override fun ratingsProviders(): List<RatingsProvider> = emptyList()
            override fun trackingProviders(): List<TrackingProvider> = emptyList()
        }
        val model = TsuzukiSearchScreenModel(
            searchIntegrations = SearchIntegrations(
                registry = registry,
                diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
                ratingEnrichmentCache = RatingEnrichmentCache(CoroutineScope(dispatcher)),
            ),
            registry = registry,
            diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
            searchPreferences = TsuzukiSearchPreferences(InMemoryPreferenceStore()),
            materializeCanonicalTitleFromCatalog = MaterializeCanonicalTitleFromCatalog(
                MaterializeCanonicalTitle(FakeCanonicalTitleRepository()),
                mockk(relaxed = true),
            ),
            addCatalogItemToLibrary = mockk(relaxed = true),
            computationDispatcher = dispatcher,
        )

        dispatcher.scheduler.runCurrent()

        val partial = model.state.value.shouldBeInstanceOf<SearchState.Discover>()
        val trending = partial.blocks.single { it.kind == DiscoverKind.TRENDING }
        trending.items.map(CatalogItem::providerId) shouldBe listOf("1")

        slowRelease.complete(Unit)
        advanceUntilIdle()

        val complete = model.state.value.shouldBeInstanceOf<SearchState.Discover>()
        complete.blocks.single { it.kind == DiscoverKind.TRENDING }
            .items
            .map(CatalogItem::providerId) shouldBe listOf("1", "2")
    }

    @Test
    fun `discover shares one bounded provider request window across all blocks`() = runTest(dispatcher) {
        val release = CompletableDeferred<Unit>()
        val started = mutableListOf<String>()
        val provider = object : DiscoveryProvider {
            override val integrationId = IntegrationId("all")

            private suspend fun block(kind: String): Result<CatalogPage> {
                started += kind
                release.await()
                return Result.success(
                    CatalogPage(
                        items = listOf(CatalogItem("all", kind, kind)),
                        hasNextPage = false,
                    ),
                )
            }

            override suspend fun trending(offset: Int, limit: Int) = block("trending")
            override suspend fun popular(offset: Int, limit: Int) = block("popular")
            override suspend fun topRated(offset: Int, limit: Int) = block("top")
            override suspend fun favorites(offset: Int, limit: Int) = block("favorites")
            override suspend fun recentlyUpdated(offset: Int, limit: Int) = block("recent")
        }
        val registry = object : IntegrationRegistry {
            override fun searchProviders(): List<SearchProvider> = emptyList()
            override fun discoveryProviders(): List<DiscoveryProvider> = listOf(provider)
            override fun metadataProviders(): List<MetadataProvider> = emptyList()
            override fun chapterEvidenceProviders(): List<ChapterEvidenceProvider> = emptyList()
            override fun ratingsProviders(): List<RatingsProvider> = emptyList()
            override fun trackingProviders(): List<TrackingProvider> = emptyList()
        }
        val model = TsuzukiSearchScreenModel(
            searchIntegrations = SearchIntegrations(
                registry = registry,
                diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
                ratingEnrichmentCache = RatingEnrichmentCache(CoroutineScope(dispatcher)),
            ),
            registry = registry,
            diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
            searchPreferences = TsuzukiSearchPreferences(InMemoryPreferenceStore()),
            materializeCanonicalTitleFromCatalog = MaterializeCanonicalTitleFromCatalog(
                MaterializeCanonicalTitle(FakeCanonicalTitleRepository()),
                mockk(relaxed = true),
            ),
            addCatalogItemToLibrary = mockk(relaxed = true),
            computationDispatcher = dispatcher,
        )

        dispatcher.scheduler.runCurrent()

        started.size shouldBe 4

        release.complete(Unit)
        advanceUntilIdle()

        model.state.value.shouldBeInstanceOf<SearchState.Discover>()
    }

    @Test
    fun `typed text search requests relevance before provider pagination`() = runTest(dispatcher) {
        var receivedSort: CatalogSort? = null
        val provider = object : SearchProvider {
            override val integrationId = IntegrationId("kitsu")

            override suspend fun search(query: CatalogQuery): Result<CatalogPage> {
                receivedSort = query.sort
                return Result.success(
                    CatalogPage(
                        items = listOf(CatalogItem("kitsu", "fixture", "Dandadan")),
                        hasNextPage = false,
                    ),
                )
            }
        }
        val registry = object : IntegrationRegistry by emptyRegistry() {
            override fun searchProviders(): List<SearchProvider> = listOf(provider)
        }
        val model = TsuzukiSearchScreenModel(
            searchIntegrations = SearchIntegrations(
                registry = registry,
                diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
                ratingEnrichmentCache = RatingEnrichmentCache(CoroutineScope(dispatcher)),
            ),
            registry = registry,
            diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
            searchPreferences = TsuzukiSearchPreferences(InMemoryPreferenceStore()),
            materializeCanonicalTitleFromCatalog = MaterializeCanonicalTitleFromCatalog(
                MaterializeCanonicalTitle(FakeCanonicalTitleRepository()),
                mockk(relaxed = true),
            ),
            addCatalogItemToLibrary = mockk(relaxed = true),
            computationDispatcher = dispatcher,
        )

        dispatcher.scheduler.runCurrent()
        val operation = model.search("Dandadan")
        advanceUntilIdle()

        operation.isCompleted shouldBe true
        receivedSort shouldBe CatalogSort.RELEVANCE
        model.state.value.shouldBeInstanceOf<SearchState.Results>().query shouldBe "Dandadan"
    }

    @Test
    fun `new query cancels old results and provider work uses the computation dispatcher`() = runTest(dispatcher) {
        val computation = StandardTestDispatcher(testScheduler)
        val oldRelease = CompletableDeferred<Unit>()
        val enteredOld = CompletableDeferred<Unit>()
        val provider = object : SearchProvider {
            override val integrationId = IntegrationId("fixture")

            override suspend fun search(query: CatalogQuery): Result<CatalogPage> {
                currentCoroutineContext()[ContinuationInterceptor] shouldBe computation
                if (query.query == "old") {
                    enteredOld.complete(Unit)
                    oldRelease.await()
                }
                val name = requireNotNull(query.query)
                return Result.success(CatalogPage(listOf(CatalogItem("fixture", name, name)), false))
            }
        }
        val registry = object : IntegrationRegistry by emptyRegistry() {
            override fun searchProviders(): List<SearchProvider> = listOf(provider)
        }
        val model = TsuzukiSearchScreenModel(
            searchIntegrations = SearchIntegrations(
                registry = registry,
                diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
                ratingEnrichmentCache = RatingEnrichmentCache(CoroutineScope(dispatcher)),
            ),
            registry = registry,
            diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
            searchPreferences = TsuzukiSearchPreferences(InMemoryPreferenceStore()),
            materializeCanonicalTitleFromCatalog = MaterializeCanonicalTitleFromCatalog(
                MaterializeCanonicalTitle(FakeCanonicalTitleRepository()),
                mockk(relaxed = true),
            ),
            addCatalogItemToLibrary = mockk(relaxed = true),
            computationDispatcher = computation,
        )
        dispatcher.scheduler.runCurrent()
        val old = model.search("old")
        dispatcher.scheduler.runCurrent()
        enteredOld.isCompleted shouldBe true
        val latest = model.search("new")
        advanceUntilIdle()
        oldRelease.complete(Unit)
        advanceUntilIdle()
        old.isCancelled shouldBe true
        latest.isCompleted shouldBe true
        val state = model.state.value.shouldBeInstanceOf<SearchState.Results>()
        state.query shouldBe "new"
        state.items.map(CatalogItem::providerId) shouldBe listOf("new")
    }

    @Test
    fun `integration change restarts the active typed search instead of replacing it with discover`() = runTest(
        dispatcher,
    ) {
        val changes = MutableSharedFlow<Unit>()
        val lateRelease = CompletableDeferred<Unit>()
        val lateEntered = CompletableDeferred<Unit>()
        var enabled = true
        val native = object : SearchProvider {
            override val integrationId = IntegrationId("mal")
            override suspend fun search(query: CatalogQuery): Result<CatalogPage> =
                Result.success(CatalogPage(listOf(CatalogItem("mal", "10", "Work")), false))
        }
        val late = object : SearchProvider {
            override val integrationId = IntegrationId("anilist")
            override suspend fun search(query: CatalogQuery): Result<CatalogPage> {
                lateEntered.complete(Unit)
                lateRelease.await()
                return Result.success(CatalogPage(listOf(CatalogItem("anilist", "20", "Work")), false))
            }
        }
        val registry = object : IntegrationRegistry by emptyRegistry() {
            override fun observeChanges(): Flow<Unit> = changes
            override fun configurationFingerprint(): String = if (enabled) "initial" else "revoked"
            override fun searchProviders(): List<SearchProvider> = if (enabled) listOf(native, late) else listOf(native)
        }
        val preferences = TsuzukiSearchPreferences(InMemoryPreferenceStore())
        val model = TsuzukiSearchScreenModel(
            searchIntegrations = SearchIntegrations(
                registry = registry,
                diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
                ratingEnrichmentCache = RatingEnrichmentCache(CoroutineScope(dispatcher)),
            ),
            registry = registry,
            diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
            searchPreferences = preferences,
            materializeCanonicalTitleFromCatalog = MaterializeCanonicalTitleFromCatalog(
                MaterializeCanonicalTitle(FakeCanonicalTitleRepository()),
                mockk(relaxed = true),
            ),
            addCatalogItemToLibrary = mockk(relaxed = true),
            computationDispatcher = dispatcher,
        )
        dispatcher.scheduler.runCurrent()
        val old = model.search("Work")
        dispatcher.scheduler.runCurrent()
        lateEntered.isCompleted shouldBe true

        enabled = false
        changes.emit(Unit)
        advanceUntilIdle()
        lateRelease.complete(Unit)
        advanceUntilIdle()

        old.isCancelled shouldBe true
        val state = model.state.value.shouldBeInstanceOf<SearchState.Results>()
        state.query shouldBe "Work"
        state.items.map(CatalogItem::providerId) shouldBe listOf("10")
        preferences.getRecentSearches() shouldBe listOf("Work")

        model.retryCurrentSurface()
        advanceUntilIdle()
        val retried = model.state.value.shouldBeInstanceOf<SearchState.Results>()
        retried.query shouldBe "Work"
        retried.items.map(CatalogItem::providerId) shouldBe listOf("10")
        preferences.getRecentSearches() shouldBe listOf("Work")
    }

    @Test
    fun `cancelled discover shelf finishes operation rather than awaiting a missing channel message`() = runTest(
        dispatcher,
    ) {
        val discovery = object : DiscoveryProvider {
            override val integrationId = IntegrationId("mal")
            override suspend fun trending(offset: Int, limit: Int): Result<CatalogPage> {
                throw CancellationException("fixture shelf cancellation")
            }
            override suspend fun popular(offset: Int, limit: Int): Result<CatalogPage> =
                Result.success(CatalogPage(emptyList(), false))
            override suspend fun recentlyUpdated(offset: Int, limit: Int): Result<CatalogPage> =
                Result.success(CatalogPage(emptyList(), false))
        }
        val registry = object : IntegrationRegistry by emptyRegistry() {
            override fun discoveryProviders(): List<DiscoveryProvider> = listOf(discovery)
        }
        val model = TsuzukiSearchScreenModel(
            searchIntegrations = SearchIntegrations(
                registry = registry,
                diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
                ratingEnrichmentCache = RatingEnrichmentCache(CoroutineScope(dispatcher)),
            ),
            registry = registry,
            diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
            searchPreferences = TsuzukiSearchPreferences(InMemoryPreferenceStore()),
            materializeCanonicalTitleFromCatalog = MaterializeCanonicalTitleFromCatalog(
                MaterializeCanonicalTitle(FakeCanonicalTitleRepository()),
                mockk(relaxed = true),
            ),
            addCatalogItemToLibrary = mockk(relaxed = true),
            computationDispatcher = dispatcher,
        )
        val operation = model.loadDiscover()
        advanceUntilIdle()
        operation.isCompleted shouldBe true
        operation.isCancelled shouldBe true
    }

    @Test
    fun `discover does not start queued provider requests after configuration changes`() = runTest(dispatcher) {
        val release = CompletableDeferred<Unit>()
        var calls = 0
        var enabled = true
        val discovery = object : DiscoveryProvider {
            override val integrationId = IntegrationId("mal")

            private suspend fun load(): Result<CatalogPage> {
                calls++
                release.await()
                return Result.success(CatalogPage(listOf(CatalogItem("mal", "10", "Work")), false))
            }

            override suspend fun trending(offset: Int, limit: Int): Result<CatalogPage> = load()
            override suspend fun popular(offset: Int, limit: Int): Result<CatalogPage> = load()
            override suspend fun topRated(offset: Int, limit: Int): Result<CatalogPage> = load()
            override suspend fun favorites(offset: Int, limit: Int): Result<CatalogPage> = load()
            override suspend fun recentlyUpdated(offset: Int, limit: Int): Result<CatalogPage> = load()
        }
        val registry = object : IntegrationRegistry by emptyRegistry() {
            override fun configurationFingerprint(): String = if (enabled) "initial" else "revoked"
            override fun discoveryProviders(): List<DiscoveryProvider> = if (enabled) listOf(discovery) else emptyList()
        }
        val model = TsuzukiSearchScreenModel(
            searchIntegrations = SearchIntegrations(
                registry = registry,
                diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
                ratingEnrichmentCache = RatingEnrichmentCache(CoroutineScope(dispatcher)),
            ),
            registry = registry,
            diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
            searchPreferences = TsuzukiSearchPreferences(InMemoryPreferenceStore()),
            materializeCanonicalTitleFromCatalog = MaterializeCanonicalTitleFromCatalog(
                MaterializeCanonicalTitle(FakeCanonicalTitleRepository()),
                mockk(relaxed = true),
            ),
            addCatalogItemToLibrary = mockk(relaxed = true),
            computationDispatcher = dispatcher,
        )
        val operation = model.loadDiscover()
        dispatcher.scheduler.runCurrent()
        calls shouldBe 4

        enabled = false
        release.complete(Unit)
        advanceUntilIdle()

        operation.isCancelled shouldBe true
        calls shouldBe 4
        model.state.value.shouldBeInstanceOf<SearchState.Discover>().blocks shouldBe emptyList()
    }

    @Test
    fun `search requests integration setup when no search provider is enabled`() = runTest(dispatcher) {
        val registry = emptyRegistry()
        val model = TsuzukiSearchScreenModel(
            searchIntegrations = SearchIntegrations(
                registry = registry,
                diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
                ratingEnrichmentCache = RatingEnrichmentCache(CoroutineScope(dispatcher)),
            ),
            registry = registry,
            diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
            searchPreferences = TsuzukiSearchPreferences(InMemoryPreferenceStore()),
            materializeCanonicalTitleFromCatalog = MaterializeCanonicalTitleFromCatalog(
                MaterializeCanonicalTitle(FakeCanonicalTitleRepository()),
                mockk(relaxed = true),
            ),
            addCatalogItemToLibrary = mockk(relaxed = true),
            computationDispatcher = dispatcher,
        )
        advanceUntilIdle()

        model.search("Dandadan")
        advanceUntilIdle()

        model.state.value.shouldBeInstanceOf<SearchState.NeedsIntegration>()
    }

    @Test
    fun `target smoke ignores unrelated ratings and retains rows when target enrichment times out`() = runTest(
        dispatcher,
    ) {
        val requested = mutableListOf<String>()
        val target = CatalogItem("kitsu", "target", "Fixture")
        val source = object : SearchProvider {
            override val integrationId = IntegrationId("kitsu")

            override suspend fun search(query: CatalogQuery) = Result.success(
                CatalogPage(
                    listOf(target) + (1..100).map { CatalogItem("kitsu", "other-$it", "Other $it") },
                    false,
                ),
            )
        }
        val ratings = object : RatingsProvider {
            override val integrationId = IntegrationId("mal")

            override suspend fun resolveExternalIds(item: CatalogItem): Result<Map<String, String>> {
                requested += item.providerId
                awaitCancellation()
            }

            override suspend fun ratings(externalId: String): Result<List<ExternalRating>> =
                Result.success(emptyList())
        }
        val registry = object : IntegrationRegistry by emptyRegistry() {
            override fun searchProviders(): List<SearchProvider> = listOf(source)
            override fun ratingsProviders(): List<RatingsProvider> = listOf(ratings)
        }
        val recorder = NoOpStructuredDiagnosticRecorder
        val integrations = SearchIntegrations(
            registry = registry,
            diagnosticRecorder = recorder,
            ratingEnrichmentCache = RatingEnrichmentCache(backgroundScope),
        )
        val trace = DiagnosticTrace.start(
            recorder = recorder,
            workflow = DiagnosticWorkflow.CATALOG_SEARCH,
            subsystem = DiagnosticSubsystem.CATALOG,
        )
        var latest = emptyList<CatalogItem>()
        var baseReady = false
        val complete = executeCatalogSearchPresentation(
            searchIntegrations = integrations,
            diagnosticRecorder = recorder,
            trace = trace,
            normalized = "Fixture",
            targetFilter = { it.title == "Fixture" },
            enrichmentBudgetMillis = 1_000,
            onBaseReady = { baseReady = true },
        ) { latest = it }

        baseReady shouldBe true
        complete shouldBe false
        requested shouldBe listOf("target")
        latest.map { it.providerId } shouldBe listOf("target")
    }

    @Test
    fun `search retries rating enrichment after sparse native details arrive`() = runTest(dispatcher) {
        val sparse = CatalogItem(
            provider = "kitsu",
            providerId = "fixture-k",
            title = "Cheolsu",
            format = CatalogItemFormat.MANGA,
        )
        val source = object : SearchProvider {
            override val integrationId = IntegrationId("kitsu")
            override suspend fun search(query: CatalogQuery) =
                Result.success(CatalogPage(listOf(sparse), hasNextPage = false))
        }
        var detailCalls = 0
        val metadata = object : MetadataProvider {
            override val integrationId = IntegrationId("kitsu")
            override suspend fun getDetails(externalId: String): Result<CatalogItem> {
                detailCalls++
                return Result.success(
                    sparse.copy(
                        authors = listOf("Fixture Author"),
                        startDate = "2024",
                    ),
                )
            }
        }
        val lookupHadDetails = mutableListOf<Boolean>()
        val ratings = object : RatingsProvider {
            override val integrationId = IntegrationId("mal")
            override suspend fun resolveExternalIds(item: CatalogItem): Result<Map<String, String>> {
                val hasDetails = item.authors.isNotEmpty() && item.startDate == "2024"
                lookupHadDetails += hasDetails
                return Result.success(if (hasDetails) mapOf("mal" to "fixture-mal") else emptyMap())
            }
            override suspend fun ratings(externalId: String): Result<List<ExternalRating>> {
                externalId shouldBe "fixture-mal"
                return Result.success(listOf(ExternalRating("mal", "MAL", 8.5, 10.0, 100)))
            }
        }
        val registry = object : IntegrationRegistry by emptyRegistry() {
            override fun searchProviders(): List<SearchProvider> = listOf(source)
            override fun metadataProviders(): List<MetadataProvider> = listOf(metadata)
            override fun ratingsProviders(): List<RatingsProvider> = listOf(ratings)
        }
        val recorder = NoOpStructuredDiagnosticRecorder
        val integrations = SearchIntegrations(
            registry = registry,
            diagnosticRecorder = recorder,
            ratingEnrichmentCache = RatingEnrichmentCache(CoroutineScope(dispatcher)),
        )
        val trace = DiagnosticTrace.start(
            recorder = recorder,
            workflow = DiagnosticWorkflow.CATALOG_SEARCH,
            subsystem = DiagnosticSubsystem.CATALOG,
        )
        var visible = emptyList<CatalogItem>()

        executeCatalogSearchPresentation(
            searchIntegrations = integrations,
            diagnosticRecorder = recorder,
            trace = trace,
            normalized = "Cheolsu",
        ) { visible = it } shouldBe true

        detailCalls shouldBe 1
        lookupHadDetails shouldBe listOf(false, true)
        visible.single().scores.map(CatalogScore::provider) shouldBe listOf("mal")
        visible.single().scores.single().value shouldBe 8.5
    }

    @Test
    fun `target identity rows are not collapsed by visual title grouping`() = runTest(dispatcher) {
        val first = CatalogItem("mal", "one", "Fixture", format = CatalogItemFormat.MANGA)
        val second = CatalogItem("kitsu", "two", "Fixture", format = CatalogItemFormat.MANGA)
        val providers = listOf(first, second).map { item ->
            object : SearchProvider {
                override val integrationId = IntegrationId(item.provider)

                override suspend fun search(query: CatalogQuery) =
                    Result.success(CatalogPage(listOf(item), false))
            }
        }
        val registry = object : IntegrationRegistry by emptyRegistry() {
            override fun searchProviders(): List<SearchProvider> = providers
        }
        val recorder = NoOpStructuredDiagnosticRecorder
        val integrations = SearchIntegrations(
            registry = registry,
            diagnosticRecorder = recorder,
            ratingEnrichmentCache = RatingEnrichmentCache(backgroundScope),
        )
        val trace = DiagnosticTrace.start(
            recorder = recorder,
            workflow = DiagnosticWorkflow.CATALOG_SEARCH,
            subsystem = DiagnosticSubsystem.CATALOG,
        )
        var identities = emptyList<CatalogItem>()
        var visible = emptyList<CatalogItem>()

        executeCatalogSearchPresentation(
            searchIntegrations = integrations,
            diagnosticRecorder = recorder,
            trace = trace,
            normalized = "Fixture",
            targetFilter = { it.title == "Fixture" },
            onIdentityRows = { identities = it },
        ) { visible = it } shouldBe true

        identities.map { it.provider to it.providerId }.toSet() shouldBe
            setOf("mal" to "one", "kitsu" to "two")
        visible.size shouldBe 1
    }

    private class FakeCanonicalTitleRepository : CanonicalTitleRepository {
        override suspend fun getById(id: String): CanonicalTitle? = null

        override fun getByIdAsFlow(id: String): Flow<CanonicalTitle?> =
            MutableStateFlow(null)

        override suspend fun getByExternalIdentity(
            provider: String,
            externalId: String,
        ): CanonicalTitle? = null

        override suspend fun getOrCreateByExternalIdentity(
            title: CanonicalTitle,
            identity: ExternalIdentity,
        ): CanonicalTitle = title

        override suspend fun insert(title: CanonicalTitle) = Unit

        override suspend fun addExternalIdentity(identity: ExternalIdentity) = Unit
    }

    private class DelayedRegistry : IntegrationRegistry {
        private val ready = CompletableDeferred<Unit>()

        private val discovery = object : DiscoveryProvider {
            override val integrationId = IntegrationId("kitsu")

            override suspend fun trending(offset: Int, limit: Int): Result<CatalogPage> =
                Result.success(page("Trending"))

            override suspend fun popular(offset: Int, limit: Int): Result<CatalogPage> =
                Result.success(page("Popular"))

            override suspend fun recentlyUpdated(offset: Int, limit: Int): Result<CatalogPage> =
                Result.success(page("Recent"))

            private fun page(title: String) = CatalogPage(
                items = listOf(
                    CatalogItem(
                        provider = "kitsu",
                        providerId = title,
                        title = title,
                    ),
                ),
                hasNextPage = false,
            )
        }

        fun release() {
            ready.complete(Unit)
        }

        override suspend fun awaitReady() {
            ready.await()
        }

        override fun searchProviders(): List<SearchProvider> = emptyList()
        override fun discoveryProviders(): List<DiscoveryProvider> = listOf(discovery)
        override fun metadataProviders(): List<MetadataProvider> = emptyList()
        override fun chapterEvidenceProviders(): List<ChapterEvidenceProvider> = emptyList()
        override fun ratingsProviders(): List<RatingsProvider> = emptyList()
        override fun trackingProviders(): List<TrackingProvider> = emptyList()
    }

    private fun emptyRegistry() = object : IntegrationRegistry {
        override fun searchProviders(): List<SearchProvider> = emptyList()
        override fun discoveryProviders(): List<DiscoveryProvider> = emptyList()
        override fun metadataProviders(): List<MetadataProvider> = emptyList()
        override fun chapterEvidenceProviders(): List<ChapterEvidenceProvider> = emptyList()
        override fun ratingsProviders(): List<RatingsProvider> = emptyList()
        override fun trackingProviders(): List<TrackingProvider> = emptyList()
    }
}
