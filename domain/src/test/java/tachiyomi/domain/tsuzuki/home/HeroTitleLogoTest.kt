package tachiyomi.domain.tsuzuki.home

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.home.model.resolveHeroTitleLogo

class HeroTitleLogoTest {

    private val manga = CatalogItem("mal", "11", "Naruto", format = CatalogItemFormat.MANGA)

    @Test
    fun `native or provider verified manga identifiers select the same reviewed logo`() {
        val expected = requireNotNull(resolveHeroTitleLogo(manga))
        expected.sourcePage shouldBe "https://commons.wikimedia.org/wiki/File:Naruto_logo.svg"
        resolveHeroTitleLogo(
            manga.copy(provider = "kitsu", providerId = "fixture", externalIds = mapOf("mal" to "11")),
        ) shouldBe expected
        resolveHeroTitleLogo(manga.copy(provider = "anilist", providerId = "30011")) shouldBe expected
    }

    @Test
    fun `title similarity and conflicting identity evidence never authorize a logo`() {
        resolveHeroTitleLogo(manga.copy(providerId = "999")) shouldBe null
        resolveHeroTitleLogo(manga.copy(provider = "kitsu", providerId = "11")) shouldBe null
        resolveHeroTitleLogo(manga.copy(externalIds = mapOf("anilist" to "999"))) shouldBe null
        resolveHeroTitleLogo(manga.copy(externalIds = mapOf("mal" to "999"))) shouldBe null
        resolveHeroTitleLogo(manga.copy(format = CatalogItemFormat.NOVEL)) shouldBe null
        resolveHeroTitleLogo(manga.copy(format = CatalogItemFormat.UNKNOWN)) shouldBe null
    }
}
