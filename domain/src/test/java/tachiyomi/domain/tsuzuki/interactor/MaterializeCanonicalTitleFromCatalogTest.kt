package tachiyomi.domain.tsuzuki.interactor

import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.catalog.interactor.ResolveIndependentCatalogItemForPersistence
import tachiyomi.domain.tsuzuki.catalog.model.CatalogIdentityEvidence
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogMetadataEvidence
import tachiyomi.domain.tsuzuki.catalog.model.CatalogTitleEvidence
import tachiyomi.domain.tsuzuki.catalog.model.mergeVerifiedNativeBibliographyMetadata
import tachiyomi.domain.tsuzuki.integration.ChapterEvidenceProvider
import tachiyomi.domain.tsuzuki.integration.DiscoveryProvider
import tachiyomi.domain.tsuzuki.integration.IntegrationId
import tachiyomi.domain.tsuzuki.integration.IntegrationRegistry
import tachiyomi.domain.tsuzuki.integration.MetadataProvider
import tachiyomi.domain.tsuzuki.integration.RatingsProvider
import tachiyomi.domain.tsuzuki.integration.SearchProvider
import tachiyomi.domain.tsuzuki.integration.TrackingProvider
import tachiyomi.domain.tsuzuki.integration.UserListProvider
import tachiyomi.domain.tsuzuki.library.model.TitleFormatObservation
import tachiyomi.domain.tsuzuki.metadata.ReportedChapterCount
import tachiyomi.domain.tsuzuki.metadata.repository.ReportedChapterCountRepository
import tachiyomi.domain.tsuzuki.model.CanonicalIdentityState
import tachiyomi.domain.tsuzuki.model.CanonicalTitle
import tachiyomi.domain.tsuzuki.model.ExternalIdentity
import tachiyomi.domain.tsuzuki.model.TitleNameObservation
import tachiyomi.domain.tsuzuki.repository.CanonicalTitleRepository
import tachiyomi.domain.tsuzuki.repository.TitleFormatObservationRepository
import tachiyomi.domain.tsuzuki.repository.TitleNameObservationRepository

class MaterializeCanonicalTitleFromCatalogTest {

    @Test
    fun `catalogItem title and provider identity are forwarded with UUID not providerId`() = runTest {
        val repository = FakeCanonicalTitleRepository()
        val materializeCanonicalTitle = MaterializeCanonicalTitle(
            repository = repository,
            idFactory = { "uuid-12345" },
            clock = { 5000L },
        )
        val interactor = MaterializeCanonicalTitleFromCatalog(materializeCanonicalTitle)

        val catalogItem = CatalogItem(
            provider = "kitsu",
            providerId = "999",
            title = "Vinland Saga",
        )

        val title = interactor.execute(catalogItem)

        title.id shouldBe "uuid-12345"
        title.id shouldNotBe catalogItem.providerId
        title.displayTitle shouldBe "Vinland Saga"
        title.identityState shouldBe CanonicalIdentityState.RESOLVED

        repository.identities.size shouldBe 1
        val identity = repository.identities.first()
        identity.canonicalTitleId shouldBe "uuid-12345"
        identity.provider shouldBe "kitsu"
        identity.externalId shouldBe "999"
        identity.verified shouldBe true
    }

    @Test
    fun `quarantined catalog item materializes only its native identity`() = runTest {
        val repository = FakeCanonicalTitleRepository()
        val materializer = MaterializeCanonicalTitle(
            repository = repository,
            idFactory = { "uuid-quarantine" },
            clock = { 5000L },
        )
        val interactor = MaterializeCanonicalTitleFromCatalog(materializer)
        val item = CatalogItem(
            provider = "kitsu",
            providerId = "fixture-k",
            title = "Fixture",
            externalIds = mapOf("mal" to "101", "bangumi" to "fixture-b"),
            hasIdentityConflict = true,
        )
        val title = interactor.execute(item)
        title.id shouldBe "uuid-quarantine"
        repository.identities.map { it.provider to it.externalId } shouldBe listOf("kitsu" to "fixture-k")
        interactor.execute(item).id shouldBe title.id
        repository.identities.size shouldBe 1
    }

    @Test
    fun `materializing a new manga chooses published romanized name without changing external identity`() = runTest {
        val repository = FakeCanonicalTitleRepository()
        val materializer = MaterializeCanonicalTitle(
            repository = repository,
            idFactory = { "uuid-romaji" },
            clock = { 5000L },
        )
        val title = MaterializeCanonicalTitleFromCatalog(materializer).execute(
            CatalogItem(
                provider = "kitsu",
                providerId = "123",
                title = "Attack on Titan",
                format = CatalogItemFormat.MANGA,
                titles = mapOf("en" to "Attack on Titan", "en_jp" to "Shingeki no Kyojin"),
            ),
        )
        title.displayTitle shouldBe "Shingeki no Kyojin"
        repository.identities.single().externalId shouldBe "123"
    }

    @Test
    fun `catalog materialization caches provider chapter count without synthesizing chapters`() = runTest {
        val repository = FakeCanonicalTitleRepository()
        val counts = FakeReportedChapterCountRepository()
        val materializeCanonicalTitle = MaterializeCanonicalTitle(
            repository = repository,
            idFactory = { "uuid-count" },
            clock = { 5000L },
        )
        val interactor = MaterializeCanonicalTitleFromCatalog(
            materializeCanonicalTitle = materializeCanonicalTitle,
            reportedChapterCountRepository = counts,
            clock = { 6000L },
        )

        interactor.execute(
            CatalogItem(
                provider = "kitsu",
                providerId = "999",
                title = "Boku no Hero Academia",
                chapterCount = 430,
            ),
        )

        counts.values.single() shouldBe ReportedChapterCount(
            canonicalTitleId = "uuid-count",
            provider = "kitsu",
            chapterCount = 430,
            updatedAt = 6000L,
        )
    }

    @Test
    fun `sparse search rows never erase a previously reported chapter count`() = runTest {
        val repository = FakeCanonicalTitleRepository()
        val counts = FakeReportedChapterCountRepository()
        var now = 6000L
        val interactor = MaterializeCanonicalTitleFromCatalog(
            materializeCanonicalTitle = MaterializeCanonicalTitle(
                repository = repository,
                idFactory = { "uuid-preserved-count" },
                clock = { 5000L },
            ),
            reportedChapterCountRepository = counts,
            clock = { now },
        )
        val base = CatalogItem("kitsu", "k1", "Example Work")
        interactor.execute(base)
        counts.values shouldBe emptyList()
        interactor.execute(base.copy(chapterCount = 120))
        val original = counts.values.single()
        original.chapterCount shouldBe 120
        now = 7000L
        interactor.execute(base)
        interactor.execute(base.copy(chapterCount = 0))
        counts.values.single() shouldBe original
        interactor.execute(base.copy(chapterCount = 121))
        counts.values.single().chapterCount shouldBe 121
        counts.values.single().updatedAt shouldBe 7000L
    }

    @Test
    fun `verified detail aliases and counts survive materialization without transferring mappings`() = runTest {
        val repository = FakeCanonicalTitleRepository()
        val counts = FakeReportedChapterCountRepository()
        val names = mutableListOf<TitleNameObservation>()
        val nameRepository = object : TitleNameObservationRepository {
            override suspend fun getByTitle(canonicalTitleId: String) =
                names.filter { it.canonicalTitleId == canonicalTitleId }

            override suspend fun upsert(observation: TitleNameObservation) {
                names += observation
            }
        }
        val interactor = MaterializeCanonicalTitleFromCatalog(
            materializeCanonicalTitle = MaterializeCanonicalTitle(
                repository = repository,
                idFactory = { "uuid-native-detail" },
                clock = { 5000L },
            ),
            reportedChapterCountRepository = counts,
            clock = { 6000L },
            titleNameObservationRepository = nameRepository,
        )
        val base = CatalogItem("kitsu", "k1", "Example Work", format = CatalogItemFormat.MANHWA)
        val detail = base.copy(
            titles = mapOf("ko" to "Native Alias"),
            chapterCount = 120,
            externalIds = mapOf("mal" to "m1"),
        )
        val enriched = requireNotNull(mergeVerifiedNativeBibliographyMetadata(base, detail))
        val title = interactor.execute(enriched)

        repository.identities.map { it.provider to it.externalId } shouldBe listOf("kitsu" to "k1")
        counts.values.single().chapterCount shouldBe 120
        names.single().canonicalTitleId shouldBe title.id
        names.single().provider shouldBe "kitsu"
        names.single().value shouldBe "Native Alias"
    }

    @Test
    fun `conflicting provenance cannot persist a foreign alias or external mapping`() = runTest {
        val repository = FakeCanonicalTitleRepository()
        val observations = mutableListOf<TitleNameObservation>()
        val names = object : TitleNameObservationRepository {
            override suspend fun getByTitle(canonicalTitleId: String) =
                observations.filter { it.canonicalTitleId == canonicalTitleId }

            override suspend fun upsert(observation: TitleNameObservation) {
                observations += observation
            }
        }
        val interactor = MaterializeCanonicalTitleFromCatalog(
            materializeCanonicalTitle = MaterializeCanonicalTitle(
                repository = repository,
                idFactory = { "uuid-native-only" },
                clock = { 5000L },
            ),
            reportedChapterCountRepository = null,
            clock = { 6000L },
            titleNameObservationRepository = names,
        )
        val item = CatalogItem(
            provider = "kitsu",
            providerId = "k1",
            title = "Native Work",
            format = CatalogItemFormat.MANHWA,
            titles = mapOf("en" to "Foreign Work", "source:anilist" to "Foreign Work"),
            externalIds = mapOf("mal" to "1"),
            identityEvidence = listOf(CatalogIdentityEvidence("kitsu", "k1", "mal", "9")),
            titleEvidence = listOf(
                CatalogTitleEvidence("kitsu", "k1", "primary", "Native Work"),
                CatalogTitleEvidence("kitsu", "k1", "ko", "Native Alias"),
                CatalogTitleEvidence("anilist", "9", "en", "Foreign Work"),
            ),
        )
        val title = interactor.execute(item)
        title.displayTitle shouldBe "Native Work"
        repository.identities.map { it.provider to it.externalId } shouldBe listOf("kitsu" to "k1")
        observations.map { it.value } shouldBe listOf("Native Alias")
    }

    @Test
    fun `repeated materialization of the same provider identity is idempotent`() = runTest {
        val repository = FakeCanonicalTitleRepository()
        val materializeCanonicalTitle = MaterializeCanonicalTitle(
            repository = repository,
            idFactory = { "uuid-first" },
            clock = { 5000L },
        )
        val interactor = MaterializeCanonicalTitleFromCatalog(materializeCanonicalTitle)

        val catalogItem = CatalogItem(
            provider = "kitsu",
            providerId = "999",
            title = "Vinland Saga",
        )

        val first = interactor.execute(catalogItem)
        val second = interactor.execute(catalogItem)

        first.id shouldBe "uuid-first"
        second.id shouldBe first.id
        repository.titles.size shouldBe 1
        repository.identities.size shouldBe 1
    }

    @Test
    fun `race and concurrent identity resolution converges via existing atomic foundation behavior`() = runTest {
        val winner = CanonicalTitle(
            id = "winner-id",
            displayTitle = "Vinland Saga",
            identityState = CanonicalIdentityState.RESOLVED,
            createdAt = 90L,
            updatedAt = 90L,
        )
        val repository = RacingCanonicalTitleRepository(winner)
        val materializeCanonicalTitle = MaterializeCanonicalTitle(
            repository = repository,
            idFactory = { "candidate-id" },
            clock = { 100L },
        )
        val interactor = MaterializeCanonicalTitleFromCatalog(materializeCanonicalTitle)

        val catalogItem = CatalogItem(
            provider = "kitsu",
            providerId = "999",
            title = "Vinland Saga",
        )

        val result = interactor.execute(catalogItem)

        result shouldBe winner
        repository.titles.keys shouldBe setOf("winner-id")
    }

    @Test
    fun `adapter delegates canonical persistence to existing materializer`() = runTest {
        val repository = FakeCanonicalTitleRepository()
        val materializeCanonicalTitle = MaterializeCanonicalTitle(
            repository = repository,
            idFactory = { "uuid-delegated" },
            clock = { 6000L },
        )
        val interactor = MaterializeCanonicalTitleFromCatalog(materializeCanonicalTitle)

        val result = interactor.execute(
            CatalogItem(
                provider = "kitsu",
                providerId = "321",
                title = "Monster",
            ),
        )

        result.id shouldBe "uuid-delegated"
        repository.titles.keys shouldBe setOf("uuid-delegated")
        repository.identities.single().externalId shouldBe "321"
    }

    @Test
    fun `harmonized identity provenance is materialized only when internally consistent`() = runTest {
        val repository = FakeCanonicalTitleRepository()
        val existing = CanonicalTitle(
            id = "mal-canonical",
            displayTitle = "One Piece",
            identityState = CanonicalIdentityState.RESOLVED,
            createdAt = 100L,
            updatedAt = 100L,
        )
        repository.insert(existing)
        repository.addExternalIdentity(ExternalIdentity(existing.id, "mal", "1", true, 100L))
        val interactor = MaterializeCanonicalTitleFromCatalog(
            MaterializeCanonicalTitle(repository, { "unused" }, { 200L }),
        )

        val result = interactor.execute(
            CatalogItem(
                provider = "mal",
                providerId = "1",
                title = "One Piece",
                identityEvidence = listOf(CatalogIdentityEvidence("kitsu", "2", "mal", "1")),
            ),
        )

        result.id shouldBe existing.id
        repository.identities.map { it.provider to it.externalId }.toSet() shouldBe
            setOf("mal" to "1", "kitsu" to "2")
    }

    @Test
    fun `harmonized materialization persists only native title and format evidence`() = runTest {
        val repository = FakeCanonicalTitleRepository()
        val names = FakeTitleNameObservationRepository()
        val formats = FakeTitleFormatObservationRepository()
        val materializer = MaterializeCanonicalTitle(
            repository = repository,
            idFactory = { "uuid-native-evidence" },
            clock = { 5000L },
        )
        val interactor = MaterializeCanonicalTitleFromCatalog(
            materializeCanonicalTitle = materializer,
            reportedChapterCountRepository = null,
            clock = { 6000L },
            titleFormatObservationRepository = formats,
            titleNameObservationRepository = names,
        )

        interactor.execute(
            CatalogItem(
                provider = "kitsu",
                providerId = "2",
                title = "Kitsu primary",
                titles = mapOf("en" to "Kitsu English", "source:mal" to "MAL alias"),
                format = CatalogItemFormat.MANGA,
                identityEvidence = listOf(CatalogIdentityEvidence("kitsu", "2", "mal", "1")),
                titleEvidence = listOf(
                    CatalogTitleEvidence("kitsu", "2", "primary", "Kitsu primary"),
                    CatalogTitleEvidence("kitsu", "2", "en", "Kitsu English"),
                    CatalogTitleEvidence("mal", "1", "primary", "MAL alias"),
                ),
                metadataEvidence = listOf(
                    CatalogMetadataEvidence("kitsu", "2", CatalogItemFormat.UNKNOWN, "KR"),
                    CatalogMetadataEvidence("mal", "1", CatalogItemFormat.MANGA, "JP"),
                ),
            ),
        )

        names.values.map { Triple(it.provider, it.sourceKey, it.value) } shouldBe listOf(
            Triple("kitsu", "en", "Kitsu English"),
        )
        formats.values shouldBe emptyList()
    }

    @Test
    fun `unsafe identity row does not persist unprovenanced title aliases`() = runTest {
        val repository = FakeCanonicalTitleRepository()
        val names = FakeTitleNameObservationRepository()
        val materializer = MaterializeCanonicalTitle(
            repository = repository,
            idFactory = { "uuid-unsafe-alias" },
            clock = { 5000L },
        )
        val interactor = MaterializeCanonicalTitleFromCatalog(
            materializeCanonicalTitle = materializer,
            reportedChapterCountRepository = null,
            clock = { 6000L },
            titleNameObservationRepository = names,
        )

        interactor.execute(
            CatalogItem(
                provider = "mal",
                providerId = "1",
                title = "Native MAL title",
                format = CatalogItemFormat.MANHWA,
                titles = mapOf("en" to "Unprovenanced foreign title"),
                externalIds = mapOf("mal" to "9"),
            ),
        )

        names.values shouldBe emptyList()
        repository.identities.map { it.provider to it.externalId } shouldBe listOf("mal" to "1")
    }

    @Test
    fun `legacy merged row without provenance materializes only its native identity`() = runTest {
        val repository = FakeCanonicalTitleRepository()
        val materializer = MaterializeCanonicalTitle(repository)
        val result = MaterializeCanonicalTitleFromCatalog(materializer).execute(
            CatalogItem(
                provider = "mal",
                providerId = "1",
                title = "Native MAL title",
                format = CatalogItemFormat.MANHWA,
                externalIds = mapOf("kitsu" to "2"),
                titles = mapOf("en" to "Foreign Kitsu title", "source:kitsu" to "Foreign Kitsu title"),
            ),
        )

        result.displayTitle shouldBe "Native MAL title"
        repository.identities.map { it.provider to it.externalId } shouldBe listOf("mal" to "1")
    }

    @Test
    fun `quarantined catalog row cannot attach any external identity`() = runTest {
        val repository = FakeCanonicalTitleRepository()
        val materializer = MaterializeCanonicalTitle(
            repository = repository,
            idFactory = { "quarantined-native" },
            clock = { 5000L },
        )
        val title = MaterializeCanonicalTitleFromCatalog(materializer).execute(
            CatalogItem(
                provider = "bangumi",
                providerId = "3",
                title = "Ambiguous work",
                externalIds = mapOf("mal" to "1", "kitsu" to "2"),
                hasIdentityConflict = true,
            ),
        )

        title.id shouldBe "quarantined-native"
        repository.identities.map { it.provider to it.externalId } shouldBe listOf("bangumi" to "3")
    }

    @Test
    fun legacyAniListObservationIsPreservedWhileIndependentDisplayTitleWins() = runTest {
        val repository = FakeCanonicalTitleRepository()
        val existing = CanonicalTitle(
            id = "legacy-title",
            displayTitle = "AniList title",
            identityState = CanonicalIdentityState.RESOLVED,
            createdAt = 100L,
            updatedAt = 100L,
        )
        repository.insert(existing)
        repository.addExternalIdentity(ExternalIdentity(existing.id, "mal", "1", true, 100L))
        val names = FakeTitleNameObservationRepository()
        names.values += TitleNameObservation(existing.id, "AniList", "primary", "AniList title", 100L)
        repository.nameEvidence = { names.values }
        val interactor = MaterializeCanonicalTitleFromCatalog(
            materializeCanonicalTitle = MaterializeCanonicalTitle(repository, { "unused" }, { 200L }),
            reportedChapterCountRepository = null,
            clock = { 300L },
            titleNameObservationRepository = names,
        )

        val result = interactor.execute(CatalogItem(provider = "mal", providerId = "1", title = "MAL title"))

        result.displayTitle shouldBe "MAL title"
        repository.titles.getValue(existing.id).displayTitle shouldBe "MAL title"
        names.values shouldBe listOf(
            TitleNameObservation(existing.id, "AniList", "primary", "AniList title", 100L),
        )
    }

    @Test
    fun independentTitleObservationProtectsExistingCanonicalDisplayName() = runTest {
        val repository = FakeCanonicalTitleRepository()
        val existing = CanonicalTitle(
            id = "preferred-title",
            displayTitle = "Preferred title",
            identityState = CanonicalIdentityState.RESOLVED,
            createdAt = 100L,
            updatedAt = 100L,
        )
        repository.insert(existing)
        repository.addExternalIdentity(ExternalIdentity(existing.id, "mal", "1", true, 100L))
        val names = FakeTitleNameObservationRepository()
        names.values += TitleNameObservation(existing.id, "AniList", "primary", "Preferred title", 100L)
        names.values += TitleNameObservation(existing.id, "kitsu", "primary", "Preferred title", 100L)
        repository.nameEvidence = { names.values }
        val interactor = MaterializeCanonicalTitleFromCatalog(
            materializeCanonicalTitle = MaterializeCanonicalTitle(repository, { "unused" }, { 200L }),
            reportedChapterCountRepository = null,
            clock = { 300L },
            titleNameObservationRepository = names,
        )

        val result = interactor.execute(CatalogItem(provider = "mal", providerId = "1", title = "MAL title"))

        result.displayTitle shouldBe "Preferred title"
        repository.titles.getValue(existing.id).displayTitle shouldBe "Preferred title"
        names.values.any { it.provider == "kitsu" && it.value == "Preferred title" } shouldBe true
    }

    @Test
    fun missingNameProvenanceDoesNotAuthorizeReplacingExistingTitle() = runTest {
        val repository = FakeCanonicalTitleRepository()
        val existing = CanonicalTitle(
            id = "existing-title",
            displayTitle = "Existing independent title",
            identityState = CanonicalIdentityState.RESOLVED,
            createdAt = 100L,
            updatedAt = 100L,
        )
        repository.insert(existing)
        repository.addExternalIdentity(ExternalIdentity(existing.id, "mal", "1", true, 100L))
        val names = FakeTitleNameObservationRepository()
        val interactor = MaterializeCanonicalTitleFromCatalog(
            materializeCanonicalTitle = MaterializeCanonicalTitle(repository, { "unused" }, { 200L }),
            reportedChapterCountRepository = null,
            clock = { 300L },
            titleNameObservationRepository = names,
        )

        val result = interactor.execute(CatalogItem(provider = "mal", providerId = "1", title = "New title"))

        result shouldBe existing
        repository.titles.getValue(existing.id) shouldBe existing
    }

    @Test
    fun `AniList needs independent Reader mapping and mixed metadata persists`() = runTest {
        val repository = FakeCanonicalTitleRepository()
        val names = FakeTitleNameObservationRepository()
        val formats = FakeTitleFormatObservationRepository()
        val counts = FakeReportedChapterCountRepository()
        val interactor = MaterializeCanonicalTitleFromCatalog(
            materializeCanonicalTitle = MaterializeCanonicalTitle(repository),
            reportedChapterCountRepository = counts,
            clock = { 6000L },
            titleFormatObservationRepository = formats,
            titleNameObservationRepository = names,
        )
        val item = CatalogItem("anilist", "3", "Synthetic title", chapterCount = 42)
        val mixed = CatalogItem(
            provider = "mal",
            providerId = "1",
            title = "Independent title",
            chapterCount = 42,
            identityEvidence = listOf(CatalogIdentityEvidence("anilist", "3", "mal", "1")),
        )

        (runCatching { interactor.execute(item) }.exceptionOrNull() is IllegalArgumentException) shouldBe true
        repository.titles.size shouldBe 0
        repository.identities shouldBe emptyList()

        val result = interactor.execute(mixed)

        result.displayTitle shouldBe "Independent title"
        repository.identities.map { it.provider to it.externalId }.toSet() shouldBe
            setOf("mal" to "1", "anilist" to "3")
        counts.values.single().provider shouldBe "mal"
        counts.values.single().chapterCount shouldBe 42
        names.values shouldBe emptyList()
        formats.values shouldBe emptyList()
    }

    @Test
    fun `opening an AniList row resolves an independent anchor before materialization`() = runTest {
        val repository = FakeCanonicalTitleRepository()
        val requestedIds = mutableListOf<String>()
        val malProvider = object : MetadataProvider {
            override val integrationId = IntegrationId("mal")

            override suspend fun getDetails(externalId: String): Result<CatalogItem> {
                requestedIds += externalId
                return Result.success(CatalogItem("mal", externalId, "Verified independent title"))
            }
        }
        val registry = object : IntegrationRegistry {
            override fun searchProviders(): List<SearchProvider> = emptyList()
            override fun discoveryProviders(): List<DiscoveryProvider> = emptyList()
            override fun metadataProviders(): List<MetadataProvider> = listOf(malProvider)
            override fun chapterEvidenceProviders(): List<ChapterEvidenceProvider> = emptyList()
            override fun ratingsProviders(): List<RatingsProvider> = emptyList()
            override fun trackingProviders(): List<TrackingProvider> = emptyList()
            override fun userListProviders(): List<UserListProvider> = emptyList()
        }
        val interactor = MaterializeCanonicalTitleFromCatalog(
            materializeCanonicalTitle = MaterializeCanonicalTitle(repository),
            reportedChapterCountRepository = null,
            clock = { 6000L },
            resolveIndependentCatalogItemForPersistence = ResolveIndependentCatalogItemForPersistence(registry),
        )
        val item = CatalogItem(
            provider = "anilist",
            providerId = "3",
            title = "AniList title",
            externalIds = mapOf("mal" to "123"),
            identityEvidence = listOf(CatalogIdentityEvidence("anilist", "3", "mal", "123")),
        )

        val title = interactor.execute(item)

        title.displayTitle shouldBe "Verified independent title"
        requestedIds shouldBe listOf("123")
        repository.identities.map { it.provider to it.externalId } shouldBe listOf("mal" to "123")

        val unlinked = item.copy(providerId = "4", externalIds = emptyMap(), identityEvidence = emptyList())
        (runCatching { interactor.execute(unlinked) }.exceptionOrNull() is IllegalStateException) shouldBe true
        repository.titles.size shouldBe 1
        requestedIds shouldBe listOf("123")
    }

    private class FakeReportedChapterCountRepository : ReportedChapterCountRepository {
        val values = mutableListOf<ReportedChapterCount>()

        override suspend fun getByTitle(canonicalTitleId: String): List<ReportedChapterCount> =
            values.filter { it.canonicalTitleId == canonicalTitleId }

        override suspend fun upsert(value: ReportedChapterCount) {
            values.removeAll { it.canonicalTitleId == value.canonicalTitleId && it.provider == value.provider }
            values += value
        }
    }

    private class RacingCanonicalTitleRepository(
        private val winner: CanonicalTitle,
    ) : CanonicalTitleRepository {
        val titles = mutableMapOf(winner.id to winner)
        private var firstLookup = true

        override suspend fun getById(id: String): CanonicalTitle? = titles[id]

        override fun getByIdAsFlow(id: String): Flow<CanonicalTitle?> = MutableStateFlow(titles[id])

        override suspend fun getByExternalIdentity(provider: String, externalId: String): CanonicalTitle? {
            if (firstLookup) {
                firstLookup = false
                return null
            }
            return winner
        }

        override suspend fun getOrCreateByExternalIdentity(
            title: CanonicalTitle,
            identity: ExternalIdentity,
        ): CanonicalTitle = winner

        override suspend fun insert(title: CanonicalTitle) {
            titles[title.id] = title
        }

        override suspend fun addExternalIdentity(identity: ExternalIdentity) {
            error("Catalog materialization must use the atomic repository operation")
        }
    }

    private class FakeTitleNameObservationRepository : TitleNameObservationRepository {
        val values = mutableListOf<TitleNameObservation>()

        override suspend fun getByTitle(canonicalTitleId: String): List<TitleNameObservation> =
            values.filter { it.canonicalTitleId == canonicalTitleId }

        override suspend fun upsert(observation: TitleNameObservation) {
            values.removeAll {
                it.canonicalTitleId == observation.canonicalTitleId &&
                    it.provider == observation.provider &&
                    it.sourceKey == observation.sourceKey
            }
            values += observation
        }
    }

    private class FakeTitleFormatObservationRepository : TitleFormatObservationRepository {
        private val state = MutableStateFlow<List<TitleFormatObservation>>(emptyList())
        val values: List<TitleFormatObservation> get() = state.value

        override fun observeAll(): Flow<List<TitleFormatObservation>> = state

        override suspend fun upsert(observation: TitleFormatObservation) {
            state.value = state.value.filterNot {
                it.canonicalTitleId == observation.canonicalTitleId && it.provider == observation.provider
            } + observation
        }
    }

    private class FakeCanonicalTitleRepository : CanonicalTitleRepository {
        val titles = mutableMapOf<String, CanonicalTitle>()
        val identities = mutableListOf<ExternalIdentity>()
        var nameEvidence: () -> List<TitleNameObservation> = { emptyList() }
        private val flow = MutableStateFlow<CanonicalTitle?>(null)

        override suspend fun getById(id: String): CanonicalTitle? = titles[id]

        override fun getByIdAsFlow(id: String): Flow<CanonicalTitle?> = flow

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
            insert(title)
            addExternalIdentity(identity)
            return title
        }

        override suspend fun insert(title: CanonicalTitle) {
            titles[title.id] = title
            flow.value = title
        }

        override suspend fun getExternalIdentities(canonicalTitleId: String): List<ExternalIdentity> =
            identities.filter { it.canonicalTitleId == canonicalTitleId }

        override suspend fun replaceLegacyAniListDisplayTitleIfUnchanged(
            canonicalTitleId: String,
            expectedDisplayTitle: String,
            newDisplayTitle: String,
            updatedAt: Long,
        ): Boolean {
            val current = titles[canonicalTitleId] ?: return false
            if (current.displayTitle != expectedDisplayTitle) return false
            val matching = nameEvidence().filter {
                it.canonicalTitleId == canonicalTitleId &&
                    it.value.trim().equals(expectedDisplayTitle.trim(), ignoreCase = true)
            }
            if (
                matching.none { it.provider.equals("anilist", ignoreCase = true) } ||
                matching.any { !it.provider.equals("anilist", ignoreCase = true) }
            ) {
                return false
            }
            val updated = current.copy(displayTitle = newDisplayTitle, updatedAt = updatedAt)
            titles[canonicalTitleId] = updated
            flow.value = updated
            return true
        }

        override suspend fun addExternalIdentity(identity: ExternalIdentity) {
            identities += identity
        }
    }
}
