package eu.kanade.tachiyomi.provider.runtime

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.webkit.WebViewFeature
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
import org.junit.Assume.assumeTrue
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
    fun sameOriginHistoryNavigationDoesNotStrandDelayedSelector() = runBlocking {
        withBrowser(
            """
            <html><body><script>
              setTimeout(() => {
                history.pushState({}, '', '/virtual-route');
                const node = document.createElement('div');
                node.id = 'probe';
                node.textContent = 'spa-ready';
                document.body.appendChild(node);
              }, 600);
            </script></body></html>
            """.trimIndent(),
        ) { browser, server ->
            assertEquals("spa-ready", browser.readText(server.url("/page").toString(), "#probe"))
        }
    }

    @Test
    fun nonChallengeHttpErrorsNeverReturnTheirErrorDocument() = runBlocking {
        for (status in listOf(400, 403, 429, 503)) {
            withBrowser(
                "<html><body><div id='probe'>upstream error body</div></body></html>",
                status = status,
            ) { browser, server ->
                val failure = runCatching {
                    browser.readText(server.url("/rejected").toString(), "#probe")
                }.exceptionOrNull()
                assertEquals("Provider browser HTTP response rejected", failure?.message)
                assertEquals(status, providerBrowserHttpStatus(requireNotNull(failure)))
            }
        }
    }

    @Test
    fun crossOriginSubresourceIsBlockedBeforeItReachesTheSecondServer() = runBlocking {
        val server = MockWebServer()
        val blockedServer = MockWebServer()
        server.start()
        blockedServer.start()
        blockedServer.enqueue(MockResponse.Builder().body("not an image").build())
        val blockedUrl = blockedServer.url("/pixel").toString()
        server.enqueue(
            MockResponse.Builder()
                .addHeader("Content-Type", "text/html; charset=utf-8")
                .body(
                    """
                    <html><body>
                      <img src="$blockedUrl" onerror="
                        const node = document.createElement('div');
                        node.id = 'probe';
                        node.textContent = 'blocked';
                        document.body.appendChild(node);
                      ">
                    </body></html>
                    """.trimIndent(),
                )
                .build(),
        )
        val origin = server.url("/").let { it.scheme + "://" + it.host + ":" + it.port }
        val browser = AndroidProviderBrowserHostService(
            context = InstrumentationRegistry.getInstrumentation().targetContext,
            policy = ProviderNetworkPolicy(allowedOrigins = setOf(origin), allowLocalNetwork = true),
            providerProfileName = "tsuzuki-evolution-" + UUID.randomUUID(),
        )
        try {
            assertEquals("blocked", browser.readText(server.url("/page").toString(), "#probe"))
            assertEquals(0, blockedServer.requestCount)
        } finally {
            browser.close()
            server.close()
            blockedServer.close()
        }
    }


    @Test
    fun serviceWorkerRequestsUseTheSameProfileOriginPolicy() = runBlocking {
        assumeTrue(WebViewFeature.isFeatureSupported(WebViewFeature.SERVICE_WORKER_SHOULD_INTERCEPT_REQUEST))
        val server = MockWebServer()
        val blockedServer = MockWebServer()
        server.start()
        blockedServer.start()
        val blockedUrl = blockedServer.url("/worker-fetch").toString()
        server.enqueue(
            MockResponse.Builder()
                .addHeader("Content-Type", "text/html; charset=utf-8")
                .body(
                    """
                    <html><body><script>
                      (async () => {
                        try {
                          await navigator.serviceWorker.register('/sw.js');
                          await navigator.serviceWorker.ready;
                          if (!navigator.serviceWorker.controller) {
                            await new Promise(resolve => navigator.serviceWorker.addEventListener(
                              'controllerchange', resolve, { once: true }
                            ));
                          }
                          const response = await fetch('/probe');
                          const node = document.createElement('div');
                          node.id = 'probe';
                          node.textContent = await response.text();
                          document.body.appendChild(node);
                        } catch (_) {
                          const node = document.createElement('div');
                          node.id = 'probe';
                          node.textContent = 'registration-failed';
                          document.body.appendChild(node);
                        }
                      })();
                    </script></body></html>
                    """.trimIndent(),
                )
                .build(),
        )
        server.enqueue(
            MockResponse.Builder()
                .addHeader("Content-Type", "application/javascript")
                .body(
                    """
                    self.addEventListener('install', event => event.waitUntil(self.skipWaiting()));
                    self.addEventListener('activate', event => event.waitUntil(self.clients.claim()));
                    self.addEventListener('fetch', event => {
                      if (new URL(event.request.url).pathname !== '/probe') return;
                      event.respondWith((async () => {
                        const sameOrigin = await fetch('/same-origin');
                        let crossOriginBlocked = false;
                        try {
                          const response = await fetch('$blockedUrl');
                          crossOriginBlocked = response.status === 403;
                        } catch (_) {
                          crossOriginBlocked = true;
                        }
                        return new Response(sameOrigin.ok && crossOriginBlocked ? 'blocked' : 'leaked');
                      })());
                    });
                    """.trimIndent(),
                )
                .build(),
        )
        server.enqueue(MockResponse.Builder().body("same-origin-ok").build())
        blockedServer.enqueue(MockResponse.Builder().body("must not reach network").build())
        val origin = server.url("/").let { it.scheme + "://" + it.host + ":" + it.port }
        val browser = AndroidProviderBrowserHostService(
            context = InstrumentationRegistry.getInstrumentation().targetContext,
            policy = ProviderNetworkPolicy(allowedOrigins = setOf(origin), allowLocalNetwork = true),
            providerProfileName = "tsuzuki-service-worker-" + UUID.randomUUID(),
        )
        try {
            assertEquals("blocked", browser.readText(server.url("/page").toString(), "#probe"))
            assertEquals(0, blockedServer.requestCount)
        } finally {
            browser.close()
            server.close()
            blockedServer.close()
        }
    }

    @Test
    fun crossOriginMainFrameRedirectIsRejectedBeforeFollowingIt() = runBlocking {
        val server = MockWebServer()
        val deniedServer = MockWebServer()
        server.start()
        deniedServer.start()
        server.enqueue(
            MockResponse.Builder()
                .code(302)
                .addHeader("Location", deniedServer.url("/redirect-target").toString())
                .build(),
        )
        deniedServer.enqueue(
            MockResponse.Builder()
                .body("<html><body><div id='probe'>must not load</div></body></html>")
                .build(),
        )
        val origin = server.url("/").let { it.scheme + "://" + it.host + ":" + it.port }
        val browser = AndroidProviderBrowserHostService(
            context = InstrumentationRegistry.getInstrumentation().targetContext,
            policy = ProviderNetworkPolicy(allowedOrigins = setOf(origin), allowLocalNetwork = true),
            providerProfileName = "tsuzuki-evolution-" + UUID.randomUUID(),
        )
        try {
            val failure = runCatching {
                browser.readText(server.url("/redirect").toString(), "#probe")
            }.exceptionOrNull()
            assertTrue(failure is tachiyomi.core.provider.runtime.ProviderNetworkPolicyException)
            assertEquals(0, deniedServer.requestCount)
        } finally {
            browser.close()
            server.close()
            deniedServer.close()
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
