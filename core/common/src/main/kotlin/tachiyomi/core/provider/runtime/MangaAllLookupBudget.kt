package tachiyomi.core.provider.runtime

/**
 * Keep code17/18 lookup's ordinary five-second wall deadline. Reserve time for the
 * JS router to settle rejected source promises, emit valid independent candidates
 * and serialize the result instead of losing the entire parallel lookup.
 */
object MangaAllLookupBudget {
    private const val NETWORK_MILLIS = 3_800L
    private val defaultLimits = ProviderRuntimeLimitsDto()
    private val lookupLimits = defaultLimits.copy(jsExecutionTimeoutMs = 4_600L)

    fun runtimeLimits(
        providerId: String,
        versionCode: Long,
        capabilityId: String,
        limits: ProviderRuntimeLimitsDto,
    ): ProviderRuntimeLimitsDto =
        if (applies(providerId, versionCode, capabilityId) && limits == defaultLimits) lookupLimits else limits

    fun hostTimeout(request: ProviderRuntimeInvocationRequest): Long =
        if (
            applies(request.providerId, request.artifactVersionCode, request.capabilityId) &&
            request.capabilityVersion == 1 && request.limits == lookupLimits
        ) {
            NETWORK_MILLIS
        } else {
            request.limits.wallClockTimeoutMs
        }

    private fun applies(providerId: String, versionCode: Long, capabilityId: String): Boolean =
        providerId == "app.tsuzuki.mangaall" && versionCode in 17L..18L && capabilityId == "reading.lookup"
}
