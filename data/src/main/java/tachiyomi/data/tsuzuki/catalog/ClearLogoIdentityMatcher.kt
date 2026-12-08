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
            .filter { ClearLogoExternalId(it.propertyId, it.value) in requested }
            .groupBy(WikidataIdentifierMatch::wikidataId)
            .mapValues { (_, values) ->
                values.map { ClearLogoExternalId(it.propertyId, it.value) }.toSet().size
            }
        val bestScore = scores.values.maxOrNull() ?: return null
        val bestEntity = scores.filterValues { it == bestScore }.keys.singleOrNull() ?: return null
        val mappedIdentifiers = matches.groupBy { ClearLogoExternalId(it.propertyId, it.value) }
        val unsafeMapping = mappedIdentifiers.any { (identifier, entities) ->
            val mappedEntities = entities.map(WikidataIdentifierMatch::wikidataId).distinct()
            identifier in requested && (bestEntity !in mappedEntities || mappedEntities.size > 1)
        }
        return bestEntity.takeUnless { unsafeMapping }
    }
}
