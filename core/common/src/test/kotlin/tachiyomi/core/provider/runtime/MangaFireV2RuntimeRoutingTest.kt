package tachiyomi.core.provider.runtime

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Test

class MangaFireV2RuntimeRoutingTest {
    private val owner = ProviderResourceOwner("app.tsuzuki.mangaall", "runtime-fixture")
    private val key = ByteArray(32) { it.toByte() }
    private val url = "https://mangafire.to/api/v2/titles?keyword=Fixture"
    private val request = ProviderHttpRequest(ProviderHttpMethod.GET, url)

    @Test
    fun `existing encoded HTTP request reaches signed binary path with supplied material`(): Unit = runBlocking {
        var sources = 0
        val seen = mutableListOf<String?>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            seen += request.url.queryParameter("vrf")
            val status = if (seen.size == 1) 200 else 403
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(status)
                .message("Fixture")
                .body("""{"data":[]}""".toResponseBody())
                .build()
        }.build()
        val resources = ProviderResourceStore()
        val diagnostics = mutableListOf<ProviderHttpDiagnostic>()
        val source = MangaFireV2MaterialSource {
            sources++
            MangaFireV2SessionMaterial("fixture", key, key)
        }
        val broker = DefaultProviderHttpHostService(
            owner = owner,
            resources = resources,
            policy = ProviderNetworkPolicy(allowedOrigins = setOf("https://mangafire.to")),
            cookieJar = ProviderHttpSessionStore().cookieJar(owner.providerId),
            baseClient = client,
            mangaFireV2Enabled = true,
            mangaFireV2MaterialSource = source,
            diagnosticSink = { diagnostics.add(it) },
        )
        try {
            ProviderHttpProtocol.decodeResponse(broker.requestEncoded(request)) shouldBe
                ProviderHttpResponse(200, """{"data":[]}""")
            broker.request(request) shouldBe ProviderHttpResponse(403, "")
            sources shouldBe 1
            seen.size shouldBe 2
            seen.all { it?.startsWith("fixture.") == true } shouldBe true
            diagnostics.map { it.phase } shouldBe listOf(
                ProviderHttpDiagnosticPhase.STARTED,
                ProviderHttpDiagnosticPhase.SUCCEEDED,
                ProviderHttpDiagnosticPhase.STARTED,
                ProviderHttpDiagnosticPhase.SUCCEEDED,
            )
            diagnostics.mapNotNull { it.statusCode } shouldBe listOf(200, 403)
            diagnostics.mapNotNull { it.failureFamily } shouldBe emptyList()
            resources.releaseInvocation(owner) shouldBe 0
        } finally {
            broker.close()
        }
    }

    @Test
    fun `missing session fails without network and legacy path stays unchanged`(): Unit = runBlocking {
        var network = 0
        val diagnostics = mutableListOf<ProviderHttpDiagnostic>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            network++
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("Fixture")
                .body("legacy".toResponseBody())
                .build()
        }.build()
        val broker = DefaultProviderHttpHostService(
            owner = owner,
            resources = ProviderResourceStore(),
            policy = ProviderNetworkPolicy(allowedOrigins = setOf("https://mangafire.to")),
            cookieJar = ProviderHttpSessionStore().cookieJar(owner.providerId),
            baseClient = client,
            mangaFireV2Enabled = true,
            diagnosticSink = { diagnostics.add(it) },
        )
        try {
            runCatching { broker.requestEncoded(request) }.isFailure shouldBe true
            network shouldBe 0
            assertLocalFailure(diagnostics, ProviderHttpFailureFamily.ACCESS_PREREQUISITE_MISSING)
            diagnostics.clear()
            broker.request(
                ProviderHttpRequest(ProviderHttpMethod.GET, "https://mangafire.to/api/titles"),
            ) shouldBe ProviderHttpResponse(200, "legacy")
            network shouldBe 1
            diagnostics.mapNotNull { it.statusCode } shouldBe listOf(200)
            diagnostics.mapNotNull { it.failureFamily } shouldBe emptyList()
        } finally {
            broker.close()
        }
    }

    @Test
    fun `retired signing key refreshes material once and retries the signed request`(): Unit = runBlocking {
        var refreshes = 0
        val seen = mutableListOf<String?>()
        val rotated = MangaFireV2SessionMaterial("rotated", key, key)
        val source = object : MangaFireV2MaterialSource {
            override suspend fun current(): MangaFireV2SessionMaterial =
                MangaFireV2SessionMaterial("fixture", key, key)

            override suspend fun refreshAfterRetirement(): MangaFireV2SessionMaterial {
                refreshes++
                return rotated
            }
        }
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            seen += request.url.queryParameter("vrf")
            val retired = seen.size == 1
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(if (retired) 403 else 200)
                .message("Fixture")
                .body(
                    if (retired) {
                        """{"error":"key_retired"}""".toResponseBody()
                    } else {
                        """{"data":[]}""".toResponseBody()
                    },
                )
                .build()
        }.build()
        val broker = DefaultProviderHttpHostService(
            owner = owner,
            resources = ProviderResourceStore(),
            policy = ProviderNetworkPolicy(allowedOrigins = setOf("https://mangafire.to")),
            cookieJar = ProviderHttpSessionStore().cookieJar(owner.providerId),
            baseClient = client,
            mangaFireV2Enabled = true,
            mangaFireV2MaterialSource = source,
        )
        try {
            ProviderHttpProtocol.decodeResponse(broker.requestEncoded(request)) shouldBe
                ProviderHttpResponse(200, """{"data":[]}""")
            refreshes shouldBe 1
            seen.size shouldBe 2
            seen[0]?.startsWith("fixture.") shouldBe true
            seen[1]?.startsWith("rotated.") shouldBe true
        } finally {
            broker.close()
        }
    }

    @Test
    fun `local access source failures are scoped and never attributed to HTTP`(): Unit = runBlocking {
        for ((source, family) in listOf(
            MangaFireV2MaterialSource { null } to ProviderHttpFailureFamily.ACCESS_PREREQUISITE_MISSING,
            MangaFireV2MaterialSource {
                throw IllegalStateException("private fixture must not escape the Host")
            } to ProviderHttpFailureFamily.ACCESS_PREREQUISITE_FAILED,
        )) {
            val diagnostics = mutableListOf<ProviderHttpDiagnostic>()
            val broker = offlineBroker(diagnostics, source)
            try {
                val failure = runCatching { broker.requestEncoded(request) }.exceptionOrNull()
                (failure is ProviderHostServiceException) shouldBe true
                failure?.message?.contains("private fixture") shouldBe false
                assertLocalFailure(diagnostics, family)
            } finally {
                broker.close()
            }
        }
    }

    @Test
    fun `policy failure and closed invocation stay distinct from absent access material`(): Unit = runBlocking {
        val diagnostics = mutableListOf<ProviderHttpDiagnostic>()
        val rejected = offlineBroker(diagnostics, origins = setOf("https://example.com"))
        try {
            runCatching { rejected.requestEncoded(request) }.isFailure shouldBe true
            assertLocalFailure(diagnostics, ProviderHttpFailureFamily.NETWORK_POLICY)
        } finally {
            rejected.close()
        }

        diagnostics.clear()
        val closed = offlineBroker(diagnostics)
        closed.close()
        runCatching { closed.requestEncoded(request) }.isFailure shouldBe true
        assertLocalFailure(diagnostics, ProviderHttpFailureFamily.CANCELLED)
    }

    @Test
    fun `a timed out waiter does not discard material that finishes after the request deadline`(): Unit = runBlocking {
        val release = kotlinx.coroutines.CompletableDeferred<Unit>()
        val cached = CachedMangaFireV2MaterialSource(
            loader = {
                release.await()
                MangaFireV2SessionMaterial("fixture", key, key)
            },
        )
        val diagnostics = mutableListOf<ProviderHttpDiagnostic>()
        val broker = offlineBroker(diagnostics, cached, timeoutMs = 400L)
        try {
            runCatching { broker.requestEncoded(request) }.isFailure shouldBe true
            assertLocalFailure(diagnostics, ProviderHttpFailureFamily.HOST_DEADLINE)
            release.complete(Unit)
            (cached.current() != null) shouldBe true
        } finally {
            broker.close()
        }
    }

    @Test
    fun `material lookup exceeding invocation budget is a Host deadline not an HTTP failure`(): Unit = runBlocking {
        val diagnostics = mutableListOf<ProviderHttpDiagnostic>()
        val broker = offlineBroker(
            diagnostics = diagnostics,
            source = MangaFireV2MaterialSource {
                delay(10_000)
                null
            },
            timeoutMs = 1_000L,
        )
        try {
            runCatching { broker.requestEncoded(request) }.isFailure shouldBe true
            assertLocalFailure(diagnostics, ProviderHttpFailureFamily.HOST_DEADLINE)
        } finally {
            broker.close()
        }
    }

    @Test
    fun `ordinary HTTP request construction failure is local and keeps route correlation`(): Unit = runBlocking {
        val diagnostics = mutableListOf<ProviderHttpDiagnostic>()
        val broker = offlineBroker(diagnostics)
        try {
            val invalidHeader = ProviderHttpRequest(
                method = ProviderHttpMethod.GET,
                url = "https://mangafire.to/api/titles",
                headers = mapOf("X-Fixture" to "\u0000private fixture"),
            )
            val failure = runCatching { broker.requestEncoded(invalidHeader) }.exceptionOrNull()
            (failure is ProviderHostServiceException) shouldBe true
            failure?.message?.contains("private fixture") shouldBe false
            assertLocalFailure(diagnostics, ProviderHttpFailureFamily.REQUEST_PREPARATION_FAILED)
        } finally {
            broker.close()
        }
    }

    @Test
    fun `HTTP success and subsequent local response processing failure remain separate`(): Unit = runBlocking {
        val diagnostics = mutableListOf<ProviderHttpDiagnostic>()
        val resources = ProviderResourceStore()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("Fixture")
                .body(byteArrayOf(0xc3.toByte()).toResponseBody())
                .build()
        }.build()
        val broker = DefaultProviderHttpHostService(
            owner = owner,
            resources = resources,
            policy = ProviderNetworkPolicy(allowedOrigins = setOf("https://mangafire.to")),
            cookieJar = ProviderHttpSessionStore().cookieJar(owner.providerId),
            baseClient = client,
            mangaFireV2Enabled = true,
            mangaFireV2MaterialSource = MangaFireV2MaterialSource { MangaFireV2SessionMaterial("fixture", key, key) },
            diagnosticSink = { diagnostics.add(it) },
        )
        try {
            runCatching { broker.requestEncoded(request) }.isFailure shouldBe true
            diagnostics.size shouldBe 4
            diagnostics[1].statusCode shouldBe 200
            diagnostics[1].failureFamily shouldBe null
            assertLocalFailure(diagnostics.takeLast(2), ProviderHttpFailureFamily.RESPONSE_PROCESSING_FAILED)
            (diagnostics[0].operationId == diagnostics[2].operationId) shouldBe false
            resources.releaseInvocation(owner) shouldBe 0
        } finally {
            broker.close()
        }
    }

    private fun offlineBroker(
        diagnostics: MutableList<ProviderHttpDiagnostic>,
        source: MangaFireV2MaterialSource? = null,
        origins: Set<String> = setOf("https://mangafire.to"),
        timeoutMs: Long = 20_000L,
    ): DefaultProviderHttpHostService = DefaultProviderHttpHostService(
        owner = owner,
        resources = ProviderResourceStore(),
        policy = ProviderNetworkPolicy(allowedOrigins = origins),
        cookieJar = ProviderHttpSessionStore().cookieJar(owner.providerId),
        baseClient = OkHttpClient.Builder().addInterceptor {
            error("Local failure must not reach HTTP")
        }.build(),
        invocationTimeoutMs = timeoutMs,
        mangaFireV2Enabled = true,
        mangaFireV2MaterialSource = source,
        diagnosticSink = { diagnostics.add(it) },
    )

    private fun assertLocalFailure(
        diagnostics: List<ProviderHttpDiagnostic>,
        family: ProviderHttpFailureFamily,
    ) {
        diagnostics.map { it.phase } shouldBe listOf(
            ProviderHttpDiagnosticPhase.STARTED,
            ProviderHttpDiagnosticPhase.FAILED,
        )
        diagnostics[0].operationId shouldBe diagnostics[1].operationId
        (diagnostics[0].operationId != null) shouldBe true
        diagnostics.map { it.host } shouldBe listOf("mangafire.to", "mangafire.to")
        diagnostics.map { it.mangaAllOperation } shouldBe List(2) { ProviderMangaAllHttpOperation.SEARCH }
        diagnostics.map { it.statusCode } shouldBe List(2) { null }
        diagnostics.map { it.failureFamily } shouldBe listOf(null, family)
    }
}
