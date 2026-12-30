package tachiyomi.domain.tsuzuki.catalog.interactor

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.catalog.model.CatalogError
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPage
import tachiyomi.domain.tsuzuki.catalog.model.CatalogScore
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

class GetDiscoverFeedTest {

    @Test
    fun `discover feed returns trending and popular sections in parallel`() = runTest {
        val fakeProvider = FakeDiscoveryProvider(
            trendingResult = Result.success(CatalogPage(listOf(CatalogItem("kitsu", "1", "Trending 1")), false)),
            popularResult = Result.success(CatalogPage(listOf(CatalogItem("kitsu", "2", "Popular 1")), false)),
        )
        val interactor = GetDiscoverFeed(registry(discoveryProviders = listOf(fakeProvider)))

        val feed = interactor.await(trendingLimit = 10, popularLimit = 20)

        feed.trending.isSuccess shouldBe true
        feed.popular.isSuccess shouldBe true
        feed.isDegraded shouldBe false
        feed.isCompleteFailure shouldBe false
        feed.trending.getOrThrow().items.first().title shouldBe "Trending 1"
        feed.popular.getOrThrow().items.first().title shouldBe "Popular 1"
        fakeProvider.lastTrendingLimit shouldBe 10
        fakeProvider.lastPopularLimit shouldBe 20
    }

    @Test
    fun `discover feed enriches sections with Tsuzuki Rating`() = runTest {
        val item = CatalogItem(
            provider = "kitsu",
            providerId = "k1",
            title = "Work",
            score = CatalogScore("kitsu", 80.0, 100.0),
            externalIds = mapOf("mal" to "m1"),
        )
        val fakeProvider = FakeDiscoveryProvider(
            trendingResult = Result.success(CatalogPage(listOf(item), false)),
            popularResult = Result.success(CatalogPage(listOf(item), false)),
        )
        val interactor = GetDiscoverFeed(
            registry(
                discoveryProviders = listOf(fakeProvider),
                ratingProviders = listOf(
                    FakeRatingsProvider("kitsu", emptyMap()),
                    FakeRatingsProvider(
                        "mal",
                        mapOf("m1" to ExternalRating("mal", "MAL", 8.4, 10.0)),
                    ),
                ),
            ),
        )

        val feed = interactor.await()

        feed.trending.getOrThrow().items.single().tsuzukiRating?.value shouldBe 8.2
        feed.popular.getOrThrow().items.single().tsuzukiRating?.sourceCount shouldBe 2
    }

    @Test
    fun `discover feed returns typed failures when no discovery integration is enabled`() = runTest {
        val interactor = GetDiscoverFeed(registry())

        val feed = interactor.await()

        feed.trending.isFailure shouldBe true
        feed.popular.isFailure shouldBe true
        feed.trending.exceptionOrNull().shouldBeInstanceOf<CatalogError.ProviderUnavailable>()
        feed.popular.exceptionOrNull().shouldBeInstanceOf<CatalogError.ProviderUnavailable>()
        feed.isCompleteFailure shouldBe true
    }

    @Test
    fun `discover feed isolates failures between sections when trending fails`() = runTest {
        val fakeProvider = FakeDiscoveryProvider(
            trendingResult = Result.failure(CatalogError.NetworkError(Exception("Timeout"))),
            popularResult = Result.success(CatalogPage(listOf(CatalogItem("kitsu", "2", "Popular 1")), false)),
        )
        val interactor = GetDiscoverFeed(registry(discoveryProviders = listOf(fakeProvider)))

        val feed = interactor.await()

        feed.trending.isFailure shouldBe true
        feed.popular.isSuccess shouldBe true
        feed.isDegraded shouldBe true
        feed.isCompleteFailure shouldBe false
        feed.popular.getOrThrow().items.first().title shouldBe "Popular 1"
    }

    @Test
    fun `discover feed isolates failures between sections when popular fails`() = runTest {
        val fakeProvider = FakeDiscoveryProvider(
            trendingResult = Result.success(CatalogPage(listOf(CatalogItem("kitsu", "1", "Trending 1")), false)),
            popularResult = Result.failure(CatalogError.ProviderUnavailable("Popular backend down")),
        )
        val interactor = GetDiscoverFeed(registry(discoveryProviders = listOf(fakeProvider)))

        val feed = interactor()

        feed.trending.isSuccess shouldBe true
        feed.popular.isFailure shouldBe true
        feed.isDegraded shouldBe true
        feed.isCompleteFailure shouldBe false
        feed.trending.getOrThrow().items.first().title shouldBe "Trending 1"
    }

    @Test
    fun `discover feed reports complete failure when both sections fail`() = runTest {
        val fakeProvider = FakeDiscoveryProvider(
            trendingResult = Result.failure(CatalogError.ProviderUnavailable("Trending down")),
            popularResult = Result.failure(CatalogError.ProviderUnavailable("Popular down")),
        )
        val interactor = GetDiscoverFeed(registry(discoveryProviders = listOf(fakeProvider)))

        val feed = interactor.execute()

        feed.trending.isFailure shouldBe true
        feed.popular.isFailure shouldBe true
        feed.isDegraded shouldBe true
        feed.isCompleteFailure shouldBe true
    }

    @Test
    fun `discover feed isolates unhandled exceptions thrown by provider`() = runTest {
        val provider = object : DiscoveryProvider {
            override val integrationId = IntegrationId("kitsu")

            override suspend fun trending(offset: Int, limit: Int): Result<CatalogPage> =
                throw RuntimeException("Trending crashed")

            override suspend fun popular(offset: Int, limit: Int): Result<CatalogPage> =
                Result.success(CatalogPage(listOf(CatalogItem("kitsu", "2", "Popular Survives")), false))

            override suspend fun recentlyUpdated(offset: Int, limit: Int): Result<CatalogPage> =
                Result.success(CatalogPage(emptyList(), false))
        }
        val interactor = GetDiscoverFeed(registry(discoveryProviders = listOf(provider)))

        val feed = interactor.await()

        feed.trending.isFailure shouldBe true
        feed.trending.exceptionOrNull()?.message shouldBe "Trending crashed"
        feed.popular.isSuccess shouldBe true
        feed.popular.getOrThrow().items.first().title shouldBe "Popular Survives"
        feed.isDegraded shouldBe true
    }

    @Test
    fun `discover feed propagates cancellation when caller is cancelled`() = runTest {
        val provider = object : DiscoveryProvider {
            override val integrationId = IntegrationId("kitsu")

            override suspend fun trending(offset: Int, limit: Int): Result<CatalogPage> =
                throw CancellationException("Scope cancelled")

            override suspend fun popular(offset: Int, limit: Int): Result<CatalogPage> =
                Result.success(CatalogPage(listOf(CatalogItem("kitsu", "2", "Popular 1")), false))

            override suspend fun recentlyUpdated(offset: Int, limit: Int): Result<CatalogPage> =
                Result.success(CatalogPage(emptyList(), false))
        }
        val interactor = GetDiscoverFeed(registry(discoveryProviders = listOf(provider)))

        shouldThrow<CancellationException> {
            interactor.await()
        }
    }

    private fun registry(
        discoveryProviders: List<DiscoveryProvider> = emptyList(),
        ratingProviders: List<RatingsProvider> = emptyList(),
    ) = object : IntegrationRegistry {
        override fun searchProviders(): List<SearchProvider> = emptyList()
        override fun discoveryProviders(): List<DiscoveryProvider> = discoveryProviders
        override fun metadataProviders(): List<MetadataProvider> = emptyList()
        override fun isGlobalCapabilityActive(
            integrationId: IntegrationId,
            capability: IntegrationCapability,
        ): Boolean = integrationId.value == "tsuzuki" && capability == IntegrationCapability.RATINGS
        override fun chapterEvidenceProviders(): List<ChapterEvidenceProvider> = emptyList()
        override fun ratingsProviders(): List<RatingsProvider> = ratingProviders
        override fun trackingProviders(): List<TrackingProvider> = emptyList()
    }

    private class FakeRatingsProvider(
        id: String,
        private val ratingsByExternalId: Map<String, ExternalRating>,
    ) : RatingsProvider {
        override val integrationId = IntegrationId(id)

        override suspend fun ratings(externalId: String): Result<List<ExternalRating>> =
            Result.success(listOfNotNull(ratingsByExternalId[externalId]))
    }

    @Test
    fun `discovery rotates providers and keeps independent native IDs even when numbers coincide`() = runTest {
        fun source(id: String): DiscoveryProvider {
            val page = Result.success(CatalogPage((1..3).map { CatalogItem(id, "$it", "$id $it") }, false))
            return object : DiscoveryProvider by FakeDiscoveryProvider(page, page) {
                override val integrationId = IntegrationId(id)
            }
        }
        val providers = listOf(source("anilist"), source("kitsu"), source("mal"))
        val feed = GetDiscoverFeed(registry(providers)).awaitBase(4, 4)
        for (section in listOf(feed.trending, feed.popular)) {
            section.getOrThrow().items.map { it.provider } shouldBe listOf("anilist", "kitsu", "mal", "anilist")
            section.getOrThrow().hasNextPage shouldBe true
        }
    }

    private class FakeDiscoveryProvider(
        private val trendingResult: Result<CatalogPage>,
        private val popularResult: Result<CatalogPage>,
    ) : DiscoveryProvider {
        override val integrationId = IntegrationId("kitsu")
        var lastTrendingLimit: Int = 0
        var lastPopularLimit: Int = 0

        override suspend fun trending(offset: Int, limit: Int): Result<CatalogPage> {
            lastTrendingLimit = limit
            return trendingResult
        }

        override suspend fun popular(offset: Int, limit: Int): Result<CatalogPage> {
            lastPopularLimit = limit
            return popularResult
        }

        override suspend fun recentlyUpdated(offset: Int, limit: Int): Result<CatalogPage> =
            Result.success(CatalogPage(emptyList(), false))
    }
}
