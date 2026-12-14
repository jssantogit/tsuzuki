package eu.kanade.tachiyomi.provider.runtime

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.http.SslError
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.webkit.RenderProcessGoneDetail
import android.webkit.ServiceWorkerClient
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.json.JSONTokener
import tachiyomi.core.provider.runtime.ProviderBrowserHostService
import tachiyomi.core.provider.runtime.ProviderHostServiceException
import tachiyomi.core.provider.runtime.ProviderNetworkPolicy
import java.io.ByteArrayInputStream
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference


private fun blockedProviderBrowserResponse(): WebResourceResponse =
    WebResourceResponse(
        "text/plain",
        "utf-8",
        403,
        "Blocked by Provider network policy",
        emptyMap(),
        ByteArrayInputStream(ByteArray(0)),
    )

/**
 * Service workers have a profile-scoped request path separate from WebViewClient.
 * Keep the same origin policy on that path, and fail closed when interception is
 * unavailable. Concurrent invocations for one profile must all permit a request.
 */
private object ProviderBrowserServiceWorkerPolicyRegistry {
    private val activePolicies =
        ConcurrentHashMap<String, ConcurrentHashMap<String, ProviderNetworkPolicy>>()
    private val installedProfiles = ConcurrentHashMap.newKeySet<String>()
    private val installLock = Any()

    fun register(profileName: String, policy: ProviderNetworkPolicy): AutoCloseable {
        val registrationId = UUID.randomUUID().toString()
        activePolicies.computeIfAbsent(profileName) { ConcurrentHashMap() }[registrationId] = policy
        return AutoCloseable {
            activePolicies[profileName]?.let { registrations ->
                registrations.remove(registrationId)
                if (registrations.isEmpty()) activePolicies.remove(profileName, registrations)
            }
        }
    }

    @SuppressLint("NewApi")
    fun install(view: WebView, profileName: String) {
        synchronized(installLock) {
            if (profileName in installedProfiles) return
            if (
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.N &&
                WebViewFeature.isFeatureSupported(WebViewFeature.SERVICE_WORKER_BASIC_USAGE)
            ) {
                val controller = WebViewCompat.getProfile(view).serviceWorkerController
                if (WebViewFeature.isFeatureSupported(WebViewFeature.SERVICE_WORKER_SHOULD_INTERCEPT_REQUEST)) {
                    controller.setServiceWorkerClient(
                        object : ServiceWorkerClient() {
                            override fun shouldInterceptRequest(request: WebResourceRequest): WebResourceResponse? {
                                val policies = activePolicies[profileName]?.values?.toList().orEmpty()
                                val allowed = policies.isNotEmpty() && policies.all { policy ->
                                    runCatching { policy.validate(request.url.toString()) }.isSuccess
                                }
                                return if (allowed) null else blockedProviderBrowserResponse()
                            }
                        },
                    )
                } else {
                    controller.serviceWorkerWebSettings.blockNetworkLoads = true
                }
            }
            installedProfiles.add(profileName)
        }
    }
}

class AndroidProviderBrowserHostService(
    context: Context,
    private val policy: ProviderNetworkPolicy,
    private val providerProfileName: String,
    private val timeoutSeconds: Long = 15L,
    private val maxTextChars: Int = 64 * 1024,
) : ProviderBrowserHostService, AutoCloseable {

    private val context = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val activeCancellations = ConcurrentHashMap<String, () -> Unit>()
    private val closed = AtomicBoolean(false)
    private val operationLock = Mutex()
    private val closedSignal = CompletableDeferred<Unit>()

    init {
        require(providerProfileName.isNotBlank()) { "Provider browser profile must not be blank" }
        require(timeoutSeconds > 0L) { "Provider browser timeout must be positive" }
        require(maxTextChars > 0) { "Provider browser text limit must be positive" }
    }

    override suspend fun readText(
        url: String,
        cssSelector: String,
    ): String {
        check(Looper.myLooper() != Looper.getMainLooper()) {
            "Provider Browser Host Service must not block the Android main thread"
        }
        if (cssSelector.isBlank() || cssSelector.length > MAX_SELECTOR_CHARS) {
            throw ProviderHostServiceException("Provider browser selector is invalid")
        }

        if (closed.get()) {
            throw ProviderHostServiceException("Provider browser broker is closed")
        }
        val initialUrl = policy.validate(url, resolveAddress = false)
        val serviceWorkerPolicy = ProviderBrowserServiceWorkerPolicyRegistry.register(providerProfileName, policy)
        return try {
            withTimeoutOrNull(TimeUnit.SECONDS.toMillis(timeoutSeconds)) {
                coroutineScope {
                    val work = async {
                        operationLock.withLock {
                            browserSlots.withPermit {
                                if (closed.get()) {
                                    throw ProviderHostServiceException("Provider browser broker is closed")
                                }
                                val validatedUrl = policy.validate(initialUrl.toString())
                                if (closed.get()) {
                                    throw ProviderHostServiceException("Provider browser broker is closed")
                                }
                                readTextWithinDeadline(validatedUrl.toString(), cssSelector)
                            }
                        }
                    }
                    select {
                        closedSignal.onAwait {
                            work.cancel()
                            throw ProviderHostServiceException("Provider browser broker is closed")
                        }
                        work.onAwait { it }
                    }
                }
            } ?: throw ProviderHostServiceException("Provider browser operation timed out")
        } catch (error: CancellationException) {
            throw error
        } catch (error: ProviderHostServiceException) {
            throw error
        } catch (error: Exception) {
            throw ProviderHostServiceException("Provider browser operation failed", error)
        } finally {
            serviceWorkerPolicy.close()
        }
    }

    private suspend fun readTextWithinDeadline(
        initialUrl: String,
        cssSelector: String,
    ): String {
        val webView = AtomicReference<WebView?>(null)
        try {
            return awaitText(initialUrl, cssSelector, webView)
        } finally {
            // Keep admission until destruction completes on the owner thread,
            // including cancellation before the navigation has completed.
            withContext(NonCancellable + Dispatchers.Main.immediate) {
                destroyWebView(webView)
            }
        }
    }

    private fun destroyWebView(webView: AtomicReference<WebView?>) {
        webView.getAndSet(null)?.let { view ->
            runCatching { view.stopLoading() }
            runCatching { view.destroy() }
        }
    }

    private suspend fun awaitText(
        initialUrl: String,
        cssSelector: String,
        webView: AtomicReference<WebView?>,
    ): String = suspendCancellableCoroutine { continuation ->
        val operationId = UUID.randomUUID().toString()
        val finished = AtomicBoolean(false)

        fun complete(outcome: Result<String>) {
            if (!finished.compareAndSet(false, true)) return

            activeCancellations.remove(operationId)
            continuation.resumeWith(outcome)
        }

        activeCancellations[operationId] = {
            complete(
                Result.failure(
                    ProviderHostServiceException("Provider browser operation was cancelled"),
                ),
            )
        }
        continuation.invokeOnCancellation {
            activeCancellations.remove(operationId)?.invoke()
        }
        if (closed.get()) {
            activeCancellations.remove(operationId)?.invoke()
        }

        mainHandler.post {
            if (finished.get()) return@post
            try {
                if (!WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
                    throw ProviderHostServiceException("Provider browser requires WebView multi-profile support")
                }

                val view = WebView(context)
                webView.set(view)
                WebViewCompat.setProfile(view, providerProfileName)
                ProviderBrowserServiceWorkerPolicyRegistry.install(view, providerProfileName)
                configure(view)

                var navigationGeneration = 0L
                var completedGeneration = -1L
                val selector = JSONObject.quote(cssSelector)

                fun readWhenAvailable(generation: Long, pageUrl: String) {
                    if (finished.get() || generation != navigationGeneration) return
                    val currentUrl = view.url ?: return
                    if (currentUrl != pageUrl) {
                        runCatching { policy.validate(currentUrl, resolveAddress = false) }
                            .onSuccess { readWhenAvailable(generation, currentUrl) }
                            .onFailure { complete(Result.failure(it)) }
                        return
                    }
                    try {
                        view.evaluateJavascript(
                            """
                            (() => {
                              let node;
                              try {
                                node = document.querySelector($selector);
                              } catch (_) {
                                return {kind: 'invalid'};
                              }
                              if (!node) return {kind: 'missing'};
                              const text = node.textContent;
                              if (text === null) return {kind: 'missing'};
                              if (text.length > $maxTextChars) return {kind: 'oversized'};
                              const type = (node.getAttribute('type') || '').toLowerCase().trim();
                              if (node.tagName === 'SCRIPT' &&
                                  (type === 'application/json' || type === 'application/ld+json')) {
                                try {
                                  JSON.parse(text);
                                } catch (_) {
                                  return {kind: 'missing'};
                                }
                              }
                              return {kind: 'text', text: text};
                            })()
                            """.trimIndent(),
                        ) { raw ->
                            if (finished.get() || generation != navigationGeneration) {
                                return@evaluateJavascript
                            }
                            val currentResultUrl = view.url ?: return@evaluateJavascript
                            if (currentResultUrl != pageUrl) {
                                runCatching { policy.validate(currentResultUrl, resolveAddress = false) }
                                    .onSuccess { readWhenAvailable(generation, currentResultUrl) }
                                    .onFailure { complete(Result.failure(it)) }
                                return@evaluateJavascript
                            }
                            runCatching { decodeJavascriptText(raw) }
                                .onSuccess { text ->
                                    if (text != null) {
                                        complete(Result.success(text))
                                    } else {
                                        mainHandler.postDelayed(
                                            { readWhenAvailable(generation, pageUrl) },
                                            DOM_POLL_INTERVAL_MS,
                                        )
                                    }
                                }
                                .onFailure { complete(Result.failure(it)) }
                        }
                    } catch (error: Exception) {
                        complete(Result.failure(error))
                    }
                }

                view.webViewClient = object : WebViewClient() {
                    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                        navigationGeneration++
                        if (finished.get()) return
                        if (url == null) {
                            complete(Result.failure(ProviderHostServiceException("Provider browser navigation failed")))
                            return
                        }
                        runCatching { policy.validate(url, resolveAddress = false) }
                            .onFailure { error ->
                                runCatching { view?.stopLoading() }
                                complete(Result.failure(error))
                            }
                    }

                    override fun shouldOverrideUrlLoading(
                        view: WebView?,
                        request: WebResourceRequest?,
                    ): Boolean {
                        if (request == null || !request.isForMainFrame) return false
                        return runCatching {
                            policy.validate(request.url.toString(), resolveAddress = false)
                            false
                        }.getOrElse { error ->
                            complete(Result.failure(error))
                            true
                        }
                    }

                    override fun shouldInterceptRequest(
                        view: WebView?,
                        request: WebResourceRequest?,
                    ): WebResourceResponse? {
                        if (request == null) return null
                        if (finished.get()) return blockedResponse()
                        return runCatching {
                            policy.validate(request.url.toString())
                            null
                        }.getOrElse { error ->
                            if (request.isForMainFrame) {
                                complete(Result.failure(error))
                            }
                            blockedResponse()
                        }
                    }

                    override fun onReceivedHttpError(
                        view: WebView?,
                        request: WebResourceRequest?,
                        errorResponse: WebResourceResponse?,
                    ) {
                        if (request?.isForMainFrame != true || errorResponse == null) return
                        val failure = classifyProviderBrowserMainFrameHttpFailure(
                            errorResponse.statusCode,
                            errorResponse.responseHeaders.orEmpty(),
                        ) ?: return
                        val reason = if (failure == ProviderBrowserFailure.UPSTREAM_CHALLENGE) {
                            "Provider browser upstream challenge"
                        } else {
                            "Provider browser HTTP response rejected"
                        }
                        complete(
                            Result.failure(
                                ProviderHostServiceException(
                                    reason,
                                    ProviderBrowserHttpStatus(errorResponse.statusCode),
                                ),
                            ),
                        )
                    }

                    override fun onPageFinished(
                        view: WebView?,
                        url: String?,
                    ) {
                        if (finished.get() || view == null || url == null) return
                        runCatching {
                            policy.validate(url, resolveAddress = false)
                        }.onFailure { error ->
                            complete(Result.failure(error))
                            return
                        }

                        if (view.url != url || completedGeneration == navigationGeneration) return
                        completedGeneration = navigationGeneration
                        readWhenAvailable(navigationGeneration, url)
                    }

                    override fun onReceivedError(
                        view: WebView?,
                        request: WebResourceRequest?,
                        error: WebResourceError?,
                    ) {
                        if (request?.isForMainFrame == true) {
                            complete(
                                Result.failure(
                                    ProviderHostServiceException("Provider browser navigation failed"),
                                ),
                            )
                        }
                    }

                    override fun onReceivedSslError(
                        view: WebView?,
                        handler: SslErrorHandler?,
                        error: SslError?,
                    ) {
                        handler?.cancel()
                        complete(
                            Result.failure(
                                ProviderHostServiceException("Provider browser TLS validation failed"),
                            ),
                        )
                    }

                    override fun onRenderProcessGone(
                        view: WebView?,
                        detail: RenderProcessGoneDetail?,
                    ): Boolean {
                        complete(
                            Result.failure(
                                ProviderHostServiceException("Provider browser renderer exited"),
                            ),
                        )
                        destroyWebView(webView)
                        return true
                    }
                }

                if (!finished.get()) view.loadUrl(initialUrl)
            } catch (error: Throwable) {
                complete(Result.failure(error))
            }
        }
    }

    override fun close() {
        closed.set(true)
        closedSignal.complete(Unit)
        activeCancellations.values.toList().forEach { cancel ->
            cancel()
        }
        activeCancellations.clear()
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configure(webView: WebView) {
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
        }
    }

    private fun blockedResponse(): WebResourceResponse = blockedProviderBrowserResponse()

    private fun decodeJavascriptText(rawValue: String): String? {
        val value = try {
            JSONTokener(rawValue).nextValue() as? JSONObject
        } catch (error: Exception) {
            throw ProviderHostServiceException("Provider browser result could not be decoded", error)
        } ?: throw ProviderHostServiceException("Provider browser result is not an object")

        return when (value.optString("kind")) {
            "missing" -> null
            "invalid" -> throw ProviderHostServiceException("Provider browser selector is invalid")
            "oversized" -> throw ProviderHostServiceException("Provider browser result exceeds the text limit")
            "text" -> {
                val text = value.opt("text") as? String
                    ?: throw ProviderHostServiceException("Provider browser result is not text")
                if (text.length > maxTextChars) {
                    throw ProviderHostServiceException("Provider browser result exceeds the text limit")
                }
                text
            }
            else -> throw ProviderHostServiceException("Provider browser result is invalid")
        }
    }

    private companion object {
        const val MAX_SELECTOR_CHARS = 2 * 1024
        const val DOM_POLL_INTERVAL_MS = 150L

        // Shared across brokers in this Host process; no WebView is shared across invocations.
        val browserSlots = Semaphore(2)
    }
}
