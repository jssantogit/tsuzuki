package tachiyomi.domain.tsuzuki.catalog.model

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class CatalogIdentityConflictTest {

    private fun row(provider: String, id: String, links: Map<String, String> = emptyMap()): CatalogItem =
        CatalogItem(provider = provider, providerId = id, title = "$provider:$id", externalIds = links)

    @Test
    fun `conflicting transitive component is rejected in every ordering`() {
        val mal = row("mal", "1")
        val kitsu = row("kitsu", "2", mapOf("mal" to "1"))
        val anilist = row("anilist", "3", mapOf("kitsu" to "2", "mal" to "9"))
        val orders = listOf(
            listOf(mal, kitsu, anilist),
            listOf(mal, anilist, kitsu),
            listOf(kitsu, mal, anilist),
            listOf(kitsu, anilist, mal),
            listOf(anilist, mal, kitsu),
            listOf(anilist, kitsu, mal),
        )
        orders.forEach { input ->
            val result = mergeCatalogItemsByVerifiedIdentity(input)
            result.size shouldBe 3
            result.all { it.identityConflict && it.externalIds == mapOf(it.provider to it.providerId) } shouldBe true
            result.map { it.title }.toSet() shouldBe input.map { it.title }.toSet()
        }
    }

    @Test
    fun `two native identities sharing one foreign claim remain separate`() {
        val a = row("anilist", "1", mapOf("mal" to "5"))
        val b = row("anilist", "2", mapOf("mal" to "5"))
        val result = mergeCatalogItemsByVerifiedIdentity(listOf(a, b))
        result.size shouldBe 2
        result.all { it.identityConflict } shouldBe true
    }

    @Test
    fun `self contradicting external id is quarantined`() {
        val result = mergeCatalogItemsByVerifiedIdentity(
            listOf(row("mal", "1", mapOf("mal" to "2"))),
        ).single()
        result.providerId shouldBe "1"
        result.externalIds shouldBe mapOf(result.provider to result.providerId)
        result.identityConflict shouldBe true
    }

    @Test
    fun `quarantine prevents later alias sharing and regrouping`() {
        val a = row("mal", "1")
        val b = row("kitsu", "2", mapOf("mal" to "1"))
        val c = row("anilist", "3", mapOf("kitsu" to "2", "mal" to "9"))
        val rows = harmonizeCatalogTitlesAcrossSections(listOf(listOf(a, b), listOf(c)))
        rows.flatten().all {
            it.identityConflict && it.titles.isEmpty() &&
                it.externalIds == mapOf(it.provider to it.providerId)
        } shouldBe
            true
        val merged = mergeCatalogItemsByVerifiedIdentity(rows.flatten() + b)
        merged.size shouldBe 3
        merged.all { it.identityConflict && it.safeExternalIdsOrNull() == null } shouldBe true
    }

    @Test
    fun `consistent transitive links preserve independent tag evidence`() {
        val a = row("mal", "1")
        val tag1 = CatalogTagEvidence("kitsu", "2", "theme-a", "Theme", 30)
        val tag2 = CatalogTagEvidence("anilist", "3", "99", "Theme", 80, false)
        val b = row("kitsu", "2", mapOf("mal" to "1")).copy(tagEvidence = listOf(tag1))
        val c = row("anilist", "3", mapOf("kitsu" to "2")).copy(tagEvidence = listOf(tag2))
        val result = mergeCatalogItemsByVerifiedIdentity(listOf(a, b, c)).single()
        result.identityConflict shouldBe false
        result.externalIds shouldBe mapOf("mal" to "1", "kitsu" to "2", "anilist" to "3")
        result.tagEvidence.toSet() shouldBe setOf(tag1, tag2)
        result.titleEvidence.map { it.provider }.toSet() shouldBe setOf("mal", "kitsu", "anilist")
        result.identityEvidence.toSet() shouldBe setOf(
            CatalogIdentityEvidence("kitsu", "2", "mal", "1"),
            CatalogIdentityEvidence("anilist", "3", "kitsu", "2"),
        )
        result.safeExternalIdsOrNull() shouldBe mapOf("kitsu" to "2", "anilist" to "3")
    }

    @Test
    fun `legacy merged rows without identity provenance cannot expose aliases or crosswalks`() {
        val legacy = row("mal", "1", mapOf("kitsu" to "2")).copy(
            format = CatalogItemFormat.MANHWA,
            titles = mapOf("en" to "Kitsu English", "source:kitsu" to "Kitsu alias"),
        )

        legacy.identityConflict shouldBe false
        legacy.safeExternalIdsOrNull() shouldBe null
        legacy.preferredDisplayTitle() shouldBe "mal:1"

        val merged = mergeCatalogItemsByVerifiedIdentity(listOf(legacy)).single()
        merged.identityEvidence shouldBe emptyList()
        merged.safeExternalIdsOrNull() shouldBe null
        merged.preferredDisplayTitle() shouldBe "mal:1"
    }

    @Test
    fun `safe external projection excludes the native provider identity`() {
        row("kitsu", "42").safeExternalIdsOrNull() shouldBe emptyMap()
        row("kitsu", "42", mapOf("mal" to "13")).safeExternalIdsOrNull() shouldBe mapOf("mal" to "13")
    }

    @Test
    fun `inconsistent retained provenance cannot be projected as a safe crosswalk`() {
        val item = row("kitsu", "2", mapOf("mal" to "1")).copy(
            identityEvidence = listOf(CatalogIdentityEvidence("kitsu", "2", "mal", "9")),
        )
        item.safeExternalIdsOrNull() shouldBe null
    }

    @Test
    fun `disconnected identity evidence quarantines every row in the claimed component`() {
        val disconnected = row("anilist", "3").copy(
            identityEvidence = listOf(CatalogIdentityEvidence("mal", "1", "kitsu", "2")),
        )
        val result = mergeCatalogItemsByVerifiedIdentity(
            listOf(disconnected, row("mal", "1"), row("kitsu", "2")),
        )

        result.size shouldBe 3
        result.all {
            it.identityConflict && it.externalIds == mapOf(it.provider to it.providerId) &&
                it.safeExternalIdsOrNull() == null
        } shouldBe
            true
        result.map { it.provider }.toSet() shouldBe setOf("anilist", "mal", "kitsu")
        disconnected.safeExternalIdsOrNull() shouldBe null
    }

    @Test
    fun `title metadata and tag evidence must belong to a connected provider work`() {
        val item = row("kitsu", "2", mapOf("mal" to "1")).copy(
            titleEvidence = listOf(CatalogTitleEvidence("mal", "9", "en", "Unrelated title")),
            metadataEvidence = listOf(CatalogMetadataEvidence("mal", "9", CatalogItemFormat.MANHWA, "KR")),
            tagEvidence = listOf(
                CatalogTagEvidence("mal", "9", "tag-1", "Unrelated tag", 88, false, "Theme", false, false),
            ),
        )

        item.safeExternalIdsOrNull() shouldBe null
        item.preferredDisplayTitle() shouldBe item.title
        item.safeTagEvidence() shouldBe emptyList()

        val quarantined = mergeCatalogItemsByVerifiedIdentity(listOf(item)).single()
        quarantined.identityConflict shouldBe true
        quarantined.externalIds shouldBe mapOf(quarantined.provider to quarantined.providerId)
        quarantined.safeTagEvidence() shouldBe emptyList()
    }

    @Test
    fun `scores from providers outside the connected identity are suppressed`() {
        val item = row("kitsu", "2").copy(
            scores = listOf(CatalogScore(provider = "mal", value = 88.0, maxValue = 100.0)),
        )

        item.safeExternalIdsOrNull() shouldBe emptyMap()
        item.safeScores() shouldBe emptyList()
    }

    @Test
    fun `harmonized sections preserve complete crosswalks when later merged`() {
        val mal = row("mal", "1").copy(titles = mapOf("en" to "One Piece"))
        val kitsu = row("kitsu", "2", mapOf("mal" to "1")).copy(titles = mapOf("ja" to "ワンピース"))
        val harmonized = harmonizeCatalogTitlesAcrossSections(listOf(listOf(mal), listOf(kitsu)))
        val merged = mergeCatalogItemsByVerifiedIdentity(harmonized.flatten()).single()

        merged.externalIds shouldBe mapOf("mal" to "1", "kitsu" to "2")
        merged.identityEvidence shouldBe listOf(CatalogIdentityEvidence("kitsu", "2", "mal", "1"))
        merged.titleEvidence.map { it.provider }.toSet() shouldBe setOf("mal", "kitsu")
    }

    @Test
    fun `section harmonization quarantines a previously merged transitive conflict`() {
        val mal = row("mal", "1").copy(titles = mapOf("en" to "Native English"))
        val kitsu = row("kitsu", "2", mapOf("mal" to "1")).copy(titles = mapOf("romaji" to "Foreign Alias"))
        val previouslyMerged = mergeCatalogItemsByVerifiedIdentity(listOf(mal, kitsu)).single()
        val ani = row("anilist", "3", mapOf("kitsu" to "2", "mal" to "9"))

        val result = harmonizeCatalogTitlesAcrossSections(listOf(listOf(previouslyMerged), listOf(ani)))

        result.flatten().all { it.identityConflict && it.safeExternalIdsOrNull() == null } shouldBe true
        val quarantinedMal = result[0].single()
        quarantinedMal.titles shouldBe mapOf("en" to "Native English")
        quarantinedMal.title shouldBe "mal:1"
        quarantinedMal.identityEvidence.toSet() shouldBe setOf(
            CatalogIdentityEvidence("kitsu", "2", "mal", "1"),
            CatalogIdentityEvidence("anilist", "3", "kitsu", "2"),
            CatalogIdentityEvidence("anilist", "3", "mal", "9"),
        )
    }

    @Test
    fun `quarantine strips aliases inherited from a previously merged provider`() {
        val malTag = CatalogTagEvidence("mal", "1", "m1", "Action", 70)
        val kitsuTag = CatalogTagEvidence("kitsu", "2", "k1", "Adventure", 80)
        val anilistTag = CatalogTagEvidence("anilist", "3", "a1", "Drama", 90)
        val mal = row("mal", "1").copy(
            titles = mapOf("en" to "Native English"),
            tagEvidence = listOf(malTag),
            score = CatalogScore("mal", 85.0, 100.0),
            scores = listOf(CatalogScore("mal", 85.0, 100.0)),
            format = CatalogItemFormat.UNKNOWN,
            country = null,
        )
        val kitsu = row("kitsu", "2", mapOf("mal" to "1")).copy(
            titles = mapOf("ja" to "Kitsu Japanese"),
            tagEvidence = listOf(kitsuTag),
            score = CatalogScore("kitsu", 90.0, 100.0),
            scores = listOf(CatalogScore("kitsu", 90.0, 100.0)),
            format = CatalogItemFormat.MANHWA,
            country = "KR",
        )
        val previouslyMerged = mergeCatalogItemsByVerifiedIdentity(listOf(mal, kitsu)).single()
        previouslyMerged.titles["source:kitsu"] shouldBe "kitsu:2"
        previouslyMerged.titleEvidence.map { it.provider }.toSet() shouldBe setOf("mal", "kitsu")
        previouslyMerged.format shouldBe CatalogItemFormat.MANHWA

        val conflictingAniList = row(
            "anilist",
            "3",
            mapOf("kitsu" to "2", "mal" to "9"),
        ).copy(
            titles = mapOf("en" to "AniList English"),
            tagEvidence = listOf(anilistTag),
            score = CatalogScore("anilist", 95.0, 100.0),
            scores = listOf(CatalogScore("anilist", 95.0, 100.0)),
        )
        val result = mergeCatalogItemsByVerifiedIdentity(listOf(previouslyMerged, conflictingAniList))

        result.size shouldBe 2
        val quarantinedMal = result.single { it.provider == "mal" }
        quarantinedMal.identityConflict shouldBe true
        quarantinedMal.title shouldBe "mal:1"
        quarantinedMal.format shouldBe CatalogItemFormat.UNKNOWN
        quarantinedMal.country shouldBe null
        quarantinedMal.titles shouldBe mapOf("en" to "Native English")
        quarantinedMal.titleEvidence.all { it.provider == "mal" && it.providerWorkId == "1" } shouldBe true
        quarantinedMal.externalIds shouldBe mapOf(quarantinedMal.provider to quarantinedMal.providerId)
        quarantinedMal.safeExternalIdsOrNull() shouldBe null
        quarantinedMal.identityEvidence.toSet() shouldBe setOf(
            CatalogIdentityEvidence("kitsu", "2", "mal", "1"),
            CatalogIdentityEvidence("anilist", "3", "kitsu", "2"),
            CatalogIdentityEvidence("anilist", "3", "mal", "9"),
        )
        val quarantinedAniList = result.single { it.provider == "anilist" }
        quarantinedAniList.tagEvidence shouldBe listOf(anilistTag)
        quarantinedAniList.safeTagEvidence() shouldBe listOf(anilistTag)
        quarantinedAniList.scores.map { it.provider } shouldBe listOf("anilist")
        quarantinedAniList.safeScores().map { it.provider } shouldBe listOf("anilist")
        quarantinedAniList.score?.provider shouldBe "anilist"
        quarantinedAniList.safeScore()?.provider shouldBe "anilist"
        quarantinedAniList.identityEvidence.toSet() shouldBe setOf(
            CatalogIdentityEvidence("kitsu", "2", "mal", "1"),
            CatalogIdentityEvidence("anilist", "3", "kitsu", "2"),
            CatalogIdentityEvidence("anilist", "3", "mal", "9"),
        )
    }

    @Test
    fun `new crosswalks added after known provenance are retained without duplicating merged identities`() {
        val item = row("kitsu", "2", mapOf("mal" to "1")).copy(
            identityEvidence = listOf(CatalogIdentityEvidence("kitsu", "2", "mal", "1")),
            externalIds = mapOf("mal" to "1", "bangumi" to "8"),
        )

        mergeCatalogItemsByVerifiedIdentity(listOf(item)).single().identityEvidence.toSet() shouldBe setOf(
            CatalogIdentityEvidence("kitsu", "2", "mal", "1"),
            CatalogIdentityEvidence("kitsu", "2", "bangumi", "8"),
        )
    }

    @Test
    fun `merged projection never attributes later unprovenanced IDs to its representative`() {
        val mergedProjection = row("mal", "1").copy(
            titles = mapOf("source:kitsu" to "Kitsu alias"),
            externalIds = mapOf("mal" to "1", "kitsu" to "2", "bangumi" to "8"),
            identityEvidence = listOf(CatalogIdentityEvidence("kitsu", "2", "mal", "1")),
        )

        mergedProjection.safeExternalIdsOrNull() shouldBe null

        val result = mergeCatalogItemsByVerifiedIdentity(listOf(mergedProjection)).single()
        result.identityConflict shouldBe true
        result.externalIds shouldBe mapOf(result.provider to result.providerId)
        result.safeExternalIdsOrNull() shouldBe null
        result.identityEvidence shouldBe listOf(CatalogIdentityEvidence("kitsu", "2", "mal", "1"))
    }

    @Test
    fun `legacy merged rows do not invent provenance and retain every later crosswalk claim`() {
        val previouslyMerged = row(
            "mal",
            "1",
            mapOf("kitsu" to "2", "bangumi" to "8"),
        ).copy(
            titles = mapOf("source:kitsu" to "Kitsu alias", "en" to "Shared English"),
            format = CatalogItemFormat.MANHWA,
        )
        val contradictory = row("anilist", "3", mapOf("kitsu" to "2", "mal" to "9"))

        val result = mergeCatalogItemsByVerifiedIdentity(listOf(previouslyMerged, contradictory))
        val quarantined = result.single { it.provider == "mal" }

        quarantined.title shouldBe "mal:1"
        quarantined.titles shouldBe emptyMap()
        quarantined.format shouldBe CatalogItemFormat.UNKNOWN
        quarantined.metadataEvidence shouldBe emptyList()
        quarantined.identityEvidence.toSet() shouldBe setOf(
            CatalogIdentityEvidence("anilist", "3", "kitsu", "2"),
            CatalogIdentityEvidence("anilist", "3", "mal", "9"),
        )
    }

    @Test
    fun `unflagged transitive conflict cannot expose a foreign display alias`() {
        val mal = row("mal", "1").copy(
            format = CatalogItemFormat.MANGA,
            titles = mapOf("en" to "Native English"),
        )
        val kitsu = row("kitsu", "2", mapOf("mal" to "1")).copy(
            titles = mapOf("romaji" to "Foreign Alias"),
        )
        val merged = mergeCatalogItemsByVerifiedIdentity(listOf(mal, kitsu)).single()
        merged.preferredDisplayTitle() shouldBe "Foreign Alias"

        val contradictory = merged.copy(externalIds = merged.externalIds + ("mal" to "9"))
        contradictory.identityConflict shouldBe false
        contradictory.safeExternalIdsOrNull() shouldBe null
        contradictory.preferredDisplayTitle() shouldBe "mal:1"
    }

    @Test
    fun `unsafe identity rows do not expose unprovenanced display aliases`() {
        val item = row("mal", "1", mapOf("mal" to "9")).copy(
            format = CatalogItemFormat.MANHWA,
            titles = mapOf("en" to "Foreign alias"),
        )

        item.safeExternalIdsOrNull() shouldBe null
        item.preferredDisplayTitle() shouldBe item.title
    }

    @Test
    fun `safe rating view rejects unflagged self namespace conflict`() {
        val item = row("mal", "1", mapOf("mal" to "9")).copy(
            score = CatalogScore("mal", 80.0, 100.0),
        )
        item.safeScores() shouldBe emptyList()
        item.safeScore() shouldBe null
        item.safeTagEvidence() shouldBe emptyList()
    }

    @Test
    fun `unrelated component remains eligible despite another conflict`() {
        val rows = listOf(
            row("anilist", "1", mapOf("mal" to "7")),
            row("anilist", "2", mapOf("mal" to "7")),
            row("mal", "9"),
            row("kitsu", "3", mapOf("mal" to "9")),
        )
        val result = mergeCatalogItemsByVerifiedIdentity(rows)
        result.count { it.identityConflict } shouldBe 2
        result.single { !it.identityConflict }.externalIds shouldBe mapOf("mal" to "9", "kitsu" to "3")
    }
}
