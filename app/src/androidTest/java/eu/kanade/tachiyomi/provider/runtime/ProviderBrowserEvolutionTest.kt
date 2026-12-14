package eu.kanade.tachiyomi.provider.runtime

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Headers.Companion.headersOf
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.core.provider.runtime.ProviderNetworkPolicy
import java.util.UUID
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class ProviderBrowserEvolutionTest {

    @Test
    fun delayedSelectorBecomesAvailableWithoutReloading() = runBlocking {
        withBrowser(
            """
            <html><body><script>
              setTimeout(() => {
                const node = document.createElement('div');
                node.id = 'probe';
                node.textContent = 'ready';
                document.body.appendChild(node);
              }, 600);
            </script></body></html>
            """.trimIndent(),
        ) { browser, server ->
            assertEquals("ready", browser.readText(server.url("/page").toString(), "#probe"))
        }
    }

    @Test
    fun incompleteTypedJsonWaitsForValidPayload() = runBlocking {
        withBrowser(
            """
            <html><body>
              <script id="probe" type="application/json">{"ready":</script>
              <script>
                setTimeout(() => {
                  document.getElementById('probe').textContent = '{"ready":true}';
                }, 600);
              </script>
            </body></html>
            """.trimIndent(),
        ) { browser, server ->
            assertEquals(
                """{"ready":true}""",
                browser.readText(server.url("/page").toString(), "#probe"),
            )
        }
    }

    @Test
    fun emptyOrdinaryTextRemainsValid() = runBlocking {
        withBrowser("<html><body><div id='probe'></div></body></html>") { browser, server ->
            assertEquals("", browser.readText(server.url("/page").toString(), "#probe"))
        }
    }

    @Test
    fun oversizedDomResultFailsBeforeReturningText() = runBlocking {
        withBrowser(
            "<html><body><div id='probe'>123456789</div></body></html>",
            maxTextChars = 8,
        ) { browser, server ->
            val failure = runCatching { browser.readText(server.url("/page").toString(), "#probe") }
                .exceptionOrNull()
            assertEquals("Provider browser result exceeds the text limit", failure?.message)
        }
    }

    @Test
    fun deniedNavigationDoesNotReturnContentFromErrorPage() = runBlocking {
        withBrowser(
            "<html><body><div id='probe'>must not be returned</div></body></html>",
            status = 403,
            challenge = true,
        ) { browser, server ->
            val failure = runCatching { browser.readText(server.url("/page").toString(), "#probe") }
                .exceptionOrNull()
            assertEquals("Provider browser upstream challenge", failure?.message)
        }
    }

    @Test
    fun missingSelectorHonorsOriginalDeadline() = runBlocking {
        withBrowser(
            "<html><body></body></html>",
            timeoutSeconds = 2,
        ) { browser, server ->
            val failure = withTimeout(5_000) {
                runCatching { browser.readText(server.url("/page").toString(), "#probe") }
                    .exceptionOrNull()
            }
            assertEquals("Provider browser operation timed out", failure?.message)
        }
    }

    @Test
    fun cancellationReleasesOperationForNextRead() = runBlocking {
        withBrowser("<html><body></body></html>") { browser, server ->
            server.enqueue(
                MockResponse(
                    headers = headersOf("Content-Type", "text/html; charset=utf-8"),
                    body = "<html><body><div id='probe'>next</div></body></html>",
                ),
            )
            val pending = async(Dispatchers.IO) {
                browser.readText(server.url("/slow").toString(), "#probe")
            }
            val firstRequest = withContext(Dispatchers.IO) { server.takeRequest(5, TimeUnit.SECONDS) }
            assertTrue(firstRequest != null)
            pending.cancelAndJoin()
            assertEquals("next", browser.readText(server.url("/next").toString(), "#probe"))
        }
    }

    @Test
    fun closeRejectsActiveAndQueuedReads() = runBlocking {
        withBrowser("<html><body></body></html>") { browser, server ->
            val first = async(Dispatchers.IO) {
                runCatching { browser.readText(server.url("/active").toString(), "#probe") }
            }
            val request = withContext(Dispatchers.IO) { server.takeRequest(5, TimeUnit.SECONDS) }
            assertTrue(request != null)
            val second = async(Dispatchers.IO) {
                runCatching { browser.readText(server.url("/queued").toString(), "#probe") }
            }
            browser.close()
            withTimeout(2_000) {
                assertTrue(first.await().isFailure)
                assertTrue(second.await().isFailure)
            }
        }
    }

    @Test
    fun invalidSelectorIsTerminal() = runBlocking {
        withBrowser("<html><body><div>ready</div></body></html>") { browser, server ->
            val failure = runCatching { browser.readText(server.url("/page").toString(), "[") }
                .exceptionOrNull()
            assertEquals("Provider browser selector is invalid", failure?.message)
        }
    }

    private suspend fun withBrowser(
        html: String,
        status: Int = 200,
        challenge: Boolean = false,
        timeoutSeconds: Long = 15L,
        maxTextChars: Int = 64 * 1024,
        block: suspend (AndroidProviderBrowserHostService, MockWebServer) -> Unit,
    ) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val server = MockWebServer()
        val response = MockResponse.Builder()
            .code(status)
            .addHeader("Content-Type", "text/html; charset=utf-8")
            .body(html)
        if (challenge) response.addHeader("cf-mitigated", "challenge")
        server.enqueue(response.build())
        server.start()
        val origin = server.url("/").let { it.scheme + "://" + it.host + ":" + it.port }
        val browser = AndroidProviderBrowserHostService(
            context = context,
            policy = ProviderNetworkPolicy(
                allowedOrigins = setOf(origin),
                allowLocalNetwork = true,
            ),
            providerProfileName = "tsuzuki-evolution-" + UUID.randomUUID(),
            timeoutSeconds = timeoutSeconds,
            maxTextChars = maxTextChars,
        )
        try {
            withContext(Dispatchers.IO) { block(browser, server) }
        } finally {
            browser.close()
            server.close()
        }
    }
}
