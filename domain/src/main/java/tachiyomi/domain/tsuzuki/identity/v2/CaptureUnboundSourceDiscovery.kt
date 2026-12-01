package tachiyomi.domain.tsuzuki.identity.v2

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import tachiyomi.domain.tsuzuki.provider.ProviderId
import tachiyomi.domain.tsuzuki.provider.reading.ProviderCallResult
import tachiyomi.domain.tsuzuki.provider.reading.ProviderCursor
import tachiyomi.domain.tsuzuki.provider.reading.ProviderErrorCode
import tachiyomi.domain.tsuzuki.provider.reading.ProviderLookupFailureCode
import tachiyomi.domain.tsuzuki.provider.reading.ProviderReadingGateway
import tachiyomi.domain.tsuzuki.provider.reading.ProviderReadingLookupRequest
import tachiyomi.domain.tsuzuki.provider.reading.ProviderWorkCandidate

@Serializable
data class UnboundSourceCandidate(
    val hid: String,
    val title: String,
    val aliases: List<String>,
    val authors: List<String>,
    val reportedLanguage: String?,
    val detailOutcome: String?,
    val coverageOutcome: String?,
    val chapterCount: Int?,
    val catalogReferences: List<String>,
)

@Serializable
data class UnboundSourceQueryReceipt(
    val query: String,
    val acceptedPages: Int,
    val stop: SourceInventoryStop,
    val failureCode: String? = null,
    val httpStatus: Int? = null,
    val sourceFailureCode: String? = null,
) {
    val accessRefused: Boolean
        get() = httpStatus in setOf(401, 403, 429) ||
            sourceFailureCode == ProviderLookupFailureCode.CHALLENGE_BLOCKED.name ||
            failureCode in setOf(
                ProviderErrorCode.AUTH_REQUIRED.name,
                ProviderErrorCode.PERMISSION_DENIED.name,
                "SKIPPED_AFTER_REFUSAL",
            )
}

@Serializable
data class UnboundSourceDiscovery(
    val provider: String,
    val language: String,
    val queries: List<String>,
    val observedAt: Long,
    val acceptedPages: Int,
    val stop: SourceInventoryStop,
    val candidates: List<UnboundSourceCandidate>,
    val queryReceipts: List<UnboundSourceQueryReceipt> = emptyList(),
) {
    val accessRefused: Boolean
        get() = queryReceipts.any { it.accessRefused }
}

/**
 * Read-only lookup through the existing gateway. Keep all candidate HIDs,
 * including competing editions. Preserve separate rows for differing
 * observations; do not merge creator claims or select by chapter count.
 */
class CaptureUnboundSourceDiscovery(
    private val gateway: ProviderReadingGateway,
    private val clock: () -> Long,
) {
    suspend fun execute(
        provider: ProviderId,
        language: String,
        queries: List<String>,
        maxPages: Int = 8,
    ): UnboundSourceDiscovery {
        require(language.matches(Regex("[a-z]{2,3}(-[a-z0-9]{2,8})*")))
        require(queries.size in 1..6 && queries.distinct().size == queries.size)
        require(queries.all { it.isNotBlank() && it.length <= 256 && it.none(Char::isISOControl) })
        require(maxPages in 1..8)
        val observedAt = clock()
        require(observedAt >= 0)
        val rows = linkedSetOf<UnboundSourceCandidate>()
        val receipts = mutableListOf<UnboundSourceQueryReceipt>()
        // Each alias receives its own cursor and a bounded share of the budget.
        // Never send a list to a legacy adapter which only searches titles[0].
        val perQuery = minOf(maxPages, 24 / queries.size)
        var refused = false
        for (query in queries) {
            if (refused) {
                receipts += UnboundSourceQueryReceipt(
                    query,
                    0,
                    SourceInventoryStop.SOURCE_FAILURE,
                    "SKIPPED_AFTER_REFUSAL",
                )
                continue
            }
            val cursors = mutableSetOf<String>()
            var cursor: ProviderCursor? = null
            var pages = 0
            var stop = SourceInventoryStop.PAGE_LIMIT
            var failureCode: String? = null
            var httpStatus: Int? = null
            var sourceFailureCode: String? = null
            for (attempt in 0 until perQuery) {
                val response = try {
                    withTimeoutOrNull(40_000L) {
                        gateway.lookup(
                            provider,
                            ProviderReadingLookupRequest(listOf(query), cursor, requestedLanguage = language),
                        )
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    stop = SourceInventoryStop.SOURCE_FAILURE
                    break
                }
                if (response == null) {
                    stop = SourceInventoryStop.TIMEOUT
                    break
                }
                val page = when (response) {
                    is ProviderCallResult.Success -> response.value
                    is ProviderCallResult.Failure -> {
                        stop = SourceInventoryStop.SOURCE_FAILURE
                        failureCode = response.error.code.name
                        httpStatus = response.error.httpStatus
                        sourceFailureCode = response.error.sourceFailureCode?.name
                        refused = httpStatus in setOf(401, 403, 429) ||
                            response.error.sourceFailureCode == ProviderLookupFailureCode.CHALLENGE_BLOCKED ||
                            response.error.code in
                            setOf(ProviderErrorCode.AUTH_REQUIRED, ProviderErrorCode.PERMISSION_DENIED)
                        break
                    }
                }
                val next = page.nextCursor
                if (next?.value in cursors || page.items.size > 256 || page.items.any { !valid(it) }) {
                    stop = SourceInventoryStop.INVALID_PAGE
                    break
                }
                val observed = page.items.map {
                    UnboundSourceCandidate(
                        it.externalWorkId,
                        it.title,
                        it.aliases.toList(),
                        it.authors.toList(),
                        it.language,
                        it.detailOutcome?.name,
                        it.coverageOutcome?.name,
                        it.chapterCount,
                        it.mangaUpdatesReferenceIds.toList(),
                    )
                }
                val newRows = observed.toSet() - rows
                if (newRows.size > 256 - rows.size) {
                    stop = SourceInventoryStop.INVALID_PAGE
                    break
                }
                rows += newRows
                pages++
                if (next == null) {
                    stop = SourceInventoryStop.TERMINAL
                    break
                }
                cursors += next.value
                cursor = next
            }
            receipts += UnboundSourceQueryReceipt(query, pages, stop, failureCode, httpStatus, sourceFailureCode)
        }
        // Never turn an incomplete alias into a complete lookup; preserve
        // contradictory source observations, deduplicating only identical rows.
        val stop = listOf(
            SourceInventoryStop.INVALID_PAGE,
            SourceInventoryStop.SOURCE_FAILURE,
            SourceInventoryStop.TIMEOUT,
            SourceInventoryStop.PAGE_LIMIT,
        ).firstOrNull { candidate -> receipts.any { it.stop == candidate } } ?: SourceInventoryStop.TERMINAL
        return UnboundSourceDiscovery(
            provider.value,
            language,
            queries.toList(),
            observedAt,
            receipts.sumOf { it.acceptedPages },
            stop,
            rows.toList(),
            receipts,
        )
    }

    private fun valid(candidate: ProviderWorkCandidate): Boolean =
        validText(candidate.externalWorkId, 512) &&
            validText(candidate.title, 512) &&
            candidate.aliases.all { validText(it, 512) } &&
            candidate.authors.all { validText(it, 128) } &&
            (candidate.language == null || validText(candidate.language, 32))

    private fun validText(value: String, max: Int): Boolean =
        value.isNotBlank() && value.length <= max && value.none(Char::isISOControl)
}
