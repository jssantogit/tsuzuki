package tachiyomi.data.tsuzuki.anilist

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import tachiyomi.data.tsuzuki.anilist.client.AnilistGraphqlClient
import tachiyomi.domain.tsuzuki.catalog.model.CatalogError
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogQuery
import tachiyomi.domain.tsuzuki.catalog.model.CatalogSort

class AnilistCatalogProviderTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `search maps bibliographic fields and sends native GraphQL filters`() = runTest {
        val client = FakeAnilistGraphqlClient(pageResponse(media()))
        val provider = AnilistCatalogProvider(client, json)

        val page = provider.search(
            CatalogQuery(
                query = "  Solo Leveling  ",
                sort = CatalogSort.RELEVANCE,
                genres = listOf("Action"),
                format = CatalogItemFormat.MANHWA,
                offset = 0,
                limit = 20,
            ),
        ).getOrThrow()

        val item = page.items.single()
        item.provider shouldBe "anilist"
        item.providerId shouldBe "101"
        item.title shouldBe "Solo Leveling"
        item.format shouldBe CatalogItemFormat.MANHWA
        item.externalIds shouldBe mapOf("mal" to "202")
        item.authors shouldBe emptyList()
        item.artists shouldBe emptyList()
        item.synopsis shouldBe null
        item.coverUrl shouldBe "https://img.example/cover.jpg"
        item.bannerUrl shouldBe null
        item.startDate shouldBe "2018-03-04"
        item.tagEvidence.single().relevance shouldBe 95
        item.identityEvidence.single().sourceProvider shouldBe "anilist"
        page.hasNextPage shouldBe true
        page.totalCount shouldBe null

        client.lastQuery.contains("\$page") shouldBe true
        client.lastQuery.contains("idMal") shouldBe true
        client.lastQuery.contains("countryOfOrigin_in") shouldBe true
        client.lastQuery.contains("isAdult: false") shouldBe true
        client.lastVariables["search"]?.jsonPrimitive?.content shouldBe "Solo Leveling"
        client.lastVariables["sort"]?.jsonArray?.single()?.jsonPrimitive?.content shouldBe "SEARCH_MATCH"
        client.lastVariables["countryOfOrigins"]?.jsonArray?.map { it.jsonPrimitive.content } shouldBe listOf("KR")
        client.lastVariables["perPage"]?.jsonPrimitive?.content shouldBe "20"
    }

    @Test
    fun `search suppresses adult and unknown-adult media even if the API returns them`() = runTest {
        val adult = media(id = 102, idMal = 203).replace("\"isAdult\": false", "\"isAdult\": true")
        val unknownAdult = media(id = 103, idMal = 204).replace("\"isAdult\": false,", "\"isAdult\": null,")
        val client = FakeAnilistGraphqlClient(pageResponse(media(), adult, unknownAdult))
        val provider = AnilistCatalogProvider(client, json)

        val page = provider.search(CatalogQuery(query = "Solo Leveling")).getOrThrow()

        page.items.map { it.providerId } shouldBe listOf("101")
        client.lastQuery.contains("isAdult: false") shouldBe true
    }

    @Test
    fun `page rejects duplicate AniList ids and conflicting MAL claims atomically`() = runTest {
        val first = media(id = 101, idMal = 202)
        val second = media(id = 102, idMal = 202)
        val provider = AnilistCatalogProvider(FakeAnilistGraphqlClient(pageResponse(first, second)), json)

        val error = provider.search(CatalogQuery(query = "duplicate")).exceptionOrNull()
        (error is CatalogError.SerializationError) shouldBe true
    }

    @Test
    fun `details returns one provider-native work and rejects nonnumeric ids`() = runTest {
        val client = FakeAnilistGraphqlClient(mediaResponse(media()))
        val provider = AnilistCatalogProvider(client, json)

        val details = provider.getDetails("101").getOrThrow()
        details.providerId shouldBe "101"
        details.synopsis shouldBe "A hunter awakens a unique system."
        details.bannerUrl shouldBe "https://img.example/banner.jpg"
        details.authors shouldBe listOf("Chugong")
        details.artists shouldBe listOf("DUBU")
        client.lastQuery.lines().any { it.trim() == "isAdult" } shouldBe true
        (provider.getDetails("not-an-id").exceptionOrNull() is CatalogError.ItemNotFound) shouldBe true
    }

    @Test
    fun `details reject a response whose provider identity differs from the requested id`() = runTest {
        val client = FakeAnilistGraphqlClient(mediaResponse(media(id = 102)))
        val provider = AnilistCatalogProvider(client, json)

        (provider.getDetails("101").exceptionOrNull() is CatalogError.ItemNotFound) shouldBe true
        client.callCount shouldBe 1
    }

    @Test
    fun `details reject explicitly adult media`() = runTest {
        val adult = media().replace("\"isAdult\": false", "\"isAdult\": true")
        val provider = AnilistCatalogProvider(FakeAnilistGraphqlClient(mediaResponse(adult)), json)

        (provider.getDetails("101").exceptionOrNull() is CatalogError.ItemNotFound) shouldBe true
    }

    @Test
    fun `manhua filter includes mainland China and Taiwan`() = runTest {
        val client = FakeAnilistGraphqlClient(pageResponse())
        val provider = AnilistCatalogProvider(client, json)

        provider.search(CatalogQuery(format = CatalogItemFormat.MANHUA)).getOrThrow()

        client.lastVariables["countryOfOrigins"]?.jsonArray?.map { it.jsonPrimitive.content } shouldBe
            listOf("CN", "TW")
    }

    @Test
    fun `ratings query only the native average score field`() = runTest {
        val client = FakeAnilistGraphqlClient(
            mediaResponse("""{"id":101,"type":"MANGA","isAdult":false,"averageScore":84}"""),
        )
        val provider = AnilistCatalogProvider(client, json)

        val rating = provider.ratings("101").getOrThrow().single()

        rating.providerId shouldBe "anilist"
        rating.value shouldBe 84.0
        rating.scaleMax shouldBe 100.0
        client.lastQuery.contains("averageScore") shouldBe true
        client.hasParentIdentityFields("averageScore") shouldBe true
        client.lastQuery.contains("isAdult: false") shouldBe true
        client.lastQuery.contains("description") shouldBe false
        client.lastQuery.contains("staff") shouldBe false
    }

    @Test
    fun `rating-only lookup uses exact MAL id without promoting a crosswalk`() = runTest {
        val client = FakeAnilistGraphqlClient(mediaResponse(media()))
        val provider = AnilistCatalogProvider(client, json)
        val item = CatalogItem(
            provider = "mal",
            providerId = "202",
            title = "Solo Leveling",
            format = CatalogItemFormat.MANHWA,
        )

        val match = provider.ratingFor(item).getOrThrow()
        match?.externalId shouldBe "101"
        match?.verifiedIdentity shouldBe false
        match?.rating?.providerId shouldBe "anilist"
        match?.rating?.scaleMax shouldBe 100.0
        client.lastVariables["idMal"]?.jsonPrimitive?.content shouldBe "202"
        client.lastQuery.contains("query MangaRatingByMal(") shouldBe true
        client.lastQuery.contains("idMal: Int!") shouldBe true
        client.lastQuery.contains("Media(idMal:") shouldBe true
        client.lastQuery.contains("countryOfOrigin") shouldBe true
        client.lastQuery.contains("title { romaji english native }") shouldBe true
    }

    @Test
    fun `rating-only MAL lookup rejects a different catalog format without promoting the mapping`() = runTest {
        val client = FakeAnilistGraphqlClient(mediaResponse(media()))
        val provider = AnilistCatalogProvider(client, json)
        val item = CatalogItem(
            provider = "mal",
            providerId = "202",
            title = "Solo Leveling",
            format = CatalogItemFormat.MANGA,
        )

        provider.ratingFor(item).getOrThrow() shouldBe null
        client.lastVariables["idMal"]?.jsonPrimitive?.content shouldBe "202"
        client.callCount shouldBe 1
    }

    @Test
    fun `rating-only MAL lookup rejects conflicts and mismatched returned identities`() = runTest {
        val client = FakeAnilistGraphqlClient(mediaResponse(media(idMal = 999)))
        val provider = AnilistCatalogProvider(client, json)
        val item = CatalogItem(provider = "mal", providerId = "202", title = "Solo Leveling")

        provider.ratingFor(item).getOrThrow() shouldBe null
        provider.ratingFor(item.copy(hasIdentityConflict = true)).getOrThrow() shouldBe null
        client.callCount shouldBe 1
    }

    @Test
    fun `ratings reject an adult response even when the server ignores the query filter`() = runTest {
        val client = FakeAnilistGraphqlClient(
            mediaResponse("""{"id":101,"type":"MANGA","isAdult":true,"averageScore":84}"""),
        )
        val provider = AnilistCatalogProvider(client, json)

        (provider.ratings("101").exceptionOrNull() is CatalogError.ItemNotFound) shouldBe true
        client.callCount shouldBe 1
    }

    @Test
    fun `ratings reject a response for a different provider identity`() = runTest {
        val client = FakeAnilistGraphqlClient(
            mediaResponse("""{"id":102,"type":"MANGA","isAdult":false,"averageScore":84}"""),
        )
        val provider = AnilistCatalogProvider(client, json)

        (provider.ratings("101").exceptionOrNull() is CatalogError.ItemNotFound) shouldBe true
        client.callCount shouldBe 1
    }

    @Test
    fun `ratings reject scores outside AniList range`() = runTest {
        listOf(101, -1).forEach { score ->
            val client = FakeAnilistGraphqlClient(
                mediaResponse("""{"id":101,"type":"MANGA","isAdult":false,"averageScore":$score}"""),
            )
            val provider = AnilistCatalogProvider(client, json)

            (provider.ratings("101").exceptionOrNull() is CatalogError.SerializationError) shouldBe true
            client.callCount shouldBe 1
        }
    }

    @Test
    fun `related works expose only manga with relation provenance`() = runTest {
        val relationFields = """
            "relations": {
              "edges": [
                {
                  "relationType":"SEQUEL",
                  "node":{
                    "id":303,
                    "idMal":404,
                    "type":"MANGA",
                    "format":"MANGA",
                    "countryOfOrigin":"JP",
                    "isAdult":false,
                    "title":{"romaji":"Next Work"}
                  }
                },
                {
                  "relationType":"ADAPTATION",
                  "node":{
                    "id":304,
                    "type":"ANIME",
                    "format":"TV",
                    "title":{"romaji":"Anime Adaptation"}
                  }
                },
                {
                  "relationType":"SEQUEL",
                  "node":{
                    "id":305,
                    "type":"MANGA",
                    "format":"MANGA",
                    "countryOfOrigin":"JP",
                    "isAdult":true,
                    "title":{"romaji":"Adult sequel"}
                  }
                }
              ]
            },
            "staff":
        """.trimIndent()
        val client = FakeAnilistGraphqlClient(mediaResponse(media().replace("\"staff\":", relationFields)))
        val provider = AnilistCatalogProvider(client, json)

        val related = provider.relatedWorks("101").getOrThrow()
        related.size shouldBe 1
        related.single().item.providerId shouldBe "303"
        related.single().relationType shouldBe "SEQUEL"
        related.single().item.externalIds shouldBe mapOf("mal" to "404")
        client.hasParentIdentityFields("relations") shouldBe true
    }

    @Test
    fun `related works reject a response for a different parent identity`() = runTest {
        val client = FakeAnilistGraphqlClient(mediaResponse(media(id = 102)))
        val provider = AnilistCatalogProvider(client, json)

        (provider.relatedWorks("101").exceptionOrNull() is CatalogError.ItemNotFound) shouldBe true
        client.callCount shouldBe 1
    }

    @Test
    fun `recommendations preserve source ratings and obey caller limit`() = runTest {
        val recommendationFields = """
            "recommendations": {
              "nodes": [
                {
                  "rating":12,
                  "mediaRecommendation":{
                    "id":501,
                    "type":"MANGA",
                    "format":"MANGA",
                    "countryOfOrigin":"JP",
                    "isAdult":true,
                    "title":{"romaji":"Adult recommendation"}
                  }
                },
                {
                  "rating":8,
                  "mediaRecommendation":{
                    "id":502,
                    "type":"MANGA",
                    "format":"MANGA",
                    "countryOfOrigin":"JP",
                    "isAdult":false,
                    "title":{"romaji":"Recommended Two"}
                  }
                }
              ]
            },
            "staff":
        """.trimIndent()
        val client = FakeAnilistGraphqlClient(mediaResponse(media().replace("\"staff\":", recommendationFields)))
        val provider = AnilistCatalogProvider(client, json)

        val recommendations = provider.recommendations("101", limit = 1).getOrThrow()
        recommendations.size shouldBe 1
        recommendations.single().item.providerId shouldBe "502"
        recommendations.single().recommendationRating shouldBe 8
        client.hasParentIdentityFields("recommendations") shouldBe true
    }

    @Test
    fun `recommendations reject a response for a different parent identity`() = runTest {
        val client = FakeAnilistGraphqlClient(mediaResponse(media(id = 102)))
        val provider = AnilistCatalogProvider(client, json)

        (provider.recommendations("101", limit = 5).exceptionOrNull() is CatalogError.ItemNotFound) shouldBe true
        client.callCount shouldBe 1
    }

    @Test
    fun `pagination rejects a response for a different page number`() = runTest {
        val client = FakeAnilistGraphqlClient(pageResponse(media(), currentPage = 2))
        val provider = AnilistCatalogProvider(client, json)

        val error = provider.search(CatalogQuery(offset = 0, limit = 50)).exceptionOrNull()

        (error is CatalogError.SerializationError) shouldBe true
        client.callCount shouldBe 1
    }

    @Test
    fun `pagination safely stops for an offset that would overflow the page number`() = runTest {
        val client = FakeAnilistGraphqlClient(pageResponse(media()))
        val provider = AnilistCatalogProvider(client, json)

        val page = provider.search(CatalogQuery(offset = Int.MAX_VALUE, limit = 1)).getOrThrow()

        page.items shouldBe emptyList()
        page.hasNextPage shouldBe false
        client.callCount shouldBe 0
    }

    @Test
    fun `pagination caps the final page at the documented traversal depth`() = runTest {
        val client = FakeAnilistGraphqlClient(pageResponse(media(), currentPage = 100))
        val provider = AnilistCatalogProvider(client, json)

        val page = provider.search(CatalogQuery(offset = 4_950, limit = 50)).getOrThrow()

        client.lastVariables["page"]?.jsonPrimitive?.content shouldBe "100"
        page.items.size shouldBe 1
        page.hasNextPage shouldBe false
    }

    @Test
    fun `pagination stops at the last full page when page size does not divide depth`() = runTest {
        val previousClient = FakeAnilistGraphqlClient(pageResponse(media(), currentPage = 165))
        val previousProvider = AnilistCatalogProvider(previousClient, json)
        val previousPage = previousProvider.search(CatalogQuery(offset = 4_920, limit = 30)).getOrThrow()

        previousPage.hasNextPage shouldBe true

        val lastClient = FakeAnilistGraphqlClient(pageResponse(media(), currentPage = 166))
        val lastProvider = AnilistCatalogProvider(lastClient, json)
        val lastPage = lastProvider.search(CatalogQuery(offset = 4_950, limit = 30)).getOrThrow()

        lastPage.hasNextPage shouldBe false
        lastClient.lastVariables["page"]?.jsonPrimitive?.content shouldBe "166"
    }

    @Test
    fun `pagination does not request a page beyond the documented traversal depth`() = runTest {
        val client = FakeAnilistGraphqlClient(pageResponse(media()))
        val provider = AnilistCatalogProvider(client, json)

        val page = provider.search(CatalogQuery(offset = 5_000, limit = 50)).getOrThrow()

        page.items shouldBe emptyList()
        page.hasNextPage shouldBe false
        client.callCount shouldBe 0
    }

    @Test
    fun `pagination rejects unaligned offsets and page sizes above the API maximum`() = runTest {
        val client = FakeAnilistGraphqlClient(pageResponse(media()))
        val provider = AnilistCatalogProvider(client, json)

        (
            provider.search(CatalogQuery(offset = 1, limit = 20)).exceptionOrNull() is CatalogError.ProviderUnavailable
            ) shouldBe true
        (
            provider.search(CatalogQuery(offset = 0, limit = 51)).exceptionOrNull() is CatalogError.ProviderUnavailable
            ) shouldBe true
        client.callCount shouldBe 0
    }

    private fun pageResponse(
        vararg rows: String,
        currentPage: Int = 1,
        hasNextPage: Boolean = true,
    ): JsonObject {
        val searchRows = rows.map { row ->
            row
                .replace(",\n  \"description\": \"A hunter awakens a unique system.\"", "")
                .replace(",\n  \"bannerImage\": \"https://img.example/banner.jpg\"", "")
                .substringBefore(",\n  \"staff\":") + "\n}"
        }
        return parse(
            """
            {
              "Page": {
                "pageInfo": {"currentPage": $currentPage, "hasNextPage": $hasNextPage},
                "media": [${searchRows.joinToString(",")}]
              }
            }
            """,
        )
    }

    private fun mediaResponse(row: String): JsonObject = parse("""{"Media":$row}""")

    private fun media(
        id: Int = 101,
        idMal: Int = 202,
    ): String = """
        {
          "id": $id,
          "idMal": $idMal,
          "type": "MANGA",
          "format": "MANGA",
          "countryOfOrigin": "KR",
          "status": "RELEASING",
          "isAdult": false,
          "title": {"romaji":"Solo Leveling","english":"Solo Leveling","native":"나 혼자만 레벨업"},
          "description": "A hunter awakens a unique system.",
          "coverImage": {"large":"https://img.example/cover.jpg"},
          "bannerImage": "https://img.example/banner.jpg",
          "startDate": {"year":2018,"month":3,"day":4},
          "averageScore": 84,
          "popularity": 100000,
          "favourites": 2000,
          "chapters": 200,
          "volumes": 10,
          "genres": ["Action"],
          "tags": [
            {
              "id":3,
              "name":"System",
              "rank":95,
              "isMediaSpoiler":false,
              "isGeneralSpoiler":false,
              "isAdult":false,
              "category":"Theme"
            }
          ],
          "staff": {
            "edges": [
              {"role":"Story","node":{"id":7,"name":{"full":"Chugong"}}},
              {"role":"Art","node":{"id":8,"name":{"full":"DUBU"}}}
            ]
          }
        }
    """.trimIndent()

    private fun FakeAnilistGraphqlClient.hasParentIdentityFields(nextField: String): Boolean =
        lastQuery.contains(
            listOf("id", "type", "isAdult", nextField)
                .joinToString("\n") { "                    $it" },
        )

    private fun parse(value: String): JsonObject = json.parseToJsonElement(value).jsonObject

    private class FakeAnilistGraphqlClient(
        private val response: JsonObject,
    ) : AnilistGraphqlClient {
        var lastQuery: String = ""
        var lastVariables: JsonObject = buildJsonObject {}
        var callCount: Int = 0

        override suspend fun execute(query: String, variables: JsonObject): Result<JsonObject> {
            callCount++
            lastQuery = query
            lastVariables = variables
            return Result.success(response)
        }
    }
}
}idMal: Int!)") shouldBe true
        client.lastQuery.contains("Media(idMal: ${'
        val client = FakeAnilistGraphqlClient(mediaResponse(media(idMal = 999)))
        val provider = AnilistCatalogProvider(client, json)
        val item = CatalogItem(provider = "mal", providerId = "202", title = "Solo Leveling")

        provider.ratingFor(item).getOrThrow() shouldBe null
        provider.ratingFor(item.copy(hasIdentityConflict = true)).getOrThrow() shouldBe null
        client.callCount shouldBe 1
    }

    @Test
    fun `ratings reject an adult response even when the server ignores the query filter`() = runTest {
        val client = FakeAnilistGraphqlClient(
            mediaResponse("""{"id":101,"type":"MANGA","isAdult":true,"averageScore":84}"""),
        )
        val provider = AnilistCatalogProvider(client, json)

        (provider.ratings("101").exceptionOrNull() is CatalogError.ItemNotFound) shouldBe true
        client.callCount shouldBe 1
    }

    @Test
    fun `ratings reject a response for a different provider identity`() = runTest {
        val client = FakeAnilistGraphqlClient(
            mediaResponse("""{"id":102,"type":"MANGA","isAdult":false,"averageScore":84}"""),
        )
        val provider = AnilistCatalogProvider(client, json)

        (provider.ratings("101").exceptionOrNull() is CatalogError.ItemNotFound) shouldBe true
        client.callCount shouldBe 1
    }

    @Test
    fun `ratings reject scores outside AniList range`() = runTest {
        listOf(101, -1).forEach { score ->
            val client = FakeAnilistGraphqlClient(
                mediaResponse("""{"id":101,"type":"MANGA","isAdult":false,"averageScore":$score}"""),
            )
            val provider = AnilistCatalogProvider(client, json)

            (provider.ratings("101").exceptionOrNull() is CatalogError.SerializationError) shouldBe true
            client.callCount shouldBe 1
        }
    }

    @Test
    fun `related works expose only manga with relation provenance`() = runTest {
        val relationFields = """
            "relations": {
              "edges": [
                {
                  "relationType":"SEQUEL",
                  "node":{
                    "id":303,
                    "idMal":404,
                    "type":"MANGA",
                    "format":"MANGA",
                    "countryOfOrigin":"JP",
                    "isAdult":false,
                    "title":{"romaji":"Next Work"}
                  }
                },
                {
                  "relationType":"ADAPTATION",
                  "node":{
                    "id":304,
                    "type":"ANIME",
                    "format":"TV",
                    "title":{"romaji":"Anime Adaptation"}
                  }
                },
                {
                  "relationType":"SEQUEL",
                  "node":{
                    "id":305,
                    "type":"MANGA",
                    "format":"MANGA",
                    "countryOfOrigin":"JP",
                    "isAdult":true,
                    "title":{"romaji":"Adult sequel"}
                  }
                }
              ]
            },
            "staff":
        """.trimIndent()
        val client = FakeAnilistGraphqlClient(mediaResponse(media().replace("\"staff\":", relationFields)))
        val provider = AnilistCatalogProvider(client, json)

        val related = provider.relatedWorks("101").getOrThrow()
        related.size shouldBe 1
        related.single().item.providerId shouldBe "303"
        related.single().relationType shouldBe "SEQUEL"
        related.single().item.externalIds shouldBe mapOf("mal" to "404")
        client.hasParentIdentityFields("relations") shouldBe true
    }

    @Test
    fun `related works reject a response for a different parent identity`() = runTest {
        val client = FakeAnilistGraphqlClient(mediaResponse(media(id = 102)))
        val provider = AnilistCatalogProvider(client, json)

        (provider.relatedWorks("101").exceptionOrNull() is CatalogError.ItemNotFound) shouldBe true
        client.callCount shouldBe 1
    }

    @Test
    fun `recommendations preserve source ratings and obey caller limit`() = runTest {
        val recommendationFields = """
            "recommendations": {
              "nodes": [
                {
                  "rating":12,
                  "mediaRecommendation":{
                    "id":501,
                    "type":"MANGA",
                    "format":"MANGA",
                    "countryOfOrigin":"JP",
                    "isAdult":true,
                    "title":{"romaji":"Adult recommendation"}
                  }
                },
                {
                  "rating":8,
                  "mediaRecommendation":{
                    "id":502,
                    "type":"MANGA",
                    "format":"MANGA",
                    "countryOfOrigin":"JP",
                    "isAdult":false,
                    "title":{"romaji":"Recommended Two"}
                  }
                }
              ]
            },
            "staff":
        """.trimIndent()
        val client = FakeAnilistGraphqlClient(mediaResponse(media().replace("\"staff\":", recommendationFields)))
        val provider = AnilistCatalogProvider(client, json)

        val recommendations = provider.recommendations("101", limit = 1).getOrThrow()
        recommendations.size shouldBe 1
        recommendations.single().item.providerId shouldBe "502"
        recommendations.single().recommendationRating shouldBe 8
        client.hasParentIdentityFields("recommendations") shouldBe true
    }

    @Test
    fun `recommendations reject a response for a different parent identity`() = runTest {
        val client = FakeAnilistGraphqlClient(mediaResponse(media(id = 102)))
        val provider = AnilistCatalogProvider(client, json)

        (provider.recommendations("101", limit = 5).exceptionOrNull() is CatalogError.ItemNotFound) shouldBe true
        client.callCount shouldBe 1
    }

    @Test
    fun `pagination rejects a response for a different page number`() = runTest {
        val client = FakeAnilistGraphqlClient(pageResponse(media(), currentPage = 2))
        val provider = AnilistCatalogProvider(client, json)

        val error = provider.search(CatalogQuery(offset = 0, limit = 50)).exceptionOrNull()

        (error is CatalogError.SerializationError) shouldBe true
        client.callCount shouldBe 1
    }

    @Test
    fun `pagination safely stops for an offset that would overflow the page number`() = runTest {
        val client = FakeAnilistGraphqlClient(pageResponse(media()))
        val provider = AnilistCatalogProvider(client, json)

        val page = provider.search(CatalogQuery(offset = Int.MAX_VALUE, limit = 1)).getOrThrow()

        page.items shouldBe emptyList()
        page.hasNextPage shouldBe false
        client.callCount shouldBe 0
    }

    @Test
    fun `pagination caps the final page at the documented traversal depth`() = runTest {
        val client = FakeAnilistGraphqlClient(pageResponse(media(), currentPage = 100))
        val provider = AnilistCatalogProvider(client, json)

        val page = provider.search(CatalogQuery(offset = 4_950, limit = 50)).getOrThrow()

        client.lastVariables["page"]?.jsonPrimitive?.content shouldBe "100"
        page.items.size shouldBe 1
        page.hasNextPage shouldBe false
    }

    @Test
    fun `pagination stops at the last full page when page size does not divide depth`() = runTest {
        val previousClient = FakeAnilistGraphqlClient(pageResponse(media(), currentPage = 165))
        val previousProvider = AnilistCatalogProvider(previousClient, json)
        val previousPage = previousProvider.search(CatalogQuery(offset = 4_920, limit = 30)).getOrThrow()

        previousPage.hasNextPage shouldBe true

        val lastClient = FakeAnilistGraphqlClient(pageResponse(media(), currentPage = 166))
        val lastProvider = AnilistCatalogProvider(lastClient, json)
        val lastPage = lastProvider.search(CatalogQuery(offset = 4_950, limit = 30)).getOrThrow()

        lastPage.hasNextPage shouldBe false
        lastClient.lastVariables["page"]?.jsonPrimitive?.content shouldBe "166"
    }

    @Test
    fun `pagination does not request a page beyond the documented traversal depth`() = runTest {
        val client = FakeAnilistGraphqlClient(pageResponse(media()))
        val provider = AnilistCatalogProvider(client, json)

        val page = provider.search(CatalogQuery(offset = 5_000, limit = 50)).getOrThrow()

        page.items shouldBe emptyList()
        page.hasNextPage shouldBe false
        client.callCount shouldBe 0
    }

    @Test
    fun `pagination rejects unaligned offsets and page sizes above the API maximum`() = runTest {
        val client = FakeAnilistGraphqlClient(pageResponse(media()))
        val provider = AnilistCatalogProvider(client, json)

        (
            provider.search(CatalogQuery(offset = 1, limit = 20)).exceptionOrNull() is CatalogError.ProviderUnavailable
            ) shouldBe true
        (
            provider.search(CatalogQuery(offset = 0, limit = 51)).exceptionOrNull() is CatalogError.ProviderUnavailable
            ) shouldBe true
        client.callCount shouldBe 0
    }

    private fun pageResponse(
        vararg rows: String,
        currentPage: Int = 1,
        hasNextPage: Boolean = true,
    ): JsonObject {
        val searchRows = rows.map { row ->
            row
                .replace(",\n  \"description\": \"A hunter awakens a unique system.\"", "")
                .replace(",\n  \"bannerImage\": \"https://img.example/banner.jpg\"", "")
                .substringBefore(",\n  \"staff\":") + "\n}"
        }
        return parse(
            """
            {
              "Page": {
                "pageInfo": {"currentPage": $currentPage, "hasNextPage": $hasNextPage},
                "media": [${searchRows.joinToString(",")}]
              }
            }
            """,
        )
    }

    private fun mediaResponse(row: String): JsonObject = parse("""{"Media":$row}""")

    private fun media(
        id: Int = 101,
        idMal: Int = 202,
    ): String = """
        {
          "id": $id,
          "idMal": $idMal,
          "type": "MANGA",
          "format": "MANGA",
          "countryOfOrigin": "KR",
          "status": "RELEASING",
          "isAdult": false,
          "title": {"romaji":"Solo Leveling","english":"Solo Leveling","native":"나 혼자만 레벨업"},
          "description": "A hunter awakens a unique system.",
          "coverImage": {"large":"https://img.example/cover.jpg"},
          "bannerImage": "https://img.example/banner.jpg",
          "startDate": {"year":2018,"month":3,"day":4},
          "averageScore": 84,
          "popularity": 100000,
          "favourites": 2000,
          "chapters": 200,
          "volumes": 10,
          "genres": ["Action"],
          "tags": [
            {
              "id":3,
              "name":"System",
              "rank":95,
              "isMediaSpoiler":false,
              "isGeneralSpoiler":false,
              "isAdult":false,
              "category":"Theme"
            }
          ],
          "staff": {
            "edges": [
              {"role":"Story","node":{"id":7,"name":{"full":"Chugong"}}},
              {"role":"Art","node":{"id":8,"name":{"full":"DUBU"}}}
            ]
          }
        }
    """.trimIndent()

    private fun FakeAnilistGraphqlClient.hasParentIdentityFields(nextField: String): Boolean =
        lastQuery.contains(
            listOf("id", "type", "isAdult", nextField)
                .joinToString("\n") { "                    $it" },
        )

    private fun parse(value: String): JsonObject = json.parseToJsonElement(value).jsonObject

    private class FakeAnilistGraphqlClient(
        private val response: JsonObject,
    ) : AnilistGraphqlClient {
        var lastQuery: String = ""
        var lastVariables: JsonObject = buildJsonObject {}
        var callCount: Int = 0

        override suspend fun execute(query: String, variables: JsonObject): Result<JsonObject> {
            callCount++
            lastQuery = query
            lastVariables = variables
            return Result.success(response)
        }
    }
}
}idMal, type: MANGA, isAdult: false)") shouldBe true
        client.lastQuery.contains("countryOfOrigin") shouldBe true
        client.lastQuery.contains("title { romaji english native }") shouldBe true
    }

    @Test
    fun `rating-only MAL lookup rejects a different catalog format without promoting the mapping`() = runTest {
        val client = FakeAnilistGraphqlClient(mediaResponse(media()))
        val provider = AnilistCatalogProvider(client, json)
        val item = CatalogItem(
            provider = "mal",
            providerId = "202",
            title = "Solo Leveling",
            format = CatalogItemFormat.MANGA,
        )

        provider.ratingFor(item).getOrThrow() shouldBe null
        client.lastVariables["idMal"]?.jsonPrimitive?.content shouldBe "202"
        client.callCount shouldBe 1
    }

    @Test
    fun `rating-only MAL lookup rejects conflicts and mismatched returned identities`() = runTest {
        val client = FakeAnilistGraphqlClient(mediaResponse(media(idMal = 999)))
        val provider = AnilistCatalogProvider(client, json)
        val item = CatalogItem(provider = "mal", providerId = "202", title = "Solo Leveling")

        provider.ratingFor(item).getOrThrow() shouldBe null
        provider.ratingFor(item.copy(hasIdentityConflict = true)).getOrThrow() shouldBe null
        client.callCount shouldBe 1
    }

    @Test
    fun `ratings reject an adult response even when the server ignores the query filter`() = runTest {
        val client = FakeAnilistGraphqlClient(
            mediaResponse("""{"id":101,"type":"MANGA","isAdult":true,"averageScore":84}"""),
        )
        val provider = AnilistCatalogProvider(client, json)

        (provider.ratings("101").exceptionOrNull() is CatalogError.ItemNotFound) shouldBe true
        client.callCount shouldBe 1
    }

    @Test
    fun `ratings reject a response for a different provider identity`() = runTest {
        val client = FakeAnilistGraphqlClient(
            mediaResponse("""{"id":102,"type":"MANGA","isAdult":false,"averageScore":84}"""),
        )
        val provider = AnilistCatalogProvider(client, json)

        (provider.ratings("101").exceptionOrNull() is CatalogError.ItemNotFound) shouldBe true
        client.callCount shouldBe 1
    }

    @Test
    fun `ratings reject scores outside AniList range`() = runTest {
        listOf(101, -1).forEach { score ->
            val client = FakeAnilistGraphqlClient(
                mediaResponse("""{"id":101,"type":"MANGA","isAdult":false,"averageScore":$score}"""),
            )
            val provider = AnilistCatalogProvider(client, json)

            (provider.ratings("101").exceptionOrNull() is CatalogError.SerializationError) shouldBe true
            client.callCount shouldBe 1
        }
    }

    @Test
    fun `related works expose only manga with relation provenance`() = runTest {
        val relationFields = """
            "relations": {
              "edges": [
                {
                  "relationType":"SEQUEL",
                  "node":{
                    "id":303,
                    "idMal":404,
                    "type":"MANGA",
                    "format":"MANGA",
                    "countryOfOrigin":"JP",
                    "isAdult":false,
                    "title":{"romaji":"Next Work"}
                  }
                },
                {
                  "relationType":"ADAPTATION",
                  "node":{
                    "id":304,
                    "type":"ANIME",
                    "format":"TV",
                    "title":{"romaji":"Anime Adaptation"}
                  }
                },
                {
                  "relationType":"SEQUEL",
                  "node":{
                    "id":305,
                    "type":"MANGA",
                    "format":"MANGA",
                    "countryOfOrigin":"JP",
                    "isAdult":true,
                    "title":{"romaji":"Adult sequel"}
                  }
                }
              ]
            },
            "staff":
        """.trimIndent()
        val client = FakeAnilistGraphqlClient(mediaResponse(media().replace("\"staff\":", relationFields)))
        val provider = AnilistCatalogProvider(client, json)

        val related = provider.relatedWorks("101").getOrThrow()
        related.size shouldBe 1
        related.single().item.providerId shouldBe "303"
        related.single().relationType shouldBe "SEQUEL"
        related.single().item.externalIds shouldBe mapOf("mal" to "404")
        client.hasParentIdentityFields("relations") shouldBe true
    }

    @Test
    fun `related works reject a response for a different parent identity`() = runTest {
        val client = FakeAnilistGraphqlClient(mediaResponse(media(id = 102)))
        val provider = AnilistCatalogProvider(client, json)

        (provider.relatedWorks("101").exceptionOrNull() is CatalogError.ItemNotFound) shouldBe true
        client.callCount shouldBe 1
    }

    @Test
    fun `recommendations preserve source ratings and obey caller limit`() = runTest {
        val recommendationFields = """
            "recommendations": {
              "nodes": [
                {
                  "rating":12,
                  "mediaRecommendation":{
                    "id":501,
                    "type":"MANGA",
                    "format":"MANGA",
                    "countryOfOrigin":"JP",
                    "isAdult":true,
                    "title":{"romaji":"Adult recommendation"}
                  }
                },
                {
                  "rating":8,
                  "mediaRecommendation":{
                    "id":502,
                    "type":"MANGA",
                    "format":"MANGA",
                    "countryOfOrigin":"JP",
                    "isAdult":false,
                    "title":{"romaji":"Recommended Two"}
                  }
                }
              ]
            },
            "staff":
        """.trimIndent()
        val client = FakeAnilistGraphqlClient(mediaResponse(media().replace("\"staff\":", recommendationFields)))
        val provider = AnilistCatalogProvider(client, json)

        val recommendations = provider.recommendations("101", limit = 1).getOrThrow()
        recommendations.size shouldBe 1
        recommendations.single().item.providerId shouldBe "502"
        recommendations.single().recommendationRating shouldBe 8
        client.hasParentIdentityFields("recommendations") shouldBe true
    }

    @Test
    fun `recommendations reject a response for a different parent identity`() = runTest {
        val client = FakeAnilistGraphqlClient(mediaResponse(media(id = 102)))
        val provider = AnilistCatalogProvider(client, json)

        (provider.recommendations("101", limit = 5).exceptionOrNull() is CatalogError.ItemNotFound) shouldBe true
        client.callCount shouldBe 1
    }

    @Test
    fun `pagination rejects a response for a different page number`() = runTest {
        val client = FakeAnilistGraphqlClient(pageResponse(media(), currentPage = 2))
        val provider = AnilistCatalogProvider(client, json)

        val error = provider.search(CatalogQuery(offset = 0, limit = 50)).exceptionOrNull()

        (error is CatalogError.SerializationError) shouldBe true
        client.callCount shouldBe 1
    }

    @Test
    fun `pagination safely stops for an offset that would overflow the page number`() = runTest {
        val client = FakeAnilistGraphqlClient(pageResponse(media()))
        val provider = AnilistCatalogProvider(client, json)

        val page = provider.search(CatalogQuery(offset = Int.MAX_VALUE, limit = 1)).getOrThrow()

        page.items shouldBe emptyList()
        page.hasNextPage shouldBe false
        client.callCount shouldBe 0
    }

    @Test
    fun `pagination caps the final page at the documented traversal depth`() = runTest {
        val client = FakeAnilistGraphqlClient(pageResponse(media(), currentPage = 100))
        val provider = AnilistCatalogProvider(client, json)

        val page = provider.search(CatalogQuery(offset = 4_950, limit = 50)).getOrThrow()

        client.lastVariables["page"]?.jsonPrimitive?.content shouldBe "100"
        page.items.size shouldBe 1
        page.hasNextPage shouldBe false
    }

    @Test
    fun `pagination stops at the last full page when page size does not divide depth`() = runTest {
        val previousClient = FakeAnilistGraphqlClient(pageResponse(media(), currentPage = 165))
        val previousProvider = AnilistCatalogProvider(previousClient, json)
        val previousPage = previousProvider.search(CatalogQuery(offset = 4_920, limit = 30)).getOrThrow()

        previousPage.hasNextPage shouldBe true

        val lastClient = FakeAnilistGraphqlClient(pageResponse(media(), currentPage = 166))
        val lastProvider = AnilistCatalogProvider(lastClient, json)
        val lastPage = lastProvider.search(CatalogQuery(offset = 4_950, limit = 30)).getOrThrow()

        lastPage.hasNextPage shouldBe false
        lastClient.lastVariables["page"]?.jsonPrimitive?.content shouldBe "166"
    }

    @Test
    fun `pagination does not request a page beyond the documented traversal depth`() = runTest {
        val client = FakeAnilistGraphqlClient(pageResponse(media()))
        val provider = AnilistCatalogProvider(client, json)

        val page = provider.search(CatalogQuery(offset = 5_000, limit = 50)).getOrThrow()

        page.items shouldBe emptyList()
        page.hasNextPage shouldBe false
        client.callCount shouldBe 0
    }

    @Test
    fun `pagination rejects unaligned offsets and page sizes above the API maximum`() = runTest {
        val client = FakeAnilistGraphqlClient(pageResponse(media()))
        val provider = AnilistCatalogProvider(client, json)

        (
            provider.search(CatalogQuery(offset = 1, limit = 20)).exceptionOrNull() is CatalogError.ProviderUnavailable
            ) shouldBe true
        (
            provider.search(CatalogQuery(offset = 0, limit = 51)).exceptionOrNull() is CatalogError.ProviderUnavailable
            ) shouldBe true
        client.callCount shouldBe 0
    }

    private fun pageResponse(
        vararg rows: String,
        currentPage: Int = 1,
        hasNextPage: Boolean = true,
    ): JsonObject {
        val searchRows = rows.map { row ->
            row
                .replace(",\n  \"description\": \"A hunter awakens a unique system.\"", "")
                .replace(",\n  \"bannerImage\": \"https://img.example/banner.jpg\"", "")
                .substringBefore(",\n  \"staff\":") + "\n}"
        }
        return parse(
            """
            {
              "Page": {
                "pageInfo": {"currentPage": $currentPage, "hasNextPage": $hasNextPage},
                "media": [${searchRows.joinToString(",")}]
              }
            }
            """,
        )
    }

    private fun mediaResponse(row: String): JsonObject = parse("""{"Media":$row}""")

    private fun media(
        id: Int = 101,
        idMal: Int = 202,
    ): String = """
        {
          "id": $id,
          "idMal": $idMal,
          "type": "MANGA",
          "format": "MANGA",
          "countryOfOrigin": "KR",
          "status": "RELEASING",
          "isAdult": false,
          "title": {"romaji":"Solo Leveling","english":"Solo Leveling","native":"나 혼자만 레벨업"},
          "description": "A hunter awakens a unique system.",
          "coverImage": {"large":"https://img.example/cover.jpg"},
          "bannerImage": "https://img.example/banner.jpg",
          "startDate": {"year":2018,"month":3,"day":4},
          "averageScore": 84,
          "popularity": 100000,
          "favourites": 2000,
          "chapters": 200,
          "volumes": 10,
          "genres": ["Action"],
          "tags": [
            {
              "id":3,
              "name":"System",
              "rank":95,
              "isMediaSpoiler":false,
              "isGeneralSpoiler":false,
              "isAdult":false,
              "category":"Theme"
            }
          ],
          "staff": {
            "edges": [
              {"role":"Story","node":{"id":7,"name":{"full":"Chugong"}}},
              {"role":"Art","node":{"id":8,"name":{"full":"DUBU"}}}
            ]
          }
        }
    """.trimIndent()

    private fun FakeAnilistGraphqlClient.hasParentIdentityFields(nextField: String): Boolean =
        lastQuery.contains(
            listOf("id", "type", "isAdult", nextField)
                .joinToString("\n") { "                    $it" },
        )

    private fun parse(value: String): JsonObject = json.parseToJsonElement(value).jsonObject

    private class FakeAnilistGraphqlClient(
        private val response: JsonObject,
    ) : AnilistGraphqlClient {
        var lastQuery: String = ""
        var lastVariables: JsonObject = buildJsonObject {}
        var callCount: Int = 0

        override suspend fun execute(query: String, variables: JsonObject): Result<JsonObject> {
            callCount++
            lastQuery = query
            lastVariables = variables
            return Result.success(response)
        }
    }
}
