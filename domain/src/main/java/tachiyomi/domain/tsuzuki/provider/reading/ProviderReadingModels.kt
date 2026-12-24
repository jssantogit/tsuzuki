package tachiyomi.domain.tsuzuki.provider.reading

import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticProviderMalformedResultStage
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticProviderPageFailureStage
import tachiyomi.domain.tsuzuki.provider.ProviderId
import java.net.URI
import java.security.MessageDigest

typealias ProviderCursor = tachiyomi.domain.tsuzuki.provider.ProviderCursor
typealias ProviderPage<T> = tachiyomi.domain.tsuzuki.provider.ProviderPage<T>
typealias ProviderManagedResourceRef = tachiyomi.domain.tsuzuki.provider.ProviderManagedResourceRef
typealias ProviderManagedFileFormat = tachiyomi.domain.tsuzuki.provider.ProviderManagedFileFormat
typealias ProviderManagedResourceResolver = tachiyomi.domain.tsuzuki.provider.ProviderManagedResourceResolver

data class ProviderBindingRef(
    val providerId: ProviderId,
    val facetId: String?,
    val externalWorkId: String,
) {
    init {
        require(externalWorkId.isNotBlank()) { "Provider external work ID must not be blank" }
        require(externalWorkId.length <= MAX_EXTERNAL_ID_CHARS) {
            "Provider external work ID is too long"
        }
        require(facetId == null || (facetId.isNotBlank() && facetId.length <= MAX_FACET_ID_CHARS)) {
            "Provider facet ID is invalid"
        }
    }

    private companion object {
        const val MAX_EXTERNAL_ID_CHARS = 1024
        const val MAX_FACET_ID_CHARS = 128
    }
}

/**
 * Stable operational producer identity for chapter evidence emitted by one exact Provider binding.
 *
 * Provider chapter IDs are not guaranteed to be globally unique across facets/works, so evidence
 * persistence must not scope them only by [ProviderId]. The opaque digest keeps canonical evidence
 * independent from Provider internals while allowing callers with the binding to recover the same
 * producer identity deterministically.
 */
fun ProviderBindingRef.evidenceProducerId(): String {
    val identity = buildString {
        append(providerId.value)
        append('\u0000')
        append(facetId.orEmpty())
        append('\u0000')
        append(externalWorkId)
    }
    val digest = MessageDigest.getInstance("SHA-256").digest(identity.encodeToByteArray())
    val hex = CharArray(digest.size * 2)
    val digits = "0123456789abcdef"
    digest.forEachIndexed { index, byte ->
        val unsigned = byte.toInt() and 0xFF
        hex[index * 2] = digits[unsigned ushr 4]
        hex[index * 2 + 1] = digits[unsigned and 0x0F]
    }
    return "provider-binding:${String(hex)}"
}

/**
 * Optional, source-reported lookup enrichment provenance. Describes how the Provider
 * obtained candidate metadata, never whether the Host accepted the editorial edition.
 * No URLs, free-text errors, cookies or tokens may cross this contract.
 */
enum class ProviderWorkDetailOutcome {
    NOT_NEEDED,
    SKIPPED_IRRELEVANT,
    BUDGET_EXHAUSTED,
    VERIFIED_WITH_ALIASES,
    VERIFIED_NO_ALIASES,
    IDENTITY_MISMATCH,
    INVALID_RESPONSE,
    CHALLENGE_BLOCKED,
    DETAIL_FAILED,
}

/** Bounded source-page preview for the requested facet; never proves canonical or edition identity. */
enum class ProviderCoverageOutcome {
    OBSERVED,
    EMPTY,
    UNKNOWN,
    INVALID_RESPONSE,
    CHALLENGE_BLOCKED,
    FAILED,
}

data class ProviderWorkCandidate(
    val externalWorkId: String,
    val title: String,
    val aliases: List<String> = emptyList(),
    val url: String? = null,
    val language: String? = null,
    /** Source-reported count only. Null means not attested; never infer a total from lookup hits. */
    val chapterCount: Int? = null,
    /** Source-verified creator names for optional editorial corroboration, never a ranking. */
    val authors: List<String> = emptyList(),
    val coverageOutcome: ProviderCoverageOutcome? = null,
    /** Number of valid source rows observed, including rows with no parseable chapter number. */
    val coverageObservedCount: Int? = null,
    /** Numeric range among numbered rows only; both are null when every observed row is unnumbered. */
    val coverageMinMilli: Int? = null,
    val coverageMaxMilli: Int? = null,
    val coverageHasMore: Boolean? = null,
    val detailOutcome: ProviderWorkDetailOutcome? = null,
    /** HTTP status is disclosed only when a detail request itself failed with an explicit status. */
    val detailHttpStatus: Int? = null,
) {
    init {
        require(coverageObservedCount == null || coverageObservedCount in 0..200) {
            "Provider coverage observation count is invalid"
        }
        require(coverageMinMilli == null || coverageMinMilli in 0..1_000_000_000)
        require(coverageMaxMilli == null || coverageMaxMilli in 0..1_000_000_000)
        require(coverageMinMilli == null || coverageMaxMilli == null || coverageMinMilli <= coverageMaxMilli)
        require(
            coverageOutcome != null || listOf(
                coverageObservedCount,
                coverageMinMilli,
                coverageMaxMilli,
                coverageHasMore,
            ).all { it == null },
        ) { "Provider coverage needs a source outcome" }
        if (coverageOutcome == ProviderCoverageOutcome.OBSERVED) {
            require(coverageObservedCount != null && coverageObservedCount > 0)
            require((coverageMinMilli == null) == (coverageMaxMilli == null))
        }
        if (coverageOutcome == ProviderCoverageOutcome.EMPTY) {
            require(coverageObservedCount == 0 && coverageHasMore == false)
        }
        require(externalWorkId.isNotBlank()) { "Provider work candidate ID must not be blank" }
        require(chapterCount == null || chapterCount in 0..1_000_000) {
            "Provider work candidate chapter count is invalid"
        }
        require(detailHttpStatus == null || detailHttpStatus in 100..599) {
            "Provider lookup detail HTTP status is invalid"
        }
        require(
            detailHttpStatus == null || detailOutcome == ProviderWorkDetailOutcome.DETAIL_FAILED ||
                detailOutcome == ProviderWorkDetailOutcome.CHALLENGE_BLOCKED,
        ) { "HTTP status must represent a failed Provider detail request" }
        require(title.isNotBlank()) { "Provider work candidate title must not be blank" }
        require(aliases.size <= MAX_ALIASES) { "Provider work candidate has too many aliases" }
        require(aliases.all { it.isNotBlank() && it.length <= MAX_TEXT_CHARS }) {
            "Provider work candidate alias is invalid"
        }
        require(language == null || (language.isNotBlank() && language.length <= 32)) {
            "Provider work candidate language is invalid"
        }
        require(authors.size <= 8 && authors.all { it.isNotBlank() && it.length <= 128 }) {
            "Provider work candidate authors are invalid"
        }
    }

    private companion object {
        const val MAX_ALIASES = 32
        const val MAX_TEXT_CHARS = 1024
    }
}

data class ProviderChapterObservation(
    val providerChapterId: String,
    val rawLabel: String,
    val rawNumber: Double? = null,
    val volume: Int? = null,
    val title: String? = null,
    val language: String? = null,
    val scanlationGroup: String? = null,
    val releaseDateMillis: Long? = null,
) {
    init {
        require(providerChapterId.isNotBlank()) { "Provider chapter ID must not be blank" }
        require(providerChapterId.length <= MAX_ID_CHARS) { "Provider chapter ID is too long" }
        require(rawLabel.isNotBlank()) { "Provider chapter label must not be blank" }
        require(rawLabel.length <= MAX_LABEL_CHARS) { "Provider chapter label is too long" }
        require(rawNumber == null || rawNumber.isFinite()) { "Provider raw chapter number must be finite" }
        require(volume == null || volume >= 0) { "Provider chapter volume must not be negative" }
        require(title == null || title.length <= MAX_LABEL_CHARS) { "Provider chapter title is too long" }
        require(language == null || (language.isNotBlank() && language.length <= 32)) {
            "Provider chapter language is invalid"
        }
        require(scanlationGroup == null || scanlationGroup.length <= MAX_LABEL_CHARS) {
            "Provider scanlation group is too long"
        }
        require(releaseDateMillis == null || releaseDateMillis >= 0L) {
            "Provider chapter release date must not be negative"
        }
    }

    private companion object {
        const val MAX_ID_CHARS = 1024
        const val MAX_LABEL_CHARS = 4096
    }
}

data class ProviderPageRequest(
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val allowedOrigins: Set<String>,
    val allowLocalNetwork: Boolean = false,
) {
    init {
        val uri = runCatching { URI(url) }.getOrNull()
        require(
            uri != null &&
                (uri.scheme == "http" || uri.scheme == "https") &&
                !uri.host.isNullOrBlank() &&
                uri.userInfo == null,
        ) {
            "Provider page URL must be an absolute HTTP(S) URL without credentials"
        }
        require(headers.size <= MAX_HEADERS) { "Provider page request has too many headers" }
        require(allowedOrigins.isNotEmpty()) { "Provider page request requires network authority" }
        require(allowedOrigins.size <= MAX_ORIGINS) { "Provider page request has too many allowed origins" }
        require(allowedOrigins.all { it.isNotBlank() && it.length <= MAX_ORIGIN_CHARS }) {
            "Provider page request origin authority is invalid"
        }
        require(
            headers.all { (name, value) ->
                HEADER_NAME.matches(name) &&
                    name.lowercase() !in FORBIDDEN_REQUEST_HEADERS &&
                    value.length <= MAX_HEADER_VALUE_CHARS &&
                    !value.contains('\r') &&
                    !value.contains('\n')
            },
        ) {
            "Provider page request header is invalid"
        }
    }

    private companion object {
        const val MAX_HEADERS = 32
        const val MAX_HEADER_VALUE_CHARS = 8192
        const val MAX_ORIGINS = 64
        const val MAX_ORIGIN_CHARS = 2048
        val HEADER_NAME = Regex("[A-Za-z0-9!#$%&'*+.^_`|~-]+")
        val FORBIDDEN_REQUEST_HEADERS = setOf(
            "connection",
            "content-length",
            "host",
            "keep-alive",
            "proxy-authenticate",
            "proxy-authorization",
            "proxy-connection",
            "te",
            "trailer",
            "transfer-encoding",
            "upgrade",
        )
    }
}

sealed interface ProviderReadingDelivery {
    data class PageList(
        val pages: List<ProviderPageRequest>,
    ) : ProviderReadingDelivery {
        init {
            require(pages.isNotEmpty()) { "Provider page delivery must contain at least one page" }
            require(pages.size <= MAX_PAGES) { "Provider page delivery contains too many pages" }
        }

        private companion object {
            const val MAX_PAGES = 5000
        }
    }

    data class ManagedFile(
        val resource: ProviderManagedResourceRef,
        val format: ProviderManagedFileFormat,
    ) : ProviderReadingDelivery
}

data class ProviderReadingLookupRequest(
    val titles: List<String>,
    val cursor: ProviderCursor? = null,
    /** Optional read-only source coverage preview, only for providers that explicitly support it. */
    val coverageEvidenceVersion: Int? = null,
    /** Language of the exact source facet to probe; never inferred from the work. */
    val requestedLanguage: String? = null,
    /** Consented alternative names for opt-in lookup diagnostics, not identity claims. */
    val diagnosticTitleVariants: List<String> = emptyList(),
) {
    init {
        require(diagnosticTitleVariants.size <= MAX_TITLES)
        require(diagnosticTitleVariants.all { it.isNotBlank() && it.length <= MAX_TITLE_CHARS })
        require(requestedLanguage == null || (requestedLanguage.isNotBlank() && requestedLanguage.length <= 32))
        require(coverageEvidenceVersion == null || coverageEvidenceVersion == 1)
        require(titles.isNotEmpty()) { "Provider lookup requires at least one title" }
        require(titles.size <= MAX_TITLES) { "Provider lookup has too many titles" }
        require(titles.all { it.isNotBlank() && it.length <= MAX_TITLE_CHARS }) {
            "Provider lookup title is invalid"
        }
    }

    private companion object {
        const val MAX_TITLES = 16
        const val MAX_TITLE_CHARS = 1024
    }
}

data class ProviderReadingChaptersRequest(
    val binding: ProviderBindingRef,
    val cursor: ProviderCursor? = null,
)

data class ProviderReadingPagesRequest(
    val binding: ProviderBindingRef,
    val providerChapterId: String,
    val chapterNumber: Double? = null,
) {
    init {
        require(providerChapterId.isNotBlank()) { "Provider chapter ID must not be blank" }
        require(providerChapterId.length <= 1024) { "Provider chapter ID is too long" }
    }
}

/** A known local access constraint, not evidence that a remote source is down. */
enum class ProviderReadingSourceAccessBlockReason {
    ACCESS_PREREQUISITE_MISSING,
}

fun ProviderReadingSourceAccessBlockReason.toProviderError(): ProviderError = ProviderError(
    code = ProviderErrorCode.AUTH_REQUIRED,
    retryable = false,
    accessBlockReason = this,
)

enum class ProviderErrorCode {
    UNAVAILABLE,
    HOST_ERROR,
    PACKAGE_INVALID,
    MALFORMED_REQUEST,
    SOURCE_TOO_LARGE,
    SOURCE_READ_ERROR,
    INVOCATION_CONFLICT,
    PERMISSION_DENIED,
    HOST_API_UNSUPPORTED,
    SCRIPT_ERROR,
    TIMEOUT,
    RUNTIME_DIED,
    NETWORK_POLICY,
    CHAPTER_IDENTITY_UNVERIFIED,
    NETWORK_ERROR,
    BROWSER_ERROR,
    RESOURCE_LIMIT,
    MALFORMED_RESULT,
    AUTH_REQUIRED,
    ACQUISITION_FAILED,
}

/** Closed lookup failure categories; do not propagate source text, URLs or response bodies. */
enum class ProviderLookupFailureCode {
    CHALLENGE_BLOCKED,
    HTTP_ERROR,
    INVALID_RESPONSE,
    UNCLASSIFIED_ERROR,
}

data class ProviderError(
    val code: ProviderErrorCode,
    val retryable: Boolean,
    val sourceFailureCode: ProviderLookupFailureCode? = null,
    val httpStatus: Int? = null,
    /** Safe, bounded volume-shaped page count for a typed Reader identity rejection. */
    val observedPageCount: Int? = null,
    /** Closed technical failure stage; never captures source body or raw exception. */
    val malformedStage: DiagnosticProviderMalformedResultStage? = null,
    /** Opt-in, closed Reader failure stage; absent for legacy v1 providers. */
    val pageFailureStage: DiagnosticProviderPageFailureStage? = null,
    /** A Host-owned integration prerequisite, not a request for ordinary user login. */
    val accessBlockReason: ProviderReadingSourceAccessBlockReason? = null,
) {
    init {
        require(malformedStage == null || code == ProviderErrorCode.MALFORMED_RESULT)
        require(pageFailureStage == null || code == ProviderErrorCode.SOURCE_READ_ERROR)
        require(accessBlockReason == null || (code == ProviderErrorCode.AUTH_REQUIRED && !retryable))
        require(httpStatus == null || httpStatus in 100..599)
        require(httpStatus == null || sourceFailureCode != null)
        require(observedPageCount == null || observedPageCount in 0..5000)
    }
}

sealed interface ProviderCallResult<out T> {
    data class Success<T>(val value: T) : ProviderCallResult<T>

    data class Failure(val error: ProviderError) : ProviderCallResult<Nothing>
}

/**
 * Optional Host-owned source preflight. A null result means no known local blocker;
 * it is never evidence of current upstream availability or an access grant.
 */
interface ProviderReadingAccessPreflight {
    fun sourceAccessBlockReason(
        binding: ProviderBindingRef,
        artifactVersionCode: Long,
    ): ProviderReadingSourceAccessBlockReason?
}

fun ProviderReadingGateway.knownSourceAccessBlock(
    binding: ProviderBindingRef,
    artifactVersionCode: Long,
): ProviderReadingSourceAccessBlockReason? =
    (this as? ProviderReadingAccessPreflight)?.sourceAccessBlockReason(binding, artifactVersionCode)

interface ProviderReadingGateway {
    /** Native source previews require an explicit, revocable installed Host grant. */
    suspend fun supportsNativeChapterCoverage(binding: ProviderBindingRef, artifactVersionCode: Long): Boolean = false

    /** Source/facet grant for deciding whether a supplementary lookup is warranted. */
    suspend fun supportsNativeMangaDotCoverage(
        providerId: ProviderId,
        facetId: String?,
        artifactVersionCode: Long,
    ): Boolean = false

    suspend fun lookup(
        providerId: ProviderId,
        request: ProviderReadingLookupRequest,
    ): ProviderCallResult<ProviderPage<ProviderWorkCandidate>>

    suspend fun chapters(
        providerId: ProviderId,
        request: ProviderReadingChaptersRequest,
    ): ProviderCallResult<ProviderPage<ProviderChapterObservation>>

    suspend fun pages(
        providerId: ProviderId,
        request: ProviderReadingPagesRequest,
    ): ProviderCallResult<ProviderReadingDelivery>
}
