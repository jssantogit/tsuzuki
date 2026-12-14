package tachiyomi.data.tsuzuki.collections

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.catalog.model.CatalogIdentityEvidence
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemStatus
import tachiyomi.domain.tsuzuki.catalog.model.CatalogMetadataEvidence
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPage
import tachiyomi.domain.tsuzuki.catalog.model.CatalogScore
import tachiyomi.domain.tsuzuki.catalog.model.CatalogTagEvidence
import tachiyomi.domain.tsuzuki.catalog.model.CatalogTitleEvidence
import tachiyomi.domain.tsuzuki.catalog.model.safeExternalIdsOrNull

class CatalogPageCacheJsonCodecTest {

    @Test
    fun `cache payload v6 round trips complete catalog pages`() {
        val page = CatalogPage(
            items = listOf(
                CatalogItem(
                    provider = "kitsu",
                    providerId = "42",
                    title = "Title",
                    titles = mapOf("en" to "Title", "ja" to "タイトル"),
                    synopsis = "Synopsis",
                    coverUrl = "https://example/cover.jpg",
                    bannerUrl = "https://example/banner.jpg",
                    status = CatalogItemStatus.ONGOING,
                    format = CatalogItemFormat.MANGA,
                    score = CatalogScore(
                        provider = "kitsu",
                        value = 91.5,
                        maxValue = 100.0,
                        voteCount = 123,
                    ),
                    genres = listOf("Action"),
                    tags = listOf("Adventure"),
                    tagEvidence = listOf(
                        CatalogTagEvidence("kitsu", "42", "t1", "Adventure", 0, false, "Theme", false, false),
                        CatalogTagEvidence("anilist", "9", "t2", "Mystery", 87, false, "Theme", false, false),
                        CatalogTagEvidence("anilist", "9", "t3", "Unknown rank", null, null, "Theme", null, null),
                    ),
                    externalIds = mapOf("mal" to "13", "anilist" to "9"),
                    country = "JP",
                    metadataEvidence = listOf(
                        CatalogMetadataEvidence("kitsu", "42", CatalogItemFormat.MANGA, "JP"),
                    ),
                    identityEvidence = listOf(
                        CatalogIdentityEvidence("kitsu", "42", "mal", "13"),
                        CatalogIdentityEvidence("anilist", "9", "kitsu", "42"),
                    ),
                    titleEvidence = listOf(CatalogTitleEvidence("kitsu", "42", "en", "Title")),
                    startDate = "2026-01-01",
                    endDate = null,
                    chapterCount = 50,
                    volumeCount = 8,
                ),
                CatalogItem(
                    provider = "anilist",
                    providerId = "9",
                    title = "Quarantined work",
                    identityConflict = true,
                    identityEvidence = listOf(
                        CatalogIdentityEvidence("anilist", "9", "mal", "13"),
                        CatalogIdentityEvidence("anilist", "9", "mal", "14"),
                    ),
                ),
            ),
            hasNextPage = true,
            totalCount = 200,
        )

        CatalogPageCacheJsonCodec.decode(
            CatalogPageCacheJsonCodec.encode(page),
        ) shouldBe page.copy(
            items = page.items.map { it.copy(hasIdentityConflict = it.identityConflict) },
        )
    }

    @Test
    fun `unknown cache payload schema version fails closed`() {
        val page = CatalogPage(
            items = emptyList(),
            hasNextPage = false,
            totalCount = 0,
        )
        val encoded = CatalogPageCacheJsonCodec.encode(page)
            .replaceFirst("\"schemaVersion\":6", "\"schemaVersion\":7")

        shouldThrow<IllegalArgumentException> {
            CatalogPageCacheJsonCodec.decode(encoded)
        }
    }

    @Test
    fun `legacy v5 cache remains readable without v6 metadata provenance`() {
        val page = CatalogPage(
            items = listOf(
                CatalogItem(
                    provider = "kitsu",
                    providerId = "42",
                    title = "Title",
                    externalIds = mapOf("mal" to "13"),
                    tagEvidence = listOf(CatalogTagEvidence("kitsu", "42", "t1", "Adventure", 42, false)),
                    titleEvidence = listOf(CatalogTitleEvidence("kitsu", "42", "en", "Title")),
                    identityEvidence = listOf(CatalogIdentityEvidence("kitsu", "42", "mal", "13")),
                ),
            ),
            hasNextPage = false,
        )
        val legacy = CatalogPageCacheJsonCodec.encode(page)
            .replaceFirst("\"schemaVersion\":6", "\"schemaVersion\":5")
            .replace(",\"metadataEvidence\":[]", "")
        CatalogPageCacheJsonCodec.decode(legacy) shouldBe page
    }

    @Test
    fun `legacy v4 cache preserves crosswalk and tag evidence without identity provenance`() {
        val page = CatalogPage(
            items = listOf(
                CatalogItem(
                    provider = "kitsu",
                    providerId = "42",
                    title = "Title",
                    externalIds = mapOf("mal" to "13"),
                    tagEvidence = listOf(CatalogTagEvidence("kitsu", "42", "t1", "Adventure", 42, false)),
                    titleEvidence = listOf(CatalogTitleEvidence("kitsu", "42", "en", "Title")),
                ),
            ),
            hasNextPage = false,
        )
        val legacy = CatalogPageCacheJsonCodec.encode(page)
            .replaceFirst("\"schemaVersion\":6", "\"schemaVersion\":4")
            .replace(",\"identityEvidence\":[]", "")
            .replace(",\"metadataEvidence\":[]", "")
        CatalogPageCacheJsonCodec.decode(legacy) shouldBe page
    }

    @Test
    fun `legacy v3 cache retains tag weights and identity quarantine without title provenance`() {
        val page = CatalogPage(
            items = listOf(
                CatalogItem(
                    provider = "kitsu",
                    providerId = "42",
                    title = "Title",
                    tagEvidence = listOf(CatalogTagEvidence("kitsu", "42", "t1", "Adventure", 42, false)),
                    identityConflict = true,
                ),
            ),
            hasNextPage = false,
        )
        val legacy = CatalogPageCacheJsonCodec.encode(page)
            .replaceFirst("\"schemaVersion\":6", "\"schemaVersion\":3")
            .replace(",\"titleEvidence\":[]", "")
            .replace(",\"externalIds\":{}", "")
            .replace(",\"identityEvidence\":[]", "")
            .replace(",\"metadataEvidence\":[]", "")
        val decoded = CatalogPageCacheJsonCodec.decode(legacy)
        decoded shouldBe page.copy(
            items = page.items.map { it.copy(hasIdentityConflict = true) },
        )
        decoded.items.single().safeExternalIdsOrNull() shouldBe null
    }

    @Test
    fun `either quarantine marker survives cache reload and blocks external mappings`() {
        val original = CatalogItem(
            provider = "kitsu",
            providerId = "42",
            title = "Title",
            externalIds = mapOf("mal" to "13"),
        )
        listOf(
            original.copy(hasIdentityConflict = true),
            original.copy(identityConflict = true),
        ).forEach { quarantined ->
            val decoded = CatalogPageCacheJsonCodec.decode(
                CatalogPageCacheJsonCodec.encode(CatalogPage(listOf(quarantined), false)),
            ).items.single()
            decoded.hasIdentityConflict shouldBe true
            decoded.identityConflict shouldBe true
            decoded.safeExternalIdsOrNull() shouldBe null
        }
    }

    @Test
    fun `legacy v2 cache has unknown tag weights and no conflict marker`() {
        val page = CatalogPage(listOf(CatalogItem("kitsu", "42", "Title")), false)
        val legacy = CatalogPageCacheJsonCodec.encode(page)
            .replaceFirst("\"schemaVersion\":6", "\"schemaVersion\":2")
            .replace(",\"tagEvidence\":[]", "")
            .replace(",\"identityConflict\":false", "")
            .replace(",\"titleEvidence\":[]", "")
            .replace(",\"externalIds\":{}", "")
            .replace(",\"identityEvidence\":[]", "")
            .replace(",\"metadataEvidence\":[]", "")
        CatalogPageCacheJsonCodec.decode(legacy) shouldBe page
    }
}
