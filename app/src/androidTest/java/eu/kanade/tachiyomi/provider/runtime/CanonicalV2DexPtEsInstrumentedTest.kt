package eu.kanade.tachiyomi.provider.runtime

import android.os.Build
import android.os.Bundle
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.core.provider.packageformat.ProviderPackageParser
import tachiyomi.core.provider.runtime.ProviderRuntimeInvocationRequest
import tachiyomi.core.provider.runtime.ProviderRuntimeLimitsDto
import tachiyomi.core.provider.runtime.ProviderRuntimeProtocol
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/** Actual Android QuickJS and Host HTTP transport; all responses are synthetic. */
@RunWith(AndroidJUnit4::class)
class CanonicalV2DexPtEsInstrumentedTest {
    @Test(timeout = 180_000L)
    fun isolateExactLanguageAndCursor(): Unit = runBlocking {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        assertEquals("app.tsuzuki.dev", context.packageName)
        assertTrue(
            Build.FINGERPRINT.contains("generic") ||
                Build.HARDWARE in setOf("ranchu", "goldfish") ||
                Build.PRODUCT.startsWith("sdk_gphone"),
        )
        val bytes = instrument.context.assets.open("mangaall-pt-es-offline-research.zip").use { it.readBytes() }
        val manifest = ProviderPackageParser().parse(bytes).manifest
        assertEquals("app.tsuzuki.mangaall", manifest.id)
        assertEquals(11L, manifest.version.code)
        assertEquals(setOf("en", "pt-br", "pt", "es"), manifest.contentLanguages.toSet())
        val requests = AtomicInteger()
        val denied = AtomicInteger()
        val root = File(context.cacheDir, "canonical-v2-dex-pt-es").apply {
            deleteRecursively()
            mkdirs()
        }
        var language = "pt"
        var foreignLanguage = false
        val http = OkHttpClient.Builder()
            .retryOnConnectionFailure(false)
            .addInterceptor { chain ->
                val request = chain.request()
                val url = request.url
                if (request.method != "GET" || url.scheme != "https" || url.host != "api.mangadex.org") {
                    denied.incrementAndGet()
                    error("Unexpected synthetic endpoint")
                }
                requests.incrementAndGet()
                val offset = url.queryParameter("offset")?.toInt() ?: 0
                val chapterId = if (offset == 0) CHAPTER_ONE else CHAPTER_TWO
                val actualLanguage = if (foreignLanguage) "pt-br" else language
                val chapter = """{"type":"chapter","id":"$chapterId","attributes":{"chapter":"${offset + 1}",""" +
                    """"translatedLanguage":"$actualLanguage"},"relationships":[{"type":"manga","id":"$WORK"}]}"""
                val body = when (url.encodedPath) {
                    "/manga" ->
                        """{"result":"ok","offset":$offset,"total":2,"data":[{"type":"manga","id":"$WORK",""" +
                            """"attributes":{"title":{"en":"Fixture"}}}]}"""
                    "/chapter" -> {
                        assertEquals(WORK, url.queryParameter("manga"))
                        assertEquals(listOf(language), url.queryParameterValues("translatedLanguage[]"))
                        """{"result":"ok","offset":$offset,"total":2,"data":[$chapter]}"""
                    }
                    "/chapter/$CHAPTER_ONE" -> """{"result":"ok","data":$chapter}"""
                    "/at-home/server/$CHAPTER_ONE" ->
                        """{"result":"ok","baseUrl":"https://uploads.mangadex.org",""" +
                            """"chapter":{"hash":"1234567890abcdef","data":["fixture.png"]}}"""
                    else -> error("Unexpected synthetic path")
                }
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        val client = ProviderRuntimeClient(
            context = context,
            hostInvocationFactory = ProviderHostInvocationFactory(
                context = context,
                storageRoot = root,
                baseHttpClient = http,
            ),
        )
        suspend fun invoke(
            capability: String,
            facet: String,
            cursor: String? = null,
            source: String = "mangadex",
            work: String = WORK,
        ): String? {
            val id = "dex-pt-es:" + UUID.randomUUID()
            val policy = ProviderHostInvocationPolicy(
                providerId = manifest.id,
                invocationId = id,
                networkOrigins = setOf("https://api.mangadex.org"),
                maxHostOperations = 16,
            )
            val input = buildJsonObject {
                if (capability == "reading.lookup") {
                    put("titles", Json.parseToJsonElement("""["Fixture"]"""))
                    put("requestedLanguage", facet)
                } else {
                    put(
                        "binding",
                        buildJsonObject {
                            put("providerId", manifest.id)
                            put("facetId", facet)
                            put("externalWorkId", if (source == "mangadex") "$source:$work" else "$source:317")
                        },
                    )
                }
                if (capability == "reading.pages") put("providerChapterId", "$source:$CHAPTER_ONE")
                if (cursor != null) put("cursor", cursor)
            }
            val reply = client.invokePackage(
                ProviderRuntimeInvocationRequest(
                    protocolVersion = ProviderRuntimeProtocol.VERSION,
                    invocationId = id,
                    providerId = manifest.id,
                    artifactVersionCode = manifest.version.code,
                    capabilityId = capability,
                    capabilityVersion = 1,
                    configurationFingerprint = "dex-pt-es-offline-$facet",
                    fileName = "main.js",
                    hostModules = policy.allowedHostModules(),
                    limits = ProviderRuntimeLimitsDto(
                        wallClockTimeoutMs = 30_000L,
                        jsExecutionTimeoutMs = 15_000L,
                    ),
                ),
                bytes,
                input.toString(),
                policy,
            )
            return if (reply.failure == null) reply.value else null
        }
        fun cursor(value: String): String? = Json.parseToJsonElement(value).jsonObject["nextCursor"]
            ?.takeUnless { it == JsonNull }?.jsonPrimitive?.content
        try {
            for (facet in listOf("pt", "es")) {
                language = facet
                val other = if (facet == "pt") "es" else "pt"
                val lookup = requireNotNull(invoke("reading.lookup", facet))
                val lookupCursor = requireNotNull(cursor(lookup))
                assertEquals(
                    facet,
                    Json.parseToJsonElement(lookupCursor).jsonObject.getValue("facet").jsonPrimitive.content,
                )
                val beforeLookup = requests.get()
                assertEquals(null, invoke("reading.lookup", other, lookupCursor))
                assertEquals(null, invoke("reading.lookup", facet, """{"v":1,"remaining":{"mangadex":"1"}}"""))
                assertEquals(beforeLookup, requests.get())
                assertEquals(null, cursor(requireNotNull(invoke("reading.lookup", facet, lookupCursor))))
                val inventory = requireNotNull(invoke("reading.chapters", facet))
                val item = Json.parseToJsonElement(inventory).jsonObject.getValue("items").jsonArray.single().jsonObject
                assertEquals(facet, item.getValue("language").jsonPrimitive.content)
                assertEquals("mangadex:$CHAPTER_ONE", item.getValue("providerChapterId").jsonPrimitive.content)
                val chapterCursor = requireNotNull(cursor(inventory))
                assertEquals("chapters:$facet:$WORK:1", chapterCursor)
                val beforeChapter = requests.get()
                assertEquals(null, invoke("reading.chapters", other, chapterCursor))
                assertEquals(null, invoke("reading.chapters", facet, "1"))
                assertEquals(null, invoke("reading.chapters", facet, chapterCursor, work = CHAPTER_ONE))
                assertEquals(null, invoke("reading.chapters", facet, "chapters:$facet:1"))
                assertEquals(null, invoke("reading.chapters", facet, source = "mangadot"))
                assertEquals(null, invoke("reading.chapters", facet, source = "mangafire"))
                assertEquals(beforeChapter, requests.get())
                val terminal = requireNotNull(invoke("reading.chapters", facet, chapterCursor))
                assertEquals(null, cursor(terminal))
                val second = Json.parseToJsonElement(terminal).jsonObject
                    .getValue("items").jsonArray.single().jsonObject
                assertEquals("mangadex:$CHAPTER_TWO", second.getValue("providerChapterId").jsonPrimitive.content)
                foreignLanguage = true
                assertEquals(null, invoke("reading.chapters", facet))
                assertEquals(null, invoke("reading.pages", facet))
                foreignLanguage = false
                val page = requireNotNull(invoke("reading.pages", facet))
                assertNotNull(Json.parseToJsonElement(page).jsonObject["pages"])
                instrument.sendStatus(
                    1,
                    Bundle().apply {
                        putString(
                            "stream",
                            "DEX_PT_ES_ANDROID|facet=$facet|lookup=PASS|cursor=PASS" +
                                "|chapters=PASS|pages=PASS|hid=PASS|network=MOCK_ONLY",
                        )
                    },
                )
            }
            assertEquals(0, denied.get())
            assertEquals(16, requests.get())
        } finally {
            root.deleteRecursively()
        }
    }

    private companion object {
        const val WORK = "11111111-2222-4333-8444-555555555555"
        const val CHAPTER_ONE = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeee"
        const val CHAPTER_TWO = "aaaaaaaa-bbbb-4ccc-8ddd-eeeeeeeeeeef"
    }
}
