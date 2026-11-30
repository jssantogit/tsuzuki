package tachiyomi.domain.tsuzuki.identity.v2

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import tachiyomi.domain.tsuzuki.provider.ProviderId
import tachiyomi.domain.tsuzuki.provider.reading.ProviderCallResult
import tachiyomi.domain.tsuzuki.provider.reading.ProviderCursor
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
data class UnboundSourceDiscovery(
    val provider: String,
    val language: String,
    val queries: List<String>,
    val observedAt: Long,
    val acceptedPages: Int,
    val stop: SourceInventoryStop,
    val candidates: List<UnboundSourceCandidate>,
)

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
        val rows = mutableListOf<UnboundSourceCandidate>()
        val cursors = mutableSetOf<String>()
        var cursor: ProviderCursor? = null
        var pages = 0
        fun finish(stop: SourceInventoryStop) = UnboundSourceDiscovery(
            provider.value,
            language,
            queries.toList(),
            observedAt,
            pages,
            stop,
            rows.toList(),
        )
        repeat(maxPages) {
            val response = try {
                withTimeoutOrNull(40_000L) {
                    gateway.lookup(
                        provider,
                        ProviderReadingLookupRequest(queries, cursor, requestedLanguage = language),
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                return finish(SourceInventoryStop.SOURCE_FAILURE)
            } ?: return finish(SourceInventoryStop.TIMEOUT)
            val page = when (response) {
                is ProviderCallResult.Success -> response.value
                is ProviderCallResult.Failure -> return finish(SourceInventoryStop.SOURCE_FAILURE)
            }
            val next = page.nextCursor
            if (next?.value in cursors || page.items.size > 256 - rows.size || page.items.any { !valid(it) }) {
                return finish(SourceInventoryStop.INVALID_PAGE)
            }
            rows += page.items.map {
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
            pages++
            if (next == null) return finish(SourceInventoryStop.TERMINAL)
            cursors += next.value
            cursor = next
        }
        return finish(SourceInventoryStop.PAGE_LIMIT)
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
