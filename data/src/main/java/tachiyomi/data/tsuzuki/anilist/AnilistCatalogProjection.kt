package tachiyomi.data.tsuzuki.anilist

import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemStatus
import tachiyomi.domain.tsuzuki.catalog.model.CatalogScore
import tachiyomi.domain.tsuzuki.catalog.model.CatalogTagEvidence
import tachiyomi.domain.tsuzuki.catalog.model.CatalogTitleEvidence

/**
 * Offline research boundary, deliberately not registered in the integration graph.
 * No client, transport, persistence, OAuth or dependency on the retired tracker.
 */
data class AnilistMediaObservation(
    val id: Int,
    val type: String,
    val format: String?,
    val romaji: String? = null,
    val english: String? = null,
    val nativeTitle: String? = null,
    val countryOfOrigin: String? = null,
    val status: String? = null,
    val idMal: Int? = null,
    val averageScore: Int? = null,
    val popularity: Int? = null,
    val favourites: Int? = null,
    val chapterCount: Int? = null,
    val volumeCount: Int? = null,
    val genres: List<String> = emptyList(),
    val tags: List<AnilistTagObservation> = emptyList(),
)

data class AnilistTagObservation(
    val id: Int,
    val name: String,
    val rank: Int?,
    val isMediaSpoiler: Boolean?,
    val category: String? = null,
    val isGeneralSpoiler: Boolean? = null,
    val isAdult: Boolean? = null,
)

/**
 * idMal is a published work-level claim, not an edition binding. Keep it separate
 * until the AniList usage scope is permitted and the crosswalk passes end-to-end validation.
 * Preserve weighted tag observations separately from the display-only tag labels.
 */
data class AnilistCatalogProjection(
    val item: CatalogItem,
    val malClaim: Int?,
    val tagEvidence: List<AnilistTagObservation>,
)

object AnilistCatalogProjector {

    fun project(media: AnilistMediaObservation): AnilistCatalogProjection {
        require(media.id > 0 && media.type == "MANGA")
        require(media.format == null || media.format in setOf("MANGA", "NOVEL", "ONE_SHOT"))
        require(media.idMal == null || media.idMal > 0)
        require(media.averageScore == null || media.averageScore in 0..100)
        require(
            listOf(media.popularity, media.favourites, media.chapterCount, media.volumeCount)
                .all { it == null || it >= 0 },
        )
        require(media.tags.map { it.id }.distinct().size == media.tags.size)
        require(
            media.tags.all {
                it.id > 0 && it.name.isNotBlank() && (it.rank == null || it.rank in 0..100) &&
                    (it.category == null || it.category.isNotBlank())
            },
        )
        require(media.genres.all(String::isNotBlank))
        val titles = buildMap {
            media.romaji?.takeIf(String::isNotBlank)?.let { put("romaji", it) }
            media.english?.takeIf(String::isNotBlank)?.let { put("en", it) }
            media.nativeTitle?.takeIf(String::isNotBlank)?.let { put("native", it) }
        }
        val title = requireNotNull(titles["romaji"] ?: titles["en"] ?: titles["native"])
        val format = when (media.format) {
            "ONE_SHOT" -> CatalogItemFormat.ONE_SHOT
            "NOVEL" -> CatalogItemFormat.NOVEL
            "MANGA" -> when (media.countryOfOrigin) {
                "JP" -> CatalogItemFormat.MANGA
                "KR" -> CatalogItemFormat.MANHWA
                "CN", "TW" -> CatalogItemFormat.MANHUA
                else -> CatalogItemFormat.UNKNOWN
            }
            null -> CatalogItemFormat.UNKNOWN
            else -> CatalogItemFormat.UNKNOWN
        }
        val status = when (media.status) {
            "RELEASING" -> CatalogItemStatus.ONGOING
            "FINISHED" -> CatalogItemStatus.COMPLETED
            "CANCELLED" -> CatalogItemStatus.CANCELLED
            "HIATUS" -> CatalogItemStatus.ON_HIATUS
            else -> CatalogItemStatus.UNKNOWN
        }
        return AnilistCatalogProjection(
            item = CatalogItem(
                provider = "anilist",
                providerId = media.id.toString(),
                title = title,
                titles = titles,
                format = format,
                status = status,
                country = media.countryOfOrigin,
                score = media.averageScore?.let { CatalogScore(provider = "anilist", value = it.toDouble()) },
                popularity = media.popularity?.toLong(),
                favorites = media.favourites?.toLong(),
                chapterCount = media.chapterCount,
                volumeCount = media.volumeCount,
                genres = media.genres.distinct(),
                tags = media.tags.filter {
                    it.isMediaSpoiler == false && it.isGeneralSpoiler != true && it.isAdult != true
                }.map { it.name }.distinct(),
                titleEvidence = buildList {
                    add(CatalogTitleEvidence("anilist", media.id.toString(), "primary", title))
                    titles.forEach { (key, value) ->
                        add(CatalogTitleEvidence("anilist", media.id.toString(), key, value))
                    }
                },
                tagEvidence = media.tags.map {
                    CatalogTagEvidence(
                        provider = "anilist",
                        providerWorkId = media.id.toString(),
                        providerTagId = it.id.toString(),
                        label = it.name,
                        relevance = it.rank,
                        isSpoiler = it.isMediaSpoiler,
                        category = it.category,
                        isGeneralSpoiler = it.isGeneralSpoiler,
                        isAdult = it.isAdult,
                    )
                },
            ),
            malClaim = media.idMal,
            tagEvidence = media.tags.toList(),
        )
    }

    /**
     * Reject a conflicting page as a whole, rather than publishing a partially
     * reconciled crosswalk. This local check does not certify global identity.
     */
    fun projectPage(media: List<AnilistMediaObservation>): List<AnilistCatalogProjection> {
        require(media.map { it.id }.distinct().size == media.size)
        val claims = media.mapNotNull { it.idMal }
        require(claims.distinct().size == claims.size)
        return media.map(::project)
    }
}
