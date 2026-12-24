package tachiyomi.core.provider.runtime

/**
 * Host-owned, invocation-scoped material supplied by a supported access path.
 * Production obtains prefix, signing key and response key at runtime from the
 * MangaFire site, following the Keiyoushi MangaFire v2 client. The HTTP broker
 * never logs this material and never exposes it to a Provider script.
 */
class MangaFireV2SessionMaterial(
    private val prefix: String,
    signingKey: ByteArray,
    responseKey: ByteArray,
) {
    private val signingKey = signingKey.copyOf()
    private val responseKey = responseKey.copyOf()

    init {
        require(signingKey.size in 16..64)
        require(responseKey.size in setOf(16, 24, 32))
    }

    internal fun open(): MangaFireV2RequestSession =
        MangaFireV2RequestSession(prefix, signingKey, responseKey) { System.currentTimeMillis() / 1000 }
}

fun interface MangaFireV2MaterialSource {
    suspend fun current(): MangaFireV2SessionMaterial?

    /**
     * Drop cached material after the site reports that the signing key was
     * retired, then obtain a fresh snapshot. Default keeps a one-shot source.
     */
    suspend fun refreshAfterRetirement(): MangaFireV2SessionMaterial? = current()

    /**
     * Start material acquisition without waiting for a provider request.
     * The load must outlive any single invocation deadline.
     */
    fun prefetch() {}

    /** True while a shared load is still running and no snapshot is cached. */
    fun preparing(): Boolean = false

    /**
     * Browser-equivalent headers for the signed MangaFire hop, including any
     * clearance cookie obtained while reading the site. Never log the values.
     */
    fun accessHeaders(): Map<String, String> = emptyMap()
}
