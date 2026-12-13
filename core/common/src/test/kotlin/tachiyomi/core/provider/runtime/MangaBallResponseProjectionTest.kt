package tachiyomi.core.provider.runtime

import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.Test

class MangaBallResponseProjectionTest {

    @Test
    fun `only exact reviewed MangaALL inventory endpoint is eligible`() {
        val url = "https://mangaball.net/api/v1/chapter/chapter-listing-by-title-id".toHttpUrl()
        val provider = "app.tsuzuki.mangaall"
        val post = ProviderHttpMethod.POST
        MangaBallResponseProjection.applies(provider, post, url) shouldBe true
        MangaBallResponseProjection.applies("org.example.other", post, url) shouldBe false
        MangaBallResponseProjection.applies(provider, ProviderHttpMethod.GET, url) shouldBe false
        MangaBallResponseProjection.applies(provider, post, url.newBuilder().port(444).build()) shouldBe false
        MangaBallResponseProjection.applies(provider, post, url.newBuilder().query("other=1").build()) shouldBe false
        MangaBallResponseProjection.applies(provider, post, url.newBuilder().host("other.test").build()) shouldBe false
    }

    @Test
    fun `oversize grouped response preserves all translation and parent evidence`() {
        val padding = "x".repeat(200 * 1024)
        val original = """
            {
              "code":200,
              "ALL_CHAPTERS":[
                {
                  "number_float":12.5,"number":"12.5","title":"Title","volume":2,
                  "created_at":"2026-01-01","unused":"$padding",
                  "translations":[
                    {"id":"a","title_id":"work","language":"en","group":{"name":"A","extra":"unused"}},
                    {"id":"b","title_id":"foreign","lang":"pt-pt","name":"Nome","created_at":"2026-01-02"}
                  ]
                }
              ]
            }
        """.trimIndent()
        val expected = """
            {
              "code":200,
              "ALL_CHAPTERS":[
                {
                  "number_float":12.5,"number":"12.5","title":"Title","volume":2,
                  "created_at":"2026-01-01",
                  "translations":[
                    {"id":"a","title_id":"work","language":"en","group":{"name":"A"}},
                    {"id":"b","title_id":"foreign","lang":"pt-pt","name":"Nome","created_at":"2026-01-02"}
                  ]
                }
              ]
            }
        """.trimIndent()
        val result = MangaBallResponseProjection.project(original, ProviderHttpProtocol.MAX_RESPONSE_BODY_CHARS)
        Json.parseToJsonElement(result) shouldBe Json.parseToJsonElement(expected)
        ProviderHttpProtocol.decodeResponse(
            ProviderHttpProtocol.encodeResponse(ProviderHttpResponse(200, result)),
        ).body shouldBe result
    }

    @Test
    fun `flat response retains order and malformed identity for adapter validation`() {
        val original = """{"code":200,"data":[{"id":"a","number":"1","language":"en","other":"${"x".repeat(500)}"},null]}"""
        val result = MangaBallResponseProjection.project(original, 160)
        val root = Json.parseToJsonElement(result) as JsonObject
        root["data"] shouldBe Json.parseToJsonElement("""[{"id":"a","number":"1","language":"en"},null]""")
    }

    @Test
    fun `small response remains byte for byte intact`() {
        val body = """{ "code":200, "data":[], "other":"unchanged" }"""
        MangaBallResponseProjection.project(body, 1024) shouldBe body
    }

    @Test
    fun `rejects rather than truncating oversized retained evidence or malformed groups`() {
        val body = """{"data":[{"id":"${"x".repeat(500)}","language":"en"}]}"""
        runCatching { MangaBallResponseProjection.project(body, 100) }.isFailure shouldBe true
        val malformed = """{"ALL_CHAPTERS":[{"translations":null,"other":"${"x".repeat(500)}"}]}"""
        runCatching { MangaBallResponseProjection.project(malformed, 100) }.isFailure shouldBe true
        val tooLarge = "x".repeat(MangaBallResponseProjection.MAX_UPSTREAM_CHARS + 1)
        runCatching { MangaBallResponseProjection.project(tooLarge, 100) }.isFailure shouldBe true
    }
}
