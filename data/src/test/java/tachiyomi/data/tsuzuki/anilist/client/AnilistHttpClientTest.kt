package tachiyomi.data.tsuzuki.anilist.client

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Authenticator
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Headers
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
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
    fun `public API client does not forward shared WebView cookies`() = runTest {
        val server = MockWebServer()
        server.enqueue(
            MockResponse.Builder()
                .body("""{"data":{"Page":{"pageInfo":{"currentPage":1,"hasNextPage":false},"media":[]}}}""")
                .build(),
        )
        server.start()
        try {
            val sharedCookieJar = object : CookieJar {
                override fun loadForRequest(url: HttpUrl): List<Cookie> = listOf(
                    Cookie.Builder()
                        .name("anilist_session")
                        .value("private-session")
                        .hostOnlyDomain(url.host)
                        .path("/")
                        .build(),
                )

                override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = Unit
            }
            val sharedClient = OkHttpClient.Builder().cookieJar(sharedCookieJar).build()
            val publicClient = AnilistHttpClient(
                client = sharedClient.forAniListPublicApi(),
                json = Json,
                requestGate = AnilistRequestGate(),
                endpoint = server.url("/graphql"),
            )

            publicClient.execute("query { Page { media { id } } }", buildJsonObject {}).getOrThrow()

            val request = server.takeRequest()
            request.headers["Cookie"] shouldBe null
            request.headers["Authorization"] shouldBe null
        } finally {
            server.close()
        }
    }

    @Test
    fun `public API transport disables inherited automatic follow-ups`() {
        val sharedClient = OkHttpClient.Builder()
            .retryOnConnectionFailure(true)
            .followRedirects(true)
            .followSslRedirects(true)
            .authenticator { _, response -> response.request }
            .proxyAuthenticator { _, response -> response.request }
            .build()
        val publicClient = sharedClient.forAniListPublicApi()

        publicClient.retryOnConnectionFailure shouldBe false
        publicClient.followRedirects shouldBe false
        publicClient.followSslRedirects shouldBe false
        publicClient.authenticator shouldBe Authenticator.NONE
        publicClient.proxyAuthenticator shouldBe Authenticator.NONE
    }

    @Test
    fun `redirect response is not followed`() = runTest {
        val server = MockWebServer()
        server.start()
        try {
            server.enqueue(
                MockResponse.Builder()
                    .code(307)
                    .addHeader("Location", server.url("/unexpected").toString())
                    .body("")
                    .build(),
            )
            server.enqueue(MockResponse.Builder().body("""{"data":{}}""").build())
            val publicClient = AnilistHttpClient(
                client = OkHttpClient.Builder().build().forAniListPublicApi(),
                json = Json,
                requestGate = AnilistRequestGate(),
                endpoint = server.url("/graphql"),
            )

            val error = publicClient.execute("query { Page { media { id } } }", buildJsonObject {})
                .exceptionOrNull()

            (error is CatalogError.HttpError) shouldBe true
            server.requestCount shouldBe 1
            server.takeRequest().url.encodedPath shouldBe "/graphql"
        } finally {
            server.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun `waiting request rechecks a newly extended server deadline`() = runTest {
        val gate = AnilistRequestGate { testScheduler.currentTime }
        gate.acquire()
        var acquiredAt: Long? = null
        val waiting = launch {
            gate.acquire()
            acquiredAt = testScheduler.currentTime
        }
        runCurrent()
        advanceTimeBy(1_000)
        gate.blockForRateLimit(retryAfterSeconds = 7, resetAtEpochSeconds = null)

        advanceTimeBy(1_100)
        runCurrent()
        acquiredAt shouldBe null
        advanceTimeBy(5_899)
        runCurrent()
        acquiredAt shouldBe null
        advanceTimeBy(1)
        runCurrent()
        waiting.join()
        acquiredAt shouldBe 8_000L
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
