package tachiyomi.data.tsuzuki.anilist.client

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Headers
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Response
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.catalog.model.CatalogError

class AnilistHttpClientTest {

    @Test
    fun `posts GraphQL query and variables and returns only response data`() = runTest {
        val interceptor = FakeResponseInterceptor(
            body = """{"data":{"Page":{"pageInfo":{"currentPage":1,"hasNextPage":false},"media":[]}}}""",
        )
        val client = client(interceptor)

        val result = client.execute(
            "query Test(\$page: Int!) { Page(page: \$page) { pageInfo { currentPage } media { id } } }",
            buildJsonObject { put("page", 1) },
        ).getOrThrow()

        result.keys shouldBe setOf("Page")
        val request = requireNotNull(interceptor.lastRequest)
        request.method shouldBe "POST"
        request.header("Content-Type")?.startsWith("application/json") shouldBe true
        val requestBody = Buffer().also { buffer -> request.body!!.writeTo(buffer) }.readUtf8()
        requestBody.contains("\"variables\":{\"page\":1}") shouldBe true
        interceptor.requestCount shouldBe 1
    }

    @Test
    fun `HTTP rate limit response preserves Retry After`() = runTest {
        val interceptor = FakeResponseInterceptor(
            code = 429,
            headers = Headers.Builder().add("Retry-After", "7").build(),
            body = """{"errors":[{"message":"Too Many Requests.","status":429}]}""",
        )
        val error = client(interceptor)
            .execute("query { Page { media { id } } }", buildJsonObject {})
            .exceptionOrNull()

        (error is CatalogError.RateLimitExceeded) shouldBe true
        (error as CatalogError.RateLimitExceeded).retryAfterSeconds shouldBe 7L
        interceptor.requestCount shouldBe 1
    }

    @Test
    fun `GraphQL rate limit error is detected even when HTTP status is successful`() = runTest {
        val interceptor = FakeResponseInterceptor(
            body = """{"data":null,"errors":[{"message":"Too Many Requests.","status":429}]}""",
        )
        val error = client(interceptor)
            .execute("query { Page { media { id } } }", buildJsonObject {})
            .exceptionOrNull()

        (error is CatalogError.RateLimitExceeded) shouldBe true
        interceptor.requestCount shouldBe 1
    }

    @Test
    fun `access denial is returned without retry or fallback`() = runTest {
        val interceptor = FakeResponseInterceptor(code = 403, body = """{"errors":[]}""")
        val error = client(interceptor)
            .execute("query { Page { media { id } } }", buildJsonObject {})
            .exceptionOrNull()

        (error is CatalogError.ProviderUnavailable) shouldBe true
        interceptor.requestCount shouldBe 1
    }

    private fun client(interceptor: FakeResponseInterceptor) = AnilistHttpClient(
        client = OkHttpClient.Builder().addInterceptor(interceptor).build(),
        json = Json,
        requestGate = AnilistRequestGate(),
        endpoint = "https://anilist.test/graphql".toHttpUrl(),
    )

    private class FakeResponseInterceptor(
        private val code: Int = 200,
        private val headers: Headers = Headers.Builder().build(),
        private val body: String,
    ) : Interceptor {
        var lastRequest: Request? = null
        var requestCount = 0

        override fun intercept(chain: Interceptor.Chain): Response {
            val request = chain.request()
            lastRequest = request
            requestCount++
            return Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(code)
                .message("mock")
                .headers(headers)
                .body(body.toResponseBody("application/json; charset=utf-8".toMediaType()))
                .build()
        }
    }
}
