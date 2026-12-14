package eu.kanade.tachiyomi.provider.runtime

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.core.provider.runtime.ProviderHostModule
import tachiyomi.core.provider.runtime.ProviderRuntimeInvocationRequest
import tachiyomi.core.provider.runtime.ProviderRuntimeLimitsDto
import tachiyomi.core.provider.runtime.ProviderRuntimeProtocol
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class ProviderRuntimeClientTest {

    @Test
    fun cancellingCaller_interruptsRemoteInvocationAndRuntimeRemainsUsable() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val storageRoot = File(context.cacheDir, "provider-runtime-client").apply {
            deleteRecursively()
        }
        val client = ProviderRuntimeClient(
            context = context,
            hostInvocationFactory = ProviderHostInvocationFactory(
                context = context,
                storageRoot = storageRoot,
            ),
        )

        val cancelled = runCatching {
            withTimeout(1_000) {
                client.invoke(
                    request = request(
                        invocationId = "cancel-me",
                        limits = ProviderRuntimeLimitsDto(
                            wallClockTimeoutMs = 30_000,
                            jsExecutionTimeoutMs = 30_000,
                            memoryLimitBytes = 8L * 1024L * 1024L,
                            stackLimitBytes = 256L * 1024L,
                        ),
                    ),
                    source = "while (true) {}".encodeToByteArray(),
                    hostPolicy = ProviderHostInvocationPolicy(
                        providerId = "org.example.reader",
                        invocationId = "cancel-me",
                    ),
                )
            }
        }.exceptionOrNull()

        assertTrue(cancelled is TimeoutCancellationException)

        val response = client.invoke(
            request = request(invocationId = "after-cancel"),
            source = "6 * 7".encodeToByteArray(),
            hostPolicy = ProviderHostInvocationPolicy(
                providerId = "org.example.reader",
                invocationId = "after-cancel",
            ),
        )

        assertEquals(null, response.failure)
        assertEquals("42", response.value)
        storageRoot.deleteRecursively()
        Unit
    }

    @Test
    fun consecutivePages_reuseBinderButIdleBindingEventuallyCloses() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val events = CopyOnWriteArrayList<ProviderRuntimeBindingPhase>()
        val client = ProviderRuntimeClient(
            context = context,
            hostInvocationFactory = ProviderHostInvocationFactory(context = context),
            bindingObserver = { events.add(it) },
            bindingIdleTimeoutMs = 1_000L,
        )

        suspend fun invoke(id: String): String? {
            val result = client.invoke(
                request = request(invocationId = id),
                source = "6 * 7".encodeToByteArray(),
                hostPolicy = ProviderHostInvocationPolicy(
                    providerId = "org.example.reader",
                    invocationId = id,
                ),
            )
            assertEquals(null, result.failure)
            return result.value
        }

        assertEquals("42", invoke("page-first"))
        assertEquals("42", invoke("page-second"))
        assertEquals(1, events.count { it == ProviderRuntimeBindingPhase.BIND_STARTED })
        assertEquals(1, events.count { it == ProviderRuntimeBindingPhase.BIND_REUSED })

        delay(1_500L)
        assertTrue(events.contains(ProviderRuntimeBindingPhase.BIND_INVALIDATED))
        assertEquals("42", invoke("page-after-idle"))
        assertEquals(2, events.count { it == ProviderRuntimeBindingPhase.BIND_STARTED })
    }

    @Test
    fun concurrentHttpPromises_preserveIndependentSourceFanout() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val initialFanout = CountDownLatch(4)
        val calls = AtomicInteger()
        val active = AtomicInteger()
        val peak = AtomicInteger()
        val http = OkHttpClient.Builder().addInterceptor { chain ->
            val number = calls.incrementAndGet()
            val current = active.incrementAndGet()
            peak.updateAndGet { maxOf(it, current) }
            try {
                if (number <= 4) {
                    initialFanout.countDown()
                    check(initialFanout.await(3, TimeUnit.SECONDS)) { "HTTP requests did not overlap" }
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("fixture")
                    .body("x".repeat(80 * 1024).toResponseBody())
                    .build()
            } finally {
                active.decrementAndGet()
            }
        }.build()
        val client = ProviderRuntimeClient(
            context = context,
            hostInvocationFactory = ProviderHostInvocationFactory(context = context, baseHttpClient = http),
        )
        val invocationId = "parallel-http"
        val policy = ProviderHostInvocationPolicy(
            providerId = "org.example.reader",
            invocationId = invocationId,
            networkOrigins = setOf("https://example.org"),
        )
        val response = client.invoke(
            request = request(
                invocationId,
                ProviderRuntimeLimitsDto(wallClockTimeoutMs = 8_000, jsExecutionTimeoutMs = 7_000),
            ).copy(hostModules = policy.allowedHostModules()),
            source = """
                const replies = await Promise.all([1, 2, 3, 4].map(n =>
                    tsuzuki.http.request("GET", "https://example.org/" + n, "{}", null)
                ));
                replies.map(raw => JSON.parse(raw).body.length).join(",")
            """.trimIndent().encodeToByteArray(),
            hostPolicy = policy,
        )
        assertTrue(ProviderHostModule.HTTP in policy.allowedHostModules())
        assertEquals(null, response.failure)
        assertEquals("81920,81920,81920,81920", response.value)
        assertEquals(4, calls.get())
        assertEquals(4, peak.get())
    }

    private fun request(
        invocationId: String,
        limits: ProviderRuntimeLimitsDto = ProviderRuntimeLimitsDto(),
    ) = ProviderRuntimeInvocationRequest(
        protocolVersion = ProviderRuntimeProtocol.VERSION,
        invocationId = invocationId,
        providerId = "org.example.reader",
        artifactVersionCode = 1,
        capabilityId = "reading.pages",
        capabilityVersion = 1,
        configurationFingerprint = "instrumentation",
        fileName = "main.js",
        limits = limits,
    )
}
