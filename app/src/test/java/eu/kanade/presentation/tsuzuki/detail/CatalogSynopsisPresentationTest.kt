package eu.kanade.presentation.tsuzuki.detail

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class CatalogSynopsisPresentationTest {

    @Test
    fun sourceSuffixIsOmittedWithoutChangingSynopsisProse() {
        cleanCatalogSynopsis("Hunters seek treasure.\n\n(Source: Shonen Jump)") shouldBe "Hunters seek treasure."
        cleanCatalogSynopsis("Hunters seek treasure. (Source: Shonen Jump)") shouldBe "Hunters seek treasure."
    }

    @Test
    fun sourceHeadingAndEditorialTailAreNotPartOfSynopsis() {
        val raw = """
            From Viz:
            A young hero wants to change his destiny.

            Official English: [Manga Plus](https://example.org/title)

            Note: Won an award.
        """.trimIndent()
        cleanCatalogSynopsis(raw) shouldBe "A young hero wants to change his destiny."
    }

    @Test
    fun ordinaryNarrativeAndParagraphsArePreserved() {
        val prose = "From a small town, a hero travels.\n\nHe finds a note: return home."
        cleanCatalogSynopsis(prose) shouldBe prose
        cleanCatalogSynopsis("A hero travels.\n\nNote: Nominated for an award.") shouldBe "A hero travels."
        cleanCatalogSynopsis(null) shouldBe null
    }
}
