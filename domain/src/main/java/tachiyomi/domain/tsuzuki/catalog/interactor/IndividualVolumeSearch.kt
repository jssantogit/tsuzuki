package tachiyomi.domain.tsuzuki.catalog.interactor

import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import java.text.Normalizer

private val individualVolumeSuffix = Regex("""\s*[\(（]\s*(\d{1,3})\s*[\)）]\s*$""")
private val volumeQueryMarker = Regex("""\d|(?:\bvol(?:ume)?\b)|巻""", RegexOption.IGNORE_CASE)

/**
 * Presentation-only search cleanup: suppress Bangumi's numbered book records only
 * when the same result set has an exact work title/alias matching the unnumbered
 * query, and at least two records share the same numbered title stem.
 * Do not merge identities, transfer ratings, delete catalog records, or hide
 * explicitly requested numbered titles. Unknown/isolated editions stay visible.
 */
internal fun filterIndividualVolumeResults(query: String?, items: List<CatalogItem>): List<CatalogItem> {
    val raw = query?.trim().orEmpty()
    if (raw.isBlank() || volumeQueryMarker.containsMatchIn(raw)) return items
    val key = normalizeVolumeSearchTitle(raw)
    if (key.isBlank()) return items
    val workAliases = items.filter { item ->
        !individualVolumeSuffix.containsMatchIn(item.title) &&
            (listOf(item.title) + item.titles.values).any { title ->
                normalizeVolumeSearchTitle(title) == key
            }
    }.flatMap { item -> listOf(item.title) + item.titles.values }
        .map(::normalizeVolumeSearchTitle)
        .filter(String::isNotBlank)
        .toSet()
    if (workAliases.isEmpty()) return items

    val candidates = items.mapNotNull { item ->
        if (item.provider != "bangumi") return@mapNotNull null
        val suffix = individualVolumeSuffix.find(item.title) ?: return@mapNotNull null
        val stem = normalizeVolumeSearchTitle(item.title.substring(0, suffix.range.first))
        // Bangumi sometimes combines romanized title and Japanese title with hyphens.
        val titleParts = item.title.substring(0, suffix.range.first)
            .split('-', '－', '–', '—')
            .map(::normalizeVolumeSearchTitle)
        if (stem !in workAliases && titleParts.none { it in workAliases }) return@mapNotNull null
        Triple(item, stem, suffix.groupValues[1].toInt())
    }
    val suppressed = candidates.groupBy { it.second }.values
        .filter { group -> group.map { it.third }.distinct().size >= 2 }
        .flatten()
        .map { it.first.provider to it.first.providerId }
        .toSet()
    return items.filterNot { (it.provider to it.providerId) in suppressed }
}

private fun normalizeVolumeSearchTitle(value: String): String =
    Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase().trim().replace(Regex("""\s+"""), " ")
