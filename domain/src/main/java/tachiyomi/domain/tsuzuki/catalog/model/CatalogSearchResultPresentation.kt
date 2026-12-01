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

/**
 * Search presentation only. A corroborated duplicate never contributes inferred external IDs
 * to the representative. Unknown or conflicting evidence leaves the candidates separate.
 */
fun collapseCorroboratedSearchDuplicates(items: List<CatalogItem>): List<CatalogItem> {
    val suppressed = mutableSetOf<Int>()
    val groups = searchDuplicateCandidateGroups(items)
    groups.forEach { indices ->
        val compatible = indices.indices.all { left ->
            (left + 1 until indices.size).all { right ->
                corroboratesSearchDuplicate(items[indices[left]], items[indices[right]])
            }
        }
        if (compatible) suppressed.addAll(indices.drop(1))
    }
    return items.filterIndexed { index, _ -> index !in suppressed }
}

/** Only ambiguous cross-provider title/format/year groups qualify for bounded detail lookup. */
internal fun searchDuplicateCandidateGroups(items: List<CatalogItem>): List<List<Int>> =
    items.indices.groupBy { index ->
        val item = items[index]
        val title = searchTitleKey(item.preferredDisplayTitle())
        val year = item.startDate?.take(4)?.toIntOrNull()?.takeIf { it in 1800..2200 }
        if (title.isBlank() || year == null || item.format == CatalogItemFormat.UNKNOWN) {
            null
        } else {
            Triple(title, item.format, year)
        }
    }.filter { (key, indices) ->
        key != null && indices.map { items[it].provider }.distinct().size > 1
    }.values.toList()

private fun searchCreatorKey(value: String): String =
    searchTitleKey(value).split(' ').filter(String::isNotBlank).sorted().joinToString(" ")

private fun corroboratesSearchDuplicate(left: CatalogItem, right: CatalogItem): Boolean {
    if (left.provider == right.provider) return false
    val leftIds = left.externalIds + (left.provider to left.providerId)
    val rightIds = right.externalIds + (right.provider to right.providerId)
    if (leftIds.any { (provider, id) -> rightIds[provider]?.let { it != id } == true }) return false

    val leftCreators = (left.authors + left.artists).map(::searchCreatorKey).filter(String::isNotBlank).toSet()
    val rightCreators = (right.authors + right.artists).map(::searchCreatorKey).filter(String::isNotBlank).toSet()
    val sharedCreator = leftCreators.intersect(rightCreators).isNotEmpty()
    if (leftCreators.isNotEmpty() && rightCreators.isNotEmpty() && !sharedCreator) return false

    val sameCover = !left.coverUrl.isNullOrBlank() && left.coverUrl == right.coverUrl
    val fullDate = left.startDate?.takeIf { FULL_SEARCH_DATE.matches(it) }
    val sameDate = fullDate != null && fullDate == right.startDate
    val sameCounts = left.chapterCount?.let { it > 0 && it == right.chapterCount } == true &&
        left.volumeCount?.let { it > 0 && it == right.volumeCount } == true
    return sharedCreator || sameCover || sameDate || sameCounts
}

private val FULL_SEARCH_DATE = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")
