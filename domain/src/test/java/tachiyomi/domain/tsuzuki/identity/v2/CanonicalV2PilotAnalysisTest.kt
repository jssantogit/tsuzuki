package tachiyomi.domain.tsuzuki.identity.v2

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogQuery

class CanonicalV2PilotAnalysisTest {
    private val mal = EvidenceRef("mal", EvidenceEntity.WORK, "1")
    private val kitsu = EvidenceRef("kitsu", EvidenceEntity.WORK, "2")
    private val analyzer = AnalyzePairedCapture()

    private fun input(partial: Boolean = false, linked: Boolean = true): ByteArray {
        val format = CatalogItemFormat.MANGA
        val row = RecordedCatalogRow.from(CatalogItem("mal", "1", "Work", format = format))
        val tape = V1CatalogTape(
            providers = listOf("mal", "kitsu"),
            calls = listOf(
                RecordedCatalogCall(
                    "mal",
                    query = RecordedCatalogQuery.from(CatalogQuery(query = "Work", format = format, limit = 25)),
                    state = RecordedCallState.SUCCESS,
                    rows = listOf(row),
                    hasNext = false,
                ),
                RecordedCatalogCall(
                    "kitsu",
                    query = RecordedCatalogQuery.from(CatalogQuery(query = "Work", format = format, limit = 20)),
                    state = RecordedCallState.FAILURE,
                ),
            ),
        )
        val works = listOf(
            WorkEvidence(mal, ObservationState.COMPLETE, 1, titles = setOf("Work")),
            WorkEvidence(
                kitsu,
                ObservationState.COMPLETE,
                1,
                titles = setOf("Work"),
                publishedLinks = if (linked) setOf(mal) else emptySet(),
            ),
        )
        val reports = works.map {
            CatalogCaptureReport(
                it.ref.provider,
                "Work",
                if (it.ref == kitsu && partial) CatalogCaptureState.PARTIAL else CatalogCaptureState.COMPLETE,
                1,
                setOf(it.ref),
                setOf(it.ref),
                setOf(it.ref),
            )
        }
        val counts = AcquisitionCounts(0, 0, 0, 0)
        val paired = PairedCatalogCapture(
            title = "Work",
            format = format.name,
            v1 = tape,
            v2 = CatalogEvidenceCapture(EvidenceReplay(works = works), reports),
            acquisition = SharedAcquisitionReport(counts, counts, counts),
        )
        return Json.encodeToString(PairedCatalogCapture.serializer(), paired).encodeToByteArray()
    }

    @Test
    fun `legacy abstention does not prevent diagnosing independent V2 anchors`() = runTest {
        val bytes = input()
        val report = analyzer.execute(bytes, EvaluateCatalogReplay.sha256(bytes))
        report.v1State shouldBe "REPLAYED"
        report.v1Status shouldBe "CATALOG_INCOMPLETE"
        report.anchors shouldBe listOf(kitsu, mal)
        report.decisions.count { it.proposed } shouldBe 2
        report.oracleStatus shouldBe "UNREVIEWED"
        report.chapterCanonical shouldBe "NOT_EXECUTED"
        (CaptureDiagnostic.UNREVIEWED_WORK_PROPOSALS in report.diagnostics) shouldBe true
    }

    @Test
    fun `partial search cannot supply an eligible anchor or proposed relationship`() = runTest {
        val bytes = input(partial = true)
        val report = analyzer.execute(bytes, EvaluateCatalogReplay.sha256(bytes))
        report.anchors shouldBe listOf(mal)
        report.decisions.none { it.proposed } shouldBe true
        (CaptureDiagnostic.INCOMPLETE_ACQUISITION in report.diagnostics) shouldBe true
    }

    @Test
    fun `missing credit authority and crosswalk are explicit not false negatives`() = runTest {
        val bytes = input(linked = false)
        val report = analyzer.execute(bytes, EvaluateCatalogReplay.sha256(bytes))
        report.diagnostics shouldBe setOf(
            CaptureDiagnostic.NO_COMPLETE_CREDITS,
            CaptureDiagnostic.NO_PUBLISHED_PERSON_LINKS,
            CaptureDiagnostic.NO_WORK_CORROBORATION,
        )
    }

    @Test
    fun `changed input digest refuses analysis`() = runTest {
        val bytes = input()
        shouldThrow<IllegalArgumentException> {
            analyzer.execute(bytes + byteArrayOf(32), EvaluateCatalogReplay.sha256(bytes))
        }
    }
}
