package tachiyomi.core.provider.runtime

/**
 * Reserve time for the router to settle source promises and serialize independent
 * candidates. Code18's initial seven-source fan-out gets a bounded extra second
 * after Smoke6 exhausted the old network budget during serial detail requests.
 * Continuations retain the old five-second wall bound. Code19's first lookup
 * may wait for MangaFire key prefetch, still inside the collector's eight-second
 * lookup limit. The twelve-second discovery limit stays unchanged.
 */
object MangaAllLookupBudget {
    private const val NETWORK_MILLIS = 3_800L
    private const val CODE18_INITIAL_NETWORK_MILLIS = 4_800L
    private const val CODE19_INITIAL_NETWORK_MILLIS = 6_500L
    private val defaultLimits = ProviderRuntimeLimitsDto()
    private val lookupLimits = defaultLimits.copy(jsExecutionTimeoutMs = 4_600L)
    private val code18InitialLimits = defaultLimits.copy(
        wallClockTimeoutMs = 6_000L,
        jsExecutionTimeoutMs = 5_600L,
    )
    private val code19InitialLimits = defaultLimits.copy(
        wallClockTimeoutMs = 7_500L,
        jsExecutionTimeoutMs = 7_000L,
    )

    fun runtimeLimits(
        providerId: String,
        versionCode: Long,
        capabilityId: String,
        limits: ProviderRuntimeLimitsDto,
        initialPage: Boolean = false,
    ): ProviderRuntimeLimitsDto = when {
        !applies(providerId, versionCode, capabilityId) || limits != defaultLimits -> limits
        versionCode in 19L..20L && initialPage -> code19InitialLimits
        versionCode in 18L..20L && initialPage -> code18InitialLimits
        else -> lookupLimits
    }

    fun hostTimeout(request: ProviderRuntimeInvocationRequest): Long {
        if (!applies(request.providerId, request.artifactVersionCode, request.capabilityId) ||
            request.capabilityVersion != 1
        ) {
            return request.limits.wallClockTimeoutMs
        }
        return when {
            request.artifactVersionCode in 19L..20L && request.limits == code19InitialLimits ->
                CODE19_INITIAL_NETWORK_MILLIS
            request.artifactVersionCode in 18L..20L && request.limits == code18InitialLimits ->
                CODE18_INITIAL_NETWORK_MILLIS
            request.limits == lookupLimits -> NETWORK_MILLIS
            else -> request.limits.wallClockTimeoutMs
        }
    }

    private fun applies(providerId: String, versionCode: Long, capabilityId: String): Boolean =
        providerId == "app.tsuzuki.mangaall" && versionCode in 17L..20L && capabilityId == "reading.lookup"
}
