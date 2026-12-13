package eu.kanade.tachiyomi.data.track.mangaupdates

import eu.kanade.tachiyomi.data.database.models.Track
import eu.kanade.tachiyomi.data.track.mangaupdates.MangaUpdates.Companion.READING_LIST
import eu.kanade.tachiyomi.data.track.mangaupdates.MangaUpdates.Companion.WISH_LIST
import eu.kanade.tachiyomi.data.track.mangaupdates.dto.MUAuthorDetail
import eu.kanade.tachiyomi.data.track.mangaupdates.dto.MUContext
import eu.kanade.tachiyomi.data.track.mangaupdates.dto.MUCurrentUser
import eu.kanade.tachiyomi.data.track.mangaupdates.dto.MUListItem
import eu.kanade.tachiyomi.data.track.mangaupdates.dto.MULoginResponse
import eu.kanade.tachiyomi.data.track.mangaupdates.dto.MURating
import eu.kanade.tachiyomi.data.track.mangaupdates.dto.MURecord
import eu.kanade.tachiyomi.data.track.mangaupdates.dto.MUSearchResult
import eu.kanade.tachiyomi.data.track.mangaupdates.dto.MUUserList
import eu.kanade.tachiyomi.data.track.mangaupdates.dto.MUUserListSearchResponse
import eu.kanade.tachiyomi.data.track.mangaupdates.dto.MUUserListSearchResult
import eu.kanade.tachiyomi.data.track.model.TrackSearch
import eu.kanade.tachiyomi.network.DELETE
import eu.kanade.tachiyomi.network.GET
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.network.PUT
import eu.kanade.tachiyomi.network.await
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.network.parseAs
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.domain.tsuzuki.integration.CatalogCreatorAliasEvidence
import tachiyomi.domain.tsuzuki.integration.CreatorCreditRole
import uy.kohesive.injekt.injectLazy
import tachiyomi.domain.track.model.Track as DomainTrack

class MangaUpdatesApi(
    private val trackerId: Long,
    private val client: OkHttpClient,
    interceptor: MangaUpdatesInterceptor,
) : MangaUpdatesUserLibraryApi {
    private val json: Json by injectLazy()

    private val authClient by lazy {
        client.newBuilder()
            .addInterceptor(interceptor)
            .build()
    }

    override suspend fun getUserLibrary(): MangaUpdatesUserLibrarySnapshot {
        return withIOContext {
            val lists = getUserLists()
            val detailsById = mutableMapOf<Long, TrackSearch?>()
            val entries = mutableListOf<MangaUpdatesUserListEntry>()

            for (list in lists) {
                for (result in getUserListEntries(list.listId)) {
                    val manga = if (result.seriesId in detailsById) {
                        detailsById[result.seriesId]
                    } else {
                        getSeriesDetails(result.seriesId)
                            ?.toTrackSearch(trackerId)
                            .also { detailsById[result.seriesId] = it }
                    } ?: continue

                    val membership = result.metadata.userList
                    entries += MangaUpdatesUserListEntry(
                        manga = manga,
                        listId = list.listId,
                        progress = (
                            membership?.status?.chapter
                                ?: result.chapter
                                ?: 0
                            ).toDouble(),
                        score = result.metadata.userRating ?: 0.0,
                        addedAt = membership?.timeAdded?.asRfc3339,
                    )
                }
            }

            MangaUpdatesUserLibrarySnapshot(
                lists = lists.map { list ->
                    MangaUpdatesUserList(
                        id = list.listId,
                        title = list.title,
                        type = list.type,
                        custom = list.custom,
                    )
                },
                entries = entries,
            )
        }
    }

    private suspend fun getUserLists(): List<MUUserList> {
        return with(json) {
            authClient.newCall(GET("$BASE_URL/v1/lists"))
                .awaitSuccess()
                .parseAs()
        }
    }

    private suspend fun getUserListEntries(listId: Long): List<MUUserListSearchResult> {
        val entries = mutableListOf<MUUserListSearchResult>()
        var requestedPage: Int? = null

        while (true) {
            val body = buildJsonObject {
                requestedPage?.let { put("page", it) }
                put("perpage", USER_LIST_PAGE_SIZE)
            }
            val response = with(json) {
                authClient.newCall(
                    POST(
                        url = "$BASE_URL/v1/lists/$listId/search",
                        body = body.toString().toRequestBody(CONTENT_TYPE),
                    ),
                )
                    .awaitSuccess()
                    .parseAs<MUUserListSearchResponse>()
            }

            entries += response.results
            val responsePageSize = response.perPage
                .takeIf { it > 0 }
                ?: USER_LIST_PAGE_SIZE
            if (
                !shouldFetchNextUserListPage(
                    totalHits = response.totalHits,
                    accumulatedCount = entries.size,
                    resultCount = response.results.size,
                    responsePageSize = responsePageSize,
                )
            ) {
                break
            }

            val nextPage = response.page + 1
            check(requestedPage == null || nextPage > requestedPage) {
                "MangaUpdates list pagination did not advance for list $listId"
            }
            requestedPage = nextPage
        }

        return entries
    }

    suspend fun getSeriesListItem(track: Track): Pair<MUListItem, MURating?> {
        val listItem = with(json) {
            authClient.newCall(GET("$BASE_URL/v1/lists/series/${track.remote_id}"))
                .awaitSuccess()
                .parseAs<MUListItem>()
        }

        val rating = getSeriesRating(track)

        return listItem to rating
    }

    suspend fun addSeriesToList(track: Track, hasReadChapters: Boolean) {
        val status = if (hasReadChapters) READING_LIST else WISH_LIST
        val body = buildJsonArray {
            addJsonObject {
                putJsonObject("series") {
                    put("id", track.remote_id)
                }
                put("list_id", status)
            }
        }
        authClient.newCall(
            POST(
                url = "$BASE_URL/v1/lists/series",
                body = body.toString().toRequestBody(CONTENT_TYPE),
            ),
        )
            .awaitSuccess()
            .let {
                if (it.code == 200) {
                    track.status = status
                    track.last_chapter_read = 1.0
                }
            }
    }

    suspend fun updateSeriesListItem(track: Track) {
        val body = buildJsonArray {
            addJsonObject {
                putJsonObject("series") {
                    put("id", track.remote_id)
                }
                put("list_id", track.status)
                putJsonObject("status") {
                    put("chapter", track.last_chapter_read.toInt())
                }
            }
        }
        authClient.newCall(
            POST(
                url = "$BASE_URL/v1/lists/series/update",
                body = body.toString().toRequestBody(CONTENT_TYPE),
            ),
        )
            .awaitSuccess()

        updateSeriesRating(track)
    }

    suspend fun deleteSeriesFromList(track: DomainTrack) {
        val body = buildJsonArray {
            add(track.remoteId)
        }
        authClient.newCall(
            POST(
                url = "$BASE_URL/v1/lists/series/delete",
                body = body.toString().toRequestBody(CONTENT_TYPE),
            ),
        )
            .awaitSuccess()
    }

    private suspend fun getSeriesRating(track: Track): MURating? {
        return try {
            with(json) {
                authClient.newCall(GET("$BASE_URL/v1/series/${track.remote_id}/rating"))
                    .awaitSuccess()
                    .parseAs<MURating>()
            }
        } catch (_: Exception) {
            null
        }
    }

    private suspend fun updateSeriesRating(track: Track) {
        if (track.score < 0.0) return
        if (track.score != 0.0) {
            val body = buildJsonObject {
                put("rating", track.score)
            }
            authClient.newCall(
                PUT(
                    url = "$BASE_URL/v1/series/${track.remote_id}/rating",
                    body = body.toString().toRequestBody(CONTENT_TYPE),
                ),
            )
                .awaitSuccess()
        } else {
            authClient.newCall(
                DELETE(url = "$BASE_URL/v1/series/${track.remote_id}/rating"),
            )
                .awaitSuccess()
        }
    }

    suspend fun search(query: String): List<MURecord> {
        val body = buildJsonObject {
            put("search", query)
            put(
                "filter_types",
                buildJsonArray {
                    add("drama cd")
                    add("novel")
                },
            )
        }

        return with(json) {
            client.newCall(
                POST(
                    url = "$BASE_URL/v1/series/search",
                    body = body.toString().toRequestBody(CONTENT_TYPE),
                ),
            )
                .awaitSuccess()
                .parseAs<MUSearchResult>()
                .results
                .map { it.record }
        }
    }

    // A real page window, not a locally sliced first search response.
    suspend fun searchWindow(
        query: String,
        offset: Int,
        limit: Int,
        type: String?,
    ): MangaUpdatesSearchWindow {
        require(offset >= 0 && limit > 0)
        val requestedSize = 25
        suspend fun fetchPage(page: Int): MUSearchResult {
            val body = buildJsonObject {
                put("search", query)
                put("page", page)
                put("perpage", requestedSize)
                type?.let { put("type", buildJsonArray { add(it) }) }
                put(
                    "filter_types",
                    buildJsonArray {
                        add("drama cd")
                        add("novel")
                    },
                )
            }
            return with(json) {
                client.newCall(
                    POST(
                        url = "$BASE_URL/v1/series/search",
                        body = body.toString().toRequestBody(CONTENT_TYPE),
                    ),
                )
                    .awaitSuccess()
                    .parseAs<MUSearchResult>()
            }
        }

        val requestedPage = offset / requestedSize + 1
        val initial = fetchPage(requestedPage)
        val size = initial.perPage
        val total = initial.totalHits
        if (initial.page == requestedPage && total == 0 && initial.results.isEmpty()) {
            return MangaUpdatesSearchWindow(emptyList(), 0)
        }
        check(initial.page == requestedPage && size in 1..100 && total >= 0) {
            "MU_SEARCH_CONTRACT|reason=FIRST_GEOMETRY|page=${initial.page}|size=$size|total=$total|rows=${initial.results.size}"
        }
        val items = mutableListOf<TrackSearch>()
        val seenIds = mutableSetOf<Long>()
        fun validate(response: MUSearchResult, page: Int): List<TrackSearch> {
            check(response.page == page && response.perPage == size && response.totalHits == total) {
                "MU_SEARCH_CONTRACT|reason=PAGE_GEOMETRY|page=${response.page}|size=${response.perPage}" +
                    "|total=${response.totalHits}|rows=${response.results.size}"
            }
            val start = (page.toLong() - 1L) * size
            val expected = (total.toLong() - start).coerceIn(0L, size.toLong()).toInt()
            check(response.results.size == expected) {
                "MU_SEARCH_CONTRACT|reason=ROW_COUNT|page=$page|size=$size|total=$total|rows=${response.results.size}"
            }
            val mapped = response.results.map { it.record.toTrackSearch(trackerId) }
            check(mapped.all { it.remote_id > 0 && seenIds.add(it.remote_id) }) {
                "MU_SEARCH_CONTRACT|reason=INVALID_OR_REPEATED_ID|page=$page|size=$size|total=$total|rows=${mapped.size}"
            }
            return mapped
        }

        var page = offset / size + 1
        var skip = offset % size
        if (offset >= total) {
            validate(initial, requestedPage)
            return MangaUpdatesSearchWindow(emptyList(), total)
        }
        while (items.size < limit) {
            val response = if (page == requestedPage) initial else fetchPage(page)
            val mapped = validate(response, page)
            items += mapped.drop(skip).take(limit - items.size)
            if ((page.toLong() - 1L) * size + mapped.size >= total) break
            skip = 0
            page++
        }
        return MangaUpdatesSearchWindow(items, total)
    }

    suspend fun discover(
        orderBy: String,
        offset: Int,
        limit: Int,
    ): List<MURecord> {
        if (limit <= 0) return emptyList()

        val requested = offset.coerceAtLeast(0) + limit
        val body = buildJsonObject {
            put("orderby", orderBy)
            put("perpage", requested)
            put("include_rank_metadata", true)
            put(
                "filter_types",
                buildJsonArray {
                    add("drama cd")
                    add("novel")
                },
            )
        }

        return with(json) {
            client.newCall(
                POST(
                    url = "$BASE_URL/v1/series/search",
                    body = body.toString().toRequestBody(CONTENT_TYPE),
                ),
            )
                .awaitSuccess()
                .parseAs<MUSearchResult>()
                .results
                .map { it.record }
                .drop(offset.coerceAtLeast(0))
                .take(limit)
        }
    }

    suspend fun lookupGenres(): List<Pair<String, String>> {
        val element = with(json) {
            client.newCall(GET("$BASE_URL/v1/genres"))
                .awaitSuccess()
                .parseAs<JsonElement>()
        }
        return element.lookupPairs(
            labelKeys = listOf("genre", "name", "label", "title"),
            valueKeys = listOf("genre", "slug", "name", "id"),
        )
    }

    suspend fun lookupCategories(query: String): List<Pair<String, String>> {
        val normalized = query.trim()
        if (normalized.isEmpty()) return emptyList()
        val body = buildJsonObject {
            put("search", normalized)
        }
        val element = with(json) {
            client.newCall(
                POST(
                    url = "$BASE_URL/v1/categories/search",
                    body = body.toString().toRequestBody(CONTENT_TYPE),
                ),
            )
                .awaitSuccess()
                .parseAs<JsonElement>()
        }
        return element.lookupPairs(
            labelKeys = listOf("category", "name", "label", "title"),
            valueKeys = listOf("category", "name", "slug", "id"),
        )
    }

    suspend fun collectionSearch(
        query: MangaUpdatesCollectionQuery,
        trackerId: Long,
    ): MangaUpdatesCollectionPage {
        val body = buildJsonObject {
            query.search?.takeIf(String::isNotBlank)?.let { put("search", it) }
            query.licensed?.let { put("licensed", if (it) "yes" else "no") }
            query.type?.takeIf(String::isNotBlank)?.let { type ->
                put("type", buildJsonArray { add(type) })
            }
            query.category?.takeIf(String::isNotBlank)?.let { category ->
                put("category", buildJsonArray { add(category) })
            }
            query.releaseFilter?.takeIf(String::isNotBlank)?.let { put("filter", it) }
            query.genre?.takeIf(String::isNotBlank)?.let { genre ->
                put("genre", buildJsonArray { add(genre) })
            }
            query.excludeGenre?.takeIf(String::isNotBlank)?.let { genre ->
                put("exclude_genre", buildJsonArray { add(genre) })
            }
            put("orderby", query.orderBy)
            put("page", query.page)
            put("perpage", query.perPage)
            put("include_rank_metadata", true)
            put(
                "filter_types",
                buildJsonArray {
                    add("drama cd")
                },
            )
        }

        val response = with(json) {
            client.newCall(
                POST(
                    url = "$BASE_URL/v1/series/search",
                    body = body.toString().toRequestBody(CONTENT_TYPE),
                ),
            )
                .awaitSuccess()
                .parseAs<MUSearchResult>()
        }

        return MangaUpdatesCollectionPage(
            items = response.results.map { it.record.toTrackSearch(trackerId) },
            page = response.page.takeIf { it > 0 } ?: query.page,
            perPage = response.perPage.takeIf { it > 0 } ?: query.perPage,
            totalHits = response.totalHits.coerceAtLeast(response.results.size),
        )
    }

    suspend fun getSeriesDetails(id: Long): MURecord? {
        return withIOContext {
            val url = "$BASE_URL/v1/series/$id"

            with(json) {
                val response = client.newCall(GET(url))
                    .await()

                response.use {
                    if (it.code == 404) {
                        null
                    } else {
                        check(it.isSuccessful) { "MangaUpdates details HTTP ${it.code}" }
                        it.parseAs<MURecord>().also { record ->
                            check(record.seriesId == id) { "MangaUpdates returned a different series ID" }
                        }
                    }
                }
            }
        }
    }

    /**
     * Follow only creator IDs actually linked by the exact work detail.
     * Never search for a person by a similar name or use another work's credits.
     */
    suspend fun getVerifiedCreatorAliases(workId: Long): List<CatalogCreatorAliasEvidence> = withIOContext {
        require(workId > 0)
        val series = with(json) {
            client.newCall(GET("$BASE_URL/v1/series/$workId"))
                .awaitSuccess()
                .parseAs<MURecord>()
        }
        check(series.seriesId == workId)
        val credits = series.authors.filter {
            it.authorId != null && it.authorId > 0 && it.type in setOf("Author", "Artist") &&
                it.name.isNotBlank() && it.name.length <= 128
        }
        val ids = credits.mapNotNull { it.authorId }.distinct()
        if (ids.size > 8 || credits.size > 32) return@withIOContext emptyList()
        val people = mutableMapOf<Long, MUAuthorDetail>()
        for (id in ids) {
            val person = try {
                with(json) {
                    client.newCall(GET("$BASE_URL/v1/authors/$id"))
                        .awaitSuccess()
                        .parseAs<MUAuthorDetail>()
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // An unavailable author must not invalidate another verified
                // work-linked creator or manufacture an alias.
                continue
            }
            if (person.confirmsId(id)) people[id] = person
        }
        credits.mapNotNull { credit ->
            val id = requireNotNull(credit.authorId)
            val person = people[id] ?: return@mapNotNull null
            val aliases = person.associated.map { it.name.trim() }.filter(String::isNotBlank).distinct()
            val primary = person.name.trim()
            if (aliases.size > 32 || primary.isBlank() || primary.length > 128 ||
                aliases.any { it.length > 128 } ||
                (listOf(primary) + aliases).none { it.equals(credit.name.trim(), ignoreCase = true) }
            ) {
                return@mapNotNull null
            }
            CatalogCreatorAliasEvidence(
                workExternalId = workId.toString(),
                creatorExternalId = id.toString(),
                role = if (credit.type == "Author") CreatorCreditRole.AUTHOR else CreatorCreditRole.ARTIST,
                creditedName = credit.name,
                primaryName = primary,
                aliases = aliases,
            )
        }
    }

    suspend fun authenticate(username: String, password: String): MUContext {
        val body = buildJsonObject {
            put("username", username)
            put("password", password)
        }
        return with(json) {
            client.newCall(
                PUT(
                    url = "$BASE_URL/v1/account/login",
                    body = body.toString().toRequestBody(CONTENT_TYPE),
                ),
            )
                .awaitSuccess()
                .parseAs<MULoginResponse>()
                .context
        }
    }

    override suspend fun getAuthenticatedOwner(): String =
        getCurrentUser().userId?.takeIf { it > 0L }?.toString()
            ?: error("MangaUpdates account profile did not provide a verified user ID")

    suspend fun getCurrentUser(): MUCurrentUser {
        return with(json) {
            authClient.newCall(GET("$BASE_URL/v1/account/profile"))
                .awaitSuccess()
                .parseAs<MUCurrentUser>()
        }
    }

    private fun JsonElement.lookupPairs(
        labelKeys: List<String>,
        valueKeys: List<String>,
    ): List<Pair<String, String>> {
        val elements = when (this) {
            is JsonArray -> this
            is JsonObject -> values.firstOrNull { it is JsonArray } as? JsonArray ?: JsonArray(emptyList())
            else -> JsonArray(emptyList())
        }
        return elements.mapNotNull { entry ->
            when (entry) {
                is JsonPrimitive ->
                    entry.contentOrNull
                        ?.takeIf(String::isNotBlank)
                        ?.let { it to it }
                is JsonObject -> {
                    val label = labelKeys.asSequence()
                        .mapNotNull { key -> (entry[key] as? JsonPrimitive)?.contentOrNull }
                        .firstOrNull(String::isNotBlank)
                    val value = valueKeys.asSequence()
                        .mapNotNull { key -> (entry[key] as? JsonPrimitive)?.contentOrNull }
                        .firstOrNull(String::isNotBlank)
                    if (label != null && value != null) label to value else null
                }
                else -> null
            }
        }.distinctBy { it.second }
    }

    companion object {
        private const val BASE_URL = "https://api.mangaupdates.com"
        private const val USER_LIST_PAGE_SIZE = 100

        internal fun shouldFetchNextUserListPage(
            totalHits: Int,
            accumulatedCount: Int,
            resultCount: Int,
            responsePageSize: Int,
        ): Boolean {
            if (resultCount <= 0) return false
            if (totalHits > 0) return accumulatedCount < totalHits
            return responsePageSize > 0 && resultCount >= responsePageSize
        }

        private val CONTENT_TYPE = "application/json".toMediaType()
    }
}
