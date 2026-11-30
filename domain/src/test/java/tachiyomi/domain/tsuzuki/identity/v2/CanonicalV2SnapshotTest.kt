package tachiyomi.domain.tsuzuki.identity.v2

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.integration.ChapterEvidenceProvider
import tachiyomi.domain.tsuzuki.integration.DiscoveryProvider
import tachiyomi.domain.tsuzuki.integration.IntegrationId
import tachiyomi.domain.tsuzuki.integration.IntegrationRegistry
import tachiyomi.domain.tsuzuki.integration.MetadataProvider
import tachiyomi.domain.tsuzuki.integration.RatingsProvider
import tachiyomi.domain.tsuzuki.integration.SearchProvider
import tachiyomi.domain.tsuzuki.integration.TrackingProvider

class CanonicalV2SnapshotTest {
    private val anchor = EvidenceRef("kitsu", EvidenceEntity.WORK, "1")
    private val rival = EvidenceRef("mal", EvidenceEntity.WORK, "2")
    private val seed = WorkEvidence(
        anchor,
        ObservationState.COMPLETE,
        1,
        titles = setOf("Work", "Alternate"),
    )
    private val candidate = WorkEvidence(
        rival,
        ObservationState.COMPLETE,
        2,
        titles = setOf("Alternate"),
        publishedLinks = setOf(anchor),
    )

    private fun report(
        ref: EvidenceRef,
        query: String,
        state: CatalogCaptureState,
        verified: Boolean,
    ) = CatalogCaptureReport(
        ref.provider,
        query,
        state,
        1,
        setOf(ref),
        setOf(ref),
        if (verified) setOf(ref) else emptySet(),
    )

    private fun original(previous: WorkEvidence? = null): ByteArray {
        val counts = AcquisitionCounts(0, 0, 0, 0)
        val capture = CatalogEvidenceCapture(
            EvidenceReplay(works = listOfNotNull(seed, previous)),
            listOf(
                report(anchor, "Work", CatalogCaptureState.COMPLETE, true),
                report(rival, "Work", CatalogCaptureState.PARTIAL, previous?.state == ObservationState.COMPLETE),
            ),
        )
        val paired = PairedCatalogCapture(
            title = "Work",
            format = "MANGA",
            v1 = V1CatalogTape(providers = listOf("kitsu", "mal"), calls = emptyList()),
            v2 = capture,
            acquisition = SharedAcquisitionReport(counts, counts, counts),
        )
        return Json.encodeToString(PairedCatalogCapture.serializer(), paired).encodeToByteArray()
    }

    private fun supplemental(original: ByteArray, detail: WorkEvidence = candidate): ByteArray {
        val plan = PlanSupplementalDiscovery().execute(original, EvaluateCatalogReplay.sha256(original))
        val capture = CatalogEvidenceCapture(
            EvidenceReplay(works = listOf(detail)),
            listOf(report(rival, "Alternate", CatalogCaptureState.COMPLETE, true)),
        )
        return Json.encodeToString(
            SupplementalDiscoveryCapture.serializer(),
            SupplementalDiscoveryCapture(plan, capture),
        ).encodeToByteArray()
    }

    private fun merge(original: ByteArray, extra: ByteArray) = ReconcileCatalogSnapshots().execute(
        original,
        EvaluateCatalogReplay.sha256(original),
        extra,
        EvaluateCatalogReplay.sha256(extra),
    )

    @Test
    fun `new complete detail does not erase the original incomplete search`() {
        val first = original()
        val result = merge(first, supplemental(first))
        result.capture.replay.works.toSet() shouldBe setOf(seed, candidate)
        result.capture.reports.size shouldBe 3
        result.capture.resolve(anchor).corroborated shouldBe emptySet()
        result.provenance.single { it.ref == rival }.sources shouldBe setOf(result.supplementalSha256)
    }

    @Test
    fun `contradictory complete details are quarantined rather than replaced`() {
        val first = original(candidate.copy(titles = setOf("Different")))
        val result = merge(first, supplemental(first))
        result.capture.replay.works.single { it.ref == rival }.state shouldBe ObservationState.PARTIAL
        result.capture.reports.filter { it.provider == "mal" }.all {
            it.state == CatalogCaptureState.PARTIAL && it.verifiedDetails.isEmpty()
        } shouldBe true
        val proof = result.provenance.single { it.ref == rival }
        proof.contradictory shouldBe true
        proof.sources.size shouldBe 2
    }

    @Test
    fun `identical facts with different timestamps preserve both provenance references`() {
        val first = original(candidate.copy(observedAt = 1))
        val result = merge(first, supplemental(first))
        result.provenance.single { it.ref == rival }.contradictory shouldBe false
        result.provenance.single { it.ref == rival }.sources.size shouldBe 2
        result.capture.replay.works.single { it.ref == rival }.observedAt shouldBe 1
    }

    @Test
    fun `coverage gain is unique and never turns incomplete acquisition into approval`() {
        val first = original()
        val extra = supplemental(first)
        val report = AnalyzeCombinedCapture().execute(
            first,
            EvaluateCatalogReplay.sha256(first),
            extra,
            EvaluateCatalogReplay.sha256(extra),
        )
        val mal = report.coverage.single { it.provider == "mal" }
        mal.original shouldBe SnapshotCoverage(1, 0, 0, 1)
        mal.combined shouldBe SnapshotCoverage(1, 1, 1, 1)
        report.anchors shouldBe listOf(anchor)
        report.decisions.none { it.proposed } shouldBe true
        report.oracleStatus shouldBe "UNREVIEWED"
    }

    @Test
    fun `quarantined details reduce verified coverage instead of silently improving it`() {
        val first = original(candidate.copy(titles = setOf("Different")))
        val extra = supplemental(first)
        val report = AnalyzeCombinedCapture().execute(
            first,
            EvaluateCatalogReplay.sha256(first),
            extra,
            EvaluateCatalogReplay.sha256(extra),
        )
        val mal = report.coverage.single { it.provider == "mal" }
        mal.original.verified shouldBe 1
        mal.combined.verified shouldBe 0
        report.quarantined shouldBe listOf(rival)
    }

    private fun review() = IndependentWorkReview(
        anchor,
        rival,
        ReplayOracleState.CONFIRMED,
        listOf("https://example.org/work/1", "https://example.net/work/2"),
        "Synthetic fixture only",
    )

    @Test
    fun `external review cannot promote an incomplete original acquisition`() {
        val first = original()
        val extra = supplemental(first)
        val packet = IndependentSnapshotReviews(
            EvaluateCatalogReplay.sha256(first),
            EvaluateCatalogReplay.sha256(extra),
            listOf(review()),
        )
        val results = EvaluateIndependentSnapshotReviews().execute(first, extra, packet)
        results.single().verdict shouldBe ReviewedPairVerdict.NOT_REPLAYABLE
    }

    @Test
    fun `review cannot use duplicate reversed pairs or one source host`() {
        val review = review()
        shouldThrow<IllegalArgumentException> {
            review.copy(references = listOf("https://example.org/a", "https://www.example.org/b"))
        }
        shouldThrow<IllegalArgumentException> {
            IndependentSnapshotReviews(
                "a".repeat(64),
                "b".repeat(64),
                listOf(review, review.copy(anchor = rival, candidate = anchor)),
            )
        }
    }

    @Test
    fun `review packet must identify the exact supplemental artifact`() {
        val first = original()
        val extra = supplemental(first)
        val packet = IndependentSnapshotReviews(
            EvaluateCatalogReplay.sha256(first),
            "0".repeat(64),
            listOf(review()),
        )
        shouldThrow<IllegalArgumentException> {
            EvaluateIndependentSnapshotReviews().execute(first, extra, packet)
        }
    }

    @Test
    fun `verified detail is never redundantly queued and partial singleton is not a hint`() {
        val first = original()
        val extra = supplemental(first)
        val plan = PlanDetailInvestigation().execute(
            first,
            EvaluateCatalogReplay.sha256(first),
            extra,
            EvaluateCatalogReplay.sha256(extra),
        )
        plan.targets shouldBe emptyList()
    }

    @Test
    fun `quarantined detail is not automatically queued for replacement`() {
        val first = original(candidate.copy(titles = setOf("Different")))
        val extra = supplemental(first)
        val plan = PlanDetailInvestigation().execute(
            first,
            EvaluateCatalogReplay.sha256(first),
            extra,
            EvaluateCatalogReplay.sha256(extra),
        )
        plan.targets shouldBe emptyList()
    }

    private fun investigationInputs(): Pair<ByteArray, ByteArray> {
        val paired = Json.decodeFromString<PairedCatalogCapture>(original().decodeToString())
        val changed = paired.copy(
            v2 = paired.v2.copy(
                replay = EvidenceReplay(works = listOf(seed.copy(publishedLinks = setOf(rival)))),
            ),
        )
        val first = Json.encodeToString(PairedCatalogCapture.serializer(), changed).encodeToByteArray()
        val plan = PlanSupplementalDiscovery().execute(first, EvaluateCatalogReplay.sha256(first))
        val extra = SupplementalDiscoveryCapture(
            plan,
            CatalogEvidenceCapture(
                EvidenceReplay(works = emptyList()),
                listOf(
                    CatalogCaptureReport(
                        "mal",
                        "Alternate",
                        CatalogCaptureState.COMPLETE,
                        1,
                        setOf(rival),
                        emptySet(),
                        emptySet(),
                    ),
                ),
            ),
        )
        return first to Json.encodeToString(SupplementalDiscoveryCapture.serializer(), extra).encodeToByteArray()
    }

    private fun detailRegistry(returnedId: String, requested: MutableList<String>) = object : IntegrationRegistry {
        override fun searchProviders(): List<SearchProvider> = error("Search must not be accessed")
        override fun metadataProviders(): List<MetadataProvider> = listOf(
            object : MetadataProvider {
                override val integrationId = IntegrationId("mal")
                override suspend fun getDetails(externalId: String): Result<CatalogItem> {
                    requested += externalId
                    return Result.success(
                        CatalogItem("mal", returnedId, "Work!", format = CatalogItemFormat.MANGA),
                    )
                }
            },
        )
        override fun discoveryProviders(): List<DiscoveryProvider> = emptyList()
        override fun chapterEvidenceProviders(): List<ChapterEvidenceProvider> = emptyList()
        override fun ratingsProviders(): List<RatingsProvider> = emptyList()
        override fun trackingProviders(): List<TrackingProvider> = emptyList()
    }

    @Test
    fun `published crosswalk and complete singleton queue one detail without search`() = runTest {
        val (first, extra) = investigationInputs()
        val calls = mutableListOf<String>()
        val result = CaptureInvestigatedDetails(detailRegistry("2", calls)) { 9 }.execute(
            first,
            EvaluateCatalogReplay.sha256(first),
            extra,
            EvaluateCatalogReplay.sha256(extra),
        )
        calls shouldBe listOf("2")
        result.plan.targets.single().reasons shouldBe setOf(
            DetailInvestigationReason.PUBLISHED_CROSSWALK_TARGET,
            DetailInvestigationReason.SINGLE_COMPLETE_SEARCH_RESULT,
        )
        result.details.single().work.ref shouldBe rival
        result.details.single().work.state shouldBe ObservationState.COMPLETE
        result.details.single().work.creditsComplete shouldBe false
    }

    @Test
    fun `detail response with wrong ID is partial not substituted`() = runTest {
        val (first, extra) = investigationInputs()
        val calls = mutableListOf<String>()
        val result = CaptureInvestigatedDetails(detailRegistry("99", calls)) { 9 }.execute(
            first,
            EvaluateCatalogReplay.sha256(first),
            extra,
            EvaluateCatalogReplay.sha256(extra),
        )
        calls shouldBe listOf("2")
        result.details.single().work.ref shouldBe rival
        result.details.single().work.state shouldBe ObservationState.PARTIAL
    }

    @Test
    fun `investigated published relation preserves original incomplete search`() = runTest {
        val (first, extra) = investigationInputs()
        val result = CaptureInvestigatedDetails(detailRegistry("2", mutableListOf())) { 9 }.execute(
            first,
            EvaluateCatalogReplay.sha256(first),
            extra,
            EvaluateCatalogReplay.sha256(extra),
        )
        val bytes = Json.encodeToString(DetailInvestigationCapture.serializer(), result).encodeToByteArray()
        val diagnostic = AnalyzeInvestigatedDetails().execute(
            first,
            extra,
            bytes,
            EvaluateCatalogReplay.sha256(first),
            EvaluateCatalogReplay.sha256(extra),
            EvaluateCatalogReplay.sha256(bytes),
        )
        val relation = diagnostic.relations.single()
        relation.relation shouldBe WorkRelation.PUBLISHED_LINK.name
        relation.originalSearchComplete shouldBe false
        relation.supplementalSearchComplete shouldBe true
        diagnostic.oracleStatus shouldBe "UNREVIEWED"
        val pair = diagnostic.pairs.single()
        pair.forward shouldBe WorkRelation.PUBLISHED_LINK.name
        pair.reverse shouldBe WorkRelation.PUBLISHED_LINK.name
        pair.sharedTitleHints shouldBe setOf("work")
        pair.missingCompleteCredits shouldBe true
    }

    @Test
    fun `failed exact detail cannot donate published link proof`() = runTest {
        val (first, extra) = investigationInputs()
        val result = CaptureInvestigatedDetails(detailRegistry("99", mutableListOf())) { 9 }.execute(
            first,
            EvaluateCatalogReplay.sha256(first),
            extra,
            EvaluateCatalogReplay.sha256(extra),
        )
        val bytes = Json.encodeToString(DetailInvestigationCapture.serializer(), result).encodeToByteArray()
        val diagnostic = AnalyzeInvestigatedDetails().execute(
            first,
            extra,
            bytes,
            EvaluateCatalogReplay.sha256(first),
            EvaluateCatalogReplay.sha256(extra),
            EvaluateCatalogReplay.sha256(bytes),
        )
        diagnostic.relations.single().relation shouldBe WorkRelation.INCOMPLETE.name
        diagnostic.relations.single().detailState shouldBe ObservationState.PARTIAL
    }

    @Test
    fun `different original artifact cannot authorize the supplemental capture`() {
        val first = original()
        val extra = supplemental(first)
        shouldThrow<IllegalArgumentException> {
            merge(original(candidate), extra)
        }
    }
}
