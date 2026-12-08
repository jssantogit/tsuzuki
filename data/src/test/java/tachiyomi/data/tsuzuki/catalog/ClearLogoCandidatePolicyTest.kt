package tachiyomi.data.tsuzuki.catalog

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class ClearLogoCandidatePolicyTest {

    @Test
    fun romanizedLogoIsAcceptedEvenWhenMetadataCallsItJapanese() {
        val romanized = ClearLogoCandidatePolicy.score(
            fileTitle = "Chainsaw Man logo.png",
            description = "Japanese manga series logo, romanized in Latin letters",
            categories = listOf("Category:Chainsaw Man"),
            workLabels = listOf("Chainsaw Man"),
        )
        val scriptVariant = ClearLogoCandidatePolicy.score(
            fileTitle = "Chainsaw Man logo.svg",
            description = "Japanese logo with katakana and furigana",
            categories = listOf("Category:Chainsaw Man"),
            workLabels = listOf("Chainsaw Man"),
        )

        (romanized != null) shouldBe true
        (scriptVariant != null) shouldBe true
        (requireNotNull(romanized) > requireNotNull(scriptVariant)) shouldBe true
        ClearLogoCandidatePolicy.isReadableVariant(
            "Chainsaw Man (Japanese) logo.svg",
            "Japanese manga logo",
            listOf("Category:Japanese manga logos"),
        ) shouldBe true
        ClearLogoCandidatePolicy.isReadableVariant(
            "Chainsaw Man logo.svg",
            "Japanese logo with katakana furigana",
            listOf("Category:Chainsaw Man"),
        ) shouldBe false
    }

    @Test
    fun internationalRomanizedWordmarkRemainsReadable() {
        ClearLogoCandidatePolicy.isReadableVariant(
            fileTitle = "Chainsaw Man logo.png",
            description = "English logo of Chainsaw Man",
            categories = listOf("Category:Chainsaw Man"),
            imageSha1 = "847657cdc347071e89ef6d18c674191662a0c706",
        ) shouldBe true
    }

    @Test
    fun japaneseScriptArtworkIsFilteredBeforeCandidateScoresAreCompared() {
        data class Candidate(val fileTitle: String, val score: Int)

        ClearLogoCandidatePolicy.isReadableVariant(
            "Chainsaw Man (Japanese) logo.svg",
            "Japanese manga logo",
            listOf("Category:Chainsaw Man"),
        ) shouldBe true

        val selected = ClearLogoCandidatePolicy.preferReadableVariants(
            candidates = listOf(
                Candidate("Chainsaw Man チェンソーマン logo.svg", score = 500),
                Candidate("Chainsaw Man logo.png", score = 100),
            ),
            fileTitle = Candidate::fileTitle,
        ).maxByOrNull { it.score }

        selected?.fileTitle shouldBe "Chainsaw Man logo.png"
    }

    @Test
    fun nativeVariantFallsBackToOrdinaryTitleWhenNoReadableCandidateExists() {
        val candidates = listOf("チェンソーマン ロゴ.svg")

        ClearLogoCandidatePolicy.preferReadableVariants(candidates) { it } shouldBe emptyList()
    }

    @Test
    fun exactWorkLogoIdentityDoesNotMakeItsJapaneseVariantReadable() {
        val fileTitle = "My Hero Academia logo in Japan 20150106.png"
        val description = "My Hero Academia logo"
        val categories = listOf(
            "Category:My Hero Academia",
            "Category:2014 manga logos",
            "Category:Alphabet, Hiragana, Kanji, Katakana logos",
            "Category:Logos with furigana (hiragana)",
        )
        val score = ClearLogoCandidatePolicy.score(
            fileTitle = fileTitle,
            description = description,
            categories = categories,
            workLabels = listOf("My Hero Academia"),
        )

        (score != null) shouldBe true
        ClearLogoCandidatePolicy.isReadableVariant(fileTitle, description, categories) shouldBe false
    }

    @Test
    fun exactWorkLogoCategoryCanSupplyLogoEvidenceWhenFilenameDoesNotSayLogo() {
        val exactCategory = ClearLogoCandidatePolicy.score(
            fileTitle = "Hunter x hunter.png",
            description = "Hunter x Hunter",
            categories = listOf("Category:Hunter × Hunter logos"),
            workLabels = listOf("Hunter × Hunter"),
        )
        val genericCategory = ClearLogoCandidatePolicy.score(
            fileTitle = "Hunter x hunter.png",
            description = "Hunter x Hunter",
            categories = listOf("Category:Logos associated with anime and manga"),
            workLabels = listOf("Hunter × Hunter"),
        )

        (exactCategory != null) shouldBe true
        (genericCategory == null) shouldBe true
    }

    @Test
    fun knownJapaneseScriptArtworkIsRejectedEvenWhenItsFilenameIsRomanized() {
        val visuallyConfirmedJapaneseWordmarks = listOf(
            Triple(
                "Hunter x hunter.png",
                "Category:Hunter × Hunter logos",
                "8e3a06eb08ce6da4dbefed6335ec9260cbafa9ce",
            ),
            Triple(
                "Chainsaw Man (Japanese) logo.svg",
                "Category:Chainsaw Man",
                "bdd144b107bdf078373c51f61806895c5f34044e",
            ),
            Triple(
                "Chainsaw Man Japanese logo with red outline.png",
                "Category:Chainsaw Man",
                "5d030878e1a19fbc0a46bb02ab112f64a796e3ab",
            ),
            Triple(
                "Death Note logo.svg",
                "Category:Death Note logos",
                "4c8bad0a9a7f8e387b12bad04ee1f28e122c017a",
            ),
            Triple(
                "Jujutsu Kaisen (Japanese) logo.svg",
                "Category:Jujutsu Kaisen",
                "eba506aca58ee700ac9cb43ba1cbc606bd8dd785",
            ),
            Triple(
                "Demon Slayer logo.svg",
                "Category:Demon Slayer: Kimetsu no Yaiba logos",
                "63f4a434d9f137bbfdc0c530b541ab16c096ac6b",
            ),
            Triple(
                "Dragon Ball manga 1st Japanese edition logo.svg",
                "Category:Logos associated with Dragon Ball",
                "6d2830c9c1cd624b1a9052534dae9970ca799c88",
            ),
        )

        visuallyConfirmedJapaneseWordmarks.forEach { (fileTitle, category, sha1) ->
            ClearLogoCandidatePolicy.isReadableVariant(
                fileTitle = fileTitle,
                description = "Romanized metadata does not prove the artwork uses Latin letters",
                categories = listOf(category),
                imageSha1 = sha1,
            ) shouldBe false
        }
    }

    @Test
    fun deathNoteVersionedInternationalWordmarkMatchesExactWork() {
        val description = "Death Note logo"
        val categories = listOf(
            "Category:Death Note logos",
            "Category:SVG logos of anime",
            "Category:English-language SVG logos",
            "Category:SVG black text logos",
            "Category:Black logos with transparent background",
        )

        ClearLogoCandidatePolicy.isReadableVariant(
            fileTitle = "Death Note logo v2.svg",
            description = description,
            categories = categories,
        ) shouldBe true

        val score = ClearLogoCandidatePolicy.score(
            fileTitle = "Death Note logo v2.svg",
            description = description,
            categories = categories,
            workLabels = listOf("Death Note"),
        )
        (score != null) shouldBe true
    }

    @Test
    fun explicitMangaLogoCanBeDiscoveredWithoutDirectWikidataLogoStatement() {
        val score = ClearLogoCandidatePolicy.score(
            fileTitle = "Bleach (manga) Logo.png",
            description = "Bleach manga logo",
            categories = listOf("Category:Bleach (manga)", "Category:Logos of anime by name"),
            workLabels = listOf("Bleach"),
        )

        (score != null) shouldBe true
    }

    @Test
    fun workTitleWordsBlackAndWhiteArePreservedDuringExactMatching() {
        val blackClover = ClearLogoCandidatePolicy.score(
            fileTitle = "Black Clover logo.svg",
            description = "Black Clover manga logo",
            categories = listOf("Category:Black Clover", "Category:2020 manga logos"),
            workLabels = listOf("Black Clover"),
        )
        val whiteAlbum = ClearLogoCandidatePolicy.score(
            fileTitle = "White Album logo.svg",
            description = "White Album manga logo",
            categories = listOf("Category:White Album", "Category:2009 manga logos"),
            workLabels = listOf("White Album"),
        )

        (blackClover != null) shouldBe true
        (whiteAlbum != null) shouldBe true
    }

    @Test
    fun terminalVariantMarkersAreRemovedWithoutChangingTheWorkTitle() {
        val datedLocationVariant = ClearLogoCandidatePolicy.score(
            fileTitle = "Black Clover logo in Japan 20150106.png",
            description = "Black Clover manga logo",
            categories = listOf("Category:Black Clover"),
            workLabels = listOf("Black Clover"),
        )
        val colorVariant = ClearLogoCandidatePolicy.score(
            fileTitle = "White Album black logo.png",
            description = "White Album manga logo",
            categories = listOf("Category:White Album"),
            workLabels = listOf("White Album"),
        )

        (datedLocationVariant != null) shouldBe true
        (colorVariant != null) shouldBe true
    }

    @Test
    fun additionalWorkTitleWordsAreNotStrippedIntoAFalseExactMatch() {
        ClearLogoCandidatePolicy.score(
            fileTitle = "Black Clover II logo.svg",
            description = "Black Clover II manga logo",
            categories = listOf("Category:Black Clover"),
            workLabels = listOf("Black Clover"),
        ) shouldBe null
    }

    @Test
    fun adaptationSpecificLogoWithoutMangaEvidenceIsRejected() {
        ClearLogoCandidatePolicy.score(
            fileTitle = "Bleach Thousand-Year Blood War Logo.svg",
            description = "Logo of Bleach: Thousand-Year Blood War Japanese anime television series",
            categories = listOf("Category:2022 anime television series logos"),
            workLabels = listOf("Bleach"),
        ) shouldBe null
    }

    @Test
    fun exactTitleAndCategoryKeepColonInWorkName() {
        val score = ClearLogoCandidatePolicy.score(
            fileTitle = "Fruits Basket: Another logo.png",
            description = "English logo of Fruits Basket: Another",
            categories = listOf("Category:Fruits Basket: Another"),
            workLabels = listOf("Fruits Basket: Another"),
        )

        (score != null) shouldBe true
    }

    @Test
    fun mangaLogoForAnotherWorkIsRejectedEvenWhenCategoryEvidenceIsBroad() {
        ClearLogoCandidatePolicy.score(
            fileTitle = "Bleach vs Naruto manga logo.png",
            description = "Bleach and Naruto manga logo",
            categories = listOf("Category:Bleach (manga)"),
            workLabels = listOf("Bleach"),
        ) shouldBe null
    }

    @Test
    fun genericLogoRequiresExactWorkCategoryMatch() {
        ClearLogoCandidatePolicy.score(
            fileTitle = "Chainsaw Man logo.png",
            description = "English logo of Chainsaw Man",
            categories = listOf("Category:Chainsaw Man"),
            workLabels = listOf("Chainsaw Man"),
        )?.let { true } shouldBe true

        ClearLogoCandidatePolicy.score(
            fileTitle = "Chainsaw Man logo.png",
            description = "English logo of Chainsaw Man",
            categories = listOf("Category:Anime logos"),
            workLabels = listOf("Chainsaw Man"),
        ) shouldBe null

        ClearLogoCandidatePolicy.score(
            fileTitle = "Bleach anime logo.png",
            description = "Bleach logo",
            categories = listOf("Category:Bleach"),
            workLabels = listOf("Bleach"),
        ) shouldBe null

        ClearLogoCandidatePolicy.score(
            fileTitle = "Bleach manga and anime logo.png",
            description = "Logo of the Bleach manga and anime",
            categories = listOf("Category:Bleach (manga)"),
            workLabels = listOf("Bleach"),
        ) shouldBe null
    }

    @Test
    fun spyFamilyFuriganaLogoIsRejectedEvenWhenItsFilenameIsLatin() {
        ClearLogoCandidatePolicy.isReadableVariant(
            fileTitle = "Spy × Family logo.svg",
            description = "The logo of Spy × Family – Japanese manga series",
            categories = listOf(
                "Category:Spy × Family",
                "Category:Logos with furigana (katakana)",
            ),
        ) shouldBe false
    }

    @Test
    fun readableInternationalVariantIsNotRejectedByJapaneseWorkContext() {
        ClearLogoCandidatePolicy.isReadableVariant(
            fileTitle = "Spy × Family logo (international).svg",
            description = "English logo of Spy × Family",
            categories = listOf("Category:Spy × Family"),
        ) shouldBe true
    }

    @Test
    fun hangulIsNotPartOfTheJapaneseScriptExclusion() {
        ClearLogoCandidatePolicy.isReadableVariant(
            fileTitle = "나루토 로고.svg",
            description = "한국어 로고",
            categories = listOf("Category:Naruto"),
        ) shouldBe true
    }

    @Test
    fun logoCategoriesAndInternationalSuffixesAreRecognized() {
        val attackOnTitan = ClearLogoCandidatePolicy.score(
            fileTitle = "Attack on Titan (international anglophone) logo.svg",
            description = "Logo of Attack on Titan used in North America",
            categories = listOf("Category:Logos of Attack on Titan"),
            workLabels = listOf("Attack on Titan"),
        )
        val hunter = ClearLogoCandidatePolicy.score(
            fileTitle = "Hunter × Hunter logo.png",
            description = "Hunter × Hunter logo",
            categories = listOf("Category:Hunter × Hunter logos"),
            workLabels = listOf("Hunter x Hunter"),
        )
        (attackOnTitan != null) shouldBe true
        (hunter != null) shouldBe true
        ClearLogoCandidatePolicy.isReadableVariant(
            fileTitle = "Attack on Titan logo.svg",
            categories = listOf("Category:Japanese logos with の"),
        ) shouldBe false
        ClearLogoCandidatePolicy.isReadableVariant(
            fileTitle = "Demon Slayer logo.svg",
            description = "Logo of a Japanese manga series",
        ) shouldBe true
        ClearLogoCandidatePolicy.isReadableVariant(
            fileTitle = "Demon Slayer logo.svg",
            description = "Japanese logo of Demon Slayer",
        ) shouldBe true

        ClearLogoCandidatePolicy.isReadableVariant(
            fileTitle = "Demon Slayer logo.svg",
            description = "Logo containing kanji",
        ) shouldBe false

        ClearLogoCandidatePolicy.isReadableVariant(
            fileTitle = "Demon Slayer logo.svg",
            description = "Logo containing hiragana",
        ) shouldBe false

        ClearLogoCandidatePolicy.isReadableVariant(
            fileTitle = "Demon Slayer logo.svg",
            categories = listOf("Category:Katakana logos"),
        ) shouldBe false
    }
}
