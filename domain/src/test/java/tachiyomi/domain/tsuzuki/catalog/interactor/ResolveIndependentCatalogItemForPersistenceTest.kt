package tachiyomi.domain.tsuzuki.catalog.interactor

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.catalog.model.CatalogIdentityEvidence
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogMetadataEvidence
import tachiyomi.domain.tsuzuki.catalog.model.CatalogTitleEvidence
import tachiyomi.domain.tsuzuki.catalog.model.allowsPersistentCatalogContent
import tachiyomi.domain.tsuzuki.catalog.model.safeExternalIdsOrNull
import tachiyomi.domain.tsuzuki.integration.ChapterEvidenceProvider
import tachiyomi.domain.tsuzuki.integration.DiscoveryProvider
import tachiyomi.domain.tsuzuki.integration.IntegrationId
import tachiyomi.domain.tsuzuki.integration.IntegrationRegistry
import tachiyomi.domain.tsuzuki.integration.MetadataProvider
import tachiyomi.domain.tsuzuki.integration.RatingsProvider
import tachiyomi.domain.tsuzuki.integration.SearchProvider
import tachiyomi.domain.tsuzuki.integration.TrackingProvider
import tachiyomi.domain.tsuzuki.integration.UserListProvider
import tachiyomi.domain.tsuzuki.integration.model.IntegrationCapability

class ResolveIndependentCatalogItemForPersistenceTest {

    @Test
    fun `AniList idMal claim resolves only the exact independent MAL detail`() = runTest {
        val provider = FakeMetadataProvider("mal") { id ->
            CatalogItem(provider = "mal", providerId = id, title = "MAL-owned title")
        }
        val resolver = ResolveIndependentCatalogItemForPersistence(FakeRegistry(listOf(provider)))

        val result = resolver.execute(anilistItem())

        result.provider shouldBe "mal"
        result.providerId shouldBe "123"
        result.title shouldBe "MAL-owned title"
        result.allowsPersistentCatalogContent() shouldBe true
        result.safeExternalIdsOrNull() shouldBe emptyMap()
        provider.requestedIds shouldBe listOf("123")
    }

    @Test
    fun `AniList item without a published crosswalk never falls back to title search`() = runTest {
        val provider = FakeMetadataProvider("mal") { id ->
            CatalogItem(provider = "mal", providerId = id, title = "Could be a title match")
        }
        val resolver = ResolveIndependentCatalogItemForPersistence(FakeRegistry(listOf(provider)))

        val result = runCatching {
            resolver.execute(CatalogItem(provider = "anilist", providerId = "3", title = "No crosswalk"))
        }

        (result.exceptionOrNull() is IllegalStateException) shouldBe true
        provider.requestedIds shouldBe emptyList()
    }

    @Test
    fun `independent detail with conflicting AniList crosswalk is rejected`() = runTest {
        val provider = FakeMetadataProvider("mal") { id ->
            CatalogItem(
                provider = "mal",
                providerId = id,
                title = "MAL-owned title",
                externalIds = mapOf("anilist" to "999"),
                identityEvidence = listOf(CatalogIdentityEvidence("mal", id, "anilist", "999")),
            )
        }
        val resolver = ResolveIndependentCatalogItemForPersistence(FakeRegistry(listOf(provider)))

        val result = runCatching { resolver.execute(anilistItem()) }

        (result.exceptionOrNull() is IllegalStateException) shouldBe true
        provider.requestedIds shouldBe listOf("123")
    }

    @Test
    fun `independent materialization rejects contradictory publication evidence despite exact IDs`() = runTest {
        val source = anilistItem().copy(
            country = "JP",
            startDate = "2020",
            authors = listOf("Author"),
        )
        val detail = CatalogItem("mal", "123", "MAL-owned title")
        val incompatible = listOf(
            detail.copy(country = "KR"),
            detail.copy(startDate = "2021"),
            detail.copy(authors = listOf("Different author")),
        )
        for (row in incompatible) {
            val resolver = ResolveIndependentCatalogItemForPersistence(
                FakeRegistry(listOf(FakeMetadataProvider("mal") { row })),
            )
            (runCatching { resolver.execute(source) }.exceptionOrNull() is IllegalStateException) shouldBe true
        }

        val resolver = ResolveIndependentCatalogItemForPersistence(
            FakeRegistry(listOf(FakeMetadataProvider("mal") { detail.copy(country = "Japan") })),
        )
        resolver.execute(source).providerId shouldBe "123"
    }

    @Test
    fun `independent detail is discarded when integration settings change during acquisition`() = runTest {
        var fingerprint = "enabled"
        val provider = FakeMetadataProvider("mal") { id ->
            fingerprint = "disabled"
            CatalogItem("mal", id, "MAL-owned title")
        }
        val registry = object : IntegrationRegistry by FakeRegistry(listOf(provider)) {
            override fun configurationFingerprint(): String = fingerprint
        }
        val resolver = ResolveIndependentCatalogItemForPersistence(registry)

        (runCatching { resolver.execute(anilistItem()) }.exceptionOrNull() is CancellationException) shouldBe true
        provider.requestedIds shouldBe listOf("123")
    }

    @Test
    fun `mixed catalog metadata remains persistable with its source provenance`() = runTest {
        val provider = FakeMetadataProvider("mal") { id ->
            CatalogItem(provider = "mal", providerId = id, title = "Unexpected refetch")
        }
        val resolver = ResolveIndependentCatalogItemForPersistence(FakeRegistry(listOf(provider)))
        val mixed = CatalogItem(
            provider = "mal",
            providerId = "123",
            title = "Merged title",
            identityEvidence = listOf(CatalogIdentityEvidence("anilist", "3", "mal", "123")),
            titleEvidence = listOf(
                CatalogTitleEvidence("anilist", "3", "primary", "AniList title"),
                CatalogTitleEvidence("mal", "123", "primary", "MAL title"),
            ),
            metadataEvidence = listOf(
                CatalogMetadataEvidence("anilist", "3", CatalogItemFormat.MANGA, "JP"),
                CatalogMetadataEvidence("mal", "123", CatalogItemFormat.MANGA, "JP"),
            ),
        )

        resolver.execute(mixed) shouldBe mixed
        provider.requestedIds shouldBe emptyList()
        mixed.allowsPersistentCatalogContent() shouldBe true
    }

    @Test
    fun `native persistent catalog item bypasses all independent resolution`() = runTest {
        val provider = FakeMetadataProvider("mal") { id ->
            CatalogItem(provider = "mal", providerId = id, title = "Unexpected")
        }
        val item = CatalogItem(provider = "kitsu", providerId = "k1", title = "Already independent")
        val resolver = ResolveIndependentCatalogItemForPersistence(FakeRegistry(listOf(provider)))

        resolver.execute(item) shouldBe item
        provider.requestedIds shouldBe emptyList()
    }

    private fun anilistItem() = CatalogItem(
        provider = "anilist",
        providerId = "3",
        title = "AniList-owned title",
        titles = mapOf("en" to "AniList English title"),
        externalIds = mapOf("mal" to "123"),
        identityEvidence = listOf(CatalogIdentityEvidence("anilist", "3", "mal", "123")),
        titleEvidence = listOf(CatalogTitleEvidence("anilist", "3", "primary", "AniList-owned title")),
        metadataEvidence = listOf(
            CatalogMetadataEvidence("anilist", "3", CatalogItemFormat.MANGA, "JP"),
        ),
    )

    private class FakeMetadataProvider(
        provider: String,
        private val details: suspend (String) -> CatalogItem,
    ) : MetadataProvider {
        override val integrationId = IntegrationId(provider)
        val requestedIds = mutableListOf<String>()

        override suspend fun getDetails(externalId: String): Result<CatalogItem> {
            requestedIds += externalId
            return Result.success(details(externalId))
        }
    }

    private class FakeRegistry(
        private val providers: List<MetadataProvider>,
    ) : IntegrationRegistry {
        override fun searchProviders(): List<SearchProvider> = emptyList()
        override fun discoveryProviders(): List<DiscoveryProvider> = emptyList()
        override fun metadataProviders(): List<MetadataProvider> = providers
        override fun metadataProviders(capability: IntegrationCapability): List<MetadataProvider> =
            if (capability == IntegrationCapability.METADATA_BASIC) providers else emptyList()
        override fun chapterEvidenceProviders(): List<ChapterEvidenceProvider> = emptyList()
        override fun ratingsProviders(): List<RatingsProvider> = emptyList()
        override fun trackingProviders(): List<TrackingProvider> = emptyList()
        override fun userListProviders(): List<UserListProvider> = emptyList()
    }
}
