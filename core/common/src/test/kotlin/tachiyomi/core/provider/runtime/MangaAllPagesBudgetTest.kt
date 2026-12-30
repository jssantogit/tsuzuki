package tachiyomi.core.provider.runtime

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class MangaAllPagesBudgetTest {
    private val request = ProviderRuntimeInvocationRequest(
        protocolVersion = ProviderRuntimeProtocol.VERSION,
        invocationId = "reader-pages",
        providerId = "app.tsuzuki.mangaall",
        artifactVersionCode = 19,
        capabilityId = "reading.pages",
        capabilityVersion = 1,
        configurationFingerprint = "fixture",
        fileName = "main.js",
        limits = ProviderRuntimeLimitsDto(),
    )

    @Test
    fun `reviewed page capability reserves Host and script completion inside smoke deadline`() {
        for (version in listOf(19L, 20L, 21L)) {
            val reviewed = request.copy(artifactVersionCode = version)
            val limits = configure(reviewed)
            limits.wallClockTimeoutMs shouldBe 8_500L
            limits.jsExecutionTimeoutMs shouldBe 8_000L
            MangaAllPagesBudget.hostTimeout(reviewed.copy(limits = limits)) shouldBe 7_500L
        }
        // Existing global limits on resources and output remain unchanged.
        val limits = configure(request)
        limits.memoryLimitBytes shouldBe request.limits.memoryLimitBytes
        limits.stackLimitBytes shouldBe request.limits.stackLimitBytes
        (limits.wallClockTimeoutMs < 10_000L) shouldBe true
        MangaAllPagesBudget.hostTimeout(request) shouldBe null
    }

    @Test
    fun `other providers capabilities versions and explicit limits keep prior budgets`() {
        for (other in listOf(
            request.copy(providerId = "org.example.reader"),
            request.copy(artifactVersionCode = 18),
            request.copy(artifactVersionCode = 22),
            request.copy(capabilityId = "reading.lookup"),
            request.copy(capabilityId = "reading.chapters"),
            request.copy(capabilityVersion = 2),
            request.copy(limits = request.limits.copy(wallClockTimeoutMs = 9_000L, jsExecutionTimeoutMs = 4_000L)),
        )) {
            configure(other) shouldBe other.limits
            MangaAllPagesBudget.hostTimeout(other) shouldBe null
        }
    }

    private fun configure(request: ProviderRuntimeInvocationRequest): ProviderRuntimeLimitsDto =
        MangaAllPagesBudget.runtimeLimits(
            providerId = request.providerId,
            versionCode = request.artifactVersionCode,
            capabilityId = request.capabilityId,
            capabilityVersion = request.capabilityVersion,
            limits = request.limits,
        )
}
