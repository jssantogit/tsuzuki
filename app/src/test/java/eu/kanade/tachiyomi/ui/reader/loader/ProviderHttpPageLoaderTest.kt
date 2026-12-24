package eu.kanade.tachiyomi.ui.reader.loader

import eu.kanade.tachiyomi.source.model.Page
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttributeValue
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticEventName
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticOutcome
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticEvent
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticRecorder
import tachiyomi.domain.tsuzuki.reader.model.PreparedHttpPage
import java.io.IOException
import java.nio.file.Path
import java.util.Base64
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

class ProviderHttpPageLoaderTest {

    // Actual 1×1 PNG, rather than text pretending to be a page image.
    private val pageImage: ByteArray = Base64.getDecoder().decode(
        "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGP4//8/AAX+Av4N70a4AAAAAElFTkSuQmCC",
    )

    private fun imageBody(): Buffer = Buffer().write(pageImage)

    @TempDir
    lateinit var tempDir: Path

    @Test
    fun `image transfer logs include terminal HTTP status without request secrets`() = runTest {
        val server = MockWebServer()
        server.start()
        server.enqueue(MockResponse.Builder().code(403).build())
        server.enqueue(MockResponse.Builder().body(imageBody()).build())
        val events = mutableListOf<StructuredDiagnosticEvent>()
        val recorder = object : StructuredDiagnosticRecorder {
            override val sessionId = "00000000-0000-0000-0000-000000000001"
            override val detailedCaptureActive = true
            override fun canonicalTitleReference(canonicalTitleId: String): String? = null
            override fun mihonMangaReference(mihonMangaId: Long): String? = null
            override fun record(event: StructuredDiagnosticEvent) {
                events += event
            }
        }
        val loader = ProviderHttpPageLoader(
            requests = listOf(
                PreparedHttpPage(
                    url = server.url("/page?token=secret").toString(),
                    allowedOrigins = setOf(server.origin()),
                    allowLocalNetwork = true,
                ),
            ),
            cacheRoot = tempDir.toFile(),
            diagnostics = recorder,
        )
        try {
            val page = loader.getPages().single()
            loader.loadPage(page)
            val transfers = events.filter { it.name == DiagnosticEventName.READER_PAGE_LOAD }
            transfers.map { it.outcome } shouldBe listOf(DiagnosticOutcome.STARTED, DiagnosticOutcome.FAILED)
            transfers.first().operationId shouldBe transfers.last().operationId
            transfers.last().attributes["http_status"] shouldBe DiagnosticAttributeValue.Number(403L)
            transfers.last().attributes["page_index"] shouldBe DiagnosticAttributeValue.Number(0L)
            events.toString().contains("secret") shouldBe false
            (page.status as Page.State.Error).error.terminalProviderAccessStatus() shouldBe 403

            // Viewer rebinds and duplicate loads must not create another GET
            // for the same denied page. No success or new failure is invented.
            page.status = Page.State.Queue
            loader.loadPage(page)
            (page.status as Page.State.Error).error.terminalProviderAccessStatus() shouldBe 403
            val retained = events.filter { it.name == DiagnosticEventName.READER_PAGE_LOAD }
            retained.map { it.outcome } shouldBe
                listOf(DiagnosticOutcome.STARTED, DiagnosticOutcome.FAILED, DiagnosticOutcome.SKIPPED)
            retained.last().attributes["http_status"] shouldBe DiagnosticAttributeValue.Number(403L)
            events.toString().contains("secret") shouldBe false
            server.requestCount shouldBe 1
            tempDir.toFile().walkTopDown().none { it.isFile } shouldBe true
        } finally {
            loader.recycle()
            server.close()
        }
    }

    @Test
    fun `loads validated Provider page with declared headers and no redirects`() = runTest {
        val server = MockWebServer()
        server.start()
        server.enqueue(
            MockResponse.Builder()
                .body(imageBody())
                .build(),
        )
        val request = PreparedHttpPage(
            url = server.url("/001.jpg").toString(),
            headers = mapOf(
                "Referer" to "https://reader.example/",
                "Origin" to "https://reader.example",
                "User-Agent" to "Tsuzuki-Test",
            ),
            allowedOrigins = setOf(server.origin()),
            allowLocalNetwork = true,
        )
        val loader = ProviderHttpPageLoader(
            requests = listOf(request),
            cacheRoot = tempDir.toFile(),
            client = OkHttpClient.Builder()
                .followRedirects(false)
                .followSslRedirects(false)
                .build(),
        )

        try {
            val page = loader.getPages().single()
            loader.loadPage(page)

            page.status shouldBe Page.State.Ready
            page.stream!!.invoke().use { input ->
                input.readBytes().contentEquals(pageImage) shouldBe true
            }
            val headers = server.takeRequest().headers
            headers["Referer"] shouldBe "https://reader.example/"
            headers["Origin"] shouldBe "https://reader.example"
            headers["User-Agent"] shouldBe "Tsuzuki-Test"
            headers["Cookie"] shouldBe null
        } finally {
            loader.recycle()
            server.close()
        }
    }

    @Test
    fun `reader cancellation remains cancellation instead of becoming page failure`() = runTest {
        val server = MockWebServer()
        server.start()
        server.enqueue(
            MockResponse.Builder()
                .body(imageBody())
                .build(),
        )
        val requestStarted = CountDownLatch(1)
        val releaseRequest = CountDownLatch(1)
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                requestStarted.countDown()
                check(releaseRequest.await(5, TimeUnit.SECONDS)) {
                    "Timed out waiting to release Provider page request"
                }
                chain.proceed(chain.request())
            }
            .build()
        val loader = ProviderHttpPageLoader(
            requests = listOf(
                PreparedHttpPage(
                    url = server.url("/cancel.jpg").toString(),
                    allowedOrigins = setOf(server.origin()),
                    allowLocalNetwork = true,
                ),
            ),
            cacheRoot = tempDir.toFile(),
            client = client,
        )
        val failure = CompletableDeferred<Throwable>()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        try {
            val page = loader.getPages().single()
            val job = scope.launch {
                try {
                    loader.loadPage(page)
                } catch (error: Throwable) {
                    failure.complete(error)
                }
            }
            check(requestStarted.await(5, TimeUnit.SECONDS)) { "Provider page request did not start" }

            job.cancel(CancellationException("Reader moved away from page"))
            val error = failure.await()

            (error is CancellationException) shouldBe true
            (error is ProviderHttpPageException) shouldBe false
            (page.status is Page.State.Error) shouldBe false
        } finally {
            releaseRequest.countDown()
            scope.cancel()
            loader.recycle()
            server.close()
        }
    }

    @Test
    fun `canceled OkHttp callback from Reader recycle does not crash the page caller`() = runTest {
        val server = MockWebServer()
        server.start()
        server.enqueue(MockResponse.Builder().body(imageBody()).build())
        val requestStarted = CountDownLatch(1)
        val releaseRequest = CountDownLatch(1)
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                requestStarted.countDown()
                check(releaseRequest.await(5, TimeUnit.SECONDS)) {
                    "Timed out waiting to release Provider page request"
                }
                chain.proceed(chain.request())
            }
            .build()
        val loader = ProviderHttpPageLoader(
            requests = listOf(
                PreparedHttpPage(
                    url = server.url("/recycled.jpg").toString(),
                    allowedOrigins = setOf(server.origin()),
                    allowLocalNetwork = true,
                ),
            ),
            cacheRoot = tempDir.toFile(),
            client = client,
        )
        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val finished = CompletableDeferred<Throwable?>()

        try {
            val page = loader.getPages().single()
            val worker = ioScope.launch {
                finished.complete(runCatching { loader.loadPage(page) }.exceptionOrNull())
            }
            check(requestStarted.await(5, TimeUnit.SECONDS)) { "Provider page request did not start" }

            loader.recycle()
            releaseRequest.countDown()
            val failure = finished.await()

            (failure == null || failure is CancellationException) shouldBe true
            (page.status is Page.State.Error) shouldBe false
            worker.join()
        } finally {
            releaseRequest.countDown()
            ioScope.cancel()
            loader.recycle()
            server.close()
        }
    }

    @Test
    fun `a denied page never poisons siblings or a newly opened chapter`() = runTest {
        val server = MockWebServer()
        server.start()
        server.enqueue(MockResponse.Builder().code(401).build())
        repeat(2) { server.enqueue(MockResponse.Builder().body(imageBody()).build()) }
        val requests = listOf("/denied.jpg", "/sibling.jpg").map { path ->
            PreparedHttpPage(
                url = server.url(path).toString(),
                allowedOrigins = setOf(server.origin()),
                allowLocalNetwork = true,
            )
        }
        val loader = ProviderHttpPageLoader(requests, tempDir.toFile())
        val reopened = ProviderHttpPageLoader(requests, tempDir.toFile())
        try {
            val (denied, sibling) = loader.getPages()
            // Two simultaneous viewer requests share the terminal result as
            // well as the ordinary Ready file path.
            val first = async(Dispatchers.IO) { loader.loadPage(denied) }
            val second = async(Dispatchers.IO) { loader.loadPage(denied) }
            first.await()
            second.await()
            (denied.status as Page.State.Error).error.terminalProviderAccessStatus() shouldBe 401
            server.requestCount shouldBe 1
            loader.loadPage(sibling)
            sibling.status shouldBe Page.State.Ready
            server.requestCount shouldBe 2

            // A new loader is a new explicitly opened chapter/manifest; do
            // not persist the old refusal globally or treat it as a Ready page.
            val freshPage = reopened.getPages().first()
            reopened.loadPage(freshPage)
            freshPage.status shouldBe Page.State.Ready
            server.requestCount shouldBe 3
        } finally {
            loader.recycle()
            reopened.recycle()
            server.close()
        }
    }

    @Test
    fun `ordinary status remains retryable and never uses terminal denial presentation`() = runTest {
        val server = MockWebServer()
        server.start()
        server.enqueue(MockResponse.Builder().code(429).build())
        server.enqueue(MockResponse.Builder().body(imageBody()).build())
        val loader = ProviderHttpPageLoader(
            requests = listOf(
                PreparedHttpPage(
                    url = server.url("/retry.jpg").toString(),
                    allowedOrigins = setOf(server.origin()),
                    allowLocalNetwork = true,
                ),
            ),
            cacheRoot = tempDir.toFile(),
        )
        try {
            val page = loader.getPages().single()
            loader.loadPage(page)
            (page.status as Page.State.Error).error.terminalProviderAccessStatus() shouldBe null
            loader.loadPage(page)
            page.status shouldBe Page.State.Ready
            server.requestCount shouldBe 2
        } finally {
            loader.recycle()
            server.close()
        }
    }

    @Test
    fun `ordinary OkHttp IO failures update status without escaping the Reader caller`() = runTest {
        val server = MockWebServer()
        server.start()
        server.enqueue(MockResponse.Builder().body(imageBody()).build())
        val attempts = AtomicInteger()
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                if (attempts.getAndIncrement() == 0) throw IOException("Canceled")
                chain.proceed(chain.request())
            }
            .build()
        val loader = ProviderHttpPageLoader(
            requests = listOf(
                PreparedHttpPage(
                    url = server.url("/fail-once.jpg").toString(),
                    allowedOrigins = setOf(server.origin()),
                    allowLocalNetwork = true,
                ),
            ),
            cacheRoot = tempDir.toFile(),
            client = client,
        )

        try {
            val page = loader.getPages().single()
            // loadPage is launched from the Reader viewer. Ordinary failures
            // must change Page.State, never escape an unhandled coroutine.
            loader.loadPage(page)
            (page.status is Page.State.Error) shouldBe true

            page.status = Page.State.Queue
            loader.loadPage(page)
            page.status shouldBe Page.State.Ready
            page.stream!!.invoke().use { it.readBytes().contentEquals(pageImage) shouldBe true }
            server.requestCount shouldBe 1
        } finally {
            loader.recycle()
            server.close()
        }
    }

    @Test
    fun `redirect response fails closed instead of escaping validated URL`() = runTest {
        val server = MockWebServer()
        server.start()
        server.enqueue(
            MockResponse.Builder()
                .code(302)
                .addHeader("Location", "https://evil.example/page.jpg")
                .build(),
        )
        val loader = ProviderHttpPageLoader(
            requests = listOf(
                PreparedHttpPage(
                    url = server.url("/redirect").toString(),
                    allowedOrigins = setOf(server.origin()),
                    allowLocalNetwork = true,
                ),
            ),
            cacheRoot = tempDir.toFile(),
            client = OkHttpClient.Builder()
                .followRedirects(false)
                .followSslRedirects(false)
                .build(),
        )

        try {
            val page = loader.getPages().single()
            loader.loadPage(page)
            (page.status is Page.State.Error) shouldBe true
            server.requestCount shouldBe 1
        } finally {
            loader.recycle()
            server.close()
        }
    }

    @Test
    fun `private-network address is rejected at Reader fetch time when local access is not allowed`() = runTest {
        val server = MockWebServer()
        server.start()
        val loader = ProviderHttpPageLoader(
            requests = listOf(
                PreparedHttpPage(
                    url = server.url("/private.jpg").toString(),
                    allowedOrigins = setOf(server.origin()),
                    allowLocalNetwork = false,
                ),
            ),
            cacheRoot = tempDir.toFile(),
        )

        try {
            val page = loader.getPages().single()
            loader.loadPage(page)
            server.requestCount shouldBe 0
        } finally {
            loader.recycle()
            server.close()
        }
    }

    @Test
    fun `oversized Provider page is rejected and temporary bytes are removed`() = runTest {
        val server = MockWebServer()
        server.start()
        server.enqueue(
            MockResponse.Builder()
                .body("12345")
                .build(),
        )
        val loader = ProviderHttpPageLoader(
            requests = listOf(
                PreparedHttpPage(
                    url = server.url("/large").toString(),
                    allowedOrigins = setOf(server.origin()),
                    allowLocalNetwork = true,
                ),
            ),
            cacheRoot = tempDir.toFile(),
            maxImageBytes = 4,
        )

        try {
            val page = loader.getPages().single()
            loader.loadPage(page)
            tempDir.toFile().walkTopDown()
                .filter { it.isFile }
                .toList()
                .isEmpty() shouldBe true
        } finally {
            loader.recycle()
            server.close()
        }
    }

    @Test
    fun `empty response is not reported as a ready page`() = runTest {
        val server = MockWebServer()
        server.start()
        server.enqueue(MockResponse.Builder().body("").build())
        val loader = ProviderHttpPageLoader(
            requests = listOf(
                PreparedHttpPage(
                    url = server.url("/empty.jpg").toString(),
                    allowedOrigins = setOf(server.origin()),
                    allowLocalNetwork = true,
                ),
            ),
            cacheRoot = tempDir.toFile(),
        )
        try {
            val page = loader.getPages().single()
            loader.loadPage(page)
            (page.status is Page.State.Error) shouldBe true
            tempDir.toFile().walkTopDown().none { it.isFile } shouldBe true
        } finally {
            loader.recycle()
            server.close()
        }
    }

    @Test
    fun `successful HTML and JSON responses never become ready pages`() = runTest {
        val server = MockWebServer()
        server.start()
        server.enqueue(
            MockResponse.Builder()
                .addHeader("Content-Type", "text/html; charset=utf-8")
                .body("<html>not a page</html>")
                .build(),
        )
        server.enqueue(
            MockResponse.Builder()
                .addHeader("Content-Type", "image/jpeg")
                .body("""{"error":"not a page"}""")
                .build(),
        )
        val loader = ProviderHttpPageLoader(
            requests = listOf(
                PreparedHttpPage(
                    url = server.url("/first.jpg").toString(),
                    allowedOrigins = setOf(server.origin()),
                    allowLocalNetwork = true,
                ),
                PreparedHttpPage(
                    url = server.url("/second.jpg").toString(),
                    allowedOrigins = setOf(server.origin()),
                    allowLocalNetwork = true,
                ),
            ),
            cacheRoot = tempDir.toFile(),
        )
        try {
            for (page in loader.getPages()) {
                loader.loadPage(page)
                (page.status is Page.State.Error) shouldBe true
            }
            tempDir.toFile().walkTopDown().none { it.isFile } shouldBe true
            server.requestCount shouldBe 2
        } finally {
            loader.recycle()
            server.close()
        }
    }

    @Test
    fun `image response guard preserves ordinary binary formats`() {
        isProviderReaderNonImageResponse(
            "application/octet-stream",
            byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0xe0.toByte()),
        ) shouldBe false
        isProviderReaderNonImageResponse(
            "image/png",
            byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47),
        ) shouldBe false
        isProviderReaderNonImageResponse(
            "application/problem+json",
            byteArrayOf(),
        ) shouldBe true
        isProviderReaderNonImageResponse(
            null,
            "  <!DOCTYPE HTML>".encodeToByteArray(),
        ) shouldBe true
    }

    @Test
    fun `unknown or truncated image header never reaches ready state`() = runTest {
        val server = MockWebServer()
        server.start()
        server.enqueue(MockResponse.Builder().addHeader("Content-Type", "image/png").body("not an image").build())
        server.enqueue(MockResponse.Builder().body(Buffer().write(pageImage.copyOf(12))).build())
        val loader = ProviderHttpPageLoader(
            requests = (1..2).map { index ->
                PreparedHttpPage(
                    url = server.url("/page-$index.png").toString(),
                    allowedOrigins = setOf(server.origin()),
                    allowLocalNetwork = true,
                )
            },
            cacheRoot = tempDir.toFile(),
        )
        try {
            for (page in loader.getPages()) {
                loader.loadPage(page)
                (page.status is Page.State.Error) shouldBe true
            }
            tempDir.toFile().walkTopDown().none { it.isFile } shouldBe true
        } finally {
            loader.recycle()
            server.close()
        }
    }

    @Test
    fun `concurrent requests for one page share the completed file`() = runTest {
        val server = MockWebServer()
        server.start()
        server.enqueue(MockResponse.Builder().body(imageBody()).build())
        server.enqueue(MockResponse.Builder().body(imageBody()).build())
        val loader = ProviderHttpPageLoader(
            requests = listOf(
                PreparedHttpPage(
                    url = server.url("/same-page.jpg").toString(),
                    allowedOrigins = setOf(server.origin()),
                    allowLocalNetwork = true,
                ),
            ),
            cacheRoot = tempDir.toFile(),
        )
        try {
            val page = loader.getPages().single()
            val first = async(Dispatchers.IO) { loader.loadPage(page) }
            val second = async(Dispatchers.IO) { loader.loadPage(page) }
            first.await()
            second.await()
            server.requestCount shouldBe 1
            page.status shouldBe Page.State.Ready
            page.stream!!.invoke().use { it.readBytes().contentEquals(pageImage) shouldBe true }
        } finally {
            loader.recycle()
            server.close()
        }
    }

    @Test
    fun `cancelled earlier attempt cannot delete a successful retry file`() = runTest {
        val server = MockWebServer()
        server.start()
        server.enqueue(MockResponse.Builder().body(imageBody()).build())
        val firstEntered = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val attempts = AtomicInteger()
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                if (attempts.getAndIncrement() == 0) {
                    firstEntered.countDown()
                    check(releaseFirst.await(5, TimeUnit.SECONDS))
                    throw IOException("Cancelled first attempt")
                }
                chain.proceed(chain.request())
            }
            .build()
        val loader = ProviderHttpPageLoader(
            requests = listOf(
                PreparedHttpPage(
                    url = server.url("/retry.jpg").toString(),
                    allowedOrigins = setOf(server.origin()),
                    allowLocalNetwork = true,
                ),
            ),
            cacheRoot = tempDir.toFile(),
            client = client,
        )
        try {
            val page = loader.getPages().single()
            val first = launch(Dispatchers.IO) { loader.loadPage(page) }
            check(firstEntered.await(5, TimeUnit.SECONDS))
            first.cancelAndJoin()
            withContext(Dispatchers.IO) { loader.loadPage(page) }
            page.status shouldBe Page.State.Ready
            releaseFirst.countDown()
            withContext(Dispatchers.IO) {
                withTimeout(5_000) {
                    while (client.dispatcher.runningCallsCount() != 0) delay(10)
                }
            }
            page.stream!!.invoke().use { it.readBytes().contentEquals(pageImage) shouldBe true }
            tempDir.toFile().walkTopDown().filter { it.isFile }.map { it.name }.toList() shouldBe listOf("page-0.bin")
        } finally {
            releaseFirst.countDown()
            loader.recycle()
            server.close()
        }
    }

    private fun MockWebServer.origin(): String =
        url("/").let { "${it.scheme}://${it.host}:${it.port}" }

    @Test
    fun `refreshes a rejected Kagane page token once and retries the same page`() = runTest {
        val server = MockWebServer()
        server.start()
        server.enqueue(
            MockResponse.Builder()
                .code(403)
                .addHeader("Content-Type", "application/json")
                .build(),
        )
        server.enqueue(MockResponse.Builder().body(imageBody()).build())
        val refreshCalls = AtomicInteger()
        val initial = PreparedHttpPage(
            url = server.url("/page?token=expired").toString(),
            allowedOrigins = setOf(server.origin()),
            allowLocalNetwork = true,
        )
        val renewed = initial.copy(url = server.url("/page?token=renewed").toString())
        val loader = ProviderHttpPageLoader(
            requests = listOf(initial),
            cacheRoot = tempDir.toFile(),
            refreshPages = {
                refreshCalls.incrementAndGet()
                listOf(renewed)
            },
            refreshOnAuthorizationFailure = true,
        )
        try {
            val page = loader.getPages().single()
            loader.loadPage(page)
            page.status shouldBe Page.State.Ready
            refreshCalls.get() shouldBe 1
            server.takeRequest().target shouldBe "/page?token=expired"
            server.takeRequest().target shouldBe "/page?token=renewed"
            page.stream!!.invoke().use { it.readBytes().contentEquals(pageImage) } shouldBe true
        } finally {
            loader.recycle()
            server.close()
        }
    }

    @Test
    fun `does not refresh Kagane token after an HTML network block`() = runTest {
        val server = MockWebServer()
        server.start()
        server.enqueue(
            MockResponse.Builder()
                .code(403)
                .addHeader("Content-Type", "text/html; charset=utf-8")
                .body("blocked")
                .build(),
        )
        val refreshCalls = AtomicInteger()
        val initial = PreparedHttpPage(
            url = server.url("/page?token=expired").toString(),
            allowedOrigins = setOf(server.origin()),
            allowLocalNetwork = true,
        )
        val loader = ProviderHttpPageLoader(
            requests = listOf(initial),
            cacheRoot = tempDir.toFile(),
            refreshPages = {
                refreshCalls.incrementAndGet()
                listOf(initial.copy(url = server.url("/page?token=renewed").toString()))
            },
            refreshOnAuthorizationFailure = true,
        )
        try {
            val page = loader.getPages().single()
            loader.loadPage(page)
            (page.status is Page.State.Error) shouldBe true
            refreshCalls.get() shouldBe 0
            server.takeRequest().target shouldBe "/page?token=expired"
        } finally {
            loader.recycle()
            server.close()
        }
    }

    @Test
    fun `does not loop when Kagane rejects the refreshed page token`() = runTest {
        val server = MockWebServer()
        server.start()
        repeat(2) {
            server.enqueue(
                MockResponse.Builder()
                    .code(403)
                    .addHeader("Content-Type", "application/json")
                    .build(),
            )
        }
        val refreshCalls = AtomicInteger()
        val initial = PreparedHttpPage(
            url = server.url("/page?token=expired").toString(),
            allowedOrigins = setOf(server.origin()),
            allowLocalNetwork = true,
        )
        val loader = ProviderHttpPageLoader(
            requests = listOf(initial),
            cacheRoot = tempDir.toFile(),
            refreshPages = {
                refreshCalls.incrementAndGet()
                listOf(initial.copy(url = server.url("/page?token=renewed").toString()))
            },
            refreshOnAuthorizationFailure = true,
        )
        try {
            val page = loader.getPages().single()
            loader.loadPage(page)
            (page.status is Page.State.Error) shouldBe true
            refreshCalls.get() shouldBe 1
            server.takeRequest().target shouldBe "/page?token=expired"
            server.takeRequest().target shouldBe "/page?token=renewed"
            (page.status as Page.State.Error).error.terminalProviderAccessStatus() shouldBe 403
            loader.loadPage(page)
            (page.status as Page.State.Error).error.terminalProviderAccessStatus() shouldBe 403
            refreshCalls.get() shouldBe 1
            server.requestCount shouldBe 2
        } finally {
            loader.recycle()
            server.close()
        }
    }

    @Test
    fun `same rejected renewal preserves the first HTTP denial and suppresses a replay`() = runTest {
        val server = MockWebServer()
        server.start()
        server.enqueue(MockResponse.Builder().code(403).addHeader("Content-Type", "application/json").build())
        server.enqueue(MockResponse.Builder().body(imageBody()).build())
        val refreshCalls = AtomicInteger()
        val initial = PreparedHttpPage(
            url = server.url("/page.jpg").toString(),
            allowedOrigins = setOf(server.origin()),
            allowLocalNetwork = true,
        )
        val loader = ProviderHttpPageLoader(
            requests = listOf(initial),
            cacheRoot = tempDir.toFile(),
            refreshPages = {
                refreshCalls.incrementAndGet()
                listOf(initial)
            },
            refreshOnAuthorizationFailure = true,
        )
        try {
            val page = loader.getPages().single()
            loader.loadPage(page)
            (page.status as Page.State.Error).error.terminalProviderAccessStatus() shouldBe 403
            loader.loadPage(page)
            (page.status as Page.State.Error).error.terminalProviderAccessStatus() shouldBe 403
            server.requestCount shouldBe 1
            refreshCalls.get() shouldBe 1
        } finally {
            loader.recycle()
            server.close()
        }
    }

    @Test
    fun `supported sibling renewal admits a different request without replaying a denied one`() = runTest {
        val server = MockWebServer()
        server.start()
        repeat(3) {
            server.enqueue(MockResponse.Builder().code(403).addHeader("Content-Type", "application/json").build())
        }
        repeat(2) { server.enqueue(MockResponse.Builder().body(imageBody()).build()) }
        fun request(path: String) = PreparedHttpPage(
            url = server.url(path).toString(),
            allowedOrigins = setOf(server.origin()),
            allowLocalNetwork = true,
        )
        val initial = listOf(request("/first-a"), request("/second-a"))
        val renewed = listOf(request("/first-b"), initial[1])
        val secondRenewal = listOf(request("/first-c"), request("/second-b"))
        val refreshCalls = AtomicInteger()
        val loader = ProviderHttpPageLoader(
            requests = initial,
            cacheRoot = tempDir.toFile(),
            refreshPages = { if (refreshCalls.incrementAndGet() == 1) renewed else secondRenewal },
            refreshOnAuthorizationFailure = true,
        )
        try {
            val (first, second) = loader.getPages()
            loader.loadPage(first)
            (first.status as Page.State.Error).error.terminalProviderAccessStatus() shouldBe 403
            loader.loadPage(first)
            server.requestCount shouldBe 2
            loader.loadPage(second)
            second.status shouldBe Page.State.Ready
            loader.loadPage(first)
            first.status shouldBe Page.State.Ready
            server.requestCount shouldBe 5
            refreshCalls.get() shouldBe 2
            (1..5).map { server.takeRequest().target } shouldBe
                listOf("/first-a", "/first-b", "/second-a", "/second-b", "/first-c")
        } finally {
            loader.recycle()
            server.close()
        }
    }

    @Test
    fun `does not refresh OniSaga access refusal as a Kagane page token`() = runTest {
        val server = MockWebServer()
        server.start()
        server.enqueue(
            MockResponse.Builder()
                .code(403)
                .addHeader("Content-Type", "application/json")
                .build(),
        )
        val refreshCalls = AtomicInteger()
        val initial = PreparedHttpPage(
            url = server.url("/page?e=9999999999").toString(),
            allowedOrigins = setOf(server.origin()),
            allowLocalNetwork = true,
        )
        val loader = ProviderHttpPageLoader(
            requests = listOf(initial),
            cacheRoot = tempDir.toFile(),
            refreshPages = {
                refreshCalls.incrementAndGet()
                listOf(initial.copy(url = server.url("/page?e=9999999999&refresh=1").toString()))
            },
        )
        try {
            val page = loader.getPages().single()
            loader.loadPage(page)
            (page.status is Page.State.Error) shouldBe true
            refreshCalls.get() shouldBe 0
            server.takeRequest().target shouldBe "/page?e=9999999999"
        } finally {
            loader.recycle()
            server.close()
        }
    }
}
