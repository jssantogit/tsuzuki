package tachiyomi.domain.tsuzuki.identity.v2

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPage
import tachiyomi.domain.tsuzuki.catalog.model.CatalogQuery
import tachiyomi.domain.tsuzuki.catalog.model.CatalogSort
import tachiyomi.domain.tsuzuki.integration.CatalogCreatorAliasEvidence
import tachiyomi.domain.tsuzuki.integration.ChapterEvidenceProvider
import tachiyomi.domain.tsuzuki.integration.CreatorAliasProvider
import tachiyomi.domain.tsuzuki.integration.DiscoveryProvider
import tachiyomi.domain.tsuzuki.integration.IntegrationId
import tachiyomi.domain.tsuzuki.integration.IntegrationRegistry
import tachiyomi.domain.tsuzuki.integration.MetadataProvider
import tachiyomi.domain.tsuzuki.integration.RatingsProvider
import tachiyomi.domain.tsuzuki.integration.SearchProvider
import tachiyomi.domain.tsuzuki.integration.TrackingProvider

class CanonicalV2SharedAcquisitionTest {
    private class Fake(private val id: String = "mal") : SearchProvider, CreatorAliasProvider {
        override val integrationId = IntegrationId(id)
        var searches = 0
        var details = 0
        var aliases = 0
        var fail = false
        var cancel = false
        val item = CatalogItem(id, "1", "Work", format = CatalogItemFormat.MANGA)

        override suspend fun search(query: CatalogQuery): Result<CatalogPage> {
            searches++
            if (cancel) throw CancellationException("test")
            if (fail) return Result.failure(IllegalStateException())
            return Result.success(CatalogPage(listOf(item), false, 1))
        }

        override suspend fun getDetails(externalId: String): Result<CatalogItem> {
            details++
            return Result.success(item)
        }

        override suspend fun creatorAliases(externalId: String): Result<List<CatalogCreatorAliasEvidence>> {
            aliases++
            return Result.success(emptyList())
        }
    }

    private fun registry(vararg sources: Fake) = object : IntegrationRegistry {
        override fun searchProviders(): List<SearchProvider> = sources.toList()
        override fun metadataProviders(): List<MetadataProvider> = sources.toList()
        override fun discoveryProviders(): List<DiscoveryProvider> = emptyList()
        override fun chapterEvidenceProviders(): List<ChapterEvidenceProvider> = emptyList()
        override fun ratingsProviders(): List<RatingsProvider> = emptyList()
        override fun trackingProviders(): List<TrackingProvider> = emptyList()
    }

    @Test
    fun `exact search keys share successes but different geometry remains independent`() = runTest {
        val fake = Fake()
        val session = SharedCatalogAcquisition.open(registry(fake))
        val source = session.searchProviders().single()
        val query = CatalogQuery(query = "Work")
        source.search(query)
        source.search(query)
        source.search(query.copy(limit = 25))
        source.search(query.copy(sort = CatalogSort.RELEVANCE))
        source.search(query.copy(offset = 20))
        fake.searches shouldBe 4
        session.report().searches shouldBe AcquisitionCounts(5, 1, 4, 0)
    }

    @Test
    fun `failure and cancellation are not cached as successful evidence`() = runTest {
        val fake = Fake()
        val session = SharedCatalogAcquisition.open(registry(fake))
        val source = session.searchProviders().single()
        val query = CatalogQuery(query = "Work")
        fake.fail = true
        source.search(query).isFailure shouldBe true
        fake.fail = false
        fake.cancel = true
        shouldThrow<CancellationException> { source.search(query) }
        fake.cancel = false
        source.search(query).isSuccess shouldBe true
        source.search(query).isSuccess shouldBe true
        fake.searches shouldBe 3
        session.report().searches shouldBe AcquisitionCounts(4, 1, 3, 2)
    }

    @Test
    fun `provider and operation boundaries survive cache reuse`() = runTest {
        val mal = Fake()
        val kitsu = Fake("kitsu")
        val session = SharedCatalogAcquisition.open(registry(mal, kitsu))
        for (provider in session.metadataProviders()) {
            provider.getDetails("1")
            provider.getDetails("1")
            (provider as CreatorAliasProvider).creatorAliases("1")
            provider.creatorAliases("1")
        }
        mal.details shouldBe 1
        kitsu.details shouldBe 1
        mal.aliases shouldBe 1
        kitsu.aliases shouldBe 1
        session.report().details shouldBe AcquisitionCounts(4, 2, 2, 0)
        session.report().aliases shouldBe AcquisitionCounts(4, 2, 2, 0)
    }

    @Test
    fun `session capacity never inflates actual upstream calls and new sessions start empty`() = runTest {
        val fake = Fake()
        val session = SharedCatalogAcquisition.open(registry(fake))
        val source = session.searchProviders().single()
        repeat(129) { index -> source.search(CatalogQuery(query = "Work $index")) }
        fake.searches shouldBe 128
        session.report().searches shouldBe AcquisitionCounts(129, 0, 128, 0, 1)
        source.search(CatalogQuery(query = "Work 0")).isSuccess shouldBe true
        val fresh = SharedCatalogAcquisition.open(registry(fake))
        fresh.searchProviders().single().search(CatalogQuery(query = "Work 0"))
        fake.searches shouldBe 129
    }

    @Test
    fun `paired capture retains distinct searches and shares exact details`() = runTest {
        val fake = Fake()
        val capture = CapturePairedCatalogEvidence(registry(fake)) { 10 }.execute("Work", CatalogItemFormat.MANGA)
        fake.searches shouldBe 2
        fake.details shouldBe 1
        capture.acquisition.searches shouldBe AcquisitionCounts(2, 0, 2, 0)
        capture.acquisition.details shouldBe AcquisitionCounts(2, 1, 1, 0)
        val replay = ReplayV1CatalogTape().execute(capture.v1, "Work", CatalogItemFormat.MANGA)
        replay.state shouldBe V1ReplayState.REPLAYED
        replay.status shouldBe "RESOLVED"
        val encoded = Json.encodeToString(PairedCatalogCapture.serializer(), capture)
        Json.decodeFromString<PairedCatalogCapture>(encoded) shouldBe capture
    }
}
