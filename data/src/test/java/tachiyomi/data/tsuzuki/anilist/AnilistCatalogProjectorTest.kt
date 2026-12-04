package tachiyomi.data.tsuzuki.anilist

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.catalog.model.CatalogIdentityEvidence
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogMetadataEvidence
import tachiyomi.domain.tsuzuki.catalog.model.CatalogTagEvidence
import tachiyomi.domain.tsuzuki.catalog.model.CatalogTitleEvidence

class AnilistCatalogProjectorTest {

    @Test
    fun `format mapping distinguishes novels from manga origin and missing formats`() {
        val novel = AnilistCatalogProjector.project(
            AnilistMediaObservation(
                id = 1,
                type = "MANGA",
                isAdult = false,
                format = "NOVEL",
                romaji = "Light novel",
                countryOfOrigin = "JP",
            ),
        )
        val manhwa = AnilistCatalogProjector.project(
            AnilistMediaObservation(
                id = 2,
                type = "MANGA",
                isAdult = false,
                format = "MANGA",
                romaji = "Manhwa",
                countryOfOrigin = "KR",
            ),
        )
        val unknown = AnilistCatalogProjector.project(
            AnilistMediaObservation(
                id = 3,
                type = "MANGA",
                isAdult = false,
                format = null,
                romaji = "Unclassified",
                countryOfOrigin = "KR",
            ),
        )

        novel.item.format shouldBe CatalogItemFormat.NOVEL
        manhwa.item.format shouldBe CatalogItemFormat.MANHWA
        unknown.item.format shouldBe CatalogItemFormat.UNKNOWN
    }

    @Test
    fun `explicitly adult media is rejected from bibliographic projection`() {
        shouldThrow<IllegalArgumentException> {
            AnilistCatalogProjector.project(
                AnilistMediaObservation(
                    id = 99,
                    type = "MANGA",
                    format = "MANGA",
                    romaji = "Adult entry",
                    isAdult = true,
                ),
            )
        }
    }

    @Test
    fun `unknown adult status is rejected from bibliographic projection`() {
        shouldThrow<IllegalArgumentException> {
            AnilistCatalogProjector.project(
                AnilistMediaObservation(
                    id = 98,
                    type = "MANGA",
                    format = "MANGA",
                    romaji = "Unknown adult status",
                ),
            )
        }
    }

    @Test
    fun `bibliographic fields and provider credits retain their native source`() {
        val result = AnilistCatalogProjector.project(
            AnilistMediaObservation(
                id = 12,
                type = "MANGA",
                isAdult = false,
                format = "MANGA",
                romaji = "Native title",
                english = "English title",
                nativeTitle = "日本語",
                countryOfOrigin = "JP",
                status = "RELEASING",
                synopsis = "Provider synopsis",
                coverUrl = "https://example.test/cover.jpg",
                bannerUrl = "https://example.test/banner.jpg",
                authors = listOf("Author A"),
                artists = listOf("Artist B"),
                startDate = "2024-03",
                endDate = null,
            ),
        )

        result.item.synopsis shouldBe "Provider synopsis"
        result.item.coverUrl shouldBe "https://example.test/cover.jpg"
        result.item.bannerUrl shouldBe "https://example.test/banner.jpg"
        result.item.authors shouldBe listOf("Author A")
        result.item.artists shouldBe listOf("Artist B")
        result.item.startDate shouldBe "2024-03"
        result.item.endDate shouldBe null
        result.item.metadataEvidence shouldBe listOf(
            CatalogMetadataEvidence("anilist", "12", CatalogItemFormat.MANGA, "JP"),
        )
    }

    @Test
    fun `page rejects two AniList works claiming the same MAL identity`() {
        val first = AnilistMediaObservation(
            id = 1,
            type = "MANGA",
            isAdult = false,
            format = "MANGA",
            romaji = "First",
            idMal = 42,
        )
        val second = AnilistMediaObservation(
            id = 2,
            type = "MANGA",
            isAdult = false,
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
                isAdult = false,
                format = "MANGA",
                romaji = "Synthetic",
                countryOfOrigin = "JP",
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
        result.item.externalIds shouldBe mapOf("mal" to "2")
        result.item.identityEvidence shouldBe listOf(CatalogIdentityEvidence("anilist", "1", "mal", "2"))
        result.item.metadataEvidence shouldBe listOf(
            CatalogMetadataEvidence("anilist", "1", CatalogItemFormat.MANGA, "JP"),
        )
        result.malClaim shouldBe 2
    }
}
