package tachiyomi.domain.tsuzuki.provider.reading

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticMangaAllNetworkSource
import tachiyomi.domain.tsuzuki.provider.ProviderId

class ReaderCandidateFunnelTest {
    @Test
    fun `reports eight by four scope without inventing observed works`() {
        val funnel = ReaderCandidateFunnel()
        val empty = funnel.reportingFacets()
        empty.size shouldBe 32
        funnel.facets.size shouldBe 0
        empty.values.sumOf { it.finalOptions } shouldBe 0
        val ball = ProviderBindingRef(ProviderId("app.tsuzuki.mangaall"), "pt-br", "mangaball:work")
        funnel.work(ball, true)
        funnel.accepted(ball)
        funnel.final(ball)
        val rows = funnel.reportingFacets()
        rows.size shouldBe 32
        rows.getValue(ReaderCandidateFacet(DiagnosticMangaAllNetworkSource.MANGABALL, "pt-br")).finalOptions shouldBe 1
        rows.getValue(ReaderCandidateFacet(DiagnosticMangaAllNetworkSource.MANGABALL, "pt")).finalOptions shouldBe 0
        funnel.facets.size shouldBe 1
    }
}
