package eu.kanade.tachiyomi.provider.runtime

import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.loader.ProviderHttpPageLoader
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.core.provider.packageformat.ProviderPackageParser
import tachiyomi.core.provider.runtime.ProviderRuntimeInvocationRequest
import tachiyomi.core.provider.runtime.ProviderRuntimeLimitsDto
import tachiyomi.core.provider.runtime.ProviderRuntimeProtocol
import tachiyomi.domain.tsuzuki.reader.model.PreparedHttpPage
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Diagnostic only: private unbound receipt survives process restart, not canonical SQLite. */
@RunWith(AndroidJUnit4::class)
class CanonicalV2ExactDexReaderInstrumentedTest {
    @Test(timeout = 180_000L)
    fun collectExactRelease(): Unit = runBlocking {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        assertEquals("I_ACCEPT_EXACT_DEX_READER_DIAGNOSTIC", args.getString("canonicalV2DexFacetOptIn"))
        val context = instrument.targetContext
        assertEquals("app.tsuzuki.dev", context.packageName)
        assertTrue(
            Build.FINGERPRINT.contains("generic") ||
                Build.HARDWARE in setOf("ranchu", "goldfish") ||
                Build.PRODUCT.startsWith("sdk_gphone"),
        )
        val receipt = File(context.filesDir, RECEIPT)
        check(!receipt.exists())
        val packageBytes = instrument.context.assets.open("mangaall-fv30-ja-unsigned-research.zip").use {
            it.readBytes()
        }
        assertEquals(PACKAGE_DIGEST, digest(packageBytes))
        val manifest = ProviderPackageParser().parse(packageBytes).manifest
        assertEquals("app.tsuzuki.mangaall", manifest.id)
        assertEquals(11L, manifest.version.code)
        assertTrue(ORIGIN in requireNotNull(manifest.permissions.network).origins)

        val blocked = AtomicBoolean(false)
        val requests = AtomicInteger(0)
        val rejected = AtomicInteger(0)
        val lastStatus = AtomicInteger(0)
        val http = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .addInterceptor { chain ->
                val request = chain.request()
                val url = request.url
                val scoped = request.method == "GET" &&
                    url.scheme == "https" && url.host == "api.mangadex.org" && url.port == 443 &&
                    url.encodedPath == "/chapter" && url.queryParameter("manga") == WORK &&
                    url.queryParameterValues("translatedLanguage[]") == listOf("pt-br")
                if (!scoped || blocked.get() || requests.get() >= 4) {
                    rejected.incrementAndGet()
                    throw IOException("Exact metadata scope rejected")
                }
                requests.incrementAndGet()
                try {
                    chain.proceed(request).also {
                        lastStatus.set(it.code)
                        if (it.code != 200) blocked.set(true)
                    }
                } catch (error: IOException) {
                    blocked.set(true)
                    throw error
                }
            }
            .build()
        val root = File(context.cacheDir, "canonical-v2-exact-dex-facet").apply {
            deleteRecursively()
            mkdirs()
        }
        val client = ProviderRuntimeClient(
            context = context,
            hostInvocationFactory = ProviderHostInvocationFactory(
                context = context,
                storageRoot = root,
                baseHttpClient = http,
            ),
        )
        val ids = mutableSetOf<String>()
        val chapterOne = mutableSetOf<String>()
        val cursors = mutableSetOf<String>()
        var cursor: String? = null
        var terminal = false
        var outcome = "INCOMPLETE"
        try {
            for (page in 1..4) {
                val invocationId = "dex-facet:" + UUID.randomUUID()
                val policy = ProviderHostInvocationPolicy(
                    providerId = manifest.id,
                    invocationId = invocationId,
                    networkOrigins = setOf(ORIGIN),
                    maxHostOperations = 16,
                )
                val input = buildString {
                    append("""{"binding":{"providerId":"app.tsuzuki.mangaall","externalWorkId":"mangadex:""")
                    append(WORK)
                    append("""","facetId":"pt-br"}""")
                    cursor?.let {
                        append(""","cursor":""")
                        append(Json.encodeToString(kotlinx.serialization.serializer<String>(), it))
                    }
                    append("}")
                }
                val reply = client.invokePackage(
                    ProviderRuntimeInvocationRequest(
                        protocolVersion = ProviderRuntimeProtocol.VERSION,
                        invocationId = invocationId,
                        providerId = manifest.id,
                        artifactVersionCode = manifest.version.code,
                        capabilityId = "reading.chapters",
                        capabilityVersion = 1,
                        configurationFingerprint = "exact-dex-ptbr-metadata",
                        fileName = "main.js",
                        hostModules = policy.allowedHostModules(),
                        limits = ProviderRuntimeLimitsDto(
                            wallClockTimeoutMs = 30_000L,
                            jsExecutionTimeoutMs = 15_000L,
                        ),
                    ),
                    packageBytes,
                    input,
                    policy,
                )
                if (reply.failure != null || reply.value == null || blocked.get()) {
                    outcome = "SOURCE_FAILURE"
                    break
                }
                val body = Json.parseToJsonElement(requireNotNull(reply.value)).jsonObject
                for (entry in body.getValue("items").jsonArray) {
                    val item = entry.jsonObject
                    val id = item.getValue("providerChapterId").jsonPrimitive.content
                    check(DEX_ID.matches(id) && ids.add(id))
                    check(item.getValue("language").jsonPrimitive.content == "pt-br")
                    if (item["rawNumber"]?.jsonPrimitive?.content?.toDoubleOrNull() == 1.0) {
                        chapterOne += digest(id.encodeToByteArray())
                    }
                }
                cursor = body["nextCursor"]?.takeUnless { it == JsonNull }?.jsonPrimitive?.content
                if (cursor == null) {
                    terminal = true
                    outcome = if (chapterOne == setOf(RELEASE_DIGEST) && ids.size == 1) {
                        receipt.writeText(ids.single())
                        "EXACT_RELEASE_OBSERVED"
                    } else {
                        "RELEASE_MISMATCH"
                    }
                    break
                }
                check(cursors.add(requireNotNull(cursor)))
            }
        } finally {
            root.deleteRecursively()
            instrument.sendStatus(
                1,
                Bundle().apply {
                    putString(
                        "stream",
                        "EXACT_DEX_READER|phase=COLLECT|case=fv30a-10|facet=pt-br|outcome=$outcome" +
                            "|terminal=$terminal|observed=${ids.size}|chapterOne=${chapterOne.size}" +
                            "|expectedMatch=${RELEASE_DIGEST in chapterOne}|requests=${requests.get()}" +
                            "|rejected=${rejected.get()}|lastStatus=${lastStatus.get()}" +
                            "|pid=${Process.myPid()}|reader=NOT_EXECUTED|canonical=NOT_EXECUTED",
                    )
                },
            )
        }
        assertEquals("EXACT_RELEASE_OBSERVED", outcome)
        assertEquals(0, rejected.get())
        assertTrue(requests.get() in 1..4)
    }

    @Test(timeout = 180_000L)
    fun readRestoredExactRelease(): Unit = runBlocking {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        assertEquals("I_ACCEPT_EXACT_DEX_READER_DIAGNOSTIC", args.getString("canonicalV2DexFacetOptIn"))
        val context = instrument.targetContext
        assertEquals("app.tsuzuki.dev", context.packageName)
        assertTrue(
            Build.FINGERPRINT.contains("generic") ||
                Build.HARDWARE in setOf("ranchu", "goldfish") ||
                Build.PRODUCT.startsWith("sdk_gphone"),
        )
        val receipt = File(context.filesDir, RECEIPT)
        check(receipt.isFile && receipt.length() in 1L..128L)
        val release = receipt.readText()
        check(DEX_ID.matches(release) && digest(release.encodeToByteArray()) == RELEASE_DIGEST)
        val chapterId = release.substringAfter(':')
        val bytes = instrument.context.assets.open("mangaall-fv30-ja-unsigned-research.zip").use {
            it.readBytes()
        }
        assertEquals(PACKAGE_DIGEST, digest(bytes))
        val manifest = ProviderPackageParser().parse(bytes).manifest
        val blocked = AtomicBoolean(false)
        val requests = AtomicInteger(0)
        val rejected = AtomicInteger(0)
        val imageRequests = AtomicInteger(0)
        val lastStatus = AtomicInteger(0)
        val hostHttp = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .addInterceptor { chain ->
                val request = chain.request()
                val url = request.url
                val scoped = request.method == "GET" && url.scheme == "https" &&
                    url.host == "api.mangadex.org" && url.port == 443 &&
                    url.encodedPath in setOf("/chapter/$chapterId", "/at-home/server/$chapterId")
                if (!scoped || blocked.get() || requests.get() >= 2) {
                    rejected.incrementAndGet()
                    throw IOException("Exact release scope rejected")
                }
                requests.incrementAndGet()
                try {
                    chain.proceed(request).also {
                        lastStatus.set(it.code)
                        if (it.code != 200) blocked.set(true)
                    }
                } catch (error: IOException) {
                    blocked.set(true)
                    throw error
                }
            }
            .build()
        val root = File(context.cacheDir, "canonical-v2-exact-dex-reader").apply {
            deleteRecursively()
            mkdirs()
        }
        val runtime = ProviderRuntimeClient(
            context = context,
            hostInvocationFactory = ProviderHostInvocationFactory(
                context = context,
                storageRoot = root,
                baseHttpClient = hostHttp,
            ),
        )
        var outcome = "PAGE_PREPARATION_FAILED"
        var pageCount = 0
        try {
            val invocationId = "dex-reader:" + UUID.randomUUID()
            val policy = ProviderHostInvocationPolicy(
                providerId = manifest.id,
                invocationId = invocationId,
                networkOrigins = setOf(ORIGIN),
                maxHostOperations = 16,
            )
            val input = """{"binding":{"providerId":"app.tsuzuki.mangaall","externalWorkId":"mangadex:$WORK",""" +
                """"facetId":"pt-br"},"providerChapterId":"$release","diagnosticsVersion":2}"""
            val reply = runtime.invokePackage(
                ProviderRuntimeInvocationRequest(
                    protocolVersion = ProviderRuntimeProtocol.VERSION,
                    invocationId = invocationId,
                    providerId = manifest.id,
                    artifactVersionCode = manifest.version.code,
                    capabilityId = "reading.pages",
                    capabilityVersion = 1,
                    configurationFingerprint = "exact-dex-ptbr-reader",
                    fileName = "main.js",
                    hostModules = policy.allowedHostModules(),
                    limits = ProviderRuntimeLimitsDto(
                        wallClockTimeoutMs = 30_000L,
                        jsExecutionTimeoutMs = 15_000L,
                    ),
                ),
                bytes,
                input,
                policy,
            )
            if (reply.failure == null && reply.value != null && !blocked.get()) {
                val body = Json.parseToJsonElement(requireNotNull(reply.value)).jsonObject
                if (body["type"]?.jsonPrimitive?.content == "page_list") {
                    val pages = body.getValue("pages").jsonArray
                    pageCount = pages.size
                    check(pageCount in 1..5000)
                    val first = pages.first().jsonObject
                    val url = first.getValue("url").jsonPrimitive.content
                    val uri = java.net.URI(url)
                    val host = uri.host.orEmpty().lowercase()
                    check(
                        uri.scheme == "https" && uri.userInfo == null &&
                            uri.port in setOf(-1, 443) &&
                            (host.endsWith(".mangadex.network") || host == "uploads.mangadex.org"),
                    )
                    val headers = (first["headers"] as? kotlinx.serialization.json.JsonObject)
                        .orEmpty().mapValues { it.value.jsonPrimitive.content }
                    val pageRequest = PreparedHttpPage(
                        url = url,
                        headers = headers,
                        allowedOrigins = setOf("https://$host"),
                        allowLocalNetwork = false,
                    )
                    val exactUrl = okhttp3.Request.Builder().url(url).build().url
                    val imageHttp = OkHttpClient.Builder()
                        .retryOnConnectionFailure(false)
                        .followRedirects(false)
                        .followSslRedirects(false)
                        .addInterceptor { chain ->
                            val request = chain.request()
                            if (request.method != "GET" || request.url != exactUrl ||
                                blocked.get() || imageRequests.incrementAndGet() != 1
                            ) {
                                rejected.incrementAndGet()
                                throw IOException("Exact first-page scope rejected")
                            }
                            chain.proceed(request)
                        }
                        .build()
                    outcome = "FIRST_PAGE_LOAD_FAILED"
                    val loader = ProviderHttpPageLoader(
                        requests = listOf(pageRequest),
                        cacheRoot = root,
                        client = imageHttp,
                    )
                    try {
                        val page = loader.getPages().single()
                        loader.loadPage(page)
                        if (page.status == Page.State.Ready) {
                            outcome = "BITMAP_FAILED"
                            val stream = requireNotNull(page.stream)
                            val bitmap = stream.invoke().use { source ->
                                BitmapFactory.decodeStream(
                                    source,
                                    null,
                                    BitmapFactory.Options().apply {
                                        inSampleSize = 8
                                    },
                                )
                            }
                            if (bitmap != null) {
                                try {
                                    if (bitmap.width > 0 && bitmap.height > 0) {
                                        bitmap.getPixel(0, 0)
                                        outcome = "FIRST_PAGE_DECODED"
                                    }
                                } finally {
                                    bitmap.recycle()
                                }
                            }
                        }
                    } finally {
                        loader.recycle()
                    }
                } else if (body["pageFailureStage"]?.jsonPrimitive?.content == "EXTERNAL_CHAPTER") {
                    outcome = "EXTERNAL_DELIVERY_REFUSED"
                }
            }
        } finally {
            receipt.delete()
            root.deleteRecursively()
            instrument.sendStatus(
                1,
                Bundle().apply {
                    putString(
                        "stream",
                        "EXACT_DEX_READER|phase=RESTORE|case=fv30a-10|facet=pt-br|outcome=$outcome" +
                            "|pid=${Process.myPid()}|release=$RELEASE_DIGEST|pages=$pageCount" +
                            "|requests=${requests.get()}|imageRequests=${imageRequests.get()}" +
                            "|rejected=${rejected.get()}|lastStatus=${lastStatus.get()}" +
                            "|canonical=NOT_EXECUTED|sqlite=NOT_EXECUTED",
                    )
                },
            )
        }
        assertEquals("FIRST_PAGE_DECODED", outcome)
        assertEquals(0, rejected.get())
        assertEquals(1, imageRequests.get())
        assertTrue(requests.get() in 1..2)
    }

    private fun digest(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256")
        .digest(bytes).joinToString("") { "%02x".format(it.toInt() and 0xff) }

    private companion object {
        const val RECEIPT = "canonical-v2-exact-ptbr-release.txt"
        const val ORIGIN = "https://api.mangadex.org"
        const val WORK = "23b51846-bec4-41e4-a9a2-a034064d01eb"
        const val RELEASE_DIGEST = "bb9f149b05def04d672cb08e7b4aeec661a754079d78b688b90cb5513f58fe83"
        const val PACKAGE_DIGEST = "f8e5940edfe7b365c5ff7804225f851d9e8ca9bd900f884b3de1c01868b2d9cd"
        val DEX_ID = Regex("mangadex:[a-fA-F0-9]{8}(?:-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}")
    }
}
