package tachiyomi.core.provider.runtime

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Test

class MangaAllLookupResponseProjectionTest {

    private val padding = "x".repeat(250 * 1024)
    private val dexSearch = "https://api.mangadex.org/manga?title=fixture&limit=25&offset=0".toHttpUrl()
    private val dexDetail = "https://api.mangadex.org/manga/11111111-2222-4333-8444-555555555555"
        .toHttpUrl().newBuilder()
        .addQueryParameter("includes[]", "author")
        .addQueryParameter("includes[]", "artist")
        .build()
    private val atsuSearch = "https://atsu.moe/collections/manga/documents/search".toHttpUrl().newBuilder()
        .addQueryParameter("q", "fixture")
        .addQueryParameter("query_by", "title,englishTitle,otherNames")
        .addQueryParameter("page", "1")
        .addQueryParameter("per_page", "24")
        .build()
    private val atsuDetail = "https://atsu.moe/api/manga/page?id=work".toHttpUrl()

    @Test
    fun `exact lookup routes preserve consumed bibliography and pagination facts`() {
        val dexRow = """{"id":"work","type":"manga","attributes":""" +
            """{"title":{"en":"Fixture"},"altTitles":[{"ja":"別名"}]}}"""
        val dexLarge = dexRow.replace("\"altTitles\"", "\"description\":\"$padding\",\"altTitles\"")
        val dexSearchBody = """{"result":"ok","total":3,"offset":0,"limit":25,"data":[$dexLarge,null,7]}"""
        val dexSearchExpected = """{"result":"ok","total":3,"offset":0,"limit":25,"data":[$dexRow,null,7]}"""
        val relations = """"relationships":[{"id":"person","type":"author","attributes":{"name":"Creator"}}]"""
        val detailRow = dexRow.dropLast(1) + "," + relations + "}"
        val largeDetailRow = dexLarge.dropLast(1) + "," + relations + "}"
        val atsuRow = """{"id":"work","title":"Fixture","englishTitle":"Other",""" +
            """"otherNames":["Alias"],"medium":"novel"}"""
        val atsuLarge = atsuRow.dropLast(1) + ",\"unused\":\"$padding\"}"
        val atsuDetailRow = """{"id":"work","title":"Fixture","otherNames":[],""" +
            """"authors":[{"name":"A","type":"Story"}]}"""
        val atsuDetailLarge = atsuDetailRow.dropLast(1) + ",\"unused\":\"$padding\"}"
        val fixtures = listOf(
            Triple(dexSearch, dexSearchBody, dexSearchExpected),
            Triple(dexDetail, """{"result":"ok","data":$largeDetailRow}""", """{"result":"ok","data":$detailRow}"""),
            Triple(
                atsuSearch,
                """{"found":2,"hits":[{"document":$atsuLarge},null]}""",
                """{"found":2,"hits":[{"document":$atsuRow},null]}""",
            ),
            Triple(atsuDetail, """{"mangaPage":$atsuDetailLarge}""", """{"mangaPage":$atsuDetailRow}"""),
        )
        for ((url, body, expected) in fixtures) {
            val shape = requireNotNull(MangaAllLookupResponseProjection.shape(ProviderHttpMethod.GET, url))
            val result = MangaAllLookupResponseProjection.project(
                body,
                ProviderHttpProtocol.MAX_RESPONSE_BODY_CHARS,
                shape,
            )
            Json.parseToJsonElement(result) shouldBe Json.parseToJsonElement(expected)
            runCatching { MangaAllLookupResponseProjection.project(body.dropLast(1), 1024, shape) }
                .isFailure shouldBe true
            MangaAllLookupResponseProjection.shape(
                ProviderHttpMethod.GET,
                url.newBuilder().addQueryParameter("unexpected", "1").build(),
            ) shouldBe null
            MangaAllLookupResponseProjection.shape(ProviderHttpMethod.POST, url) shouldBe null
        }
    }

    @Test
    fun `broker retains ordinary wire budget and requires reviewed generation flag`() = runBlocking {
        val body = """{"result":"ok","total":1,"offset":0,"limit":25,"data":[{"id":"work","type":"manga",
            "attributes":{"title":{"en":"Fixture"},"description":"$padding"}}]}"""
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("fixture")
                .body(body.toResponseBody())
                .build()
        }.build()
        for (reviewed in listOf(false, true)) {
            val id = "app.tsuzuki.mangaall"
            DefaultProviderHttpHostService(
                owner = ProviderResourceOwner(id, "lookup-projection"),
                resources = ProviderResourceStore(),
                policy = ProviderNetworkPolicy(setOf("https://api.mangadex.org"), allowLocalNetwork = false),
                cookieJar = ProviderHttpSessionStore().cookieJar(id),
                baseClient = client,
                mangaAllCode17InventoryProjection = reviewed,
            ).use { http ->
                val result = runCatching {
                    http.requestEncoded(ProviderHttpRequest(ProviderHttpMethod.GET, dexSearch.toString()))
                }
                result.isSuccess shouldBe reviewed
                if (reviewed) {
                    val envelope = result.getOrThrow()
                    (envelope.length <= ProviderHttpProtocol.MAX_RESPONSE_JSON_CHARS) shouldBe true
                    ProviderHttpProtocol.decodeResponse(envelope).body.contains("description") shouldBe false
                }
            }
        }
    }
}
