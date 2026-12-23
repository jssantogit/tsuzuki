package tachiyomi.core.provider.runtime

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Headers.Companion.headersOf
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.jupiter.api.Test
import java.util.concurrent.TimeUnit

class ProviderHttpHostServiceTest {

    @Test
    fun `http broker preserves provider scoped cookies across invocations`() = runBlocking {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                when (request.url.encodedPath) {
                    "/set" -> MockResponse(
                        headers = headersOf("Set-Cookie", "session=alpha; Path=/"),
                        body = "set",
                    )
                    "/read" -> MockResponse(body = request.headers["Cookie"] ?: "empty")
                    else -> MockResponse(code = 404)
                }
        }
        server.start()

        try {
            val origin = server.url("/").let { "${it.scheme}://${it.host}:${it.port}" }
            val sessions = ProviderHttpSessionStore()
            val resources = ProviderResourceStore()
            val policy = ProviderNetworkPolicy(
                allowedOrigins = setOf(origin),
                allowLocalNetwork = true,
            )

            val first = DefaultProviderHttpHostService(
                owner = ProviderResourceOwner("org.example.a", "invocation-1"),
                resources = resources,
                policy = policy,
                cookieJar = sessions.cookieJar("org.example.a"),
            )
            first.getText(server.url("/set").toString()) shouldBe "set"

            val second = DefaultProviderHttpHostService(
                owner = ProviderResourceOwner("org.example.a", "invocation-2"),
                resources = resources,
                policy = policy,
                cookieJar = sessions.cookieJar("org.example.a"),
            )
            second.getText(server.url("/read").toString()) shouldBe "session=alpha"

            val otherProvider = DefaultProviderHttpHostService(
                owner = ProviderResourceOwner("org.example.b", "invocation-1"),
                resources = resources,
                policy = policy,
                cookieJar = sessions.cookieJar("org.example.b"),
            )
            otherProvider.getText(server.url("/read").toString()) shouldBe "empty"
        } finally {
            server.close()
        }
    }

    @Test
    fun `http broker supports bounded authenticated api requests and returns typed status`() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse(code = 401, body = """{"error":"auth"}"""))
        server.start()

        try {
            val owner = ProviderResourceOwner("org.example.debrid", "invocation-post")
            val origin = server.url("/").let { "${it.scheme}://${it.host}:${it.port}" }
            val http = DefaultProviderHttpHostService(
                owner = owner,
                resources = ProviderResourceStore(),
                policy = ProviderNetworkPolicy(
                    allowedOrigins = setOf(origin),
                    allowLocalNetwork = true,
                ),
                cookieJar = ProviderHttpSessionStore().cookieJar(owner.providerId),
            )

            val response = http.request(
                ProviderHttpRequest(
                    method = ProviderHttpMethod.POST,
                    url = server.url("/v1/torrents").toString(),
                    headers = mapOf(
                        "Authorization" to "Bearer provider-secret",
                        "Content-Type" to "application/json",
                    ),
                    body = """{"magnet":"magnet:?xt=urn:btih:abc"}""",
                ),
            )

            response shouldBe ProviderHttpResponse(
                statusCode = 401,
                body = """{"error":"auth"}""",
            )
            val recorded = server.takeRequest()
            recorded.method shouldBe "POST"
            recorded.headers["Authorization"] shouldBe "Bearer provider-secret"
            recorded.body?.utf8() shouldBe """{"magnet":"magnet:?xt=urn:btih:abc"}"""
        } finally {
            server.close()
        }
    }

    @Test
    fun `strict JSON endpoint receives bare media type and intact UTF8 body`() = runBlocking {
        val server = MockWebServer()
        val expectedBody = """{"title_id":"fixture","name":"Café 漫画"}"""
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.headers["Content-Type"] == "application/json" &&
                    request.body?.utf8() == expectedBody
                ) {
                    MockResponse(body = """{"code":200,"data":[]}""")
                } else {
                    MockResponse(code = 400)
                }
        }
        server.start()

        try {
            val origin = server.url("/").let { "${it.scheme}://${it.host}:${it.port}" }
            val owner = ProviderResourceOwner("org.example.strict-json", "invocation-post")
            val http = DefaultProviderHttpHostService(
                owner = owner,
                resources = ProviderResourceStore(),
                policy = ProviderNetworkPolicy(
                    allowedOrigins = setOf(origin),
                    allowLocalNetwork = true,
                ),
                cookieJar = ProviderHttpSessionStore().cookieJar(owner.providerId),
            )

            http.request(
                ProviderHttpRequest(
                    method = ProviderHttpMethod.POST,
                    url = server.url("/api/v1/chapter/chapter-listing-by-title-id").toString(),
                    headers = mapOf("Content-Type" to "application/json"),
                    body = expectedBody,
                ),
            ).statusCode shouldBe 200

            val recorded = server.takeRequest()
            recorded.headers["Content-Type"] shouldBe "application/json"
            recorded.body?.utf8() shouldBe expectedBody
        } finally {
            server.close()
        }
    }

    @Test
    fun `cross origin redirects never forward provider supplied request headers`() = runBlocking {
        val first = MockWebServer()
        val second = MockWebServer()
        first.start()
        second.start()
        first.enqueue(
            MockResponse(
                code = 307,
                headers = headersOf("Location", second.url("/target").toString()),
            ),
        )
        second.enqueue(MockResponse(body = "ok"))

        try {
            val firstOrigin = first.url("/").let { "${it.scheme}://${it.host}:${it.port}" }
            val secondOrigin = second.url("/").let { "${it.scheme}://${it.host}:${it.port}" }
            val owner = ProviderResourceOwner("org.example.debrid", "invocation-redirect")
            val http = DefaultProviderHttpHostService(
                owner = owner,
                resources = ProviderResourceStore(),
                policy = ProviderNetworkPolicy(
                    allowedOrigins = setOf(firstOrigin, secondOrigin),
                    allowLocalNetwork = true,
                ),
                cookieJar = ProviderHttpSessionStore().cookieJar(owner.providerId),
            )

            http.request(
                ProviderHttpRequest(
                    method = ProviderHttpMethod.POST,
                    url = first.url("/start").toString(),
                    headers = mapOf(
                        "Authorization" to "Bearer provider-secret",
                        "X-Provider-Key" to "secret",
                        "Content-Type" to "application/json",
                    ),
                    body = """{"probe":true}""",
                ),
            ).statusCode shouldBe 200

            first.takeRequest().headers["Authorization"] shouldBe "Bearer provider-secret"
            val redirected = second.takeRequest()
            redirected.headers["Authorization"] shouldBe null
            redirected.headers["X-Provider-Key"] shouldBe null
        } finally {
            first.close()
            second.close()
        }
    }

    @Test
    fun `closing http broker cancels in flight request`() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse.Builder()
                .body("late")
                .bodyDelay(30, TimeUnit.SECONDS)
                .build(),
        )
        server.start()

        try {
            val owner = ProviderResourceOwner("org.example.reader", "invocation-cancel")
            val origin = server.url("/").let { "${it.scheme}://${it.host}:${it.port}" }
            val diagnostics = mutableListOf<ProviderHttpDiagnostic>()
            val http = DefaultProviderHttpHostService(
                owner = owner,
                resources = ProviderResourceStore(),
                policy = ProviderNetworkPolicy(
                    allowedOrigins = setOf(origin),
                    allowLocalNetwork = true,
                ),
                cookieJar = ProviderHttpSessionStore().cookieJar(owner.providerId),
                diagnosticSink = { diagnostics += it },
            )

            val pending = async(Dispatchers.IO) { runCatching { http.getText(server.url("/slow").toString()) } }
            server.takeRequest()

            http.close()

            withTimeout(2_000) {
                pending.await().isFailure shouldBe true
            }
            diagnostics.last().failureFamily shouldBe ProviderHttpFailureFamily.CANCELLED
            diagnostics.last().operationId shouldBe diagnostics.first().operationId
        } finally {
            server.close()
        }
    }

    @Test
    fun `closed http broker rejects new work`() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse(body = "must-not-run"))
        server.start()

        try {
            val owner = ProviderResourceOwner("org.example.reader", "invocation-closed")
            val origin = server.url("/").let { "${it.scheme}://${it.host}:${it.port}" }
            val diagnostics = mutableListOf<ProviderHttpDiagnostic>()
            val http = DefaultProviderHttpHostService(
                owner = owner,
                resources = ProviderResourceStore(),
                policy = ProviderNetworkPolicy(
                    allowedOrigins = setOf(origin),
                    allowLocalNetwork = true,
                ),
                cookieJar = ProviderHttpSessionStore().cookieJar(owner.providerId),
                diagnosticSink = diagnostics::add,
            )

            http.close()

            runCatching { http.getText(server.url("/after-close").toString()) }.isFailure shouldBe true
            server.requestCount shouldBe 0
            diagnostics.map { it.phase } shouldBe listOf(
                ProviderHttpDiagnosticPhase.STARTED,
                ProviderHttpDiagnosticPhase.FAILED,
            )
            diagnostics.last().failureFamily shouldBe ProviderHttpFailureFamily.CANCELLED
            diagnostics.last().statusCode shouldBe null
            diagnostics.last().operationId shouldBe diagnostics.first().operationId
        } finally {
            server.close()
        }
    }

    @Test
    fun `call deadline and socket timeout remain distinct from explicit cancellation`() = runBlocking {
        for ((invocationTimeout, readTimeout, expected) in listOf(
            Triple(1_000L, 10_000L, ProviderHttpFailureFamily.HOST_DEADLINE),
            Triple(10_000L, 200L, ProviderHttpFailureFamily.READ_TIMEOUT),
        )) {
            val server = MockWebServer()
            server.enqueue(
                MockResponse.Builder()
                    .body("late")
                    .bodyDelay(3, TimeUnit.SECONDS)
                    .build(),
            )
            server.start()
            try {
                val owner = ProviderResourceOwner("org.example.reader", "invocation-timeout")
                val origin = server.url("/").let { "${it.scheme}://${it.host}:${it.port}" }
                val diagnostics = mutableListOf<ProviderHttpDiagnostic>()
                DefaultProviderHttpHostService(
                    owner = owner,
                    resources = ProviderResourceStore(),
                    policy = ProviderNetworkPolicy(
                        allowedOrigins = setOf(origin),
                        allowLocalNetwork = true,
                    ),
                    cookieJar = ProviderHttpSessionStore().cookieJar(owner.providerId),
                    baseClient = OkHttpClient.Builder()
                        .readTimeout(readTimeout, TimeUnit.MILLISECONDS)
                        .build(),
                    invocationTimeoutMs = invocationTimeout,
                    diagnosticSink = diagnostics::add,
                ).use { http ->
                    runCatching { http.getText(server.url("/slow").toString()) }.isFailure shouldBe true
                }
                diagnostics.map { it.phase } shouldBe listOf(
                    ProviderHttpDiagnosticPhase.STARTED,
                    ProviderHttpDiagnosticPhase.FAILED,
                )
                diagnostics.last().failureFamily shouldBe expected
                diagnostics.last().operationId shouldBe diagnostics.first().operationId
            } finally {
                server.close()
            }
        }
    }

    @Test
    fun `http resource responses remain host side for DOM processing`() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse(
                headers = headersOf("Content-Type", "text/html; charset=utf-8"),
                body = "<html><body><div id=\"probe\">host-side</div></body></html>",
            ),
        )
        server.start()

        try {
            val owner = ProviderResourceOwner("org.example.reader", "invocation-1")
            val resources = ProviderResourceStore()
            val origin = server.url("/").let { "${it.scheme}://${it.host}:${it.port}" }
            val http = DefaultProviderHttpHostService(
                owner = owner,
                resources = resources,
                policy = ProviderNetworkPolicy(
                    allowedOrigins = setOf(origin),
                    allowLocalNetwork = true,
                ),
                cookieJar = ProviderHttpSessionStore().cookieJar(owner.providerId),
            )
            val dom = DefaultProviderDomHostService(owner, resources)

            val handle = http.getResource(server.url("/page").toString())

            dom.selectText(handle, "#probe") shouldBe "host-side"
        } finally {
            server.close()
        }
    }

    @Test
    fun `internal binary api preserves bytes and rejects denial redirects and oversized bodies`(): Unit = runBlocking {
        val server = MockWebServer()
        val bytes = byteArrayOf(0, -1, -128, 0x41)
        server.enqueue(
            MockResponse.Builder()
                .addHeader("X-Enc", "1")
                .body(Buffer().write(bytes))
                .build(),
        )
        server.enqueue(MockResponse(code = 403, body = "denied"))
        server.enqueue(MockResponse(code = 302, headers = headersOf("Location", "/must-not-follow")))
        server.enqueue(MockResponse(body = "12345"))
        server.enqueue(MockResponse(headers = headersOf("X-Enc", "unknown"), body = "data"))
        server.start()

        try {
            val owner = ProviderResourceOwner("org.example.reader", "binary-invocation")
            val resources = ProviderResourceStore()
            val origin = server.url("/").let { "${it.scheme}://${it.host}:${it.port}" }
            val http = DefaultProviderHttpHostService(
                owner = owner,
                resources = resources,
                policy = ProviderNetworkPolicy(allowedOrigins = setOf(origin), allowLocalNetwork = true),
                cookieJar = ProviderHttpSessionStore().cookieJar(owner.providerId),
                maxResponseBytes = 4,
            )
            val request = ProviderHttpRequest(ProviderHttpMethod.GET, server.url("/fixture").toString())
            val successful = http.requestBinaryApi(request)
            successful.statusCode shouldBe 200
            successful.encrypted shouldBe true
            resources.read(owner, checkNotNull(successful.body), ProviderResourceKind.BINARY).toList() shouldBe
                bytes.toList()
            http.requestBinaryApi(request) shouldBe ProviderBinaryApiResponse(403)
            http.requestBinaryApi(request) shouldBe ProviderBinaryApiResponse(302)
            runCatching { http.requestBinaryApi(request) }.isFailure shouldBe true
            runCatching { http.requestBinaryApi(request) }.isFailure shouldBe true
            server.requestCount shouldBe 5
            resources.releaseInvocation(owner) shouldBe 1
        } finally {
            server.close()
        }
    }

    @Test
    fun `redirect targets are revalidated before any blocked origin request`() = runBlocking {
        val allowed = MockWebServer()
        val blocked = MockWebServer()
        blocked.enqueue(MockResponse(body = "leak"))
        allowed.start()
        blocked.start()
        allowed.enqueue(
            MockResponse(
                code = 302,
                headers = headersOf("Location", blocked.url("/leak").toString()),
            ),
        )

        try {
            val owner = ProviderResourceOwner("org.example.reader", "invocation-1")
            val origin = allowed.url("/").let { "${it.scheme}://${it.host}:${it.port}" }
            val diagnostics = mutableListOf<ProviderHttpDiagnostic>()
            val http = DefaultProviderHttpHostService(
                owner = owner,
                resources = ProviderResourceStore(),
                policy = ProviderNetworkPolicy(
                    allowedOrigins = setOf(origin),
                    allowLocalNetwork = true,
                ),
                cookieJar = ProviderHttpSessionStore().cookieJar(owner.providerId),
                diagnosticSink = diagnostics::add,
            )

            (
                runCatching { http.getText(allowed.url("/redirect").toString()) }
                    .exceptionOrNull() is ProviderNetworkPolicyException
                ) shouldBe true
            blocked.requestCount shouldBe 0
            diagnostics.size shouldBe 2
            diagnostics.last().failureFamily shouldBe ProviderHttpFailureFamily.REDIRECT_POLICY
            diagnostics.last().redirectPolicyReason shouldBe ProviderRedirectPolicyReason.ORIGIN_PORT_CHANGED
            diagnostics.last().statusCode shouldBe 302
            diagnostics.last().operationId shouldBe diagnostics.first().operationId
        } finally {
            allowed.close()
            blocked.close()
        }
    }

    @Test
    fun `redirect to another hostname is identified without sending a request to it`() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse(
                code = 301,
                headers = headersOf("Location", "https://unapproved.invalid/private?token=example"),
            ),
        )
        server.start()
        try {
            val owner = ProviderResourceOwner("org.example.reader", "invocation-host")
            val origin = server.url("/").let { "${it.scheme}://${it.host}:${it.port}" }
            val diagnostics = mutableListOf<ProviderHttpDiagnostic>()
            val http = DefaultProviderHttpHostService(
                owner = owner,
                resources = ProviderResourceStore(),
                policy = ProviderNetworkPolicy(
                    allowedOrigins = setOf(origin),
                    allowLocalNetwork = true,
                ),
                cookieJar = ProviderHttpSessionStore().cookieJar(owner.providerId),
                diagnosticSink = diagnostics::add,
            )

            (
                runCatching { http.getText(server.url("/redirect").toString()) }
                    .exceptionOrNull() is ProviderNetworkPolicyException
                ) shouldBe true
            server.requestCount shouldBe 1
            diagnostics.size shouldBe 2
            diagnostics.last().failureFamily shouldBe ProviderHttpFailureFamily.REDIRECT_POLICY
            diagnostics.last().redirectPolicyReason shouldBe ProviderRedirectPolicyReason.ORIGIN_HOST_CHANGED
            diagnostics.last().statusCode shouldBe 301
            diagnostics.last().toString().contains("unapproved.invalid") shouldBe false
            diagnostics.last().toString().contains("token=example") shouldBe false
        } finally {
            server.close()
        }
    }

    @Test
    fun `missing redirect location is reported as invalid`() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse(code = 301))
        server.start()

        try {
            val owner = ProviderResourceOwner("org.example.reader", "invocation-invalid")
            val origin = server.url("/").let { "${it.scheme}://${it.host}:${it.port}" }
            val diagnostics = mutableListOf<ProviderHttpDiagnostic>()
            val http = DefaultProviderHttpHostService(
                owner = owner,
                resources = ProviderResourceStore(),
                policy = ProviderNetworkPolicy(
                    allowedOrigins = setOf(origin),
                    allowLocalNetwork = true,
                ),
                cookieJar = ProviderHttpSessionStore().cookieJar(owner.providerId),
                diagnosticSink = diagnostics::add,
            )

            runCatching { http.getText(server.url("/redirect").toString()) }.isFailure shouldBe true
            server.requestCount shouldBe 1
            diagnostics.map { it.phase } shouldBe listOf(
                ProviderHttpDiagnosticPhase.STARTED,
                ProviderHttpDiagnosticPhase.FAILED,
            )
            diagnostics.last().failureFamily shouldBe ProviderHttpFailureFamily.REDIRECT_INVALID
            diagnostics.last().statusCode shouldBe 301
            diagnostics.last().operationId shouldBe diagnostics.first().operationId
        } finally {
            server.close()
        }
    }

    @Test
    fun `redirect budget exhaustion reports terminal failure without requesting another hop`() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse(code = 302, headers = headersOf("Location", "/second")))
        server.enqueue(MockResponse(code = 307, headers = headersOf("Location", "/third")))
        server.start()

        try {
            val owner = ProviderResourceOwner("org.example.reader", "invocation-limit")
            val origin = server.url("/").let { "${it.scheme}://${it.host}:${it.port}" }
            val diagnostics = mutableListOf<ProviderHttpDiagnostic>()
            val http = DefaultProviderHttpHostService(
                owner = owner,
                resources = ProviderResourceStore(),
                policy = ProviderNetworkPolicy(
                    allowedOrigins = setOf(origin),
                    allowLocalNetwork = true,
                ),
                cookieJar = ProviderHttpSessionStore().cookieJar(owner.providerId),
                maxRedirects = 1,
                diagnosticSink = diagnostics::add,
            )

            runCatching { http.getText(server.url("/first").toString()) }.isFailure shouldBe true
            server.requestCount shouldBe 2
            diagnostics.map { it.phase } shouldBe listOf(
                ProviderHttpDiagnosticPhase.STARTED,
                ProviderHttpDiagnosticPhase.SUCCEEDED,
                ProviderHttpDiagnosticPhase.STARTED,
                ProviderHttpDiagnosticPhase.FAILED,
            )
            diagnostics[1].statusCode shouldBe 302
            diagnostics[1].failureFamily shouldBe null
            diagnostics[1].operationId shouldBe diagnostics[0].operationId
            diagnostics[3].statusCode shouldBe 307
            diagnostics[3].failureFamily shouldBe ProviderHttpFailureFamily.REDIRECT_LIMIT
            diagnostics[3].operationId shouldBe diagnostics[2].operationId
            (diagnostics[0].operationId != diagnostics[2].operationId) shouldBe true
            diagnostics[0].parentOperationId shouldBe null
            diagnostics[1].parentOperationId shouldBe null
            diagnostics[2].parentOperationId shouldBe diagnostics[0].operationId
            diagnostics[3].parentOperationId shouldBe diagnostics[0].operationId
        } finally {
            server.close()
        }
    }

    @Test
    fun `initial policy rejection emits paired diagnostics without a network request`() = runBlocking {
        val allowed = MockWebServer()
        val blocked = MockWebServer()
        allowed.start()
        blocked.start()

        try {
            val owner = ProviderResourceOwner("org.example.reader", "invocation-policy")
            val origin = allowed.url("/").let { "${it.scheme}://${it.host}:${it.port}" }
            val diagnostics = mutableListOf<ProviderHttpDiagnostic>()
            val http = DefaultProviderHttpHostService(
                owner = owner,
                resources = ProviderResourceStore(),
                policy = ProviderNetworkPolicy(
                    allowedOrigins = setOf(origin),
                    allowLocalNetwork = true,
                ),
                cookieJar = ProviderHttpSessionStore().cookieJar(owner.providerId),
                diagnosticSink = diagnostics::add,
            )

            val error = runCatching { http.getText(blocked.url("/forbidden").toString()) }.exceptionOrNull()
            (error is ProviderNetworkPolicyException) shouldBe true
            allowed.requestCount shouldBe 0
            blocked.requestCount shouldBe 0
            diagnostics.map { it.phase } shouldBe listOf(
                ProviderHttpDiagnosticPhase.STARTED,
                ProviderHttpDiagnosticPhase.FAILED,
            )
            diagnostics.last().failureFamily shouldBe ProviderHttpFailureFamily.NETWORK_POLICY
            diagnostics.last().statusCode shouldBe null
            diagnostics.last().operationId shouldBe diagnostics.first().operationId
        } finally {
            allowed.close()
            blocked.close()
        }
    }

    @Test
    fun `response limit diagnostics retain only bounded body size observations`() = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse(body = "12345678"))
        server.start()

        try {
            val owner = ProviderResourceOwner("org.example.diagnostics", "response-size")
            val origin = server.url("/").let { "${it.scheme}://${it.host}:${it.port}" }
            val diagnostics = mutableListOf<ProviderHttpDiagnostic>()
            DefaultProviderHttpHostService(
                owner = owner,
                resources = ProviderResourceStore(),
                policy = ProviderNetworkPolicy(allowedOrigins = setOf(origin), allowLocalNetwork = true),
                cookieJar = ProviderHttpSessionStore().cookieJar(owner.providerId),
                maxTextChars = 4,
                diagnosticSink = diagnostics::add,
            ).use { http ->
                runCatching { http.getText(server.url("/inventory").toString()) }.isFailure shouldBe true
            }

            diagnostics.last().let { failed ->
                failed.statusCode shouldBe 200
                failed.failureFamily shouldBe ProviderHttpFailureFamily.RESPONSE_LIMIT
                failed.responseContentLengthBytes shouldBe 8L
                failed.responseCharsObserved shouldBe 8L
            }
            diagnostics.joinToString().contains("12345678") shouldBe false
        } finally {
            server.close()
        }
    }
}
