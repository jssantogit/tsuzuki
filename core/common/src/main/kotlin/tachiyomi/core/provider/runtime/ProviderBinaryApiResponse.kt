package tachiyomi.core.provider.runtime

/**
 * Host-only response, deliberately not part of the script or Binder protocol.
 * The owner-scoped handle retains bytes without UTF-8 conversion.
 */
internal data class ProviderBinaryApiResponse(
    val statusCode: Int,
    val body: ProviderResourceHandle? = null,
    val encrypted: Boolean = false,
    val keyRetired: Boolean = false,
) {
    init {
        require(statusCode in 100..599)
        require((statusCode == 200) == (body != null))
        require(!encrypted || body != null)
        require(!keyRetired || statusCode == 403)
    }
}
