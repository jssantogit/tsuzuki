package tachiyomi.core.provider.runtime

/**
 * Host-owned, invocation-scoped material supplied by a supported access path.
 * The source defaults to absent; no secret lookup, remote script execution or
 * automatic credential discovery is performed by the HTTP broker.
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
}
