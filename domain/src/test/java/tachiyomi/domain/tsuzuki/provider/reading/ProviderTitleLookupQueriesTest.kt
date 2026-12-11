package tachiyomi.domain.tsuzuki.provider.reading

import io.kotest.matchers.shouldBe
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.integration.IntegrationId
import tachiyomi.domain.tsuzuki.integration.IntegrationRegistry
import tachiyomi.domain.tsuzuki.integration.model.IntegrationCapability
import tachiyomi.domain.tsuzuki.model.TitleNameObservation
import tachiyomi.domain.tsuzuki.repository.TitleNameObservationRepository

class ProviderTitleLookupQueriesTest {

    @Test
    fun `catalog language key variants receive priority without authorizing disabled integrations`() = runTest {
        val names = object : TitleNameObservationRepository {
            override suspend fun getByTitle(canonicalTitleId: String): List<TitleNameObservation> = listOf(
                TitleNameObservation(canonicalTitleId, "hikka", "uk", "Погляд", 1L),
                TitleNameObservation(canonicalTitleId, "kitsu", "ja-Latn", "Romanized", 1L),
                TitleNameObservation(canonicalTitleId, "kitsu", "en-US", "English", 1L),
                TitleNameObservation(canonicalTitleId, "disabled", "en", "Foreign work", 1L),
            )

            override suspend fun upsert(observation: TitleNameObservation) = error("not used")
        }
        val registry = mockk<IntegrationRegistry>(relaxed = true)
        every {
            registry.isGlobalCapabilityActive(IntegrationId("hikka"), IntegrationCapability.METADATA_BASIC)
        } returns true
        every {
            registry.isGlobalCapabilityActive(IntegrationId("kitsu"), IntegrationCapability.METADATA_BASIC)
        } returns true

        providerTitleLookupQueries("title", "Primary", names, registry, maxVariants = 3) shouldBe
            listOf("Primary", "English", "Romanized")
        providerTitleLookupQueries("title", "Primary", names, registry, maxVariants = 6) shouldBe
            listOf("Primary", "English", "Romanized", "Погляд")
    }
}
