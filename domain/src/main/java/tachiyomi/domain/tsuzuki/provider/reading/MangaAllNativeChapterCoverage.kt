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
        if (page.items.isEmpty() || page.items.size > MAX_PAGE_ROWS) return null

        val seen = mutableSetOf<String>()
        val numbers = mutableListOf<Int>()
        for (row in page.items) {
            if (!CHAPTER_KEY.matches(row.providerChapterId) ||
                !seen.add(row.providerChapterId) ||
                !row.language.equals(binding.facetId, ignoreCase = true)
            ) {
                return null
            }
            val value = row.rawNumber ?: continue
            if (value !in 0.0..1_000_000.0) return null
            val scaled = value * 1000
            val milli = scaled.roundToInt()
            if (abs(scaled - milli) > 0.000001) return null
            numbers += milli
        }
        // Numberless rows remain source observations, never fabricated chapters.
        return candidate.copy(
            coverageOutcome = ProviderCoverageOutcome.OBSERVED,
            coverageObservedCount = page.items.size.coerceAtMost(MAX_PREVIEW_ROWS),
            coverageMinMilli = numbers.minOrNull(),
            coverageMaxMilli = numbers.maxOrNull(),
            coverageHasMore = page.nextCursor != null || page.items.size > MAX_PREVIEW_ROWS,
        )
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
