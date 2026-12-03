package tachiyomi.data.tsuzuki.anilist.client

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.catalog.model.CatalogError

class AnilistHttpClientTest {

    @Test
    fun `posts GraphQL query and variables and returns only response data`() = runTest {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse().setBody(
                    """{"data":{"Page":{"pageInfo":{"currentPage":1,"hasNextPage":false},"media":[]}}}""",
                ),
            )
            val client = AnilistHttpClient(
                client = OkHttpClient(),
                json = Json,
                requestGate = AnilistRequestGate(),
                endpoint = server.url("/"),
            )

            val result = client.execute(
                "query Test($page: Int!) { Page(page: $page) { pageInfo { currentPage } media { id } } }",
                buildJsonObject { put("page", 1) },
            ).getOrThrow()

            result.keys shouldBe setOf("Page")
            val request = server.takeRequest()
            request.method shouldBe "POST"
            request.getHeader("Content-Type")?.startsWith("application/json") shouldBe true
            request.body.readUtf8().contains("\"variables\":{\"page\":1}") shouldBe true
            request.body.size > 0L shouldBe true
        }
    }

    @Test
    fun `HTTP rate limit response preserves Retry After`() = runTest {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse()
                    .setResponseCode(429)
                    .addHeader("Retry-After", "7")
                    .setBody("""{"errors":[{"message":"Too Many Requests.","status":429}]}"""),
            )
            val client = client(server)
            val error = client.execute("query { Page { media { id } } }", buildJsonObject {}).exceptionOrNull()

            (error is CatalogError.RateLimitExceeded) shouldBe true
            (error as CatalogError.RateLimitExceeded).retryAfterSeconds shouldBe 7L
        }
    }

    @Test
    fun `GraphQL rate limit error is detected even when HTTP status is successful`() = runTest {
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse().setBody(
                    """{"data":null,"errors":[{"message":"Too Many Requests.","status":429}]}""",
                ),
            )
            val error = client(server)
                .execute("query { Page { media { id } } }", buildJsonObject {})
                .exceptionOrNull()

            (error is CatalogError.RateLimitExceeded) shouldBe true
        }
    }

    @Test
    fun `access denial is returned without retry or fallback`() = runTest {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(403).setBody("""{"errors":[]}"""))
            val error = client(server)
                .execute("query { Page { media { id } } }", buildJsonObject {})
                .exceptionOrNull()

            (error is CatalogError.ProviderUnavailable) shouldBe true
            server.requestCount shouldBe 1
        }
    }

    private fun client(server: MockWebServer) = AnilistHttpClient(
        client = OkHttpClient(),
        json = Json,
        requestGate = AnilistRequestGate(),
        endpoint = server.url("/"),
    )
}
