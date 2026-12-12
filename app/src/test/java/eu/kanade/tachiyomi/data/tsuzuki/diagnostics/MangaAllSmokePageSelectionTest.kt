package eu.kanade.tachiyomi.data.tsuzuki.diagnostics

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticMangaAllNetworkSource
import tachiyomi.domain.tsuzuki.provider.reading.ReaderCandidateFacet

class MangaAllSmokePageSelectionTest {
    @Test
    fun `samples different source families before additional languages`() {
        val dexEn = ReaderCandidateFacet(DiagnosticMangaAllNetworkSource.MANGADEX, "en")
        val dexPt = ReaderCandidateFacet(DiagnosticMangaAllNetworkSource.MANGADEX, "pt-br")
        val fire = ReaderCandidateFacet(DiagnosticMangaAllNetworkSource.MANGAFIRE, "es")
        val ball = ReaderCandidateFacet(DiagnosticMangaAllNetworkSource.MANGABALL, "pt")
        val facets = listOf(dexEn, dexPt, dexEn, fire, ball)
        selectSmokePageFacets(facets, 3) shouldBe listOf(dexEn, fire, ball)
        selectSmokePageFacets(facets, 4) shouldBe listOf(dexEn, fire, ball, dexPt)
        selectSmokePageFacets(facets, 0) shouldBe emptyList()
        selectSmokePageFacets(emptyList(), 4) shouldBe emptyList()
    }
}
