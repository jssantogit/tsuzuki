package eu.kanade.tachiyomi.data.tsuzuki.diagnostics

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem

class MangaAllSmokeReportTest {
    @Test
    fun `corpus accepts quoted commas and newlines without repeating titles`() {
        parseSmokeCorpus(" The Boxer, \"Hello, World\"\nTHE BOXER, Oshi no Ko ") shouldBe
            listOf("The Boxer", "Hello, World", "Oshi no Ko")
        assertThrows(IllegalArgumentException::class.java) { parseSmokeCorpus("\"unfinished") }
        assertThrows(IllegalArgumentException::class.java) { parseSmokeCorpus("  , ") }
        assertThrows(IllegalArgumentException::class.java) {
            parseSmokeCorpus((1..51).joinToString(",") { "Title $it" })
        }
    }

    @Test
    fun `exact matching preserves ambiguous editions and recognizes attested aliases`() {
        val original = CatalogItem("mal", "1", "The Boxer")
        val translation = CatalogItem("hikka", "2", "Боксер", titles = mapOf("en" to "The Boxer"))
        val unrelated = CatalogItem("mal", "3", "The Boxer 2")
        exactSmokeMatches("the boxer", listOf(unrelated, original, translation)) shouldBe
            listOf(original, translation)
        exactSmokeMatches("the boxer 2", listOf(unrelated, original, translation)) shouldBe listOf(unrelated)
        exactSmokeMatches("boxer", listOf(original)) shouldBe emptyList()
    }
}
