package tachiyomi.domain.tsuzuki.identity.v2

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test

class CanonicalV2SupplementalDiscoveryTest {
    private val ref = EvidenceRef("kitsu", EvidenceEntity.WORK, "1")
    private val seed = WorkEvidence(
        ref,
        ObservationState.COMPLETE,
        1,
        titles = setOf("Work", "Alternate"),
        nativeTitles = setOf("작품"),
        format = WorkFormat.MANHWA,
    )

    private fun input(hasHints: Boolean = true): ByteArray {
        val work = if (hasHints) seed else seed.copy(titles = setOf("Work"), nativeTitles = emptySet())
        val reports = listOf(
            CatalogCaptureReport("kitsu", "Work", CatalogCaptureState.COMPLETE, 1, setOf(ref), setOf(ref), setOf(ref)),
            CatalogCaptureReport("mal", "Work", CatalogCaptureState.COMPLETE, 1, emptySet(), emptySet(), emptySet()),
            CatalogCaptureReport(
                "mangaupdates",
                "Work",
                CatalogCaptureState.PARTIAL,
                1,
                emptySet(),
                emptySet(),
                emptySet(),
            ),
        )
        val counts = AcquisitionCounts(0, 0, 0, 0)
        val paired = PairedCatalogCapture(
            title = "Work",
            format = "MANHWA",
            v1 = V1CatalogTape(providers = reports.map { it.provider }, calls = emptyList()),
            v2 = CatalogEvidenceCapture(EvidenceReplay(works = listOf(work)), reports),
            acquisition = SharedAcquisitionReport(counts, counts, counts),
        )
        return Json.encodeToString(PairedCatalogCapture.serializer(), paired).encodeToByteArray()
    }

    @Test
    fun `supplemental plan excludes the original query and already verified catalog`() {
        val bytes = input()
        val digest = EvaluateCatalogReplay.sha256(bytes)
        val plan = PlanSupplementalDiscovery().execute(bytes, digest)
        plan.originalSha256 shouldBe digest
        plan.queries shouldBe listOf("작품", "Alternate")
        plan.providers shouldBe setOf("mal", "mangaupdates")
    }

    @Test
    fun `no additional published titles means no follow-up queries`() {
        val bytes = input(hasHints = false)
        PlanSupplementalDiscovery().execute(bytes, EvaluateCatalogReplay.sha256(bytes)).queries shouldBe emptyList()
    }

    @Test
    fun `modified original capture cannot authorize supplemental discovery`() {
        val bytes = input()
        shouldThrow<IllegalArgumentException> {
            PlanSupplementalDiscovery().execute(bytes + byteArrayOf(32), EvaluateCatalogReplay.sha256(bytes))
        }
    }
}
