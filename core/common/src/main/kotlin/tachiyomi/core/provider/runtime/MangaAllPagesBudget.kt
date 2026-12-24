package tachiyomi.core.provider.runtime

/**
 * MangaALL code19 page-list delivery can require more than one serial request:
 * fresh source/episode evidence, followed by the actual page-list response.
 * Keep a single network budget for the whole invocation; reserve completion
 * time for the script and Host bookkeeping under the ten-second smoke probe.
 * The extra time also lets a cold Reader page request wait for MangaFire keys.
 * This is a timing policy only, not a permission or a retry.
 */
object MangaAllPagesBudget {
    private const val HOST_MILLIS = 7_500L
    private val defaultLimits = ProviderRuntimeLimitsDto()
    private val pageLimits = defaultLimits.copy(
        wallClockTimeoutMs = 8_500L,
        jsExecutionTimeoutMs = 8_000L,
    )

    fun runtimeLimits(
        providerId: String,
        versionCode: Long,
        capabilityId: String,
        capabilityVersion: Int,
        limits: ProviderRuntimeLimitsDto,
    ): ProviderRuntimeLimitsDto =
        if (applies(providerId, versionCode, capabilityId, capabilityVersion) && limits == defaultLimits) {
            pageLimits
        } else {
            limits
        }

    /** Null leaves the caller's previous timeout policy untouched. */
    fun hostTimeout(request: ProviderRuntimeInvocationRequest): Long? =
        if (applies(request.providerId, request.artifactVersionCode, request.capabilityId, request.capabilityVersion) &&
            request.limits == pageLimits
        ) {
            HOST_MILLIS
        } else {
            null
        }

    private fun applies(
        providerId: String,
        versionCode: Long,
        capabilityId: String,
        capabilityVersion: Int,
    ): Boolean =
        providerId == "app.tsuzuki.mangaall" &&
            versionCode in 19L..20L &&
            capabilityId == "reading.pages" &&
            capabilityVersion == 1
}
