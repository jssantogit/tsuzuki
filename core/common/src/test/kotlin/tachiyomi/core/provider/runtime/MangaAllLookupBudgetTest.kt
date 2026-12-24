package tachiyomi.core.provider.runtime

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class MangaAllLookupBudgetTest {
    private val request = ProviderRuntimeInvocationRequest(
        protocolVersion = ProviderRuntimeProtocol.VERSION,
        invocationId = "lookup",
        providerId = "app.tsuzuki.mangaall",
        artifactVersionCode = 17,
        capabilityId = "reading.lookup",
        capabilityVersion = 1,
        configurationFingerprint = "fixture",
        fileName = "main.js",
        limits = ProviderRuntimeLimitsDto(),
    )

    @Test
    fun `lookup reserves router completion time without increasing wall deadline`() {
        for (version in 17L..20L) {
            val versioned = request.copy(artifactVersionCode = version)
            val limits = MangaAllLookupBudget.runtimeLimits(
                versioned.providerId,
                versioned.artifactVersionCode,
                versioned.capabilityId,
                versioned.limits,
            )
            limits.wallClockTimeoutMs shouldBe 5_000L
            limits.jsExecutionTimeoutMs shouldBe 4_600L
            MangaAllLookupBudget.hostTimeout(versioned.copy(limits = limits)) shouldBe 3_800L
            MangaAllLookupBudget.hostTimeout(versioned) shouldBe 5_000L
        }
    }

    @Test
    fun `code18 initial page reserves one extra second but continuations and code17 stay bounded`() {
        for (version in 17L..20L) {
            for (initial in listOf(false, true)) {
                val versioned = request.copy(artifactVersionCode = version)
                val limits = MangaAllLookupBudget.runtimeLimits(
                    versioned.providerId,
                    version,
                    versioned.capabilityId,
                    versioned.limits,
                    initialPage = initial,
                )
                val code19Initial = version in 19L..20L && initial
                val expanded = version in 18L..20L && initial
                limits.wallClockTimeoutMs shouldBe when {
                    code19Initial -> 7_500L
                    expanded -> 6_000L
                    else -> 5_000L
                }
                limits.jsExecutionTimeoutMs shouldBe when {
                    code19Initial -> 7_000L
                    expanded -> 5_600L
                    else -> 4_600L
                }
                MangaAllLookupBudget.hostTimeout(versioned.copy(limits = limits)) shouldBe when {
                    code19Initial -> 6_500L
                    expanded -> 4_800L
                    else -> 3_800L
                }
            }
        }
        val custom = request.limits.copy(wallClockTimeoutMs = 9_000L)
        MangaAllLookupBudget.runtimeLimits(
            request.providerId,
            18L,
            request.capabilityId,
            custom,
            initialPage = true,
        ) shouldBe custom
    }

    @Test
    fun `legacy versions other capabilities and custom limits remain unchanged`() {
        for (other in listOf(
            request.copy(artifactVersionCode = 16),
            request.copy(artifactVersionCode = 20),
            request.copy(providerId = "org.example.reader"),
            request.copy(capabilityId = "reading.chapters"),
            request.copy(limits = request.limits.copy(wallClockTimeoutMs = 9_000L)),
        )) {
            MangaAllLookupBudget.runtimeLimits(
                other.providerId,
                other.artifactVersionCode,
                other.capabilityId,
                other.limits,
            ) shouldBe other.limits
            MangaAllLookupBudget.hostTimeout(other) shouldBe other.limits.wallClockTimeoutMs
        }
    }
}
