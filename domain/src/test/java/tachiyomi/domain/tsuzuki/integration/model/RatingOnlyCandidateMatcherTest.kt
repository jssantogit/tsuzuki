package tachiyomi.domain.tsuzuki.integration.model

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.catalog.model.CatalogIdentityEvidence
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogMetadataEvidence

class RatingOnlyCandidateMatcherTest {
    // Final full-stack checkpoint for multi-provider rating enrichment.

    @Test
    fun `exact title and publication year can corroborate an ephemeral rating match`() {
        val item = CatalogItem(
            provider = "kitsu",
            providerId = "1",
            title = "Star-Embracing Swordmaster",
            startDate = "2023-09-19",
        )
        val candidate = CatalogItem(
            provider = "mangaupdates",
            providerId = "42",
            title = "Star Embracing Swordmaster",
            startDate = "2023",
        )

        matchRatingOnlyCandidate(item, listOf(candidate)) shouldBe candidate
    }

    @Test
    fun `title equality alone never proves a rating-only match`() {
        val item = CatalogItem(
            provider = "kitsu",
            providerId = "1",
            title = "Same Title",
        )
        val candidate = CatalogItem(
            provider = "bangumi",
            providerId = "2",
            title = "Same Title",
        )

        matchRatingOnlyCandidate(item, listOf(candidate)) shouldBe null
    }

    @Test
    fun `creator identity can corroborate a rating-only match when year is unavailable`() {
        val item = CatalogItem(
            provider = "mal",
            providerId = "1",
            title = "Vagabond",
            authors = listOf("Takehiko Inoue"),
        )
        val candidate = CatalogItem(
            provider = "bangumi",
            providerId = "2",
            title = "Vagabond",
            authors = listOf("Takehiko Inoue"),
        )

        matchRatingOnlyCandidate(item, listOf(candidate)) shouldBe candidate
    }

    @Test
    fun `complete romanized credit can corroborate an exact title without creating a mapping`() {
        val item = CatalogItem("mal", "113835", "Blades of the Guardians", authors = listOf("Xianzhe Xu"))
        val peer = item.copy(provider = "mangaupdates", providerId = "49248866774", authors = listOf("Xu Xian Zhe"))
        matchRatingOnlyCandidate(item, listOf(peer)) shouldBe peer
        matchRatingOnlyCandidate(item, listOf(peer.copy(authors = listOf("Xu Xian")))) shouldBe null
        matchRatingOnlyCandidate(item, listOf(peer.copy(title = "Unrelated"))) shouldBe null
    }

    @Test
    fun `positive corroboration cannot override explicit bibliographic contradictions`() {
        val item = CatalogItem(
            provider = "kitsu",
            providerId = "1",
            title = "The Fable",
            format = CatalogItemFormat.MANGA,
            startDate = "2014-11-01",
            authors = listOf("Fixture Author"),
            externalIds = mapOf("mal" to "12"),
        )
        val candidate = item.copy(provider = "mal", providerId = "12", externalIds = emptyMap())

        matchRatingOnlyCandidate(item, listOf(candidate)) shouldBe candidate
        val incompatible = listOf(
            candidate.copy(providerId = "99"),
            candidate.copy(externalIds = mapOf("kitsu" to "99")),
            candidate.copy(externalIds = mapOf("mal" to "99")),
            candidate.copy(hasIdentityConflict = true),
            candidate.copy(format = CatalogItemFormat.MANHWA),
            candidate.copy(startDate = "2022"),
            candidate.copy(startDate = "2014-12-01"),
            candidate.copy(authors = listOf("Different Creator")),
            candidate.copy(title = "The Fable Extras", titles = mapOf("en" to "The Fable")),
        )
        incompatible.forEach { rejected ->
            matchRatingOnlyCandidate(item, listOf(rejected)) shouldBe null
        }
        matchRatingOnlyCandidate(item.copy(hasIdentityConflict = true), listOf(candidate)) shouldBe null
    }

    @Test
    fun `rating-only matching rejects contradictory origins and creator roles even with a shared title and year`() {
        val item = CatalogItem(
            "mal",
            "1",
            "Work",
            country = "Japan",
            startDate = "2020",
            authors = listOf("Author A"),
            artists = listOf("Artist B"),
        )
        val peer = item.copy(provider = "anilist", providerId = "2", country = "JP")
        matchRatingOnlyCandidate(item, listOf(peer)) shouldBe peer
        matchRatingOnlyCandidate(item, listOf(peer.copy(country = "KR"))) shouldBe null
        matchRatingOnlyCandidate(
            item,
            listOf(
                peer.copy(
                    country = null,
                    metadataEvidence = listOf(
                        CatalogMetadataEvidence("anilist", "2", CatalogItemFormat.UNKNOWN, "KR"),
                    ),
                ),
            ),
        ) shouldBe null
        matchRatingOnlyCandidate(item, listOf(peer.copy(authors = listOf("Artist B")))) shouldBe null
        matchRatingOnlyCandidate(item, listOf(peer.copy(country = null))) shouldBe peer.copy(country = null)
    }

    @Test
    fun `rating-only matching uses connected retained identity claims and rejects quarantined evidence`() {
        val item = CatalogItem(
            "mal",
            "1",
            "Work",
            startDate = "2020",
            identityEvidence = listOf(CatalogIdentityEvidence("mal", "1", "anilist", "2")),
        )
        val peer = CatalogItem("anilist", "2", "Work", startDate = "2020")
        matchRatingOnlyCandidate(item, listOf(peer)) shouldBe peer
        matchRatingOnlyCandidate(item, listOf(peer.copy(providerId = "3"))) shouldBe null
        matchRatingOnlyCandidate(item.copy(identityConflict = true), listOf(peer)) shouldBe null
        matchRatingOnlyCandidate(
            item,
            listOf(peer.copy(identityEvidence = listOf(CatalogIdentityEvidence("kitsu", "k", "mal", "1")))),
        ) shouldBe null
    }

    @Test
    fun `unknown format and missing creator do not veto corroborated year`() {
        val item = CatalogItem("kitsu", "1", "Work", startDate = "2024", authors = listOf("Author"))
        val candidate = CatalogItem("mal", "12", "Work", format = CatalogItemFormat.MANGA, startDate = "2024")
        matchRatingOnlyCandidate(item, listOf(candidate)) shouldBe candidate
    }

    @Test
    fun `ambiguous corroborated candidates fail closed`() {
        val item = CatalogItem(
            provider = "mal",
            providerId = "1",
            title = "Duplicate",
            startDate = "2020-01-01",
        )
        val candidates = listOf(
            CatalogItem("mangaupdates", "2", "Duplicate", startDate = "2020"),
            CatalogItem("mangaupdates", "3", "Duplicate", startDate = "2020"),
        )

        matchRatingOnlyCandidate(item, candidates) shouldBe null
    }
}
