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

    @Test
    fun `corroborated Naruto rows collapse only in search presentation and preserve sequel`() {
        val original = naruto.copy(startDate = "1999-09-21", authors = listOf("Masashi Kishimoto"))
        val duplicateA = original.copy(provider = "kitsu", providerId = "fixture-a", title = "NARUTO")
        val duplicateB = original.copy(provider = "bangumi", providerId = "fixture-b")
        val related = sequel.copy(startDate = "2015-04-27", authors = original.authors)

        val results = collapseCorroboratedSearchDuplicates(listOf(original, duplicateA, duplicateB, related))

        results shouldBe listOf(original, related)
        results.first().externalIds shouldBe emptyMap()
    }

    @Test
    fun `identical title and year are insufficient and contradictions remain visible`() {
        val original = naruto.copy(startDate = "1999")
        val other = original.copy(provider = "kitsu", providerId = "fixture-a")
        collapseCorroboratedSearchDuplicates(listOf(original, other)) shouldBe listOf(original, other)

        val known = original.copy(authors = listOf("Creator A"))
        val conflicting = other.copy(authors = listOf("Creator B"))
        collapseCorroboratedSearchDuplicates(listOf(known, conflicting)) shouldBe listOf(known, conflicting)

        val conflictingIdentity = known.copy(
            provider = "kitsu",
            providerId = "fixture-b",
            externalIds = mapOf("mal" to "different-work"),
        )
        collapseCorroboratedSearchDuplicates(listOf(known, conflictingIdentity)) shouldBe
            listOf(known, conflictingIdentity)
        val sameProvider = known.copy(providerId = "different-work")
        collapseCorroboratedSearchDuplicates(listOf(known, sameProvider)) shouldBe listOf(known, sameProvider)

        val differentFormat = other.copy(format = CatalogItemFormat.NOVEL, authors = known.authors)
        collapseCorroboratedSearchDuplicates(listOf(known, differentFormat)) shouldBe listOf(known, differentFormat)
        val differentYear = other.copy(startDate = "2000", authors = known.authors)
        collapseCorroboratedSearchDuplicates(listOf(known, differentYear)) shouldBe listOf(known, differentYear)
    }

    @Test
    fun `real Naruto creator order variants collapse after native details supply missing credits`() {
        val kitsu = naruto.copy(
            provider = "kitsu",
            providerId = "35",
            startDate = "1999-09-21",
            authors = listOf("Masashi Kishimoto"),
        )
        val mangaUpdates = kitsu.copy(
            provider = "mangaupdates",
            providerId = "17360452316",
            startDate = "1999",
            authors = listOf("Kishimoto Masashi"),
        )
        val shikimori = kitsu.copy(
            provider = "shikimori",
            providerId = "11",
            authors = listOf("Kishimoto, Masashi"),
        )
        collapseCorroboratedSearchDuplicates(listOf(kitsu, mangaUpdates, shikimori)) shouldBe listOf(kitsu)
        val missing = mangaUpdates.copy(authors = emptyList())
        collapseCorroboratedSearchDuplicates(listOf(kitsu, missing, shikimori)) shouldBe
            listOf(kitsu, missing, shikimori)
    }
}
