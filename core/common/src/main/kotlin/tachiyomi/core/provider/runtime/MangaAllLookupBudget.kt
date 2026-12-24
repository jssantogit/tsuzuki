package tachiyomi.core.provider.runtime

/**
 * Reserve time for the router to settle source promises and serialize independent
 * candidates. Code18's initial seven-source fan-out gets a bounded extra second
 * after Smoke6 exhausted the old network budget during serial detail requests.
 * Continuations retain the old five-second wall bound; the collector's separate
 * eight-second lookup and twelve-second discovery limits stay unchanged.
 */
object MangaAllLookupBudget {
    private const val NETWORK_MILLIS = 3_800L
    private const val CODE18_INITIAL_NETWORK_MILLIS = 4_800L
    private val defaultLimits = ProviderRuntimeLimitsDto()
    private val lookupLimits = defaultLimits.copy(jsExecutionTimeoutMs = 4_600L)
    private val code18InitialLimits = defaultLimits.copy(
        wallClockTimeoutMs = 6_000L,
        jsExecutionTimeoutMs = 5_600L,
    )

    fun runtimeLimits(
        providerId: String,
        versionCode: Long,
        capabilityId: String,
        limits: ProviderRuntimeLimitsDto,
        initialPage: Boolean = false,
    ): ProviderRuntimeLimitsDto = when {
        !applies(providerId, versionCode, capabilityId) || limits != defaultLimits -> limits
        versionCode in 18L..19L && initialPage -> code18InitialLimits
        else -> lookupLimits
    }

    fun hostTimeout(request: ProviderRuntimeInvocationRequest): Long {
        if (!applies(request.providerId, request.artifactVersionCode, request.capabilityId) ||
            request.capabilityVersion != 1
        ) {
            return request.limits.wallClockTimeoutMs
        }
        return when {
            request.artifactVersionCode in 18L..19L && request.limits == code18InitialLimits ->
                CODE18_INITIAL_NETWORK_MILLIS
            request.limits == lookupLimits -> NETWORK_MILLIS
            else -> request.limits.wallClockTimeoutMs
        }
    }

    private fun applies(providerId: String, versionCode: Long, capabilityId: String): Boolean =
        providerId == "app.tsuzuki.mangaall" && versionCode in 17L..19L && capabilityId == "reading.lookup"
}
