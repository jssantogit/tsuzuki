package tachiyomi.domain.tsuzuki.provider.reading

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticMangaAllNetworkSource
import tachiyomi.domain.tsuzuki.provider.ProviderId

class ReaderCandidateFunnelTest {
    @Test
    fun `reports eleven by four scope without inventing observed works`() {
        val funnel = ReaderCandidateFunnel()
        val empty = funnel.reportingFacets()
        empty.size shouldBe 44
        funnel.facets.size shouldBe 0
        empty.values.sumOf { it.finalOptions } shouldBe 0
        empty.getValue(ReaderCandidateFacet(DiagnosticMangaAllNetworkSource.WEBTOON, "pt-br")).knownWorks shouldBe 0
        val ball = ProviderBindingRef(ProviderId("app.tsuzuki.mangaall"), "pt-br", "mangaball:work")
        funnel.work(ball, true)
        funnel.accepted(ball)
        funnel.final(ball)
        val rows = funnel.reportingFacets()
        rows.size shouldBe 44
        rows.getValue(ReaderCandidateFacet(DiagnosticMangaAllNetworkSource.MANGABALL, "pt-br")).finalOptions shouldBe 1
        rows.getValue(ReaderCandidateFacet(DiagnosticMangaAllNetworkSource.MANGABALL, "pt")).finalOptions shouldBe 0
        funnel.facets.size shouldBe 1
    }

    @Test
    fun `source switch attribution covers the full diagnostic source matrix`() {
        val providerId = ProviderId("app.tsuzuki.mangaall")
        listOf(
            "mangadex", "mangadot", "mangafire", "comick", "mangaball",
            "atsumaru", "kagane", "onisaga", "webcomics", "comikey", "webtoon",
        ).forEach { source ->
            ReaderCandidateFacet.from(ProviderBindingRef(providerId, "pt-br", "$source:work")).source shouldBe
                DiagnosticMangaAllNetworkSource.valueOf(source.uppercase())
        }
    }

    @Test
    fun `matching unmapped and incorrectly attached rows are disjoint`() {
        val funnel = ReaderCandidateFunnel()
        val ref = ProviderBindingRef(ProviderId("app.tsuzuki.mangaall"), "pt-br", "mangaball:work")
        funnel.observeMapping(ref, null, "chapter-1", matchesIdentity = true)
        funnel.observeMapping(ref, "chapter-2", "chapter-1", matchesIdentity = true)
        funnel.observeMapping(ref, "chapter-2", "chapter-1", matchesIdentity = false)
        funnel.observeMapping(ref, "chapter-1", "chapter-1", matchesIdentity = true)
        val counts = funnel.facets.getValue(ReaderCandidateFacet.from(ref))
        counts.observedRows shouldBe 4
        counts.mappedRows shouldBe 1
        counts.matchingUnmapped shouldBe 1
        counts.matchingOtherChapter shouldBe 1
    }

    @Test
    fun `distinguishes mapped evidence rejected candidates and deduplicated options by facet`() {
        val funnel = ReaderCandidateFunnel()
        val providerId = ProviderId("app.tsuzuki.mangaall")
        val brazil = ProviderBindingRef(providerId, "pt-br", "mangaball:work")
        val portugal = ProviderBindingRef(providerId, "pt", "mangaball:work")
        val english = ProviderBindingRef(providerId, "en", "atsumaru:work")
        val reason = ProviderReadingOptionRejection(ProviderReadingOptionRejectionReason.SOURCE_NOT_AUTHORIZED)
        funnel.work(brazil, true)
        funnel.work(portugal, false)
        funnel.work(english, true)
        funnel.observe(brazil, mapped = true, matchingUnmapped = false)
        funnel.observe(brazil, mapped = true, matchingUnmapped = false)
        funnel.accepted(brazil)
        funnel.accepted(brazil)
        funnel.final(brazil)
        funnel.observe(portugal, mapped = true, matchingUnmapped = false)
        funnel.reject(portugal, reason)
        funnel.observe(english, mapped = false, matchingUnmapped = true)
        val rows = funnel.reportingFacets()
        val br = rows.getValue(ReaderCandidateFacet(DiagnosticMangaAllNetworkSource.MANGABALL, "pt-br"))
        br.mappedRows shouldBe 2
        br.preDedup shouldBe 2
        br.finalOptions shouldBe 1
        val pt = rows.getValue(ReaderCandidateFacet(DiagnosticMangaAllNetworkSource.MANGABALL, "pt"))
        pt.knownWorks shouldBe 1
        pt.eligibleWorks shouldBe 0
        pt.rejections[reason] shouldBe 1
        pt.finalOptions shouldBe 0
        val en = rows.getValue(ReaderCandidateFacet(DiagnosticMangaAllNetworkSource.ATSUMARU, "en"))
        en.matchingUnmapped shouldBe 1
        en.mappedRows shouldBe 0
        rows.values.sumOf { it.finalOptions } shouldBe 1
    }
}
