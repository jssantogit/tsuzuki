package tachiyomi.domain.tsuzuki.provider.reading

import tachiyomi.domain.tsuzuki.chapter.interactor.ParseCanonicalChapterLabel
import tachiyomi.domain.tsuzuki.chapter.interactor.hasConflictingIntegerChapterHint
import tachiyomi.domain.tsuzuki.chapter.interactor.isUnsafeProvisionalChapterEvidence
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Reviewed native chapter-preview contract. This validates source-scoped
 * observations only; package authorization and independent creator identity
 * must be checked separately by the caller.
 */
object MangaAllNativeChapterCoverage {

    fun supportsFacet(version: Long, facetId: String?): Boolean =
        when (version) {
            11L -> facetId in setOf("en", "pt-br")
            in 12L..18L -> facetId in MANGAALL_MANGADEX_LANGUAGES
            else -> false
        }

    fun supports(version: Long, binding: ProviderBindingRef): Boolean =
        supportsFacet(version, binding.facetId) &&
            binding.providerId.value == "app.tsuzuki.mangaall" &&
            binding.externalWorkId.startsWith("mangadot:") &&
            WORK_KEY.matches(binding.externalWorkId.removePrefix("mangadot:"))

    internal fun acceptsCandidate(
        version: Long,
        binding: ProviderBindingRef,
        candidate: ProviderWorkCandidate,
    ): Boolean {
        if (!supports(version, binding) ||
            candidate.externalWorkId != binding.externalWorkId ||
            candidate.detailOutcome !in VERIFIED_DETAILS ||
            candidate.authors.isEmpty() ||
            (candidate.language != null && !candidate.language.equals(binding.facetId, ignoreCase = true))
        ) {
            return false
        }
        val workId = binding.externalWorkId.removePrefix("mangadot:")
        val expectedUrl = "https://mangadot.net/manga/$workId"
        return candidate.url == expectedUrl || candidate.url == "$expectedUrl/"
    }

    internal fun project(
        version: Long,
        binding: ProviderBindingRef,
        candidate: ProviderWorkCandidate,
        page: ProviderPage<ProviderChapterObservation>,
    ): ProviderWorkCandidate? {
        if (!acceptsCandidate(version, binding, candidate)) return null
        if (page.items.isEmpty() || !acceptsInventoryPage(binding, page)) return null

        val numbers = page.items.mapNotNull { row -> row.rawNumber?.let { (it * 1000).roundToInt() } }
        // Numberless rows remain source observations, never fabricated chapters.
        return candidate.copy(
            coverageOutcome = ProviderCoverageOutcome.OBSERVED,
            coverageObservedCount = page.items.size.coerceAtMost(MAX_PREVIEW_ROWS),
            coverageMinMilli = numbers.minOrNull(),
            coverageMaxMilli = numbers.maxOrNull(),
            coverageHasMore = page.nextCursor != null || page.items.size > MAX_PREVIEW_ROWS,
        )
    }

    /** Validate an authorized native inventory page before it can advance a cursor.
     * A terminal empty page is valid, but a nonterminal empty page cannot attest progress.
     */
    internal fun acceptsInventoryPage(
        binding: ProviderBindingRef,
        page: ProviderPage<ProviderChapterObservation>,
    ): Boolean {
        if (page.items.size > MAX_PAGE_ROWS || (page.items.isEmpty() && page.nextCursor != null)) return false
        val seen = mutableSetOf<String>()
        return page.items.all { row ->
            if (!CHAPTER_KEY.matches(row.providerChapterId) ||
                !seen.add(row.providerChapterId) ||
                !row.language.equals(binding.facetId, ignoreCase = true)
            ) {
                return@all false
            }
            val value = row.rawNumber ?: return@all true
            if (value !in 0.0..1_000_000.0) return@all false
            val scaled = value * 1000
            abs(scaled - scaled.roundToInt()) <= 0.000001
        }
    }

    /** Order a bounded set of already corroborated HIDs; never adjudicate edition identity. */
    internal fun selectPreviewSources(
        corroborated: List<ProviderWorkSourceAssessment>,
        canonicalTitleId: String,
        epoch: Long,
        limit: Int,
    ): List<ProviderWorkSourceAssessment> {
        require(limit > 0)
        val distinct = corroborated.distinctBy { it.ref }
        if (distinct.size <= limit) return distinct
        val ordered = distinct.sortedBy { it.ref.externalWorkId }
        val offset = Math.floorMod(canonicalTitleId.hashCode().toLong() + epoch, ordered.size.toLong()).toInt()
        return (ordered.drop(offset) + ordered.take(offset)).take(limit)
    }

    /**
     * Capture only closed structural counters, using the same label/number
     * predicates as reconciliation. A reliable parsed identity is not evidence
     * that persistence or volume disambiguation has succeeded.
     */
    internal fun diagnosePage(rows: List<ProviderChapterObservation>): NativeChapterPageStructure {
        val parser = ParseCanonicalChapterLabel()
        var unknown = 0
        var lowConfidence = 0
        var hintConflict = 0
        var unsafe = 0
        var reliable = 0
        var titleBlocksNumberCount = 0
        rows.forEach { row ->
            val parsed = parser.execute(row.rawLabel, row.rawNumber)
            when {
                hasConflictingIntegerChapterHint(parsed, row.rawNumber) -> hintConflict++
                isUnsafeProvisionalChapterEvidence(parsed, row.rawLabel, row.rawNumber, row.volume) -> unsafe++
                !parsed.identity.isSpecific -> {
                    unknown++
                    if (nativeTitleBlocksNumber(row, parser)) titleBlocksNumberCount++
                }
                parsed.confidence < 0.95 -> lowConfidence++
                else -> reliable++
            }
        }
        return NativeChapterPageStructure(
            missingNumber = rows.count { it.rawNumber == null },
            unknownIdentity = unknown,
            lowConfidence = lowConfidence,
            hintConflict = hintConflict,
            unsafeShape = unsafe,
            reliableIdentity = reliable,
            volumePresent = rows.count { it.volume != null },
            nativeTitleBlocksNumber = titleBlocksNumberCount,
        )
    }

    /**
     * Counterfactual diagnostic only. The native Host synthesizes this label
     * from separate chapter_number/chapter_title fields. Identify precisely
     * when the title suffix prevents parsing an otherwise explicit integer.
     * Never strip the title in the real evidence or promote the row.
     */
    private fun nativeTitleBlocksNumber(row: ProviderChapterObservation, parser: ParseCanonicalChapterLabel): Boolean {
        val number = row.rawNumber ?: return false
        val title = row.title?.takeIf(String::isNotBlank) ?: return false
        if (!number.isFinite() || number !in 1.0..1_000_000.0 || number % 1.0 != 0.0) return false
        val numericLabel = "Ch. ${number.toLong()}"
        if (row.rawLabel != "$numericLabel $title") return false
        val numericOnly = parser.execute(numericLabel, number)
        return numericOnly.identity.isSpecific && numericOnly.confidence >= 0.95 &&
            !isUnsafeProvisionalChapterEvidence(numericOnly, row.rawLabel, number, row.volume)
    }

    private const val MAX_PAGE_ROWS = 256
    private const val MAX_PREVIEW_ROWS = 200
    private val WORK_KEY = Regex("[1-9][0-9]{0,15}")
    private val CHAPTER_KEY = Regex("mangadot:(uploads|chapters):[1-9][0-9]{0,15}")
    private val VERIFIED_DETAILS = setOf(
        ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
        ProviderWorkDetailOutcome.VERIFIED_WITH_ALIASES,
    )
}

internal data class NativeChapterPageStructure(
    val missingNumber: Int,
    val unknownIdentity: Int,
    val lowConfidence: Int,
    val hintConflict: Int,
    val unsafeShape: Int,
    val reliableIdentity: Int,
    val volumePresent: Int,
    val nativeTitleBlocksNumber: Int = 0,
)
