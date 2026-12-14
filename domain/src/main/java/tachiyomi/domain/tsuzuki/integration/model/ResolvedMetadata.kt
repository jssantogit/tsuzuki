package tachiyomi.domain.tsuzuki.integration.model

import tachiyomi.domain.tsuzuki.catalog.model.knownCatalogOriginCode
import tachiyomi.domain.tsuzuki.integration.IntegrationId

/**
 * A metadata value together with the integration that supplied it.
 *
 * Provenance is intentionally field-level: different providers may supply artwork, synopsis,
 * ratings or editorial facts for the same canonical title. Reading inventory is never represented
 * by this model.
 */
data class ProvenancedMetadata<T>(
    val value: T,
    val providerId: IntegrationId,
    val externalId: String? = null,
    val attribution: String? = null,
)

data class ResolvedRating(
    val value: Double,
    val maxValue: Double,
    val voteCount: Int? = null,
    val identityEvidence: RatingIdentityEvidence = RatingIdentityEvidence.VERIFIED,
)

data class ResolvedMetadata(
    val title: ProvenancedMetadata<String>? = null,
    val synopsis: ProvenancedMetadata<String>? = null,
    val artworkUrl: ProvenancedMetadata<String>? = null,
    val status: ProvenancedMetadata<String>? = null,
    val format: ProvenancedMetadata<String>? = null,
    val editorialChapterCount: ProvenancedMetadata<Int>? = null,
    val rating: ProvenancedMetadata<Double>? = null,
    val ratingDetails: ProvenancedMetadata<ResolvedRating>? = null,
    val ratings: List<ProvenancedMetadata<ResolvedRating>> = emptyList(),
    val tsuzukiRating: TsuzukiRating? = null,
    val authors: ProvenancedMetadata<List<String>>? = null,
    val artists: ProvenancedMetadata<List<String>>? = null,
    val genres: ProvenancedMetadata<List<String>>? = null,
    val tags: ProvenancedMetadata<List<String>>? = null,
    val startDate: ProvenancedMetadata<String>? = null,
    val endDate: ProvenancedMetadata<String>? = null,
    val editorialVolumeCount: ProvenancedMetadata<Int>? = null,
    val externalIds: Map<IntegrationId, String> = emptyMap(),
    val publicationOrigins: Map<IntegrationId, String> = emptyMap(),
) {
    val hasConflictingPublicationOrigins: Boolean get() = publicationOrigins.values.toSet().size > 1
    val publicationOrigin: String? get() = publicationOrigins.values.toSet().singleOrNull()
}

// Private metadata snapshots may retain provider-attributed fields from enabled catalog sources.
fun ResolvedMetadata.allowsPersistentSnapshot(): Boolean =
    listOfNotNull(
        title, synopsis, artworkUrl, status, format, editorialChapterCount, rating,
        ratingDetails, authors, artists, genres, tags, startDate, endDate, editorialVolumeCount,
    ).all { it.providerId.value.isNotBlank() } &&
        ratings.all { it.providerId.value.isNotBlank() } &&
        tsuzukiRating?.sources.orEmpty().all { it.providerId.isNotBlank() } &&
        externalIds.all { (provider, externalId) -> provider.value.isNotBlank() && externalId.isNotBlank() } &&
        publicationOrigins.all { (provider, origin) ->
            provider in externalIds && origin.knownCatalogOriginCode() == origin
        }
