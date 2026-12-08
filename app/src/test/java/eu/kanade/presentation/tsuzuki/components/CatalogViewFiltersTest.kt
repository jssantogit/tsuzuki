package eu.kanade.presentation.tsuzuki.components

import androidx.compose.ui.text.font.FontWeight
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemStatus

class CatalogViewFiltersTest {

    private val manga = CatalogItem(
        provider = "kitsu",
        providerId = "1",
        title = "Original",
        titles = mapOf("en" to "English alias"),
        format = CatalogItemFormat.MANGA,
        status = CatalogItemStatus.COMPLETED,
        genres = listOf("Action"),
    )

    @Test
    fun `combines query aliases and real editorial facets without changing identity`() {
        val filters = CatalogViewFilters(
            formats = setOf(CatalogItemFormat.MANGA),
            statuses = setOf(CatalogItemStatus.COMPLETED),
            genres = setOf("Action"),
        )
        filters.matches(manga, "english ALIAS") shouldBe true
        filters.matches(manga, "another") shouldBe false
        filters.matches(manga.copy(genres = emptyList())) shouldBe false
        filters.matches(manga.copy(format = CatalogItemFormat.MANHWA)) shouldBe false
        filters.matches(manga.copy(status = CatalogItemStatus.UNKNOWN)) shouldBe false
        CatalogViewFilters().matches(manga) shouldBe true
    }

    @Test
    fun `manga editorial genres take priority over generic facets without altering native values`() {
        val native = listOf("Adventure", "School", "Seinen", "Romance", "Unlisted native facet")
        native.sortedBy(::genrePresentationPriority) shouldBe
            listOf("School", "Romance", "Seinen", "Adventure", "Unlisted native facet")
        genrePresentationPriority("School Life") shouldBe genrePresentationPriority("School")
        genrePresentationPriority("Unlisted native facet") shouldBe Int.MAX_VALUE
        CatalogViewFilters(genres = setOf("School")).matches(manga.copy(genres = listOf("School"))) shouldBe true
        CatalogViewFilters(genres = setOf("School")).matches(manga.copy(genres = listOf("School Life"))) shouldBe false
    }

    @Test
    fun `visible search matches highlight all literal occurrences without changing title`() {
        val title = "Golden Time: GOLDEN"
        val highlighted = defaultSkinSearchHighlight(title, " golden ")
        highlighted.text shouldBe title
        highlighted.spanStyles.map { it.start to it.end } shouldBe listOf(0 to 6, 13 to 19)
        highlighted.spanStyles.all { it.item.fontWeight == FontWeight.Bold } shouldBe true
    }

    @Test
    fun `search highlight ignores empty unmatched aliases and treats punctuation literally`() {
        listOf("", "   ", "English alias", ".*").forEach { query ->
            val highlighted = defaultSkinSearchHighlight("Original", query)
            highlighted.text shouldBe "Original"
            highlighted.spanStyles.isEmpty() shouldBe true
        }
        defaultSkinSearchHighlight("A+B", "+").spanStyles.map { it.start to it.end } shouldBe listOf(1 to 2)
    }
}
