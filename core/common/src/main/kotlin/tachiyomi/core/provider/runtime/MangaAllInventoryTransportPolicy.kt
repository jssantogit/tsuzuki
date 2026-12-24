package tachiyomi.core.provider.runtime

/** Only reviewed MangaALL generations and reading inventory capabilities get extended transport. */
object MangaAllInventoryTransportPolicy {

    fun applies(request: ProviderRuntimeInvocationRequest): Boolean =
        request.providerId == "app.tsuzuki.mangaall" &&
            request.artifactVersionCode in 17L..20L &&
            request.capabilityVersion == 1 &&
            request.capabilityId in setOf("reading.lookup", "reading.chapters", "reading.pages")
}
