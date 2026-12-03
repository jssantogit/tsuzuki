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
            result.all { it.identityConflict && it.externalIds.isEmpty() } shouldBe true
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
        result.externalIds shouldBe emptyMap()
        result.identityConflict shouldBe true
    }

    @Test
    fun `quarantine prevents later alias sharing and regrouping`() {
        val a = row("mal", "1")
        val b = row("kitsu", "2", mapOf("mal" to "1"))
        val c = row("anilist", "3", mapOf("kitsu" to "2", "mal" to "9"))
        val rows = harmonizeCatalogTitlesAcrossSections(listOf(listOf(a, b), listOf(c)))
        rows.flatten().all { it.identityConflict && it.titles.isEmpty() && it.externalIds.isEmpty() } shouldBe true
        val merged = mergeCatalogItemsByVerifiedIdentity(rows.flatten() + b)
        merged.size shouldBe 4
        merged.all { it.identityConflict } shouldBe true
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
