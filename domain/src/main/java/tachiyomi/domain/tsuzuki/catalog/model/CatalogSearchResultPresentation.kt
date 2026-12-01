package tachiyomi.domain.tsuzuki.catalog.model

import java.text.Normalizer
import java.util.Locale

private fun searchTitleKey(value: String): String =
    Normalizer.normalize(value, Normalizer.Form.NFKC)
        .lowercase(Locale.ROOT)
        .replace(Regex("[^\\p{L}\\p{N}]+"), " ")
        .trim()

private fun CatalogItem.searchNames(): List<String> = listOf(title) + titles.values

/** Display relevance only: never infer a canonical identity or discard a provider result. */
fun prioritizeCatalogSearchResults(query: String?, items: List<CatalogItem>): List<CatalogItem> {
    val key = searchTitleKey(query.orEmpty())
    if (key.isEmpty()) return items
    return items.sortedBy { item ->
        val names = item.searchNames().map(::searchTitleKey)
        when {
            key in names -> 0
            names.any { it.startsWith("$key ") } -> 1
            else -> 2
        }
    }
}

private val NUMBERED_SUFFIX = Regex("\\s*\\(\\s*([0-9]{1,3})\\s*\\)\\s*$")

/**
 * Bangumi exposes individual books beside works. Group repeated numbered candidates only
 * when a non-numbered exact work result is also visible; no inferred identity is persisted.
 * Explicit numbered queries, other providers and isolated ambiguous candidates remain visible.
 */
fun secondaryNumberedSearchResults(query: String, items: List<CatalogItem>): List<CatalogItem> {
    val key = searchTitleKey(query)
    if (key.isBlank() || key.any(Char::isDigit)) return emptyList()
    val hasExactWork = items.any { item ->
        item.format == CatalogItemFormat.MANGA &&
            item.searchNames().any { name -> searchTitleKey(name) == key } &&
            item.searchNames().none { NUMBERED_SUFFIX.containsMatchIn(it) }
    }
    if (!hasExactWork) return emptyList()

    val families = items.asSequence()
        .filter { it.provider == "bangumi" && it.format == CatalogItemFormat.MANGA }
        .mapNotNull { item ->
            val matches = item.searchNames().mapNotNull { name ->
                val normalized = Normalizer.normalize(name, Normalizer.Form.NFKC)
                val suffix = NUMBERED_SUFFIX.find(normalized) ?: return@mapNotNull null
                val stem = searchTitleKey(normalized.substring(0, suffix.range.first))
                if (stem != key && !stem.startsWith("$key ")) return@mapNotNull null
                stem to suffix.groupValues[1].toInt()
            }
            matches.firstOrNull()?.let { Triple(item, it.first, it.second) }
        }
        .groupBy { it.second }

    return families.values.flatMap { family ->
        if (family.map { it.third }.distinct().size < 2) {
            emptyList()
        } else {
            family.map { it.first }
        }
    }
}
