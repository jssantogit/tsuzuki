package tachiyomi.data.tsuzuki.provider

import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import tachiyomi.data.Database
import tachiyomi.domain.tsuzuki.provider.reading.MangaAllNativeChapterCoverage
import tachiyomi.domain.tsuzuki.provider.reading.NativeMangaDotInventoryPrefix
import tachiyomi.domain.tsuzuki.provider.reading.ProviderBindingRef
import tachiyomi.domain.tsuzuki.provider.reading.ProviderCursor
import tachiyomi.domain.tsuzuki.provider.reading.ProviderProvisionalCursorCheckpoint
import tachiyomi.domain.tsuzuki.provider.reading.ProviderProvisionalCursorProgress
import tachiyomi.domain.tsuzuki.provider.reading.ProviderProvisionalCursorRepository
import tachiyomi.domain.tsuzuki.provider.reading.ProviderTechnicalInventoryReceipt
import tachiyomi.domain.tsuzuki.provider.reading.evidenceProducerId
import tachiyomi.domain.tsuzuki.provider.reading.requireProviderCollectionIdentityCurrent

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class ProviderProvisionalCursorRepositoryImpl(
    private val database: Database,
) : ProviderProvisionalCursorRepository {

    override suspend fun get(
        canonicalTitleId: String,
        ref: ProviderBindingRef,
        providerVersionCode: Long,
        configurationFingerprint: String,
    ): ProviderProvisionalCursorCheckpoint? = database.transactionWithResult {
        val storageFingerprint = storageFingerprint(canonicalTitleId, configurationFingerprint)
        database.tsuzuki_provider_provisional_cursorsQueries.getTsuzukiProviderProvisionalCursor(
            canonicalTitleId = canonicalTitleId,
            providerId = ref.providerId.value,
            facetId = ref.facetId.orEmpty(),
            externalWorkId = ref.externalWorkId,
            providerVersionCode = providerVersionCode,
            configurationFingerprint = storageFingerprint,
            mapper = { cursor, pages, prefix ->
                ProviderProvisionalCursorCheckpoint(
                    canonicalTitleId = canonicalTitleId,
                    ref = ref,
                    providerVersionCode = providerVersionCode,
                    configurationFingerprint = configurationFingerprint,
                    nextCursor = ProviderCursor(cursor),
                    completedPages = pages.toInt(),
                    nativePrefix = NativeMangaDotInventoryPrefix.decode(prefix)
                        ?.takeIf {
                            MangaAllNativeChapterCoverage.supports(providerVersionCode, ref) &&
                                it.matches(ref, ProviderCursor(cursor))
                        },
                )
            },
        ).awaitAsOneOrNull()
    }

    override suspend fun getTechnicalInventory(
        canonicalTitleId: String,
        ref: ProviderBindingRef,
        providerVersionCode: Long,
        configurationFingerprint: String,
    ): ProviderTechnicalInventoryReceipt? = database.transactionWithResult {
        val fingerprint = storageFingerprint(canonicalTitleId, configurationFingerprint)
        database.tsuzuki_provider_provisional_cursorsQueries.getTsuzukiProviderTechnicalInventory(
            canonicalTitleId = canonicalTitleId,
            providerId = ref.providerId.value,
            facetId = ref.facetId.orEmpty(),
            externalWorkId = ref.externalWorkId,
            providerVersionCode = providerVersionCode,
            configurationFingerprint = fingerprint,
            mapper = { observedAt, pages, count ->
                ProviderTechnicalInventoryReceipt(observedAt, pages.toInt(), count.toInt())
            },
        ).awaitAsOneOrNull()
    }

    override suspend fun commit(progress: ProviderProvisionalCursorProgress) = database.transaction {
        requireProviderCollectionIdentityCurrent(progress.canonicalTitleId)
        val queries = database.tsuzuki_provider_provisional_cursorsQueries
        val versionCode = progress.providerVersionCode
        val storageFingerprint = storageFingerprint(progress.canonicalTitleId, progress.configurationFingerprint)
        val next = progress.nextCursor
        if (next == null) {
            // A full fresh scan may record an independent technical receipt
            // without altering another refresh's cursor or editorial watermark.
            val prefix = progress.terminalNativePrefix
            val expectedCursor = progress.expectedCursor?.value
            val receiptAuthorized = if (prefix == null) {
                expectedCursor == null
            } else {
                // Check the exact saved proof in the same transaction as receipt
                // publication and cursor completion. A competing refresh may
                // already have advanced or replaced the checkpoint.
                val checkpoint = queries.getTsuzukiProviderProvisionalCursor(
                    canonicalTitleId = progress.canonicalTitleId,
                    providerId = progress.ref.providerId.value,
                    facetId = progress.ref.facetId.orEmpty(),
                    externalWorkId = progress.ref.externalWorkId,
                    providerVersionCode = versionCode,
                    configurationFingerprint = storageFingerprint,
                    mapper = { cursor, pages, encoded -> Triple(cursor, pages, encoded) },
                ).awaitAsOneOrNull()
                checkpoint != null && checkpoint.first == expectedCursor &&
                    checkpoint.second <= progress.completedPages.toLong() &&
                    (progress.technicalInventory == null || checkpoint.second < progress.completedPages.toLong()) &&
                    NativeMangaDotInventoryPrefix.decode(checkpoint.third) == prefix
            }
            progress.technicalInventory?.takeIf { receiptAuthorized }?.let { receipt ->
                queries.upsertTsuzukiProviderTechnicalInventory(
                    canonicalTitleId = progress.canonicalTitleId,
                    providerId = progress.ref.providerId.value,
                    facetId = progress.ref.facetId.orEmpty(),
                    externalWorkId = progress.ref.externalWorkId,
                    providerVersionCode = versionCode,
                    configurationFingerprint = storageFingerprint,
                    producerId = progress.ref.evidenceProducerId(),
                    observedAt = receipt.observedAt,
                    completedPages = receipt.completedPages.toLong(),
                    chapterCount = receipt.chapterCount.toLong(),
                )
            }
            // A newly scanned source has no prior checkpoint to clear.
            // A stale native proof must not delete a competing continuation.
            if (expectedCursor != null && (prefix == null || receiptAuthorized)) {
                queries.finishTsuzukiProviderProvisionalCursor(
                    canonicalTitleId = progress.canonicalTitleId,
                    providerId = progress.ref.providerId.value,
                    facetId = progress.ref.facetId.orEmpty(),
                    externalWorkId = progress.ref.externalWorkId,
                    providerVersionCode = versionCode,
                    configurationFingerprint = storageFingerprint,
                    expectedCursor = expectedCursor,
                )
            }
        } else {
            queries.advanceTsuzukiProviderProvisionalCursor(
                canonicalTitleId = progress.canonicalTitleId,
                providerId = progress.ref.providerId.value,
                facetId = progress.ref.facetId.orEmpty(),
                externalWorkId = progress.ref.externalWorkId,
                providerVersionCode = versionCode,
                configurationFingerprint = storageFingerprint,
                expectedCursor = progress.expectedCursor?.value,
                nextCursor = next.value,
                completedPages = progress.completedPages.toLong(),
                updatedAt = progress.recordedAt,
                nativePrefix = progress.nativePrefix?.encode(),
            )
        }
        requireProviderCollectionIdentityCurrent(progress.canonicalTitleId)
    }

    // Keep the registration fingerprint in the domain contract. Only the
    // SQLite operational key includes the independent bibliographic generation.
    private suspend fun storageFingerprint(canonicalTitleId: String, configurationFingerprint: String): String =
        "cursor-catalog-v1:${configurationFingerprint.length}:$configurationFingerprint:" +
            catalogIdentityFingerprint(database.providerBibliographicAnchors(canonicalTitleId))
}
