package tachiyomi.domain.tsuzuki.provider.reading

import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticMangaAllNetworkSource

/** Diagnostic classification only; recognizing a source does not authorize it. */
data class ReaderCandidateFacet(
    val source: DiagnosticMangaAllNetworkSource,
    val language: String?,
) {
    companion object {
        fun from(ref: ProviderBindingRef): ReaderCandidateFacet {
            val prefix = ref.externalWorkId.substringBefore(':', missingDelimiterValue = "").uppercase()
            val source = DiagnosticMangaAllNetworkSource.entries.firstOrNull { it.name == prefix }
                ?: DiagnosticMangaAllNetworkSource.UNKNOWN
            return ReaderCandidateFacet(
                source,
                ref.facetId?.lowercase()?.takeIf { it in setOf("en", "pt", "pt-br", "es") },
            )
        }
    }
}

data class ReaderCandidateCounts(
    var knownWorks: Int = 0,
    var eligibleWorks: Int = 0,
    var observedRows: Int = 0,
    var matchingUnmapped: Int = 0,
    var matchingOtherChapter: Int = 0,
    var mappedRows: Int = 0,
    var preDedup: Int = 0,
    var finalOptions: Int = 0,
    val rejections: MutableMap<ProviderReadingOptionRejection, Int> = mutableMapOf(),
)

/** Opt-in, count-only accumulator scoped to one actual resolver invocation. */
class ReaderCandidateFunnel {
    val facets = linkedMapOf<ReaderCandidateFacet, ReaderCandidateCounts>()
    var unattributedMapped: Int = 0

    /** Matrix is a reporting scope, not evidence that a source or facet was queried or enabled. */
    fun reportingFacets(): Map<ReaderCandidateFacet, ReaderCandidateCounts> = buildMap {
        for (source in REPORT_SOURCES) {
            for (language in REPORT_LANGUAGES) {
                val facet = ReaderCandidateFacet(source, language)
                put(facet, facets[facet] ?: ReaderCandidateCounts())
            }
        }
        putAll(facets)
    }

    private fun counts(ref: ProviderBindingRef): ReaderCandidateCounts =
        facets.getOrPut(ReaderCandidateFacet.from(ref)) { ReaderCandidateCounts() }

    fun work(ref: ProviderBindingRef, eligible: Boolean) {
        val row = counts(ref)
        row.knownWorks++
        if (eligible) row.eligibleWorks++
    }

    fun observe(
        ref: ProviderBindingRef,
        mapped: Boolean,
        matchingUnmapped: Boolean,
        matchingOtherChapter: Boolean = false,
    ) {
        val row = counts(ref)
        row.observedRows++
        if (mapped) row.mappedRows++
        if (matchingUnmapped) row.matchingUnmapped++
        if (matchingOtherChapter) row.matchingOtherChapter++
    }

    fun observeMapping(
        ref: ProviderBindingRef,
        mappedChapterId: String?,
        requestedChapterId: String,
        matchesIdentity: Boolean,
    ) {
        val mapped = mappedChapterId == requestedChapterId
        observe(
            ref,
            mapped = mapped,
            matchingUnmapped = matchesIdentity && mappedChapterId == null,
            matchingOtherChapter = matchesIdentity && mappedChapterId != null && !mapped,
        )
    }

    fun reject(ref: ProviderBindingRef, rejection: ProviderReadingOptionRejection) {
        val row = counts(ref)
        row.rejections[rejection] = (row.rejections[rejection] ?: 0) + 1
    }

    fun accepted(ref: ProviderBindingRef) {
        if (ref.providerId.value == "app.tsuzuki.mangaall") counts(ref).preDedup++
    }

    fun final(ref: ProviderBindingRef) {
        if (ref.providerId.value == "app.tsuzuki.mangaall") counts(ref).finalOptions++
    }

    private companion object {
        val REPORT_SOURCES = listOf(
            DiagnosticMangaAllNetworkSource.MANGADEX,
            DiagnosticMangaAllNetworkSource.MANGADOT,
            DiagnosticMangaAllNetworkSource.MANGAFIRE,
            DiagnosticMangaAllNetworkSource.COMICK,
            DiagnosticMangaAllNetworkSource.MANGABALL,
            DiagnosticMangaAllNetworkSource.ATSUMARU,
            DiagnosticMangaAllNetworkSource.KAGANE,
            DiagnosticMangaAllNetworkSource.ONISAGA,
            DiagnosticMangaAllNetworkSource.WEBCOMICS,
            DiagnosticMangaAllNetworkSource.COMIKEY,
            DiagnosticMangaAllNetworkSource.WEBTOON,
        )
        val REPORT_LANGUAGES = listOf("en", "pt-br", "pt", "es")
    }
}

data class ReaderCandidateEvaluation(
    val options: List<ProviderChapterReadingOption>,
    val funnel: ReaderCandidateFunnel,
    val blockedOptions: List<ProviderChapterReadingOption> = emptyList(),
) {
    val selectorOptions: List<ProviderChapterReadingOption>
        get() = options + blockedOptions
}
