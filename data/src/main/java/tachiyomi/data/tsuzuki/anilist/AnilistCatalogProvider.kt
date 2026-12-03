package tachiyomi.data.tsuzuki.anilist

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import dev.zacsweers.metro.binding
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import tachiyomi.data.tsuzuki.anilist.client.AnilistGraphqlClient
import tachiyomi.data.tsuzuki.anilist.dto.AnilistFuzzyDateDto
import tachiyomi.data.tsuzuki.anilist.dto.AnilistMediaDto
import tachiyomi.data.tsuzuki.anilist.dto.AnilistPageDto
import tachiyomi.data.tsuzuki.anilist.dto.AnilistRelatedMediaDto
import tachiyomi.domain.tsuzuki.catalog.model.CatalogError
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemStatus
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPage
import tachiyomi.domain.tsuzuki.catalog.model.CatalogQuery
import tachiyomi.domain.tsuzuki.catalog.model.CatalogSort
import tachiyomi.domain.tsuzuki.integration.DiscoveryProvider
import tachiyomi.domain.tsuzuki.integration.IntegrationId
import tachiyomi.domain.tsuzuki.integration.MetadataProvider
import tachiyomi.domain.tsuzuki.integration.RatingsProvider
import tachiyomi.domain.tsuzuki.integration.RelatedWorksProvider
import tachiyomi.domain.tsuzuki.integration.SearchProvider
import tachiyomi.domain.tsuzuki.integration.model.ExternalRating
import tachiyomi.domain.tsuzuki.integration.model.RelatedCatalogWork

@Inject
@SingleIn(AppScope::class)
@ContributesIntoSet(AppScope::class, binding = binding<SearchProvider>())
@ContributesIntoSet(AppScope::class, binding = binding<DiscoveryProvider>())
@ContributesIntoSet(AppScope::class, binding = binding<MetadataProvider>())
@ContributesIntoSet(AppScope::class, binding = binding<RatingsProvider>())
@ContributesIntoSet(AppScope::class, binding = binding<RelatedWorksProvider>())
class AnilistCatalogProvider(
    private val client: AnilistGraphqlClient,
    private val json: Json,
) : SearchProvider, DiscoveryProvider, MetadataProvider, RatingsProvider, RelatedWorksProvider {

    override val integrationId = IntegrationId(PROVIDER_ID)

    override suspend fun search(query: CatalogQuery): Result<CatalogPage> = page(
        search = query.query,
        sort = query.sort.toAnilistSort(),
        offset = query.offset,
        limit = query.limit,
        genres = query.genres,
        status = query.status,
        format = query.format,
    )

    override suspend fun trending(offset: Int, limit: Int): Result<CatalogPage> = page(
        sort = "TRENDING_DESC",
        offset = offset,
        limit = limit,
    )

    override suspend fun popular(offset: Int, limit: Int): Result<CatalogPage> = page(
        sort = "POPULARITY_DESC",
        offset = offset,
        limit = limit,
    )

    override suspend fun recentlyUpdated(offset: Int, limit: Int): Result<CatalogPage> = page(
        sort = "UPDATED_AT_DESC",
        offset = offset,
        limit = limit,
    )

    override suspend fun topRated(offset: Int, limit: Int): Result<CatalogPage> = page(
        sort = "SCORE_DESC",
        offset = offset,
        limit = limit,
    )

    override suspend fun favorites(offset: Int, limit: Int): Result<CatalogPage> = page(
        sort = "FAVOURITES_DESC",
        offset = offset,
        limit = limit,
    )

    override suspend fun getDetails(externalId: String): Result<CatalogItem> =
        loadMedia(externalId, DETAIL_QUERY) { media ->
            AnilistCatalogProjector.project(media.toObservation()).item
        }

    override suspend fun relatedWorks(externalId: String): Result<List<RelatedCatalogWork>> =
        loadMedia(externalId, RELATED_QUERY) { media ->
            media.relations?.edges.orEmpty().mapNotNull { edge ->
                val related = edge.node?.takeIf { it.type == "MANGA" } ?: return@mapNotNull null
                RelatedCatalogWork(
                    item = related.toCatalogItem(),
                    relationType = edge.relationType,
                )
            }.distinctBy { it.item.providerId }
        }

    override suspend fun recommendations(
        externalId: String,
        limit: Int,
    ): Result<List<RelatedCatalogWork>> {
        if (limit <= 0) return Result.success(emptyList())
        val safeLimit = limit.coerceAtMost(MAX_RECOMMENDATIONS)
        return loadMedia(externalId, RECOMMENDATIONS_QUERY) { media ->
            media.recommendations?.nodes.orEmpty().mapNotNull { recommendation ->
                val related = recommendation.mediaRecommendation
                    ?.takeIf { it.type == "MANGA" }
                    ?: return@mapNotNull null
                RelatedCatalogWork(
                    item = related.toCatalogItem(),
                    recommendationRating = recommendation.rating,
                )
            }.distinctBy { it.item.providerId }.take(safeLimit)
        }
    }

    override suspend fun ratings(externalId: String): Result<List<ExternalRating>> {
        val id = externalId.toIntOrNull()?.takeIf { it > 0 }
            ?: return Result.failure(CatalogError.ItemNotFound(externalId))
        return client.execute(RATING_QUERY, buildJsonObject { put("id", id) }).mapMedia { data ->
            val media = data["Media"]?.jsonObject
                ?: throw CatalogError.ItemNotFound(externalId)
            val averageScore = media["averageScore"]?.jsonPrimitive?.intOrNull
                ?: return@mapMedia emptyList()
            listOf(
                ExternalRating(
                    providerId = PROVIDER_ID,
                    label = DISPLAY_NAME,
                    value = averageScore.toDouble(),
                    scaleMax = 100.0,
                ),
            )
        }
    }

    private suspend fun <T> loadMedia(
        externalId: String,
        query: String,
        transform: (AnilistMediaDto) -> T,
    ): Result<T> {
        val id = externalId.toIntOrNull()?.takeIf { it > 0 }
            ?: return Result.failure(CatalogError.ItemNotFound(externalId))
        return client.execute(query, buildJsonObject { put("id", id) })
            .mapMedia { data ->
                val mediaElement = data["Media"]?.jsonObject
                    ?: throw CatalogError.ItemNotFound(externalId)
                transform(json.decodeFromJsonElement<AnilistMediaDto>(mediaElement))
            }
    }

    private suspend fun page(
        search: String? = null,
        sort: String,
        offset: Int,
        limit: Int,
        genres: List<String> = emptyList(),
        status: CatalogItemStatus? = null,
        format: CatalogItemFormat? = null,
    ): Result<CatalogPage> {
        if (limit <= 0) {
            return Result.success(CatalogPage(items = emptyList(), hasNextPage = false))
        }
        if (limit > MAX_PAGE_SIZE) {
            return Result.failure(
                CatalogError.ProviderUnavailable("AniList supports at most $MAX_PAGE_SIZE items per page"),
            )
        }
        val safeLimit = limit
        val safeOffset = offset.coerceAtLeast(0)
        if (safeOffset % safeLimit != 0) {
            return Result.failure(
                CatalogError.ProviderUnavailable("AniList pagination requires page-aligned offsets"),
            )
        }
        val pageNumber = safeOffset / safeLimit + 1
        if (pageNumber > MAX_PAGE_DEPTH / safeLimit) {
            return Result.success(CatalogPage(items = emptyList(), hasNextPage = false))
        }

        val variables = buildJsonObject {
            put("page", pageNumber)
            put("perPage", safeLimit)
            search?.trim()?.takeIf(String::isNotBlank)?.let { put("search", it) }
            put("sort", buildJsonArray { add(JsonPrimitive(sort)) })
            genres.map(String::trim).filter(String::isNotBlank).distinct().takeIf { it.isNotEmpty() }
                ?.let { values -> put("genres", buildJsonArray { values.forEach { add(JsonPrimitive(it)) } }) }
            status?.toAnilistStatus()?.let { put("status", it) }
            format?.toAnilistFilter()?.let { filter ->
                filter.format?.let { put("format", it) }
                filter.countryOfOrigins?.let { countries ->
                    put("countryOfOrigins", buildJsonArray { countries.forEach { add(JsonPrimitive(it)) } })
                }
            }
        }

        return client.execute(PAGE_QUERY, variables).mapMedia { data ->
            val pageElement = data["Page"]?.jsonObject
                ?: throw SerializationException("AniList response did not contain Page")
            val result = json.decodeFromJsonElement<AnilistPageDto>(pageElement)
            val pageInfo = result.pageInfo
                ?: throw SerializationException("AniList response did not contain pageInfo")
            val currentPage = pageInfo.currentPage
                ?: throw SerializationException("AniList response did not contain currentPage")
            val hasNextPage = pageInfo.hasNextPage
                ?: throw SerializationException("AniList response did not contain hasNextPage")
            require(currentPage == pageNumber) { "AniList returned an unexpected page number" }

            val projected = AnilistCatalogProjector.projectPage(result.media.map { it.toObservation() })
            CatalogPage(
                items = projected.map { it.item },
                hasNextPage = hasNextPage && pageNumber * safeLimit < MAX_PAGE_DEPTH,
                // AniList documents PageInfo.total as potentially inaccurate; do not expose it as a contract.
                totalCount = null,
            )
        }
    }

    private fun AnilistMediaDto.toObservation(): AnilistMediaObservation {
        val mediaTitle = title
        val staffMembers = staff?.edges.orEmpty().mapNotNull { edge ->
            val name = edge.node?.name?.full?.trim()?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            edge.role.orEmpty().lowercase() to name
        }
        return AnilistMediaObservation(
            id = id,
            type = type,
            format = format,
            romaji = mediaTitle?.romaji,
            english = mediaTitle?.english,
            nativeTitle = mediaTitle?.native,
            countryOfOrigin = countryOfOrigin,
            status = status,
            idMal = idMal,
            averageScore = averageScore,
            popularity = popularity,
            favourites = favourites,
            chapterCount = chapters,
            volumeCount = volumes,
            genres = genres,
            tags = tags.map { tag ->
                AnilistTagObservation(
                    id = tag.id,
                    name = tag.name,
                    rank = tag.rank,
                    isMediaSpoiler = tag.isMediaSpoiler,
                    category = tag.category,
                    isGeneralSpoiler = tag.isGeneralSpoiler,
                    isAdult = tag.isAdult,
                )
            },
            synopsis = description,
            coverUrl = coverImage?.extraLarge ?: coverImage?.large ?: coverImage?.medium,
            bannerUrl = bannerImage,
            authors = staffMembers.filter { (role, _) ->
                "story" in role || "author" in role || "original creator" in role
            }.map { it.second }.distinct(),
            artists = staffMembers.filter { (role, _) ->
                "art" in role || "illustration" in role
            }.map { it.second }.distinct(),
            startDate = startDate.toCatalogDate(),
            endDate = endDate.toCatalogDate(),
        )
    }

    private fun AnilistRelatedMediaDto.toCatalogItem(): CatalogItem =
        AnilistCatalogProjector.project(
            AnilistMediaObservation(
                id = id,
                type = type,
                format = format,
                romaji = title?.romaji,
                english = title?.english,
                nativeTitle = title?.native,
                countryOfOrigin = countryOfOrigin,
                status = status,
                idMal = idMal,
                averageScore = averageScore,
                coverUrl = coverImage?.extraLarge ?: coverImage?.large ?: coverImage?.medium,
            ),
        ).item

    private fun AnilistFuzzyDateDto?.toCatalogDate(): String? {
        if (this == null || year == null) return null
        return when {
            month == null -> year.toString()
            day == null -> "%04d-%02d".format(year, month)
            else -> "%04d-%02d-%02d".format(year, month, day)
        }
    }

    private fun CatalogSort.toAnilistSort(): String = when (this) {
        CatalogSort.POPULARITY_DESC -> "POPULARITY_DESC"
        CatalogSort.POPULARITY_ASC -> "POPULARITY"
        CatalogSort.RATING_DESC -> "SCORE_DESC"
        CatalogSort.RATING_ASC -> "SCORE"
        CatalogSort.UPDATED_DESC -> "UPDATED_AT_DESC"
        CatalogSort.RELEVANCE -> "SEARCH_MATCH"
    }

    private fun CatalogItemStatus.toAnilistStatus(): String? = when (this) {
        CatalogItemStatus.ONGOING -> "RELEASING"
        CatalogItemStatus.COMPLETED -> "FINISHED"
        CatalogItemStatus.CANCELLED -> "CANCELLED"
        CatalogItemStatus.ON_HIATUS -> "HIATUS"
        CatalogItemStatus.UNKNOWN -> null
    }

    private fun CatalogItemFormat.toAnilistFilter(): AnilistFormatFilter? = when (this) {
        CatalogItemFormat.MANGA -> AnilistFormatFilter(format = "MANGA")
        CatalogItemFormat.NOVEL -> AnilistFormatFilter(format = "NOVEL")
        CatalogItemFormat.ONE_SHOT -> AnilistFormatFilter(format = "ONE_SHOT")
        CatalogItemFormat.MANHWA -> AnilistFormatFilter(format = "MANGA", countryOfOrigins = listOf("KR"))
        CatalogItemFormat.MANHUA -> AnilistFormatFilter(format = "MANGA", countryOfOrigins = listOf("CN", "TW"))
        CatalogItemFormat.DOUJIN,
        CatalogItemFormat.WEBTOON,
        CatalogItemFormat.UNKNOWN,
        -> null
    }

    private data class AnilistFormatFilter(
        val format: String,
        val countryOfOrigins: List<String>? = null,
    )

    private inline fun <T> Result<JsonObject>.mapMedia(transform: (JsonObject) -> T): Result<T> =
        fold(
            onSuccess = { data ->
                try {
                    Result.success(transform(data))
                } catch (error: CancellationException) {
                    throw error
                } catch (error: CatalogError) {
                    Result.failure(error)
                } catch (error: Exception) {
                    Result.failure(CatalogError.SerializationError(error))
                }
            },
            onFailure = { error ->
                if (error is CancellationException) throw error
                Result.failure(error)
            },
        )

    companion object {
        const val PROVIDER_ID = "anilist"
        const val DISPLAY_NAME = "AniList"

        private const val MAX_PAGE_SIZE = 50
        private const val MAX_PAGE_DEPTH = 5_000
        private const val MAX_RECOMMENDATIONS = 25

        private val PAGE_QUERY = """
            query MangaCatalogPage(
                ${'$'}page: Int!,
                ${'$'}perPage: Int!,
                ${'$'}search: String,
                ${'$'}sort: [MediaSort],
                ${'$'}genres: [String],
                ${'$'}status: MediaStatus,
                ${'$'}format: MediaFormat,
                ${'
            ) {
                Page(page: ${'$'}page, perPage: ${'$'}perPage) {
                    pageInfo { currentPage hasNextPage }
                    media(
                        type: MANGA,
                        search: ${'$'}search,
                        sort: ${'$'}sort,
                        genre_in: ${'$'}genres,
                        status: ${'$'}status,
                        format: ${'$'}format,
                        countryOfOrigin_in: ${'
                    ) {
                        id
                        idMal
                        type
                        format
                        countryOfOrigin
                        status
                        title { romaji english native }
                        coverImage { extraLarge large medium }
                        startDate { year month day }
                        endDate { year month day }
                        averageScore
                        popularity
                        favourites
                        chapters
                        volumes
                        genres
                        tags {
                            id
                            name
                            rank
                            isMediaSpoiler
                            isGeneralSpoiler
                            isAdult
                            category
                        }
                    }
                }
            }
        """

        private val RATING_QUERY = """
            query MangaRating(${'
            query MangaCatalogDetails(${'$'}id: Int!) {
                Media(id: ${'$'}id, type: MANGA) {
                    id
                    idMal
                    type
                    format
                    countryOfOrigin
                    status
                    title { romaji english native }
                    description(asHtml: false)
                    coverImage { extraLarge large medium }
                    bannerImage
                    startDate { year month day }
                    endDate { year month day }
                    averageScore
                    popularity
                    favourites
                    chapters
                    volumes
                    genres
                    tags {
                        id
                        name
                        rank
                        isMediaSpoiler
                        isGeneralSpoiler
                        isAdult
                        category
                    }
                    staff(page: 1, perPage: 25) {
                        edges {
                            role
                            node { id name { full } }
                        }
                    }
                }
            }
        """

        private val RELATED_QUERY = """
            query MangaRelatedWorks(${'$'}id: Int!) {
                Media(id: ${'$'}id, type: MANGA) {
                    relations {
                        edges {
                            relationType(version: 3)
                            node {
                                id
                                idMal
                                type
                                format
                                countryOfOrigin
                                status
                                title { romaji english native }
                                coverImage { extraLarge large medium }
                                averageScore
                            }
                        }
                    }
                }
            }
        """

        private val RECOMMENDATIONS_QUERY = """
            query MangaRecommendations(${'$'}id: Int!) {
                Media(id: ${'$'}id, type: MANGA) {
                    recommendations(sort: RATING_DESC, page: 1, perPage: 25) {
                        nodes {
                            rating
                            mediaRecommendation {
                                id
                                idMal
                                type
                                format
                                countryOfOrigin
                                status
                                title { romaji english native }
                                coverImage { extraLarge large medium }
                                averageScore
                            }
                        }
                    }
                }
            }
        """
    }
}
}countryOfOrigins: [CountryCode]
            ) {
                Page(page: ${'$'}page, perPage: ${'$'}perPage) {
                    pageInfo { currentPage hasNextPage }
                    media(
                        type: MANGA,
                        search: ${'$'}search,
                        sort: ${'$'}sort,
                        genre_in: ${'$'}genres,
                        status: ${'$'}status,
                        format: ${'$'}format,
                        countryOfOrigin: ${'$'}countryOfOrigin
                    ) {
                        id
                        idMal
                        type
                        format
                        countryOfOrigin
                        status
                        title { romaji english native }
                        coverImage { extraLarge large medium }
                        startDate { year month day }
                        endDate { year month day }
                        averageScore
                        popularity
                        favourites
                        chapters
                        volumes
                        genres
                        tags {
                            id
                            name
                            rank
                            isMediaSpoiler
                            isGeneralSpoiler
                            isAdult
                            category
                        }
                    }
                }
            }
        """

        private val DETAIL_QUERY = """
            query MangaCatalogDetails(${'$'}id: Int!) {
                Media(id: ${'$'}id, type: MANGA) {
                    id
                    idMal
                    type
                    format
                    countryOfOrigin
                    status
                    title { romaji english native }
                    description(asHtml: false)
                    coverImage { extraLarge large medium }
                    bannerImage
                    startDate { year month day }
                    endDate { year month day }
                    averageScore
                    popularity
                    favourites
                    chapters
                    volumes
                    genres
                    tags {
                        id
                        name
                        rank
                        isMediaSpoiler
                        isGeneralSpoiler
                        isAdult
                        category
                    }
                    staff(page: 1, perPage: 25) {
                        edges {
                            role
                            node { id name { full } }
                        }
                    }
                }
            }
        """

        private val RELATED_QUERY = """
            query MangaRelatedWorks(${'$'}id: Int!) {
                Media(id: ${'$'}id, type: MANGA) {
                    relations {
                        edges {
                            relationType(version: 3)
                            node {
                                id
                                idMal
                                type
                                format
                                countryOfOrigin
                                status
                                title { romaji english native }
                                coverImage { extraLarge large medium }
                                averageScore
                            }
                        }
                    }
                }
            }
        """

        private val RECOMMENDATIONS_QUERY = """
            query MangaRecommendations(${'$'}id: Int!) {
                Media(id: ${'$'}id, type: MANGA) {
                    recommendations(sort: RATING_DESC, page: 1, perPage: 25) {
                        nodes {
                            rating
                            mediaRecommendation {
                                id
                                idMal
                                type
                                format
                                countryOfOrigin
                                status
                                title { romaji english native }
                                coverImage { extraLarge large medium }
                                averageScore
                            }
                        }
                    }
                }
            }
        """
    }
}
}countryOfOrigins
                    ) {
                        id
                        idMal
                        type
                        format
                        countryOfOrigin
                        status
                        title { romaji english native }
                        coverImage { extraLarge large medium }
                        startDate { year month day }
                        endDate { year month day }
                        averageScore
                        popularity
                        favourites
                        chapters
                        volumes
                        genres
                        tags {
                            id
                            name
                            rank
                            isMediaSpoiler
                            isGeneralSpoiler
                            isAdult
                            category
                        }
                    }
                }
            }
        """

        private val DETAIL_QUERY = """
            query MangaCatalogDetails(${'$'}id: Int!) {
                Media(id: ${'$'}id, type: MANGA) {
                    id
                    idMal
                    type
                    format
                    countryOfOrigin
                    status
                    title { romaji english native }
                    description(asHtml: false)
                    coverImage { extraLarge large medium }
                    bannerImage
                    startDate { year month day }
                    endDate { year month day }
                    averageScore
                    popularity
                    favourites
                    chapters
                    volumes
                    genres
                    tags {
                        id
                        name
                        rank
                        isMediaSpoiler
                        isGeneralSpoiler
                        isAdult
                        category
                    }
                    staff(page: 1, perPage: 25) {
                        edges {
                            role
                            node { id name { full } }
                        }
                    }
                }
            }
        """

        private val RELATED_QUERY = """
            query MangaRelatedWorks(${'$'}id: Int!) {
                Media(id: ${'$'}id, type: MANGA) {
                    relations {
                        edges {
                            relationType(version: 3)
                            node {
                                id
                                idMal
                                type
                                format
                                countryOfOrigin
                                status
                                title { romaji english native }
                                coverImage { extraLarge large medium }
                                averageScore
                            }
                        }
                    }
                }
            }
        """

        private val RECOMMENDATIONS_QUERY = """
            query MangaRecommendations(${'$'}id: Int!) {
                Media(id: ${'$'}id, type: MANGA) {
                    recommendations(sort: RATING_DESC, page: 1, perPage: 25) {
                        nodes {
                            rating
                            mediaRecommendation {
                                id
                                idMal
                                type
                                format
                                countryOfOrigin
                                status
                                title { romaji english native }
                                coverImage { extraLarge large medium }
                                averageScore
                            }
                        }
                    }
                }
            }
        """
    }
}
}countryOfOrigins: [CountryCode]
            ) {
                Page(page: ${'$'}page, perPage: ${'$'}perPage) {
                    pageInfo { currentPage hasNextPage }
                    media(
                        type: MANGA,
                        search: ${'$'}search,
                        sort: ${'$'}sort,
                        genre_in: ${'$'}genres,
                        status: ${'$'}status,
                        format: ${'$'}format,
                        countryOfOrigin: ${'$'}countryOfOrigin
                    ) {
                        id
                        idMal
                        type
                        format
                        countryOfOrigin
                        status
                        title { romaji english native }
                        coverImage { extraLarge large medium }
                        startDate { year month day }
                        endDate { year month day }
                        averageScore
                        popularity
                        favourites
                        chapters
                        volumes
                        genres
                        tags {
                            id
                            name
                            rank
                            isMediaSpoiler
                            isGeneralSpoiler
                            isAdult
                            category
                        }
                    }
                }
            }
        """

        private val DETAIL_QUERY = """
            query MangaCatalogDetails(${'$'}id: Int!) {
                Media(id: ${'$'}id, type: MANGA) {
                    id
                    idMal
                    type
                    format
                    countryOfOrigin
                    status
                    title { romaji english native }
                    description(asHtml: false)
                    coverImage { extraLarge large medium }
                    bannerImage
                    startDate { year month day }
                    endDate { year month day }
                    averageScore
                    popularity
                    favourites
                    chapters
                    volumes
                    genres
                    tags {
                        id
                        name
                        rank
                        isMediaSpoiler
                        isGeneralSpoiler
                        isAdult
                        category
                    }
                    staff(page: 1, perPage: 25) {
                        edges {
                            role
                            node { id name { full } }
                        }
                    }
                }
            }
        """

        private val RELATED_QUERY = """
            query MangaRelatedWorks(${'$'}id: Int!) {
                Media(id: ${'$'}id, type: MANGA) {
                    relations {
                        edges {
                            relationType(version: 3)
                            node {
                                id
                                idMal
                                type
                                format
                                countryOfOrigin
                                status
                                title { romaji english native }
                                coverImage { extraLarge large medium }
                                averageScore
                            }
                        }
                    }
                }
            }
        """

        private val RECOMMENDATIONS_QUERY = """
            query MangaRecommendations(${'$'}id: Int!) {
                Media(id: ${'$'}id, type: MANGA) {
                    recommendations(sort: RATING_DESC, page: 1, perPage: 25) {
                        nodes {
                            rating
                            mediaRecommendation {
                                id
                                idMal
                                type
                                format
                                countryOfOrigin
                                status
                                title { romaji english native }
                                coverImage { extraLarge large medium }
                                averageScore
                            }
                        }
                    }
                }
            }
        """
    }
}
}id: Int!) {
                Media(id: ${'
            query MangaCatalogDetails(${'$'}id: Int!) {
                Media(id: ${'$'}id, type: MANGA) {
                    id
                    idMal
                    type
                    format
                    countryOfOrigin
                    status
                    title { romaji english native }
                    description(asHtml: false)
                    coverImage { extraLarge large medium }
                    bannerImage
                    startDate { year month day }
                    endDate { year month day }
                    averageScore
                    popularity
                    favourites
                    chapters
                    volumes
                    genres
                    tags {
                        id
                        name
                        rank
                        isMediaSpoiler
                        isGeneralSpoiler
                        isAdult
                        category
                    }
                    staff(page: 1, perPage: 25) {
                        edges {
                            role
                            node { id name { full } }
                        }
                    }
                }
            }
        """

        private val RELATED_QUERY = """
            query MangaRelatedWorks(${'$'}id: Int!) {
                Media(id: ${'$'}id, type: MANGA) {
                    relations {
                        edges {
                            relationType(version: 3)
                            node {
                                id
                                idMal
                                type
                                format
                                countryOfOrigin
                                status
                                title { romaji english native }
                                coverImage { extraLarge large medium }
                                averageScore
                            }
                        }
                    }
                }
            }
        """

        private val RECOMMENDATIONS_QUERY = """
            query MangaRecommendations(${'$'}id: Int!) {
                Media(id: ${'$'}id, type: MANGA) {
                    recommendations(sort: RATING_DESC, page: 1, perPage: 25) {
                        nodes {
                            rating
                            mediaRecommendation {
                                id
                                idMal
                                type
                                format
                                countryOfOrigin
                                status
                                title { romaji english native }
                                coverImage { extraLarge large medium }
                                averageScore
                            }
                        }
                    }
                }
            }
        """
    }
}
}countryOfOrigins: [CountryCode]
            ) {
                Page(page: ${'$'}page, perPage: ${'$'}perPage) {
                    pageInfo { currentPage hasNextPage }
                    media(
                        type: MANGA,
                        search: ${'$'}search,
                        sort: ${'$'}sort,
                        genre_in: ${'$'}genres,
                        status: ${'$'}status,
                        format: ${'$'}format,
                        countryOfOrigin: ${'$'}countryOfOrigin
                    ) {
                        id
                        idMal
                        type
                        format
                        countryOfOrigin
                        status
                        title { romaji english native }
                        coverImage { extraLarge large medium }
                        startDate { year month day }
                        endDate { year month day }
                        averageScore
                        popularity
                        favourites
                        chapters
                        volumes
                        genres
                        tags {
                            id
                            name
                            rank
                            isMediaSpoiler
                            isGeneralSpoiler
                            isAdult
                            category
                        }
                    }
                }
            }
        """

        private val DETAIL_QUERY = """
            query MangaCatalogDetails(${'$'}id: Int!) {
                Media(id: ${'$'}id, type: MANGA) {
                    id
                    idMal
                    type
                    format
                    countryOfOrigin
                    status
                    title { romaji english native }
                    description(asHtml: false)
                    coverImage { extraLarge large medium }
                    bannerImage
                    startDate { year month day }
                    endDate { year month day }
                    averageScore
                    popularity
                    favourites
                    chapters
                    volumes
                    genres
                    tags {
                        id
                        name
                        rank
                        isMediaSpoiler
                        isGeneralSpoiler
                        isAdult
                        category
                    }
                    staff(page: 1, perPage: 25) {
                        edges {
                            role
                            node { id name { full } }
                        }
                    }
                }
            }
        """

        private val RELATED_QUERY = """
            query MangaRelatedWorks(${'$'}id: Int!) {
                Media(id: ${'$'}id, type: MANGA) {
                    relations {
                        edges {
                            relationType(version: 3)
                            node {
                                id
                                idMal
                                type
                                format
                                countryOfOrigin
                                status
                                title { romaji english native }
                                coverImage { extraLarge large medium }
                                averageScore
                            }
                        }
                    }
                }
            }
        """

        private val RECOMMENDATIONS_QUERY = """
            query MangaRecommendations(${'$'}id: Int!) {
                Media(id: ${'$'}id, type: MANGA) {
                    recommendations(sort: RATING_DESC, page: 1, perPage: 25) {
                        nodes {
                            rating
                            mediaRecommendation {
                                id
                                idMal
                                type
                                format
                                countryOfOrigin
                                status
                                title { romaji english native }
                                coverImage { extraLarge large medium }
                                averageScore
                            }
                        }
                    }
                }
            }
        """
    }
}
}countryOfOrigins
                    ) {
                        id
                        idMal
                        type
                        format
                        countryOfOrigin
                        status
                        title { romaji english native }
                        coverImage { extraLarge large medium }
                        startDate { year month day }
                        endDate { year month day }
                        averageScore
                        popularity
                        favourites
                        chapters
                        volumes
                        genres
                        tags {
                            id
                            name
                            rank
                            isMediaSpoiler
                            isGeneralSpoiler
                            isAdult
                            category
                        }
                    }
                }
            }
        """

        private val DETAIL_QUERY = """
            query MangaCatalogDetails(${'$'}id: Int!) {
                Media(id: ${'$'}id, type: MANGA) {
                    id
                    idMal
                    type
                    format
                    countryOfOrigin
                    status
                    title { romaji english native }
                    description(asHtml: false)
                    coverImage { extraLarge large medium }
                    bannerImage
                    startDate { year month day }
                    endDate { year month day }
                    averageScore
                    popularity
                    favourites
                    chapters
                    volumes
                    genres
                    tags {
                        id
                        name
                        rank
                        isMediaSpoiler
                        isGeneralSpoiler
                        isAdult
                        category
                    }
                    staff(page: 1, perPage: 25) {
                        edges {
                            role
                            node { id name { full } }
                        }
                    }
                }
            }
        """

        private val RELATED_QUERY = """
            query MangaRelatedWorks(${'$'}id: Int!) {
                Media(id: ${'$'}id, type: MANGA) {
                    relations {
                        edges {
                            relationType(version: 3)
                            node {
                                id
                                idMal
                                type
                                format
                                countryOfOrigin
                                status
                                title { romaji english native }
                                coverImage { extraLarge large medium }
                                averageScore
                            }
                        }
                    }
                }
            }
        """

        private val RECOMMENDATIONS_QUERY = """
            query MangaRecommendations(${'$'}id: Int!) {
                Media(id: ${'$'}id, type: MANGA) {
                    recommendations(sort: RATING_DESC, page: 1, perPage: 25) {
                        nodes {
                            rating
                            mediaRecommendation {
                                id
                                idMal
                                type
                                format
                                countryOfOrigin
                                status
                                title { romaji english native }
                                coverImage { extraLarge large medium }
                                averageScore
                            }
                        }
                    }
                }
            }
        """
    }
}
}countryOfOrigins: [CountryCode]
            ) {
                Page(page: ${'$'}page, perPage: ${'$'}perPage) {
                    pageInfo { currentPage hasNextPage }
                    media(
                        type: MANGA,
                        search: ${'$'}search,
                        sort: ${'$'}sort,
                        genre_in: ${'$'}genres,
                        status: ${'$'}status,
                        format: ${'$'}format,
                        countryOfOrigin: ${'$'}countryOfOrigin
                    ) {
                        id
                        idMal
                        type
                        format
                        countryOfOrigin
                        status
                        title { romaji english native }
                        coverImage { extraLarge large medium }
                        startDate { year month day }
                        endDate { year month day }
                        averageScore
                        popularity
                        favourites
                        chapters
                        volumes
                        genres
                        tags {
                            id
                            name
                            rank
                            isMediaSpoiler
                            isGeneralSpoiler
                            isAdult
                            category
                        }
                    }
                }
            }
        """

        private val DETAIL_QUERY = """
            query MangaCatalogDetails(${'$'}id: Int!) {
                Media(id: ${'$'}id, type: MANGA) {
                    id
                    idMal
                    type
                    format
                    countryOfOrigin
                    status
                    title { romaji english native }
                    description(asHtml: false)
                    coverImage { extraLarge large medium }
                    bannerImage
                    startDate { year month day }
                    endDate { year month day }
                    averageScore
                    popularity
                    favourites
                    chapters
                    volumes
                    genres
                    tags {
                        id
                        name
                        rank
                        isMediaSpoiler
                        isGeneralSpoiler
                        isAdult
                        category
                    }
                    staff(page: 1, perPage: 25) {
                        edges {
                            role
                            node { id name { full } }
                        }
                    }
                }
            }
        """

        private val RELATED_QUERY = """
            query MangaRelatedWorks(${'$'}id: Int!) {
                Media(id: ${'$'}id, type: MANGA) {
                    relations {
                        edges {
                            relationType(version: 3)
                            node {
                                id
                                idMal
                                type
                                format
                                countryOfOrigin
                                status
                                title { romaji english native }
                                coverImage { extraLarge large medium }
                                averageScore
                            }
                        }
                    }
                }
            }
        """

        private val RECOMMENDATIONS_QUERY = """
            query MangaRecommendations(${'$'}id: Int!) {
                Media(id: ${'$'}id, type: MANGA) {
                    recommendations(sort: RATING_DESC, page: 1, perPage: 25) {
                        nodes {
                            rating
                            mediaRecommendation {
                                id
                                idMal
                                type
                                format
                                countryOfOrigin
                                status
                                title { romaji english native }
                                coverImage { extraLarge large medium }
                                averageScore
                            }
                        }
                    }
                }
            }
        """
    }
}
}id, type: MANGA) {
                    averageScore
                }
            }
        """

        private val DETAIL_QUERY = """
            query MangaCatalogDetails(${'$'}id: Int!) {
                Media(id: ${'$'}id, type: MANGA) {
                    id
                    idMal
                    type
                    format
                    countryOfOrigin
                    status
                    title { romaji english native }
                    description(asHtml: false)
                    coverImage { extraLarge large medium }
                    bannerImage
                    startDate { year month day }
                    endDate { year month day }
                    averageScore
                    popularity
                    favourites
                    chapters
                    volumes
                    genres
                    tags {
                        id
                        name
                        rank
                        isMediaSpoiler
                        isGeneralSpoiler
                        isAdult
                        category
                    }
                    staff(page: 1, perPage: 25) {
                        edges {
                            role
                            node { id name { full } }
                        }
                    }
                }
            }
        """

        private val RELATED_QUERY = """
            query MangaRelatedWorks(${'$'}id: Int!) {
                Media(id: ${'$'}id, type: MANGA) {
                    relations {
                        edges {
                            relationType(version: 3)
                            node {
                                id
                                idMal
                                type
                                format
                                countryOfOrigin
                                status
                                title { romaji english native }
                                coverImage { extraLarge large medium }
                                averageScore
                            }
                        }
                    }
                }
            }
        """

        private val RECOMMENDATIONS_QUERY = """
            query MangaRecommendations(${'$'}id: Int!) {
                Media(id: ${'$'}id, type: MANGA) {
                    recommendations(sort: RATING_DESC, page: 1, perPage: 25) {
                        nodes {
                            rating
                            mediaRecommendation {
                                id
                                idMal
                                type
                                format
                                countryOfOrigin
                                status
                                title { romaji english native }
                                coverImage { extraLarge large medium }
                                averageScore
                            }
                        }
                    }
                }
            }
        """
    }
}
}countryOfOrigins: [CountryCode]
            ) {
                Page(page: ${'$'}page, perPage: ${'$'}perPage) {
                    pageInfo { currentPage hasNextPage }
                    media(
                        type: MANGA,
                        search: ${'$'}search,
                        sort: ${'$'}sort,
                        genre_in: ${'$'}genres,
                        status: ${'$'}status,
                        format: ${'$'}format,
                        countryOfOrigin: ${'$'}countryOfOrigin
                    ) {
                        id
                        idMal
                        type
                        format
                        countryOfOrigin
                        status
                        title { romaji english native }
                        coverImage { extraLarge large medium }
                        startDate { year month day }
                        endDate { year month day }
                        averageScore
                        popularity
                        favourites
                        chapters
                        volumes
                        genres
                        tags {
                            id
                            name
                            rank
                            isMediaSpoiler
                            isGeneralSpoiler
                            isAdult
                            category
                        }
                    }
                }
            }
        """

        private val DETAIL_QUERY = """
            query MangaCatalogDetails(${'$'}id: Int!) {
                Media(id: ${'$'}id, type: MANGA) {
                    id
                    idMal
                    type
                    format
                    countryOfOrigin
                    status
                    title { romaji english native }
                    description(asHtml: false)
                    coverImage { extraLarge large medium }
                    bannerImage
                    startDate { year month day }
                    endDate { year month day }
                    averageScore
                    popularity
                    favourites
                    chapters
                    volumes
                    genres
                    tags {
                        id
                        name
                        rank
                        isMediaSpoiler
                        isGeneralSpoiler
                        isAdult
                        category
                    }
                    staff(page: 1, perPage: 25) {
                        edges {
                            role
                            node { id name { full } }
                        }
                    }
                }
            }
        """

        private val RELATED_QUERY = """
            query MangaRelatedWorks(${'$'}id: Int!) {
                Media(id: ${'$'}id, type: MANGA) {
                    relations {
                        edges {
                            relationType(version: 3)
                            node {
                                id
                                idMal
                                type
                                format
                                countryOfOrigin
                                status
                                title { romaji english native }
                                coverImage { extraLarge large medium }
                                averageScore
                            }
                        }
                    }
                }
            }
        """

        private val RECOMMENDATIONS_QUERY = """
            query MangaRecommendations(${'$'}id: Int!) {
                Media(id: ${'$'}id, type: MANGA) {
                    recommendations(sort: RATING_DESC, page: 1, perPage: 25) {
                        nodes {
                            rating
                            mediaRecommendation {
                                id
                                idMal
                                type
                                format
                                countryOfOrigin
                                status
                                title { romaji english native }
                                coverImage { extraLarge large medium }
                                averageScore
                            }
                        }
                    }
                }
            }
        """
    }
}
}countryOfOrigins
                    ) {
                        id
                        idMal
                        type
                        format
                        countryOfOrigin
                        status
                        title { romaji english native }
                        coverImage { extraLarge large medium }
                        startDate { year month day }
                        endDate { year month day }
                        averageScore
                        popularity
                        favourites
                        chapters
                        volumes
                        genres
                        tags {
                            id
                            name
                            rank
                            isMediaSpoiler
                            isGeneralSpoiler
                            isAdult
                            category
                        }
                    }
                }
            }
        """

        private val DETAIL_QUERY = """
            query MangaCatalogDetails(${'$'}id: Int!) {
                Media(id: ${'$'}id, type: MANGA) {
                    id
                    idMal
                    type
                    format
                    countryOfOrigin
                    status
                    title { romaji english native }
                    description(asHtml: false)
                    coverImage { extraLarge large medium }
                    bannerImage
                    startDate { year month day }
                    endDate { year month day }
                    averageScore
                    popularity
                    favourites
                    chapters
                    volumes
                    genres
                    tags {
                        id
                        name
                        rank
                        isMediaSpoiler
                        isGeneralSpoiler
                        isAdult
                        category
                    }
                    staff(page: 1, perPage: 25) {
                        edges {
                            role
                            node { id name { full } }
                        }
                    }
                }
            }
        """

        private val RELATED_QUERY = """
            query MangaRelatedWorks(${'$'}id: Int!) {
                Media(id: ${'$'}id, type: MANGA) {
                    relations {
                        edges {
                            relationType(version: 3)
                            node {
                                id
                                idMal
                                type
                                format
                                countryOfOrigin
                                status
                                title { romaji english native }
                                coverImage { extraLarge large medium }
                                averageScore
                            }
                        }
                    }
                }
            }
        """

        private val RECOMMENDATIONS_QUERY = """
            query MangaRecommendations(${'$'}id: Int!) {
                Media(id: ${'$'}id, type: MANGA) {
                    recommendations(sort: RATING_DESC, page: 1, perPage: 25) {
                        nodes {
                            rating
                            mediaRecommendation {
                                id
                                idMal
                                type
                                format
                                countryOfOrigin
                                status
                                title { romaji english native }
                                coverImage { extraLarge large medium }
                                averageScore
                            }
                        }
                    }
                }
            }
        """
    }
}
}countryOfOrigins: [CountryCode]
            ) {
                Page(page: ${'$'}page, perPage: ${'$'}perPage) {
                    pageInfo { currentPage hasNextPage }
                    media(
                        type: MANGA,
                        search: ${'$'}search,
                        sort: ${'$'}sort,
                        genre_in: ${'$'}genres,
                        status: ${'$'}status,
                        format: ${'$'}format,
                        countryOfOrigin: ${'$'}countryOfOrigin
                    ) {
                        id
                        idMal
                        type
                        format
                        countryOfOrigin
                        status
                        title { romaji english native }
                        coverImage { extraLarge large medium }
                        startDate { year month day }
                        endDate { year month day }
                        averageScore
                        popularity
                        favourites
                        chapters
                        volumes
                        genres
                        tags {
                            id
                            name
                            rank
                            isMediaSpoiler
                            isGeneralSpoiler
                            isAdult
                            category
                        }
                    }
                }
            }
        """

        private val DETAIL_QUERY = """
            query MangaCatalogDetails(${'$'}id: Int!) {
                Media(id: ${'$'}id, type: MANGA) {
                    id
                    idMal
                    type
                    format
                    countryOfOrigin
                    status
                    title { romaji english native }
                    description(asHtml: false)
                    coverImage { extraLarge large medium }
                    bannerImage
                    startDate { year month day }
                    endDate { year month day }
                    averageScore
                    popularity
                    favourites
                    chapters
                    volumes
                    genres
                    tags {
                        id
                        name
                        rank
                        isMediaSpoiler
                        isGeneralSpoiler
                        isAdult
                        category
                    }
                    staff(page: 1, perPage: 25) {
                        edges {
                            role
                            node { id name { full } }
                        }
                    }
                }
            }
        """

        private val RELATED_QUERY = """
            query MangaRelatedWorks(${'$'}id: Int!) {
                Media(id: ${'$'}id, type: MANGA) {
                    relations {
                        edges {
                            relationType(version: 3)
                            node {
                                id
                                idMal
                                type
                                format
                                countryOfOrigin
                                status
                                title { romaji english native }
                                coverImage { extraLarge large medium }
                                averageScore
                            }
                        }
                    }
                }
            }
        """

        private val RECOMMENDATIONS_QUERY = """
            query MangaRecommendations(${'$'}id: Int!) {
                Media(id: ${'$'}id, type: MANGA) {
                    recommendations(sort: RATING_DESC, page: 1, perPage: 25) {
                        nodes {
                            rating
                            mediaRecommendation {
                                id
                                idMal
                                type
                                format
                                countryOfOrigin
                                status
                                title { romaji english native }
                                coverImage { extraLarge large medium }
                                averageScore
                            }
                        }
                    }
                }
            }
        """
    }
}
