package tachiyomi.domain.tsuzuki.provider.reading

import kotlinx.coroutines.CancellationException
import tachiyomi.domain.tsuzuki.chapter.evidence.ChapterEvidence
import tachiyomi.domain.tsuzuki.chapter.evidence.ReconcileChapterEvidence

class RefreshProviderReadingChapters internal constructor(
    private val gateway: ProviderReadingGateway,
    private val evidenceAdapter: ProviderChapterEvidenceAdapter,
    private val publishSnapshot: (
        suspend (
            canonicalTitleId: String,
            producerId: String,
            snapshotObservedAt: Long,
            evidence: List<ChapterEvidence>,
        ) -> Unit
    )?,
    private val clock: () -> Long = System::currentTimeMillis,
    private val onPageObserved: suspend (pageCount: Int, observationCount: Int) -> Unit = { _, _ -> },
    private val onPageCollected: suspend (List<ProviderChapterObservation>, Long) -> Unit = { _, _ -> },
    private val onPageStarted: suspend (Int) -> Unit = {},
    private val onPageFinished: suspend (Int, Int?, ProviderErrorCode?, Long) -> Unit = { _, _, _, _ -> },
    /** Called only after the fully validated page has been delivered to its provisional collector. */
    private val onPageAccepted: suspend (ProviderCursor?) -> Unit = {},
    private val onPageInterrupted: (Int, CancellationException, Long) -> Unit = { _, _, _ -> },
) {

    constructor(
        gateway: ProviderReadingGateway,
        evidenceAdapter: ProviderChapterEvidenceAdapter,
        reconcileChapterEvidence: ReconcileChapterEvidence,
    ) : this(
        gateway = gateway,
        evidenceAdapter = evidenceAdapter,
        publishSnapshot = reconcileChapterEvidence::executeProviderSnapshot,
    )

    suspend fun execute(
        binding: ProviderReadingBinding,
        startingCursor: ProviderCursor? = null,
        allowPartialPageLimit: Boolean = false,
        nativeSnapshotVersionCode: Long? = null,
        completedPagesBeforeResume: Int = 0,
        priorNativeChapterKeys: Set<String> = emptySet(),
    ): ProviderCallResult<Int> {
        require(startingCursor == null || publishSnapshot == null) {
            "An authoritative snapshot cannot resume without its preceding pages"
        }
        if (binding.availability != ProviderBindingAvailability.AVAILABLE) {
            return failure(ProviderErrorCode.UNAVAILABLE)
        }

        // Snapshot age starts before the first page so delayed refreshes cannot overwrite or
        // detach evidence from a newer complete inventory that finished first.
        val snapshotObservedAt = clock()
        require(snapshotObservedAt >= 0L) { "Provider snapshot timestamp must not be negative" }

        // A provisional HID never publishes a full inventory. Avoid retaining a
        // second growing list of chapter objects in addition to validated pages
        // held by the caller for timeout-safe, additive reconciliation.
        val observations = if (publishSnapshot != null) ArrayList<ProviderChapterObservation>() else null
        var observationCount = 0
        val seenChapterIds = hashSetOf<String>()
        val seenCursors = hashSetOf<String>()
        startingCursor?.let { seenCursors += it.value }
        var cursor: ProviderCursor? = startingCursor

        require(completedPagesBeforeResume in 0 until MAX_PROVISIONAL_CURSOR_PAGES)
        require(startingCursor != null || completedPagesBeforeResume == 0)
        // Only the exact reviewed native snapshot grant can exceed the ordinary
        // per-refresh page limit. Its immutable, bounded Host inventory still
        // has the same 16,000-row limit and the caller's collection deadline.
        val nativeScan = nativeSnapshotVersionCode != null &&
            MangaAllNativeChapterCoverage.supports(nativeSnapshotVersionCode, binding.ref) &&
            gateway.supportsNativeChapterCoverage(binding.ref, nativeSnapshotVersionCode)
        if (priorNativeChapterKeys.isNotEmpty() && !nativeScan) return failure(ProviderErrorCode.UNAVAILABLE)
        require(priorNativeChapterKeys.isEmpty() || startingCursor != null)
        require(priorNativeChapterKeys.size <= MAX_OBSERVATIONS)
        if (nativeScan && !NativeMangaDotInventoryPrefix.acceptsStartingCursor(
                binding.ref,
                startingCursor,
                priorNativeChapterKeys.size,
            )
        ) {
            return failure(ProviderErrorCode.MALFORMED_RESULT)
        }
        seenChapterIds.addAll(priorNativeChapterKeys)
        val maxPages = if (nativeScan) MAX_PROVISIONAL_CURSOR_PAGES else MAX_PAGES
        val remainingPages = (MAX_PROVISIONAL_CURSOR_PAGES - completedPagesBeforeResume).coerceAtMost(maxPages)

        repeat(remainingPages) {
            val pageIndex = it + 1
            onPageStarted(pageIndex)
            val startedNanos = System.nanoTime()
            val result = try {
                gateway.chapters(
                    providerId = binding.ref.providerId,
                    request = ProviderReadingChaptersRequest(
                        binding = binding.ref,
                        cursor = cursor,
                    ),
                )
            } catch (error: CancellationException) {
                runCatching {
                    onPageInterrupted(pageIndex, error, (System.nanoTime() - startedNanos) / 1_000_000L)
                }
                throw error
            } catch (error: Exception) {
                // Close the started page attempt even for an unexpected
                // transport exception; the collector retains the failure.
                onPageFinished(
                    pageIndex,
                    null,
                    ProviderErrorCode.SOURCE_READ_ERROR,
                    (System.nanoTime() - startedNanos) / 1_000_000L,
                )
                throw error
            }
            val elapsedMillis = (System.nanoTime() - startedNanos) / 1_000_000L
            val page = when (result) {
                is ProviderCallResult.Success -> result.value
                is ProviderCallResult.Failure -> {
                    onPageFinished(pageIndex, null, result.error.code, elapsedMillis)
                    return result
                }
            }

            // Transport success is not a validated page. Report the actual
            // structural error, and do not deliver or checkpoint invalid rows.
            // MangaDex UUIDs are case-insensitive identities, not separate releases.
            val mangaDex = MangaAllReadingIdentity.sourceId(binding.ref) == "mangadex"
            val pageIds = page.items.map { row ->
                if (mangaDex) row.providerChapterId.lowercase() else row.providerChapterId
            }
            val next = page.nextCursor
            val pageError = when {
                nativeScan && (
                    !MangaAllNativeChapterCoverage.acceptsInventoryPage(binding.ref, page) ||
                        !NativeMangaDotInventoryPrefix.acceptsContinuation(binding.ref, cursor, next, page.items.size)
                    ) -> ProviderErrorCode.MALFORMED_RESULT
                pageIds.toSet().size != pageIds.size || pageIds.any(seenChapterIds::contains) ->
                    ProviderErrorCode.MALFORMED_RESULT
                next != null && next.value in seenCursors -> ProviderErrorCode.MALFORMED_RESULT
                page.items.size > MAX_OBSERVATIONS - priorNativeChapterKeys.size - observationCount ->
                    ProviderErrorCode.RESOURCE_LIMIT
                else -> null
            }
            if (pageError != null) {
                onPageFinished(pageIndex, null, pageError, elapsedMillis)
                return failure(pageError)
            }
            seenChapterIds.addAll(pageIds)
            if (next != null) seenCursors += next.value
            observationCount += page.items.size
            observations?.addAll(page.items)
            onPageFinished(pageIndex, page.items.size, null, elapsedMillis)
            // These are sanitized page-level diagnostics only, not partial chapter inventory.
            // Never publish a canonical snapshot until the final page is verified, so a
            // stalled or failed later page cannot detach previously recorded chapters.
            // The incomplete result must not pretend that the inventory is complete.
            onPageObserved(it + 1, observationCount)
            // Observed chapters may be used additively if a later page stalls. This is
            // not a complete snapshot and must never detach older Provider support.
            onPageCollected(page.items, snapshotObservedAt)
            onPageAccepted(next)
            if (next == null) {
                // A source-only portfolio scan must verify every page, cursor and
                // chapter identity but must not build a redundant canonical
                // snapshot. Only a preferred binding can publish one.
                val publisher = publishSnapshot
                if (publisher != null) {
                    val evidence = evidenceAdapter.toEvidence(
                        canonicalTitleId = binding.canonicalTitleId,
                        binding = binding.ref,
                        observations = checkNotNull(observations),
                        observedAt = snapshotObservedAt,
                    )
                    publisher(
                        binding.canonicalTitleId,
                        binding.ref.evidenceProducerId(),
                        snapshotObservedAt,
                        evidence,
                    )
                }
                return ProviderCallResult.Success(observationCount)
            }
            cursor = next
        }

        // This is never an authoritative snapshot. All observed pages have
        // already passed the strict per-page validation and can be committed
        // additively before the next refresh resumes at the next cursor.
        return if (allowPartialPageLimit) {
            ProviderCallResult.Success(observationCount)
        } else {
            failure(ProviderErrorCode.RESOURCE_LIMIT)
        }
    }

    private fun failure(code: ProviderErrorCode) =
        ProviderCallResult.Failure(
            ProviderError(
                code = code,
                retryable = false,
            ),
        )

    private companion object {
        const val MAX_PAGES = 32
        const val MAX_OBSERVATIONS = 16_000
    }
}
