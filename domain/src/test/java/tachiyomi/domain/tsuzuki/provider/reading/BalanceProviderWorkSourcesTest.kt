package tachiyomi.domain.tsuzuki.provider.reading

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.provider.ProviderId

class BalanceProviderWorkSourcesTest {
    @Test
    fun `source families get a turn before second same source edition`() {
        fun assessment(id: String) = ProviderWorkSourceAssessment(
            ref = ProviderBindingRef(ProviderId("app.tsuzuki.mangaall"), "en", id),
            workVerification = ProviderWorkVerification.AUTHOR_CORROBORATED,
            sourceChapterPageAttested = true,
            editionQualification = ProviderSourceEditionQualification.UNRESOLVED,
        )
        val dex1 = assessment("mangadex:one")
        val dex2 = assessment("mangadex:two")
        val dex3 = assessment("mangadex:three")
        val fire = assessment("mangafire:four")
        val dot = assessment("mangadot:5")
        balanceWorkSources(listOf(dex1, dex2, dex3, fire, dot, dex1)) shouldBe
            listOf(dex1, fire, dot, dex2, dex3)
    }

    @Test
    fun `reserve missing source families across multiple title lookups`() {
        fun assessment(id: String) = ProviderWorkSourceAssessment(
            ref = ProviderBindingRef(ProviderId("app.tsuzuki.mangaall"), "es", id),
            workVerification = ProviderWorkVerification.AUTHOR_CORROBORATED,
            sourceChapterPageAttested = true,
            editionQualification = ProviderSourceEditionQualification.UNRESOLVED,
        )
        val families = setOf("mangadex", "mangadot", "mangafire")
        val dex1 = assessment("mangadex:one")
        val dex2 = assessment("mangadex:two")
        val dex3 = assessment("mangadex:three")
        val dot = assessment("mangadot:5")
        val fire = assessment("mangafire:four")
        val initial = reserveSourceFamilySlots(
            listOf(dex1, dex2, dex3),
            emptySet(),
            null,
            families,
            3,
        )
        initial shouldBe listOf(dex1)
        reserveSourceFamilySlots(
            listOf(dex2, dex3, dot, fire),
            initial.map { it.ref }.toSet(),
            null,
            families,
            3,
        ) shouldBe listOf(dot, fire)
        reserveSourceFamilySlots(
            listOf(dex1, dex2, dex3),
            emptySet(),
            "mangadex",
            families,
            3,
        ) shouldBe listOf(dex1)
    }
    @Test
    fun `expanded family research budget reserves all missing families before duplicate editions`() {
        fun assessment(id: String) = ProviderWorkSourceAssessment(
            ref = ProviderBindingRef(ProviderId("app.tsuzuki.mangaall"), "en", id),
            workVerification = ProviderWorkVerification.AUTHOR_CORROBORATED,
            sourceChapterPageAttested = true,
            editionQualification = ProviderSourceEditionQualification.UNRESOLVED,
        )
        val dex = assessment("mangadex:one")
        val duplicate = assessment("mangadex:two")
        val candidates = PLANNED_MANGAALL_FAMILIES.filterNot { it == "mangadex" }
            .map { assessment("$it:one") }
        val result = reserveSourceFamilySlots(
            listOf(dex, duplicate) + candidates,
            emptySet(),
            null,
            PLANNED_MANGAALL_FAMILIES,
            PLANNED_MANGAALL_FAMILIES.size,
            ::plannedMangaAllSourceFamily,
        )
        result shouldBe listOf(dex) + candidates
        MangaAllReadingIdentity.supportsRequestedLanguage(assessment("mangaball:one").ref, 12L) shouldBe false
        plannedMangaAllSourceFamily(assessment("mangaball:one").ref) shouldBe "mangaball"
    }
}
