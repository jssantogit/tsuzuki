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
}
