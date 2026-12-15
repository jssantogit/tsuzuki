package tachiyomi.domain.tsuzuki.provider.reading

/**
 * Durable continuation of an incomplete, independently corroborated source HID.
 * Never grants editorial or Reader authority and never represents a full inventory.
 * Stored cursors are operational hints; page/chapter identity is rechecked at resume.
 */
data class ProviderProvisionalCursorCheckpoint(
    val canonicalTitleId: String,
    val ref: ProviderBindingRef,
    val providerVersionCode: Long,
    val configurationFingerprint: String,
    val nextCursor: ProviderCursor,
    val completedPages: Int,
    val nativePrefix: NativeMangaDotInventoryPrefix? = null,
) {
    init {
        require(canonicalTitleId.isNotBlank())
        require(providerVersionCode >= 0)
        require(completedPages in 1..MAX_PROVISIONAL_CURSOR_PAGES)
        require(
            nativePrefix == null ||
                (
                    MangaAllNativeChapterCoverage.supports(providerVersionCode, ref) &&
                        nativePrefix.matches(ref, nextCursor)
                    ),
        )
    }
}

/**
 * Complete transport scan of one exact source HID, from page one to a validated
 * terminal page. This is not a preferred edition, a canonical chapter count,
 * or permission to detach evidence. Persistence requires an independent readback.
 */
data class ProviderTechnicalInventoryReceipt(
    val observedAt: Long,
    val completedPages: Int,
    val chapterCount: Int,
) {
    init {
        require(observedAt >= 0L)
        require(completedPages in 1..MAX_PROVISIONAL_CURSOR_PAGES)
        require(chapterCount in 1..16_000)
    }
}

/**
 * Pending cursor advance. The Host must first reconcile all chapter evidence from
 * this round durably; if it crashes before committing the cursor, replay is safe.
 */
data class ProviderProvisionalCursorProgress(
    val canonicalTitleId: String,
    val ref: ProviderBindingRef,
    val providerVersionCode: Long,
    val configurationFingerprint: String,
    val expectedCursor: ProviderCursor?,
    val nextCursor: ProviderCursor?,
    val completedPages: Int,
    val recordedAt: Long,
    val nativePrefix: NativeMangaDotInventoryPrefix? = null,
    val technicalInventory: ProviderTechnicalInventoryReceipt? = null,
    val terminalNativePrefix: NativeMangaDotInventoryPrefix? = null,
) {
    init {
        require(canonicalTitleId.isNotBlank())
        require(providerVersionCode >= 0)
        require(completedPages in 1..MAX_PROVISIONAL_CURSOR_PAGES)
        require(recordedAt >= 0)
        require(expectedCursor != nextCursor || nextCursor == null)
        require(
            terminalNativePrefix == null ||
                (
                    expectedCursor != null && nextCursor == null &&
                        MangaAllNativeChapterCoverage.supports(providerVersionCode, ref) &&
                        terminalNativePrefix.matches(ref, expectedCursor)
                    ),
        )
        require(
            technicalInventory == null ||
                (
                    nextCursor == null &&
                        technicalInventory.completedPages == completedPages &&
                        technicalInventory.observedAt <= recordedAt &&
                        (
                            (expectedCursor == null && terminalNativePrefix == null) ||
                                (
                                    expectedCursor != null && terminalNativePrefix != null &&
                                        MangaAllNativeChapterCoverage.supports(providerVersionCode, ref) &&
                                        terminalNativePrefix.matches(ref, expectedCursor) &&
                                        terminalNativePrefix.observedAt == technicalInventory.observedAt &&
                                        terminalNativePrefix.chapterKeys.size <= technicalInventory.chapterCount
                                    )
                            )
                    ),
        )
        require(
            nativePrefix == null ||
                (
                    MangaAllNativeChapterCoverage.supports(providerVersionCode, ref) &&
                        nextCursor != null && nativePrefix.matches(ref, nextCursor)
                    ),
        )
    }
}

const val MAX_PROVISIONAL_CURSOR_PAGES: Int = 256

interface ProviderProvisionalCursorRepository {
    /** Returns a cursor only for the exact work, facet, installed version and active configuration. */
    suspend fun get(
        canonicalTitleId: String,
        ref: ProviderBindingRef,
        providerVersionCode: Long,
        configurationFingerprint: String,
    ): ProviderProvisionalCursorCheckpoint?

    /**
     * Compare-and-swap on the previous cursor. A concurrent refresh cannot
     * overwrite a newer cursor, and a finished source only removes its own state.
     */
    suspend fun commit(progress: ProviderProvisionalCursorProgress)

    /** Independent last verified technical scan; never a binding or replacement watermark. */
    suspend fun getTechnicalInventory(
        canonicalTitleId: String,
        ref: ProviderBindingRef,
        providerVersionCode: Long,
        configurationFingerprint: String,
    ): ProviderTechnicalInventoryReceipt? = null

    /**
     * Remove an invalid operational hint using the same cursor CAS. This
     * does not advance inventory or detach any durable chapter evidence.
     */
    suspend fun discard(checkpoint: ProviderProvisionalCursorCheckpoint, recordedAt: Long) {
        commit(
            ProviderProvisionalCursorProgress(
                canonicalTitleId = checkpoint.canonicalTitleId,
                ref = checkpoint.ref,
                providerVersionCode = checkpoint.providerVersionCode,
                configurationFingerprint = checkpoint.configurationFingerprint,
                expectedCursor = checkpoint.nextCursor,
                nextCursor = null,
                completedPages = checkpoint.completedPages,
                recordedAt = recordedAt,
                terminalNativePrefix = checkpoint.nativePrefix,
            ),
        )
    }
}
