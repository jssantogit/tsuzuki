package tachiyomi.data.tsuzuki.kitsu

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonNull
import tachiyomi.data.tsuzuki.kitsu.client.KitsuClient
import tachiyomi.data.tsuzuki.kitsu.dto.KitsuMangaResource
import tachiyomi.data.tsuzuki.kitsu.dto.KitsuMappingResource
import tachiyomi.domain.tsuzuki.catalog.model.CatalogError
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemStatus
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPage
import tachiyomi.domain.tsuzuki.catalog.model.CatalogQuery
import tachiyomi.domain.tsuzuki.catalog.model.CatalogScore
import tachiyomi.domain.tsuzuki.catalog.model.CatalogSort
import tachiyomi.domain.tsuzuki.catalog.service.CatalogProvider
import tachiyomi.domain.tsuzuki.collections.capability.FilterOption
import tachiyomi.domain.tsuzuki.collections.query.QueryValue

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class KitsuCatalogProvider(
    private val client: KitsuClient,
) : CatalogProvider {

    override val providerId: String = "kitsu"
    override val displayName: String = "Kitsu"

    override suspend fun search(query: CatalogQuery): Result<CatalogPage> {
        val sortParam = when (query.sort) {
            CatalogSort.POPULARITY_DESC -> "-userCount"
            CatalogSort.POPULARITY_ASC -> "userCount"
            CatalogSort.RATING_DESC -> "-averageRating"
            CatalogSort.RATING_ASC -> "averageRating"
            CatalogSort.UPDATED_DESC -> "-updatedAt"
            CatalogSort.RELEVANCE -> null
        }
        val statusParam = when (query.status) {
            CatalogItemStatus.ONGOING -> "current"
            CatalogItemStatus.COMPLETED -> "finished"
            CatalogItemStatus.CANCELLED,
            CatalogItemStatus.ON_HIATUS,
            CatalogItemStatus.UNKNOWN,
            null,
            -> null
        }

        return client.searchManga(
            query = query.query,
            offset = query.offset,
            limit = query.limit,
            sort = sortParam,
            status = statusParam,
            genres = query.genres,
            subtype = query.format?.toKitsuSubtype(),
        ).mapCatalog { response ->
            val items = response.data.map { resource -> mapResourceToItem(resource, response.included) }
            val hasNext =
                response.links?.next != null ||
                    (response.meta?.count != null && query.offset + items.size < response.meta.count)
            CatalogPage(
                items = items,
                hasNextPage = hasNext,
                totalCount = response.meta?.count,
            )
        }
    }

    suspend fun lookupGenres(query: String?): Result<List<FilterOption>> =
        client.getGenres(query).map { response ->
            response.data
                .mapNotNull { genre ->
                    val value = genre.attributes.slug?.takeIf(String::isNotBlank)
                        ?: genre.attributes.name.takeIf(String::isNotBlank)
                        ?: return@mapNotNull null
                    FilterOption(
                        id = genre.id,
                        label = genre.attributes.name,
                        value = QueryValue.of(value),
                    )
                }
                .distinctBy(FilterOption::id)
                .sortedBy(FilterOption::label)
        }

    override suspend fun getTrending(offset: Int, limit: Int): Result<CatalogPage> {
        return client.getTrendingManga(limit).mapCatalog { response ->
            val items = response.data.map { resource -> mapResourceToItem(resource, response.included) }
            CatalogPage(
                items = items,
                hasNextPage = false,
                totalCount = items.size,
            )
        }
    }

    override suspend fun getPopular(offset: Int, limit: Int): Result<CatalogPage> {
        return client.getPopularManga(offset, limit).mapCatalog { response ->
            val items = response.data.map { resource -> mapResourceToItem(resource, response.included) }
            val hasNext =
                response.links?.next != null ||
                    (response.meta?.count != null && offset + items.size < response.meta.count)
            CatalogPage(
                items = items,
                hasNextPage = hasNext,
                totalCount = response.meta?.count,
            )
        }
    }

    override suspend fun getDetails(providerId: String): Result<CatalogItem> {
        return client.getMangaById(providerId).mapCatalog { response ->
            check(response.data.id == providerId) { "Kitsu returned a different manga ID" }
            mapResourceToItem(response.data, response.included)
        }
    }

    private fun mapResourceToItem(
        resource: KitsuMangaResource,
        included: List<KitsuMappingResource> = emptyList(),
    ): CatalogItem {
        check(resource.type == "manga" && resource.id.isNotBlank())
        val attr = resource.attributes
        val bestTitle = attr.canonicalTitle?.takeIf { it.isNotBlank() }
            ?: attr.titles?.en?.takeIf { it.isNotBlank() }
            ?: attr.titles?.enJp?.takeIf { it.isNotBlank() }
            ?: attr.titles?.jaJp?.takeIf { it.isNotBlank() }
            ?: attr.titles?.enUs?.takeIf { it.isNotBlank() }
            ?: attr.titles?.enGb?.takeIf { it.isNotBlank() }
            ?: attr.titles?.koKr?.takeIf { it.isNotBlank() }
            ?: attr.titles?.zhCn?.takeIf { it.isNotBlank() }
            ?: attr.titles?.zhTw?.takeIf { it.isNotBlank() }
            ?: attr.titles?.ptBr?.takeIf { it.isNotBlank() }
            ?: attr.titles?.ptPt?.takeIf { it.isNotBlank() }
            ?: attr.titles?.esEs?.takeIf { it.isNotBlank() }
            ?: attr.titles?.esLa?.takeIf { it.isNotBlank() }
            ?: "Unknown"

        val titlesMap = buildMap {
            attr.canonicalTitle?.takeIf { it.isNotBlank() }?.let { put("canonical", it) }
            attr.titles?.en?.takeIf { it.isNotBlank() }?.let { put("en", it) }
            attr.titles?.enJp?.takeIf { it.isNotBlank() }?.let { put("en_jp", it) }
            attr.titles?.jaJp?.takeIf { it.isNotBlank() }?.let { put("ja_jp", it) }
            attr.titles?.enUs?.takeIf { it.isNotBlank() }?.let { put("en_us", it) }
            attr.titles?.enGb?.takeIf { it.isNotBlank() }?.let { put("en_gb", it) }
            attr.titles?.koKr?.takeIf { it.isNotBlank() }?.let { put("ko_kr", it) }
            attr.titles?.zhCn?.takeIf { it.isNotBlank() }?.let { put("zh_cn", it) }
            attr.titles?.zhTw?.takeIf { it.isNotBlank() }?.let { put("zh_tw", it) }
            attr.titles?.ptBr?.takeIf { it.isNotBlank() }?.let { put("pt_br", it) }
            attr.titles?.ptPt?.takeIf { it.isNotBlank() }?.let { put("pt_pt", it) }
            attr.titles?.esEs?.takeIf { it.isNotBlank() }?.let { put("es_es", it) }
            attr.titles?.esLa?.takeIf { it.isNotBlank() }?.let { put("es_la", it) }
        }

        val mappedStatus = when (attr.status?.lowercase()) {
            "current" -> CatalogItemStatus.ONGOING
            "finished" -> CatalogItemStatus.COMPLETED
            "unreleased", "tba" -> CatalogItemStatus.UNKNOWN
            else -> CatalogItemStatus.UNKNOWN
        }

        val mappedFormat = when (attr.subtype?.lowercase()) {
            "manga" -> CatalogItemFormat.MANGA
            "novel" -> CatalogItemFormat.NOVEL
            "oneshot" -> CatalogItemFormat.ONE_SHOT
            "manhwa" -> CatalogItemFormat.MANHWA
            "manhua" -> CatalogItemFormat.MANHUA
            "doujin" -> CatalogItemFormat.DOUJIN
            else -> CatalogItemFormat.UNKNOWN
        }

        val score = attr.averageRating?.takeIf { it.isNotBlank() }?.toDoubleOrNull()?.let { rating ->
            CatalogScore(
                provider = providerId,
                value = rating,
                maxValue = 100.0,
                voteCount = attr.userCount,
            )
        }

        val cover = attr.posterImage?.let {
            it.original ?: it.large ?: it.medium ?: it.small
        }

        val banner = attr.coverImage?.let {
            it.original ?: it.large ?: it.small
        }

        val credits = publishedCreatorCredits(resource, included)
        return CatalogItem(
            provider = providerId,
            providerId = resource.id,
            title = bestTitle,
            titles = titlesMap,
            synopsis = attr.synopsis ?: attr.description,
            coverUrl = cover,
            bannerUrl = banner,
            status = mappedStatus,
            format = mappedFormat,
            score = score,
            externalIds = verifiedPublishedMappings(resource, included),
            authors = credits.first,
            artists = credits.second,
            genres = emptyList(),
            tags = emptyList(),
            popularity = attr.userCount?.toLong(),
            favorites = attr.favoritesCount?.toLong(),
            startDate = attr.startDate,
            endDate = attr.endDate,
            chapterCount = attr.chapterCount,
            volumeCount = attr.volumeCount,
        )
    }

    private fun publishedCreatorCredits(
        resource: KitsuMangaResource,
        included: List<KitsuMappingResource>,
    ): Pair<List<String>, List<String>> {
        val empty = emptyList<String>() to emptyList<String>()
        val relationships = listOf(resource.relationships.mangaStaff, resource.relationships.staff)
        if (relationships.any { it.links?.get("next")?.let { next -> next != JsonNull } == true }) return empty
        val legacy = resource.relationships.mangaStaff.data
        val modern = resource.relationships.staff.data
        val linked = legacy + modern
        if (linked.isEmpty() || linked.size > 32 ||
            legacy.any { it.type !in setOf("mangaStaff", "manga-staff") } ||
            modern.any { it.type !in setOf("mediaStaff", "mangaStaff", "manga-staff") }
        ) {
            return empty
        }
        val staffById = included.filter { it.type in setOf("mangaStaff", "manga-staff", "mediaStaff") }
            .groupBy { it.type to it.id }
        val peopleById = included.filter { it.type == "people" }.groupBy { it.id }
        val authors = linkedSetOf<String>()
        val artists = linkedSetOf<String>()
        for (staffId in linked.distinct()) {
            val staff = staffById[staffId.type to staffId.id]?.distinct()?.singleOrNull() ?: return empty
            val owners = listOfNotNull(staff.relationships.manga.data, staff.relationships.media.data)
            if (owners.any { it.type != "manga" || it.id != resource.id }) return empty
            val role = staff.attributes.role?.trim()?.lowercase() ?: return empty
            if (role !in setOf("story", "art", "story & art", "author", "artist")) continue
            val person = staff.relationships.person.data ?: return empty
            if (person.type != "people" || person.id.isBlank()) return empty
            val name = peopleById[person.id]?.distinct()?.singleOrNull()?.attributes?.name?.trim()
                ?.takeIf { it.isNotBlank() && it.length <= 128 } ?: return empty
            if (role == "story" || role == "story & art" || role == "author") authors += name
            if (role == "art" || role == "artist" || role == "story & art") artists += name
        }
        return authors.toList() to artists.toList()
    }

    private fun verifiedPublishedMappings(
        resource: KitsuMangaResource,
        included: List<KitsuMappingResource>,
    ): Map<String, String> {
        val mappings = resource.relationships.mappings
        // A partial relationship cannot establish that a provider mapping is unique.
        if (mappings.links?.get("next")?.let { it != JsonNull } == true) return emptyMap()
        val linked = mappings.data
            .filter { it.type == "mappings" }
            .map { it.id }
            .toSet()
        // A referenced resource omitted from the compound response could
        // contain a conflicting mapping. Keep the native item, not the bridge.
        val includedMappings = included.filter { it.type == "mappings" }.groupBy { it.id }
        if (linked.any { includedMappings[it]?.distinct()?.size != 1 }) return emptyMap()
        val identities = included.mapNotNull { mapping ->
            if (mapping.type != "mappings") return@mapNotNull null
            val provider = mapping.attributes.externalSite.toCatalogProviderKey() ?: return@mapNotNull null
            val item = mapping.relationships.item.data
            val sameItem = item?.let { it.type == "manga" && it.id == resource.id }
            // A contradictory explicit item backlink is never proof even if
            // the manga's relationship list mentions this mapping.
            if (sameItem == false || (mapping.id !in linked && sameItem != true)) {
                return@mapNotNull null
            }
            provider to mapping.attributes.externalId
        }
        return identities
            .groupBy({ it.first }, { it.second })
            .mapNotNull { (provider, rawIds) ->
                if (provider == "mangaupdates") {
                    // Kitsu mixes legacy decimal IDs and current base-36 site IDs.
                    // A digits-only mapping does not establish which namespace it
                    // belongs to. Do not promote it to a native API identity.
                    val normalized = rawIds.map { raw ->
                        raw.takeIf {
                            it.matches(Regex("[a-zA-Z0-9]{2,12}")) && it.any(Char::isLetter)
                        }?.lowercase()?.toLongOrNull(36)?.takeIf { it > 0L }?.toString()
                    }
                    if (normalized.any { it == null }) return@mapNotNull null
                    normalized.filterNotNull().distinct().singleOrNull()?.let { provider to it }
                } else {
                    if (rawIds.any { !it.matches(Regex("[1-9][0-9]*")) }) return@mapNotNull null
                    rawIds.distinct().singleOrNull()?.let { provider to it }
                }
            }
            .toMap()
    }

    private fun String.toCatalogProviderKey(): String? = when (trim().lowercase()) {
        "myanimelist/manga" -> "mal"
        "anilist/manga" -> "anilist"
        "mangaupdates" -> "mangaupdates"
        else -> null
    }

    private fun CatalogItemFormat.toKitsuSubtype(): String? = when (this) {
        CatalogItemFormat.MANGA -> "manga"
        CatalogItemFormat.NOVEL -> "novel"
        CatalogItemFormat.ONE_SHOT -> "oneshot"
        CatalogItemFormat.MANHWA -> "manhwa"
        CatalogItemFormat.MANHUA -> "manhua"
        CatalogItemFormat.DOUJIN -> "doujin"
        CatalogItemFormat.WEBTOON,
        CatalogItemFormat.UNKNOWN,
        -> null
    }

    private inline fun <T, R> Result<T>.mapCatalog(transform: (T) -> R): Result<R> {
        return fold(
            onSuccess = { value ->
                try {
                    Result.success(transform(value))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (e is CatalogError) {
                        Result.failure(e)
                    } else {
                        Result.failure(CatalogError.SerializationError(e))
                    }
                }
            },
            onFailure = { error ->
                if (error is CancellationException) throw error
                if (error is CatalogError) {
                    Result.failure(error)
                } else {
                    Result.failure(CatalogError.ProviderUnavailable(error.message ?: "Provider error", error))
                }
            },
        )
    }
}
