package tachiyomi.core.provider.runtime

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class MangaAllInventoryTransportPolicyTest {

    @Test
    fun `published code18 activates reviewed inventory transport without widening version scope`() {
        val request = ProviderRuntimeInvocationRequest(
            protocolVersion = ProviderRuntimeProtocol.VERSION,
            invocationId = "inventory",
            providerId = "app.tsuzuki.mangaall",
            artifactVersionCode = 18,
            capabilityId = "reading.lookup",
            capabilityVersion = 1,
            configurationFingerprint = "fixture",
            fileName = "main.js",
            limits = ProviderRuntimeLimitsDto(),
        )
        for (version in 17L..20L) {
            for (capability in listOf("reading.lookup", "reading.chapters", "reading.pages")) {
                MangaAllInventoryTransportPolicy.applies(
                    request.copy(artifactVersionCode = version, capabilityId = capability),
                ) shouldBe true
            }
        }
        for (denied in listOf(
            request.copy(artifactVersionCode = 16),
            request.copy(artifactVersionCode = 20),
            request.copy(providerId = "org.example.other"),
            request.copy(capabilityVersion = 2),
            request.copy(capabilityId = "catalog.search"),
        )) {
            MangaAllInventoryTransportPolicy.applies(denied) shouldBe false
        }
    }
}
