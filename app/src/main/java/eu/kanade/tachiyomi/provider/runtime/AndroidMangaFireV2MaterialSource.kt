package eu.kanade.tachiyomi.provider.runtime

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.annotation.Keep
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import tachiyomi.core.provider.runtime.CachedMangaFireV2MaterialSource
import tachiyomi.core.provider.runtime.MangaFireV2KeyHook
import tachiyomi.core.provider.runtime.MangaFireV2MaterialDiagnostic
import tachiyomi.core.provider.runtime.MangaFireV2MaterialSource
import tachiyomi.core.provider.runtime.MangaFireV2SessionMaterial
import tachiyomi.core.provider.runtime.MangaFireV2SiteMaterialParser
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

/**
 * Obtains MangaFire v2 prefix, HMAC signing key and AES-GCM response key from
 * the live site, matching Keiyoushi VrfSigner.readKeys. No key is hardcoded.
 * Acquisition is prefetched outside the provider request deadline.
 */
class AndroidMangaFireV2MaterialSource(
    context: Context,
    private val client: OkHttpClient,
    private val userAgent: () -> String,
    private val cookieJar: CookieJar? = null,
    homepageLoader: (suspend () -> String?)? = null,
    keyExtractor: (suspend (scriptUrl: String, userAgent: String) -> String?)? = null,
    clockMs: () -> Long = { System.currentTimeMillis() },
    validityWindowMs: Long = CachedMangaFireV2MaterialSource.DEFAULT_VALIDITY_WINDOW_MS,
    private val diagnosticSink: (MangaFireV2MaterialDiagnostic) -> Unit = {},
) : MangaFireV2MaterialSource {

    private val context = context.applicationContext
    private val injectedHomepage = homepageLoader
    private val injectedExtractor = keyExtractor
    private val homepageLoader = homepageLoader ?: { fetchHomepage() }
    private val keyExtractor = keyExtractor ?: { scriptUrl, agent -> extractKeys(scriptUrl, agent) }
    private val cached = CachedMangaFireV2MaterialSource(
        loader = { loadMaterial(MangaFireV2MaterialDiagnostic.Source.REQUEST) },
        clockMs = clockMs,
        validityWindowMs = validityWindowMs,
    )
    private val acquisitionSource = AtomicReference(MangaFireV2MaterialDiagnostic.Source.REQUEST)

    init {
        if (injectedHomepage == null && injectedExtractor == null) {
            prefetch()
        }
    }

    override fun prefetch() {
        acquisitionSource.set(MangaFireV2MaterialDiagnostic.Source.PREFETCH)
        cached.prefetch()
    }

    override suspend fun current(): MangaFireV2SessionMaterial? {
        acquisitionSource.compareAndSet(
            MangaFireV2MaterialDiagnostic.Source.PREFETCH,
            MangaFireV2MaterialDiagnostic.Source.REQUEST,
        )
        val started = System.nanoTime()
        val loadsBefore = loadCount.get()
        val material = cached.current()
        if (material != null && loadCount.get() == loadsBefore) {
            emit(
                MangaFireV2MaterialDiagnostic.Phase.SUCCEEDED,
                MangaFireV2MaterialDiagnostic.Stage.CACHE,
                durationMs(started),
            )
        }
        return material
    }

    override suspend fun refreshAfterRetirement(): MangaFireV2SessionMaterial? {
        acquisitionSource.set(MangaFireV2MaterialDiagnostic.Source.RETIREMENT)
        return cached.refreshAfterRetirement()
    }

    override fun accessHeaders(): Map<String, String> {
        val agent = userAgent().trim()
        val cookies = cookieJar?.loadForRequest(HOME_URL.toHttpUrl()).orEmpty()
            .joinToString("; ") { cookie -> "${cookie.name}=${cookie.value}" }
        return buildMap {
            put("Accept", "application/json")
            if (agent.isNotEmpty()) put("User-Agent", agent)
            if (cookies.isNotEmpty()) put("Cookie", cookies)
        }
    }

    private suspend fun loadMaterial(
        fallbackSource: MangaFireV2MaterialDiagnostic.Source,
    ): MangaFireV2SessionMaterial? {
        val source = acquisitionSource.get() ?: fallbackSource
        loadCount.incrementAndGet()
        val started = System.nanoTime()
        emit(MangaFireV2MaterialDiagnostic.Phase.STARTED, MangaFireV2MaterialDiagnostic.Stage.HOMEPAGE, 0, source)
        val home = try {
            homepageLoader()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            fail(
                source,
                MangaFireV2MaterialDiagnostic.Stage.HOMEPAGE,
                MangaFireV2MaterialDiagnostic.Failure.HOMEPAGE_FAILED,
                started,
            )
            return null
        }
        if (home == null) {
            val failure = lastHomepageFailure.get() ?: MangaFireV2MaterialDiagnostic.Failure.HOMEPAGE_FAILED
            fail(source, MangaFireV2MaterialDiagnostic.Stage.HOMEPAGE, failure, started)
            return null
        }
        val scriptUrl = MangaFireV2SiteMaterialParser.scriptUrl(home)
        if (scriptUrl == null) {
            val failure = if (home.contains("Just a moment", ignoreCase = true) || home.contains("cf-mitigated")) {
                MangaFireV2MaterialDiagnostic.Failure.HOMEPAGE_CHALLENGE
            } else {
                MangaFireV2MaterialDiagnostic.Failure.SCRIPT_MISSING
            }
            fail(
                source,
                MangaFireV2MaterialDiagnostic.Stage.SCRIPT,
                failure,
                started,
                scriptFound = false,
            )
            return null
        }
        emit(
            MangaFireV2MaterialDiagnostic.Phase.STARTED,
            MangaFireV2MaterialDiagnostic.Stage.SCRIPT,
            durationMs(started),
            source,
            scriptFound = true,
        )
        val probe = if (injectedExtractor == null) probeScript(scriptUrl) else ScriptProbe(200, 1)
        val scriptDownloaded = probe.status in 200..299 && probe.bytes > 0L
        emit(
            if (scriptDownloaded) {
                MangaFireV2MaterialDiagnostic.Phase.SUCCEEDED
            } else {
                MangaFireV2MaterialDiagnostic.Phase.FAILED
            },
            MangaFireV2MaterialDiagnostic.Stage.SCRIPT,
            durationMs(started),
            source,
            if (scriptDownloaded) null else MangaFireV2MaterialDiagnostic.Failure.SCRIPT_DOWNLOAD_FAILED,
            scriptFound = true,
            scriptStatus = probe.status,
            scriptBytes = probe.bytes,
        )
        emit(
            MangaFireV2MaterialDiagnostic.Phase.STARTED,
            MangaFireV2MaterialDiagnostic.Stage.KEYS,
            durationMs(started),
            source,
            scriptFound = true,
            scriptStatus = probe.status,
            scriptBytes = probe.bytes,
        )
        val payload = try {
            keyExtractor(scriptUrl, userAgent().trim())
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            fail(
                source,
                MangaFireV2MaterialDiagnostic.Stage.KEYS,
                MangaFireV2MaterialDiagnostic.Failure.KEY_EXTRACT_FAILED,
                started,
            )
            return null
        }
        if (payload == null) {
            val snapshot = lastExtractSnapshot.get()
            val failure = lastExtractFailure.get() ?: MangaFireV2MaterialDiagnostic.Failure.KEY_EXTRACT_FAILED
            fail(
                source,
                MangaFireV2MaterialDiagnostic.Stage.KEYS,
                failure,
                started,
                scriptFound = true,
                scriptStatus = probe.status,
                scriptBytes = probe.bytes,
                pageFinished = snapshot?.pageFinished,
                importKeyCalls = snapshot?.calls,
                bridgeReceived = snapshot?.bridgeReceived,
                bridgeFn = snapshot?.bridgeFn,
                jsError = snapshot?.jsError,
                strategy = snapshot?.strategy,
                subtle = snapshot?.subtle,
                hmac = snapshot?.hmac,
                aes = snapshot?.aes,
                prefix = snapshot?.prefix,
                trigger = snapshot?.trigger,
                scriptFrom = snapshot?.scriptFrom,
            )
            return null
        }
        val material = MangaFireV2SiteMaterialParser.material(payload)
        if (material == null) {
            fail(
                source,
                MangaFireV2MaterialDiagnostic.Stage.KEYS,
                MangaFireV2MaterialDiagnostic.Failure.KEY_PARSE_FAILED,
                started,
            )
            return null
        }
        emit(
            MangaFireV2MaterialDiagnostic.Phase.SUCCEEDED,
            MangaFireV2MaterialDiagnostic.Stage.KEYS,
            durationMs(started),
            source,
            scriptFound = true,
            scriptStatus = probe.status,
            scriptBytes = probe.bytes,
            pageFinished = lastExtractSnapshot.get()?.pageFinished,
            importKeyCalls = lastExtractSnapshot.get()?.calls,
            bridgeReceived = true,
            bridgeFn = lastExtractSnapshot.get()?.bridgeFn,
            jsError = lastExtractSnapshot.get()?.jsError,
            strategy = lastExtractSnapshot.get()?.strategy,
            subtle = lastExtractSnapshot.get()?.subtle,
            hmac = true,
            aes = true,
            prefix = true,
            trigger = lastExtractSnapshot.get()?.trigger,
            scriptFrom = lastExtractSnapshot.get()?.scriptFrom,
        )
        return material
    }

    private val lastHomepageFailure = AtomicReference<MangaFireV2MaterialDiagnostic.Failure?>(null)
    private val lastExtractFailure = AtomicReference<MangaFireV2MaterialDiagnostic.Failure?>(null)
    private val lastExtractSnapshot = AtomicReference<ExtractSnapshot?>(null)
    private val loadCount = java.util.concurrent.atomic.AtomicInteger(0)

    private data class ScriptProbe(val status: Int, val bytes: Long)

    private data class ExtractSnapshot(
        val pageFinished: Boolean,
        val calls: Int,
        val bridgeReceived: Boolean,
        val bridgeFn: Boolean,
        val jsError: MangaFireV2MaterialDiagnostic.JsError,
        val strategy: MangaFireV2MaterialDiagnostic.Strategy,
        val subtle: Boolean,
        val hmac: Boolean,
        val aes: Boolean,
        val prefix: Boolean,
        val trigger: MangaFireV2MaterialDiagnostic.Trigger?,
        val scriptFrom: MangaFireV2MaterialDiagnostic.ScriptFrom?,
    )

    private suspend fun probeScript(scriptUrl: String): ScriptProbe = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(scriptUrl)
            .header("Accept", "application/javascript,*/*;q=0.8")
            .header("User-Agent", userAgent().trim())
            .get()
            .build()
        runCatching {
            client.newCall(request).execute().use { response ->
                val bytes = response.body.bytes().size.toLong()
                ScriptProbe(response.code, bytes)
            }
        }.getOrDefault(ScriptProbe(0, 0))
    }

    private suspend fun fetchHomepage(): String? = withContext(Dispatchers.IO) {
        lastHomepageFailure.set(null)
        val request = Request.Builder()
            .url(HOME_URL)
            .header("Accept", DOCUMENT_ACCEPT)
            .header("User-Agent", userAgent().trim())
            .get()
            .build()
        val call = client.newCall(request)
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    lastHomepageFailure.set(
                        if (response.header("cf-mitigated") == "challenge") {
                            MangaFireV2MaterialDiagnostic.Failure.HOMEPAGE_CHALLENGE
                        } else {
                            MangaFireV2MaterialDiagnostic.Failure.HOMEPAGE_HTTP
                        },
                    )
                    return@withContext null
                }
                response.body.string().takeIf { it.isNotBlank() && it.length <= MAX_HOME_CHARS }
            }
        } catch (error: CancellationException) {
            call.cancel()
            throw error
        } catch (_: Exception) {
            lastHomepageFailure.set(MangaFireV2MaterialDiagnostic.Failure.HOMEPAGE_FAILED)
            null
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun extractKeys(scriptUrl: String, agent: String): String? {
        lastExtractFailure.set(null)
        lastExtractSnapshot.set(null)
        val payload = withTimeoutOrNull(EXTRACT_TIMEOUT_MS) {
            suspendCancellableCoroutine { continuation ->
                val finished = AtomicBoolean(false)
                val webView = AtomicReference<WebView?>(null)
                val pageFinished = AtomicBoolean(false)
                val bridgeReceived = AtomicBoolean(false)
                val triggered = AtomicBoolean(false)
                val jsError = AtomicReference(MangaFireV2MaterialDiagnostic.JsError.NONE)
                val strategy = AtomicReference(MangaFireV2MaterialDiagnostic.Strategy.LIVE_PAGE)
                val triggerReason = AtomicReference<MangaFireV2MaterialDiagnostic.Trigger?>(null)
                val scriptFrom = AtomicReference<MangaFireV2MaterialDiagnostic.ScriptFrom?>(null)
                val mainHandler = Handler(Looper.getMainLooper())

                fun snapshot(status: KeyStatus?) = ExtractSnapshot(
                    pageFinished = pageFinished.get(),
                    calls = status?.calls ?: 0,
                    bridgeReceived = bridgeReceived.get(),
                    bridgeFn = status?.bridgeFn ?: false,
                    jsError = jsError.get(),
                    strategy = strategy.get(),
                    subtle = status?.subtle ?: false,
                    hmac = status?.hmac ?: false,
                    aes = status?.aes ?: false,
                    prefix = status?.prefix ?: false,
                    trigger = triggerReason.get() ?: status?.trigger,
                    scriptFrom = scriptFrom.get() ?: status?.scriptFrom,
                )

                fun complete(value: String?) {
                    if (!finished.compareAndSet(false, true)) return
                    mainHandler.post {
                        webView.getAndSet(null)?.let { view ->
                            runCatching { view.stopLoading() }
                            runCatching { view.destroy() }
                        }
                    }
                    if (continuation.isActive) continuation.resume(value)
                }

                continuation.invokeOnCancellation { complete(null) }

                fun poll(view: WebView) {
                    if (finished.get()) return
                    view.evaluateJavascript(MangaFireV2KeyHook.STATUS) { raw ->
                        if (finished.get()) return@evaluateJavascript
                        val status = parseKeyStatus(raw)
                        lastExtractSnapshot.set(snapshot(status))
                        if (status != null && status.hmac && status.aes && status.prefix && status.bridge) {
                            if (!status.bridgeFn) {
                                lastExtractFailure.set(
                                    MangaFireV2MaterialDiagnostic.Failure.BRIDGE_MISSING,
                                )
                                complete(null)
                                return@evaluateJavascript
                            }
                            view.evaluateJavascript(MangaFireV2KeyHook.PUBLISH) { published ->
                                if (finished.get()) return@evaluateJavascript
                                when (unquoteStatus(published)) {
                                    "BRIDGE_MISSING" -> {
                                        lastExtractFailure.set(
                                            MangaFireV2MaterialDiagnostic.Failure.BRIDGE_MISSING,
                                        )
                                        complete(null)
                                    }
                                    "BRIDGE_CALL_FAILED" -> {
                                        lastExtractFailure.set(
                                            MangaFireV2MaterialDiagnostic.Failure.BRIDGE_CALL_FAILED,
                                        )
                                        complete(null)
                                    }
                                }
                            }
                        } else if (pageFinished.get() && triggered.compareAndSet(false, true)) {
                            strategy.set(MangaFireV2MaterialDiagnostic.Strategy.MODULE_TRIGGER)
                            // evaluateJavascript does not await the async trigger. The poll reads
                            // the reason the trigger stores on the page state.
                            view.evaluateJavascript(MangaFireV2KeyHook.trigger(scriptUrl), null)
                        }
                        when (status?.trigger) {
                            MangaFireV2MaterialDiagnostic.Trigger.NO_SCRIPT -> {
                                lastExtractFailure.set(MangaFireV2MaterialDiagnostic.Failure.TRIGGER_NO_SCRIPT)
                                complete(null)
                            }
                            MangaFireV2MaterialDiagnostic.Trigger.NO_SIGN_EXPORT -> {
                                lastExtractFailure.set(
                                    MangaFireV2MaterialDiagnostic.Failure.TRIGGER_NO_SIGN_EXPORT,
                                )
                                complete(null)
                            }
                            MangaFireV2MaterialDiagnostic.Trigger.SIGN_FAILED -> {
                                lastExtractFailure.set(MangaFireV2MaterialDiagnostic.Failure.TRIGGER_SIGN_FAILED)
                                complete(null)
                            }
                            else -> Unit
                        }
                        if (!finished.get()) mainHandler.postDelayed({ poll(view) }, POLL_MS)
                    }
                }

                mainHandler.post {
                    if (finished.get()) return@post
                    try {
                        android.webkit.CookieManager.getInstance().setAcceptCookie(true)
                        val view = WebView(context)
                        webView.set(view)
                        android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
                        view.settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            allowFileAccess = false
                            allowContentAccess = false
                            if (agent.isNotEmpty()) userAgentString = agent
                        }
                        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                            WebViewCompat.addDocumentStartJavaScript(
                                view,
                                MangaFireV2KeyHook.DOCUMENT_START,
                                setOf(HOME_ORIGIN),
                            )
                        }
                        view.addJavascriptInterface(
                            MangaFireV2KeyBridge { payload ->
                                bridgeReceived.set(true)
                                complete(payload?.takeIf { it.length <= MAX_PAYLOAD_CHARS })
                            },
                            "bridge",
                        )
                        view.webChromeClient = object : android.webkit.WebChromeClient() {
                            override fun onConsoleMessage(consoleMessage: android.webkit.ConsoleMessage?): Boolean {
                                val level = consoleMessage?.messageLevel()
                                if (level == android.webkit.ConsoleMessage.MessageLevel.ERROR) {
                                    jsError.set(classifyJsError(consoleMessage.message()))
                                }
                                return true
                            }
                        }
                        view.webViewClient = object : WebViewClient() {
                            override fun onPageStarted(
                                view: WebView?,
                                url: String?,
                                favicon: android.graphics.Bitmap?,
                            ) {
                                if (!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
                                    view?.evaluateJavascript(MangaFireV2KeyHook.DOCUMENT_START, null)
                                }
                            }

                            override fun onPageFinished(view: WebView?, url: String?) {
                                pageFinished.set(true)
                                runCatching { android.webkit.CookieManager.getInstance().flush() }
                                if (view != null) poll(view)
                            }

                            override fun onReceivedError(
                                view: WebView?,
                                request: WebResourceRequest?,
                                error: android.webkit.WebResourceError?,
                            ) {
                                if (request?.isForMainFrame == true) {
                                    jsError.compareAndSet(
                                        MangaFireV2MaterialDiagnostic.JsError.NONE,
                                        MangaFireV2MaterialDiagnostic.JsError.OTHER,
                                    )
                                }
                            }
                        }
                        // The real HTTPS page is a secure context, so crypto.subtle exists.
                        // loadDataWithBaseURL is not used: a data document can hide SubtleCrypto.
                        view.loadUrl(HOME_URL)
                        mainHandler.postDelayed({ webView.get()?.let(::poll) }, POLL_MS)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        complete(null)
                    }
                }
            }
        }
        if (payload == null) {
            val snapshot = lastExtractSnapshot.get()
            if (lastExtractFailure.get() == null) {
                lastExtractFailure.set(
                    when {
                        snapshot == null || !snapshot.pageFinished ->
                            MangaFireV2MaterialDiagnostic.Failure.WEBVIEW_FAILED
                        !snapshot.subtle -> MangaFireV2MaterialDiagnostic.Failure.SUBTLE_UNAVAILABLE
                        snapshot.calls <= 0 -> MangaFireV2MaterialDiagnostic.Failure.IMPORT_KEY_NOT_CALLED
                        snapshot.trigger == MangaFireV2MaterialDiagnostic.Trigger.NO_SCRIPT ->
                            MangaFireV2MaterialDiagnostic.Failure.TRIGGER_NO_SCRIPT
                        snapshot.trigger == MangaFireV2MaterialDiagnostic.Trigger.NO_SIGN_EXPORT ->
                            MangaFireV2MaterialDiagnostic.Failure.TRIGGER_NO_SIGN_EXPORT
                        snapshot.trigger == MangaFireV2MaterialDiagnostic.Trigger.SIGN_FAILED ->
                            MangaFireV2MaterialDiagnostic.Failure.TRIGGER_SIGN_FAILED
                        snapshot.jsError == MangaFireV2MaterialDiagnostic.JsError.BRIDGE_MISSING ||
                            (
                                snapshot.bridgeReceived.not() && snapshot.bridgeFn.not() &&
                                    snapshot.hmac && snapshot.aes && snapshot.prefix
                                ) ->
                            MangaFireV2MaterialDiagnostic.Failure.BRIDGE_MISSING
                        !snapshot.bridgeReceived -> MangaFireV2MaterialDiagnostic.Failure.KEY_EXTRACT_TIMEOUT
                        else -> MangaFireV2MaterialDiagnostic.Failure.KEY_EXTRACT_TIMEOUT
                    },
                )
            }
        }
        return payload
    }

    private data class KeyStatus(
        val subtle: Boolean,
        val calls: Int,
        val hmac: Boolean,
        val aes: Boolean,
        val prefix: Boolean,
        val bridge: Boolean,
        val bridgeFn: Boolean,
        val trigger: MangaFireV2MaterialDiagnostic.Trigger?,
        val scriptFrom: MangaFireV2MaterialDiagnostic.ScriptFrom?,
    )

    private fun parseKeyStatus(raw: String?): KeyStatus? {
        val json = unquoteStatus(raw) ?: return null
        if (!json.startsWith("{")) return null
        fun flag(name: String) = json.contains("\"$name\":true")
        val calls = Regex("\"calls\":(\\d+)").find(json)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        return KeyStatus(
            flag("subtle"),
            calls,
            flag("hmac"),
            flag("aes"),
            flag("prefix"),
            flag("bridge"),
            flag("bridgeFn"),
            parseTrigger(jsonField(json, "trigger")),
            parseScriptFrom(jsonField(json, "scriptFrom")),
        )
    }

    private fun unquote(raw: String?): String? = unquoteStatus(raw)

    private fun unquoteStatus(raw: String?): String? {
        val text = raw?.trim() ?: return null
        if (text == "null") return null
        return text.removeSurrounding("\"").replace("\\\"", "\"")
    }

    private fun jsonField(json: String, name: String): String? =
        Regex("\"$name\":\"([A-Z_]+)\"").find(json)?.groupValues?.get(1)

    private fun parseTrigger(value: String?): MangaFireV2MaterialDiagnostic.Trigger? =
        value?.let { runCatching { MangaFireV2MaterialDiagnostic.Trigger.valueOf(it) }.getOrNull() }

    private fun parseScriptFrom(value: String?): MangaFireV2MaterialDiagnostic.ScriptFrom? =
        value?.let { runCatching { MangaFireV2MaterialDiagnostic.ScriptFrom.valueOf(it) }.getOrNull() }

    private fun classifyJsError(message: String?): MangaFireV2MaterialDiagnostic.JsError {
        val text = message.orEmpty()
        return when {
            text.contains("subtle", ignoreCase = true) ->
                MangaFireV2MaterialDiagnostic.JsError.SUBTLE_MISSING
            text.contains("import", ignoreCase = true) || text.contains("module", ignoreCase = true) ->
                MangaFireV2MaterialDiagnostic.JsError.MODULE_IMPORT
            text.contains("bridge", ignoreCase = true) ->
                MangaFireV2MaterialDiagnostic.JsError.BRIDGE_MISSING
            else -> MangaFireV2MaterialDiagnostic.JsError.OTHER
        }
    }

    private fun fail(
        source: MangaFireV2MaterialDiagnostic.Source,
        stage: MangaFireV2MaterialDiagnostic.Stage,
        failure: MangaFireV2MaterialDiagnostic.Failure,
        startedNanos: Long,
        scriptFound: Boolean? = null,
        scriptStatus: Int? = null,
        scriptBytes: Long? = null,
        pageFinished: Boolean? = null,
        importKeyCalls: Int? = null,
        bridgeReceived: Boolean? = null,
        bridgeFn: Boolean? = null,
        jsError: MangaFireV2MaterialDiagnostic.JsError? = null,
        strategy: MangaFireV2MaterialDiagnostic.Strategy? = null,
        subtle: Boolean? = null,
        hmac: Boolean? = null,
        aes: Boolean? = null,
        prefix: Boolean? = null,
        trigger: MangaFireV2MaterialDiagnostic.Trigger? = null,
        scriptFrom: MangaFireV2MaterialDiagnostic.ScriptFrom? = null,
    ) {
        emit(
            MangaFireV2MaterialDiagnostic.Phase.FAILED,
            stage,
            durationMs(startedNanos),
            source,
            failure,
            scriptFound,
            scriptStatus,
            scriptBytes,
            pageFinished,
            importKeyCalls,
            bridgeReceived,
            bridgeFn,
            jsError,
            strategy,
            subtle,
            hmac,
            aes,
            prefix,
            trigger,
            scriptFrom,
        )
    }

    private fun emit(
        phase: MangaFireV2MaterialDiagnostic.Phase,
        stage: MangaFireV2MaterialDiagnostic.Stage,
        durationMs: Long,
        source: MangaFireV2MaterialDiagnostic.Source = acquisitionSource.get(),
        failure: MangaFireV2MaterialDiagnostic.Failure? = null,
        scriptFound: Boolean? = null,
        scriptStatus: Int? = null,
        scriptBytes: Long? = null,
        pageFinished: Boolean? = null,
        importKeyCalls: Int? = null,
        bridgeReceived: Boolean? = null,
        bridgeFn: Boolean? = null,
        jsError: MangaFireV2MaterialDiagnostic.JsError? = null,
        strategy: MangaFireV2MaterialDiagnostic.Strategy? = null,
        subtle: Boolean? = null,
        hmac: Boolean? = null,
        aes: Boolean? = null,
        prefix: Boolean? = null,
        trigger: MangaFireV2MaterialDiagnostic.Trigger? = null,
        scriptFrom: MangaFireV2MaterialDiagnostic.ScriptFrom? = null,
    ) {
        runCatching {
            diagnosticSink(
                MangaFireV2MaterialDiagnostic(
                    phase = phase,
                    source = source,
                    stage = stage,
                    failure = failure,
                    durationMs = durationMs.coerceAtLeast(0),
                    scriptFound = scriptFound,
                    scriptStatus = scriptStatus,
                    scriptBytes = scriptBytes,
                    pageFinished = pageFinished,
                    importKeyCalls = importKeyCalls,
                    bridgeReceived = bridgeReceived,
                    bridgeFn = bridgeFn,
                    jsError = jsError,
                    strategy = strategy,
                    subtle = subtle,
                    hmac = hmac,
                    aes = aes,
                    prefix = prefix,
                    trigger = trigger,
                    scriptFrom = scriptFrom,
                ),
            )
        }
    }

    private fun durationMs(startedNanos: Long): Long =
        ((System.nanoTime() - startedNanos) / 1_000_000L).coerceAtLeast(0)

    private companion object {
        const val HOME_URL = "https://mangafire.to/"
        const val DOCUMENT_ACCEPT =
            "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"
        const val MAX_HOME_CHARS = 512 * 1024
        const val MAX_PAYLOAD_CHARS = 4 * 1024
        const val HOME_ORIGIN = "https://mangafire.to"
        const val EXTRACT_TIMEOUT_MS = 45_000L
        const val POLL_MS = 500L
    }
}

@Keep
internal class MangaFireV2KeyBridge(
    private val onPayload: (String?) -> Unit,
) {
    @Keep
    @JavascriptInterface
    fun postMessage(payload: String?) {
        onPayload(payload)
    }
}
