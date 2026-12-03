package tachiyomi.data.tsuzuki.anilist

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.catalog.model.CatalogTagEvidence
import tachiyomi.domain.tsuzuki.catalog.model.CatalogTitleEvidence

class AnilistCatalogProjectorTest {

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
                    AnilistTagObservation(3, "Theme", 95, false),
                    AnilistTagObservation(4, "Spoiler", 80, true),
                    AnilistTagObservation(5, "Unknown", null, null),
                ),
            ),
        )
        result.item.tags shouldBe listOf("Theme")
        result.item.titleEvidence shouldBe listOf(
            CatalogTitleEvidence("anilist", "1", "primary", "Synthetic"),
            CatalogTitleEvidence("anilist", "1", "romaji", "Synthetic"),
        )
        result.item.tagEvidence shouldBe listOf(
            CatalogTagEvidence("anilist", "1", "3", "Theme", 95, false),
            CatalogTagEvidence("anilist", "1", "4", "Spoiler", 80, true),
            CatalogTagEvidence("anilist", "1", "5", "Unknown", null, null),
        )
        result.item.externalIds shouldBe emptyMap()
        result.item.identityEvidence shouldBe emptyList()
        result.malClaim shouldBe 2
    }
}
