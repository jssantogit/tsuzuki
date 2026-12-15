package eu.kanade.tachiyomi.data.track.kitsu

import eu.kanade.tachiyomi.data.database.models.Track
import eu.kanade.tachiyomi.data.track.kitsu.dto.KitsuAccount
import eu.kanade.tachiyomi.data.track.kitsu.dto.KitsuAddMangaResult
import eu.kanade.tachiyomi.data.track.kitsu.dto.KitsuCurrentAccountResult
import eu.kanade.tachiyomi.data.track.kitsu.dto.KitsuDeleteMangaResult
import eu.kanade.tachiyomi.data.track.kitsu.dto.KitsuOAuth
import eu.kanade.tachiyomi.data.track.kitsu.dto.KitsuSearchByIdResult
import eu.kanade.tachiyomi.data.track.kitsu.dto.KitsuSearchByIdWithLibraryResult
import eu.kanade.tachiyomi.data.track.kitsu.dto.KitsuSearchBySlugResult
import eu.kanade.tachiyomi.data.track.kitsu.dto.KitsuSearchByTitleResult
import eu.kanade.tachiyomi.data.track.kitsu.dto.KitsuUpdateMangaResult
import eu.kanade.tachiyomi.data.track.model.TrackSearch
import eu.kanade.tachiyomi.network.POST
import eu.kanade.tachiyomi.network.await
import eu.kanade.tachiyomi.network.awaitSuccess
import eu.kanade.tachiyomi.network.jsonMime
import eu.kanade.tachiyomi.network.parseAs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import logcat.LogPriority
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.tsuzuki.catalog.model.areEquivalentCatalogCreatorSets
import uy.kohesive.injekt.injectLazy
import kotlin.time.Instant
import tachiyomi.domain.track.model.Track as DomainTrack

/**
 * Build the public-credit query with a literal server-side ID variable.
 * Construct the variable marker as a character so Kotlin never interpolates it.
 */
internal fun kitsuPublicCreatorCreditsQuery(): String {
    val idVariable = '\u0024'.toString() + "id"
    return listOf(
        "query Credits(" + idVariable + ": ID!) {",
        "  findMangaById(id: " + idVariable + ") {",
        "    id",
        "    subtype",
        "    titles { preferred }",
        "    staff(first: 32) {",
        "      nodes { role person { name } }",
        "      pageInfo { hasNextPage }",
        "    }",
        "  }",
        "}",
    ).joinToString("\n")
}

internal fun requireCompleteKitsuPublicCreatorCredits(
    id: String,
    credits: KitsuPublicMangaCredits,
): KitsuPublicMangaCredits {
    if (credits.id != id || credits.staff.pageInfo.hasNextPage || credits.staff.nodes.size > 32) {
        throw KitsuPublicCreatorFailure(KitsuPublicCreatorFailureKind.INCOMPLETE)
    }
    return credits
}

internal fun requireExactKitsuPublicCreatorWork(
    id: String,
    expectedTitle: String,
    credits: KitsuPublicMangaCredits,
): KitsuPublicMangaCredits {
    requireCompleteKitsuPublicCreatorCredits(id, credits)
    val preferredTitle = credits.titles?.preferred?.trim()
    if (!credits.subtype.equals("MANGA", ignoreCase = true) ||
        preferredTitle.isNullOrEmpty() ||
        !preferredTitle.equals(expectedTitle, ignoreCase = true)
    ) {
        throw KitsuPublicCreatorFailure(KitsuPublicCreatorFailureKind.INCOMPLETE)
    }
    return credits
}

internal fun KitsuPublicMangaCredits.hasStoryCredit(): Boolean =
    staff.nodes.any { node ->
        node.role.trim().lowercase() in setOf("story", "story & art", "author") &&
            node.person.name.trim().let { it.isNotBlank() && it.length <= 128 }
    }

internal fun KitsuPublicMangaCredits.hasArtistCredit(): Boolean =
    staff.nodes.any { node ->
        node.role.trim().lowercase() in setOf("art", "artist", "story & art") &&
            node.person.name.trim().let { it.isNotBlank() && it.length <= 128 }
    }

internal fun KitsuPublicMangaCredits.hasUsableCreatorCredit(): Boolean =
    hasStoryCredit() || hasArtistCredit()

private fun KitsuPublicMangaCredits.namesFor(roles: Set<String>): List<String> =
    staff.nodes.filter { it.role.trim().lowercase() in roles }
        .map { it.person.name.trim() }
        .filter { it.isNotBlank() && it.length <= 128 }
        .distinct()

/**
 * Combine role coverage only when both public endpoints identify the same exact
 * Kitsu manga and publish the same story/artist names wherever they overlap.
 * A mismatch is not resolved by preferring whichever endpoint looks complete.
 */
internal fun selectKitsuPublicCreatorCredits(
    graphql: KitsuPublicMangaCredits?,
    rest: KitsuPublicMangaCredits?,
): KitsuPublicMangaCredits? {
    if (graphql == null || rest == null) return graphql ?: rest
    val sameWork = graphql.id == rest.id &&
        graphql.subtype.equals(rest.subtype, ignoreCase = true) &&
        !graphql.staff.pageInfo.hasNextPage && !rest.staff.pageInfo.hasNextPage &&
        !graphql.titles?.preferred.isNullOrBlank() &&
        !rest.titles?.preferred.isNullOrBlank()
    if (!sameWork) return null

    val storyRoles = setOf("story", "story & art", "author")
    val artistRoles = setOf("art", "artist", "story & art")
    val graphStory = graphql.namesFor(storyRoles)
    val restStory = rest.namesFor(storyRoles)
    val graphArtist = graphql.namesFor(artistRoles)
    val restArtist = rest.namesFor(artistRoles)
    val conflict = (
        graphStory.isNotEmpty() && restStory.isNotEmpty() &&
            !areEquivalentCatalogCreatorSets(graphStory, restStory)
        ) || (
        graphArtist.isNotEmpty() && restArtist.isNotEmpty() &&
            !areEquivalentCatalogCreatorSets(graphArtist, restArtist)
        )
    if (conflict) return null

    val validRoles = storyRoles + artistRoles
    val combined = (graphql.staff.nodes + rest.staff.nodes)
        .filter { it.role.trim().lowercase() in validRoles }
        .distinctBy { node ->
            node.role.trim().lowercase() to node.person.name.trim().lowercase()
        }
    return graphql.copy(
        staff = graphql.staff.copy(
            nodes = combined,
            pageInfo = KitsuPublicStaffPageInfo(hasNextPage = false),
        ),
    )
}

/**
 * Bound each public creator endpoint independently. A slow GraphQL response must not
 * consume the entire fallback budget before REST gets a chance to supply missing roles.
 * Caller cancellation and explicit access/rate-limit stops remain non-recoverable.
 */
internal suspend fun fetchKitsuPublicCreatorCredits(
    graphql: suspend () -> KitsuPublicMangaCredits?,
    rest: suspend () -> KitsuPublicMangaCredits?,
    graphqlTimeoutMillis: Long = 1_000L,
    restTimeoutMillis: Long = 1_000L,
): KitsuPublicMangaCredits? {
    val graphqlCredits = try {
        withTimeoutOrNull(graphqlTimeoutMillis) { graphql() }
    } catch (error: CancellationException) {
        throw error
    } catch (error: KitsuPublicCreatorFailure) {
        if (error.kind == KitsuPublicCreatorFailureKind.ACCESS_STOP ||
            error.kind == KitsuPublicCreatorFailureKind.RATE_LIMITED
        ) {
            throw error
        }
        null
    } catch (_: Exception) {
        null
    }
    if (graphqlCredits?.hasStoryCredit() == true && graphqlCredits.hasArtistCredit()) return graphqlCredits

    val restCredits = try {
        withTimeoutOrNull(restTimeoutMillis) { rest() }
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        null
    }
    return selectKitsuPublicCreatorCredits(graphqlCredits, restCredits)
}

/**
 * Both include spellings belong to Kitsu's public JSON:API. Try the legacy
 * contract only after an explicit include rejection, never after an access
 * denial, rate limit, network error or structurally contradictory response.
 */
internal suspend fun fetchKitsuRestCreatorCredits(
    id: String,
    request: suspend (String) -> KitsuRestCreatorAttempt,
): KitsuPublicMangaCredits? {
    val modern = request("staff.person")
    val result = if (modern == KitsuRestCreatorAttempt.UnsupportedInclude) {
        request("mangaStaff.person")
    } else {
        modern
    }
    return (result as? KitsuRestCreatorAttempt.Document)?.value?.toPublicCredits(id)
}

internal sealed interface KitsuRestCreatorAttempt {
    data object UnsupportedInclude : KitsuRestCreatorAttempt
    data object Failed : KitsuRestCreatorAttempt
    data class Document(val value: KitsuRestCreatorDocument) : KitsuRestCreatorAttempt
}

internal fun shouldRetryKitsuPublicCreatorFailure(kind: KitsuPublicCreatorFailureKind): Boolean =
    kind == KitsuPublicCreatorFailureKind.TRANSIENT_FAILURE

internal fun shouldRetryKitsuPublicCreatorHttpStatus(code: Int): Boolean = code in 500..599

internal enum class KitsuPublicCreatorFailureKind {
    ACCESS_STOP,
    RATE_LIMITED,
    TRANSIENT_FAILURE,
    INCOMPLETE,
    FAILED,
}

/** Structured GraphQL rejection; deliberately excludes provider messages and payloads. */
internal class KitsuPublicCreatorFailure(
    val kind: KitsuPublicCreatorFailureKind,
) : Exception("Kitsu public creator request failed: ${kind.name}")

/**
 * Classify only structured GraphQL extensions. A message that happens to contain
 * words such as "403" is not sufficient evidence of an access refusal.
 */
internal fun classifyKitsuPublicCreatorErrors(
    errors: List<JsonObject>,
): KitsuPublicCreatorFailureKind {
    val extensions = errors.mapNotNull { it["extensions"] as? JsonObject }
    val codes = extensions.mapNotNull { extension ->
        (extension["code"] as? JsonPrimitive)?.contentOrNull?.trim()?.uppercase()
    }
    val statuses = extensions.flatMap { extension ->
        listOf("status", "statusCode", "status_code", "httpStatus", "http_status").mapNotNull { key ->
            val value = extension[key] as? JsonPrimitive ?: return@mapNotNull null
            value.intOrNull ?: value.contentOrNull?.toIntOrNull()
        }
    }
    val accessStopCodes = setOf(
        "FORBIDDEN",
        "UNAUTHENTICATED",
        "UNAUTHORIZED",
        "ACCESS_DENIED",
        "PERMISSION_DENIED",
        "AUTHENTICATION_REQUIRED",
    )
    val rateLimitCodes = setOf(
        "RATE_LIMITED",
        "RATE_LIMIT",
        "RATE_LIMIT_EXCEEDED",
        "TOO_MANY_REQUESTS",
        "THROTTLED",
    )
    return when {
        statuses.any { it == 401 || it == 403 } || codes.any(accessStopCodes::contains) ->
            KitsuPublicCreatorFailureKind.ACCESS_STOP
        statuses.any { it == 429 } || codes.any(rateLimitCodes::contains) ->
            KitsuPublicCreatorFailureKind.RATE_LIMITED
        statuses.any { it in 500..599 } -> KitsuPublicCreatorFailureKind.TRANSIENT_FAILURE
        else -> KitsuPublicCreatorFailureKind.FAILED
    }
}

internal fun KitsuPublicCreatorResponse.requireCreditsOrThrow(): KitsuPublicMangaCredits? {
    if (errors.isNotEmpty()) {
        throw KitsuPublicCreatorFailure(classifyKitsuPublicCreatorErrors(errors))
    }
    val root = data ?: throw KitsuPublicCreatorFailure(KitsuPublicCreatorFailureKind.INCOMPLETE)
    return root.findMangaById
}

/** Inspect errors before decoding potentially malformed partial data. */
internal fun Json.decodeKitsuPublicCreatorCredits(response: JsonObject): KitsuPublicMangaCredits? {
    val errors = response["errors"]
    if (errors != null) {
        val entries = errors as? JsonArray
            ?: throw KitsuPublicCreatorFailure(KitsuPublicCreatorFailureKind.INCOMPLETE)
        if (entries.isNotEmpty()) {
            val structured = entries.filterIsInstance<JsonObject>()
            val kind = classifyKitsuPublicCreatorErrors(structured)
            throw KitsuPublicCreatorFailure(
                if (structured.size != entries.size && kind == KitsuPublicCreatorFailureKind.FAILED) {
                    KitsuPublicCreatorFailureKind.INCOMPLETE
                } else {
                    kind
                },
            )
        }
    }
    val data = response["data"] as? JsonObject
        ?: throw KitsuPublicCreatorFailure(KitsuPublicCreatorFailureKind.INCOMPLETE)
    val manga = data["findMangaById"]
        ?: throw KitsuPublicCreatorFailure(KitsuPublicCreatorFailureKind.INCOMPLETE)
    if (manga == JsonNull) return null
    return try {
        decodeFromJsonElement<KitsuPublicMangaCredits>(manga)
    } catch (_: SerializationException) {
        throw KitsuPublicCreatorFailure(KitsuPublicCreatorFailureKind.INCOMPLETE)
    }
}

class KitsuApi(
    private val trackerId: Long,
    private val client: OkHttpClient,
    interceptor: KitsuInterceptor,
) : KitsuUserLibraryApi, KitsuPublicCreatorApi {

    private val json: Json by injectLazy()

    private val authClient = client.newBuilder().addInterceptor(interceptor).build()

    suspend fun addLibManga(track: Track): Track {
        return withIOContext {
            val query = $$"""
                |mutation AddManga(
                  |$media_id: ID!
                  |$status: LibraryEntryStatusEnum!
                  |$progress: Int!
                  |$private: Boolean!
                  |$rating: Int
                |) {
                  |libraryEntry {
                    |create(
                      |input: {
                        |mediaId: $media_id
                        |mediaType: MANGA
                        |status: $status
                        |progress: $progress
                        |private: $private
                        |rating: $rating
                      |}
                    |) {
                      |errors {
                        |message
                      |}
                      |libraryEntry {
                        |id
                      |}
                    |}
                  |}
                |}
            """.trimMargin()

            val payload = buildJsonObject {
                put("query", query)
                putJsonObject("variables") {
                    put("media_id", track.remote_id)
                    put("status", track.toKitsuApiStatus())
                    put("progress", track.last_chapter_read.toInt())
                    put("private", track.private)
                    put("rating", track.score.toInt().takeIf { it > 0 })
                }
            }

            with(json) {
                val parsed = authClient.newCall(
                    POST(
                        GRAPHQL_API_URL,
                        body = payload.toString().toRequestBody(jsonMime),
                    ),
                )
                    .awaitSuccess()
                    .parseAs<KitsuAddMangaResult>()

                if (parsed.error != null) {
                    logcat(LogPriority.ERROR) { "Failed to add: ${parsed.error.message ?: "(none)"}" }
                    throw Exception("Failed to add manga")
                } else if (parsed.errors != null) {
                    parsed.errors.forEach {
                        logcat(LogPriority.ERROR) { "Failed to add: ${it.message ?: "(none)"}" }
                    }
                    throw Exception("Failed to add manga")
                } else if (parsed.data == null) {
                    logcat(LogPriority.ERROR) { "Kitsu error, errors, and data null?" }
                    throw Exception("Encountered unexpected error while adding manga")
                }

                parsed.data.libraryEntry.create.libraryEntry.id.let {
                    track.library_id = it.toLong()
                    track
                }
            }
        }
    }

    suspend fun updateLibManga(track: Track): Track {
        return withIOContext {
            val query = $$"""
                |mutation UpdateManga(
                  |$library_id: ID!
                  |$status: LibraryEntryStatusEnum!
                  |$progress: Int!
                  |$private: Boolean!
                  |$rating: Int
                  |$startedAt: ISO8601DateTime
                  |$finishedAt: ISO8601DateTime
                |) {
                  |libraryEntry {
                    |update(
                      |input: {
                        |id: $library_id
                        |status: $status
                        |progress: $progress
                        |private: $private
                        |rating: $rating
                        |startedAt: $startedAt
                        |finishedAt: $finishedAt
                      |}
                    |) {
                      |errors {
                        |message
                      |}
                      |libraryEntry {
                        |id
                      |}
                    |}
                  |}
                |}
            """.trimMargin()

            val payload = buildJsonObject {
                put("query", query)
                putJsonObject("variables") {
                    put("library_id", track.library_id)
                    put("status", track.toKitsuApiStatus())
                    put("progress", track.last_chapter_read.toInt())
                    put("private", track.private)
                    put("rating", track.score.toInt().takeIf { it > 0 })
                    put(
                        "startedAt",
                        track.started_reading_date
                            .takeIf { it > 0 }
                            ?.let { Instant.fromEpochMilliseconds(it).toString() },
                    )
                    put(
                        "finishedAt",
                        track.finished_reading_date
                            .takeIf { it > 0 }
                            ?.let { Instant.fromEpochMilliseconds(it).toString() },
                    )
                }
            }

            with(json) {
                val parsed = authClient.newCall(
                    POST(
                        GRAPHQL_API_URL,
                        body = payload.toString().toRequestBody(jsonMime),
                    ),
                )
                    .awaitSuccess()
                    .parseAs<KitsuUpdateMangaResult>()

                if (parsed.error != null) {
                    logcat(LogPriority.ERROR) { "Failed to update: ${parsed.error.message ?: "(none)"}" }
                    throw Exception("Failed to update manga")
                } else if (parsed.errors != null) {
                    parsed.errors.forEach {
                        logcat(LogPriority.ERROR) { "Failed to update: ${it.message ?: "(none)"}" }
                    }
                    throw Exception("Failed to update manga")
                } else if (parsed.data == null) {
                    logcat(LogPriority.ERROR) { "Kitsu error, errors, and data null?" }
                    throw Exception("Encountered unexpected error while updating manga")
                }

                track
            }
        }
    }

    suspend fun removeLibManga(track: DomainTrack) {
        withIOContext {
            val query = $$"""|
                |mutation DeleteLibEntry(
                  |$library_id: ID!
                |) {
                  |libraryEntry {
                    |delete(
                      |input: {
                        |id: $library_id
                      |}
                    |) {
                      |errors {
                        |message
                      |}
                      |libraryEntry {
                        |id
                      |}
                    |}
                  |}
                |}
            """.trimMargin()

            val payload = buildJsonObject {
                put("query", query)
                putJsonObject("variables") {
                    put("library_id", track.libraryId)
                }
            }

            with(json) {
                val parsed = authClient.newCall(
                    POST(
                        GRAPHQL_API_URL,
                        body = payload.toString().toRequestBody(jsonMime),
                    ),
                )
                    // Deleting something not in the library returns a 500 with "Couldn't find LibraryEntry" msg
                    // awaitSuccess would throw with that but user gets their wish of "title not in library" so ignore it
                    .await()
                    .parseAs<KitsuDeleteMangaResult>()

                if (parsed.error != null) {
                    logcat(LogPriority.ERROR) { "Failed to delete: ${parsed.error.message ?: "(none)"}" }
                    if (parsed.error.message != null && parsed.error.message.startsWith("Couldn't find")) {
                        return@with
                    }
                    throw Exception("Failed to delete manga")
                } else if (parsed.errors != null) {
                    parsed.errors.forEach {
                        logcat(LogPriority.ERROR) { "Failed to delete: ${it.message ?: "(none)"}" }
                    }
                    throw Exception("Failed to delete manga")
                } else if (parsed.data == null) {
                    logcat(LogPriority.ERROR) { "Kitsu error, errors, and data null?" }
                    throw Exception("Encountered unexpected error while deleting manga")
                }
            }
        }
    }

    suspend fun search(search: String): List<TrackSearch> {
        return withIOContext {
            val query = $$"""
                |query Query($query: String!) {
                  |searchMangaByTitle(title: $query, first: 20) {
                    |nodes {
                      $$COMMON_MANGA_DATA
                    |}
                  |}
                |}
            """.trimMargin()

            val payload = buildJsonObject {
                put("query", query)
                putJsonObject("variables") {
                    put("query", search)
                }
            }

            with(json) {
                authClient.newCall(
                    POST(
                        GRAPHQL_API_URL,
                        body = payload.toString().toRequestBody(jsonMime),
                    ),
                )
                    .awaitSuccess()
                    .parseAs<KitsuSearchByTitleResult>()
                    .data.searchMangaByTitle.nodes
                    .map { it.toTrackSearch(trackerId) }
            }
        }
    }

    suspend fun findLibManga(track: Track): Track? {
        return withIOContext {
            val query = $$"""
                |query Query($remote_id: ID!) {
                  |findMangaById(id: $remote_id) {
                    |$$COMMON_MANGA_DATA
                    |myLibraryEntry {
                      |id
                      |private
                      |progress
                      |rating
                      |reconsuming
                      |status
                      |startedAt
                      |finishedAt
                    |}
                  |}
                |}
            """.trimMargin()

            val payload = buildJsonObject {
                put("query", query)
                putJsonObject("variables") {
                    put("remote_id", track.remote_id)
                }
            }

            with(json) {
                authClient.newCall(
                    POST(
                        GRAPHQL_API_URL,
                        body = payload.toString().toRequestBody(jsonMime),
                    ),
                )
                    .awaitSuccess()
                    .parseAs<KitsuSearchByIdWithLibraryResult>()
                    .data.findMangaById
                    ?.toTrackSearch(trackerId)
            }
        }
    }

    override suspend fun getUserMangaList(): List<KitsuUserListEntry> {
        return withIOContext {
            val entries = mutableListOf<KitsuUserListEntry>()
            val seenCursors = mutableSetOf<String>()
            var after: String? = null

            while (true) {
                val page = getUserMangaListPage(after)
                entries += page.nodes.map { node ->
                    KitsuUserListEntry(
                        manga = node.media,
                        status = node.status,
                        progress = node.progress.toDouble(),
                        score = node.rating?.toDouble() ?: 0.0,
                        updatedAt = node.updatedAt,
                    )
                }

                if (!page.pageInfo.hasNextPage) break
                val nextCursor = page.pageInfo.endCursor
                    ?.takeIf(String::isNotBlank)
                    ?: error("Kitsu library reported another page without an end cursor")
                check(seenCursors.add(nextCursor)) {
                    "Kitsu library pagination repeated cursor $nextCursor"
                }
                after = nextCursor
            }

            entries
        }
    }

    private suspend fun getUserMangaListPage(after: String?): KitsuUserLibraryConnection {
        val query = $"""
            |query Query($after: String) {
              |currentAccount {
                |profile {
                  |library {
                    |all(first: 100, after: $after, mediaType: MANGA) {
                      |pageInfo {
                        |endCursor
                        |hasNextPage
                      |}
                      |nodes {
                        |id
                        |status
                        |progress
                        |rating
                        |updatedAt
                        |media {
                          |... on Manga {
                            |$COMMON_MANGA_DATA
                          |}
                        |}
                      |}
                    |}
                  |}
                |}
              |}
            |}
        """.trimMargin()

        val payload = buildJsonObject {
            put("query", query)
            putJsonObject("variables") {
                after?.let { put("after", it) }
            }
        }

        return with(json) {
            val parsed = authClient.newCall(
                POST(
                    GRAPHQL_API_URL,
                    body = payload.toString().toRequestBody(jsonMime),
                ),
            )
                .awaitSuccess()
                .parseAs<KitsuUserLibraryResult>()

            parsed.data.currentAccount
                ?.profile
                ?.library
                ?.all
                ?: error("Kitsu account is unavailable while loading the user library")
        }
    }

    suspend fun login(username: String, password: String): KitsuOAuth {
        return withIOContext {
            val formBody: RequestBody = FormBody.Builder()
                .add("username", username)
                .add("password", password)
                .add("grant_type", "password")
                .add("client_id", CLIENT_ID)
                .add("client_secret", CLIENT_SECRET)
                .build()
            with(json) {
                client.newCall(POST(LOGIN_URL, body = formBody))
                    .awaitSuccess()
                    .parseAs()
            }
        }
    }

    override suspend fun getAuthenticatedOwner(): String = getCurrentUser().id

    suspend fun getCurrentUser(): KitsuAccount {
        return withIOContext {
            val query = """
                |query Query {
                  |currentAccount {
                    |id
                    |ratingSystem
                    |profile {
                      |name
                    |}
                  |}
                |}
            """.trimMargin()

            val payload = buildJsonObject {
                put("query", query)
            }

            with(json) {
                authClient.newCall(
                    POST(
                        GRAPHQL_API_URL,
                        body = payload.toString().toRequestBody(jsonMime),
                    ),
                )
                    .awaitSuccess()
                    .parseAs<KitsuCurrentAccountResult>()
                    .data.currentAccount
            }
        }
    }

    override suspend fun getPublicCreatorCredits(id: String): KitsuPublicMangaCredits? {
        require(id.matches(Regex("[1-9][0-9]*")))
        return fetchKitsuPublicCreatorCredits(
            graphql = { getGraphqlCreatorCredits(id) },
            rest = {
                fetchKitsuRestCreatorCredits(id) { include ->
                    withIOContext {
                        val request = Request.Builder()
                            .url("https://kitsu.app/api/edge/manga/$id?include=$include")
                            .header("Accept", "application/vnd.api+json")
                            .build()
                        with(json) {
                            client.newCall(request).await().use { response ->
                                when (response.code) {
                                    400, 422 -> KitsuRestCreatorAttempt.UnsupportedInclude
                                    in 200..299 -> KitsuRestCreatorAttempt.Document(
                                        response.parseAs<KitsuRestCreatorDocument>(),
                                    )
                                    else -> KitsuRestCreatorAttempt.Failed
                                }
                            }
                        }
                    }
                }
            },
        )
    }

    private suspend fun getGraphqlCreatorCredits(id: String): KitsuPublicMangaCredits? {
        val query = kitsuPublicCreatorCreditsQuery()
        val payload = buildJsonObject {
            put("query", query)
            putJsonObject("variables") { put("id", id) }
        }
        // Catalog enrichment never requires the user's account or OAuth token.
        return withIOContext {
            with(json) {
                val response = client.newCall(
                    POST(GRAPHQL_API_URL, body = payload.toString().toRequestBody(jsonMime)),
                ).await().use {
                    when (it.code) {
                        401, 403 -> throw KitsuPublicCreatorFailure(KitsuPublicCreatorFailureKind.ACCESS_STOP)
                        429 -> throw KitsuPublicCreatorFailure(KitsuPublicCreatorFailureKind.RATE_LIMITED)
                        in 500..599 -> throw KitsuPublicCreatorFailure(KitsuPublicCreatorFailureKind.TRANSIENT_FAILURE)
                    }
                    if (!it.isSuccessful) throw KitsuPublicCreatorFailure(KitsuPublicCreatorFailureKind.FAILED)
                    it.parseAs<JsonObject>()
                }
                val credits = decodeKitsuPublicCreatorCredits(response) ?: return@withIOContext null
                requireCompleteKitsuPublicCreatorCredits(id, credits)
            }
        }
    }

    suspend fun getMangaDetails(search: String): TrackSearch? {
        val isSearchById = search.matches(Regex("\\d+"))

        val query = if (isSearchById) {
            $$"""
                |query Query($query: ID!) {
                  |findMangaById(id: $query) {
                    |$$COMMON_MANGA_DATA
                  |}
                |}
            """
        } else {
            $$"""
                |query Query($query: String!) {
                  |findMangaBySlug(slug: $query) {
                    |$$COMMON_MANGA_DATA
                  |}
                |}
            """
        }

        val payload = buildJsonObject {
            put("query", query.trimMargin())
            putJsonObject("variables") {
                put("query", search)
            }
        }

        return withIOContext {
            with(json) {
                val response = authClient.newCall(
                    POST(
                        GRAPHQL_API_URL,
                        body = payload.toString().toRequestBody(jsonMime),
                    ),
                )
                    .awaitSuccess()

                val kitsuManga = if (isSearchById) {
                    response
                        .parseAs<KitsuSearchByIdResult>()
                        .data.findMangaById
                } else {
                    response
                        .parseAs<KitsuSearchBySlugResult>()
                        .data.findMangaBySlug
                }

                kitsuManga?.toTrackSearch(trackerId)
            }
        }
    }

    companion object {
        private const val CLIENT_ID = "dd031b32d2f56c990b1425efe6c42ad847e7fe3ab46bf1299f05ecd856bdb7dd"
        private const val CLIENT_SECRET = "54d7307928f63414defd96399fc31ba847961ceaecef3a5fd93144e960c0e151"

        private const val GRAPHQL_API_URL = "https://kitsu.app/api/graphql"
        private const val LOGIN_URL = "https://kitsu.app/api/oauth/token"

        fun refreshTokenRequest(token: String) = POST(
            LOGIN_URL,
            body = FormBody.Builder()
                .add("grant_type", "refresh_token")
                .add("refresh_token", token)
                .add("client_id", CLIENT_ID)
                .add("client_secret", CLIENT_SECRET)
                .build(),
        )

        private val COMMON_MANGA_DATA = """
            |id
            |titles {
              |preferred
            |}
            |chapterCount
            |staff(first: 5) {
              |nodes {
                |role
                |person {
                  |name
                |}
              |}
            |}
            |posterImage {
              |views(names: "small") {
                |name
                |url
              |}
              |original {
                |name
                |url
              |}
            |}
            |description(locales: "en")
            |status
            |subtype
            |startDate
            |endDate
            |slug
            |averageRating
        """.trimMargin()
    }
}
