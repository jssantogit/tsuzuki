package tachiyomi.data.tsuzuki.anilist.dto

import kotlinx.serialization.Serializable

@Serializable
data class AnilistPageDto(
    val pageInfo: AnilistPageInfoDto? = null,
    val media: List<AnilistMediaDto> = emptyList(),
)

@Serializable
data class AnilistPageInfoDto(
    val currentPage: Int? = null,
    val hasNextPage: Boolean? = null,
)

@Serializable
data class AnilistMediaDto(
    val id: Int,
    val idMal: Int? = null,
    val type: String,
    val format: String? = null,
    val countryOfOrigin: String? = null,
    val status: String? = null,
    val isAdult: Boolean? = null,
    val title: AnilistTitleDto? = null,
    val description: String? = null,
    val coverImage: AnilistCoverImageDto? = null,
    val bannerImage: String? = null,
    val startDate: AnilistFuzzyDateDto? = null,
    val endDate: AnilistFuzzyDateDto? = null,
    val averageScore: Int? = null,
    val popularity: Int? = null,
    val favourites: Int? = null,
    val chapters: Int? = null,
    val volumes: Int? = null,
    val genres: List<String> = emptyList(),
    val tags: List<AnilistTagDto> = emptyList(),
    val staff: AnilistStaffConnectionDto? = null,
    val relations: AnilistMediaConnectionDto? = null,
    val recommendations: AnilistRecommendationConnectionDto? = null,
)

@Serializable
data class AnilistTitleDto(
    val romaji: String? = null,
    val english: String? = null,
    val native: String? = null,
)

@Serializable
data class AnilistCoverImageDto(
    val extraLarge: String? = null,
    val large: String? = null,
    val medium: String? = null,
)

@Serializable
data class AnilistFuzzyDateDto(
    val year: Int? = null,
    val month: Int? = null,
    val day: Int? = null,
)

@Serializable
data class AnilistTagDto(
    val id: Int,
    val name: String,
    val rank: Int? = null,
    val isMediaSpoiler: Boolean? = null,
    val isGeneralSpoiler: Boolean? = null,
    val isAdult: Boolean? = null,
    val category: String? = null,
)

@Serializable
data class AnilistStaffConnectionDto(
    val edges: List<AnilistStaffEdgeDto> = emptyList(),
)

@Serializable
data class AnilistStaffEdgeDto(
    val role: String? = null,
    val node: AnilistStaffDto? = null,
)

@Serializable
data class AnilistStaffDto(
    val id: Int,
    val name: AnilistStaffNameDto? = null,
)

@Serializable
data class AnilistStaffNameDto(
    val full: String? = null,
    val native: String? = null,
    val alternative: List<String?>? = null,
)

@Serializable
data class AnilistMediaConnectionDto(
    val edges: List<AnilistMediaEdgeDto> = emptyList(),
)

@Serializable
data class AnilistMediaEdgeDto(
    val relationType: String? = null,
    val node: AnilistRelatedMediaDto? = null,
)

@Serializable
data class AnilistRecommendationConnectionDto(
    val nodes: List<AnilistRecommendationDto> = emptyList(),
)

@Serializable
data class AnilistRecommendationDto(
    val rating: Int? = null,
    val mediaRecommendation: AnilistRelatedMediaDto? = null,
)

@Serializable
data class AnilistRelatedMediaDto(
    val id: Int,
    val idMal: Int? = null,
    val type: String,
    val format: String? = null,
    val countryOfOrigin: String? = null,
    val status: String? = null,
    val isAdult: Boolean? = null,
    val title: AnilistTitleDto? = null,
    val coverImage: AnilistCoverImageDto? = null,
    val averageScore: Int? = null,
)
