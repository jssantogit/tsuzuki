package tachiyomi.data.tsuzuki.anilist

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.catalog.model.CatalogTagEvidence
import tachiyomi.domain.tsuzuki.catalog.model.CatalogTitleEvidence

class AnilistCatalogProjectorTest {

    @Test
    fun `format mapping distinguishes novels from manga origin and missing formats`() {
        val novel = AnilistCatalogProjector.project(
            AnilistMediaObservation(
                id = 1,
                type = "MANGA",
                format = "NOVEL",
                romaji = "Light novel",
                countryOfOrigin = "JP",
            ),
        )
        val manhwa = AnilistCatalogProjector.project(
            AnilistMediaObservation(
                id = 2,
                type = "MANGA",
                format = "MANGA",
                romaji = "Manhwa",
                countryOfOrigin = "KR",
            ),
        )
        val unknown = AnilistCatalogProjector.project(
            AnilistMediaObservation(
                id = 3,
                type = "MANGA",
                format = null,
                romaji = "Unclassified",
                countryOfOrigin = "KR",
            ),
        )

        novel.item.format shouldBe tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat.NOVEL
        manhwa.item.format shouldBe tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat.MANHWA
        unknown.item.format shouldBe tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat.UNKNOWN
    }

    @Test
    fun `page rejects two AniList works claiming the same MAL identity`() {
        val first = AnilistMediaObservation(
            id = 1,
            type = "MANGA",
            format = "MANGA",
            romaji = "First",
            idMal = 42,
        )
        val second = AnilistMediaObservation(
            id = 2,
            type = "MANGA",
            format = "MANGA",
            romaji = "Second",
            idMal = 42,
        )

        shouldThrow<IllegalArgumentException> {
            AnilistCatalogProjector.projectPage(listOf(first, second))
        }
    }

    @Test
    fun `weighted tags retain native identity and spoiler evidence without exposing spoiler labels`() {
        val result = AnilistCatalogProjector.project(
            AnilistMediaObservation(
                id = 1,
                type = "MANGA",
                format = "MANGA",
                romaji = "Synthetic",
                idMal = 2,
                tags = listOf(
                    AnilistTagObservation(
                        id = 3,
                        name = "Theme",
                        rank = 95,
                        isMediaSpoiler = false,
                        category = "Theme",
                        isGeneralSpoiler = false,
                        isAdult = false,
                    ),
                    AnilistTagObservation(
                        id = 4,
                        name = "Spoiler",
                        rank = 80,
                        isMediaSpoiler = true,
                        category = "Theme",
                        isGeneralSpoiler = true,
                        isAdult = false,
                    ),
                    AnilistTagObservation(5, "Unknown", null, null),
                    AnilistTagObservation(6, "General spoiler", 60, false, "Theme", true, false),
                    AnilistTagObservation(7, "Adult", 70, false, "Theme", false, true),
                ),
            ),
        )
        result.item.tags shouldBe listOf("Theme")
        result.item.titleEvidence shouldBe listOf(
            CatalogTitleEvidence("anilist", "1", "primary", "Synthetic"),
            CatalogTitleEvidence("anilist", "1", "romaji", "Synthetic"),
        )
        result.item.tagEvidence shouldBe listOf(
            CatalogTagEvidence("anilist", "1", "3", "Theme", 95, false, "Theme", false, false),
            CatalogTagEvidence("anilist", "1", "4", "Spoiler", 80, true, "Theme", true, false),
            CatalogTagEvidence("anilist", "1", "5", "Unknown", null, null),
            CatalogTagEvidence("anilist", "1", "6", "General spoiler", 60, false, "Theme", true, false),
            CatalogTagEvidence("anilist", "1", "7", "Adult", 70, false, "Theme", false, true),
        )
        result.item.externalIds shouldBe emptyMap()
        result.item.identityEvidence shouldBe emptyList()
        result.malClaim shouldBe 2
    }
}
