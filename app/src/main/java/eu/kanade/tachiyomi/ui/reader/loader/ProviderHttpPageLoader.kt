package eu.kanade.tachiyomi.ui.reader.loader

import android.content.Context
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.CanonicalReaderTargetPlan
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.viewer.ReaderPagePresentationTrace
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import tachiyomi.core.provider.runtime.ProviderNetworkPolicy
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttribute
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttributeValue
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticEventName
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticOutcome
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticProviderHttpFailure
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticReaderPresentationPhase
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSeverity
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticStage
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSubsystem
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticTrace
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticWorkflow
import tachiyomi.domain.tsuzuki.diagnostics.NoOpStructuredDiagnosticRecorder
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticRecorder
import tachiyomi.domain.tsuzuki.reader.model.PreparedHttpPage
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

// The OniSaga manifest exposes an expiry timestamp in seconds, in the e query field.
internal fun isProviderPageUrlExpiring(url: String, nowSeconds: Long): Boolean {
    val query = runCatching { java.net.URI(url).rawQuery }.getOrNull() ?: return false
    val expiry = query.split('&').singleOrNull { it.startsWith("e=") }
        ?.removePrefix("e=")?.toLongOrNull() ?: return false
    return expiry <= nowSeconds + 60
}

// A successful HTTP status does not prove the body is a page image. Reject
// explicit API/error documents without changing handling of binary CDN types.
internal fun isProviderReaderNonImageResponse(contentType: String?, prefix: ByteArray): Boolean {
    val mime = contentType.orEmpty().substringBefore(';').trim().lowercase()
    if (mime == "text/html" || mime == "application/xhtml+xml" ||
        mime == "application/json" || mime.endsWith("+json")
    ) {
        return true
    }
    val text = prefix.decodeToString().trimStart('\uFEFF', ' ', '\t', '\r', '\n').lowercase()
    return text.startsWith("<!doctype html") ||
        text.startsWith("<html") ||
        text.startsWith("<head") ||
        text.startsWith("<body") ||
        text.startsWith("{") ||
        text.startsWith("[")
}

internal class ProviderHttpPageException(
    message: String,
    cause: Throwable? = null,
    val httpStatus: Int? = null,
    val diagnosticFailure: DiagnosticProviderHttpFailure? = null,
    val responseContentType: String? = null,
    val terminalAccessDenied: Boolean = false,
) : IOException(message, cause)

// Both Reader holders use the same closed presentation rule. Ordinary
// transport/decode errors still expose the existing retry action.
internal fun Throwable?.terminalProviderAccessStatus(): Int? =
    (this as? ProviderHttpPageException)?.takeIf { it.terminalAccessDenied }?.httpStatus

internal class ProviderHttpPageLoader(
    private val requests: List<PreparedHttpPage>,
    cacheRoot: File,
    client: OkHttpClient = OkHttpClient(),
    private val maxImageBytes: Long = DEFAULT_MAX_IMAGE_BYTES,
    private val diagnostics: StructuredDiagnosticRecorder = NoOpStructuredDiagnosticRecorder,
    private val canonicalTitleId: String? = null,
    private val canonicalChapterId: String? = null,
    private val refreshPages: (suspend () -> List<PreparedHttpPage>)? = null,
    private val refreshOnAuthorizationFailure: Boolean = false,
) : PageLoader() {

    private val client = client.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeCalls = ConcurrentHashMap.newKeySet<Call>()
    private val lifecycleLock = Any()
    private val diagnosticTrace by lazy {
        runCatching {
            DiagnosticTrace.start(
                recorder = diagnostics,
                workflow = DiagnosticWorkflow.READER_OPEN,
                canonicalTitleId = canonicalTitleId,
                subsystem = DiagnosticSubsystem.READER,
            )
        }.getOrNull()
    }
    private val directory = File(
        cacheRoot,
        "provider-reader-${UUID.randomUUID()}",
    ).apply {
        check(mkdirs() || isDirectory) { "Unable to create Provider Reader cache directory" }
    }
    private val pages = requests.mapIndexed { index, request ->
        ReaderPage(
            index = index,
            url = request.url,
            imageUrl = request.url,
        )
    }

    init {
        require(requests.isNotEmpty()) { "Provider Reader requires at least one page" }
        require(maxImageBytes > 0L) { "Provider Reader image limit must be positive" }
        require(!refreshOnAuthorizationFailure || refreshPages != null) {
            "Provider Reader authorization refresh requires a bound page refresh callback"
        }
    }

    override var isLocal: Boolean = false

    override suspend fun getPages(): List<ReaderPage> = pages

    // Refresh callbacks are bound to the selected source: OniSaga renews
    // expiring signed URLs; Kagane may renew a rejected page token exactly once.
    private val pageLocks = ConcurrentHashMap<Int, Mutex>()
    private val manifestMutex = Mutex()
    private var currentRequests = requests

    /**
     * A denial applies only to the exact page request in this loader's chapter
     * manifest, never to a different page or a future Reader session.
     */
    private data class TerminalPageDenial(
        val request: PreparedHttpPage,
        val error: ProviderHttpPageException,
    )

    private val terminalDenials = ConcurrentHashMap<Int, TerminalPageDenial>()

    private suspend fun retainedAccessDenial(index: Int): ProviderHttpPageException? = manifestMutex.withLock {
        val denied = terminalDenials[index] ?: return@withLock null
        // A source with an existing, legitimate renewal contract may publish a
        // different request through another page. That generation can load.
        denied.error.takeIf { currentRequests.getOrNull(index) == denied.request }
    }

    private class RetainedPageAccessDenial(val error: ProviderHttpPageException) : IOException()

    private fun checkRetainedRequest(index: Int, request: PreparedHttpPage) {
        val denied = terminalDenials[index] ?: return
        if (denied.request == request) throw RetainedPageAccessDenial(denied.error)
    }

    private fun terminalizeAccessDenial(
        index: Int,
        request: PreparedHttpPage,
        error: ProviderHttpPageException,
        cause: Throwable = error,
    ): ProviderHttpPageException {
        if (error.httpStatus != 401 && error.httpStatus != 403) return error
        val denied = ProviderHttpPageException(
            "Provider Reader access denied",
            cause = cause,
            httpStatus = error.httpStatus,
            diagnosticFailure = DiagnosticProviderHttpFailure.HTTP_STATUS,
            responseContentType = error.responseContentType,
            terminalAccessDenied = true,
        )
        synchronized(lifecycleLock) {
            if (!isRecycled) terminalDenials[index] = TerminalPageDenial(request, denied)
        }
        return denied
    }

    private suspend fun requestFor(index: Int): PreparedHttpPage = manifestMutex.withLock {
        val current = currentRequests.getOrNull(index)
            ?: throw ProviderHttpPageException("Provider Reader page index is invalid")
        // Check again under the manifest lock after the viewer's fast skip:
        // a sibling's concurrent renewal must not reintroduce this denial.
        checkRetainedRequest(index, current)
        val refresh = refreshPages ?: return@withLock current
        if (!isProviderPageUrlExpiring(current.url, System.currentTimeMillis() / 1000)) return@withLock current
        refreshPageRequestLocked(index, current, refresh).also { checkRetainedRequest(index, it) }
    }

    private suspend fun refreshPageRequest(
        index: Int,
        rejected: PreparedHttpPage,
    ): PreparedHttpPage = manifestMutex.withLock {
        val refresh = refreshPages
            ?: throw ProviderHttpPageException("Provider Reader page refresh is unavailable")
        refreshPageRequestLocked(index, rejected, refresh)
    }

    private suspend fun refreshPageRequestLocked(
        index: Int,
        rejected: PreparedHttpPage,
        refresh: suspend () -> List<PreparedHttpPage>,
    ): PreparedHttpPage {
        val current = currentRequests.getOrNull(index)
            ?: throw ProviderHttpPageException("Provider Reader page index is invalid")
        // Another page may already have refreshed the shared chapter token.
        // Reuse a valid replacement instead of issuing duplicate challenge requests.
        if (
            current != rejected &&
            !isProviderPageUrlExpiring(current.url, System.currentTimeMillis() / 1000)
        ) {
            return current
        }

        val renewed = refresh()
        if (renewed.size != requests.size) {
            throw ProviderHttpPageException("Provider Reader page count changed during refresh")
        }
        val replacement = renewed[index]
        if (replacement == rejected) {
            throw ProviderHttpPageException("Provider Reader refresh returned the rejected page request")
        }
        if (isProviderPageUrlExpiring(replacement.url, System.currentTimeMillis() / 1000)) {
            throw ProviderHttpPageException("Provider Reader refreshed page URL is already expiring")
        }
        currentRequests = renewed
        return replacement
    }

    private fun shouldRefreshRejectedPage(error: ProviderHttpPageException): Boolean {
        if (!refreshOnAuthorizationFailure || refreshPages == null) return false
        val status = error.httpStatus ?: return false
        if (status !in setOf(401, 403, 507)) return false
        // Kagane's upstream interceptor treats an HTML 403 as a network block,
        // not an expired page token. Never retry that response.
        return status != 403 ||
            !error.responseContentType.orEmpty().startsWith("text/html", ignoreCase = true)
    }

    private suspend fun downloadPage(index: Int, target: File) {
        val request = requestFor(index)
        try {
            download(request, target)
        } catch (error: ProviderHttpPageException) {
            if (!shouldRefreshRejectedPage(error)) {
                throw terminalizeAccessDenial(index, request, error)
            }
            target.delete()
            val renewed = try {
                refreshPageRequest(index, request)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (refreshFailure: Exception) {
                // No new request was authorized. Preserve the real original
                // denial instead of losing it behind a generic refresh error.
                if (error.httpStatus == 401 || error.httpStatus == 403) {
                    throw terminalizeAccessDenial(index, request, error, refreshFailure)
                }
                throw refreshFailure
            }
            // Exactly one supported renewal attempt. A second denial is
            // terminal for that request; a retry must not replay it.
            try {
                checkRetainedRequest(index, renewed)
                download(renewed, target)
            } catch (retryError: ProviderHttpPageException) {
                throw terminalizeAccessDenial(index, renewed, retryError)
            }
        }
    }

    override suspend fun loadPage(page: ReaderPage) = withContext(Dispatchers.IO) {
        if (isRecycled) return@withContext
        pageLocks.getOrPut(page.index) { Mutex() }.withLock {
            loadPageLocked(page)
        }
    }

    private suspend fun loadPageLocked(page: ReaderPage) {
        // A viewer can still request a page while switching chapters. The old
        // loader is no longer responsible for rendering anything.
        if (isRecycled) return
        val target = pageFile(page.index)
        val trace = if (diagnostics.detailedCaptureActive) diagnosticTrace?.child() else null
        val started = System.nanoTime()

        synchronized(lifecycleLock) {
            if (isRecycled) return
            if (page.status == Page.State.Ready && target.isFile) {
                page.stream = { target.inputStream() }
                recordPage(trace, page.index, DiagnosticOutcome.HIT, started, target.length())
                return
            }
        }

        retainedAccessDenial(page.index)?.let { denied ->
            if (isRecycled) return
            // There is no transport attempt here. Keep the previous failure
            // visible and record the suppressed retry as SKIPPED, not READY
            // or an additional HTTP failure.
            page.status = Page.State.Error(denied)
            recordPage(trace, page.index, DiagnosticOutcome.SKIPPED, started, error = denied)
            return
        }

        recordPage(trace, page.index, DiagnosticOutcome.STARTED, started)
        page.status = Page.State.DownloadImage
        try {
            val staging = File.createTempFile("page-${page.index}-", ".partial", directory)
            try {
                downloadPage(
                    index = page.index,
                    target = staging,
                )
                val validationContext = coroutineContext
                val validContainer = ProviderReaderImagePayload.hasValidContainer(staging) {
                    validationContext.ensureActive()
                    if (isRecycled) throw CancellationException("Provider Reader recycled during validation")
                }
                if (!validContainer) {
                    throw ProviderHttpPageException(
                        "Provider Reader page has an invalid or unrecognized image container",
                        diagnosticFailure = DiagnosticProviderHttpFailure.INVALID_IMAGE,
                    )
                }
                coroutineContext.ensureActive()
                if (isRecycled) throw CancellationException("Provider Reader recycled before cache promotion")
                // A cancelled callback may finish after the next attempt starts.
                // Its private staging file must never be the new attempt's ready file.
                Files.move(
                    staging.toPath(),
                    target.toPath(),
                    StandardCopyOption.ATOMIC_MOVE,
                    StandardCopyOption.REPLACE_EXISTING,
                )
            } finally {
                staging.delete()
            }
            coroutineContext.ensureActive()
            synchronized(lifecycleLock) {
                if (isRecycled) throw CancellationException("Provider Reader recycled before publication")
                terminalDenials.remove(page.index)
                page.stream = { target.inputStream() }
                page.status = Page.State.Ready
                recordPage(trace, page.index, DiagnosticOutcome.READY, started, target.length())
            }
        } catch (error: CancellationException) {
            target.delete()
            // Cancellation belongs to the viewer/lifecycle, not the image
            // error UI. A future request may retry if the loader still lives.
            page.status = Page.State.Queue
            recordPage(trace, page.index, DiagnosticOutcome.CANCELLED, started)
            throw error
        } catch (retained: RetainedPageAccessDenial) {
            target.delete()
            if (isRecycled || !coroutineContext.isActive) {
                page.status = Page.State.Queue
                recordPage(trace, page.index, DiagnosticOutcome.CANCELLED, started)
                throw CancellationException("Provider Reader cancelled before a suppressed request")
            }
            page.status = Page.State.Error(retained.error)
            recordPage(trace, page.index, DiagnosticOutcome.SKIPPED, started, error = retained.error)
        } catch (error: Exception) {
            target.delete()
            if (isRecycled || !coroutineContext.isActive) {
                page.status = Page.State.Queue
                recordPage(trace, page.index, DiagnosticOutcome.CANCELLED, started)
                throw CancellationException("Provider Reader cancelled during page transfer").apply { initCause(error) }
            }
            val failure = if (error is ProviderHttpPageException) {
                error
            } else {
                ProviderHttpPageException("Provider Reader page download failed", error)
            }
            // The page consumer launches loadPage asynchronously. Propagating
            // a recoverable network exception from here would crash its
            // StandaloneCoroutine instead of showing the existing retry UI.
            // Keep the typed failure on the page; match HttpPageLoader.
            page.status = Page.State.Error(failure)
            recordPage(trace, page.index, DiagnosticOutcome.FAILED, started, error = failure)
        }
    }

    fun beginPresentation(index: Int): ReaderPagePresentationTrace? {
        if (!diagnostics.detailedCaptureActive || isRecycled) return null
        val trace = diagnosticTrace?.child() ?: return null
        val started = System.nanoTime()
        return ReaderPagePresentationTrace { phase, outcome ->
            recordPage(trace, index, outcome, started, presentationPhase = phase)
        }
    }

    /** The actual image transfer boundary, distinct from upstream page metadata and bitmap decode. */
    private fun recordPage(
        trace: DiagnosticTrace?,
        index: Int,
        outcome: DiagnosticOutcome,
        started: Long,
        bytes: Long? = null,
        error: ProviderHttpPageException? = null,
        presentationPhase: DiagnosticReaderPresentationPhase? = null,
    ) {
        if (trace == null) return
        runCatching {
            trace.event(
                subsystem = DiagnosticSubsystem.READER,
                name = if (presentationPhase ==
                    null
                ) {
                    DiagnosticEventName.READER_PAGE_LOAD
                } else {
                    DiagnosticEventName.READER_PAGE_PRESENTATION
                },
                stage = if (presentationPhase == null) DiagnosticStage.IMAGE_LOAD else DiagnosticStage.RENDER,
                outcome = outcome,
                severity = if (outcome ==
                    DiagnosticOutcome.FAILED
                ) {
                    DiagnosticSeverity.WARN
                } else {
                    DiagnosticSeverity.INFO
                },
                durationMillis = ((System.nanoTime() - started) / 1_000_000L).coerceIn(0L, 86_400_000L),
                attributes = buildMap {
                    put(DiagnosticAttribute.PAGE_INDEX, DiagnosticAttributeValue.Number(index.toLong()))
                    put(DiagnosticAttribute.PAGE_COUNT, DiagnosticAttributeValue.Number(requests.size.toLong()))
                    presentationPhase?.let {
                        put(DiagnosticAttribute.READER_PRESENTATION_PHASE, DiagnosticAttributeValue.Code(it))
                    }
                    canonicalChapterId?.let { diagnostics.canonicalTitleReference("reader-chapter:$it") }?.let {
                        put(DiagnosticAttribute.CANONICAL_CHAPTER_REF, DiagnosticAttributeValue.Text(it))
                    }
                    bytes?.let { put(DiagnosticAttribute.PAGE_BYTES, DiagnosticAttributeValue.Number(it)) }
                    error?.httpStatus?.let {
                        put(DiagnosticAttribute.HTTP_STATUS, DiagnosticAttributeValue.Number(it.toLong()))
                    }
                    error?.let {
                        val failure = it.diagnosticFailure ?: when (it.cause) {
                            is java.net.UnknownHostException -> DiagnosticProviderHttpFailure.DNS
                            is java.net.SocketTimeoutException -> DiagnosticProviderHttpFailure.READ_TIMEOUT
                            is java.net.ConnectException -> DiagnosticProviderHttpFailure.CONNECT
                            is javax.net.ssl.SSLException -> DiagnosticProviderHttpFailure.TLS
                            else -> DiagnosticProviderHttpFailure.UNKNOWN
                        }
                        put(DiagnosticAttribute.PROVIDER_HTTP_FAILURE, DiagnosticAttributeValue.Code(failure))
                    }
                },
            )
        }
    }

    override fun retryPage(page: ReaderPage) {
        if (isRecycled) return
        if (page.status is Page.State.Error && terminalDenials[page.index] == null) {
            page.status = Page.State.Queue
        }
        scope.launch {
            runCatching { loadPage(page) }
        }
    }

    override fun recycle() {
        synchronized(lifecycleLock) {
            if (isRecycled) return
            super.recycle()
        }
        activeCalls.forEach(Call::cancel)
        activeCalls.clear()
        terminalDenials.clear()
        scope.cancel()
        directory.deleteRecursively()
    }

    private suspend fun download(
        request: PreparedHttpPage,
        target: File,
    ) {
        suspendCancellableCoroutine<Unit> { continuation ->
            val policy = ProviderNetworkPolicy(
                allowedOrigins = request.allowedOrigins,
                allowLocalNetwork = request.allowLocalNetwork,
            )
            policy.validate(request.url, resolveAddress = false)
            val requestClient = client.newBuilder()
                .dns { hostname -> policy.resolvePublicAddresses(hostname) }
                .build()
            val httpRequest = Request.Builder()
                .url(request.url)
                .apply {
                    request.headers.forEach { (name, value) ->
                        header(name, value)
                    }
                }
                .get()
                .build()
            val call = requestClient.newCall(httpRequest)
            activeCalls += call
            if (isRecycled) {
                activeCalls.remove(call)
                call.cancel()
                continuation.cancel(CancellationException("Provider Reader recycled"))
                return@suspendCancellableCoroutine
            }

            continuation.invokeOnCancellation {
                call.cancel()
                target.delete()
                activeCalls.remove(call)
            }

            call.enqueue(
                object : Callback {
                    override fun onFailure(call: Call, e: IOException) {
                        activeCalls.remove(call)
                        target.delete()
                        if (continuation.isActive) {
                            if (call.isCanceled()) {
                                // recycle() cancels active OkHttp calls before
                                // the parent viewer coroutine always gets its
                                // cancellation. Preserve cancellation semantics.
                                continuation.cancel(CancellationException("Provider Reader request cancelled"))
                            } else {
                                continuation.resumeWithException(
                                    ProviderHttpPageException("Provider Reader HTTP request failed", e),
                                )
                            }
                        }
                    }

                    override fun onResponse(call: Call, response: Response) {
                        // Keep the call registered until the body has been consumed or cancelled.
                        try {
                            response.use { value ->
                                if (!value.isSuccessful) {
                                    throw ProviderHttpPageException(
                                        "Provider Reader HTTP response was not successful",
                                        httpStatus = value.code,
                                        diagnosticFailure = DiagnosticProviderHttpFailure.HTTP_STATUS,
                                        responseContentType = value.header("Content-Type"),
                                    )
                                }
                                val declaredLength = value.body.contentLength()
                                if (declaredLength > maxImageBytes) {
                                    throw ProviderHttpPageException(
                                        "Provider Reader page exceeds the image byte limit",
                                        diagnosticFailure = DiagnosticProviderHttpFailure.RESPONSE_LIMIT,
                                    )
                                }

                                val contentType = value.header("Content-Type")
                                if (isProviderReaderNonImageResponse(
                                        contentType,
                                        value.peekBody(minOf(512L, maxImageBytes)).bytes(),
                                    )
                                ) {
                                    throw ProviderHttpPageException(
                                        "Provider Reader received a non-image response",
                                        diagnosticFailure = DiagnosticProviderHttpFailure.INVALID_IMAGE,
                                        responseContentType = contentType,
                                    )
                                }

                                value.body.byteStream().use { input ->
                                    FileOutputStream(target).use { output ->
                                        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                                        var total = 0L
                                        while (true) {
                                            val read = input.read(buffer)
                                            if (read < 0) break
                                            if (!continuation.isActive || call.isCanceled()) {
                                                throw IOException("Provider Reader response cancelled")
                                            }
                                            if (read == 0) continue
                                            total += read
                                            if (total > maxImageBytes) {
                                                throw ProviderHttpPageException(
                                                    "Provider Reader page exceeds the image byte limit",
                                                    diagnosticFailure = DiagnosticProviderHttpFailure.RESPONSE_LIMIT,
                                                )
                                            }
                                            output.write(buffer, 0, read)
                                        }
                                        if (total == 0L) {
                                            throw ProviderHttpPageException(
                                                "Provider Reader page body was empty",
                                                diagnosticFailure = DiagnosticProviderHttpFailure.INVALID_IMAGE,
                                            )
                                        }
                                        output.flush()
                                        output.fd.sync()
                                    }
                                }
                            }

                            if (continuation.isActive && !call.isCanceled() && !isRecycled) {
                                continuation.resume(Unit)
                            } else {
                                target.delete()
                                continuation.cancel(CancellationException("Provider Reader response cancelled"))
                            }
                        } catch (error: Throwable) {
                            target.delete()
                            if (continuation.isActive) {
                                if (call.isCanceled() || isRecycled) {
                                    continuation.cancel(CancellationException("Provider Reader response cancelled"))
                                } else {
                                    continuation.resumeWithException(
                                        if (error is ProviderHttpPageException) {
                                            error
                                        } else {
                                            ProviderHttpPageException(
                                                "Provider Reader page download failed",
                                                error,
                                            )
                                        },
                                    )
                                }
                            }
                        } finally {
                            activeCalls.remove(call)
                        }
                    }
                },
            )
        }
    }

    private fun pageFile(index: Int): File =
        File(directory, "page-$index.bin")

    private companion object {
        const val DEFAULT_MAX_IMAGE_BYTES = 16L * 1024L * 1024L
    }
}

internal class ProviderHttpChapterLoader(
    private val pageLoader: ProviderHttpPageLoader,
) : ReaderChapterLoader {

    override suspend fun loadChapter(chapter: ReaderChapter) {
        if (chapter.state is ReaderChapter.State.Loaded && chapter.pageLoader != null) return

        chapter.state = ReaderChapter.State.Loading
        try {
            chapter.pageLoader = pageLoader
            val pages = pageLoader.getPages()
                .onEach { it.chapter = chapter }
            check(pages.isNotEmpty()) { "Provider Reader page list is empty" }

            if (!chapter.chapter.read) {
                chapter.requestedPage = chapter.chapter.last_page_read
            }
            chapter.state = ReaderChapter.State.Loaded(pages)
        } catch (error: Throwable) {
            chapter.state = ReaderChapter.State.Error(error)
            throw error
        }
    }

    companion object {
        fun from(
            context: Context,
            plan: CanonicalReaderTargetPlan.HttpPages,
            client: OkHttpClient = OkHttpClient(),
            diagnostics: StructuredDiagnosticRecorder = NoOpStructuredDiagnosticRecorder,
            canonicalTitleId: String? = null,
            refreshPages: (suspend () -> List<PreparedHttpPage>)? = null,
            refreshOnAuthorizationFailure: Boolean = false,
        ): ProviderHttpChapterLoader =
            ProviderHttpChapterLoader(
                ProviderHttpPageLoader(
                    requests = plan.pages,
                    cacheRoot = File(context.cacheDir, "provider-reader"),
                    client = client,
                    diagnostics = diagnostics,
                    canonicalTitleId = canonicalTitleId,
                    canonicalChapterId = plan.canonicalChapterId,
                    refreshPages = refreshPages,
                    refreshOnAuthorizationFailure = refreshOnAuthorizationFailure,
                ),
            )
    }
}
