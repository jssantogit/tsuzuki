package tachiyomi.domain.tsuzuki.provider.reading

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
            12L, 13L, 14L, 15L, 16L, 17L -> facetId in MANGAALL_MANGADEX_LANGUAGES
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

    private const val MAX_PAGE_ROWS = 256
    private const val MAX_PREVIEW_ROWS = 200
    private val WORK_KEY = Regex("[1-9][0-9]{0,15}")
    private val CHAPTER_KEY = Regex("mangadot:(uploads|chapters):[1-9][0-9]{0,15}")
    private val VERIFIED_DETAILS = setOf(
        ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
        ProviderWorkDetailOutcome.VERIFIED_WITH_ALIASES,
    )
}
