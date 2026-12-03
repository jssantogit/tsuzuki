package tachiyomi.domain.tsuzuki.catalog

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogTitleIdentity
import tachiyomi.domain.tsuzuki.catalog.model.toCatalogTitleIdentity

class ClearLogoIdentityTest {

    @Test
    fun `provider identifiers map to their exact Wikidata properties`() {
        CatalogTitleIdentity(
            format = CatalogItemFormat.MANGA,
            provider = "app.anilist",
            providerId = "30011",
            externalIds = mapOf("mal" to "11", "kitsu" to "12", "mangaupdates" to "abc1234"),
        ).clearLogoIdentifiers() shouldBe listOf(
            tachiyomi.domain.tsuzuki.catalog.model.ClearLogoExternalId("P11149", "abc1234"),
            tachiyomi.domain.tsuzuki.catalog.model.ClearLogoExternalId("P11494", "12"),
            tachiyomi.domain.tsuzuki.catalog.model.ClearLogoExternalId("P4087", "11"),
            tachiyomi.domain.tsuzuki.catalog.model.ClearLogoExternalId("P8731", "30011"),
        )
    }

    @Test
    fun `provider native and external ids are both retained when consistent`() {
        val identity = CatalogItem(
            provider = "mal",
            providerId = "11",
            title = "Naruto",
            format = CatalogItemFormat.MANGA,
            externalIds = mapOf("anilist" to "30011"),
        ).toCatalogTitleIdentity()
        identity.clearLogoLookupKey() shouldBe "MANGA|P4087:11|P8731:30011"
    }

    @Test
    fun `supported secondary manga identifiers retain their property semantics`() {
        CatalogTitleIdentity(
            format = CatalogItemFormat.MANGA,
            externalIds = mapOf(
                "animeplanet" to "naruto",
                "ann" to "1598",
                "mangabaka" to "270",
                "mangaseek" to "14516",
                "bangumi" to "12345",
                "animeclick" to "11470",
                "bookwalker" to "89094",
                "bookwalkerjp" to "4214",
                "comicwalker" to "KDCW_KS01000004010000_68",
                "dlsite" to "RJ01144225",
                "ebookjapan" to "617109",
                "mediaartsdb" to "M12345",
                "mediaartsdbmanga" to "119313",
                "shikimori" to "11",
            ),
        ).clearLogoIdentifiers() shouldBe listOf(
            tachiyomi.domain.tsuzuki.catalog.model.ClearLogoExternalId("P11259", "4214"),
            tachiyomi.domain.tsuzuki.catalog.model.ClearLogoExternalId("P11348", "naruto"),
            tachiyomi.domain.tsuzuki.catalog.model.ClearLogoExternalId("P11363", "89094"),
            tachiyomi.domain.tsuzuki.catalog.model.ClearLogoExternalId("P11476", "617109"),
            tachiyomi.domain.tsuzuki.catalog.model.ClearLogoExternalId("P11501", "KDCW_KS01000004010000_68"),
            tachiyomi.domain.tsuzuki.catalog.model.ClearLogoExternalId("P11515", "14516"),
            tachiyomi.domain.tsuzuki.catalog.model.ClearLogoExternalId("P14042", "RJ01144225"),
            tachiyomi.domain.tsuzuki.catalog.model.ClearLogoExternalId("P14262", "270"),
            tachiyomi.domain.tsuzuki.catalog.model.ClearLogoExternalId("P1984", "1598"),
            tachiyomi.domain.tsuzuki.catalog.model.ClearLogoExternalId("P4087", "11"),
            tachiyomi.domain.tsuzuki.catalog.model.ClearLogoExternalId("P5732", "12345"),
            tachiyomi.domain.tsuzuki.catalog.model.ClearLogoExternalId("P5849", "11470"),
            tachiyomi.domain.tsuzuki.catalog.model.ClearLogoExternalId("P6369", "119313"),
            tachiyomi.domain.tsuzuki.catalog.model.ClearLogoExternalId("P7886", "M12345"),
        )
    }

    @Test
    fun `case-sensitive provider identifiers are canonicalized before matching`() {
        CatalogTitleIdentity(
            format = CatalogItemFormat.MANGA,
            externalIds = mapOf(
                "comicwalker" to "kdcw_ks01000004010000_68",
                "dlsite" to "rj01144225",
                "mediaartsdb" to "m12345",
            ),
        ).clearLogoIdentifiers() shouldBe listOf(
            tachiyomi.domain.tsuzuki.catalog.model.ClearLogoExternalId("P11501", "KDCW_KS01000004010000_68"),
            tachiyomi.domain.tsuzuki.catalog.model.ClearLogoExternalId("P14042", "RJ01144225"),
            tachiyomi.domain.tsuzuki.catalog.model.ClearLogoExternalId("P7886", "M12345"),
        )
    }

    @Test
    fun `contradictory ids from the same provider reject the identity`() {
        CatalogTitleIdentity(
            format = CatalogItemFormat.MANGA,
            provider = "mal",
            providerId = "11",
            externalIds = mapOf("myanimelist" to "12"),
        ).clearLogoLookupKey() shouldBe null
    }

    @Test
    fun `unsupported formats and missing identifiers never use title similarity`() {
        CatalogTitleIdentity(CatalogItemFormat.NOVEL, externalIds = mapOf("mal" to "11"))
            .clearLogoLookupKey() shouldBe null
        CatalogTitleIdentity(CatalogItemFormat.UNKNOWN, externalIds = mapOf("mal" to "11"))
            .clearLogoLookupKey() shouldBe null
        CatalogTitleIdentity(CatalogItemFormat.MANGA)
            .clearLogoLookupKey() shouldBe null
    }

    @Test
    fun `invalid external ids are ignored`() {
        CatalogTitleIdentity(
            format = CatalogItemFormat.MANGA,
            externalIds = mapOf("mal" to "../11", "anilist" to "0", "mangaupdates" to "bad"),
        ).clearLogoLookupKey() shouldBe null
    }
}
