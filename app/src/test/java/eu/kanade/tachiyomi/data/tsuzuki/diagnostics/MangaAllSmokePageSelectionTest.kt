package eu.kanade.tachiyomi.data.tsuzuki.diagnostics

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticMangaAllNetworkSource
import tachiyomi.domain.tsuzuki.provider.reading.ReaderCandidateFacet

class MangaAllSmokePageSelectionTest {
    @Test
    fun `prioritizes all requested languages while balancing source families`() {
        val dexEn = ReaderCandidateFacet(DiagnosticMangaAllNetworkSource.MANGADEX, "en")
        val dexPt = ReaderCandidateFacet(DiagnosticMangaAllNetworkSource.MANGADEX, "pt-br")
        val fireEs = ReaderCandidateFacet(DiagnosticMangaAllNetworkSource.MANGAFIRE, "es")
        val ballPt = ReaderCandidateFacet(DiagnosticMangaAllNetworkSource.MANGABALL, "pt")
        val dotPtBr = ReaderCandidateFacet(DiagnosticMangaAllNetworkSource.MANGADOT, "pt-br")

        selectSmokePageFacets(listOf(dexEn, dexPt, fireEs, ballPt, dotPtBr), 4) shouldBe
            listOf(dotPtBr, dexEn, fireEs, ballPt)
        selectSmokePageFacets(listOf(dexEn, dexPt, fireEs, ballPt, dotPtBr), 3) shouldBe
            listOf(dotPtBr, dexEn, fireEs)
        selectSmokePageFacets(listOf(dexEn, dexPt, fireEs, ballPt, dotPtBr), 0) shouldBe emptyList()
        selectSmokePageFacets(emptyList(), 4) shouldBe emptyList()
    }

    @Test
    fun `normalizes european portuguese and reports unavailable languages`() {
        val pt = ReaderCandidateFacet(DiagnosticMangaAllNetworkSource.MANGADOT, "pt-PT")
        val en = ReaderCandidateFacet(DiagnosticMangaAllNetworkSource.MANGADEX, "en")

        smokePageLanguageCoverage(
            availableFacets = listOf(pt, en),
            probedFacets = listOf(en, pt),
        ) shouldBe SmokePageLanguageCoverage(
            requested = listOf("pt-br", "en", "es", "pt"),
            available = listOf("en", "pt"),
            probed = listOf("en", "pt"),
            missing = listOf("pt-br", "es"),
        )
    }

    @Test
    fun `distinguishes selected attempted completed and successful languages`() {
        val ptBr = ReaderCandidateFacet(DiagnosticMangaAllNetworkSource.MANGADOT, "pt-br")
        val en = ReaderCandidateFacet(DiagnosticMangaAllNetworkSource.MANGADEX, "en")
        val es = ReaderCandidateFacet(DiagnosticMangaAllNetworkSource.MANGAFIRE, "es")
        val pt = ReaderCandidateFacet(DiagnosticMangaAllNetworkSource.MANGABALL, "pt-PT")
        fun probe(facet: ReaderCandidateFacet, outcome: SmokeOutcome, terminal: Boolean, count: Int? = null) =
            SmokePageProbe(
                chapterNumber = "1",
                chapterVolume = null,
                source = facet.source.name,
                language = facet.language,
                operationId = facet.source.name,
                outcome = outcome,
                elapsedMillis = 0,
                pageCount = count,
                terminal = terminal,
            )

        val coverage = smokePageLanguageCoverage(
            availableFacets = listOf(ptBr, en, es, pt),
            probedFacets = listOf(ptBr, en, es),
            pageProbes = listOf(
                probe(ptBr, SmokeOutcome.PASSED, true, 12),
                probe(en, SmokeOutcome.EMPTY, true, 0),
                probe(es, SmokeOutcome.PARTIAL, false),
            ),
        )
        coverage.available shouldBe listOf("pt-br", "en", "es", "pt")
        coverage.planned shouldBe listOf("pt-br", "en", "es")
        coverage.attempted shouldBe listOf("pt-br", "en", "es")
        coverage.probed shouldBe listOf("pt-br", "en")
        coverage.successful shouldBe listOf("pt-br")
        coverage.terminalWithoutSuccess shouldBe listOf("en")
        coverage.availableUnattempted shouldBe listOf("pt")
        coverage.missing shouldBe emptyList()
    }
}
