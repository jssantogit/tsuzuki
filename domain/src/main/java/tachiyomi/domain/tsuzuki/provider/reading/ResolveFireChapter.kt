package tachiyomi.domain.tsuzuki.provider.reading

import tachiyomi.domain.tsuzuki.chapter.evidence.ChapterEvidence

/** Only a unique, corroborated release may supersede an absent native ID for this request. */
internal suspend fun resolveFireChapter(
    saved: ChapterEvidence,
    binding: ProviderBindingRef,
    onComplete: (List<ProviderChapterObservation>) -> Unit = {},
    fetch: suspend (ProviderReadingChaptersRequest) -> ProviderCallResult<ProviderPage<ProviderChapterObservation>>,
): String? {
    val original = saved.externalChapterKey ?: return null
    val metadata = saved.providerMetadata ?: return null
    if (MangaAllReadingIdentity.sourceId(binding) != "mangafire" ||
        binding.evidenceProducerId() != saved.producerId || metadata.language != binding.facetId ||
        !original.startsWith("mangafire:") || saved.rawNumber == null
    ) {
        return null
    }
    val rows = linkedMapOf<String, ProviderChapterObservation>()
    val matching = mutableSetOf<String>()
    val cursors = mutableSetOf<String>()
    var cursor: ProviderCursor? = null
    repeat(8) {
        val response = fetch(ProviderReadingChaptersRequest(binding, cursor))
        if (response !is ProviderCallResult.Success) return null
        for (row in response.value.items) {
            if (row.language != binding.facetId || !row.providerChapterId.startsWith("mangafire:")) return null
            if (rows.put(row.providerChapterId, row) != null) return null
            if (row.providerChapterId == original) return original
            if (row.rawNumber != saved.rawNumber || row.volume != saved.volume ||
                row.rawLabel.trim() != saved.rawLabel.trim() || row.title?.trim() != saved.title?.trim() ||
                row.scanlationGroup?.trim() != metadata.scanlationGroup?.trim()
            ) {
                continue
            }
            val sameDate = metadata.releaseDateMillis != null && metadata.releaseDateMillis == row.releaseDateMillis
            if (metadata.releaseDateMillis != null && row.releaseDateMillis != null && !sameDate) continue
            val titled = !saved.title.isNullOrBlank() && saved.title.trim() != saved.rawNumber.toString()
            if (sameDate || (titled && !metadata.scanlationGroup.isNullOrBlank())) {
                matching += row.providerChapterId
            }
        }
        val next = response.value.nextCursor
        if (next == null) {
            if (rows.isNotEmpty()) onComplete(rows.values.toList())
            return matching.singleOrNull()
        }
        if (!cursors.add(next.value)) return null
        cursor = next
    }
    return null
}
