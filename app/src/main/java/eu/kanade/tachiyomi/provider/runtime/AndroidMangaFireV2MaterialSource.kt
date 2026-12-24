package eu.kanade.tachiyomi.provider.runtime

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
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
import tachiyomi.core.provider.runtime.MangaFireV2MaterialDiagnostic
import tachiyomi.core.provider.runtime.MangaFireV2MaterialSource
import tachiyomi.core.provider.runtime.MangaFireV2SessionMaterial
import tachiyomi.core.provider.runtime.MangaFireV2SiteMaterialParser
import java.io.ByteArrayInputStream
import java.net.InetAddress
import java.net.URI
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
            fail(source, MangaFireV2MaterialDiagnostic.Stage.SCRIPT, failure, started)
            return null
        }
        emit(
            MangaFireV2MaterialDiagnostic.Phase.STARTED,
            MangaFireV2MaterialDiagnostic.Stage.KEYS,
            durationMs(started),
            source,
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
            val failure = lastExtractFailure.get() ?: MangaFireV2MaterialDiagnostic.Failure.KEY_EXTRACT_FAILED
            fail(source, MangaFireV2MaterialDiagnostic.Stage.KEYS, failure, started)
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
        )
        return material
    }

    private val lastHomepageFailure = AtomicReference<MangaFireV2MaterialDiagnostic.Failure?>(null)
    private val lastExtractFailure = AtomicReference<MangaFireV2MaterialDiagnostic.Failure?>(null)
    private val loadCount = java.util.concurrent.atomic.AtomicInteger(0)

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
        val html = MangaFireV2SiteMaterialParser.keysPage(scriptUrl)
        val payload = withTimeoutOrNull(EXTRACT_TIMEOUT_MS) {
            suspendCancellableCoroutine { continuation ->
                val finished = AtomicBoolean(false)
                val webView = AtomicReference<WebView?>(null)
                val mainHandler = Handler(Looper.getMainLooper())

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

                continuation.invokeOnCancellation {
                    complete(null)
                }

                mainHandler.post {
                    if (finished.get()) return@post
                    try {
                        val view = WebView(context)
                        webView.set(view)
                        view.settings.apply {
                            javaScriptEnabled = true
                            domStorageEnabled = true
                            allowFileAccess = false
                            allowContentAccess = false
                            if (agent.isNotEmpty()) userAgentString = agent
                        }
                        view.addJavascriptInterface(
                            object {
                                @JavascriptInterface
                                fun postMessage(payload: String?) {
                                    complete(payload?.takeIf { it.length <= MAX_PAYLOAD_CHARS })
                                }
                            },
                            "bridge",
                        )
                        view.webViewClient = object : WebViewClient() {
                            override fun shouldInterceptRequest(
                                view: WebView?,
                                request: WebResourceRequest?,
                            ): WebResourceResponse? {
                                val target = request ?: return blocked()
                                if (target.isForMainFrame) return null
                                return proxy(target) ?: blocked()
                            }
                        }
                        // Keiyoushi loads this page with the site origin so the module import runs.
                        view.loadDataWithBaseURL(HOME_URL, html, "text/html", "utf-8", HOME_URL)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        complete(null)
                    }
                }
            }
        }
        if (payload == null) {
            lastExtractFailure.set(MangaFireV2MaterialDiagnostic.Failure.KEY_EXTRACT_TIMEOUT)
        }
        return payload
    }

    private fun proxy(request: WebResourceRequest): WebResourceResponse? {
        val url = request.url?.toString() ?: return null
        if (!isPublicHttps(url)) return null
        return runCatching {
            val proxied = Request.Builder()
                .url(url)
                .get()
                .apply {
                    request.requestHeaders.forEach { (name, value) ->
                        if (!name.equals("Accept-Encoding", ignoreCase = true)) {
                            header(name, value)
                        }
                    }
                }
                .build()
            client.newCall(proxied).execute().use { response ->
                val bytes = response.body.bytes()
                val contentType = response.body.contentType()
                WebResourceResponse(
                    contentType?.let { "${it.type}/${it.subtype}" } ?: "application/javascript",
                    contentType?.charset()?.name() ?: "utf-8",
                    response.code,
                    response.message.ifBlank { "OK" },
                    response.headers.names().associateWith { name -> response.header(name).orEmpty() },
                    ByteArrayInputStream(bytes),
                )
            }
        }.getOrNull()
    }

    private fun isPublicHttps(url: String): Boolean {
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        if (uri.scheme != "https" || uri.host.isNullOrBlank() || uri.userInfo != null) return false
        val addresses = runCatching { InetAddress.getAllByName(uri.host) }.getOrNull() ?: return false
        return addresses.isNotEmpty() && addresses.none { address ->
            address.isAnyLocalAddress ||
                address.isLoopbackAddress ||
                address.isLinkLocalAddress ||
                address.isSiteLocalAddress ||
                address.isMulticastAddress
        }
    }

    private fun blocked(): WebResourceResponse =
        WebResourceResponse(
            "text/plain",
            "utf-8",
            403,
            "Blocked by Host network policy",
            emptyMap(),
            ByteArrayInputStream(ByteArray(0)),
        )

    private fun fail(
        source: MangaFireV2MaterialDiagnostic.Source,
        stage: MangaFireV2MaterialDiagnostic.Stage,
        failure: MangaFireV2MaterialDiagnostic.Failure,
        startedNanos: Long,
    ) {
        emit(MangaFireV2MaterialDiagnostic.Phase.FAILED, stage, durationMs(startedNanos), source, failure)
    }

    private fun emit(
        phase: MangaFireV2MaterialDiagnostic.Phase,
        stage: MangaFireV2MaterialDiagnostic.Stage,
        durationMs: Long,
        source: MangaFireV2MaterialDiagnostic.Source = acquisitionSource.get(),
        failure: MangaFireV2MaterialDiagnostic.Failure? = null,
    ) {
        runCatching {
            diagnosticSink(
                MangaFireV2MaterialDiagnostic(
                    phase = phase,
                    source = source,
                    stage = stage,
                    failure = failure,
                    durationMs = durationMs.coerceAtLeast(0),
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
        const val EXTRACT_TIMEOUT_MS = 20_000L
    }
}
