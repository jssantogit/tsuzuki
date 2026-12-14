package tachiyomi.domain.tsuzuki.integration.interactor

import io.kotest.matchers.shouldBe
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.catalog.cache.RatingEnrichmentCache
import tachiyomi.domain.tsuzuki.catalog.interactor.SearchIntegrations
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPage
import tachiyomi.domain.tsuzuki.catalog.model.CatalogQuery
import tachiyomi.domain.tsuzuki.chapter.evidence.ChapterEvidence
import tachiyomi.domain.tsuzuki.diagnostics.NoOpStructuredDiagnosticRecorder
import tachiyomi.domain.tsuzuki.integration.ChapterEvidenceProvider
import tachiyomi.domain.tsuzuki.integration.DiscoveryProvider
import tachiyomi.domain.tsuzuki.integration.IntegrationId
import tachiyomi.domain.tsuzuki.integration.IntegrationRegistry
import tachiyomi.domain.tsuzuki.integration.MetadataProvider
import tachiyomi.domain.tsuzuki.integration.RatingsProvider
import tachiyomi.domain.tsuzuki.integration.SearchProvider
import tachiyomi.domain.tsuzuki.integration.TrackingProvider
import tachiyomi.domain.tsuzuki.integration.cache.InFlightCanonicalMetadataResolution
import tachiyomi.domain.tsuzuki.integration.model.CatalogRatingMatch
import tachiyomi.domain.tsuzuki.integration.model.ExternalRating
import tachiyomi.domain.tsuzuki.integration.model.IntegrationCapability
import tachiyomi.domain.tsuzuki.integration.model.ProvenancedMetadata
import tachiyomi.domain.tsuzuki.integration.model.RatingIdentityEvidence
import tachiyomi.domain.tsuzuki.integration.model.ResolvedMetadata
import tachiyomi.domain.tsuzuki.integration.repository.CanonicalMetadataSnapshot
import tachiyomi.domain.tsuzuki.integration.repository.CanonicalMetadataSnapshotRepository
import tachiyomi.domain.tsuzuki.metadata.ReportedChapterCount
import tachiyomi.domain.tsuzuki.metadata.repository.ReportedChapterCountRepository
import tachiyomi.domain.tsuzuki.model.CanonicalTitle
import tachiyomi.domain.tsuzuki.model.ExternalIdentity
import tachiyomi.domain.tsuzuki.repository.CanonicalTitleRepository

class ResolveCanonicalMetadataCachingTest {

    @Test
    fun `failed refresh retains last verified snapshot without extending its freshness`() = runTest {
        val provider = CountingMetadataProvider()
        val snapshots = FakeSnapshotRepository()
        var now = 1_000L
        val resolver = resolver(provider, snapshots, clock = { now }, scope = backgroundScope)
        resolver.execute(TITLE_ID, forceRefresh = true).getOrThrow().title?.value shouldBe "Live"
        val prior = snapshots.get(TITLE_ID)
        provider.unavailable = true
        now += 60_000L

        resolver.execute(TITLE_ID, forceRefresh = true).getOrThrow().title?.value shouldBe "Live"
        snapshots.get(TITLE_ID) shouldBe prior

        provider.unavailable = false
        resolver.execute(TITLE_ID, forceRefresh = true).getOrThrow().title?.value shouldBe "Live"
        snapshots.get(TITLE_ID)?.refreshedAt shouldBe now
    }

    @Test
    fun `fresh persisted snapshot avoids provider call`() = runTest {
        val provider = CountingMetadataProvider()
        val snapshots = FakeSnapshotRepository(
            CanonicalMetadataSnapshot(
                canonicalTitleId = TITLE_ID,
                configurationFingerprint = "cfg",
                metadata = ResolvedMetadata(
                    title = ProvenancedMetadata(
                        value = "Cached",
                        providerId = IntegrationId("kitsu"),
                        externalId = "k1",
                    ),
                    externalIds = mapOf(IntegrationId("kitsu") to "k1"),
                ),
                refreshedAt = 1_000L,
            ),
        )
        val resolver = resolver(
            provider = provider,
            snapshots = snapshots,
            clock = { 1_500L },
            scope = backgroundScope,
        )

        resolver.execute(TITLE_ID).getOrThrow().title?.value shouldBe "Cached"
        provider.calls shouldBe 0
    }

    @Test
    fun `fresh metadata cache is invalidated when a verified catalog crosswalk is added`() = runTest {
        val provider = CountingMetadataProvider()
        val snapshots = FakeSnapshotRepository()
        val titles = FakeCanonicalTitleRepository()
        val resolver = resolver(
            provider,
            snapshots,
            clock = { 1000L },
            scope = backgroundScope,
            titleRepository = titles,
        )
        resolver.execute(TITLE_ID).getOrThrow().externalIds shouldBe mapOf(IntegrationId("kitsu") to "k1")
        resolver.cached(TITLE_ID)?.title?.value shouldBe "Live"
        provider.calls shouldBe 1

        titles.linkedIds = mapOf("kitsu" to "k1", "mal" to "m1")
        resolver.cached(TITLE_ID) shouldBe null
        resolver.execute(TITLE_ID).getOrThrow().externalIds shouldBe
            mapOf(IntegrationId("kitsu") to "k1", IntegrationId("mal") to "m1")
        provider.calls shouldBe 2
    }

    @Test
    fun `in flight metadata from an older identity set cannot satisfy the new request`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val provider = CountingMetadataProvider(gate)
        val snapshots = FakeSnapshotRepository()
        val titles = FakeCanonicalTitleRepository()
        val resolver = resolver(
            provider,
            snapshots,
            clock = { 1000L },
            scope = backgroundScope,
            titleRepository = titles,
        )
        val old = async { resolver.execute(TITLE_ID) }
        runCurrent()
        provider.calls shouldBe 1
        titles.linkedIds = mapOf("kitsu" to "k2")
        val current = async { resolver.execute(TITLE_ID) }
        runCurrent()
        provider.calls shouldBe 2
        gate.complete(Unit)
        old.await().isFailure shouldBe true
        current.await().getOrThrow().externalIds shouldBe mapOf(IntegrationId("kitsu") to "k2")
        snapshots.get(TITLE_ID)?.metadata?.externalIds shouldBe mapOf(IntegrationId("kitsu") to "k2")
    }

    @Test
    fun `recreated identical external id does not join an older in flight request`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val provider = CountingMetadataProvider(gate)
        val titles = FakeCanonicalTitleRepository()
        val resolver = resolver(
            provider,
            FakeSnapshotRepository(),
            clock = { 1000L },
            scope = backgroundScope,
            titleRepository = titles,
        )
        val previous = async { resolver.execute(TITLE_ID) }
        runCurrent()
        provider.calls shouldBe 1
        titles.identityCreatedAt = 2L
        val current = async { resolver.execute(TITLE_ID) }
        runCurrent()
        provider.calls shouldBe 2
        gate.complete(Unit)
        previous.await().isFailure shouldBe true
        current.await().getOrThrow().externalIds shouldBe mapOf(IntegrationId("kitsu") to "k1")
    }

    @Test
    fun `cached metadata batch returns current provenance with one fingerprinted local read`() = runTest {
        val provider = CountingMetadataProvider()
        val snapshots = FakeSnapshotRepository(
            initial = CanonicalMetadataSnapshot(
                canonicalTitleId = TITLE_ID,
                configurationFingerprint = "cfg",
                metadata = ResolvedMetadata(
                    startDate = ProvenancedMetadata(
                        value = "2020-06-12",
                        providerId = IntegrationId("kitsu"),
                        externalId = "k1",
                        attribution = "Kitsu",
                    ),
                    externalIds = mapOf(IntegrationId("kitsu") to "k1"),
                ),
                refreshedAt = 1_000L,
            ),
            additional = listOf(
                CanonicalMetadataSnapshot(
                    canonicalTitleId = "stale-title",
                    configurationFingerprint = "old-config",
                    metadata = ResolvedMetadata(
                        startDate = ProvenancedMetadata("1999", IntegrationId("mal"), "m2"),
                    ),
                    refreshedAt = 1_000L,
                ),
            ),
        )
        val registry = FakeRegistry(provider)
        val resolver = resolver(
            provider = provider,
            snapshots = snapshots,
            clock = { 1_500L },
            scope = backgroundScope,
            registry = registry,
        )

        val cached = resolver.cached(listOf(TITLE_ID, "missing-title", "stale-title"))

        cached[TITLE_ID]?.startDate?.value shouldBe "2020-06-12"
        cached[TITLE_ID]?.startDate?.providerId shouldBe IntegrationId("kitsu")
        cached.containsKey("missing-title") shouldBe false
        cached.containsKey("stale-title") shouldBe false
        snapshots.batchReadCount shouldBe 1
        snapshots.lastBatchIds shouldBe listOf(TITLE_ID, "missing-title", "stale-title")
        registry.configurationFingerprintCalls shouldBe 1
        provider.calls shouldBe 0
    }

    @Test
    fun `batch cache and observer drop obsolete identities without remote requests`() = runTest {
        val provider = CountingMetadataProvider()
        val titles = FakeCanonicalTitleRepository()
        val snapshots = FakeSnapshotRepository(
            CanonicalMetadataSnapshot(
                TITLE_ID,
                "cfg",
                ResolvedMetadata(externalIds = mapOf(IntegrationId("kitsu") to "k1")),
                1000L,
            ),
        )
        val resolver = resolver(
            provider,
            snapshots,
            clock = { 1000L },
            scope = backgroundScope,
            titleRepository = titles,
        )
        val observed = mutableListOf<Map<String, ResolvedMetadata>>()
        backgroundScope.launch { resolver.observeCached(listOf(TITLE_ID)).collect { observed += it } }
        runCurrent()
        observed.last().keys shouldBe setOf(TITLE_ID)
        titles.linkedIds = mapOf("kitsu" to "k1", "mal" to "m1")
        runCurrent()
        observed.last() shouldBe emptyMap()
        resolver.cached(listOf(TITLE_ID)) shouldBe emptyMap()
        provider.calls shouldBe 0
        snapshots.upsertIfNewer(
            CanonicalMetadataSnapshot(
                TITLE_ID,
                "cfg",
                ResolvedMetadata(externalIds = mapOf(IntegrationId("kitsu") to "k1", IntegrationId("mal") to "m1")),
                1001L,
            ),
        )
        runCurrent()
        observed.last().keys shouldBe setOf(TITLE_ID)
    }

    @Test
    fun `ambiguous verified identities invalidate matching lossy snapshot in every cache path`() = runTest {
        val provider = CountingMetadataProvider()
        val titles = FakeCanonicalTitleRepository()
        val snapshots = FakeSnapshotRepository(
            CanonicalMetadataSnapshot(
                TITLE_ID,
                "cfg",
                ResolvedMetadata(externalIds = mapOf(IntegrationId("kitsu") to "k1")),
                1000L,
            ),
        )
        val resolver = resolver(
            provider,
            snapshots,
            clock = { 1001L },
            scope = backgroundScope,
            titleRepository = titles,
        )
        val observed = mutableListOf<Map<String, ResolvedMetadata>>()
        backgroundScope.launch { resolver.observeCached(listOf(TITLE_ID)).collect { observed += it } }
        runCurrent()
        resolver.cached(TITLE_ID)?.externalIds shouldBe mapOf(IntegrationId("kitsu") to "k1")
        observed.last().keys shouldBe setOf(TITLE_ID)

        titles.linkedRows = listOf("kitsu" to "k1", "mal" to "m1", "mal" to "m2")
        runCurrent()
        resolver.cached(TITLE_ID) shouldBe null
        resolver.cached(listOf(TITLE_ID)) shouldBe emptyMap()
        observed.last() shouldBe emptyMap()
        provider.calls shouldBe 0

        resolver.execute(TITLE_ID).getOrThrow().title?.value shouldBe "Live"
        provider.calls shouldBe 1
    }

    @Test
    fun `simultaneous metadata resolution shares one provider request`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val provider = CountingMetadataProvider(gate)
        val resolver = resolver(
            provider = provider,
            snapshots = FakeSnapshotRepository(),
            clock = { 10_000L },
            scope = backgroundScope,
        )

        val first = async { resolver.execute(TITLE_ID).getOrThrow() }
        val second = async { resolver.execute(TITLE_ID).getOrThrow() }
        runCurrent()

        provider.calls shouldBe 1
        gate.complete(Unit)
        first.await().title?.value shouldBe "Live"
        second.await().title?.value shouldBe "Live"
        provider.calls shouldBe 1
    }

    @Test
    fun `revoked integration cannot publish metadata resolved under an obsolete configuration`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val provider = CountingMetadataProvider(gate)
        val snapshots = FakeSnapshotRepository()
        val registry = FakeRegistry(provider)
        val resolver = resolver(
            provider = provider,
            snapshots = snapshots,
            clock = { 10_000L },
            scope = backgroundScope,
            registry = registry,
        )

        val pending = async { resolver.execute(TITLE_ID, forceRefresh = true) }
        runCurrent()
        provider.calls shouldBe 1

        // The request was authorized at dispatch, but consent changed while HTTP was in flight.
        registry.fingerprint = "cfg-revoked"
        gate.complete(Unit)

        pending.await().isFailure shouldBe true
        snapshots.get(TITLE_ID) shouldBe null
        resolver.cached(TITLE_ID) shouldBe null

        // Re-enabling a source starts from its current authorization, not the stale result.
        registry.fingerprint = "cfg-reenabled"
        resolver.execute(TITLE_ID, forceRefresh = true).getOrThrow().title?.value shouldBe "Live"
        provider.calls shouldBe 2
        snapshots.get(TITLE_ID)?.configurationFingerprint shouldBe "cfg-reenabled"
    }

    @Test
    fun `provider details also refresh reported chapter count without a second provider call`() = runTest {
        val provider = CountingMetadataProvider()
        val counts = FakeReportedChapterCountRepository()
        val resolver = resolver(
            provider = provider,
            snapshots = FakeSnapshotRepository(),
            counts = counts,
            clock = { 20_000L },
            scope = backgroundScope,
        )

        resolver.execute(TITLE_ID, forceRefresh = true).getOrThrow()

        provider.calls shouldBe 1
        counts.values.single().chapterCount shouldBe 42
        counts.values.single().provider shouldBe "kitsu"
    }

    @Test
    fun `forced metadata refresh reuses cached supplemental rating`() = runTest {
        val provider = CountingMetadataProvider()
        val ratings = CountingRatingsProvider()
        val resolver = resolver(
            provider = provider,
            snapshots = FakeSnapshotRepository(),
            ratingProviders = listOf(ratings),
            clock = { 30_000L },
            scope = backgroundScope,
        )

        val first = resolver.execute(TITLE_ID, forceRefresh = true).getOrThrow()
        val second = resolver.execute(TITLE_ID, forceRefresh = true).getOrThrow()

        first.ratings.single().value.value shouldBe 8.4
        second.ratings shouldBe first.ratings
        provider.calls shouldBe 2
        ratings.calls shouldBe 1
    }

    @Test
    fun `search rating evidence enriches a fresh detail snapshot without another rating request`() = runTest {
        val provider = CountingMetadataProvider()
        val ratings = CountingRatingsProvider()
        val registry = FakeRegistry(provider, listOf(ratings))
        val cache = RatingEnrichmentCache(backgroundScope)
        val snapshots = FakeSnapshotRepository(
            CanonicalMetadataSnapshot(
                canonicalTitleId = TITLE_ID,
                configurationFingerprint = "cfg",
                metadata = ResolvedMetadata(externalIds = mapOf(IntegrationId("kitsu") to "k1")),
                refreshedAt = 29_000L,
            ),
        )
        val search = SearchIntegrations(registry, cache)
        val item = search.enrichRatings(listOf(CatalogItem("kitsu", "k1", "Search title"))).single()
        item.scores.single().ratingExternalId shouldBe "m1"
        item.externalIds["mal"] shouldBe null
        ratings.calls shouldBe 1

        val resolver = resolver(
            provider = provider,
            snapshots = snapshots,
            ratingProviders = listOf(ratings),
            registry = registry,
            ratingCache = cache,
            clock = { 30_000L },
            scope = backgroundScope,
        )
        val detail = resolver.execute(TITLE_ID).getOrThrow()
        detail.ratings.single().externalId shouldBe "m1"
        detail.ratings.single().value.value shouldBe item.scores.single().value
        detail.ratings.single().value.identityEvidence shouldBe RatingIdentityEvidence.CORROBORATED_RATING_ONLY
        detail.externalIds shouldBe mapOf(IntegrationId("kitsu") to "k1")
        provider.calls shouldBe 1
        ratings.calls shouldBe 1

        resolver.execute(TITLE_ID).getOrThrow() shouldBe detail
        provider.calls shouldBe 1
        ratings.calls shouldBe 1
    }

    @Test
    fun `snapshot overlay accepts only origin-compatible catalog rating evidence`() = runTest {
        val provider = CountingMetadataProvider()
        val ratings = CountingRatingsProvider()
        val registry = FakeRegistry(provider, listOf(ratings))
        val cache = RatingEnrichmentCache(backgroundScope)
        val metadata = ResolvedMetadata(
            externalIds = mapOf(IntegrationId("kitsu") to "k1"),
            publicationOrigins = mapOf(IntegrationId("kitsu") to "JP"),
        )
        val snapshots = FakeSnapshotRepository(CanonicalMetadataSnapshot(TITLE_ID, "cfg", metadata, 29_000L))
        val resolver = resolver(
            provider = provider,
            snapshots = snapshots,
            ratingProviders = listOf(ratings),
            registry = registry,
            ratingCache = cache,
            clock = { 30_000L },
            scope = backgroundScope,
        )
        val search = SearchIntegrations(registry, cache)
        val item = CatalogItem("kitsu", "k1", "Search title", country = "KR")
        search.enrichRatings(listOf(item))
        resolver.cached(TITLE_ID)?.ratings shouldBe emptyList()
        search.enrichRatings(listOf(item.copy(country = "Japan")))
        resolver.cached(TITLE_ID)?.ratings?.single()?.externalId shouldBe "m1"
        provider.calls shouldBe 0
    }

    @Test
    fun `retained origin contradiction survives partial refresh and blocks reading evidence`() = runTest {
        val provider = CountingMetadataProvider()
        val ratings = CountingRatingsProvider()
        val registry = FakeRegistry(provider, listOf(ratings))
        val cache = RatingEnrichmentCache(backgroundScope)
        val titles = FakeCanonicalTitleRepository().apply {
            linkedIds = mapOf("kitsu" to "k1", "anilist" to "a1")
        }
        val metadata = ResolvedMetadata(
            externalIds = mapOf(IntegrationId("kitsu") to "k1", IntegrationId("anilist") to "a1"),
            publicationOrigins = mapOf(IntegrationId("kitsu") to "JP", IntegrationId("anilist") to "KR"),
        )
        val snapshots = FakeSnapshotRepository(CanonicalMetadataSnapshot(TITLE_ID, "cfg", metadata, 29_000L))
        val resolver = resolver(
            provider = provider,
            snapshots = snapshots,
            ratingProviders = listOf(ratings),
            registry = registry,
            ratingCache = cache,
            clock = { 30_000L },
            scope = backgroundScope,
            titleRepository = titles,
        )
        val search = SearchIntegrations(registry, cache)
        val item = CatalogItem("kitsu", "k1", "Search title", externalIds = mapOf("anilist" to "a1"), country = "JP")
        val enriched = search.enrichRatings(listOf(item)).single()
        enriched.scores.single().provider shouldBe "mal"

        val refreshed = resolver.execute(TITLE_ID, forceRefresh = true).getOrThrow()
        refreshed.publicationOrigins shouldBe metadata.publicationOrigins
        refreshed.ratings shouldBe emptyList()
        resolver.resolveReadingIdentity(TITLE_ID).isFailure shouldBe true
        search.projectDetailRatings(listOf(enriched)).single().scores shouldBe emptyList()

        registry.fingerprint = "cfg-changed"
        resolver.resolveReadingIdentity(TITLE_ID).isFailure shouldBe true
        val afterSettingsChange = resolver.execute(TITLE_ID, forceRefresh = true).getOrThrow()
        afterSettingsChange.publicationOrigins shouldBe metadata.publicationOrigins
        afterSettingsChange.ratings shouldBe emptyList()
        titles.linkedIds shouldBe mapOf("kitsu" to "k1", "anilist" to "a1")
    }

    @Test
    fun `completed detail ratings replace visible catalog ratings without changing identities`() = runTest {
        val provider = CountingMetadataProvider()
        val ratings = CountingRatingsProvider()
        val registry = FakeRegistry(provider, listOf(ratings))
        val cache = RatingEnrichmentCache(backgroundScope)
        val resolver = resolver(
            provider = provider,
            snapshots = FakeSnapshotRepository(),
            ratingProviders = listOf(ratings),
            registry = registry,
            ratingCache = cache,
            clock = { 30_000L },
            scope = backgroundScope,
        )
        val search = SearchIntegrations(registry, cache)
        val item = CatalogItem("kitsu", "k1", "Search title")
        val other = item.copy(providerId = "k2")
        val quarantined = item.copy(hasIdentityConflict = true)
        val revision = search.detailRatingChanges.value

        resolver.execute(TITLE_ID, forceRefresh = true).getOrThrow()
        val projected = search.projectDetailRatings(listOf(item, other, quarantined))
        projected.first().scores.single().ratingExternalId shouldBe "m1"
        projected.first().externalIds shouldBe emptyMap()
        projected[1] shouldBe other
        projected[2] shouldBe quarantined
        (search.detailRatingChanges.value > revision) shouldBe true

        cache.rememberDetailRatings(mapOf("kitsu" to "k1"), emptyList(), "cfg")
        val cleared = search.projectDetailRatings(projected).first()
        cleared.scores shouldBe emptyList()
        cleared.score shouldBe null
        cleared.tsuzukiRating shouldBe null
        ratings.calls shouldBe 1
    }

    @Test
    fun `completed search evidence reaches already open detail through a local observer`() = runTest {
        val provider = CountingMetadataProvider()
        val ratings = CountingRatingsProvider()
        val registry = FakeRegistry(provider, listOf(ratings))
        val cache = RatingEnrichmentCache(backgroundScope)
        val snapshots = FakeSnapshotRepository(
            CanonicalMetadataSnapshot(
                TITLE_ID,
                "cfg",
                ResolvedMetadata(externalIds = mapOf(IntegrationId("kitsu") to "k1")),
                29_000L,
            ),
        )
        val resolver = resolver(
            provider = provider,
            snapshots = snapshots,
            ratingProviders = listOf(ratings),
            registry = registry,
            ratingCache = cache,
            clock = { 30_000L },
            scope = backgroundScope,
        )
        val observed = mutableListOf<ResolvedMetadata?>()
        backgroundScope.launch { resolver.observeTransferredRatings(TITLE_ID).collect { observed += it } }
        runCurrent()
        observed.last()?.ratings shouldBe emptyList()

        val search = SearchIntegrations(registry, cache)
        search.enrichRatings(listOf(CatalogItem("kitsu", "k1", "Search title")))
        runCurrent()

        observed.last()?.ratings?.single()?.externalId shouldBe "m1"
        resolver.cached(TITLE_ID)?.ratings?.single()?.externalId shouldBe "m1"
        snapshots.get(TITLE_ID)?.metadata?.ratings shouldBe emptyList()
        registry.fingerprint = "cfg-revoked"
        registry.changes.value++
        runCurrent()
        observed.last() shouldBe null
        resolver.cached(TITLE_ID) shouldBe null
        provider.calls shouldBe 0
        ratings.calls shouldBe 1
    }

    @Test
    fun `cache observer follows enrichment and rejects incompatible snapshots without remote work`() = runTest {
        val provider = CountingMetadataProvider()
        val snapshots = FakeSnapshotRepository()
        val registry = FakeRegistry(provider)
        val resolver = resolver(provider, snapshots, clock = { 1000L }, scope = backgroundScope, registry = registry)
        val observed = mutableListOf<Map<String, ResolvedMetadata>>()
        backgroundScope.launch { resolver.observeCached(listOf(TITLE_ID)).collect { observed += it } }
        runCurrent()
        observed.last() shouldBe emptyMap()
        val snapshot = CanonicalMetadataSnapshot(
            TITLE_ID,
            "cfg",
            ResolvedMetadata(
                startDate = ProvenancedMetadata("2022-05-04", IntegrationId("kitsu"), "k1"),
                externalIds = mapOf(IntegrationId("kitsu") to "k1"),
            ),
            1000L,
        )
        snapshots.upsertIfNewer(snapshot)
        runCurrent()
        observed.last().getValue(TITLE_ID).startDate?.value shouldBe "2022-05-04"
        snapshots.upsertIfNewer(snapshot.copy(configurationFingerprint = "incompatible", refreshedAt = 1001L))
        runCurrent()
        observed.last() shouldBe emptyMap()
        snapshots.invalidateTitle(TITLE_ID)
        runCurrent()
        observed.last() shouldBe emptyMap()
        provider.calls shouldBe 0
        snapshots.batchReadCount shouldBe 0
    }

    @Test
    fun `AniList metadata persists only with matching verified canonical identities`() = runTest {
        val provider = CountingMetadataProvider(providerId = "anilist")
        val counts = FakeReportedChapterCountRepository()
        val snapshots = FakeSnapshotRepository()
        val titles = FakeCanonicalTitleRepository().apply {
            linkedIds = mapOf("kitsu" to "k1", "anilist" to "a1")
        }
        val resolver = resolver(
            provider = provider,
            snapshots = snapshots,
            counts = counts,
            clock = { 20_000L },
            scope = backgroundScope,
            titleRepository = titles,
        )

        resolver.execute(TITLE_ID, forceRefresh = true).getOrThrow().title?.value shouldBe "Live"
        snapshots.get(TITLE_ID)?.metadata?.title?.providerId shouldBe IntegrationId("anilist")
        snapshots.get(TITLE_ID)?.metadata?.externalIds shouldBe
            mapOf(IntegrationId("kitsu") to "k1", IntegrationId("anilist") to "a1")
        counts.values.single().provider shouldBe "anilist"
        counts.values.single().chapterCount shouldBe 42

        titles.linkedIds = mapOf("kitsu" to "k1", "anilist" to "a2")
        resolver.cached(TITLE_ID) shouldBe null
        resolver.cached(listOf(TITLE_ID)) shouldBe emptyMap()
    }

    private fun resolver(
        provider: CountingMetadataProvider,
        snapshots: FakeSnapshotRepository,
        counts: FakeReportedChapterCountRepository = FakeReportedChapterCountRepository(),
        ratingProviders: List<RatingsProvider> = emptyList(),
        clock: () -> Long,
        scope: CoroutineScope,
        registry: FakeRegistry = FakeRegistry(provider, ratingProviders),
        ratingCache: RatingEnrichmentCache = RatingEnrichmentCache(
            scope = scope,
            clock = { 0L },
            positiveTtlMillis = 60_000L,
            negativeTtlMillis = 1_000L,
            maxEntries = 32,
        ),
        titleRepository: CanonicalTitleRepository = FakeCanonicalTitleRepository(),
    ) = ResolveCanonicalMetadata(
        canonicalTitleRepository = titleRepository,
        registry = registry,
        titleArtworkRepository = mockk(relaxed = true),
        diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
        snapshotRepository = snapshots,
        inFlightResolution = InFlightCanonicalMetadataResolution(scope),
        reportedChapterCountRepository = counts,
        clock = clock,
        metadataTtlMillis = 15_000L,
        ratingEnrichmentCache = ratingCache,
    )

    private class CountingMetadataProvider(
        private val gate: CompletableDeferred<Unit>? = null,
        providerId: String = "kitsu",
    ) : MetadataProvider {
        override val integrationId = IntegrationId(providerId)
        var calls = 0
        var unavailable = false

        override suspend fun getDetails(externalId: String): Result<CatalogItem> {
            calls++
            gate?.await()
            if (unavailable) return Result.failure(IllegalStateException("Temporary outage"))
            return Result.success(
                CatalogItem(
                    provider = integrationId.value,
                    providerId = externalId,
                    title = "Live",
                    chapterCount = 42,
                ),
            )
        }
    }

    private class FakeRegistry(
        private val provider: MetadataProvider,
        private val ratingProviders: List<RatingsProvider> = emptyList(),
    ) : IntegrationRegistry {
        var fingerprint = "cfg"
        val changes = MutableStateFlow(0L)
        override fun observeChanges(): Flow<Unit> = changes.map { Unit }
        var configurationFingerprintCalls = 0
        override fun configurationFingerprint(): String {
            configurationFingerprintCalls++
            return fingerprint
        }
        override fun searchProviders(): List<SearchProvider> = emptyList()
        override fun discoveryProviders(): List<DiscoveryProvider> = emptyList()
        override fun metadataProviders(): List<MetadataProvider> = listOf(provider)
        override fun metadataProviders(capability: IntegrationCapability): List<MetadataProvider> = listOf(provider)
        override fun chapterEvidenceProviders(): List<ChapterEvidenceProvider> = emptyList()
        override fun ratingsProviders(): List<RatingsProvider> = ratingProviders
        override fun trackingProviders(): List<TrackingProvider> = emptyList()
        override fun isGlobalCapabilityActive(
            integrationId: IntegrationId,
            capability: IntegrationCapability,
        ): Boolean = integrationId == provider.integrationId ||
            (capability == IntegrationCapability.RATINGS && ratingProviders.any { it.integrationId == integrationId })
    }

    private class CountingRatingsProvider : RatingsProvider {
        override val integrationId = IntegrationId("mal")
        var calls = 0

        override suspend fun ratings(externalId: String): Result<List<ExternalRating>> =
            Result.success(emptyList())

        override suspend fun ratingFor(item: CatalogItem): Result<CatalogRatingMatch?> {
            calls++
            return Result.success(
                CatalogRatingMatch(
                    externalId = "m1",
                    rating = ExternalRating(
                        providerId = "mal",
                        label = "MAL",
                        value = 8.4,
                        scaleMax = 10.0,
                    ),
                    verifiedIdentity = false,
                ),
            )
        }
    }

    private class FakeSnapshotRepository(
        initial: CanonicalMetadataSnapshot? = null,
        additional: List<CanonicalMetadataSnapshot> = emptyList(),
    ) : CanonicalMetadataSnapshotRepository {
        private val snapshots = (listOfNotNull(initial) + additional)
            .associateByTo(mutableMapOf(), CanonicalMetadataSnapshot::canonicalTitleId)
        private val updates = MutableStateFlow(snapshots.toMap())
        override fun observeMany(canonicalTitleIds: Collection<String>): Flow<Map<String, CanonicalMetadataSnapshot>> =
            updates.map { snapshot -> snapshot.filterKeys { it in canonicalTitleIds } }

        var batchReadCount = 0
            private set
        var lastBatchIds = emptyList<String>()
            private set

        override suspend fun get(canonicalTitleId: String): CanonicalMetadataSnapshot? =
            snapshots[canonicalTitleId]

        override suspend fun getMany(canonicalTitleIds: Collection<String>): Map<String, CanonicalMetadataSnapshot> {
            batchReadCount++
            lastBatchIds = canonicalTitleIds.toList()
            return canonicalTitleIds.mapNotNull { id -> snapshots[id]?.let { id to it } }.toMap()
        }

        override suspend fun upsertIfNewer(snapshot: CanonicalMetadataSnapshot): CanonicalMetadataSnapshot {
            val current = snapshots[snapshot.canonicalTitleId]
            if (current == null || snapshot.refreshedAt >= current.refreshedAt) {
                snapshots[snapshot.canonicalTitleId] = snapshot
            }
            updates.value = snapshots.toMap()
            return snapshots.getValue(snapshot.canonicalTitleId)
        }

        override suspend fun invalidateTitle(canonicalTitleId: String) {
            snapshots.remove(canonicalTitleId)
            updates.value = snapshots.toMap()
        }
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

    private class FakeCanonicalTitleRepository : CanonicalTitleRepository {
        private val links = MutableStateFlow(listOf("kitsu" to "k1"))
        var identityCreatedAt = 1L
        var linkedIds: Map<String, String>
            get() = links.value.toMap()
            set(value) {
                links.value = value.toList()
            }
        var linkedRows: List<Pair<String, String>>
            get() = links.value
            set(value) {
                links.value = value
            }

        override fun observeExternalIdentitiesByTitles(
            canonicalTitleIds: Collection<String>,
        ): Flow<Map<String, List<ExternalIdentity>>> = links.map { current ->
            canonicalTitleIds.distinct().associateWith { titleId ->
                current.map { (provider, externalId) ->
                    ExternalIdentity(titleId, provider, externalId, true, 1L)
                }
            }
        }
        override suspend fun getById(id: String): CanonicalTitle? = null
        override fun getByIdAsFlow(id: String): Flow<CanonicalTitle?> = emptyFlow()
        override suspend fun getByExternalIdentity(provider: String, externalId: String): CanonicalTitle? = null
        override suspend fun getExternalIdentities(canonicalTitleId: String): List<ExternalIdentity> =
            linkedRows.map { (provider, externalId) ->
                ExternalIdentity(canonicalTitleId, provider, externalId, true, identityCreatedAt)
            }
        override suspend fun getOrCreateByExternalIdentity(
            title: CanonicalTitle,
            identity: ExternalIdentity,
        ): CanonicalTitle = error("Not used")
        override suspend fun insert(title: CanonicalTitle) = error("Not used")
        override suspend fun addExternalIdentity(identity: ExternalIdentity) = error("Not used")
    }

    private companion object {
        const val TITLE_ID = "title"
    }
}
