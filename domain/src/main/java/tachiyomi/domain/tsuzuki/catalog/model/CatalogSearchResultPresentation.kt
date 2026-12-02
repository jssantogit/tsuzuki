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
        val candidates = indices.map { items[it] }
        // Require one directly corroborated anchor, not an arbitrary chain of weak matches.
        // Sparse peers need not corroborate one another, but no pair may contradict.
        val compatible = candidates.indices.all { left ->
            (left + 1 until candidates.size).all { right ->
                !contradictsSearchDuplicate(candidates[left], candidates[right])
            }
        }
        val anchored = candidates.indices.any { anchor ->
            candidates.indices.all { peer ->
                anchor == peer || corroboratesSearchDuplicate(candidates[anchor], candidates[peer])
            }
        }
        if (compatible && anchored) suppressed.addAll(indices.drop(1))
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

private fun CatalogItem.searchCreators(): Set<String> =
    (authors + artists).map(::searchCreatorKey).filter(String::isNotBlank).toSet()

private fun contradictsSearchDuplicate(left: CatalogItem, right: CatalogItem): Boolean {
    if (left.provider == right.provider) return true
    val leftIds = left.externalIds + (left.provider to left.providerId)
    val rightIds = right.externalIds + (right.provider to right.providerId)
    if (leftIds.any { (provider, id) -> rightIds[provider]?.let { it != id } == true }) return true

    val leftCreators = left.searchCreators()
    val rightCreators = right.searchCreators()
    if (leftCreators.isNotEmpty() && rightCreators.isNotEmpty() &&
        leftCreators.intersect(rightCreators).isEmpty()
    ) {
        return true
    }
    val leftDate = left.startDate?.takeIf { FULL_SEARCH_DATE.matches(it) }
    val rightDate = right.startDate?.takeIf { FULL_SEARCH_DATE.matches(it) }
    return leftDate != null && rightDate != null && leftDate != rightDate
}

private fun corroboratesSearchDuplicate(left: CatalogItem, right: CatalogItem): Boolean {
    if (contradictsSearchDuplicate(left, right)) return false
    val sharedCreator = left.searchCreators().intersect(right.searchCreators()).isNotEmpty()
    val sameCover = !left.coverUrl.isNullOrBlank() && left.coverUrl == right.coverUrl
    val fullDate = left.startDate?.takeIf { FULL_SEARCH_DATE.matches(it) }
    val sameDate = fullDate != null && fullDate == right.startDate
    val sameChapters = left.chapterCount?.let { it > 0 && it == right.chapterCount } == true
    val sameVolumes = left.volumeCount?.let { it > 0 && it == right.volumeCount } == true
    return sharedCreator || sameCover || (sameDate && (sameChapters || sameVolumes)) ||
        (sameChapters && sameVolumes)
}

private val FULL_SEARCH_DATE = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")

/**
 * Revalidate native details against the latest group, including late verified mappings.
 * A contradictory detail blocks presentation-only suppression for the entire group.
 * Detail crosswalks never become canonical identity through this path.
 */
internal fun applySearchDuplicateEvidence(
    items: List<CatalogItem>,
    details: Map<Pair<String, String>, CatalogItem>,
    collapse: Boolean,
): List<CatalogItem> {
    val projected = items.toMutableList()
    val suppressed = mutableSetOf<Int>()
    searchDuplicateCandidateGroups(items).forEach { indices ->
        val candidates = indices.map { items[it] }
        val responses = candidates.map { details[it.provider to it.providerId] }
        val invalid = candidates.indices.any { index ->
            val item = candidates[index]
            val response = responses[index] ?: return@any false
            val peers = candidates.filterIndexed { other, _ -> other != index } +
                responses.filterIndexed { other, _ -> other != index }.filterNotNull()
            !acceptsNativeSearchEvidence(item, response, peers)
        }
        if (invalid) return@forEach
        val attested = candidates.mapIndexed { index, item ->
            val response = responses[index] ?: return@mapIndexed item
            item.copy(
                authors = item.authors.ifEmpty { response.authors },
                artists = item.artists.ifEmpty { response.artists },
                startDate = item.startDate?.takeIf { it.length > 4 } ?: response.startDate ?: item.startDate,
                chapterCount = item.chapterCount ?: response.chapterCount?.takeIf { it > 0 },
                volumeCount = item.volumeCount ?: response.volumeCount?.takeIf { it > 0 },
            )
        }
        indices.forEachIndexed { offset, index -> projected[index] = attested[offset] }
        if (collapse && collapseCorroboratedSearchDuplicates(attested).size == 1) {
            suppressed.addAll(indices.drop(1))
        }
    }
    return projected.filterIndexed { index, _ -> index !in suppressed }
}

private fun acceptsNativeSearchEvidence(
    item: CatalogItem,
    response: CatalogItem,
    peers: List<CatalogItem>,
): Boolean {
    if (item.provider != response.provider || item.providerId != response.providerId) return false
    if (response.format != CatalogItemFormat.UNKNOWN && response.format != item.format) return false
    val originalDate = item.startDate
    val responseDate = response.startDate
    if (originalDate != null && responseDate != null &&
        !originalDate.startsWith(responseDate) && !responseDate.startsWith(originalDate)
    ) {
        return false
    }

    val responseIds = response.externalIds + (response.provider to response.providerId)
    if (response.externalIds[response.provider]?.let { it != response.providerId } == true) return false
    if ((listOf(item) + peers).any { peer ->
            val ids = peer.externalIds + (peer.provider to peer.providerId)
            responseIds.any { (provider, id) -> ids[provider]?.let { it != id } == true }
        }
    ) {
        return false
    }

    val originalCreators = (item.authors + item.artists).map(::searchCreatorKey).filter(String::isNotBlank)
    val responseCreators = (response.authors + response.artists).map(::searchCreatorKey).filter(String::isNotBlank)
    return originalCreators.isEmpty() || responseCreators.isEmpty() ||
        originalCreators.intersect(responseCreators.toSet()).isNotEmpty()
}
