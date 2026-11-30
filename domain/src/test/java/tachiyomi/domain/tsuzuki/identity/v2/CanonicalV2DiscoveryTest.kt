package tachiyomi.domain.tsuzuki.identity.v2

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class CanonicalV2DiscoveryTest {
    private val anchor = EvidenceRef("kitsu", EvidenceEntity.WORK, "1")
    private val planner = PlanCatalogDiscovery()
    private val seed = WorkEvidence(
        anchor,
        ObservationState.COMPLETE,
        1,
        titles = setOf("Work", "Alternate", "Another"),
        nativeTitles = setOf("작품"),
        format = WorkFormat.MANHWA,
    )

    private fun input(
        works: List<WorkEvidence> = listOf(seed),
        state: CatalogCaptureState = CatalogCaptureState.COMPLETE,
    ): CatalogEvidenceCapture {
        val reports = works.groupBy { it.ref.provider }.map { (provider, rows) ->
            val ids = rows.map { it.ref }.toSet()
            CatalogCaptureReport(provider, "Work", state, 1, ids, ids, ids)
        }
        return CatalogEvidenceCapture(EvidenceReplay(works = works), reports)
    }

    @Test
    fun `native published title is preferred and expansion is bounded`() {
        val capture = input()
        planner.execute("Work", capture) shouldBe listOf("Work", "작품", "Alternate")
        capture.replay.works.single().publishedLinks shouldBe emptySet()
    }

    @Test
    fun `partial or unverified seeds do not expand discovery`() {
        planner.execute("Work", input(state = CatalogCaptureState.PARTIAL)) shouldBe listOf("Work")
        val unverified = CatalogEvidenceCapture(
            EvidenceReplay(works = listOf(seed)),
            emptyList(),
        )
        planner.execute("Work", unverified) shouldBe listOf("Work")
    }

    @Test
    fun `same provider rivals and contradictory formats suppress expansion`() {
        val rival = seed.copy(ref = anchor.copy(id = "2"))
        planner.execute("Work", input(listOf(seed, rival))) shouldBe listOf("Work")
        val novel = seed.copy(ref = anchor.copy(provider = "mal"), format = WorkFormat.NOVEL)
        planner.execute("Work", input(listOf(seed, novel))) shouldBe listOf("Work")
    }

    @Test
    fun `order does not alter hints and equivalent titles do not repeat queries`() {
        val a = seed.copy(titles = setOf("Work", " WORK ", "Alternate"))
        val b = a.copy(ref = anchor.copy(provider = "mal"), nativeTitles = setOf("작품"))
        val first = planner.execute("Work", input(listOf(a, b)))
        first shouldBe listOf("Work", "작품", "Alternate")
        planner.execute("Work", input(listOf(b, a))) shouldBe first
    }
}
