package tachiyomi.domain.tsuzuki.library.interactor

import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.catalog.interactor.ResolveIndependentCatalogItemForPersistence
import tachiyomi.domain.tsuzuki.catalog.interactor.SearchDuplicateEvidence
import tachiyomi.domain.tsuzuki.catalog.model.CatalogIdentityEvidence
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.SearchCreatorAliasGroup
import tachiyomi.domain.tsuzuki.integration.ChapterEvidenceProvider
import tachiyomi.domain.tsuzuki.integration.CreatorCreditRole
import tachiyomi.domain.tsuzuki.integration.DiscoveryProvider
import tachiyomi.domain.tsuzuki.integration.IntegrationId
import tachiyomi.domain.tsuzuki.integration.IntegrationRegistry
import tachiyomi.domain.tsuzuki.integration.MetadataProvider
import tachiyomi.domain.tsuzuki.integration.RatingsProvider
import tachiyomi.domain.tsuzuki.integration.SearchProvider
import tachiyomi.domain.tsuzuki.integration.TrackingProvider
import tachiyomi.domain.tsuzuki.integration.UserListProvider
import tachiyomi.domain.tsuzuki.integration.model.IntegrationCapability
import tachiyomi.domain.tsuzuki.interactor.MaterializeCanonicalTitle
import tachiyomi.domain.tsuzuki.interactor.MaterializeCanonicalTitleFromCatalog
import tachiyomi.domain.tsuzuki.library.model.CanonicalLibraryItem
import tachiyomi.domain.tsuzuki.model.CanonicalIdentityState
import tachiyomi.domain.tsuzuki.model.CanonicalLibraryEntry
import tachiyomi.domain.tsuzuki.model.CanonicalTitle
import tachiyomi.domain.tsuzuki.model.ExternalIdentity
import tachiyomi.domain.tsuzuki.model.LibraryStatus
import tachiyomi.domain.tsuzuki.repository.CanonicalLibraryRepository
import tachiyomi.domain.tsuzuki.repository.CanonicalTitleRepository

class AddCatalogItemToLibraryTest {

    @Test
    fun `catalog item materializes through the existing canonical path before membership is written`() = runTest {
        val titleRepository = FakeCanonicalTitleRepository()
        val libraryRepository = FakeCanonicalLibraryRepository()
        val materializeCanonicalTitle = MaterializeCanonicalTitle(
            repository = titleRepository,
            idFactory = { "canonical-123" },
            clock = { 1000L },
        )
        val materializeFromCatalog = MaterializeCanonicalTitleFromCatalog(materializeCanonicalTitle)
        val interactor = AddCatalogItemToLibrary(
            materializeCanonicalTitleFromCatalog = materializeFromCatalog,
            canonicalLibraryRepository = libraryRepository,
            clock = { 1000L },
        )

        val catalogItem = CatalogItem(
            provider = "kitsu",
            providerId = "kitsu-456",
            title = "Attack on Titan",
        )

        val result = interactor.execute(catalogItem)

        // Title was materialized via canonical path
        result.title.id shouldBe "canonical-123"
        result.title.displayTitle shouldBe "Attack on Titan"
        titleRepository.titles["canonical-123"] shouldNotBe null

        // Library entry is created
        result.entry.canonicalTitleId shouldBe "canonical-123"
        result.entry.status shouldBe LibraryStatus.PLANNING
        result.entry.favorite shouldBe true
        result.entry.addedAt shouldBe 1000L
        libraryRepository.get("canonical-123") shouldBe result.entry
    }

    @Test
    fun `provider ID is not the canonical ID`() = runTest {
        val titleRepository = FakeCanonicalTitleRepository()
        val libraryRepository = FakeCanonicalLibraryRepository()
        val materializeCanonicalTitle = MaterializeCanonicalTitle(
            repository = titleRepository,
            idFactory = { "uuid-not-provider-id" },
            clock = { 2000L },
        )
        val materializeFromCatalog = MaterializeCanonicalTitleFromCatalog(materializeCanonicalTitle)
        val interactor = AddCatalogItemToLibrary(
            materializeCanonicalTitleFromCatalog = materializeFromCatalog,
            canonicalLibraryRepository = libraryRepository,
            clock = { 2000L },
        )

        val catalogItem = CatalogItem(
            provider = "kitsu",
            providerId = "provider-id-999",
            title = "Berserk",
        )

        val result = interactor.execute(catalogItem)

        result.title.id shouldNotBe "provider-id-999"
        result.entry.canonicalTitleId shouldNotBe "provider-id-999"
        result.title.id shouldBe "uuid-not-provider-id"
        result.entry.canonicalTitleId shouldBe "uuid-not-provider-id"
    }

    @Test
    fun `default status is PLANNING and custom status is respected`() = runTest {
        val titleRepository = FakeCanonicalTitleRepository()
        val libraryRepository = FakeCanonicalLibraryRepository()
        val materializeCanonicalTitle = MaterializeCanonicalTitle(
            repository = titleRepository,
            idFactory = { "title-${System.nanoTime()}" },
            clock = { 3000L },
        )
        val materializeFromCatalog = MaterializeCanonicalTitleFromCatalog(materializeCanonicalTitle)
        val interactor = AddCatalogItemToLibrary(
            materializeCanonicalTitleFromCatalog = materializeFromCatalog,
            canonicalLibraryRepository = libraryRepository,
            clock = { 3000L },
        )

        val defaultItem = CatalogItem(
            provider = "kitsu",
            providerId = "item-1",
            title = "Default Title",
        )
        val defaultResult = interactor.execute(defaultItem)
        defaultResult.entry.status shouldBe LibraryStatus.PLANNING

        val readingItem = CatalogItem(
            provider = "kitsu",
            providerId = "item-2",
            title = "Reading Title",
        )
        val readingResult = interactor.execute(readingItem, status = LibraryStatus.READING)
        readingResult.entry.status shouldBe LibraryStatus.READING
    }

    @Test
    fun `adding the same catalog identity twice is idempotent and preserves original addedAt and status`() = runTest {
        val titleRepository = FakeCanonicalTitleRepository()
        val libraryRepository = FakeCanonicalLibraryRepository()
        var currentClock = 1000L
        val materializeCanonicalTitle = MaterializeCanonicalTitle(
            repository = titleRepository,
            idFactory = { "uuid-first" },
            clock = { currentClock },
        )
        val materializeFromCatalog = MaterializeCanonicalTitleFromCatalog(materializeCanonicalTitle)
        val interactor = AddCatalogItemToLibrary(
            materializeCanonicalTitleFromCatalog = materializeFromCatalog,
            canonicalLibraryRepository = libraryRepository,
            clock = { currentClock },
        )

        val catalogItem = CatalogItem(
            provider = "kitsu",
            providerId = "item-same",
            title = "Monster",
        )

        val first = interactor.execute(catalogItem, status = LibraryStatus.READING)
        first.entry.addedAt shouldBe 1000L
        first.entry.status shouldBe LibraryStatus.READING

        // Advance clock and attempt second add with different status
        currentClock = 5000L
        val second = interactor.execute(catalogItem, status = LibraryStatus.COMPLETED)

        second.title.id shouldBe first.title.id
        second.entry.addedAt shouldBe 1000L
        second.entry.status shouldBe LibraryStatus.READING
        libraryRepository.entries.size shouldBe 1
    }

    @Test
    fun `adding to Library requires no reading-source repository`() = runTest {
        val titleRepository = FakeCanonicalTitleRepository()
        val libraryRepository = FakeCanonicalLibraryRepository()
        val materializeCanonicalTitle = MaterializeCanonicalTitle(
            repository = titleRepository,
            idFactory = { "canonical-sourceless" },
            clock = { 5000L },
        )
        val materializeFromCatalog = MaterializeCanonicalTitleFromCatalog(materializeCanonicalTitle)
        val interactor = AddCatalogItemToLibrary(
            materializeCanonicalTitleFromCatalog = materializeFromCatalog,
            canonicalLibraryRepository = libraryRepository,
            clock = { 5000L },
        )

        val catalogItem = CatalogItem(
            provider = "kitsu",
            providerId = "kitsu-no-source",
            title = "No Source Title",
        )

        val result = interactor.execute(catalogItem)

        result.title.id shouldBe "canonical-sourceless"
        result.entry.canonicalTitleId shouldBe "canonical-sourceless"
        result.entry.status shouldBe LibraryStatus.PLANNING
        libraryRepository.get("canonical-sourceless") shouldBe result.entry
    }

    @Test
    fun `AniList catalog identity still requires independent reading source mapping`() = runTest {
        val titles = FakeCanonicalTitleRepository()
        val library = FakeCanonicalLibraryRepository()
        val interactor = AddCatalogItemToLibrary(
            materializeCanonicalTitleFromCatalog = MaterializeCanonicalTitleFromCatalog(
                MaterializeCanonicalTitle(titles),
            ),
            canonicalLibraryRepository = library,
            clock = { 1000L },
        )

        val item = CatalogItem("anilist", "3", "Synthetic preview")
        (runCatching { interactor.execute(item) }.exceptionOrNull() is IllegalArgumentException) shouldBe true
        titles.titles.size shouldBe 0
        titles.identities shouldBe emptyList()
        library.entries.size shouldBe 0
    }

    @Test
    fun `AniList preview is added only after independent MAL details are fetched and materialized`() = runTest {
        val titleRepository = FakeCanonicalTitleRepository()
        val libraryRepository = FakeCanonicalLibraryRepository()
        val provider = object : MetadataProvider {
            override val integrationId = IntegrationId("mal")
            var requestedId: String? = null
            override suspend fun getDetails(externalId: String): Result<CatalogItem> {
                requestedId = externalId
                return Result.success(CatalogItem("mal", externalId, "MAL verified title"))
            }
        }
        val registry = object : IntegrationRegistry {
            override fun searchProviders(): List<SearchProvider> = emptyList()
            override fun discoveryProviders(): List<DiscoveryProvider> = emptyList()
            override fun metadataProviders(): List<MetadataProvider> = listOf(provider)
            override fun metadataProviders(capability: IntegrationCapability): List<MetadataProvider> =
                if (capability == IntegrationCapability.METADATA_BASIC) listOf(provider) else emptyList()
            override fun chapterEvidenceProviders(): List<ChapterEvidenceProvider> = emptyList()
            override fun ratingsProviders(): List<RatingsProvider> = emptyList()
            override fun trackingProviders(): List<TrackingProvider> = emptyList()
            override fun userListProviders(): List<UserListProvider> = emptyList()
        }
        val resolver = ResolveIndependentCatalogItemForPersistence(registry)
        val interactor = AddCatalogItemToLibrary(
            materializeCanonicalTitleFromCatalog = MaterializeCanonicalTitleFromCatalog(
                MaterializeCanonicalTitle(titleRepository, { "canonical-independent" }, { 900L }),
            ),
            canonicalLibraryRepository = libraryRepository,
            clock = { 1000L },
            resolveIndependentCatalogItemForPersistence = resolver,
        )
        val source = CatalogItem(
            provider = "anilist",
            providerId = "3",
            title = "AniList-owned title",
            externalIds = mapOf("mal" to "123"),
            identityEvidence = listOf(CatalogIdentityEvidence("anilist", "3", "mal", "123")),
        )

        val result = interactor.execute(source)

        provider.requestedId shouldBe "123"
        result.title.displayTitle shouldBe "MAL verified title"
        titleRepository.identities.map { it.provider to it.externalId } shouldBe listOf("mal" to "123")
        libraryRepository.get("canonical-independent") shouldBe result.entry
    }

    @Test
    fun `library materialization reuses matching current-search details only while provider is enabled`() = runTest {
        val titleRepository = FakeCanonicalTitleRepository()
        val libraryRepository = FakeCanonicalLibraryRepository()
        var requestedId: String? = null
        val provider = object : MetadataProvider {
            override val integrationId = IntegrationId("mal")
            override suspend fun getDetails(externalId: String): Result<CatalogItem> {
                requestedId = externalId
                return Result.success(CatalogItem("mal", externalId, "Unexpected refetch"))
            }
        }
        val registry = object : IntegrationRegistry {
            override fun configurationFingerprint() = "search-settings"
            override fun searchProviders(): List<SearchProvider> = emptyList()
            override fun discoveryProviders(): List<DiscoveryProvider> = emptyList()
            override fun metadataProviders(): List<MetadataProvider> = listOf(provider)
            override fun metadataProviders(capability: IntegrationCapability): List<MetadataProvider> =
                if (capability == IntegrationCapability.METADATA_BASIC) listOf(provider) else emptyList()
            override fun chapterEvidenceProviders(): List<ChapterEvidenceProvider> = emptyList()
            override fun ratingsProviders(): List<RatingsProvider> = emptyList()
            override fun trackingProviders(): List<TrackingProvider> = emptyList()
        }
        val interactor = AddCatalogItemToLibrary(
            materializeCanonicalTitleFromCatalog = MaterializeCanonicalTitleFromCatalog(
                MaterializeCanonicalTitle(titleRepository, { "canonical-from-search" }, { 900L }),
            ),
            canonicalLibraryRepository = libraryRepository,
            clock = { 1000L },
            resolveIndependentCatalogItemForPersistence = ResolveIndependentCatalogItemForPersistence(registry),
        )
        val source = CatalogItem(
            provider = "anilist",
            providerId = "3",
            title = "Hikaru ga Shinda Natsu",
            format = CatalogItemFormat.MANGA,
            authors = listOf("Mokmok Len"),
            externalIds = mapOf("mal" to "123"),
            identityEvidence = listOf(CatalogIdentityEvidence("anilist", "3", "mal", "123")),
        )
        val searchDetail = CatalogItem(
            provider = "mal",
            providerId = "123",
            title = "Hikaru ga Shinda Natsu",
            format = CatalogItemFormat.MANGA,
            authors = listOf("Mokumokuren"),
            externalIds = mapOf("anilist" to "3"),
        )
        val evidence = SearchDuplicateEvidence(
            details = mapOf(("mal" to "123") to searchDetail),
            creatorAliases = mapOf(
                ("anilist" to "3") to listOf(
                    SearchCreatorAliasGroup(CreatorCreditRole.AUTHOR, setOf("Mokmok Len", "Mokumokuren")),
                ),
            ),
            configurationFingerprint = "search-settings",
        )

        val result = interactor.execute(source, searchEvidence = evidence)

        requestedId shouldBe null
        result.title.id shouldBe "canonical-from-search"
        titleRepository.identities.map { it.provider to it.externalId } shouldBe listOf("mal" to "123")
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
