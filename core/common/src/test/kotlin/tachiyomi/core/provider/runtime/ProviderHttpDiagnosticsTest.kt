package tachiyomi.core.provider.runtime

import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldNotContain
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.jupiter.api.Test
import java.util.concurrent.TimeUnit

class ProviderHttpDiagnosticsTest {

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
}
