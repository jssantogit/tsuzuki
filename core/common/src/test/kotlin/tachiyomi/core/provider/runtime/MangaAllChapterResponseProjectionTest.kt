package tachiyomi.core.provider.runtime

import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.Test

class MangaAllChapterResponseProjectionTest {
    @Test
    fun `MangaDex preserves pagination work language group and external delivery evidence`() {
        val url = "https://api.mangadex.org/chapter".toHttpUrl().newBuilder()
            .addQueryParameter("manga", "work")
            .addQueryParameter("translatedLanguage[]", "en")
            .addQueryParameter("includes[]", "scanlation_group")
            .addQueryParameter("contentRating[]", "safe")
            .addQueryParameter("contentRating[]", "suggestive")
            .addQueryParameter("order[chapter]", "asc")
            .addQueryParameter("limit", "50")
            .addQueryParameter("offset", "50")
            .build()
        val shape = requireNotNull(MangaAllChapterResponseProjection.shape(ProviderHttpMethod.GET, url))
        shape shouldBe MangaAllChapterResponseProjection.Shape.MANGADEX
        val preview = url.newBuilder()
            .removeAllQueryParameters("includes[]")
            .removeAllQueryParameters("order[chapter]")
            .setQueryParameter("limit", "12")
            .build()
        MangaAllChapterResponseProjection.shape(ProviderHttpMethod.GET, preview) shouldBe shape
        MangaAllChapterResponseProjection.shape(
            ProviderHttpMethod.GET,
            preview.newBuilder().setQueryParameter("limit", "13").build(),
        ) shouldBe null
        MangaAllChapterResponseProjection.shape(
            ProviderHttpMethod.GET,
            url.newBuilder().host("other.test").build(),
        ) shouldBe
            null
        val body = """
            {"result":"ok","offset":50,"limit":50,"total":100,"data":[{"id":"chapter","type":"chapter",
            "attributes":{"chapter":"7","translatedLanguage":"en","externalUrl":"other","title":"A","unused":"${"x".repeat(
            2000,
        )}"},
            "relationships":[{"type":"manga","id":"foreign"},{"type":"scanlation_group","id":"g","attributes":{"name":"Group","unused":"extra"}}]},null]}
        """.trimIndent()
        val expected = """
            {"result":"ok","offset":50,"limit":50,"total":100,"data":[{"id":"chapter","type":"chapter",
            "attributes":{"chapter":"7","translatedLanguage":"en","externalUrl":"other","title":"A"},
            "relationships":[{"type":"manga","id":"foreign"},{"type":"scanlation_group","id":"g","attributes":{"name":"Group"}}]},null]}
        """.trimIndent()
        Json.parseToJsonElement(MangaAllChapterResponseProjection.project(body, 1024, shape)) shouldBe
            Json.parseToJsonElement(expected)
    }

    @Test
    fun `Atsumaru keeps every row and rejects a still oversized projection`() {
        val url = "https://atsu.moe/api/manga/allChapters?mangaId=work".toHttpUrl()
        val shape = requireNotNull(MangaAllChapterResponseProjection.shape(ProviderHttpMethod.GET, url))
        val row = """{"id":"a","mangaId":"foreign","language":"ja","number":2,"group":{"name":"G"}}"""
        val body = """{"chapters":[${row.dropLast(1)},"unused":"${"x".repeat(500)}"},null]}"""
        val projected = MangaAllChapterResponseProjection.project(body, 200, shape)
        Json.parseToJsonElement(projected) shouldBe Json.parseToJsonElement("""{"chapters":[$row,null]}""")
        runCatching { MangaAllChapterResponseProjection.project(body, 30, shape) }.isFailure shouldBe true
        MangaAllChapterResponseProjection.shape(
            ProviderHttpMethod.GET,
            url.newBuilder().addQueryParameter("other", "x").build(),
        ) shouldBe
            null
    }
}
