package tachiyomi.data.tsuzuki.catalog

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat

class ClearLogoFormatPolicyTest {

    @Test
    fun `manga titles do not accept manhwa manhua or webtoon entity types`() {
        ClearLogoFormatPolicy.allowedWikidataTypes(CatalogItemFormat.MANGA) shouldBe setOf(
            "Q8274",
            "Q21198342",
            "Q21202185",
            "Q114830535",
            "Q470137",
        )
    }

    @Test
    fun `regional comic formats retain their own Wikidata classes`() {
        ClearLogoFormatPolicy.allowedWikidataTypes(CatalogItemFormat.MANHWA) shouldBe
            setOf("Q74262765", "Q562214")
        ClearLogoFormatPolicy.allowedWikidataTypes(CatalogItemFormat.MANHUA) shouldBe
            setOf("Q754669", "Q137637896", "Q133863495", "Q137644978")
        ClearLogoFormatPolicy.allowedWikidataTypes(CatalogItemFormat.WEBTOON) shouldBe setOf("Q7978994")
        ClearLogoFormatPolicy.allowedWikidataTypes(CatalogItemFormat.DOUJIN) shouldBe
            setOf("Q8274", "Q21198342", "Q21202185")
    }

    @Test
    fun `unsupported title formats do not resolve logos`() {
        ClearLogoFormatPolicy.allowedWikidataTypes(CatalogItemFormat.NOVEL) shouldBe emptySet()
        ClearLogoFormatPolicy.allowedWikidataTypes(CatalogItemFormat.UNKNOWN) shouldBe emptySet()
    }
}
