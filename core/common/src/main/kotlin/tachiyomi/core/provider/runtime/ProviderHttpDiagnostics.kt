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
    ACCESS_PREREQUISITE_MISSING,
    ACCESS_PREREQUISITE_FAILED,
    REQUEST_PREPARATION_FAILED,
    RESPONSE_PROCESSING_FAILED,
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
    NO_RESULT_MARKERS,
    MIXED_RESULT_MARKERS,
    HTML_WITH_CHALLENGE_MARKER,
    HTML_WITH_REDIRECT_MARKER,
    HTML_WITH_LOGIN_FORM_MARKER,
    HTML_WITHOUT_MARKERS,
    OTHER_WITHOUT_MARKERS,
}

enum class ProviderWebtoonDocumentShape {
    EMPTY,
    UTF8_BYTES_OVER_192K,
    INVENTORY_NO_IDENTITY_MARKER,
    INVENTORY_IDENTITY_MISMATCH,
    INVENTORY_REGIONAL_REFERENCE_ONLY,
    INVENTORY_NO_EPISODE_MARKER,
    INVENTORY_MARKERS_PRESENT,
    VIEWER_NO_IDENTITY_MARKER,
    VIEWER_IDENTITY_MISMATCH,
    VIEWER_REGIONAL_REFERENCE_ONLY,
    VIEWER_NO_IMAGE_CONTAINER,
    VIEWER_NO_IMAGE_URL_MARKER,
    VIEWER_MARKERS_PRESENT,
}

enum class ProviderWebcomicsResponseShape {
    EMPTY,
    UTF8_BYTES_OVER_192K,
    INVALID_JSON,
    NON_OBJECT,
    MISSING_INTEGER_CODE,
    LOCKED_1208,
    OTHER_CODE,
    SUCCESS_DATA_MISSING,
    SUCCESS_DATA_NOT_OBJECT,
    SEARCH_LIST_MISSING,
    SEARCH_LIST_TOO_LARGE,
    SEARCH_PAGINATION_INVALID,
    SEARCH_VALID,
    SEARCH_EMPTY_TERMINAL,
    DETAIL_NAME_MISSING,
    DETAIL_NAME_TOO_LONG,
    DETAIL_IDENTITY_UNATTESTED,
    DETAIL_BOOK_ID_MISMATCH,
    DETAIL_VALID,
    INVENTORY_LIST_MISSING,
    INVENTORY_LIST_TOO_LARGE,
    INVENTORY_PAGINATION_INVALID,
    INVENTORY_IMPLICIT_TERMINAL,
    INVENTORY_IMPLICIT_CONTINUATION,
    INVENTORY_BOOK_ID_MISMATCH,
    INVENTORY_VALID,
    INVENTORY_EMPTY_TERMINAL,
    READER_IMAGES_MISSING,
    READER_IMAGES_EMPTY,
    READER_IMAGES_TOO_LARGE,
    READER_VALID,
    SUCCESS_OTHER_SHAPE,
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
    val webcomicsResponseShape: ProviderWebcomicsResponseShape? = null,
    val webtoonDocumentShape: ProviderWebtoonDocumentShape? = null,
)
