package tachiyomi.core.provider.runtime

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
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
        MangaBallResponseProjection.operation(provider, post, url) shouldBe ProviderMangaBallHttpOperation.INVENTORY
        MangaBallResponseProjection.operation(provider, ProviderHttpMethod.GET, url) shouldBe null
        MangaBallResponseProjection.operation("org.example.other", post, url) shouldBe null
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
        val original = """
            {"code":200,"data":[{"id":"a","number":"1","language":"en","other":"${"x".repeat(500)}"},null]}
        """.trimIndent()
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
    fun `broker projects successful exact inventory only and preserves ordinary response limit`() = runBlocking {
        val origin = "https://mangaball.net"
        val route = "$origin/api/v1/chapter/chapter-listing-by-title-id"
        val body = """
            {"code":200,"data":[{"id":"chapter","language":"en","unused":"${"x".repeat(500)}"}]}
        """.trimIndent()
        val request = ProviderHttpRequest(ProviderHttpMethod.POST, route, body = """{"title_id":"work"}""")
        for ((provider, status, eligible) in listOf(
            Triple("app.tsuzuki.mangaall", 200, true),
            Triple("org.example.other", 200, false),
            Triple("app.tsuzuki.mangaall", 403, false),
        )) {
            val diagnostics = mutableListOf<ProviderHttpDiagnostic>()
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(status)
                    .message("fixture")
                    .body(body.toResponseBody())
                    .build()
            }.build()
            DefaultProviderHttpHostService(
                owner = ProviderResourceOwner(provider, "inventory"),
                resources = ProviderResourceStore(),
                policy = ProviderNetworkPolicy(allowedOrigins = setOf(origin), allowLocalNetwork = false),
                cookieJar = ProviderHttpSessionStore().cookieJar(provider),
                baseClient = client,
                maxTextChars = 160,
                diagnosticSink = diagnostics::add,
            ).use { http ->
                val response = runCatching { http.request(request) }
                if (eligible) {
                    val expected = """{"code":200,"data":[{"id":"chapter","language":"en"}]}"""
                    response.getOrThrow() shouldBe ProviderHttpResponse(200, expected)
                    diagnostics.last().phase shouldBe ProviderHttpDiagnosticPhase.SUCCEEDED
                    diagnostics.map { it.mangaBallOperation }.distinct() shouldBe
                        listOf(ProviderMangaBallHttpOperation.INVENTORY)
                } else {
                    response.isFailure shouldBe true
                    diagnostics.last().failureFamily shouldBe ProviderHttpFailureFamily.RESPONSE_LIMIT
                }
            }
        }
    }

    @Test
    fun `scoped projection removes other facets without hiding work conflicts`() {
        val request = ProviderRuntimeInvocationRequest(
            protocolVersion = ProviderRuntimeProtocol.VERSION,
            invocationId = "test",
            providerId = "app.tsuzuki.mangaall",
            artifactVersionCode = 17,
            capabilityId = "reading.chapters",
            capabilityVersion = 1,
            configurationFingerprint = "fixture",
            fileName = "main.js",
            limits = ProviderRuntimeLimitsDto(),
        )
        val input = """
            {"binding":{"providerId":"app.tsuzuki.mangaall","externalWorkId":"mangaball:work","facetId":"pt"}}
        """.trimIndent()
        val scope = requireNotNull(MangaBallInventoryScope.fromInvocation(request, input))
        scope.forRequest("""{"title_id":"work"}""") shouldBe scope
        scope.forRequest("""{"title_id":"other"}""") shouldBe null
        MangaBallInventoryScope.fromInvocation(request.copy(capabilityId = "reading.lookup"), input) shouldBe null
        val lookup = MangaBallInventoryScope.fromInvocation(
            request.copy(capabilityId = "reading.lookup"),
            """{"requestedLanguage":"pt","titles":["Title"]}""",
        )
        lookup?.forRequest("""{"title_id":"work"}""") shouldBe scope
        lookup?.forRequest("""{"title_id":"work","unexpected":true}""") shouldBe null
        lookup?.forRequest("""{"title_id":"invalid/work"}""") shouldBe null
        MangaBallInventoryScope.fromInvocation(request.copy(artifactVersionCode = 16), input) shouldBe null
        MangaBallInventoryScope.fromInvocation(request.copy(artifactVersionCode = 18), input) shouldBe scope
        MangaBallInventoryScope.fromInvocation(request.copy(artifactVersionCode = 19), input) shouldBe scope
        MangaBallInventoryScope.fromInvocation(request.copy(artifactVersionCode = 20), input) shouldBe scope
        MangaBallInventoryScope.fromInvocation(request.copy(artifactVersionCode = 21), input) shouldBe null
        val other = """{"id":"en","title_id":"work","language":"en","name":"${"x".repeat(500)}"}"""
        val chosen = """{"id":"pt","title_id":"work","language":"pt-pt"}"""
        val brazil = """{"id":"br","title_id":"work","language":"pt-br"}"""
        val body = """{"code":200,"data":[$other,$chosen,$brazil]}"""
        val expected = """{"code":200,"data":[$chosen]}"""
        MangaBallResponseProjection.project(body, 150, scope) shouldBe expected
        runCatching { MangaBallResponseProjection.project(body, 150) }.isFailure shouldBe true
        val conflict = body.replace(other, other.replace("work", "foreign"))
        runCatching { MangaBallResponseProjection.project(conflict, 150, scope) }.isFailure shouldBe true
        val missingLanguage = body.replace(other, other.replace("\"language\":\"en\",", ""))
        runCatching { MangaBallResponseProjection.project(missingLanguage, 150, scope) }.isFailure shouldBe true
    }

    @Test
    fun `large retained facet uses inventory transport but ordinary IPC remains bounded`() = runBlocking {
        val route = "https://mangaball.net/api/v1/chapter/chapter-listing-by-title-id"
        val request = ProviderRuntimeInvocationRequest(
            protocolVersion = ProviderRuntimeProtocol.VERSION,
            invocationId = "large",
            providerId = "app.tsuzuki.mangaall",
            artifactVersionCode = 17,
            capabilityId = "reading.chapters",
            capabilityVersion = 1,
            configurationFingerprint = "fixture",
            fileName = "main.js",
            limits = ProviderRuntimeLimitsDto(),
        )
        val scope = requireNotNull(
            MangaBallInventoryScope.fromInvocation(
                request,
                """
                    {"binding":{"providerId":"app.tsuzuki.mangaall","externalWorkId":"mangaball:work","facetId":"en"}}
                """.trimIndent(),
            ),
        )
        val original = (1..6_000).joinToString(prefix = """{"code":200,"data":[""", postfix = "]}") { id ->
            """{"id":"c$id","title_id":"work","language":"en","number":"$id"}"""
        }
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("fixture")
                .body(original.toResponseBody())
                .build()
        }.build()
        val httpRequest = ProviderHttpRequest(ProviderHttpMethod.POST, route, body = """{"title_id":"work"}""")
        for (allowedScope in listOf(scope, null)) {
            DefaultProviderHttpHostService(
                owner = ProviderResourceOwner(request.providerId, "large"),
                resources = ProviderResourceStore(),
                policy = ProviderNetworkPolicy(
                    allowedOrigins = setOf("https://mangaball.net"),
                    allowLocalNetwork = false,
                ),
                cookieJar = ProviderHttpSessionStore().cookieJar(request.providerId),
                baseClient = client,
                mangaBallInventoryScope = allowedScope,
            ).use { http ->
                runCatching { http.request(httpRequest) }.isFailure shouldBe true
                val result = runCatching { http.requestEncoded(httpRequest) }
                if (allowedScope == null) {
                    result.isFailure shouldBe true
                } else {
                    (result.getOrThrow().length > ProviderHttpProtocol.MAX_RESPONSE_JSON_CHARS) shouldBe true
                    val envelope = Json.parseToJsonElement(result.getOrThrow()) as JsonObject
                    val content = (envelope["body"] as kotlinx.serialization.json.JsonPrimitive).content
                    Json.parseToJsonElement(content) shouldBe Json.parseToJsonElement(original)
                }
            }
        }
    }

    @Test
    fun `code18 can project multi MiB raw inventories but only in an exact scoped transport`() = runBlocking {
        val route = "https://mangaball.net/api/v1/chapter/chapter-listing-by-title-id"
        val request = ProviderRuntimeInvocationRequest(
            protocolVersion = ProviderRuntimeProtocol.VERSION,
            invocationId = "code18-large",
            providerId = "app.tsuzuki.mangaall",
            artifactVersionCode = 18,
            capabilityId = "reading.lookup",
            capabilityVersion = 1,
            configurationFingerprint = "fixture",
            fileName = "main.js",
            limits = ProviderRuntimeLimitsDto(),
        )
        val lookup = requireNotNull(
            MangaBallInventoryScope.fromInvocation(
                request,
                """{"requestedLanguage":"pt-br","titles":["Fixture"]}""",
            ),
        )
        val raw = (1..2_000).joinToString(
            prefix = """{"code":200,"ALL_CHAPTERS":[""",
            postfix = "]}",
        ) { id ->
            val padding = "x".repeat(2_048)
            """{"number":$id,"unused":"$padding","translations":[""" +
                """{"id":"en$id","title_id":"work","language":"en"},""" +
                """{"id":"br$id","title_id":"work","language":"pt-br"}]}"""
        }
        (raw.length > MangaBallResponseProjection.MAX_UPSTREAM_CHARS) shouldBe true
        (raw.length < MangaBallResponseProjection.MAX_SCOPED_UPSTREAM_CHARS) shouldBe true
        val exactRequest = ProviderHttpRequest(ProviderHttpMethod.POST, route, body = """{"title_id":"work"}""")
        val scoped = requireNotNull(lookup.forRequest(exactRequest.body))
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("fixture")
                .body(raw.toResponseBody())
                .build()
        }.build()
        for (invocationScope in listOf(lookup, null)) {
            val diagnostics = mutableListOf<ProviderHttpDiagnostic>()
            DefaultProviderHttpHostService(
                owner = ProviderResourceOwner(request.providerId, "code18-large"),
                resources = ProviderResourceStore(),
                policy = ProviderNetworkPolicy(
                    allowedOrigins = setOf("https://mangaball.net"),
                    allowLocalNetwork = false,
                ),
                cookieJar = ProviderHttpSessionStore().cookieJar(request.providerId),
                baseClient = client,
                mangaBallInventoryScope = invocationScope,
                diagnosticSink = diagnostics::add,
            ).use { http ->
                val ordinary = runCatching { http.request(exactRequest) }
                ordinary.isFailure shouldBe true
                val result = runCatching { http.requestEncoded(exactRequest) }
                if (invocationScope == null) {
                    result.isFailure shouldBe true
                    diagnostics.last().failureFamily shouldBe ProviderHttpFailureFamily.RESPONSE_LIMIT
                } else {
                    val expected = (1..2_000).joinToString(
                        prefix = """{"code":200,"ALL_CHAPTERS":[""",
                        postfix = "]}",
                    ) { id ->
                        """{"number":$id,"translations":[{"id":"br$id","title_id":"work","language":"pt-br"}]}"""
                    }
                    val envelope = Json.parseToJsonElement(result.getOrThrow()) as JsonObject
                    val body = (envelope["body"] as kotlinx.serialization.json.JsonPrimitive).content
                    Json.parseToJsonElement(body) shouldBe Json.parseToJsonElement(expected)
                    diagnostics.last().responseCharsObserved shouldBe raw.length.toLong()
                    (body.length <= ProviderHttpProtocol.MAX_INVENTORY_BODY_CHARS) shouldBe true
                    (result.getOrThrow().length <= ProviderHttpProtocol.MAX_INVENTORY_JSON_CHARS) shouldBe true
                }
            }
        }

        val limit = ProviderHttpProtocol.MAX_INVENTORY_BODY_CHARS
        val conflicting = raw.replaceFirst("""{"id":"en1","title_id":"work"""", """{"id":"en1","title_id":"other"""")
        runCatching { MangaBallResponseProjection.project(conflicting, limit, scoped, true) }.isFailure shouldBe true
        val truncated = raw.dropLast(2)
        runCatching { MangaBallResponseProjection.project(truncated, limit, scoped, true) }.isFailure shouldBe true
        val oversized = "x".repeat(MangaBallResponseProjection.MAX_SCOPED_UPSTREAM_CHARS + 1)
        runCatching { MangaBallResponseProjection.project(oversized, limit, scoped, true) }.isFailure shouldBe true
        runCatching { MangaBallResponseProjection.project(raw, limit, scoped) }.isFailure shouldBe true
    }

    @Test
    fun `rejects rather than truncating oversized retained evidence or malformed groups`() {
        val body = """{"data":[{"id":"${"x".repeat(500)}","language":"en"}]}"""
        runCatching { MangaBallResponseProjection.project(body, 100) }.isFailure shouldBe true
        val malformed = """{"ALL_CHAPTERS":[{"translations":null,"other":"${"x".repeat(500)}"}]}"""
        runCatching { MangaBallResponseProjection.project(malformed, 100) }.isFailure shouldBe true
        val nested = """{"data":[],"unused":""" + "[".repeat(100) + "0" + "]".repeat(100) + "}"
        runCatching { MangaBallResponseProjection.project(nested, 100) }.isFailure shouldBe true
        val tooLarge = "x".repeat(MangaBallResponseProjection.MAX_UPSTREAM_CHARS + 1)
        runCatching { MangaBallResponseProjection.project(tooLarge, 100) }.isFailure shouldBe true
    }
}
