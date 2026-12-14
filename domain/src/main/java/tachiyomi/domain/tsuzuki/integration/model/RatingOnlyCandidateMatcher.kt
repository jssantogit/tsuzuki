package tachiyomi.domain.tsuzuki.integration.model

import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.conflictsCatalogOrigin
import tachiyomi.domain.tsuzuki.catalog.model.conflictsSearchPublicationDate
import tachiyomi.domain.tsuzuki.catalog.model.contradictsCreatorRoles
import tachiyomi.domain.tsuzuki.catalog.model.creatorComparisonKeys
import tachiyomi.domain.tsuzuki.catalog.model.hasDistinctPrimaryEdition
import tachiyomi.domain.tsuzuki.catalog.model.safeExternalIdsOrNull

/**
 * Resolves an ephemeral rating-only candidate without promoting it to canonical identity.
 *
 * Title equality alone is deliberately insufficient. A candidate must share an exact normalized
 * title/alias and also be corroborated by either publication year or creator identity. Ambiguous
 * matches and known bibliographic contradictions fail closed.
 */
fun matchRatingOnlyCandidate(
    item: CatalogItem,
    candidates: List<CatalogItem>,
): CatalogItem? {
    val sourceClaims = item.ratingIdentityClaims() ?: return null
    val sourceTitles = item.ratingMatchTitles()
    if (sourceTitles.isEmpty()) return null

    val sourceYear = item.startDate.ratingMatchYear()
    val sourceCreators = item.ratingMatchCreators()

    return candidates
        .asSequence()
        .filter { candidate ->
            val candidateClaims = candidate.ratingIdentityClaims() ?: return@filter false
            if (sourceClaims.any { (namespace, id) -> candidateClaims[namespace]?.let { it != id } == true }) {
                return@filter false
            }
            if (item.format != CatalogItemFormat.UNKNOWN &&
                candidate.format != CatalogItemFormat.UNKNOWN &&
                item.format != candidate.format
            ) {
                return@filter false
            }
            if (conflictsCatalogOrigin(item, candidate) || contradictsCreatorRoles(item, candidate) ||
                hasDistinctPrimaryEdition(item, candidate) || conflictsSearchPublicationDate(item, candidate)
            ) {
                return@filter false
            }
            val candidateTitles = candidate.ratingMatchTitles()
            if (sourceTitles.intersect(candidateTitles).isEmpty()) return@filter false

            val yearMatches = sourceYear != null &&
                sourceYear == candidate.startDate.ratingMatchYear()
            val candidateCreators = candidate.ratingMatchCreators()
            val creatorMatches = sourceCreators.isNotEmpty() &&
                candidateCreators.any(sourceCreators::contains)
            if (sourceCreators.isNotEmpty() && candidateCreators.isNotEmpty() && !creatorMatches) {
                return@filter false
            }

            yearMatches || creatorMatches
        }
        .distinctBy { candidate -> candidate.provider to candidate.providerId }
        .toList()
        .singleOrNull()
}

private fun CatalogItem.ratingIdentityClaims(): Map<String, String>? {
    if (provider.isBlank() || providerId.isBlank()) return null
    val safeIds = safeExternalIdsOrNull() ?: return null
    return safeIds + (provider to providerId)
}

private fun CatalogItem.ratingMatchTitles(): Set<String> = buildSet {
    title.ratingMatchText()?.let(::add)
    titles.values.mapNotNullTo(this, String::ratingMatchText)
}

private fun CatalogItem.ratingMatchCreators(): Set<String> =
    (authors + artists).flatMap(::creatorComparisonKeys).toSet()

private fun String?.ratingMatchYear(): Int? =
    this
        ?.trim()
        ?.takeIf { it.length >= 4 }
        ?.take(4)
        ?.toIntOrNull()
        ?.takeIf { it in 1800..2200 }

private fun String.ratingMatchText(): String? =
    lowercase()
        .replace(RATING_MATCH_PUNCTUATION, " ")
        .trim()
        .replace(RATING_MATCH_WHITESPACE, " ")
        .takeIf(String::isNotBlank)

private val RATING_MATCH_PUNCTUATION = Regex("""[^\p{L}\p{N}]+""")
private val RATING_MATCH_WHITESPACE = Regex("""\s+""")
