package tachiyomi.data.tsuzuki.catalog

import tachiyomi.domain.tsuzuki.catalog.model.ClearLogoExternalId

internal data class WikidataIdentifierMatch(
    val wikidataId: String,
    val propertyId: String,
    val value: String,
)

internal object ClearLogoIdentityMatcher {

    fun selectBestEntity(
        matches: List<WikidataIdentifierMatch>,
        identifiers: List<ClearLogoExternalId>,
    ): String? {
        val requested = identifiers.toSet()
        val scores = matches
            .filter { WikidataIdentifierMatch(it.wikidataId, it.propertyId, it.value) in requested.asMatches() }
            .groupBy(WikidataIdentifierMatch::wikidataId)
            .mapValues { (_, values) ->
                values.map { ClearLogoExternalId(it.propertyId, it.value) }.toSet().size
            }
        val bestScore = scores.values.maxOrNull() ?: return null
        return scores.filterValues { it == bestScore }.keys.singleOrNull()
    }

    private fun Set<ClearLogoExternalId>.asMatches(): Set<WikidataIdentifierMatch> =
        mapTo(mutableSetOf()) { WikidataIdentifierMatch("", it.propertyId, it.value) }
}
