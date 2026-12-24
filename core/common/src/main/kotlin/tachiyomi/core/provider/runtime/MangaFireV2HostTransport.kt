package tachiyomi.core.provider.runtime

/**
 * Internal composition of request signing, byte-preserving HTTP and authenticated
 * decoding. It neither supplies session material nor grants a script capability.
 * Ordinary access refusals are returned intact (without their body). A retired
 * signing key is reported to the Host broker so it can refresh material once.
 */
internal class MangaFireV2HostTransport(
    private val owner: ProviderResourceOwner,
    private val resources: ProviderResourceStore,
    private val decoder: ProviderAuthenticatedPayloadDecoder,
    private val session: MangaFireV2RequestSession,
    private val requestBinary: suspend (ProviderHttpRequest) -> ProviderBinaryApiResponse,
) {
    suspend fun request(request: ProviderHttpRequest): ProviderHttpResponse {
        val response = requestBinary(session.authenticate(request))
        if (response.statusCode != 200) {
            return ProviderHttpResponse(response.statusCode, "")
        }

        val handle = checkNotNull(response.body)
        try {
            val decoded = if (response.encrypted) {
                session.decode(decoder, handle)
            } else {
                resources.read(owner, handle, ProviderResourceKind.BINARY)
                    .decodeToString(throwOnInvalidSequence = true)
            }
            return ProviderHttpResponse(response.statusCode, decoded)
        } finally {
            resources.release(owner, handle)
        }
    }
}
