package tachiyomi.core.provider.runtime

import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.jupiter.api.Test
import java.util.concurrent.TimeUnit
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

class ProviderHttpInvocationDeadlineTest {

    @Test
    fun `router can return healthy evidence after a bounded slow source fails`() = runBlocking {
        MockWebServer().use { healthy ->
            MockWebServer().use { slow ->
                healthy.enqueue(MockResponse.Builder().body("healthy").build())
                slow.enqueue(
                    MockResponse.Builder().body("late").bodyDelay(4, TimeUnit.SECONDS).build(),
                )
                healthy.start()
                slow.start()
                val owner = ProviderResourceOwner("app.tsuzuki.mangaall", "router-deadline")
                val origins = listOf(healthy, slow).mapTo(mutableSetOf()) { server ->
                    server.url("/").let { "${it.scheme}://${it.host}:${it.port}" }
                }
                DefaultProviderHttpHostService(
                    owner = owner,
                    resources = ProviderResourceStore(),
                    policy = ProviderNetworkPolicy(origins, allowLocalNetwork = true),
                    cookieJar = ProviderHttpSessionStore().cookieJar(owner.providerId),
                    invocationTimeoutMs = 1_000L,
                ).use { http ->
                    val runtime = ProviderQuickJsRuntime(
                        limits = ProviderRuntimeLimits(wallClockTimeoutMs = 3_000L, jsExecutionTimeoutMs = 2_500L),
                    )
                    val result = runtime.evaluate(
                        source = """
                            const replies = await Promise.all([
                                tsuzuki.http.get('${healthy.url("/")}').catch(() => "failed"),
                                tsuzuki.http.get('${slow.url("/")}').catch(() => "failed")
                            ]);
                            replies.join("|")
                        """.trimIndent(),
                        hostServices = ProviderHostServices(http = http),
                    )
                    result shouldBe ProviderScriptExecution.Success("healthy|failed")
                }
            }
        }
    }

    @Test
    fun `http broker stops an in flight request at the invocation deadline`() = runBlocking {
        val server = MockWebServer()
        server.enqueue(
            MockResponse.Builder()
                .body("late")
                .bodyDelay(2, TimeUnit.SECONDS)
                .build(),
        )
        server.start()

        try {
            val owner = ProviderResourceOwner("org.example.deadline", "invocation-deadline")
            val origin = server.url("/").let { "${it.scheme}://${it.host}:${it.port}" }
            val http = DefaultProviderHttpHostService(
                owner = owner,
                resources = ProviderResourceStore(),
                policy = ProviderNetworkPolicy(
                    allowedOrigins = setOf(origin),
                    allowLocalNetwork = true,
                ),
                cookieJar = ProviderHttpSessionStore().cookieJar(owner.providerId),
                invocationTimeoutMs = 250,
            )

            val started = TimeSource.Monotonic.markNow()
            val failed = runCatching {
                http.getText(server.url("/slow").toString())
            }.isFailure

            failed.shouldBeTrue()
            (started.elapsedNow() < 1_000.milliseconds).shouldBeTrue()
        } finally {
            server.close()
        }
    }
}
