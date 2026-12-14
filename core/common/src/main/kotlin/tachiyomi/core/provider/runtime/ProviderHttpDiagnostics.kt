package tachiyomi.core.provider.runtime

enum class ProviderHttpDiagnosticPhase {
    STARTED,
    SUCCEEDED,
    FAILED,
}

enum class ProviderHttpFailureFamily {
    DNS,
    CONNECT,
    TLS,
    READ_TIMEOUT,
    HOST_DEADLINE,
    CANCELLED,
    NETWORK_POLICY,
    REDIRECT_POLICY,
    REDIRECT_INVALID,
    REDIRECT_LIMIT,
    HTTP_STATUS,
    RESPONSE_LIMIT,
    UNKNOWN,
}

enum class ProviderRedirectPolicyReason {
    ORIGIN_HOST_CHANGED,
    ORIGIN_SCHEME_CHANGED,
    ORIGIN_PORT_CHANGED,
    ORIGIN_NOT_ALLOWED,
    CREDENTIALS,
    LOCAL_NETWORK,
    INVALID_URL,
    SCHEME,
    UNKNOWN,
}

enum class ProviderMangaAllHttpOperation {
    SEARCH,
    DETAIL,
    INVENTORY,
    READER_ACCESS,
}

// Historical API retained for existing MangaBall diagnostic callers.
typealias ProviderMangaBallHttpOperation = ProviderMangaAllHttpOperation

enum class ProviderWebtoonSearchShape {
    EMPTY,
    UTF8_BYTES_OVER_192K,
    EXPECTED_MARKERS,
    HTML_WITHOUT_MARKERS,
    OTHER_WITHOUT_MARKERS,
}

data class ProviderHttpDiagnostic(
    val phase: ProviderHttpDiagnosticPhase,
    val host: String,
    val elapsedMs: Long,
    val timeoutMs: Long,
    val statusCode: Int? = null,
    val failureFamily: ProviderHttpFailureFamily? = null,
    /** Per-network-hop correlation ID, generated exclusively by the Host. No URL or source metadata. */
    val operationId: String? = null,
    /** Previous allowed redirect hop, if any. */
    val parentOperationId: String? = null,
    val redirectPolicyReason: ProviderRedirectPolicyReason? = null,
    val mangaBallOperation: ProviderMangaBallHttpOperation? = null,
    /** Declared response size only; -1/unknown values are omitted by the Host. */
    val responseContentLengthBytes: Long? = null,
    /** Decoded upstream text characters observed before projection, including limit crossings. */
    val responseCharsObserved: Long? = null,
    val mangaAllOperation: ProviderMangaAllHttpOperation? = null,
    val webtoonSearchShape: ProviderWebtoonSearchShape? = null,
)
