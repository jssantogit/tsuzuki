package tachiyomi.domain.tsuzuki.catalog.model

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class CatalogSearchResultPresentationTest {
    private val naruto = CatalogItem("mal", "1", "Naruto", format = CatalogItemFormat.MANGA)
    private val eight = CatalogItem("bangumi", "8", "NARUTO -ナルト- (08)", format = CatalogItemFormat.MANGA)
    private val nine = CatalogItem("bangumi", "9", "NARUTO -ナルト- (09)", format = CatalogItemFormat.MANGA)
    private val sequel = CatalogItem("mal", "2", "Naruto Gaiden", format = CatalogItemFormat.MANGA)

    @Test
    fun `exact work takes priority without losing identities`() {
        prioritizeCatalogSearchResults("naruto", listOf(eight, sequel, naruto, nine)) shouldBe
            listOf(naruto, eight, sequel, nine)
    }

    @Test
    fun `repeated numbered Bangumi candidates move to secondary presentation only`() {
        secondaryNumberedSearchResults("Naruto", listOf(eight, sequel, naruto, nine)) shouldBe listOf(eight, nine)
        secondaryNumberedSearchResults("Naruto 08", listOf(eight, naruto, nine)) shouldBe emptyList()
        secondaryNumberedSearchResults("Naruto", listOf(eight, nine)) shouldBe emptyList()
        secondaryNumberedSearchResults("Naruto", listOf(eight, naruto)) shouldBe emptyList()
        secondaryNumberedSearchResults("Naruto", listOf(eight.copy(provider = "kitsu"), naruto, nine)) shouldBe
            emptyList()
    }
}
