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
import okhttp3.OkHttpClient
import okhttp3.Request
import tachiyomi.core.provider.runtime.CachedMangaFireV2MaterialSource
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
 */
class AndroidMangaFireV2MaterialSource(
    context: Context,
    private val client: OkHttpClient,
    private val userAgent: () -> String,
    homepageLoader: (suspend () -> String?)? = null,
    keyExtractor: (suspend (scriptUrl: String, userAgent: String) -> String?)? = null,
    clockMs: () -> Long = { System.currentTimeMillis() },
    validityWindowMs: Long = CachedMangaFireV2MaterialSource.DEFAULT_VALIDITY_WINDOW_MS,
) : MangaFireV2MaterialSource {

    private val context = context.applicationContext
    private val homepageLoader = homepageLoader ?: { fetchHomepage() }
    private val keyExtractor = keyExtractor ?: { scriptUrl, agent -> extractKeys(scriptUrl, agent) }
    private val cached = CachedMangaFireV2MaterialSource(
        loader = { loadMaterial() },
        clockMs = clockMs,
        validityWindowMs = validityWindowMs,
    )

    override suspend fun current(): MangaFireV2SessionMaterial? = cached.current()

    override suspend fun refreshAfterRetirement(): MangaFireV2SessionMaterial? =
        cached.refreshAfterRetirement()

    private suspend fun loadMaterial(): MangaFireV2SessionMaterial? {
        val home = homepageLoader() ?: return null
        val scriptUrl = MangaFireV2SiteMaterialParser.scriptUrl(home) ?: return null
        val payload = keyExtractor(scriptUrl, userAgent().trim()) ?: return null
        return MangaFireV2SiteMaterialParser.material(payload)
    }

    private suspend fun fetchHomepage(): String? = withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(HOME_URL)
            .header("Accept", DOCUMENT_ACCEPT)
            .header("User-Agent", userAgent().trim())
            .get()
            .build()
        val call = client.newCall(request)
        try {
            call.execute().use { response ->
                if (!response.isSuccessful) return@withContext null
                response.body?.string()?.takeIf { it.isNotBlank() && it.length <= MAX_HOME_CHARS }
            }
        } catch (error: CancellationException) {
            call.cancel()
            throw error
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun extractKeys(scriptUrl: String, agent: String): String? {
        val html = MangaFireV2SiteMaterialParser.keysPage(scriptUrl)
        return withTimeoutOrNull(EXTRACT_TIMEOUT_MS) {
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
                        view.loadDataWithBaseURL(HOME_URL, html, "text/html", "utf-8", HOME_URL)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        complete(null)
                    }
                }
            }
        }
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
                val bytes = response.body?.bytes() ?: ByteArray(0)
                val contentType = response.body?.contentType()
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

    private companion object {
        const val HOME_URL = "https://mangafire.to/"
        const val DOCUMENT_ACCEPT =
            "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8"
        const val MAX_HOME_CHARS = 512 * 1024
        const val MAX_PAYLOAD_CHARS = 4 * 1024
        const val EXTRACT_TIMEOUT_MS = 20_000L
    }
}
