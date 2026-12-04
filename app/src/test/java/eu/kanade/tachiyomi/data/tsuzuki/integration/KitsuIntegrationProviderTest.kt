package eu.kanade.tachiyomi.data.tsuzuki.integration

import eu.kanade.tachiyomi.data.track.kitsu.KitsuPublicCreatorApi
import eu.kanade.tachiyomi.data.track.kitsu.KitsuPublicCreatorFailure
import eu.kanade.tachiyomi.data.track.kitsu.KitsuPublicCreatorFailureKind
import eu.kanade.tachiyomi.data.track.kitsu.KitsuPublicCreatorResponse
import eu.kanade.tachiyomi.data.track.kitsu.KitsuPublicMangaCredits
import eu.kanade.tachiyomi.data.track.kitsu.KitsuPublicStaffConnection
import eu.kanade.tachiyomi.data.track.kitsu.KitsuPublicStaffPageInfo
import eu.kanade.tachiyomi.data.track.kitsu.KitsuUserLibraryApi
import eu.kanade.tachiyomi.data.track.kitsu.KitsuUserListEntry
import eu.kanade.tachiyomi.data.track.kitsu.classifyKitsuPublicCreatorErrors
import eu.kanade.tachiyomi.data.track.kitsu.decodeKitsuPublicCreatorCredits
import eu.kanade.tachiyomi.data.track.kitsu.kitsuPublicCreatorCreditsQuery
import eu.kanade.tachiyomi.data.track.kitsu.dto.KitsuManga
import eu.kanade.tachiyomi.data.track.kitsu.dto.KitsuMangaPoster
import eu.kanade.tachiyomi.data.track.kitsu.dto.KitsuMangaPosters
import eu.kanade.tachiyomi.data.track.kitsu.dto.KitsuMangaStaff
import eu.kanade.tachiyomi.data.track.kitsu.dto.KitsuMangaStaffData
import eu.kanade.tachiyomi.data.track.kitsu.dto.KitsuMangaStaffPerson
import eu.kanade.tachiyomi.data.track.kitsu.dto.KitsuMangaTitles
import eu.kanade.tachiyomi.data.track.kitsu.requireCreditsOrThrow
import eu.kanade.tachiyomi.network.HttpException
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Test
import tachiyomi.data.tsuzuki.kitsu.KitsuCatalogProvider
import tachiyomi.data.tsuzuki.kitsu.client.KitsuClient
import tachiyomi.data.tsuzuki.kitsu.dto.KitsuGenreResponse
import tachiyomi.data.tsuzuki.kitsu.dto.KitsuMangaAttributes
import tachiyomi.data.tsuzuki.kitsu.dto.KitsuMangaResource
import tachiyomi.data.tsuzuki.kitsu.dto.KitsuMangaResponse
import tachiyomi.data.tsuzuki.kitsu.dto.KitsuMappingAttributes
import tachiyomi.data.tsuzuki.kitsu.dto.KitsuMappingItemRelationship
import tachiyomi.data.tsuzuki.kitsu.dto.KitsuMappingRelationships
import tachiyomi.data.tsuzuki.kitsu.dto.KitsuMappingResource
import tachiyomi.data.tsuzuki.kitsu.dto.KitsuResourceIdentifier
import tachiyomi.data.tsuzuki.kitsu.dto.KitsuSingleMangaResponse
import tachiyomi.domain.tsuzuki.catalog.model.CatalogError
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPublishedCreditStatus
import tachiyomi.domain.tsuzuki.catalog.model.CatalogQuery
import tachiyomi.domain.tsuzuki.integration.ChapterEvidenceProvider
import tachiyomi.domain.tsuzuki.integration.RatingsProvider
import tachiyomi.domain.tsuzuki.integration.UserListProvider
import tachiyomi.domain.tsuzuki.model.LibraryStatus
import java.io.IOException
import kotlin.time.Instant

class KitsuIntegrationProviderTest {

    @Test
    fun `kitsu search exposes chapter count but does not create chapter evidence`() = runTest {
        val provider = KitsuIntegrationProvider(
            KitsuCatalogProvider(
                FakeKitsuClient(
                    searchResult = Result.success(
                        KitsuMangaResponse(
                            data = listOf(
                                KitsuMangaResource(
                                    id = "kitsu-1",
                                    type = "manga",
                                    attributes = KitsuMangaAttributes(
                                        canonicalTitle = "Dandadan",
                                        chapterCount = 205,
                                    ),
                                ),
                            ),
                            included = listOf(
                                KitsuMappingResource(
                                    id = "mapping-1",
                                    type = "mappings",
                                    attributes = KitsuMappingAttributes(
                                        externalSite = "myanimelist/manga",
                                        externalId = "57325",
                                    ),
                                    relationships = KitsuMappingRelationships(
                                        item = KitsuMappingItemRelationship(
                                            data = KitsuResourceIdentifier(
                                                type = "manga",
                                                id = "kitsu-1",
                                            ),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val page = provider.search(CatalogQuery(query = "Dandadan")).getOrThrow()

        page.items.single().chapterCount shouldBe 205
        page.items.single().externalIds shouldBe mapOf("mal" to "57325")
        (provider as Any is ChapterEvidenceProvider) shouldBe false
    }

    @Test
    fun `kitsu reads MAL mapping from live JSON API relationship linkage`() = runTest {
        val response = Json {
            ignoreUnknownKeys = true
        }.decodeFromString<KitsuMangaResponse>(
            """
            {
              "data": [
                {
                  "id": "kitsu-one-piece",
                  "type": "manga",
                  "attributes": {
                    "canonicalTitle": "One Piece",
                    "averageRating": "85.08"
                  },
                  "relationships": {
                    "mappings": {
                      "data": [
                        {
                          "type": "mappings",
                          "id": "mapping-one-piece"
                        }
                      ]
                    }
                  }
                }
              ],
              "included": [
                {
                  "id": "mapping-one-piece",
                  "type": "mappings",
                  "attributes": {
                    "externalSite": "myanimelist/manga",
                    "externalId": "13"
                  }
                }
              ]
            }
            """.trimIndent(),
        )
        val provider = KitsuIntegrationProvider(
            KitsuCatalogProvider(
                FakeKitsuClient(
                    searchResult = Result.success(response),
                ),
            ),
        )

        val page = provider.search(CatalogQuery(query = "One Piece")).getOrThrow()

        page.items.single().externalIds shouldBe mapOf("mal" to "13")
    }

    @Test
    fun `kitsu resolves MAL catalog work only through exact published mapping`() = runTest {
        val provider = KitsuIntegrationProvider(
            KitsuCatalogProvider(
                FakeKitsuClient(
                    searchResult = Result.success(
                        KitsuMangaResponse(
                            data = listOf(
                                KitsuMangaResource(
                                    id = "kitsu-one-piece",
                                    type = "manga",
                                    attributes = KitsuMangaAttributes(
                                        canonicalTitle = "One Piece",
                                        averageRating = "85.08",
                                    ),
                                ),
                            ),
                            included = listOf(
                                KitsuMappingResource(
                                    id = "mapping-one-piece",
                                    type = "mappings",
                                    attributes = KitsuMappingAttributes(
                                        externalSite = "myanimelist/manga",
                                        externalId = "13",
                                    ),
                                    relationships = KitsuMappingRelationships(
                                        item = KitsuMappingItemRelationship(
                                            data = KitsuResourceIdentifier(
                                                type = "manga",
                                                id = "kitsu-one-piece",
                                            ),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val identities = (provider as RatingsProvider).resolveExternalIds(
            CatalogItem(
                provider = "mal",
                providerId = "13",
                title = "One Piece",
            ),
        ).getOrThrow()

        identities shouldBe mapOf(
            "kitsu" to "kitsu-one-piece",
            "mal" to "13",
        )
    }

    @Test
    fun `kitsu resolves missing MAL mapping from exact Kitsu details`() = runTest {
        val provider = KitsuIntegrationProvider(
            KitsuCatalogProvider(
                FakeKitsuClient(
                    searchResult = Result.success(KitsuMangaResponse()),
                    detailResult = Result.success(
                        KitsuSingleMangaResponse(
                            data = KitsuMangaResource(
                                id = "kitsu-one-piece",
                                type = "manga",
                                attributes = KitsuMangaAttributes(
                                    canonicalTitle = "One Piece",
                                    averageRating = "85.08",
                                ),
                            ),
                            included = listOf(
                                KitsuMappingResource(
                                    id = "mapping-one-piece",
                                    type = "mappings",
                                    attributes = KitsuMappingAttributes(
                                        externalSite = "myanimelist/manga",
                                        externalId = "13",
                                    ),
                                    relationships = KitsuMappingRelationships(
                                        item = KitsuMappingItemRelationship(
                                            data = KitsuResourceIdentifier(
                                                type = "manga",
                                                id = "kitsu-one-piece",
                                            ),
                                        ),
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val identities = (provider as RatingsProvider).resolveExternalIds(
            CatalogItem(
                provider = "kitsu",
                providerId = "kitsu-one-piece",
                title = "One Piece",
            ),
        ).getOrThrow()

        identities shouldBe mapOf(
            "kitsu" to "kitsu-one-piece",
            "mal" to "13",
        )
    }

    @Test
    fun `kitsu recovers missing MAL bridge only as an ephemeral rating match`() = runTest {
        val provider = KitsuIntegrationProvider(
            KitsuCatalogProvider(
                FakeKitsuClient(
                    searchResult = Result.success(
                        KitsuMangaResponse(
                            data = listOf(
                                KitsuMangaResource(
                                    id = "kitsu-star",
                                    type = "manga",
                                    attributes = KitsuMangaAttributes(
                                        canonicalTitle = "Star Embracing Swordmaster",
                                        averageRating = "79.88",
                                        startDate = "2023-09-19",
                                    ),
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        val match = (provider as RatingsProvider).ratingFor(
            CatalogItem(
                provider = "mal",
                providerId = "123",
                title = "Star-Embracing Swordmaster",
                startDate = "2023-09-19",
            ),
        ).getOrThrow()

        match?.rating?.value shouldBe 79.88
        match?.verifiedIdentity shouldBe false
    }

    @Test
    fun \`kitsu public creator GraphQL query preserves server variable syntax\`() {
        val query = kitsuPublicCreatorCreditsQuery()
        val idVariable = 36.toChar().toString() + "id"
        query.contains("query Credits(" + idVariable + ": ID!)") shouldBe true
        query.contains("findMangaById(id: " + idVariable + ")") shouldBe true
        query.contains("query Credits(1762: ID!)") shouldBe false
        query.contains("findMangaById(id: 1762)") shouldBe false
    }

    @Test
    fun `kitsu public credits require same exact manga id format and terminal staff page`() = runTest {
        val detail = KitsuSingleMangaResponse(
            data = KitsuMangaResource(
                id = "42",
                type = "manga",
                attributes = KitsuMangaAttributes(canonicalTitle = "Work", subtype = "manga"),
            ),
        )
        val staff = KitsuPublicStaffConnection(
            nodes = listOf(
                KitsuMangaStaff("Story", KitsuMangaStaffPerson("Author")),
                KitsuMangaStaff("Art", KitsuMangaStaffPerson("Artist")),
                KitsuMangaStaff("Cover Art", KitsuMangaStaffPerson("Cover contributor")),
            ),
            pageInfo = KitsuPublicStaffPageInfo(false),
        )
        val verified = KitsuPublicMangaCredits("42", "MANGA", staff)
        suspend fun detailWith(credits: KitsuPublicMangaCredits?, failure: Exception? = null): CatalogItem {
            val provider = KitsuIntegrationProvider.forTest(
                delegate = KitsuCatalogProvider(
                    FakeKitsuClient(
                        searchResult = Result.success(KitsuMangaResponse()),
                        detailResult = Result.success(detail),
                    ),
                ),
                userLibraryApi = object : KitsuUserLibraryApi {
                    override suspend fun getUserMangaList(): List<KitsuUserListEntry> = emptyList()
                },
                publicCreatorApi = KitsuPublicCreatorApi { id ->
                    id shouldBe "42"
                    if (failure != null) throw failure
                    credits
                },
            )
            return provider.getDetails("42").getOrThrow()
        }
        val accepted = detailWith(verified)
        accepted.publishedCreditStatus shouldBe CatalogPublishedCreditStatus.VERIFIED
        accepted.authors shouldBe listOf("Author")
        accepted.artists shouldBe listOf("Artist")
        accepted.publishedCreditRecord?.provider shouldBe "kitsu"
        accepted.publishedCreditRecord?.workExternalId shouldBe "42"
        accepted.publishedCreditRecord?.credits?.map { it.role to it.name } shouldBe listOf(
            "Story" to "Author",
            "Art" to "Artist",
            "Cover Art" to "Cover contributor",
        )
        val wrongId = detailWith(verified.copy(id = "43"))
        wrongId.authors shouldBe emptyList()
        wrongId.publishedCreditRecord shouldBe null
        wrongId.publishedCreditStatus shouldBe CatalogPublishedCreditStatus.INCOMPLETE
        val wrongFormat = detailWith(verified.copy(subtype = "NOVEL"))
        wrongFormat.artists shouldBe emptyList()
        wrongFormat.publishedCreditRecord shouldBe null
        wrongFormat.publishedCreditStatus shouldBe CatalogPublishedCreditStatus.INCOMPLETE
        val partial = detailWith(verified.copy(staff = staff.copy(pageInfo = KitsuPublicStaffPageInfo(true))))
        partial.authors shouldBe emptyList()
        partial.publishedCreditRecord shouldBe null
        partial.publishedCreditStatus shouldBe CatalogPublishedCreditStatus.INCOMPLETE
        val unavailable = detailWith(null)
        unavailable.authors shouldBe emptyList()
        unavailable.publishedCreditRecord shouldBe null
        unavailable.publishedCreditStatus shouldBe CatalogPublishedCreditStatus.UNAVAILABLE
        detailWith(null, HttpException(403)).publishedCreditStatus shouldBe CatalogPublishedCreditStatus.ACCESS_STOP
        detailWith(null, HttpException(429)).publishedCreditStatus shouldBe CatalogPublishedCreditStatus.RATE_LIMITED
        detailWith(null, HttpException(503)).publishedCreditStatus shouldBe
            CatalogPublishedCreditStatus.TRANSIENT_FAILURE
        detailWith(null, IOException("offline")).publishedCreditStatus shouldBe
            CatalogPublishedCreditStatus.TRANSIENT_FAILURE
        detailWith(null, KitsuPublicCreatorFailure(KitsuPublicCreatorFailureKind.ACCESS_STOP))
            .publishedCreditStatus shouldBe CatalogPublishedCreditStatus.ACCESS_STOP
        detailWith(null, KitsuPublicCreatorFailure(KitsuPublicCreatorFailureKind.RATE_LIMITED))
            .publishedCreditStatus shouldBe CatalogPublishedCreditStatus.RATE_LIMITED
        detailWith(null, KitsuPublicCreatorFailure(KitsuPublicCreatorFailureKind.TRANSIENT_FAILURE))
            .publishedCreditStatus shouldBe CatalogPublishedCreditStatus.TRANSIENT_FAILURE
        detailWith(null, KitsuPublicCreatorFailure(KitsuPublicCreatorFailureKind.INCOMPLETE))
            .publishedCreditStatus shouldBe CatalogPublishedCreditStatus.INCOMPLETE
    }

    @Test
    fun `kitsu public GraphQL errors preserve structured refusal classification`() {
        val forbidden = Json.parseToJsonElement(
            """{"message":"Denied","extensions":{"code":"FORBIDDEN"}}""",
        ).jsonObject
        classifyKitsuPublicCreatorErrors(listOf(forbidden)) shouldBe
            KitsuPublicCreatorFailureKind.ACCESS_STOP

        val forbiddenStatus = Json.parseToJsonElement(
            """{"message":"Denied","extensions":{"status":"403"}}""",
        ).jsonObject
        classifyKitsuPublicCreatorErrors(listOf(forbiddenStatus)) shouldBe
            KitsuPublicCreatorFailureKind.ACCESS_STOP

        val rateLimited = Json.parseToJsonElement(
            """{"message":"Busy","extensions":{"code":"TOO_MANY_REQUESTS"}}""",
        ).jsonObject
        classifyKitsuPublicCreatorErrors(listOf(rateLimited)) shouldBe
            KitsuPublicCreatorFailureKind.RATE_LIMITED

        val rateLimitStatus = Json.parseToJsonElement(
            """{"message":"Busy","extensions":{"status_code":429}}""",
        ).jsonObject
        classifyKitsuPublicCreatorErrors(listOf(rateLimitStatus)) shouldBe
            KitsuPublicCreatorFailureKind.RATE_LIMITED

        val transient = Json.parseToJsonElement(
            """{"message":"Unavailable","extensions":{"statusCode":503}}""",
        ).jsonObject
        classifyKitsuPublicCreatorErrors(listOf(transient)) shouldBe
            KitsuPublicCreatorFailureKind.TRANSIENT_FAILURE

        val unstructured = Json.parseToJsonElement("""{"message":"403 Forbidden"}""").jsonObject
        classifyKitsuPublicCreatorErrors(listOf(unstructured)) shouldBe
            KitsuPublicCreatorFailureKind.FAILED
    }

    @Test
    fun `kitsu GraphQL envelope never accepts partial data when errors are present`() {
        val partial = Json.decodeFromString<KitsuPublicCreatorResponse>(
            """
                {
                  "data": {
                    "findMangaById": {
                      "id": "1762",
                      "subtype": "manga",
                      "staff": {"nodes": [], "pageInfo": {"hasNextPage": false}}
                    }
                  },
                  "errors": [
                    {"message": "Denied", "extensions": {"code": "FORBIDDEN"}}
                  ]
                }
            """.trimIndent(),
        )
        partial.errors.size shouldBe 1
        partial.data?.findMangaById?.id shouldBe "1762"
        val accessFailure = runCatching { partial.requireCreditsOrThrow() }.exceptionOrNull()
        (accessFailure as? KitsuPublicCreatorFailure)?.kind shouldBe
            KitsuPublicCreatorFailureKind.ACCESS_STOP

        val rateLimited = Json.decodeFromString<KitsuPublicCreatorResponse>(
            """
                {
                  "data": {"findMangaById": null},
                  "errors": [
                    {"message": "Busy", "extensions": {"statusCode": 429}}
                  ]
                }
            """.trimIndent(),
        )
        val rateFailure = runCatching { rateLimited.requireCreditsOrThrow() }.exceptionOrNull()
        (rateFailure as? KitsuPublicCreatorFailure)?.kind shouldBe
            KitsuPublicCreatorFailureKind.RATE_LIMITED
    }

    @Test
    fun `kitsu empty GraphQL envelope is incomplete but explicit missing manga is unavailable`() {
        val notFound = Json.decodeFromString<KitsuPublicCreatorResponse>(
            """{"data":{"findMangaById":null},"errors":[]}""",
        )
        notFound.requireCreditsOrThrow() shouldBe null

        for (body in listOf("""{"errors":[]}""", """{"data":null,"errors":[]}""")) {
            val response = Json.decodeFromString<KitsuPublicCreatorResponse>(body)
            val failure = runCatching { response.requireCreditsOrThrow() }.exceptionOrNull()
            (failure as? KitsuPublicCreatorFailure)?.kind shouldBe KitsuPublicCreatorFailureKind.INCOMPLETE
        }
    }

    @Test
    fun `kitsu GraphQL raw envelope classifies errors before malformed partial credits`() {
        val cases = listOf(
            """{"data":{"findMangaById":{"staff":null}},"errors":[{"extensions":{"status":403}}]}""" to
                KitsuPublicCreatorFailureKind.ACCESS_STOP,
            """{"data":"broken","errors":[{"extensions":{"status":429}},null]}""" to
                KitsuPublicCreatorFailureKind.RATE_LIMITED,
            """{"data":{},"errors":[{"message":"403 Forbidden"}]}""" to
                KitsuPublicCreatorFailureKind.FAILED,
            """{"data":{},"errors":[null]}""" to KitsuPublicCreatorFailureKind.INCOMPLETE,
            """{"data":{"findMangaById":null},"errors":null}""" to KitsuPublicCreatorFailureKind.INCOMPLETE,
            """{"data":{}}""" to KitsuPublicCreatorFailureKind.INCOMPLETE,
            """{"data":{"findMangaById":{"staff":null}}}""" to KitsuPublicCreatorFailureKind.INCOMPLETE,
        )
        for ((body, expected) in cases) {
            val response = Json.parseToJsonElement(body).jsonObject
            val failure = runCatching { Json.decodeKitsuPublicCreatorCredits(response) }.exceptionOrNull()
            (failure as? KitsuPublicCreatorFailure)?.kind shouldBe expected
        }
        val notFound = Json.parseToJsonElement("""{"data":{"findMangaById":null}}""").jsonObject
        Json.decodeKitsuPublicCreatorCredits(notFound) shouldBe null
        val valid = Json.parseToJsonElement(
            """
                {"data":{"findMangaById":{"id":"1762","subtype":"manga","staff":{"nodes":[],"pageInfo":{"hasNextPage":false}}}}}
            """.trimIndent(),
        ).jsonObject
        Json.decodeKitsuPublicCreatorCredits(valid)?.id shouldBe "1762"
    }

    @Test
    fun `kitsu exposes account library capability`() = runTest {
        val provider = KitsuIntegrationProvider(
            KitsuCatalogProvider(
                FakeKitsuClient(
                    searchResult = Result.success(KitsuMangaResponse()),
                ),
            ),
        )

        (provider as Any is UserListProvider) shouldBe true
    }

    @Test
    fun `kitsu projects remote statuses formats and timestamps into unified library`() = runTest {
        val updatedAt = "2026-09-30T08:00:00Z"
        val provider = KitsuIntegrationProvider.forTest(
            delegate = KitsuCatalogProvider(
                FakeKitsuClient(
                    searchResult = Result.success(KitsuMangaResponse()),
                ),
            ),
            userLibraryApi = FakeKitsuUserLibraryApi(
                listOf(
                    KitsuUserListEntry(
                        manga = KitsuManga(
                            id = "42",
                            titles = KitsuMangaTitles(preferred = "Solo Leveling"),
                            chapterCount = 200,
                            staff = KitsuMangaStaffData(nodes = emptyList()),
                            posterImage = KitsuMangaPosters(
                                views = listOf(
                                    KitsuMangaPoster(
                                        name = "small",
                                        url = "",
                                    ),
                                ),
                                original = KitsuMangaPoster(
                                    name = "original",
                                    url = "https://example.com/solo.jpg",
                                ),
                            ),
                            description = mapOf("en" to "Hunters and gates."),
                            status = "FINISHED",
                            subtype = "MANHWA",
                            startDate = "2018-03-04",
                            endDate = "2021-12-29",
                            slug = "solo-leveling",
                            averageRating = 84.5,
                        ),
                        status = "PLANNED",
                        progress = 12.0,
                        score = 18.0,
                        updatedAt = updatedAt,
                    ),
                ),
            ),
        )

        val snapshot = (provider as UserListProvider).fetchLibrary().getOrThrow()
        snapshot.lists.map { it.key } shouldBe listOf(
            "kitsu:status:current",
            "kitsu:status:planned",
            "kitsu:status:completed",
            "kitsu:status:on_hold",
            "kitsu:status:dropped",
        )

        val entry = snapshot.entries.single()
        entry.item.provider shouldBe "kitsu"
        entry.item.providerId shouldBe "42"
        entry.item.format shouldBe CatalogItemFormat.MANHWA
        entry.item.score?.value shouldBe 84.5
        entry.item.score?.maxValue shouldBe 100.0
        entry.item.coverUrl shouldBe "https://example.com/solo.jpg"
        entry.listKeys shouldBe setOf("kitsu:status:planned")
        entry.status shouldBe LibraryStatus.PLANNING
        entry.remoteStatus shouldBe "planned"
        entry.progress shouldBe 12.0
        entry.score shouldBe 18.0
        entry.listedAt shouldBe Instant.parse(updatedAt).toEpochMilliseconds()
    }

    @Test
    fun `kitsu exposes provider specific rating capability`() = runTest {
        val provider = KitsuIntegrationProvider(
            KitsuCatalogProvider(
                FakeKitsuClient(
                    searchResult = Result.success(KitsuMangaResponse()),
                    detailResult = Result.success(
                        KitsuSingleMangaResponse(
                            data = KitsuMangaResource(
                                id = "1234",
                                type = "manga",
                                attributes = KitsuMangaAttributes(
                                    canonicalTitle = "Berserk",
                                    averageRating = "84.51",
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        (provider as Any is RatingsProvider) shouldBe true
        val rating = (provider as RatingsProvider).ratings("1234").getOrThrow().single()
        rating.providerId shouldBe "kitsu"
        rating.label shouldBe "Kitsu"
        rating.value shouldBe 84.51
        rating.scaleMax shouldBe 100.0
    }

    private class FakeKitsuUserLibraryApi(
        private val entries: List<KitsuUserListEntry>,
    ) : KitsuUserLibraryApi {
        override suspend fun getUserMangaList(): List<KitsuUserListEntry> = entries
    }

    private class FakeKitsuClient(
        private val searchResult: Result<KitsuMangaResponse>,
        private val detailResult: Result<KitsuSingleMangaResponse> =
            Result.failure(CatalogError.ItemNotFound("missing")),
    ) : KitsuClient {

        override suspend fun searchManga(
            query: String?,
            offset: Int,
            limit: Int,
            sort: String?,
            status: String?,
            genres: List<String>,
            subtype: String?,
        ): Result<KitsuMangaResponse> = searchResult

        override suspend fun getGenres(query: String?): Result<KitsuGenreResponse> =
            Result.success(KitsuGenreResponse())

        override suspend fun getTrendingManga(limit: Int): Result<KitsuMangaResponse> =
            Result.success(KitsuMangaResponse())

        override suspend fun getPopularManga(offset: Int, limit: Int): Result<KitsuMangaResponse> =
            Result.success(KitsuMangaResponse())

        override suspend fun getMangaDetails(kitsuId: String): Result<KitsuSingleMangaResponse> =
            detailResult
    }
}
.toString() + "id"
        query.contains("query Credits($variable: ID!)") shouldBe true
        query.contains("findMangaById(id: $variable)") shouldBe true
        query.contains("query Credits(1762: ID!)") shouldBe false
        query.contains("findMangaById(id: 1762)") shouldBe false
    }

    @Test
    fun `kitsu public credits require same exact manga id format and terminal staff page`() = runTest {
        val detail = KitsuSingleMangaResponse(
            data = KitsuMangaResource(
                id = "42",
                type = "manga",
                attributes = KitsuMangaAttributes(canonicalTitle = "Work", subtype = "manga"),
            ),
        )
        val staff = KitsuPublicStaffConnection(
            nodes = listOf(
                KitsuMangaStaff("Story", KitsuMangaStaffPerson("Author")),
                KitsuMangaStaff("Art", KitsuMangaStaffPerson("Artist")),
                KitsuMangaStaff("Cover Art", KitsuMangaStaffPerson("Cover contributor")),
            ),
            pageInfo = KitsuPublicStaffPageInfo(false),
        )
        val verified = KitsuPublicMangaCredits("42", "MANGA", staff)
        suspend fun detailWith(credits: KitsuPublicMangaCredits?, failure: Exception? = null): CatalogItem {
            val provider = KitsuIntegrationProvider.forTest(
                delegate = KitsuCatalogProvider(
                    FakeKitsuClient(
                        searchResult = Result.success(KitsuMangaResponse()),
                        detailResult = Result.success(detail),
                    ),
                ),
                userLibraryApi = object : KitsuUserLibraryApi {
                    override suspend fun getUserMangaList(): List<KitsuUserListEntry> = emptyList()
                },
                publicCreatorApi = KitsuPublicCreatorApi { id ->
                    id shouldBe "42"
                    if (failure != null) throw failure
                    credits
                },
            )
            return provider.getDetails("42").getOrThrow()
        }
        val accepted = detailWith(verified)
        accepted.publishedCreditStatus shouldBe CatalogPublishedCreditStatus.VERIFIED
        accepted.authors shouldBe listOf("Author")
        accepted.artists shouldBe listOf("Artist")
        accepted.publishedCreditRecord?.provider shouldBe "kitsu"
        accepted.publishedCreditRecord?.workExternalId shouldBe "42"
        accepted.publishedCreditRecord?.credits?.map { it.role to it.name } shouldBe listOf(
            "Story" to "Author",
            "Art" to "Artist",
            "Cover Art" to "Cover contributor",
        )
        val wrongId = detailWith(verified.copy(id = "43"))
        wrongId.authors shouldBe emptyList()
        wrongId.publishedCreditRecord shouldBe null
        wrongId.publishedCreditStatus shouldBe CatalogPublishedCreditStatus.INCOMPLETE
        val wrongFormat = detailWith(verified.copy(subtype = "NOVEL"))
        wrongFormat.artists shouldBe emptyList()
        wrongFormat.publishedCreditRecord shouldBe null
        wrongFormat.publishedCreditStatus shouldBe CatalogPublishedCreditStatus.INCOMPLETE
        val partial = detailWith(verified.copy(staff = staff.copy(pageInfo = KitsuPublicStaffPageInfo(true))))
        partial.authors shouldBe emptyList()
        partial.publishedCreditRecord shouldBe null
        partial.publishedCreditStatus shouldBe CatalogPublishedCreditStatus.INCOMPLETE
        val unavailable = detailWith(null)
        unavailable.authors shouldBe emptyList()
        unavailable.publishedCreditRecord shouldBe null
        unavailable.publishedCreditStatus shouldBe CatalogPublishedCreditStatus.UNAVAILABLE
        detailWith(null, HttpException(403)).publishedCreditStatus shouldBe CatalogPublishedCreditStatus.ACCESS_STOP
        detailWith(null, HttpException(429)).publishedCreditStatus shouldBe CatalogPublishedCreditStatus.RATE_LIMITED
        detailWith(null, HttpException(503)).publishedCreditStatus shouldBe
            CatalogPublishedCreditStatus.TRANSIENT_FAILURE
        detailWith(null, IOException("offline")).publishedCreditStatus shouldBe
            CatalogPublishedCreditStatus.TRANSIENT_FAILURE
        detailWith(null, KitsuPublicCreatorFailure(KitsuPublicCreatorFailureKind.ACCESS_STOP))
            .publishedCreditStatus shouldBe CatalogPublishedCreditStatus.ACCESS_STOP
        detailWith(null, KitsuPublicCreatorFailure(KitsuPublicCreatorFailureKind.RATE_LIMITED))
            .publishedCreditStatus shouldBe CatalogPublishedCreditStatus.RATE_LIMITED
        detailWith(null, KitsuPublicCreatorFailure(KitsuPublicCreatorFailureKind.TRANSIENT_FAILURE))
            .publishedCreditStatus shouldBe CatalogPublishedCreditStatus.TRANSIENT_FAILURE
        detailWith(null, KitsuPublicCreatorFailure(KitsuPublicCreatorFailureKind.INCOMPLETE))
            .publishedCreditStatus shouldBe CatalogPublishedCreditStatus.INCOMPLETE
    }

    @Test
    fun `kitsu public GraphQL errors preserve structured refusal classification`() {
        val forbidden = Json.parseToJsonElement(
            """{"message":"Denied","extensions":{"code":"FORBIDDEN"}}""",
        ).jsonObject
        classifyKitsuPublicCreatorErrors(listOf(forbidden)) shouldBe
            KitsuPublicCreatorFailureKind.ACCESS_STOP

        val forbiddenStatus = Json.parseToJsonElement(
            """{"message":"Denied","extensions":{"status":"403"}}""",
        ).jsonObject
        classifyKitsuPublicCreatorErrors(listOf(forbiddenStatus)) shouldBe
            KitsuPublicCreatorFailureKind.ACCESS_STOP

        val rateLimited = Json.parseToJsonElement(
            """{"message":"Busy","extensions":{"code":"TOO_MANY_REQUESTS"}}""",
        ).jsonObject
        classifyKitsuPublicCreatorErrors(listOf(rateLimited)) shouldBe
            KitsuPublicCreatorFailureKind.RATE_LIMITED

        val rateLimitStatus = Json.parseToJsonElement(
            """{"message":"Busy","extensions":{"status_code":429}}""",
        ).jsonObject
        classifyKitsuPublicCreatorErrors(listOf(rateLimitStatus)) shouldBe
            KitsuPublicCreatorFailureKind.RATE_LIMITED

        val transient = Json.parseToJsonElement(
            """{"message":"Unavailable","extensions":{"statusCode":503}}""",
        ).jsonObject
        classifyKitsuPublicCreatorErrors(listOf(transient)) shouldBe
            KitsuPublicCreatorFailureKind.TRANSIENT_FAILURE

        val unstructured = Json.parseToJsonElement("""{"message":"403 Forbidden"}""").jsonObject
        classifyKitsuPublicCreatorErrors(listOf(unstructured)) shouldBe
            KitsuPublicCreatorFailureKind.FAILED
    }

    @Test
    fun `kitsu GraphQL envelope never accepts partial data when errors are present`() {
        val partial = Json.decodeFromString<KitsuPublicCreatorResponse>(
            """
                {
                  "data": {
                    "findMangaById": {
                      "id": "1762",
                      "subtype": "manga",
                      "staff": {"nodes": [], "pageInfo": {"hasNextPage": false}}
                    }
                  },
                  "errors": [
                    {"message": "Denied", "extensions": {"code": "FORBIDDEN"}}
                  ]
                }
            """.trimIndent(),
        )
        partial.errors.size shouldBe 1
        partial.data?.findMangaById?.id shouldBe "1762"
        val accessFailure = runCatching { partial.requireCreditsOrThrow() }.exceptionOrNull()
        (accessFailure as? KitsuPublicCreatorFailure)?.kind shouldBe
            KitsuPublicCreatorFailureKind.ACCESS_STOP

        val rateLimited = Json.decodeFromString<KitsuPublicCreatorResponse>(
            """
                {
                  "data": {"findMangaById": null},
                  "errors": [
                    {"message": "Busy", "extensions": {"statusCode": 429}}
                  ]
                }
            """.trimIndent(),
        )
        val rateFailure = runCatching { rateLimited.requireCreditsOrThrow() }.exceptionOrNull()
        (rateFailure as? KitsuPublicCreatorFailure)?.kind shouldBe
            KitsuPublicCreatorFailureKind.RATE_LIMITED
    }

    @Test
    fun `kitsu empty GraphQL envelope is incomplete but explicit missing manga is unavailable`() {
        val notFound = Json.decodeFromString<KitsuPublicCreatorResponse>(
            """{"data":{"findMangaById":null},"errors":[]}""",
        )
        notFound.requireCreditsOrThrow() shouldBe null

        for (body in listOf("""{"errors":[]}""", """{"data":null,"errors":[]}""")) {
            val response = Json.decodeFromString<KitsuPublicCreatorResponse>(body)
            val failure = runCatching { response.requireCreditsOrThrow() }.exceptionOrNull()
            (failure as? KitsuPublicCreatorFailure)?.kind shouldBe KitsuPublicCreatorFailureKind.INCOMPLETE
        }
    }

    @Test
    fun `kitsu GraphQL raw envelope classifies errors before malformed partial credits`() {
        val cases = listOf(
            """{"data":{"findMangaById":{"staff":null}},"errors":[{"extensions":{"status":403}}]}""" to
                KitsuPublicCreatorFailureKind.ACCESS_STOP,
            """{"data":"broken","errors":[{"extensions":{"status":429}},null]}""" to
                KitsuPublicCreatorFailureKind.RATE_LIMITED,
            """{"data":{},"errors":[{"message":"403 Forbidden"}]}""" to
                KitsuPublicCreatorFailureKind.FAILED,
            """{"data":{},"errors":[null]}""" to KitsuPublicCreatorFailureKind.INCOMPLETE,
            """{"data":{"findMangaById":null},"errors":null}""" to KitsuPublicCreatorFailureKind.INCOMPLETE,
            """{"data":{}}""" to KitsuPublicCreatorFailureKind.INCOMPLETE,
            """{"data":{"findMangaById":{"staff":null}}}""" to KitsuPublicCreatorFailureKind.INCOMPLETE,
        )
        for ((body, expected) in cases) {
            val response = Json.parseToJsonElement(body).jsonObject
            val failure = runCatching { Json.decodeKitsuPublicCreatorCredits(response) }.exceptionOrNull()
            (failure as? KitsuPublicCreatorFailure)?.kind shouldBe expected
        }
        val notFound = Json.parseToJsonElement("""{"data":{"findMangaById":null}}""").jsonObject
        Json.decodeKitsuPublicCreatorCredits(notFound) shouldBe null
        val valid = Json.parseToJsonElement(
            """
                {"data":{"findMangaById":{"id":"1762","subtype":"manga","staff":{"nodes":[],"pageInfo":{"hasNextPage":false}}}}}
            """.trimIndent(),
        ).jsonObject
        Json.decodeKitsuPublicCreatorCredits(valid)?.id shouldBe "1762"
    }

    @Test
    fun `kitsu exposes account library capability`() = runTest {
        val provider = KitsuIntegrationProvider(
            KitsuCatalogProvider(
                FakeKitsuClient(
                    searchResult = Result.success(KitsuMangaResponse()),
                ),
            ),
        )

        (provider as Any is UserListProvider) shouldBe true
    }

    @Test
    fun `kitsu projects remote statuses formats and timestamps into unified library`() = runTest {
        val updatedAt = "2026-09-30T08:00:00Z"
        val provider = KitsuIntegrationProvider.forTest(
            delegate = KitsuCatalogProvider(
                FakeKitsuClient(
                    searchResult = Result.success(KitsuMangaResponse()),
                ),
            ),
            userLibraryApi = FakeKitsuUserLibraryApi(
                listOf(
                    KitsuUserListEntry(
                        manga = KitsuManga(
                            id = "42",
                            titles = KitsuMangaTitles(preferred = "Solo Leveling"),
                            chapterCount = 200,
                            staff = KitsuMangaStaffData(nodes = emptyList()),
                            posterImage = KitsuMangaPosters(
                                views = listOf(
                                    KitsuMangaPoster(
                                        name = "small",
                                        url = "",
                                    ),
                                ),
                                original = KitsuMangaPoster(
                                    name = "original",
                                    url = "https://example.com/solo.jpg",
                                ),
                            ),
                            description = mapOf("en" to "Hunters and gates."),
                            status = "FINISHED",
                            subtype = "MANHWA",
                            startDate = "2018-03-04",
                            endDate = "2021-12-29",
                            slug = "solo-leveling",
                            averageRating = 84.5,
                        ),
                        status = "PLANNED",
                        progress = 12.0,
                        score = 18.0,
                        updatedAt = updatedAt,
                    ),
                ),
            ),
        )

        val snapshot = (provider as UserListProvider).fetchLibrary().getOrThrow()
        snapshot.lists.map { it.key } shouldBe listOf(
            "kitsu:status:current",
            "kitsu:status:planned",
            "kitsu:status:completed",
            "kitsu:status:on_hold",
            "kitsu:status:dropped",
        )

        val entry = snapshot.entries.single()
        entry.item.provider shouldBe "kitsu"
        entry.item.providerId shouldBe "42"
        entry.item.format shouldBe CatalogItemFormat.MANHWA
        entry.item.score?.value shouldBe 84.5
        entry.item.score?.maxValue shouldBe 100.0
        entry.item.coverUrl shouldBe "https://example.com/solo.jpg"
        entry.listKeys shouldBe setOf("kitsu:status:planned")
        entry.status shouldBe LibraryStatus.PLANNING
        entry.remoteStatus shouldBe "planned"
        entry.progress shouldBe 12.0
        entry.score shouldBe 18.0
        entry.listedAt shouldBe Instant.parse(updatedAt).toEpochMilliseconds()
    }

    @Test
    fun `kitsu exposes provider specific rating capability`() = runTest {
        val provider = KitsuIntegrationProvider(
            KitsuCatalogProvider(
                FakeKitsuClient(
                    searchResult = Result.success(KitsuMangaResponse()),
                    detailResult = Result.success(
                        KitsuSingleMangaResponse(
                            data = KitsuMangaResource(
                                id = "1234",
                                type = "manga",
                                attributes = KitsuMangaAttributes(
                                    canonicalTitle = "Berserk",
                                    averageRating = "84.51",
                                ),
                            ),
                        ),
                    ),
                ),
            ),
        )

        (provider as Any is RatingsProvider) shouldBe true
        val rating = (provider as RatingsProvider).ratings("1234").getOrThrow().single()
        rating.providerId shouldBe "kitsu"
        rating.label shouldBe "Kitsu"
        rating.value shouldBe 84.51
        rating.scaleMax shouldBe 100.0
    }

    private class FakeKitsuUserLibraryApi(
        private val entries: List<KitsuUserListEntry>,
    ) : KitsuUserLibraryApi {
        override suspend fun getUserMangaList(): List<KitsuUserListEntry> = entries
    }

    private class FakeKitsuClient(
        private val searchResult: Result<KitsuMangaResponse>,
        private val detailResult: Result<KitsuSingleMangaResponse> =
            Result.failure(CatalogError.ItemNotFound("missing")),
    ) : KitsuClient {

        override suspend fun searchManga(
            query: String?,
            offset: Int,
            limit: Int,
            sort: String?,
            status: String?,
            genres: List<String>,
            subtype: String?,
        ): Result<KitsuMangaResponse> = searchResult

        override suspend fun getGenres(query: String?): Result<KitsuGenreResponse> =
            Result.success(KitsuGenreResponse())

        override suspend fun getTrendingManga(limit: Int): Result<KitsuMangaResponse> =
            Result.success(KitsuMangaResponse())

        override suspend fun getPopularManga(offset: Int, limit: Int): Result<KitsuMangaResponse> =
            Result.success(KitsuMangaResponse())

        override suspend fun getMangaDetails(kitsuId: String): Result<KitsuSingleMangaResponse> =
            detailResult
    }
}
