package tachiyomi.domain.tsuzuki.integration.interactor

import io.kotest.matchers.shouldBe
import io.mockk.mockk
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.catalog.model.CatalogIdentityEvidence
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPage
import tachiyomi.domain.tsuzuki.catalog.model.CatalogQuery
import tachiyomi.domain.tsuzuki.catalog.model.CatalogScore
import tachiyomi.domain.tsuzuki.chapter.evidence.ChapterEvidence
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttribute
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttributeValue
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticEventName
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticOutcome
import tachiyomi.domain.tsuzuki.diagnostics.NoOpStructuredDiagnosticRecorder
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticEvent
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticRecorder
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticSanitizer
import tachiyomi.domain.tsuzuki.integration.ChapterEvidenceProvider
import tachiyomi.domain.tsuzuki.integration.DiscoveryProvider
import tachiyomi.domain.tsuzuki.integration.IntegrationId
import tachiyomi.domain.tsuzuki.integration.IntegrationRegistry
import tachiyomi.domain.tsuzuki.integration.MetadataProvider
import tachiyomi.domain.tsuzuki.integration.RatingsProvider
import tachiyomi.domain.tsuzuki.integration.SearchProvider
import tachiyomi.domain.tsuzuki.integration.TrackingProvider
import tachiyomi.domain.tsuzuki.integration.model.CapabilityPolicy
import tachiyomi.domain.tsuzuki.integration.model.CatalogRatingMatch
import tachiyomi.domain.tsuzuki.integration.model.ExternalRating
import tachiyomi.domain.tsuzuki.integration.model.IntegrationCapability
import tachiyomi.domain.tsuzuki.integration.model.IntegrationCategory
import tachiyomi.domain.tsuzuki.integration.model.IntegrationManifest
import tachiyomi.domain.tsuzuki.integration.model.IntegrationPolicy
import tachiyomi.domain.tsuzuki.integration.model.RatingIdentityEvidence
import tachiyomi.domain.tsuzuki.integration.model.ResolvedMetadata
import tachiyomi.domain.tsuzuki.model.CanonicalTitle
import tachiyomi.domain.tsuzuki.model.ExternalIdentity
import tachiyomi.domain.tsuzuki.repository.CanonicalTitleRepository

class ResolveCanonicalMetadataTest {

    @Test
    fun `reading identity preserves verified staff without waiting for ratings or stalled detail`() = runTest {
        val repository = FakeCanonicalTitleRepository(
            identities = listOf(identity("kitsu", "k1"), identity("mal", "m1")),
        )
        val stalled = object : MetadataProvider {
            override val integrationId = IntegrationId("kitsu")

            override suspend fun getDetails(externalId: String): Result<CatalogItem> {
                delay(60_000)
                error("Stalled detail must not finish")
            }
        }
        val mal = FakeMetadataProvider(
            "mal",
            CatalogItem("mal", "m1", "Verified title", authors = listOf("Verified writer")),
        )
        val ratingProvider = object : RatingsProvider {
            override val integrationId = IntegrationId("rating")

            override suspend fun ratings(externalId: String): Result<List<ExternalRating>> =
                error("Reading identity must never request ratings")

            override suspend fun ratingFor(item: CatalogItem): Result<CatalogRatingMatch?> =
                error("Reading identity must never enrich ratings")
        }
        val resolved = ResolveCanonicalMetadata(
            repository,
            FakeRegistry(listOf(stalled, mal), ratingProviders = listOf(ratingProvider)),
            mockk(relaxed = true),
            NoOpStructuredDiagnosticRecorder,
        ).resolveReadingIdentity(TITLE_ID).getOrThrow()

        resolved.authors?.value shouldBe listOf("Verified writer")
        resolved.authors?.externalId shouldBe "m1"
        resolved.ratings shouldBe emptyList()
        resolved.tsuzukiRating shouldBe null
        resolved.synopsis shouldBe null
    }

    @Test
    fun `reading staff does not trust historical MangaUpdates decimal crosswalk without current evidence`() = runTest {
        suspend fun resolve(
            kitsuMapping: Map<String, String>,
            includeKitsu: Boolean = true,
            muTitle: String = "Verified title",
            muDate: String = "2024",
            kitsuAuthors: List<String> = emptyList(),
            reverseMapping: Map<String, String> = emptyMap(),
            recorder: StructuredDiagnosticRecorder = NoOpStructuredDiagnosticRecorder,
            kitsuDate: String = "2024",
            kitsuChapters: Int? = null,
            muChapters: Int? = null,
        ): ResolvedMetadata {
            val repository = FakeCanonicalTitleRepository(
                identities = listOf(identity("kitsu", "40740"), identity("mangaupdates", "145982")),
            )
            val kitsu = FakeMetadataProvider(
                "kitsu",
                CatalogItem(
                    "kitsu",
                    "40740",
                    "Verified title",
                    authors = kitsuAuthors,
                    format = CatalogItemFormat.MANHUA,
                    startDate = kitsuDate,
                    chapterCount = kitsuChapters,
                    externalIds = kitsuMapping,
                ),
            )
            val mu = FakeMetadataProvider(
                "mangaupdates",
                CatalogItem(
                    "mangaupdates",
                    "145982",
                    muTitle,
                    authors = listOf("MU writer"),
                    format = CatalogItemFormat.MANHUA,
                    startDate = muDate,
                    chapterCount = muChapters,
                    externalIds = reverseMapping,
                ),
            )
            return ResolveCanonicalMetadata(
                repository,
                FakeRegistry(if (includeKitsu) listOf(kitsu, mu) else listOf(mu)),
                mockk(relaxed = true),
                recorder,
            ).resolveReadingIdentity(TITLE_ID).getOrThrow()
        }

        val kitsuCredit = listOf("Kitsu writer")
        resolve(emptyMap(), kitsuAuthors = kitsuCredit).authors?.value shouldBe kitsuCredit
        resolve(emptyMap(), includeKitsu = false).authors shouldBe null
        val mapping = mapOf("mangaupdates" to "145982")
        resolve(mapping).authors?.value shouldBe listOf("MU writer")
        resolve(mapping, muTitle = "Other title", kitsuAuthors = kitsuCredit).authors?.value shouldBe kitsuCredit
        resolve(mapping, muTitle = "Verified title Extras", kitsuAuthors = kitsuCredit).authors?.value shouldBe
            kitsuCredit
        resolve(mapping, muDate = "2020", kitsuAuthors = kitsuCredit).authors?.value shouldBe kitsuCredit
        resolve(mapping, kitsuAuthors = kitsuCredit).authors?.value shouldBe kitsuCredit
        resolve(mapping, kitsuAuthors = listOf("MU writer")).authors?.providerId?.value shouldBe "mangaupdates"
        val reverse = mapOf("kitsu" to "40740")
        resolve(emptyMap(), reverseMapping = reverse).authors?.value shouldBe listOf("MU writer")
        resolve(emptyMap(), includeKitsu = false, reverseMapping = reverse).authors shouldBe null

        val adjacent = resolve(
            mapping,
            muDate = "2024-02-02",
            kitsuDate = "2024-02-01",
            kitsuChapters = 100,
            muChapters = 100,
        )
        adjacent.authors?.providerId?.value shouldBe "mangaupdates"
        for ((date, count) in listOf("2024-02-03" to 100, "2024-02-02" to 99, "2024-02-02" to null)) {
            resolve(
                mapping,
                muDate = date,
                kitsuDate = "2024-02-01",
                kitsuChapters = 100,
                muChapters = count,
            ).authors shouldBe null
        }

        val recorder = RecordingDiagnosticRecorder(detailedCaptureActive = true)
        resolve(mapping, muTitle = "Other title", kitsuAuthors = kitsuCredit, recorder = recorder)
        val rejected = recorder.events.single { it.outcome == DiagnosticOutcome.REJECTED }
        StructuredDiagnosticSanitizer.sanitize(
            rejected,
        )?.attributes?.get(DiagnosticAttribute.METADATA_REJECTION_REASON) shouldBe
            DiagnosticAttributeValue.Text("reading_legacy_crosswalk_conflict")
        val accepted = recorder.events.single {
            it.name == DiagnosticEventName.METADATA_PROVIDER_RESULT && it.outcome == DiagnosticOutcome.SUCCEEDED
        }
        val attributes = checkNotNull(StructuredDiagnosticSanitizer.sanitize(accepted)).attributes
        attributes[DiagnosticAttribute.PROVIDER_ID] shouldBe DiagnosticAttributeValue.Text("kitsu")
        attributes[DiagnosticAttribute.CREATOR_COUNT] shouldBe DiagnosticAttributeValue.Number(1)
        attributes[DiagnosticAttribute.ARTIST_COUNT] shouldBe DiagnosticAttributeValue.Number(0)
    }

    @Test
    fun `blank higher priority staff does not mask valid lower priority credits`() = runTest {
        val repository = FakeCanonicalTitleRepository(
            identities = listOf(identity("mal", "m1"), identity("kitsu", "k1")),
        )
        val mal = FakeMetadataProvider(
            "mal",
            CatalogItem("mal", "m1", "Verified title", authors = listOf(" "), artists = listOf("", " ")),
        )
        val kitsu = FakeMetadataProvider(
            "kitsu",
            CatalogItem("kitsu", "k1", "Verified title", authors = listOf("Writer", ""), artists = listOf("Artist")),
        )
        val resolver = ResolveCanonicalMetadata(
            repository,
            FakeRegistry(listOf(mal, kitsu)),
            mockk(relaxed = true),
            NoOpStructuredDiagnosticRecorder,
        )
        val reading = resolver.resolveReadingIdentity(TITLE_ID).getOrThrow()
        val details = resolver.execute(TITLE_ID).getOrThrow()
        listOf(reading, details).forEach { resolved ->
            resolved.authors?.value shouldBe listOf("Writer")
            resolved.artists?.value shouldBe listOf("Artist")
            resolved.authors?.externalId shouldBe "k1"
            resolved.artists?.providerId?.value shouldBe "kitsu"
        }
    }

    @Test
    fun `field precedence is deterministic and provider specific`() = runTest {
        val repository = FakeCanonicalTitleRepository(
            identities = listOf(
                identity("kitsu", "k1"),
                identity("mal", "m1"),
            ),
        )
        val kitsu = FakeMetadataProvider(
            "kitsu",
            CatalogItem(
                provider = "kitsu",
                providerId = "k1",
                title = "Kitsu title",
                synopsis = "Kitsu synopsis",
                coverUrl = "kitsu-cover",
                score = CatalogScore("kitsu", 8.0, 10.0),
                tags = listOf("supernatural", "drama"),
            ),
        )
        val mal = FakeMetadataProvider(
            "mal",
            CatalogItem(
                provider = "mal",
                providerId = "m1",
                title = "MAL title",
                synopsis = "MAL synopsis",
                coverUrl = "mal-cover",
                score = CatalogScore("mal", 9.0, 10.0),
                tags = listOf("thriller"),
            ),
        )
        val registry = FakeRegistry(listOf(kitsu, mal))

        val resolved = ResolveCanonicalMetadata(
            repository,
            registry,
            mockk(relaxed = true),
            NoOpStructuredDiagnosticRecorder,
        )
            .execute(TITLE_ID)
            .getOrThrow()

        resolved.title?.providerId?.value shouldBe "kitsu"
        resolved.synopsis?.providerId?.value shouldBe "kitsu"
        resolved.artworkUrl?.providerId?.value shouldBe "kitsu"
        resolved.rating?.providerId?.value shouldBe "mal"
        resolved.rating?.value shouldBe 9.0
        resolved.ratingDetails?.providerId?.value shouldBe "mal"
        resolved.ratingDetails?.value?.value shouldBe 9.0
        resolved.ratingDetails?.value?.maxValue shouldBe 10.0
        resolved.tags?.providerId?.value shouldBe "kitsu"
        resolved.tags?.value shouldBe listOf("supernatural", "drama")
    }

    @Test
    fun `ratings preserve every verified provider score with provenance`() = runTest {
        val repository = FakeCanonicalTitleRepository(
            identities = listOf(
                identity("kitsu", "k1"),
                identity("mal", "m1"),
                identity("mangaupdates", "mu1"),
                identity("bangumi", "b1"),
            ),
        )
        val registry = FakeRegistry(
            listOf(
                FakeMetadataProvider(
                    "kitsu",
                    CatalogItem(
                        provider = "kitsu",
                        providerId = "k1",
                        title = "Kitsu title",
                        score = CatalogScore("kitsu", 81.0, 100.0, voteCount = 800),
                    ),
                ),
                FakeMetadataProvider(
                    "mal",
                    CatalogItem(
                        provider = "mal",
                        providerId = "m1",
                        title = "MAL title",
                        score = CatalogScore("mal", 8.7, 10.0, voteCount = 1200),
                    ),
                ),
                FakeMetadataProvider(
                    "mangaupdates",
                    CatalogItem(
                        provider = "mangaupdates",
                        providerId = "mu1",
                        title = "MU title",
                        score = CatalogScore("mangaupdates", 9.1, 10.0, voteCount = 600),
                    ),
                ),
                FakeMetadataProvider(
                    "bangumi",
                    CatalogItem(
                        provider = "bangumi",
                        providerId = "b1",
                        title = "Bangumi title",
                        score = CatalogScore("bangumi", 8.4, 10.0, voteCount = 400),
                    ),
                ),
            ),
        )

        val resolved = ResolveCanonicalMetadata(
            repository,
            registry,
            mockk(relaxed = true),
            NoOpStructuredDiagnosticRecorder,
        )
            .execute(TITLE_ID)
            .getOrThrow()

        resolved.ratings.map { it.providerId.value } shouldBe listOf(
            "mal",
            "kitsu",
            "mangaupdates",
            "bangumi",
        )
        resolved.ratings.map { it.value.value } shouldBe listOf(8.7, 81.0, 9.1, 8.4)
        resolved.ratings.map { it.value.maxValue } shouldBe listOf(10.0, 100.0, 10.0, 10.0)
        resolved.ratings.map { it.value.voteCount } shouldBe listOf(1200, 800, 600, 400)
        resolved.ratings.map { it.value.identityEvidence } shouldBe listOf(
            RatingIdentityEvidence.VERIFIED,
            RatingIdentityEvidence.VERIFIED,
            RatingIdentityEvidence.VERIFIED,
            RatingIdentityEvidence.VERIFIED,
        )
        resolved.tsuzukiRating?.sourceCount shouldBe 4
        resolved.tsuzukiRating?.verifiedSourceCount shouldBe 4
        resolved.tsuzukiRating?.corroboratedSourceCount shouldBe 0
        resolved.tsuzukiRating?.value shouldBe 8.575

        resolved.ratingDetails?.providerId?.value shouldBe "mal"
        resolved.ratingDetails?.value?.value shouldBe 8.7
    }

    @Test
    fun `detail uses native score from full list instead of borrowing primary score`() = runTest {
        val repository = FakeCanonicalTitleRepository(listOf(identity("kitsu", "k1")))
        val native = CatalogScore("kitsu", 82.0, 100.0, voteCount = 300)
        val borrowed = CatalogScore("mal", 9.0, 10.0)
        val registry = FakeRegistry(
            listOf(
                FakeMetadataProvider(
                    "kitsu",
                    CatalogItem("kitsu", "k1", "Fixture", score = borrowed, scores = listOf(borrowed, native)),
                ),
            ),
        )
        val resolved = ResolveCanonicalMetadata(
            repository,
            registry,
            mockk(relaxed = true),
            NoOpStructuredDiagnosticRecorder,
        ).execute(TITLE_ID).getOrThrow()

        resolved.ratings.map { it.providerId.value } shouldBe listOf("kitsu")
        resolved.ratings.single().value.value shouldBe 82.0
        resolved.ratings.single().value.maxValue shouldBe 100.0
        resolved.ratings.single().value.voteCount shouldBe 300
    }

    @Test
    fun `verified rating remains available without metadata details and rejects foreign owner`() = runTest {
        val repository = FakeCanonicalTitleRepository(listOf(identity("mal", "m1"), identity("kitsu", "k1")))
        fun source(id: String, returnedOwner: String) = object : RatingsProvider {
            override val integrationId = IntegrationId(id)

            override suspend fun ratings(externalId: String): Result<List<ExternalRating>> =
                Result.success(listOf(ExternalRating(returnedOwner, returnedOwner, 8.0, 10.0, 100)))
        }
        val registry = FakeRegistry(
            providers = emptyList(),
            ratingProviders = listOf(source("mal", "mal"), source("kitsu", "other")),
        )
        val resolved = ResolveCanonicalMetadata(
            repository,
            registry,
            mockk(relaxed = true),
            NoOpStructuredDiagnosticRecorder,
        ).execute(TITLE_ID).getOrThrow()

        resolved.ratings.map { it.providerId.value } shouldBe listOf("mal")
        resolved.ratings.single().externalId shouldBe "m1"
        resolved.tsuzukiRating shouldBe null
    }

    @Test
    fun `rating composition diagnostic contains only bounded aggregate counts`() = runTest {
        val repository = FakeCanonicalTitleRepository(
            identities = listOf(
                identity("kitsu", "k1"),
                identity("mal", "m1"),
            ),
        )
        val registry = FakeRegistry(
            providers = listOf(
                FakeMetadataProvider(
                    "kitsu",
                    CatalogItem(
                        provider = "kitsu",
                        providerId = "k1",
                        title = "Kitsu title",
                        score = CatalogScore("kitsu", 80.0, 100.0),
                    ),
                ),
                FakeMetadataProvider(
                    "mal",
                    CatalogItem(
                        provider = "mal",
                        providerId = "m1",
                        title = "MAL title",
                        score = CatalogScore("mal", 8.4, 10.0),
                    ),
                ),
            ),
        )
        val recorder = RecordingDiagnosticRecorder()

        ResolveCanonicalMetadata(
            repository,
            registry,
            mockk(relaxed = true),
            recorder,
        ).execute(TITLE_ID).getOrThrow()

        val event = recorder.events.single { it.name == DiagnosticEventName.TSUZUKI_RATING_COMPUTED }
        event.attributes shouldBe mapOf(
            "canonical_title_ref" to DiagnosticAttributeValue.Text("0123456789abcdef"),
            "rating_source_count" to DiagnosticAttributeValue.Number(2),
            "rating_verified_source_count" to DiagnosticAttributeValue.Number(2),
            "rating_corroborated_source_count" to DiagnosticAttributeValue.Number(0),
            "tsuzuki_rating_present" to DiagnosticAttributeValue.Flag(true),
        )

        val detailed = RecordingDiagnosticRecorder(detailedCaptureActive = true)
        ResolveCanonicalMetadata(
            repository,
            registry,
            mockk(relaxed = true),
            detailed,
        ).execute(TITLE_ID).getOrThrow()
        val captured = detailed.events.single { it.name == DiagnosticEventName.TSUZUKI_RATING_COMPUTED }
        val sanitized = checkNotNull(StructuredDiagnosticSanitizer.sanitize(captured))
        val values = sanitized.attributes[DiagnosticAttribute.CATALOG_RATING_VALUES] as DiagnosticAttributeValue.Text
        values.value.split(';').toSet() shouldBe setOf("kitsu:8000:v", "mal:8400:v")
        sanitized.attributes[DiagnosticAttribute.TSUZUKI_RATING_PERMYRIAD] shouldBe
            DiagnosticAttributeValue.Number(8200)
    }

    @Test
    fun `detail supplements missing provider ratings without promoting inferred identity`() = runTest {
        val repository = FakeCanonicalTitleRepository(
            identities = listOf(
                identity("kitsu", "k1"),
            ),
        )
        val kitsu = FakeMetadataProvider(
            "kitsu",
            CatalogItem(
                provider = "kitsu",
                providerId = "k1",
                title = "Star-Embracing Swordmaster",
                score = CatalogScore("kitsu", 79.88, 100.0),
                startDate = "2023-09-19",
            ),
        )
        val registry = FakeRegistry(
            providers = listOf(kitsu),
            ratingProviders = listOf(
                FakeSupplementalRatingsProvider("mal", 8.26),
                FakeSupplementalRatingsProvider("mangaupdates", 8.7),
                FakeSupplementalRatingsProvider("bangumi", 8.1),
            ),
        )

        val resolved = ResolveCanonicalMetadata(
            repository,
            registry,
            mockk(relaxed = true),
            NoOpStructuredDiagnosticRecorder,
        )
            .execute(TITLE_ID)
            .getOrThrow()

        resolved.ratings.map { it.providerId.value } shouldBe listOf(
            "mal",
            "kitsu",
            "mangaupdates",
            "bangumi",
        )
        resolved.ratings.map { it.value.value } shouldBe listOf(8.26, 79.88, 8.7, 8.1)
        resolved.ratings.map { it.value.identityEvidence } shouldBe listOf(
            RatingIdentityEvidence.CORROBORATED_RATING_ONLY,
            RatingIdentityEvidence.VERIFIED,
            RatingIdentityEvidence.CORROBORATED_RATING_ONLY,
            RatingIdentityEvidence.CORROBORATED_RATING_ONLY,
        )
        resolved.tsuzukiRating?.sourceCount shouldBe 4
        resolved.tsuzukiRating?.verifiedSourceCount shouldBe 1
        resolved.tsuzukiRating?.corroboratedSourceCount shouldBe 3
        resolved.externalIds.keys shouldBe setOf(IntegrationId("kitsu"))
    }

    @Test
    fun `detail rating discovery preserves known origin and isolates ordinary provider exceptions`() = runTest {
        val repository = FakeCanonicalTitleRepository(identities = listOf(identity("kitsu", "k1")))
        val kitsu = FakeMetadataProvider("kitsu", CatalogItem("kitsu", "k1", "Work", country = "Japan"))
        val broken = object : RatingsProvider {
            override val integrationId = IntegrationId("mal")

            override suspend fun ratings(externalId: String): Result<List<ExternalRating>> =
                error("Unavailable rating provider")

            override suspend fun ratingFor(item: CatalogItem): Result<CatalogRatingMatch?> =
                error("Unavailable rating provider")
        }
        var receivedOrigin: String? = null
        val healthy = object : RatingsProvider {
            override val integrationId = IntegrationId("anilist")

            override suspend fun ratings(externalId: String): Result<List<ExternalRating>> =
                Result.success(emptyList())

            override suspend fun ratingFor(item: CatalogItem): Result<CatalogRatingMatch?> {
                receivedOrigin = item.country
                return FakeSupplementalRatingsProvider("anilist", 8.0).ratingFor(item)
            }
        }
        val resolver = ResolveCanonicalMetadata(
            repository,
            FakeRegistry(listOf(kitsu), ratingProviders = listOf(broken, healthy)),
            mockk(relaxed = true),
            NoOpStructuredDiagnosticRecorder,
        )

        resolver.execute(TITLE_ID).getOrThrow().ratings.map { it.providerId.value } shouldBe listOf("anilist")
        receivedOrigin shouldBe "JP"
    }

    @Test
    fun `conflicting detail origins cannot seed a new rating-only lookup`() = runTest {
        val repository = FakeCanonicalTitleRepository(
            identities = listOf(identity("kitsu", "k1"), identity("mal", "m1")),
        )
        val kitsu = FakeMetadataProvider("kitsu", CatalogItem("kitsu", "k1", "Work", country = "JP"))
        val mal = FakeMetadataProvider("mal", CatalogItem("mal", "m1", "Work", country = "KR"))
        var calls = 0
        val supplemental = object : RatingsProvider {
            override val integrationId = IntegrationId("anilist")

            override suspend fun ratings(externalId: String): Result<List<ExternalRating>> =
                Result.success(emptyList())

            override suspend fun ratingFor(item: CatalogItem): Result<CatalogRatingMatch?> {
                calls++
                return FakeSupplementalRatingsProvider("anilist", 8.0).ratingFor(item)
            }
        }
        val resolver = ResolveCanonicalMetadata(
            repository,
            FakeRegistry(listOf(kitsu, mal), ratingProviders = listOf(supplemental)),
            mockk(relaxed = true),
            NoOpStructuredDiagnosticRecorder,
        )

        val metadata = resolver.execute(TITLE_ID).getOrThrow()
        metadata.ratings shouldBe emptyList()
        metadata.publicationOrigins shouldBe mapOf(IntegrationId("kitsu") to "JP", IntegrationId("mal") to "KR")
        metadata.hasConflictingPublicationOrigins shouldBe true
        resolver.resolveReadingIdentity(TITLE_ID).isFailure shouldBe true
        calls shouldBe 0
    }

    @Test
    fun `disabling Tsuzuki ratings preserves native provider ratings only`() = runTest {
        val repository = FakeCanonicalTitleRepository(
            identities = listOf(
                identity("kitsu", "k1"),
                identity("mal", "m1"),
            ),
        )
        val registry = FakeRegistry(
            providers = listOf(
                FakeMetadataProvider(
                    "kitsu",
                    CatalogItem(
                        provider = "kitsu",
                        providerId = "k1",
                        title = "Kitsu title",
                        score = CatalogScore("kitsu", 80.0, 100.0),
                    ),
                ),
                FakeMetadataProvider(
                    "mal",
                    CatalogItem(
                        provider = "mal",
                        providerId = "m1",
                        title = "MAL title",
                        score = CatalogScore("mal", 8.4, 10.0),
                    ),
                ),
            ),
            disabled = setOf(
                IntegrationId("tsuzuki") to IntegrationCapability.RATINGS,
            ),
        )

        val resolved = ResolveCanonicalMetadata(
            repository,
            registry,
            mockk(relaxed = true),
            NoOpStructuredDiagnosticRecorder,
        )
            .execute(TITLE_ID)
            .getOrThrow()

        resolved.ratings.map { it.providerId.value } shouldBe listOf("mal", "kitsu")
        resolved.tsuzukiRating shouldBe null
    }

    @Test
    fun `staff and editorial fields keep deterministic provenance`() = runTest {
        val repository = FakeCanonicalTitleRepository(
            identities = listOf(
                identity("mangaupdates", "mu1"),
                identity("mal", "m1"),
            ),
        )
        val mangaUpdates = FakeMetadataProvider(
            "mangaupdates",
            CatalogItem(
                provider = "mangaupdates",
                providerId = "mu1",
                title = "MU title",
                authors = listOf("Author MU"),
                artists = listOf("Artist MU"),
                startDate = "1994",
                endDate = "2001",
                volumeCount = 18,
            ),
        )
        val mal = FakeMetadataProvider(
            "mal",
            CatalogItem(
                provider = "mal",
                providerId = "m1",
                title = "MAL title",
                authors = listOf("Author MAL"),
                artists = listOf("Artist MAL"),
                startDate = "1995-01-01",
                volumeCount = 17,
            ),
        )
        val registry = FakeRegistry(listOf(mangaUpdates, mal))

        val resolved = ResolveCanonicalMetadata(
            repository,
            registry,
            mockk(relaxed = true),
            NoOpStructuredDiagnosticRecorder,
        )
            .execute(TITLE_ID)
            .getOrThrow()

        resolved.authors?.value shouldBe listOf("Author MU")
        resolved.authors?.providerId?.value shouldBe "mangaupdates"
        resolved.artists?.value shouldBe listOf("Artist MU")
        resolved.startDate?.value shouldBe "1994"
        resolved.endDate?.value shouldBe "2001"
        resolved.editorialVolumeCount?.value shouldBe 18
        resolved.editorialVolumeCount?.providerId?.value shouldBe "mangaupdates"
    }

    @Test
    fun `granular capability gate falls back without disabling other fields`() = runTest {
        val repository = FakeCanonicalTitleRepository(
            identities = listOf(
                identity("kitsu", "k1"),
                identity("mal", "m1"),
            ),
        )
        val kitsu = FakeMetadataProvider(
            "kitsu",
            CatalogItem(
                provider = "kitsu",
                providerId = "k1",
                title = "Kitsu title",
                synopsis = "Kitsu synopsis",
                coverUrl = "kitsu-cover",
            ),
        )
        val mal = FakeMetadataProvider(
            "mal",
            CatalogItem(
                provider = "mal",
                providerId = "m1",
                title = "MAL title",
                synopsis = "MAL synopsis",
                coverUrl = "mal-cover",
            ),
        )
        val registry = FakeRegistry(
            providers = listOf(kitsu, mal),
            disabled = setOf(IntegrationId("kitsu") to IntegrationCapability.METADATA_ARTWORK),
        )

        val resolved = ResolveCanonicalMetadata(
            repository,
            registry,
            mockk(relaxed = true),
            NoOpStructuredDiagnosticRecorder,
        )
            .execute(TITLE_ID)
            .getOrThrow()

        resolved.synopsis?.providerId?.value shouldBe "kitsu"
        resolved.artworkUrl?.providerId?.value shouldBe "mal"
    }

    @Test
    fun `wrong detail identity or contradictory crosswalk cannot donate canonical metadata`() = runTest {
        val repository = FakeCanonicalTitleRepository(
            identities = listOf(identity("kitsu", "k1"), identity("mal", "m1")),
        )
        val mal = FakeMetadataProvider(
            "mal",
            CatalogItem("mal", "m1", "Verified title", authors = listOf("Verified writer")),
        )
        val wrongDetails = listOf(
            CatalogItem("kitsu", "wrong", "Foreign title", authors = listOf("Foreign writer")),
            CatalogItem("mal", "k1", "Foreign title", authors = listOf("Foreign writer")),
            CatalogItem(
                "kitsu",
                "k1",
                "Foreign title",
                authors = listOf("Foreign writer"),
                externalIds = mapOf("mal" to "wrong"),
            ),
            CatalogItem(
                "kitsu",
                "k1",
                "Foreign title",
                authors = listOf("Foreign writer"),
                hasIdentityConflict = true,
            ),
            CatalogItem(
                "kitsu",
                "k1",
                "Foreign title",
                identityEvidence = listOf(CatalogIdentityEvidence("kitsu", "k1", "mal", "wrong")),
            ),
            CatalogItem("kitsu", "k1", "Foreign title", identityConflict = true),
        )
        for ((index, detail) in wrongDetails.withIndex()) {
            val registry = FakeRegistry(listOf(FakeMetadataProvider("kitsu", detail), mal))
            val recorder = RecordingDiagnosticRecorder(detailedCaptureActive = true)
            val resolved = ResolveCanonicalMetadata(
                repository,
                registry,
                mockk(relaxed = true),
                recorder,
            ).execute(TITLE_ID).getOrThrow()
            resolved.title?.value shouldBe "Verified title"
            resolved.authors?.value shouldBe listOf("Verified writer")
            val rejected = recorder.events.single {
                it.name == DiagnosticEventName.METADATA_PROVIDER_RESULT && it.outcome == DiagnosticOutcome.REJECTED
            }
            val sanitized = checkNotNull(StructuredDiagnosticSanitizer.sanitize(rejected))
            sanitized.attributes[DiagnosticAttribute.METADATA_REJECTION_REASON] shouldBe
                DiagnosticAttributeValue.Text(if (index >= 2) "crosswalk_conflict" else "owner_mismatch")
        }
    }

    @Test
    fun `conflicting published crosswalks cannot choose a supplemental rating by provider order`() = runTest {
        val repository = FakeCanonicalTitleRepository(
            identities = listOf(identity("kitsu", "k1"), identity("mal", "m1")),
        )
        val kitsu = FakeMetadataProvider(
            "kitsu",
            CatalogItem("kitsu", "k1", "Verified title", externalIds = mapOf("mangaupdates" to "mu1")),
        )
        val mal = FakeMetadataProvider(
            "mal",
            CatalogItem("mal", "m1", "Verified title", externalIds = mapOf("mangaupdates" to "mu2")),
        )
        val disputed = object : RatingsProvider {
            override val integrationId = IntegrationId("mangaupdates")

            override suspend fun ratings(externalId: String): Result<List<ExternalRating>> =
                error("Conflicting crosswalk cannot authorize direct rating lookup")

            override suspend fun ratingFor(item: CatalogItem): Result<CatalogRatingMatch?> =
                error("Conflicting crosswalk cannot authorize rating discovery")
        }
        val resolver = ResolveCanonicalMetadata(
            repository,
            FakeRegistry(
                listOf(kitsu, mal),
                ratingProviders = listOf(disputed, FakeSupplementalRatingsProvider("bangumi", 8.1)),
            ),
            mockk(relaxed = true),
            NoOpStructuredDiagnosticRecorder,
        )
        val metadata = resolver.execute(TITLE_ID).getOrThrow()
        metadata.ratings.map { it.providerId.value } shouldBe listOf("bangumi")
        metadata.externalIds shouldBe mapOf(IntegrationId("kitsu") to "k1", IntegrationId("mal") to "m1")
    }

    @Test
    fun `legacy multiple ids for one provider do not become rating only discovery`() = runTest {
        val repository = FakeCanonicalTitleRepository(
            identities = listOf(identity("kitsu", "k1"), identity("mal", "m1"), identity("mal", "m2")),
        )
        val kitsu = FakeMetadataProvider(
            "kitsu",
            CatalogItem("kitsu", "k1", "Verified title", authors = listOf("Verified writer")),
        )
        val ambiguousRatingProvider = object : RatingsProvider {
            override val integrationId = IntegrationId("mal")

            override suspend fun ratings(externalId: String): Result<List<ExternalRating>> =
                error("Ambiguous provider must not resolve ratings")

            override suspend fun ratingFor(item: CatalogItem): Result<CatalogRatingMatch?> =
                error("Ambiguous provider must not be interpreted as missing")
        }
        val resolver = ResolveCanonicalMetadata(
            repository,
            FakeRegistry(listOf(kitsu), ratingProviders = listOf(ambiguousRatingProvider)),
            mockk(relaxed = true),
            NoOpStructuredDiagnosticRecorder,
        )
        val metadata = resolver.execute(TITLE_ID).getOrThrow()
        metadata.externalIds shouldBe mapOf(IntegrationId("kitsu") to "k1")
        metadata.ratings shouldBe emptyList()
        resolver.resolveReadingIdentity(TITLE_ID).getOrThrow().authors?.value shouldBe listOf("Verified writer")
    }

    @Test
    fun `unverified external identities never enrich canonical metadata`() = runTest {
        val repository = FakeCanonicalTitleRepository(
            identities = listOf(
                identity("kitsu", "k1", verified = false),
                identity("mal", "m1"),
            ),
        )
        val registry = FakeRegistry(
            listOf(
                FakeMetadataProvider(
                    "kitsu",
                    CatalogItem("kitsu", "k1", "Kitsu title", synopsis = "restricted"),
                ),
                FakeMetadataProvider(
                    "mal",
                    CatalogItem("mal", "m1", "MAL title", synopsis = "verified"),
                ),
            ),
        )

        val resolved = ResolveCanonicalMetadata(
            repository,
            registry,
            mockk(relaxed = true),
            NoOpStructuredDiagnosticRecorder,
        )
            .execute(TITLE_ID)
            .getOrThrow()

        resolved.synopsis?.value shouldBe "verified"
        resolved.externalIds.keys shouldBe setOf(IntegrationId("mal"))
    }

    private fun identity(
        provider: String,
        externalId: String,
        verified: Boolean = true,
    ) = ExternalIdentity(
        canonicalTitleId = TITLE_ID,
        provider = provider,
        externalId = externalId,
        verified = verified,
        createdAt = 1L,
    )

    private class FakeMetadataProvider(
        id: String,
        private val item: CatalogItem,
    ) : MetadataProvider {
        override val integrationId = IntegrationId(id)

        override suspend fun getDetails(externalId: String): Result<CatalogItem> =
            Result.success(item)
    }

    private class FakeRegistry(
        private val providers: List<MetadataProvider>,
        private val disabled: Set<Pair<IntegrationId, IntegrationCapability>> = emptySet(),
        private val ratingProviders: List<RatingsProvider> = emptyList(),
    ) : IntegrationRegistry {
        private val manifests = providers.map { provider ->
            IntegrationManifest(
                integrationId = provider.integrationId,
                displayName = provider.integrationId.value,
                category = IntegrationCategory.METADATA_SERVICE,
                capabilities = METADATA_CAPABILITIES.associateWith {
                    CapabilityPolicy(IntegrationPolicy.ALLOWED)
                },
            )
        }

        override fun manifests(): List<IntegrationManifest> = manifests

        override fun isGlobalCapabilityActive(
            integrationId: IntegrationId,
            capability: IntegrationCapability,
        ): Boolean = integrationId to capability !in disabled

        override fun metadataProviders(): List<MetadataProvider> =
            metadataProviders(IntegrationCapability.METADATA_BASIC)

        override fun metadataProviders(capability: IntegrationCapability): List<MetadataProvider> =
            providers.filter { isGlobalCapabilityActive(it.integrationId, capability) }

        override fun searchProviders(): List<SearchProvider> = emptyList()

        override fun discoveryProviders(): List<DiscoveryProvider> = emptyList()

        override fun chapterEvidenceProviders(): List<ChapterEvidenceProvider> = emptyList()

        override fun ratingsProviders(): List<RatingsProvider> = ratingProviders

        override fun trackingProviders(): List<TrackingProvider> = emptyList()
    }

    private class FakeSupplementalRatingsProvider(
        id: String,
        private val value: Double,
    ) : RatingsProvider {
        override val integrationId = IntegrationId(id)

        override suspend fun ratings(externalId: String): Result<List<ExternalRating>> =
            Result.success(emptyList())

        override suspend fun ratingFor(item: CatalogItem): Result<CatalogRatingMatch?> =
            Result.success(
                CatalogRatingMatch(
                    externalId = "${integrationId.value}-rating-only",
                    rating = ExternalRating(
                        providerId = integrationId.value,
                        label = integrationId.value,
                        value = value,
                        scaleMax = 10.0,
                        voteCount = 50,
                    ),
                    verifiedIdentity = false,
                ),
            )
    }

    private class RecordingDiagnosticRecorder(
        override val detailedCaptureActive: Boolean = false,
    ) : StructuredDiagnosticRecorder {
        override val sessionId: String = "d2719c3b-4518-4d6b-9b09-2834381a322c"
        val events = mutableListOf<StructuredDiagnosticEvent>()

        override fun canonicalTitleReference(canonicalTitleId: String): String = "0123456789abcdef"

        override fun mihonMangaReference(mihonMangaId: Long): String? = null

        override fun record(event: StructuredDiagnosticEvent) {
            events += event
        }
    }

    private class FakeCanonicalTitleRepository(
        private val identities: List<ExternalIdentity>,
    ) : CanonicalTitleRepository {
        override suspend fun getById(id: String): CanonicalTitle? = null

        override fun getByIdAsFlow(id: String): Flow<CanonicalTitle?> = emptyFlow()

        override suspend fun getByExternalIdentity(provider: String, externalId: String): CanonicalTitle? = null

        override suspend fun getExternalIdentities(canonicalTitleId: String): List<ExternalIdentity> =
            identities.filter { it.canonicalTitleId == canonicalTitleId }

        override suspend fun getOrCreateByExternalIdentity(
            title: CanonicalTitle,
            identity: ExternalIdentity,
        ): CanonicalTitle = error("Not used")

        override suspend fun insert(title: CanonicalTitle) = error("Not used")

        override suspend fun addExternalIdentity(identity: ExternalIdentity) = error("Not used")
    }

    private companion object {
        const val TITLE_ID = "canonical"

        val METADATA_CAPABILITIES = listOf(
            IntegrationCapability.METADATA_BASIC,
            IntegrationCapability.METADATA_ARTWORK,
            IntegrationCapability.METADATA_EDITORIAL,
            IntegrationCapability.METADATA_STAFF,
            IntegrationCapability.RATINGS,
        )
    }
}
