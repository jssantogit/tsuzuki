package tachiyomi.domain.tsuzuki.identity.v2

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test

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

    @Test
    fun `different original artifact cannot authorize the supplemental capture`() {
        val first = original()
        val extra = supplemental(first)
        shouldThrow<IllegalArgumentException> {
            merge(original(candidate), extra)
        }
    }
}
