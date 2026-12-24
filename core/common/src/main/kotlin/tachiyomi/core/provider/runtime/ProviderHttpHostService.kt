package tachiyomi.core.provider.runtime

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody
import java.io.ByteArrayOutputStream
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.SSLException

class ProviderHttpSessionStore {

    private val sessions = ConcurrentHashMap<String, CookieJar>()

    fun cookieJar(providerId: String): CookieJar {
        require(PROVIDER_ID.matches(providerId)) { "Provider ID is invalid" }
        return sessions.computeIfAbsent(providerId) { InMemoryProviderCookieJar() }
    }

    private companion object {
        val PROVIDER_ID = Regex("[A-Za-z0-9][A-Za-z0-9._-]{0,127}")
    }
}

class DefaultProviderHttpHostService(
    private val owner: ProviderResourceOwner,
    private val resources: ProviderResourceStore,
    private val policy: ProviderNetworkPolicy,
    private val cookieJar: CookieJar,
    baseClient: OkHttpClient = OkHttpClient(),
    private val maxRedirects: Int = 5,
    private val maxTextChars: Int = ProviderHttpProtocol.MAX_RESPONSE_BODY_CHARS,
    private val maxResponseBytes: Int = 16 * 1024 * 1024,
    private val invocationTimeoutMs: Long = ProviderRuntimeLimits().wallClockTimeoutMs,
    private val mangaBallInventoryScope: MangaBallInventoryScope? = null,
    private val mangaAllCode17InventoryProjection: Boolean = false,
    private val inventoryContinuation: MangaAllInventoryContinuationCache.Session? = null,
    private val inventoryReuseSink: () -> Unit = {},
    private val mangaFireV2Enabled: Boolean = false,
    private val mangaFireV2MaterialSource: MangaFireV2MaterialSource? = null,
    private val diagnosticSink: (ProviderHttpDiagnostic) -> Unit = {},
) : ProviderHttpHostService, AutoCloseable {

    private val activeCalls = ConcurrentHashMap.newKeySet<Call>()
    private val closed = AtomicBoolean(false)
    private val mangaFireV2Lock = Mutex()
    private var mangaFireV2Session: MangaFireV2RequestSession? = null
    private val invocationDeadlineNanos =
        System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(invocationTimeoutMs)

    private val client = baseClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .cookieJar(cookieJar)
        .dns { hostname -> policy.resolvePublicAddresses(hostname) }
        .build()

    init {
        require(!mangaFireV2Enabled || owner.providerId == "app.tsuzuki.mangaall")
        require(mangaFireV2MaterialSource == null || mangaFireV2Enabled)
        require(maxRedirects >= 0) { "Provider HTTP redirect limit must not be negative" }
        require(maxTextChars in 1..ProviderHttpProtocol.MAX_RESPONSE_BODY_CHARS) {
            "Provider HTTP text limit is outside supported bounds"
        }
        require(maxResponseBytes > 0) { "Provider HTTP byte limit must be positive" }
        require(invocationTimeoutMs > 0L) { "Provider HTTP invocation timeout must be positive" }
        if (mangaFireV2Enabled) {
            // Start key acquisition before the provider script issues its first request.
            mangaFireV2MaterialSource?.prefetch()
        }
    }

    override suspend fun request(request: ProviderHttpRequest): ProviderHttpResponse =
        ProviderHttpProtocol.decodeResponse(requestEnvelope(request, allowInventoryTransport = false))

    override suspend fun requestEncoded(request: ProviderHttpRequest): String =
        requestEnvelope(request, allowInventoryTransport = true)

    private suspend fun requestEnvelope(request: ProviderHttpRequest, allowInventoryTransport: Boolean): String =
        withContext(Dispatchers.IO) {
            if (mangaFireV2Enabled && isMangaFireV2Request(request)) {
                return@withContext requestMangaFireV2(request)
            }
            if (allowInventoryTransport && inventoryContinuation != null && !closed.get() &&
                System.nanoTime() < invocationDeadlineNanos &&
                maxTextChars == ProviderHttpProtocol.MAX_RESPONSE_BODY_CHARS
            ) {
                // Recheck the current invocation's policy even when no new network call is needed.
                if (runCatching { policy.validate(request.url, resolveAddress = false) }.isSuccess) {
                    inventoryContinuation.cachedEnvelope(request)?.let { cached ->
                        runCatching { inventoryReuseSink() }
                        return@withContext cached
                    }
                }
                // Policy failures take the ordinary execute path for typed diagnostics.
            }
            execute(
                request = request,
                requireSuccessful = false,
            ) { statusCode, body, finalRequest, onCharsObserved, onTextObserved ->
                val original = request.url.toHttpUrlOrNull()
                val finalUrl = finalRequest.url
                val unchanged = statusCode == 200 && original == finalUrl && finalRequest.method == request.method.name
                val mangaBallInventory = unchanged &&
                    MangaBallResponseProjection.applies(owner.providerId, request.method, finalUrl)
                val scope = if (mangaBallInventory) mangaBallInventoryScope?.forRequest(request.body) else null
                val otherInventory = if (
                    mangaAllCode17InventoryProjection && owner.providerId == "app.tsuzuki.mangaall" && unchanged
                ) {
                    MangaAllChapterResponseProjection.shape(request.method, finalUrl)
                } else {
                    null
                }
                val lookupShape = if (
                    mangaAllCode17InventoryProjection && owner.providerId == "app.tsuzuki.mangaall" && unchanged
                ) {
                    MangaAllLookupResponseProjection.shape(request.method, finalUrl)
                } else {
                    null
                }
                // Production defaults only; deliberately smaller injected test/host limits remain effective.
                val extended = allowInventoryTransport &&
                    maxTextChars == ProviderHttpProtocol.MAX_RESPONSE_BODY_CHARS &&
                    ((mangaBallInventory && scope != null) || otherInventory != null)
                val limit = when {
                    !extended -> maxTextChars
                    otherInventory == MangaAllChapterResponseProjection.Shape.MANGADEX -> 1024 * 1024
                    else -> ProviderHttpProtocol.MAX_INVENTORY_BODY_CHARS
                }
                val text = when {
                    mangaBallInventory -> body?.readBoundedText(
                        MangaBallResponseProjection.upstreamLimit(scope, extended),
                        onCharsObserved,
                    )?.let { MangaBallResponseProjection.project(it, limit, scope, extended) }.orEmpty()
                    otherInventory != null -> body?.readBoundedText(
                        MangaAllChapterResponseProjection.MAX_UPSTREAM_CHARS,
                        onCharsObserved,
                    )?.let { MangaAllChapterResponseProjection.project(it, limit, otherInventory, extended) }.orEmpty()
                    lookupShape != null -> body?.readBoundedText(
                        MangaAllLookupResponseProjection.MAX_UPSTREAM_CHARS,
                        onCharsObserved,
                    )?.let { MangaAllLookupResponseProjection.project(it, maxTextChars, lookupShape) }.orEmpty()
                    else -> body?.readBoundedText(maxTextChars, onCharsObserved).orEmpty()
                }
                onTextObserved(text)
                if (extended) {
                    ProviderHttpProtocol.encodeInventoryResponse(statusCode, text).also {
                        inventoryContinuation?.capture(request, it)
                    }
                } else {
                    ProviderHttpProtocol.encodeResponse(ProviderHttpResponse(statusCode, text))
                }
            }
        }

    private fun withMangaFireAccessHeaders(request: ProviderHttpRequest): ProviderHttpRequest {
        val extra = mangaFireV2MaterialSource?.accessHeaders().orEmpty()
        if (extra.isEmpty()) return request
        val url = request.url.toHttpUrlOrNull()
        val cookieHeader = extra.entries.firstOrNull { it.key.equals("Cookie", ignoreCase = true) }?.value
        val parsedCookies = if (url != null && !cookieHeader.isNullOrBlank()) {
            cookieHeader.split(';').mapNotNull { part -> Cookie.parse(url, part.trim()) }
        } else {
            emptyList()
        }
        if (url != null && parsedCookies.isNotEmpty()) {
            cookieJar.saveFromResponse(url, parsedCookies)
        }
        val headers = request.headers.toMutableMap()
        extra.forEach { (name, value) ->
            if (value.isNotBlank() && !name.equals("Cookie", ignoreCase = true)) {
                headers[name] = value
            }
        }
        // Cookie.parse can drop a clearance cookie that CookieManager already accepted.
        if (!cookieHeader.isNullOrBlank() && parsedCookies.isEmpty()) {
            headers["Cookie"] = cookieHeader
        }
        return request.copy(headers = headers)
    }

    private fun isMangaFireV2Request(request: ProviderHttpRequest): Boolean {
        val url = request.url.toHttpUrlOrNull() ?: return false
        return url.host == "mangafire.to" && url.encodedPath.startsWith("/api/v2/")
    }

    private suspend fun requestMangaFireV2(request: ProviderHttpRequest): String {
        val startedNanos = System.nanoTime()
        fun fail(
            family: ProviderHttpFailureFamily,
            message: String,
        ): Nothing {
            emitLocalFailure(request, startedNanos, family)
            throw ProviderHostServiceException(message)
        }

        try {
            policy.validate(request.url, resolveAddress = false)
        } catch (error: ProviderNetworkPolicyException) {
            emitLocalFailure(request, startedNanos, ProviderHttpFailureFamily.NETWORK_POLICY)
            throw error
        }
        if (closed.get()) {
            fail(ProviderHttpFailureFamily.CANCELLED, "Provider HTTP broker is closed")
        }
        val remaining = TimeUnit.NANOSECONDS.toMillis(invocationDeadlineNanos - System.nanoTime())
        if (remaining <= 0L) {
            fail(ProviderHttpFailureFamily.HOST_DEADLINE, "Provider HTTP invocation deadline exceeded")
        }
        val source = mangaFireV2MaterialSource ?: fail(
            ProviderHttpFailureFamily.ACCESS_PREREQUISITE_MISSING,
            "Provider access prerequisite is unavailable",
        )
        if (source.preparing()) source.prefetch()
        // A completed lookup returning no material is different from the invocation timing out.
        val completed = try {
            withTimeoutOrNull(remaining) {
                val session = mangaFireV2Lock.withLock {
                    mangaFireV2Session ?: source.current()?.open()?.also { mangaFireV2Session = it }
                }
                // Preserve an explicit result even if the material source returned null.
                listOf(session)
            }
        } catch (error: CancellationException) {
            emitLocalFailure(request, startedNanos, ProviderHttpFailureFamily.CANCELLED)
            throw error
        } catch (_: Exception) {
            fail(
                ProviderHttpFailureFamily.ACCESS_PREREQUISITE_FAILED,
                "Provider access prerequisite preparation failed",
            )
        } ?: fail(ProviderHttpFailureFamily.HOST_DEADLINE, "Provider HTTP invocation deadline exceeded")
        if (closed.get()) {
            fail(ProviderHttpFailureFamily.CANCELLED, "Provider HTTP broker is closed")
        }
        if (System.nanoTime() >= invocationDeadlineNanos) {
            fail(ProviderHttpFailureFamily.HOST_DEADLINE, "Provider HTTP invocation deadline exceeded")
        }
        var session = completed.single() ?: fail(
            ProviderHttpFailureFamily.ACCESS_PREREQUISITE_MISSING,
            "Provider access prerequisite is unavailable",
        )
        // The ordinary broker reports failures during the HTTP hop itself. Only report an
        // additional local failure if preparation failed before that hop, or if local
        // response processing failed after it returned. Do not invent an HTTP status.
        var binaryStarted = false
        var binaryCompletedNanos: Long? = null
        val preparationStartedNanos = System.nanoTime()
        var retired = false
        suspend fun signedRequest(active: MangaFireV2RequestSession): ProviderHttpResponse {
            retired = false
            return try {
                MangaFireV2HostTransport(
                    owner = owner,
                    resources = resources,
                    decoder = ProviderAuthenticatedPayloadDecoder(owner, resources),
                    session = active,
                    requestBinary = {
                        binaryStarted = true
                        requestBinaryApi(withMangaFireAccessHeaders(it)).also { binary ->
                            binaryCompletedNanos = System.nanoTime()
                            retired = binary.keyRetired
                        }
                    },
                ).request(request)
            } catch (error: Exception) {
                if (!binaryStarted || binaryCompletedNanos != null) {
                    val family = when {
                        error is CancellationException -> ProviderHttpFailureFamily.CANCELLED
                        binaryCompletedNanos != null -> ProviderHttpFailureFamily.RESPONSE_PROCESSING_FAILED
                        else -> ProviderHttpFailureFamily.REQUEST_PREPARATION_FAILED
                    }
                    emitLocalFailure(request, binaryCompletedNanos ?: preparationStartedNanos, family)
                }
                throw error
            }
        }

        var response = signedRequest(session)
        if (retired) {
            val refreshed = try {
                source.refreshAfterRetirement()
            } catch (error: CancellationException) {
                emitLocalFailure(request, startedNanos, ProviderHttpFailureFamily.CANCELLED)
                throw error
            } catch (_: Exception) {
                fail(
                    ProviderHttpFailureFamily.ACCESS_PREREQUISITE_FAILED,
                    "Provider access prerequisite preparation failed",
                )
            } ?: fail(
                ProviderHttpFailureFamily.ACCESS_PREREQUISITE_MISSING,
                "Provider access prerequisite is unavailable",
            )
            session = refreshed.open()
            mangaFireV2Lock.withLock { mangaFireV2Session = session }
            response = signedRequest(session)
        }
        return ProviderHttpProtocol.encodeResponse(response)
    }

    override suspend fun getText(url: String): String = withContext(Dispatchers.IO) {
        execute(
            request = ProviderHttpRequest(
                method = ProviderHttpMethod.GET,
                url = url,
            ),
            requireSuccessful = true,
        ) { _, body, _, onCharsObserved, onTextObserved ->
            body?.readBoundedText(maxTextChars, onCharsObserved).orEmpty().also(onTextObserved)
        }
    }

    override suspend fun getResource(url: String): ProviderResourceHandle = withContext(Dispatchers.IO) {
        val bytes = execute(
            request = ProviderHttpRequest(
                method = ProviderHttpMethod.GET,
                url = url,
            ),
            requireSuccessful = true,
        ) { _, body, _, _, _ ->
            body?.readBoundedBytes(maxResponseBytes) ?: ByteArray(0)
        }
        resources.put(
            owner = owner,
            kind = ProviderResourceKind.HTML,
            bytes = bytes,
        )
    }

    suspend fun getBinaryBytes(url: String): ByteArray = withContext(Dispatchers.IO) {
        execute(
            request = ProviderHttpRequest(
                method = ProviderHttpMethod.GET,
                url = url,
            ),
            requireSuccessful = true,
        ) { _, body, _, _, _ ->
            body?.readBoundedBytes(maxResponseBytes) ?: ByteArray(0)
        }
    }

    /**
     * Internal transport for a caller that already has authorized API access.
     * Preserve response bytes and the explicit encoding marker without exposing headers
     * or body data to the script runtime. Never follow a redirect on this path.
     */
    internal suspend fun requestBinaryApi(request: ProviderHttpRequest): ProviderBinaryApiResponse =
        withContext(Dispatchers.IO) {
            require(request.method == ProviderHttpMethod.GET)
            var encrypted = false
            var keyRetired = false
            execute(
                request = request,
                requireSuccessful = false,
                followRedirects = false,
                inspectResponse = { response ->
                    if (response.code == 200) {
                        val markers = response.headers.values("X-Enc")
                        if (markers.size > 1 || markers.any { it != "1" && it != "0" }) {
                            throw ProviderHostServiceException("Provider binary response encoding is invalid")
                        }
                        encrypted = markers.singleOrNull() == "1"
                    }
                    if (response.code == 403) {
                        keyRetired = MangaFireV2SiteMaterialParser.isRetiredKeyBody(
                            response.peekBody(RETIRED_KEY_PEEK_BYTES).string(),
                        )
                    }
                },
            ) { statusCode, body, _, _, _ ->
                if (statusCode != 200) {
                    ProviderBinaryApiResponse(statusCode, keyRetired = keyRetired)
                } else {
                    val bytes = body?.readBoundedBytes(maxResponseBytes)
                        ?: throw ProviderHostServiceException("Provider binary response body is missing")
                    ProviderBinaryApiResponse(
                        statusCode = statusCode,
                        body = resources.put(owner, ProviderResourceKind.BINARY, bytes),
                        encrypted = encrypted,
                    )
                }
            }
        }

    private fun <T> execute(
        request: ProviderHttpRequest,
        requireSuccessful: Boolean,
        followRedirects: Boolean = true,
        inspectResponse: (Response) -> Unit = {},
        consume: (Int, ResponseBody?, Request, (Long) -> Unit, (String) -> Unit) -> T,
    ): T {
        val preflightStartedNanos = System.nanoTime()
        if (closed.get()) {
            emitLocalFailure(request, preflightStartedNanos, ProviderHttpFailureFamily.CANCELLED)
            throw ProviderHostServiceException("Provider HTTP broker is closed")
        }
        var currentUrl = try {
            policy.validate(request.url, resolveAddress = false)
        } catch (error: ProviderNetworkPolicyException) {
            emitLocalFailure(request, preflightStartedNanos, ProviderHttpFailureFamily.NETWORK_POLICY)
            throw error
        }
        var currentMethod = request.method
        var currentHeaders = request.headers
        var currentBody = request.body
        var redirects = 0
        var previousHop: String? = null

        while (true) {
            val startedNanos = System.nanoTime()
            val operationId = UUID.randomUUID().toString()
            val mangaBallOperation = MangaBallResponseProjection.operation(owner.providerId, currentMethod, currentUrl)
            val mangaAllOperation = MangaAllHttpDiagnosticRoute.operation(owner.providerId, currentMethod, currentUrl)
            emitDiagnostic(
                ProviderHttpDiagnostic(
                    phase = ProviderHttpDiagnosticPhase.STARTED,
                    host = currentUrl.host,
                    elapsedMs = 0,
                    timeoutMs = invocationTimeoutMs,
                    operationId = operationId,
                    parentOperationId = previousHop,
                    mangaBallOperation = mangaBallOperation,
                    mangaAllOperation = mangaAllOperation,
                ),
            )

            val call = try {
                client.newCall(
                    buildRequest(
                        url = currentUrl,
                        method = currentMethod,
                        headers = currentHeaders,
                        body = currentBody,
                    ),
                )
            } catch (_: IllegalArgumentException) {
                emitTerminalDiagnostic(
                    phase = ProviderHttpDiagnosticPhase.FAILED,
                    host = currentUrl.host,
                    startedNanos = startedNanos,
                    statusCode = null,
                    operationId = operationId,
                    failureFamily = ProviderHttpFailureFamily.REQUEST_PREPARATION_FAILED,
                    parentOperationId = previousHop,
                    mangaBallOperation = mangaBallOperation,
                    mangaAllOperation = mangaAllOperation,
                )
                throw ProviderHostServiceException("Provider HTTP request construction failed")
            }

            var response: Response? = null
            var statusCode: Int? = null
            var responseContentLengthBytes: Long? = null
            var responseCharsObserved: Long? = null
            var webtoonSearchShape: ProviderWebtoonSearchShape? = null
            var webtoonDocumentShape: ProviderWebtoonDocumentShape? = null
            var webcomicsResponseShape: ProviderWebcomicsResponseShape? = null
            var redirectFailure: ProviderHttpFailureFamily? = null
            var redirectPolicyReason: ProviderRedirectPolicyReason? = null
            try {
                applyInvocationDeadline(call)
                activeCalls += call
                if (closed.get()) {
                    call.cancel()
                    throw ProviderHostServiceException("Provider HTTP broker is closed")
                }

                val received = call.execute()
                response = received
                statusCode = received.code
                responseContentLengthBytes = received.body?.contentLength()?.takeIf { it >= 0L }

                if (followRedirects && received.code in REDIRECT_CODES) {
                    if (redirects >= maxRedirects) {
                        redirectFailure = ProviderHttpFailureFamily.REDIRECT_LIMIT
                        throw ProviderHostServiceException("Provider HTTP redirect limit exceeded")
                    }
                    redirects += 1

                    redirectFailure = ProviderHttpFailureFamily.REDIRECT_INVALID
                    val location = received.header("Location")
                        ?: throw ProviderHostServiceException("Provider HTTP redirect is missing Location")
                    val redirected = currentUrl.resolve(location)
                        ?: throw ProviderHostServiceException("Provider HTTP redirect URL is invalid")
                    redirectFailure = ProviderHttpFailureFamily.REDIRECT_POLICY
                    val validated = try {
                        policy.validate(redirected.toString(), resolveAddress = false)
                    } catch (error: ProviderNetworkPolicyException) {
                        redirectPolicyReason = classifyRedirectPolicy(error, currentUrl, redirected)
                        throw error
                    }
                    redirectFailure = null

                    if (!sameOrigin(currentUrl, validated)) {
                        currentHeaders = emptyMap()
                    }
                    if (
                        received.code in REDIRECT_TO_GET_CODES &&
                        currentMethod != ProviderHttpMethod.GET
                    ) {
                        currentMethod = ProviderHttpMethod.GET
                        currentBody = null
                        currentHeaders = currentHeaders.filterKeys {
                            !it.equals("Content-Type", ignoreCase = true)
                        }
                    }
                    currentUrl = validated
                    emitTerminalDiagnostic(
                        phase = ProviderHttpDiagnosticPhase.SUCCEEDED,
                        host = received.request.url.host,
                        startedNanos = startedNanos,
                        statusCode = received.code,
                        operationId = operationId,
                        parentOperationId = previousHop,
                        mangaBallOperation = mangaBallOperation,
                        mangaAllOperation = mangaAllOperation,
                    )
                    previousHop = operationId
                    continue
                }

                if (requireSuccessful && !received.isSuccessful) {
                    throw ProviderHostServiceException("Provider HTTP response was not successful")
                }
                inspectResponse(received)
                val result = consume(
                    received.code,
                    received.body,
                    received.request,
                    { observed -> responseCharsObserved = observed.coerceAtLeast(0L) },
                    { text ->
                        if (received.code == 200 && received.request.url.host == "www.webtoons.com" &&
                            mangaAllOperation == ProviderMangaAllHttpOperation.SEARCH
                        ) {
                            webtoonSearchShape = WebtoonSearchResponseShape.inspect(text)
                        }
                        if (received.code == 200 && received.request.url.host == "www.webtoons.com") {
                            val url = received.request.url
                            webtoonDocumentShape = WebtoonDocumentResponseShape.inspect(
                                text = text,
                                operation = mangaAllOperation,
                                requestedPath = url.encodedPath,
                                requestedTitleNo = url.queryParameterValues("title_no").singleOrNull(),
                                requestedEpisodeNo = url.queryParameterValues("episode_no").singleOrNull(),
                            )
                        }
                        if (received.code == 200 &&
                            received.request.url.host == "official-website-api.webcomicsapp.com" &&
                            mangaAllOperation != null
                        ) {
                            webcomicsResponseShape = WebcomicsResponseShape.inspect(
                                text,
                                mangaAllOperation,
                                request.body,
                            )
                        }
                    },
                )
                emitTerminalDiagnostic(
                    phase = ProviderHttpDiagnosticPhase.SUCCEEDED,
                    host = received.request.url.host,
                    startedNanos = startedNanos,
                    statusCode = received.code,
                    operationId = operationId,
                    parentOperationId = previousHop,
                    mangaBallOperation = mangaBallOperation,
                    mangaAllOperation = mangaAllOperation,
                    responseContentLengthBytes = responseContentLengthBytes,
                    responseCharsObserved = responseCharsObserved,
                    webtoonSearchShape = webtoonSearchShape,
                    webtoonDocumentShape = webtoonDocumentShape,
                    webcomicsResponseShape = webcomicsResponseShape,
                )
                return result
            } catch (error: Exception) {
                emitTerminalDiagnostic(
                    phase = ProviderHttpDiagnosticPhase.FAILED,
                    host = currentUrl.host,
                    startedNanos = startedNanos,
                    statusCode = statusCode,
                    operationId = operationId,
                    failureFamily = redirectFailure ?: classifyFailure(error, call),
                    parentOperationId = previousHop,
                    redirectPolicyReason = redirectPolicyReason,
                    mangaBallOperation = mangaBallOperation,
                    mangaAllOperation = mangaAllOperation,
                    responseContentLengthBytes = responseContentLengthBytes,
                    responseCharsObserved = responseCharsObserved,
                )
                when (error) {
                    is ProviderNetworkPolicyException,
                    is ProviderHostServiceException,
                    -> throw error
                    else -> throw ProviderHostServiceException("Provider HTTP request failed", error)
                }
            } finally {
                activeCalls -= call
                response?.close()
            }
        }
    }

    /**
     * Local broker failures use the same closed source and operation correlation as
     * network hops, with no response status. Never log URL, headers or exception details.
     */
    private fun emitLocalFailure(
        request: ProviderHttpRequest,
        startedNanos: Long,
        failureFamily: ProviderHttpFailureFamily,
    ) {
        val url = request.url.toHttpUrlOrNull()
        val operationId = UUID.randomUUID().toString()
        val mangaBallOperation = url?.let {
            MangaBallResponseProjection.operation(owner.providerId, request.method, it)
        }
        val mangaAllOperation = url?.let { MangaAllHttpDiagnosticRoute.operation(owner.providerId, request.method, it) }
        emitDiagnostic(
            ProviderHttpDiagnostic(
                phase = ProviderHttpDiagnosticPhase.STARTED,
                host = url?.host.orEmpty(),
                elapsedMs = 0,
                timeoutMs = invocationTimeoutMs,
                operationId = operationId,
                mangaBallOperation = mangaBallOperation,
                mangaAllOperation = mangaAllOperation,
            ),
        )
        emitTerminalDiagnostic(
            phase = ProviderHttpDiagnosticPhase.FAILED,
            host = url?.host.orEmpty(),
            startedNanos = startedNanos,
            statusCode = null,
            operationId = operationId,
            failureFamily = failureFamily,
            mangaBallOperation = mangaBallOperation,
            mangaAllOperation = mangaAllOperation,
        )
    }

    private fun emitTerminalDiagnostic(
        phase: ProviderHttpDiagnosticPhase,
        host: String,
        startedNanos: Long,
        statusCode: Int?,
        operationId: String,
        failureFamily: ProviderHttpFailureFamily? = null,
        parentOperationId: String? = null,
        redirectPolicyReason: ProviderRedirectPolicyReason? = null,
        mangaBallOperation: ProviderMangaBallHttpOperation? = null,
        mangaAllOperation: ProviderMangaAllHttpOperation? = null,
        responseContentLengthBytes: Long? = null,
        responseCharsObserved: Long? = null,
        webtoonSearchShape: ProviderWebtoonSearchShape? = null,
        webtoonDocumentShape: ProviderWebtoonDocumentShape? = null,
        webcomicsResponseShape: ProviderWebcomicsResponseShape? = null,
    ) {
        emitDiagnostic(
            ProviderHttpDiagnostic(
                phase = phase,
                host = host,
                elapsedMs = TimeUnit.NANOSECONDS.toMillis(
                    (System.nanoTime() - startedNanos).coerceAtLeast(0L),
                ),
                timeoutMs = invocationTimeoutMs,
                statusCode = statusCode,
                failureFamily = failureFamily,
                operationId = operationId,
                parentOperationId = parentOperationId,
                redirectPolicyReason = redirectPolicyReason,
                mangaBallOperation = mangaBallOperation,
                mangaAllOperation = mangaAllOperation,
                responseContentLengthBytes = responseContentLengthBytes,
                responseCharsObserved = responseCharsObserved,
                webtoonSearchShape = webtoonSearchShape,
                webtoonDocumentShape = webtoonDocumentShape,
                webcomicsResponseShape = webcomicsResponseShape,
            ),
        )
    }

    private fun emitDiagnostic(diagnostic: ProviderHttpDiagnostic) {
        runCatching { diagnosticSink(diagnostic) }
    }

    private fun classifyRedirectPolicy(
        error: ProviderNetworkPolicyException,
        current: HttpUrl,
        target: HttpUrl,
    ): ProviderRedirectPolicyReason = when (error.reason) {
        ProviderNetworkPolicyReason.ORIGIN -> when {
            current.host != target.host -> ProviderRedirectPolicyReason.ORIGIN_HOST_CHANGED
            current.scheme != target.scheme -> ProviderRedirectPolicyReason.ORIGIN_SCHEME_CHANGED
            current.port != target.port -> ProviderRedirectPolicyReason.ORIGIN_PORT_CHANGED
            else -> ProviderRedirectPolicyReason.ORIGIN_NOT_ALLOWED
        }
        ProviderNetworkPolicyReason.CREDENTIALS -> ProviderRedirectPolicyReason.CREDENTIALS
        ProviderNetworkPolicyReason.LOCAL_NETWORK -> ProviderRedirectPolicyReason.LOCAL_NETWORK
        ProviderNetworkPolicyReason.INVALID_URL -> ProviderRedirectPolicyReason.INVALID_URL
        ProviderNetworkPolicyReason.SCHEME -> ProviderRedirectPolicyReason.SCHEME
        else -> ProviderRedirectPolicyReason.UNKNOWN
    }

    private fun classifyFailure(
        error: Exception,
        call: Call,
    ): ProviderHttpFailureFamily {
        val causes = generateSequence<Throwable>(error) { it.cause }.take(MAX_CAUSE_DEPTH).toList()
        return when {
            // OkHttp also cancels calls when the call timeout expires.
            closed.get() -> ProviderHttpFailureFamily.CANCELLED
            error.message == "Provider HTTP invocation deadline exceeded" ->
                ProviderHttpFailureFamily.HOST_DEADLINE
            causes.any { it is InterruptedIOException } &&
                call.isCanceled() && System.nanoTime() >= invocationDeadlineNanos ->
                ProviderHttpFailureFamily.HOST_DEADLINE
            causes.any { it is SocketTimeoutException } -> ProviderHttpFailureFamily.READ_TIMEOUT
            call.isCanceled() -> ProviderHttpFailureFamily.CANCELLED
            causes.any { it is UnknownHostException } -> ProviderHttpFailureFamily.DNS
            causes.any { it is SSLException } -> ProviderHttpFailureFamily.TLS
            causes.any { it is NoRouteToHostException || it is ConnectException } ->
                ProviderHttpFailureFamily.CONNECT
            error is ProviderNetworkPolicyException -> ProviderHttpFailureFamily.NETWORK_POLICY
            error.message == "Provider HTTP response was not successful" ->
                ProviderHttpFailureFamily.HTTP_STATUS
            error.message == "Provider HTTP text response exceeds the size limit" ||
                error.message == "Provider HTTP binary response exceeds the size limit" ||
                error.message == "Provider HTTP response exceeds the IPC size limit" ->
                ProviderHttpFailureFamily.RESPONSE_LIMIT
            error.message == "Provider HTTP broker is closed" -> ProviderHttpFailureFamily.CANCELLED
            else -> ProviderHttpFailureFamily.UNKNOWN
        }
    }

    private fun applyInvocationDeadline(call: Call) {
        val remainingNanos = invocationDeadlineNanos - System.nanoTime()
        if (remainingNanos <= 0L) {
            throw ProviderHostServiceException("Provider HTTP invocation deadline exceeded")
        }
        call.timeout().timeout(remainingNanos, TimeUnit.NANOSECONDS)
    }

    private fun buildRequest(
        url: HttpUrl,
        method: ProviderHttpMethod,
        headers: Map<String, String>,
        body: String?,
    ): Request {
        val contentType = headers.entries
            .firstOrNull { (name, _) -> name.equals("Content-Type", ignoreCase = true) }
            ?.value
            ?.toMediaTypeOrNull()

        // OkHttp's String.toRequestBody adds a charset parameter when absent.
        // JSON is UTF-8; preserve an explicitly declared bare application/json
        // media type on the wire (MangaBall rejects the appended parameter).
        fun encodeBody(value: String) = if (
            contentType?.toString()?.equals("application/json", ignoreCase = true) == true
        ) {
            value.encodeToByteArray().toRequestBody(contentType)
        } else {
            value.toRequestBody(contentType)
        }

        val requestBody = when (method) {
            ProviderHttpMethod.GET -> null
            ProviderHttpMethod.DELETE -> body?.let(::encodeBody)
            ProviderHttpMethod.POST,
            ProviderHttpMethod.PUT,
            ProviderHttpMethod.PATCH,
            -> encodeBody(body.orEmpty())
        }

        return Request.Builder()
            .url(url)
            .apply {
                headers.forEach { (name, value) ->
                    header(name, value)
                }
            }
            .method(method.name, requestBody)
            .build()
    }

    override fun close() {
        closed.set(true)
        activeCalls.toList().forEach { call ->
            call.cancel()
        }
        activeCalls.clear()
    }

    private companion object {
        const val MAX_CAUSE_DEPTH = 8
        const val RETIRED_KEY_PEEK_BYTES = 1024L
        val REDIRECT_CODES = setOf(300, 301, 302, 303, 307, 308)
        val REDIRECT_TO_GET_CODES = setOf(301, 302, 303)

        fun sameOrigin(first: HttpUrl, second: HttpUrl): Boolean =
            first.scheme == second.scheme &&
                first.host == second.host &&
                first.port == second.port
    }
}

private class InMemoryProviderCookieJar : CookieJar {

    private val cookies = mutableListOf<Cookie>()

    @Synchronized
    override fun saveFromResponse(
        url: HttpUrl,
        cookies: List<Cookie>,
    ) {
        val now = System.currentTimeMillis()
        this.cookies.removeAll { existing ->
            existing.expiresAt <= now ||
                cookies.any { incoming ->
                    incoming.name == existing.name &&
                        incoming.domain == existing.domain &&
                        incoming.path == existing.path
                }
        }
        this.cookies += cookies.filter { it.expiresAt > now }
    }

    @Synchronized
    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        val now = System.currentTimeMillis()
        cookies.removeAll { it.expiresAt <= now }
        return cookies.filter { it.matches(url) }
    }
}

private fun ResponseBody.readBoundedText(
    maxChars: Int,
    onCharsObserved: (Long) -> Unit = {},
): String {
    charStream().use { reader ->
        val output = StringBuilder()
        val buffer = CharArray(DEFAULT_BUFFER_SIZE)

        while (true) {
            val read = reader.read(buffer)
            if (read < 0) break
            if (read == 0) continue
            val observed = output.length + read
            onCharsObserved(observed.toLong())
            if (observed > maxChars) {
                throw ProviderHostServiceException("Provider HTTP text response exceeds the size limit")
            }
            output.append(buffer, 0, read)
        }
        onCharsObserved(output.length.toLong())
        return output.toString()
    }
}

private fun ResponseBody.readBoundedBytes(maxBytes: Int): ByteArray =
    byteStream().use { input ->
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0

        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            if (read == 0) continue
            total += read
            if (total > maxBytes) {
                throw ProviderHostServiceException("Provider HTTP binary response exceeds the size limit")
            }
            output.write(buffer, 0, read)
        }
        output.toByteArray()
    }
