package tachiyomi.domain.tsuzuki.identity.v2

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import tachiyomi.domain.tsuzuki.provider.reading.ProviderBindingRef
import tachiyomi.domain.tsuzuki.provider.reading.ProviderCallResult
import tachiyomi.domain.tsuzuki.provider.reading.ProviderCursor
import tachiyomi.domain.tsuzuki.provider.reading.ProviderError
import tachiyomi.domain.tsuzuki.provider.reading.ProviderErrorCode
import tachiyomi.domain.tsuzuki.provider.reading.ProviderLookupFailureCode
import tachiyomi.domain.tsuzuki.provider.reading.ProviderReadingChaptersRequest
import tachiyomi.domain.tsuzuki.provider.reading.ProviderReadingGateway

@Serializable
enum class SourceInventoryStop {
    TERMINAL,
    PAGE_LIMIT,
    TIMEOUT,
    SOURCE_FAILURE,
    INVALID_PAGE,
}

@Serializable
data class UnboundSourceRelease(
    val id: String,
    val label: String,
    val volume: Int?,
    val title: String?,
    val reportedLanguage: String?,
    val rawNumber: Double? = null,
    val scanlationGroup: String? = null,
    val releaseDateMillis: Long? = null,
    val externalDeliveryOnly: Boolean = false,
) {
    init {
        require(rawNumber == null || rawNumber.isFinite())
        require(releaseDateMillis == null || releaseDateMillis >= 0L)
        require(scanlationGroup == null || (scanlationGroup.length <= 512 && scanlationGroup.none(Char::isISOControl)))
    }
}

@Serializable
data class SourceInventoryFailure(
    val code: String,
    val retryable: Boolean,
    val sourceFailure: String?,
    val httpStatus: Int?,
    val malformedStage: String?,
) {
    val accessRefused: Boolean
        get() = httpStatus in setOf(401, 403, 429) ||
            sourceFailure == ProviderLookupFailureCode.CHALLENGE_BLOCKED.name ||
            code in setOf(ProviderErrorCode.AUTH_REQUIRED.name, ProviderErrorCode.PERMISSION_DENIED.name)
}

@Serializable
data class UnboundSourceInventory(
    val provider: String,
    val facet: String?,
    val hid: String,
    val observedAt: Long,
    val acceptedPages: Int,
    val stop: SourceInventoryStop,
    val releases: List<UnboundSourceRelease>,
    val failure: SourceInventoryFailure? = null,
) {
    val terminalObserved: Boolean
        get() = stop == SourceInventoryStop.TERMINAL
}

/**
 * Collect one exact source binding without canonical work/edition assignment.
 * Never call pages(), a binding repository, or a canonical publisher. The
 * caller supplies a candidate binding; this does not establish its identity.
 */
class CaptureUnboundSourceInventory(
    private val gateway: ProviderReadingGateway,
    private val clock: () -> Long,
) {
    /** Sequential bounded capture. An explicit refusal stops the aggregate batch. */
    suspend fun executeBatch(
        bindings: List<ProviderBindingRef>,
        maxPages: Int = 32,
    ): List<UnboundSourceInventory> {
        require(maxPages in 1..32)
        require(bindings.size <= 6 && bindings.distinct().size == bindings.size)
        require(bindings.map { it.providerId to it.facetId }.distinct().size <= 1)
        val inventories = mutableListOf<UnboundSourceInventory>()
        for (binding in bindings) {
            val inventory = execute(binding, maxPages)
            inventories += inventory
            if (inventory.failure?.accessRefused == true) break
        }
        return inventories
    }

    suspend fun execute(binding: ProviderBindingRef, maxPages: Int = 32): UnboundSourceInventory {
        require(maxPages in 1..32)
        val time = clock()
        require(time >= 0)
        val rows = mutableListOf<UnboundSourceRelease>()
        val ids = mutableSetOf<String>()
        val cursors = mutableSetOf<String>()
        var cursor: ProviderCursor? = null
        var pages = 0
        fun finish(stop: SourceInventoryStop, error: ProviderError? = null) = UnboundSourceInventory(
            binding.providerId.value,
            binding.facetId,
            binding.externalWorkId,
            time,
            pages,
            stop,
            rows.toList(),
            error?.let {
                SourceInventoryFailure(
                    it.code.name,
                    it.retryable,
                    it.sourceFailureCode?.name,
                    it.httpStatus,
                    it.malformedStage?.name,
                )
            },
        )
        repeat(maxPages) {
            val response = try {
                withTimeoutOrNull(20_000L) {
                    gateway.chapters(binding.providerId, ProviderReadingChaptersRequest(binding, cursor))
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                return finish(SourceInventoryStop.SOURCE_FAILURE)
            } ?: return finish(SourceInventoryStop.TIMEOUT)
            val page = when (response) {
                is ProviderCallResult.Success -> response.value
                is ProviderCallResult.Failure -> return finish(SourceInventoryStop.SOURCE_FAILURE, response.error)
            }
            val next = page.nextCursor
            val pageIds = page.items.map { it.providerChapterId }
            if (pageIds.distinct().size != pageIds.size || pageIds.any { it in ids } ||
                next?.value in cursors || page.items.size > 10_000 - rows.size ||
                page.items.any { item ->
                    item.providerChapterId.length > 512 || item.rawLabel.length > 512 ||
                        item.rawLabel.any(Char::isISOControl) || item.providerChapterId.any(Char::isISOControl) ||
                        item.title?.let { it.length > 512 || it.any(Char::isISOControl) } == true ||
                        item.scanlationGroup?.let { it.length > 512 || it.any(Char::isISOControl) } == true ||
                        item.volume?.let { it > 1_000_000 } == true
                }
            ) {
                return finish(SourceInventoryStop.INVALID_PAGE)
            }
            ids.addAll(pageIds)
            rows += page.items.map {
                UnboundSourceRelease(
                    it.providerChapterId,
                    it.rawLabel,
                    it.volume,
                    it.title,
                    it.language,
                    it.rawNumber,
                    it.scanlationGroup,
                    it.releaseDateMillis,
                    it.externalDeliveryOnly,
                )
            }
            pages++
            if (next == null) return finish(SourceInventoryStop.TERMINAL)
            cursors += next.value
            cursor = next
        }
        return finish(SourceInventoryStop.PAGE_LIMIT)
    }
}
