package tachiyomi.core.provider.runtime

import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketAddress
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.file.Path
import java.util.UUID
import javax.net.SocketFactory
import java.util.concurrent.TimeUnit

class ProviderHttpDiagnosticsTest {
    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `http diagnostics classify response body deadline without leaking path or query`(): Unit = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse.Builder()
                .body("late")
                .bodyDelay(3, TimeUnit.SECONDS)
                .build(),
        )
        server.start()

        try {
            val owner = ProviderResourceOwner("org.example.diagnostics", "http-diagnostics")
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
                invocationTimeoutMs = 1000,
                diagnosticSink = diagnostics::add,
            )

            runCatching {
                http.getText(server.url("/secret-title?q=one-piece").toString())
            }

            diagnostics.shouldHaveSize(2)
            diagnostics.first().let { started ->
                started.phase shouldBe ProviderHttpDiagnosticPhase.STARTED
                started.host shouldBe server.url("/").host
                started.timeoutMs shouldBe 1000L
                started.statusCode shouldBe null
                started.failureFamily shouldBe null
                (started.operationId?.matches(Regex("[0-9a-f-]{36}")) == true) shouldBe true
            }
            diagnostics.last().let { failed ->
                failed.phase shouldBe ProviderHttpDiagnosticPhase.FAILED
                failed.host shouldBe server.url("/").host
                failed.timeoutMs shouldBe 1000L
                (failed.elapsedMs >= 0L) shouldBe true
                failed.statusCode shouldBe 200
                failed.failureFamily shouldBe ProviderHttpFailureFamily.HOST_DEADLINE
                failed.operationId shouldBe diagnostics.first().operationId
            }

            diagnostics.joinToString().shouldNotContain("secret-title")
            diagnostics.joinToString().shouldNotContain("one-piece")
        } finally {
            server.close()
        }
    }

    @Test
    fun `http resource diagnostics preserve the snapshot request context for a refused response`(): Unit = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse.Builder().code(403).body("refused").build())
        server.start()
        try {
            val owner = ProviderResourceOwner("org.example.diagnostics", "snapshot-http-context")
            val origin = server.url("/").let { "${it.scheme}://${it.host}:${it.port}" }
            val diagnostics = mutableListOf<ProviderHttpDiagnostic>()
            val contextId = java.util.UUID.randomUUID().toString()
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
            val error = runCatching {
                http.getResource(server.url("/api/manga/131/chapters/list?lang=en").toString(), contextId)
            }.exceptionOrNull()
            (error is ProviderHostServiceException) shouldBe true
            diagnostics.shouldHaveSize(2)
            diagnostics.first().phase shouldBe ProviderHttpDiagnosticPhase.STARTED
            diagnostics.last().phase shouldBe ProviderHttpDiagnosticPhase.FAILED
            diagnostics.all { it.requestContextId == contextId } shouldBe true
            diagnostics.first().operationId shouldBe diagnostics.last().operationId
            diagnostics.last().statusCode shouldBe 403
            diagnostics.last().failureFamily shouldBe ProviderHttpFailureFamily.HTTP_STATUS
            diagnostics.joinToString().shouldNotContain("api/manga")
            diagnostics.joinToString().shouldNotContain("lang=en")
            diagnostics.joinToString().shouldNotContain("refused")
        } finally {
            server.close()
        }
    }

    @Test
    fun snapshot_failure_correlates_parent_operation_with_http_refusal(): Unit = runBlocking {
        val server = MockWebServer()
        server.enqueue(MockResponse.Builder().code(403).body("refused").build())
        server.start()
        val owner = ProviderResourceOwner("app.tsuzuki.mangaall", "snapshot-parent-correlation")
        val resources = ProviderResourceStore()
        val httpEvents = mutableListOf<ProviderHttpDiagnostic>()
        val snapshotEvents = mutableListOf<MangaAllSnapshotDiagnostic>()
        val delegate = DefaultProviderHttpHostService(
            owner = owner,
            resources = resources,
            policy = ProviderNetworkPolicy(
                allowedOrigins = setOf(
                    server.url("/").let { "${it.scheme}://${it.host}:${it.port}" },
                ),
                allowLocalNetwork = true,
            ),
            cookieJar = ProviderHttpSessionStore().cookieJar(owner.providerId),
            diagnosticSink = httpEvents::add,
        )
        val bridge = object : ProviderDiagnosticContextHttpHostService {
            override suspend fun getText(url: String): String = error("Unexpected text transport")

            override suspend fun getResource(url: String): ProviderResourceHandle =
                delegate.getResource(server.url("/api/manga/131/chapters/list?lang=en").toString())

            override suspend fun getResource(
                url: String,
                requestContextId: String,
            ): ProviderResourceHandle {
                url shouldBe "https://mangadot.net/api/manga/131/chapters/list?lang=en"
                return delegate.getResource(
                    server.url("/api/manga/131/chapters/list?lang=en").toString(),
                    requestContextId,
                )
            }
        }
        val snapshot = MangaAllFutureHostChapterSnapshot(
            owner = owner,
            http = bridge,
            resources = resources,
            storage = FileProviderStorageHostService(
                tempDir.resolve("snapshot-correlation").toFile(),
                owner.providerId,
            ),
            diagnosticSink = snapshotEvents::add,
        )

        try {
            val error = runCatching { snapshot.start("mangadot:131", "en") }.exceptionOrNull()
            (error is ProviderHostServiceException) shouldBe true
            snapshotEvents.shouldHaveSize(1)
            val failure = snapshotEvents.single()
            failure.stage shouldBe MangaAllSnapshotStage.TRANSPORT
            failure.failure shouldBe MangaAllSnapshotFailure.HOST_SERVICE
            httpEvents.shouldHaveSize(2)
            httpEvents.map { it.phase } shouldBe listOf(
                ProviderHttpDiagnosticPhase.STARTED,
                ProviderHttpDiagnosticPhase.FAILED,
            )
            httpEvents.all { it.requestContextId == failure.operationId } shouldBe true
            httpEvents.first().operationId shouldBe httpEvents.last().operationId
            httpEvents.last().statusCode shouldBe 403
            httpEvents.last().failureFamily shouldBe ProviderHttpFailureFamily.HTTP_STATUS
            httpEvents.joinToString().shouldNotContain("/api/manga")
            httpEvents.joinToString().shouldNotContain("lang=en")
            httpEvents.joinToString().shouldNotContain("refused")
            server.requestCount shouldBe 1
        } finally {
            delegate.close()
            server.close()
        }
    }

    @Test
    fun closed_broker_emits_a_correlated_cancellation_before_call_creation(): Unit = runBlocking {
        val server = MockWebServer()
        server.start()
        val owner = ProviderResourceOwner("org.example.diagnostics", "closed-broker")
        val contextId = UUID.randomUUID().toString()
        val diagnostics = mutableListOf<ProviderHttpDiagnostic>()
        val http = DefaultProviderHttpHostService(
            owner = owner,
            resources = ProviderResourceStore(),
            policy = ProviderNetworkPolicy(
                allowedOrigins = setOf(
                    server.url("/").let { "${it.scheme}://${it.host}:${it.port}" },
                ),
                allowLocalNetwork = true,
            ),
            cookieJar = ProviderHttpSessionStore().cookieJar(owner.providerId),
            diagnosticSink = diagnostics::add,
        )
        try {
            http.close()
            val error = runCatching {
                http.getResource(server.url("/private?token=hidden").toString(), contextId)
            }.exceptionOrNull()
            (error is ProviderHostServiceException) shouldBe true
            diagnostics.shouldHaveSize(2)
            diagnostics.first().phase shouldBe ProviderHttpDiagnosticPhase.STARTED
            diagnostics.last().phase shouldBe ProviderHttpDiagnosticPhase.FAILED
            diagnostics.all { it.requestContextId == contextId } shouldBe true
            diagnostics.first().operationId shouldBe diagnostics.last().operationId
            diagnostics.last().statusCode shouldBe null
            diagnostics.last().failureFamily shouldBe ProviderHttpFailureFamily.CANCELLED
            diagnostics.joinToString().shouldNotContain("private")
            diagnostics.joinToString().shouldNotContain("token")
            server.requestCount shouldBe 0
        } finally {
            server.close()
        }
    }

    @Test
    fun network_policy_rejection_is_recorded_without_opening_a_connection(): Unit = runBlocking {
        val allowed = MockWebServer()
        val blocked = MockWebServer()
        allowed.start()
        blocked.start()
        val owner = ProviderResourceOwner("org.example.diagnostics", "policy-preflight")
        val contextId = UUID.randomUUID().toString()
        val diagnostics = mutableListOf<ProviderHttpDiagnostic>()
        val allowedOrigin = allowed.url("/").let { "${it.scheme}://${it.host}:${it.port}" }
        val http = DefaultProviderHttpHostService(
            owner = owner,
            resources = ProviderResourceStore(),
            policy = ProviderNetworkPolicy(
                allowedOrigins = setOf(allowedOrigin),
                allowLocalNetwork = true,
            ),
            cookieJar = ProviderHttpSessionStore().cookieJar(owner.providerId),
            diagnosticSink = diagnostics::add,
        )
        try {
            val error = runCatching {
                http.getResource(blocked.url("/not-allowed").toString(), contextId)
            }.exceptionOrNull()
            (error is ProviderNetworkPolicyException) shouldBe true
            diagnostics.shouldHaveSize(2)
            diagnostics.last().failureFamily shouldBe ProviderHttpFailureFamily.NETWORK_POLICY
            diagnostics.last().statusCode shouldBe null
            diagnostics.all { it.requestContextId == contextId } shouldBe true
            blocked.requestCount shouldBe 0
        } finally {
            http.close()
            allowed.close()
            blocked.close()
        }
    }

    @Test
    fun dns_failure_is_not_misclassified_as_a_policy_refusal(): Unit = runBlocking {
        val owner = ProviderResourceOwner("org.example.diagnostics", "dns-failure")
        val contextId = UUID.randomUUID().toString()
        val diagnostics = mutableListOf<ProviderHttpDiagnostic>()
        val http = DefaultProviderHttpHostService(
            owner = owner,
            resources = ProviderResourceStore(),
            policy = ProviderNetworkPolicy(
                allowedOrigins = setOf("https://manga.example"),
                addressResolver = ProviderAddressResolver {
                    throw UnknownHostException("private resolver detail")
                },
            ),
            cookieJar = ProviderHttpSessionStore().cookieJar(owner.providerId),
            diagnosticSink = diagnostics::add,
        )
        try {
            runCatching {
                http.getResource("https://manga.example/api/chapters?lang=en", contextId)
            }.isFailure shouldBe true
            diagnostics.shouldHaveSize(2)
            diagnostics.last().failureFamily shouldBe ProviderHttpFailureFamily.DNS
            diagnostics.last().statusCode shouldBe null
            diagnostics.all { it.requestContextId == contextId } shouldBe true
            diagnostics.joinToString().shouldNotContain("private resolver detail")
            diagnostics.joinToString().shouldNotContain("api/chapters")
        } finally {
            http.close()
        }
    }

    @Test
    fun refused_loopback_connection_is_classified_as_connect_failure(): Unit = runBlocking {
        val port = ServerSocket(0).use { it.localPort }
        val owner = ProviderResourceOwner("org.example.diagnostics", "connect-failure")
        val contextId = UUID.randomUUID().toString()
        val diagnostics = mutableListOf<ProviderHttpDiagnostic>()
        val http = DefaultProviderHttpHostService(
            owner = owner,
            resources = ProviderResourceStore(),
            policy = ProviderNetworkPolicy(
                allowedOrigins = setOf("http://127.0.0.1:$port"),
                allowLocalNetwork = true,
            ),
            cookieJar = ProviderHttpSessionStore().cookieJar(owner.providerId),
            baseClient = OkHttpClient.Builder()
                .connectTimeout(300, TimeUnit.MILLISECONDS)
                .build(),
            invocationTimeoutMs = 2_000,
            diagnosticSink = diagnostics::add,
        )
        try {
            runCatching {
                http.getResource("http://127.0.0.1:$port/api/chapters", contextId)
            }.isFailure shouldBe true
            diagnostics.shouldHaveSize(2)
            diagnostics.last().failureFamily shouldBe ProviderHttpFailureFamily.CONNECT
            diagnostics.last().statusCode shouldBe null
            diagnostics.all { it.requestContextId == contextId } shouldBe true
        } finally {
            http.close()
        }
    }

    @Test
    fun socket_read_timeout_is_distinct_from_the_invocation_deadline(): Unit = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse.Builder()
                .body("late")
                .bodyDelay(2, TimeUnit.SECONDS)
                .build(),
        )
        server.start()
        val owner = ProviderResourceOwner("org.example.diagnostics", "read-timeout")
        val contextId = UUID.randomUUID().toString()
        val diagnostics = mutableListOf<ProviderHttpDiagnostic>()
        val http = DefaultProviderHttpHostService(
            owner = owner,
            resources = ProviderResourceStore(),
            policy = ProviderNetworkPolicy(
                allowedOrigins = setOf(
                    server.url("/").let { "${it.scheme}://${it.host}:${it.port}" },
                ),
                allowLocalNetwork = true,
            ),
            cookieJar = ProviderHttpSessionStore().cookieJar(owner.providerId),
            baseClient = OkHttpClient.Builder()
                .readTimeout(150, TimeUnit.MILLISECONDS)
                .build(),
            invocationTimeoutMs = 5_000,
            diagnosticSink = diagnostics::add,
        )
        try {
            runCatching {
                http.getResource(server.url("/slow-body").toString(), contextId)
            }.isFailure shouldBe true
            diagnostics.shouldHaveSize(2)
            diagnostics.last().failureFamily shouldBe ProviderHttpFailureFamily.READ_TIMEOUT
            diagnostics.last().statusCode shouldBe 200
            diagnostics.all { it.requestContextId == contextId } shouldBe true
        } finally {
            http.close()
            server.close()
        }
    }


    @Test
    fun socket_connect_timeout_is_not_misclassified_as_read_timeout(): Unit = runBlocking {
        val owner = ProviderResourceOwner("org.example.diagnostics", "connect-timeout")
        val contextId = UUID.randomUUID().toString()
        val diagnostics = mutableListOf<ProviderHttpDiagnostic>()
        val socketFactory = object : SocketFactory() {
            private fun timedOutSocket(): Socket = object : Socket() {
                override fun connect(endpoint: SocketAddress, timeout: Int) {
                    throw SocketTimeoutException("connect timed out")
                }
            }

            override fun createSocket(): Socket = timedOutSocket()

            override fun createSocket(host: String, port: Int): Socket = timedOutSocket()

            override fun createSocket(
                host: String,
                port: Int,
                localHost: InetAddress,
                localPort: Int,
            ): Socket = timedOutSocket()

            override fun createSocket(host: InetAddress, port: Int): Socket = timedOutSocket()

            override fun createSocket(
                address: InetAddress,
                port: Int,
                localAddress: InetAddress,
                localPort: Int,
            ): Socket = timedOutSocket()
        }
        val http = DefaultProviderHttpHostService(
            owner = owner,
            resources = ProviderResourceStore(),
            policy = ProviderNetworkPolicy(
                allowedOrigins = setOf("http://127.0.0.1:1"),
                allowLocalNetwork = true,
            ),
            cookieJar = ProviderHttpSessionStore().cookieJar(owner.providerId),
            baseClient = OkHttpClient.Builder()
                .socketFactory(socketFactory)
                .build(),
            invocationTimeoutMs = 5_000,
            diagnosticSink = diagnostics::add,
        )
        try {
            runCatching {
                http.getResource("http://127.0.0.1:1/api/chapters", contextId)
            }.isFailure shouldBe true
            diagnostics.shouldHaveSize(2)
            diagnostics.last().failureFamily shouldBe ProviderHttpFailureFamily.CONNECT
            diagnostics.last().statusCode shouldBe null
            diagnostics.all { it.requestContextId == contextId } shouldBe true
        } finally {
            http.close()
        }
    }

}
