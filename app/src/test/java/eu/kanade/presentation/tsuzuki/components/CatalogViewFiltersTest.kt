package eu.kanade.presentation.tsuzuki.components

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
}
