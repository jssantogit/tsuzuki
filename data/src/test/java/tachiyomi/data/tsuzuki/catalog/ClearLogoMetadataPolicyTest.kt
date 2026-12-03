package tachiyomi.data.tsuzuki.catalog

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class ClearLogoMetadataPolicyTest {

    @Test
    fun `only public domain CC0 and attribution licenses are eligible`() {
        ClearLogoMetadataPolicy.normalizeLicense("Public domain") shouldBe "Public domain"
        ClearLogoMetadataPolicy.normalizeLicense("PD-textlogo") shouldBe "Public domain"
        ClearLogoMetadataPolicy.normalizeLicense("CC0 1.0") shouldBe "CC0"
        ClearLogoMetadataPolicy.normalizeLicense("CC BY 4.0") shouldBe "CC BY 4.0"
        ClearLogoMetadataPolicy.normalizeLicense("CC BY-SA 3.0") shouldBe "CC BY-SA 3.0"
        ClearLogoMetadataPolicy.normalizeLicense("CC BY-NC 4.0") shouldBe null
        ClearLogoMetadataPolicy.normalizeLicense("CC BY-ND 4.0") shouldBe null
        ClearLogoMetadataPolicy.normalizeLicense("All rights reserved") shouldBe null
    }

    @Test
    fun `attribution requirements are preserved for creative commons licenses`() {
        ClearLogoMetadataPolicy.requiresAttribution("CC BY 4.0") shouldBe true
        ClearLogoMetadataPolicy.requiresAttribution("CC BY-SA 4.0") shouldBe true
        ClearLogoMetadataPolicy.requiresAttribution("CC0") shouldBe false
        ClearLogoMetadataPolicy.requiresAttribution("Public domain") shouldBe false
    }

    @Test
    fun `anime-only logos are rejected when Commons metadata identifies them as anime`() {
        ClearLogoMetadataPolicy.isNotAnimeOnly("The logo of a Japanese manga series", emptyList()) shouldBe true
        ClearLogoMetadataPolicy.isNotAnimeOnly("", listOf("Category:1999 manga logos")) shouldBe true
        ClearLogoMetadataPolicy.isNotAnimeOnly(
            "Logo for an anime television series",
            listOf("Category:Anime logos"),
        ) shouldBe false
        ClearLogoMetadataPolicy.isNotAnimeOnly(
            "Logo for an anime television series",
            listOf("Category:1999 manga logos"),
        ) shouldBe true
        ClearLogoMetadataPolicy.isNotAnimeOnly("", emptyList()) shouldBe true
    }

    @Test
    fun `Commons HTML attribution is normalized without leaking escaped markup`() {
        ClearLogoMetadataPolicy.plainText("<span>Artist &quot;Name&quot;</span> &amp; Studio") shouldBe
            "Artist \"Name\" & Studio"
    }

    @Test
    fun `only HTTPS Wikimedia image hosts are accepted`() {
        ClearLogoMetadataPolicy.isTrustedThumbnailUrl(
            "https://upload.wikimedia.org/wikipedia/commons/thumb/example.png",
        ) shouldBe true
        ClearLogoMetadataPolicy.isTrustedThumbnailUrl("https://thumb.wikimedia.org/example.png") shouldBe true
        ClearLogoMetadataPolicy.isTrustedThumbnailUrl("http://upload.wikimedia.org/example.png") shouldBe false
        ClearLogoMetadataPolicy.isTrustedThumbnailUrl("https://example.com/logo.png") shouldBe false
    }
}
