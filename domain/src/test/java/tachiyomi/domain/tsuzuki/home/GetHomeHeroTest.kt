package tachiyomi.domain.tsuzuki.home

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPage
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttributeValue
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticEventName
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticHomeHeroDiscoverySource
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticEvent
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticRecorder
import tachiyomi.domain.tsuzuki.home.interactor.GetHomeHero
import tachiyomi.domain.tsuzuki.integration.ChapterEvidenceProvider
import tachiyomi.domain.tsuzuki.integration.DiscoveryProvider
import tachiyomi.domain.tsuzuki.integration.IntegrationId
import tachiyomi.domain.tsuzuki.integration.IntegrationRegistry
import tachiyomi.domain.tsuzuki.integration.MetadataProvider
import tachiyomi.domain.tsuzuki.integration.RatingsProvider
import tachiyomi.domain.tsuzuki.integration.SearchProvider
import tachiyomi.domain.tsuzuki.integration.TrackingProvider

@OptIn(ExperimentalCoroutinesApi::class)
class GetHomeHeroTest {

    @Test
    fun `hero carousel returns four artwork candidates preferring banners and never loads popular`() = runTest {
        val coverOne = item("1", coverUrl = "https://example/cover-1.jpg")
        val bannerOne = item(
            "2",
            coverUrl = "https://example/cover-2.jpg",
            bannerUrl = "https://example/banner-2.jpg",
        )
        val bannerTwo = item(
            "3",
            coverUrl = "https://example/cover-3.jpg",
            bannerUrl = "https://example/banner-3.jpg",
        )
        val coverTwo = item("4", coverUrl = "https://example/cover-4.jpg")
        val bannerThree = item(
            "5",
            coverUrl = "https://example/cover-5.jpg",
            bannerUrl = "https://example/banner-5.jpg",
        )
        val provider = FakeDiscoveryProvider(
            Result.success(
                CatalogPage(
                    listOf(coverOne, bannerOne, bannerTwo, coverTwo, bannerThree),
                    hasNextPage = false,
                ),
            ),
        )
        val interactor = GetHomeHero(registry(provider))

        val heroes = interactor.await(limit = 6, count = 4)

        heroes.map(CatalogItem::providerId) shouldBe listOf("2", "3", "5", "1")
        provider.trendingCalls shouldBe 1
        provider.lastTrendingLimit shouldBe 6
        provider.popularCalls shouldBe 0
    }

    @Test
    fun `hero falls back to popular when trending has no artwork and records the source`() = runTest {
        val provider = FakeDiscoveryProvider(
            trendingResult = page(),
            popularResult = page(
                item("popular-cover", coverUrl = "https://example/popular-cover.jpg"),
                item(
                    "popular-banner",
                    coverUrl = "https://example/popular-banner-cover.jpg",
                    bannerUrl = "https://example/popular-banner.jpg",
                ),
            ),
        )
        val recorder = RecordingDiagnosticRecorder()
        val heroes = GetHomeHero(registry(provider), recorder).await(count = 2)

        heroes.map(CatalogItem::providerId) shouldBe listOf("popular-banner", "popular-cover")
        provider.trendingCalls shouldBe 1
        provider.popularCalls shouldBe 1
        val sources = recorder.events
            .filter { it.name == DiagnosticEventName.HOME_HERO_PROVIDER_RESULT }
            .mapNotNull { (it.attributes["home_hero_discovery_source"] as? DiagnosticAttributeValue.Code)?.value }
        sources shouldBe
            listOf(
                DiagnosticHomeHeroDiscoverySource.TRENDING,
                DiagnosticHomeHeroDiscoverySource.POPULAR,
            )
    }

    @Test
    fun `hero carousel fills remaining slots with cover artwork when banners are scarce`() = runTest {
        val noArtwork = item("0")
        val coverOne = item("1", coverUrl = "https://example/cover-1.jpg")
        val banner = item(
            "2",
            coverUrl = "https://example/cover-2.jpg",
            bannerUrl = "https://example/banner-2.jpg",
        )
        val coverTwo = item("3", coverUrl = "https://example/cover-3.jpg")
        val provider = FakeDiscoveryProvider(
            Result.success(
                CatalogPage(
                    listOf(noArtwork, coverOne, banner, coverTwo),
                    hasNextPage = false,
                ),
            ),
        )
        val interactor = GetHomeHero(registry(provider))

        interactor.await(count = 4).map(CatalogItem::providerId) shouldBe listOf("2", "1", "3")
    }

    @Test
    fun `hero carousel is empty when no discovery provider is enabled`() = runTest {
        GetHomeHero(registry()).await() shouldBe emptyList()
    }

    @Test
    fun `hero carousel is empty when trending fails`() = runTest {
        val provider = FakeDiscoveryProvider(
            Result.failure(IllegalStateException("offline")),
        )

        GetHomeHero(registry(provider)).await() shouldBe emptyList()
    }

    @Test
    fun `hero waits for integration readiness before discovery`() = runTest {
        val ready = CompletableDeferred<Unit>()
        val provider = FakeDiscoveryProvider(page(item("1", coverUrl = "https://example/1.jpg")))
        val interactor = GetHomeHero(registry(provider, ready = ready))
        val result = async { interactor.await() }
        runCurrent()
        provider.trendingCalls shouldBe 0
        ready.complete(Unit)
        result.await().map(CatalogItem::providerId) shouldBe listOf("1")
    }

    @Test
    fun `failed and artwork free providers do not prevent fallback`() = runTest {
        val failed = FakeDiscoveryProvider(Result.failure(IllegalStateException("offline")))
        val empty = FakeDiscoveryProvider(page(item("0", bannerUrl = " ")))
        val usable = FakeDiscoveryProvider(page(item("1", coverUrl = "https://example/1.jpg")))
        GetHomeHero(registry(failed, empty, usable)).await().map(CatalogItem::providerId) shouldBe listOf("1")
        failed.trendingCalls shouldBe 1
        empty.trendingCalls shouldBe 1
        usable.trendingCalls shouldBe 1
    }

    @Test
    fun `temporary discovery failure is retried once`() = runTest {
        val provider = FakeDiscoveryProvider(Result.failure(IllegalStateException("offline")))
        val result = async { GetHomeHero(registry(provider)).await() }
        runCurrent()
        provider.trendingCalls shouldBe 1
        provider.trendingResult = page(item("1", coverUrl = "https://example/1.jpg"))
        result.await().map(CatalogItem::providerId) shouldBe listOf("1")
        provider.trendingCalls shouldBe 2
    }

    @Test
    fun `configuration changes clear previous highlights and load current provider`() = runTest {
        val first = FakeDiscoveryProvider(page(item("1", coverUrl = "https://example/1.jpg")))
        val second = FakeDiscoveryProvider(page(item("2", coverUrl = "https://example/2.jpg")))
        val providers = MutableStateFlow<List<DiscoveryProvider>>(listOf(first))
        val emissions = mutableListOf<List<String>>()
        backgroundScope.launch {
            GetHomeHero(registry(providers = providers)).subscribe().collect { items ->
                emissions += items.map(CatalogItem::providerId)
            }
        }
        runCurrent()
        emissions.last() shouldBe listOf("1")
        providers.value = listOf(second)
        runCurrent()
        emissions.takeLast(2) shouldBe listOf(emptyList(), listOf("2"))
        providers.value = emptyList()
        runCurrent()
        emissions.last() shouldBe emptyList()
    }

    @Test
    fun `loading signal is distinct from a completed empty discovery`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val provider = FakeDiscoveryProvider(page(), beforeTrending = { gate.await() })
        val emissions = mutableListOf<List<CatalogItem>?>()
        backgroundScope.launch {
            GetHomeHero(registry(provider)).subscribeWithLoading().collect { emissions += it }
        }
        runCurrent()
        emissions shouldBe listOf(null)
        gate.complete(Unit)
        runCurrent()
        emissions shouldBe listOf(null, emptyList<CatalogItem>())
    }

    @Test
    fun `slow provider times out and next provider can supply artwork`() = runTest {
        val slow = FakeDiscoveryProvider(page(), beforeTrending = { delay(60_000) })
        val usable = FakeDiscoveryProvider(page(item("2", coverUrl = "https://example/2.jpg")))
        GetHomeHero(registry(slow, usable)).await().map(CatalogItem::providerId) shouldBe listOf("2")
        slow.trendingCalls shouldBe 1
        usable.trendingCalls shouldBe 1
    }

    @Test
    fun `configuration switch cancels an outstanding lookup`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val old = FakeDiscoveryProvider(
            page(item("1", coverUrl = "https://example/1.jpg")),
            beforeTrending = { gate.await() },
        )
        val current = FakeDiscoveryProvider(page(item("2", coverUrl = "https://example/2.jpg")))
        val providers = MutableStateFlow<List<DiscoveryProvider>>(listOf(old))
        val emissions = mutableListOf<List<String>>()
        backgroundScope.launch {
            GetHomeHero(registry(providers = providers)).subscribe().collect { items ->
                emissions += items.map(CatalogItem::providerId)
            }
        }
        runCurrent()
        old.trendingCalls shouldBe 1
        providers.value = listOf(current)
        runCurrent()
        gate.complete(Unit)
        runCurrent()
        emissions.last() shouldBe listOf("2")
        emissions.any { "1" in it } shouldBe false
    }

    private class RecordingDiagnosticRecorder : StructuredDiagnosticRecorder {
        override val sessionId = "d2719c3b-4518-4d6b-9b09-2834381a322c"
        override val detailedCaptureActive = false
        val events = mutableListOf<StructuredDiagnosticEvent>()

        override fun canonicalTitleReference(canonicalTitleId: String): String? = null

        override fun mihonMangaReference(mihonMangaId: Long): String? = null

        override fun record(event: StructuredDiagnosticEvent) {
            events += event
        }
    }

    private fun page(vararg items: CatalogItem): Result<CatalogPage> =
        Result.success(CatalogPage(items.toList(), hasNextPage = false))

    private fun item(
        id: String,
        coverUrl: String? = null,
        bannerUrl: String? = null,
    ) = CatalogItem(
        provider = "kitsu",
        providerId = id,
        title = "Work $id",
        coverUrl = coverUrl,
        bannerUrl = bannerUrl,
    )

    private fun registry(
        vararg provider: DiscoveryProvider,
        ready: CompletableDeferred<Unit> = CompletableDeferred(Unit),
        providers: MutableStateFlow<List<DiscoveryProvider>> = MutableStateFlow(provider.toList()),
    ) = object : IntegrationRegistry {
        override suspend fun awaitReady() = ready.await()
        override fun observeChanges() = providers.drop(1).map { Unit }
        override fun searchProviders(): List<SearchProvider> = emptyList()
        override fun discoveryProviders(): List<DiscoveryProvider> = providers.value
        override fun metadataProviders(): List<MetadataProvider> = emptyList()
        override fun chapterEvidenceProviders(): List<ChapterEvidenceProvider> = emptyList()
        override fun ratingsProviders(): List<RatingsProvider> = emptyList()
        override fun trackingProviders(): List<TrackingProvider> = emptyList()
    }

    private class FakeDiscoveryProvider(
        var trendingResult: Result<CatalogPage>,
        private val beforeTrending: suspend () -> Unit = {},
        private val popularResult: Result<CatalogPage> = Result.success(CatalogPage(emptyList(), hasNextPage = false)),
    ) : DiscoveryProvider {
        override val integrationId = IntegrationId("kitsu")
        var trendingCalls = 0
        var popularCalls = 0
        var lastTrendingLimit = 0

        override suspend fun trending(offset: Int, limit: Int): Result<CatalogPage> {
            trendingCalls += 1
            lastTrendingLimit = limit
            beforeTrending()
            return trendingResult
        }

        override suspend fun popular(offset: Int, limit: Int): Result<CatalogPage> {
            popularCalls += 1
            return popularResult
        }

        override suspend fun recentlyUpdated(offset: Int, limit: Int): Result<CatalogPage> =
            Result.success(CatalogPage(emptyList(), hasNextPage = false))
    }
}
