package tachiyomi.domain.tsuzuki.catalog.cache

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.catalog.model.CatalogIdentityEvidence
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogMetadataEvidence
import tachiyomi.domain.tsuzuki.catalog.model.CatalogScore
import tachiyomi.domain.tsuzuki.integration.IntegrationId
import tachiyomi.domain.tsuzuki.integration.RatingsProvider
import tachiyomi.domain.tsuzuki.integration.model.CatalogRatingMatch
import tachiyomi.domain.tsuzuki.integration.model.ExternalRating

class RatingEnrichmentCacheTest {

    @Test
    fun `known exact provider identity bypasses identity resolver`() = runTest {
        val provider = CountingRatingsProvider()
        val cache = cache()

        val ids = cache.resolveExternalIds(
            item = item(externalIds = mapOf("mal" to "m1")),
            provider = provider,
            configurationFingerprint = "cfg",
        ).getOrThrow()

        ids["mal"] shouldBe "m1"
        provider.resolveCalls shouldBe 0
    }

    @Test
    fun `simultaneous rating requests share one provider call`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val provider = CountingRatingsProvider(ratingGate = gate)
        val cache = cache()
        val identified = item(externalIds = mapOf("mal" to "m1"))

        val first = async {
            cache.ratingFor(identified, provider, "cfg").getOrThrow()
        }
        val second = async {
            cache.ratingFor(identified, provider, "cfg").getOrThrow()
        }
        runCurrent()

        provider.ratingCalls shouldBe 1
        gate.complete(Unit)
        first.await()?.rating?.value shouldBe 8.4
        second.await()?.rating?.value shouldBe 8.4
        provider.ratingCalls shouldBe 1
    }

    @Test
    fun `canceling the last rating waiter cancels orphaned provider work`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val providerCancelled = CompletableDeferred<Unit>()
        val provider = CountingRatingsProvider(
            ratingGate = gate,
            onRatingCancelled = { providerCancelled.complete(Unit) },
        )
        val cache = cache()
        val identified = item(externalIds = mapOf("mal" to "m1"))

        val waiter = async {
            cache.ratingFor(identified, provider, "cfg")
        }
        runCurrent()
        provider.ratingCalls shouldBe 1

        waiter.cancelAndJoin()
        runCurrent()

        providerCancelled.isCompleted shouldBe true
    }

    @Test
    fun `canceling one shared rating waiter keeps provider work for the remaining waiter`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val providerCancelled = CompletableDeferred<Unit>()
        val provider = CountingRatingsProvider(
            ratingGate = gate,
            onRatingCancelled = { providerCancelled.complete(Unit) },
        )
        val cache = cache()
        val identified = item(externalIds = mapOf("mal" to "m1"))

        val first = async { cache.ratingFor(identified, provider, "cfg") }
        val second = async { cache.ratingFor(identified, provider, "cfg") }
        runCurrent()
        provider.ratingCalls shouldBe 1

        first.cancelAndJoin()
        runCurrent()
        providerCancelled.isCompleted shouldBe false

        gate.complete(Unit)
        second.await().getOrThrow()?.rating?.value shouldBe 8.4
        providerCancelled.isCompleted shouldBe false
    }

    @Test
    fun `a new waiter restarts provider work after an orphaned request was cancelled`() = runTest {
        val firstGate = CompletableDeferred<Unit>()
        val providerCancelled = CompletableDeferred<Unit>()
        val provider = CountingRatingsProvider(
            ratingGate = firstGate,
            onRatingCancelled = { providerCancelled.complete(Unit) },
        )
        val cache = cache()
        val identified = item(externalIds = mapOf("mal" to "m1"))

        val first = async { cache.ratingFor(identified, provider, "cfg") }
        runCurrent()
        first.cancelAndJoin()
        runCurrent()
        providerCancelled.isCompleted shouldBe true

        provider.ratingGate = null
        cache.ratingFor(identified, provider, "cfg").getOrThrow()?.rating?.value shouldBe 8.4
        provider.ratingCalls shouldBe 2
    }

    @Test
    fun `cancelled worker scope completes rating and identity waiters without hanging`() = runTest {
        val worker = Job().apply { cancel() }
        val cache = RatingEnrichmentCache(
            scope = CoroutineScope(backgroundScope.coroutineContext + worker),
            clock = { 0L },
            positiveTtlMillis = 1_000L,
            negativeTtlMillis = 100L,
            maxEntries = 16,
        )
        val provider = CountingRatingsProvider()

        repeat(2) {
            val rating = withTimeout(1_000L) { cache.ratingFor(item(emptyMap()), provider, "cfg") }
            val identity = withTimeout(1_000L) { cache.resolveExternalIds(item(emptyMap()), provider, "cfg") }
            (rating.exceptionOrNull() is CancellationException) shouldBe true
            (identity.exceptionOrNull() is CancellationException) shouldBe true
        }
        provider.ratingCalls shouldBe 0
        provider.resolveCalls shouldBe 0
    }

    @Test
    fun `negative rating cache expires sooner than a positive cache`() = runTest {
        var now = 0L
        val provider = CountingRatingsProvider(match = null)
        val cache = RatingEnrichmentCache(
            scope = backgroundScope,
            clock = { now },
            positiveTtlMillis = 1_000L,
            negativeTtlMillis = 100L,
            maxEntries = 16,
        )
        val identified = item(externalIds = mapOf("mal" to "m1"))

        cache.ratingFor(identified, provider, "cfg").getOrThrow() shouldBe null
        now = 99L
        cache.ratingFor(identified, provider, "cfg").getOrThrow() shouldBe null
        provider.ratingCalls shouldBe 1

        now = 101L
        cache.ratingFor(identified, provider, "cfg").getOrThrow() shouldBe null
        provider.ratingCalls shouldBe 2
    }

    @Test
    fun `configuration fingerprint isolates cached rating results`() = runTest {
        val provider = CountingRatingsProvider()
        val cache = cache()
        val identified = item(externalIds = mapOf("mal" to "m1"))

        cache.ratingFor(identified, provider, "cfg-a").getOrThrow()
        cache.ratingFor(identified, provider, "cfg-a").getOrThrow()
        provider.ratingCalls shouldBe 1

        cache.ratingFor(identified, provider, "cfg-b").getOrThrow()
        provider.ratingCalls shouldBe 2
    }

    @Test
    fun `exact rating cache is shared across catalog and detail representations`() = runTest {
        val provider = CountingRatingsProvider()
        val cache = cache()
        val catalog = item(externalIds = mapOf("mal" to "m1"))
        val detail = CatalogItem("mal", "m1", "Another title", titles = mapOf("en" to "Alias"))

        cache.ratingFor(catalog, provider, "cfg").getOrThrow()?.rating?.value shouldBe 8.4
        cache.ratingFor(detail, provider, "cfg").getOrThrow()?.rating?.value shouldBe 8.4
        provider.ratingCalls shouldBe 1
    }

    @Test
    fun `exact rating cache isolates different native IDs`() = runTest {
        val provider = CountingRatingsProvider()
        val cache = cache()
        cache.ratingFor(item(mapOf("mal" to "m1")), provider, "cfg").getOrThrow()
        cache.ratingFor(item(mapOf("mal" to "m2")), provider, "cfg").getOrThrow()
        provider.ratingCalls shouldBe 2
    }

    @Test
    fun `mismatched native rating responses are not cached`() = runTest {
        val provider = CountingRatingsProvider()
        val cache = cache()
        val identified = item(mapOf("mal" to "m2"))

        cache.ratingFor(identified, provider, "cfg").getOrThrow()
        cache.ratingFor(identified, provider, "cfg").getOrThrow()
        provider.ratingCalls shouldBe 2
    }

    @Test
    fun `unanchored rating requests retain bibliographic cache isolation`() = runTest {
        val provider = CountingRatingsProvider()
        val cache = cache()
        val first = item(emptyMap())
        cache.ratingFor(first, provider, "cfg").getOrThrow()
        cache.ratingFor(first.copy(authors = listOf("Other author")), provider, "cfg").getOrThrow()
        provider.ratingCalls shouldBe 2
    }

    @Test
    fun `unanchored rating cache isolates different country evidence`() = runTest {
        val provider = CountingRatingsProvider()
        val cache = cache()
        val first = item(emptyMap()).copy(country = "KR")
        cache.ratingFor(first, provider, "cfg").getOrThrow()
        cache.ratingFor(first.copy(country = "JP"), provider, "cfg").getOrThrow()
        provider.ratingCalls shouldBe 2
    }

    @Test
    fun `unanchored rating cache isolates retained origins without a displayed country`() = runTest {
        val provider = CountingRatingsProvider()
        val cache = cache()
        val first = item(emptyMap())
        fun withOrigin(country: String) = first.copy(
            metadataEvidence = listOf(
                CatalogMetadataEvidence(first.provider, first.providerId, CatalogItemFormat.UNKNOWN, country),
            ),
        )

        cache.ratingFor(withOrigin("KR"), provider, "cfg").getOrThrow()
        cache.ratingFor(withOrigin("JP"), provider, "cfg").getOrThrow()
        cache.ratingFor(withOrigin("Japan"), provider, "cfg").getOrThrow()
        cache.ratingFor(first, provider, "cfg").getOrThrow()
        provider.ratingCalls shouldBe 3
    }

    @Test
    fun `conflicting identity evidence cannot consume or seed a rating cache`() = runTest {
        val provider = CountingRatingsProvider()
        val cache = cache()
        val identified = item(mapOf("mal" to "m1"))
        val anchors = identified.externalIds + (identified.provider to identified.providerId)
        cache.ratingFor(identified, provider, "cfg").getOrThrow()?.rating?.value shouldBe 8.4
        cache.rememberDetailRatings(anchors, listOf(CatalogScore("mal", 8.4, 10.0)), "cfg")
        val unsafe = listOf(
            identified.copy(identityConflict = true),
            identified.copy(hasIdentityConflict = true),
            identified.copy(identityEvidence = listOf(CatalogIdentityEvidence("kitsu", "k1", "mal", "m2"))),
        )
        for (row in unsafe) {
            cache.resolveExternalIds(row, provider, "cfg").getOrThrow() shouldBe emptyMap()
            cache.ratingFor(row, provider, "cfg").getOrThrow() shouldBe null
            cache.detailRatingsFor(row, "cfg") shouldBe null
            cache.rememberCorroborated(
                row,
                listOf(CatalogRatingMatch("a1", ExternalRating("anilist", "AniList", 84.0, 100.0), false)),
                "cfg",
            )
        }
        cache.corroboratedFor(anchors, "anilist", "cfg") shouldBe null
        provider.ratingCalls shouldBe 1
        provider.resolveCalls shouldBe 0
        cache.detailRatingsFor(identified, "cfg") shouldBe listOf(CatalogScore("mal", 8.4, 10.0))
    }

    @Test
    fun `corroborated handoff retains evidence only for identical verified anchors and configuration`() = runTest {
        var now = 0L
        val cache = RatingEnrichmentCache(
            scope = backgroundScope,
            clock = { now },
            positiveTtlMillis = 1_000L,
            negativeTtlMillis = 100L,
            maxEntries = 16,
        )
        val work = item(emptyMap())
        val match = CatalogRatingMatch("m1", ExternalRating("mal", "MAL", 8.4, 10.0, 123), false)
        val anchors = mapOf("kitsu" to "k1")
        cache.rememberCorroborated(work, listOf(match), "cfg")

        cache.corroboratedFor(anchors, "mal", "cfg") shouldBe match
        cache.corroboratedFor(anchors, "mal", "other") shouldBe null
        cache.corroboratedFor(mapOf("kitsu" to "k2"), "mal", "cfg") shouldBe null
        cache.corroboratedFor(anchors + ("mal" to "m1"), "mal", "cfg") shouldBe null
        now = 1_001L
        cache.corroboratedFor(anchors, "mal", "cfg") shouldBe null
    }

    @Test
    fun `cross-screen rating caches require the same normalized publication origin`() = runTest {
        val cache = cache()
        val work = item(emptyMap()).copy(country = "JP")
        val match = CatalogRatingMatch("m1", ExternalRating("mal", "MAL", 8.4, 10.0), false)
        val anchors = mapOf("kitsu" to "k1")
        val scores = listOf(CatalogScore("mal", 8.4, 10.0))
        cache.rememberCorroborated(work, listOf(match), "cfg")
        cache.rememberDetailRatings(anchors, scores, "cfg", "Japan")

        cache.corroboratedFor(anchors, "mal", "cfg", "Japan") shouldBe match
        cache.corroboratedFor(anchors, "mal", "cfg", "KR") shouldBe null
        cache.corroboratedFor(anchors, "mal", "cfg") shouldBe null
        cache.detailRatingsFor(work, "cfg") shouldBe scores
        cache.detailRatingsFor(work.copy(country = "KR"), "cfg") shouldBe null
        cache.detailRatingsFor(work.copy(country = null), "cfg") shouldBe null
    }

    @Test
    fun `conflicting identity revokes both handoffs and rejects late writers`() = runTest {
        val cache = cache()
        val work = item(emptyMap()).copy(country = "JP")
        val match = CatalogRatingMatch("m1", ExternalRating("mal", "MAL", 8.4, 10.0), false)
        val anchors = mapOf("kitsu" to "k1")
        val scores = listOf(CatalogScore("mal", 8.4, 10.0))
        cache.rememberCorroborated(work, listOf(match), "cfg")
        cache.rememberDetailRatings(anchors, scores, "cfg", "JP")
        val previousRevision = cache.detailRatingChanges.value

        cache.blockConflictingTransfers(anchors, "cfg")
        cache.rememberCorroborated(work, listOf(match), "cfg")
        cache.rememberDetailRatings(anchors, scores, "cfg", "JP")

        cache.hasBlockedTransfers(work, "cfg") shouldBe true
        cache.corroboratedFor(anchors, "mal", "cfg", "JP") shouldBe null
        cache.detailRatingsFor(work, "cfg") shouldBe null
        (cache.detailRatingChanges.value > previousRevision) shouldBe true
        val blockedRevision = cache.detailRatingChanges.value
        cache.blockConflictingTransfers(anchors, "cfg")
        cache.detailRatingChanges.value shouldBe blockedRevision
        cache.hasBlockedTransfers(work, "other") shouldBe false

        cache.rememberCorroborated(work, listOf(match), "other")
        cache.corroboratedFor(anchors, "mal", "other", "JP") shouldBe match
    }

    @Test
    fun `quarantined catalog rows cannot seed corroborated handoff`() = runTest {
        val cache = cache()
        val match = CatalogRatingMatch("m1", ExternalRating("mal", "MAL", 8.4, 10.0), false)
        cache.rememberCorroborated(item(emptyMap()).copy(hasIdentityConflict = true), listOf(match), "cfg")
        cache.corroboratedFor(mapOf("kitsu" to "k1"), "mal", "cfg") shouldBe null
    }

    private fun kotlinx.coroutines.test.TestScope.cache() = RatingEnrichmentCache(
        scope = backgroundScope,
        clock = { 0L },
        positiveTtlMillis = 1_000L,
        negativeTtlMillis = 100L,
        maxEntries = 16,
    )

    private fun item(externalIds: Map<String, String>) = CatalogItem(
        provider = "kitsu",
        providerId = "k1",
        title = "Work",
        externalIds = externalIds,
        startDate = "2020-01-01",
        authors = listOf("Author"),
    )

    private class CountingRatingsProvider(
        var ratingGate: CompletableDeferred<Unit>? = null,
        private val onRatingCancelled: () -> Unit = {},
        private val match: CatalogRatingMatch? = CatalogRatingMatch(
            externalId = "m1",
            rating = ExternalRating(
                providerId = "mal",
                label = "MAL",
                value = 8.4,
                scaleMax = 10.0,
            ),
        ),
    ) : RatingsProvider {
        override val integrationId = IntegrationId("mal")
        var resolveCalls = 0
        var ratingCalls = 0

        override suspend fun resolveExternalIds(item: CatalogItem): Result<Map<String, String>> {
            resolveCalls++
            return Result.success(mapOf("mal" to "m1"))
        }

        override suspend fun ratings(externalId: String): Result<List<ExternalRating>> =
            Result.success(emptyList())

        override suspend fun ratingFor(item: CatalogItem): Result<CatalogRatingMatch?> {
            ratingCalls++
            try {
                ratingGate?.await()
            } catch (error: CancellationException) {
                onRatingCancelled()
                throw error
            }
            return Result.success(match)
        }
    }
}
