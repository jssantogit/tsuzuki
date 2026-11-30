package eu.kanade.tachiyomi.provider.reading

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.tachiyomi.provider.runtime.ProviderHostInvocationFactory
import eu.kanade.tachiyomi.provider.runtime.ProviderRuntimeClient
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.core.provider.packageformat.ProviderPackageParser
import tachiyomi.core.provider.supplychain.sha256Hex
import tachiyomi.domain.tsuzuki.identity.v2.CaptureUnboundSourceInventory
import tachiyomi.domain.tsuzuki.identity.v2.ObserveSeasonalChapterNumbering
import tachiyomi.domain.tsuzuki.identity.v2.SourceInventoryStop
import tachiyomi.domain.tsuzuki.provider.DefaultProviderRegistry
import tachiyomi.domain.tsuzuki.provider.ProviderBrowserPermission
import tachiyomi.domain.tsuzuki.provider.ProviderCapabilities
import tachiyomi.domain.tsuzuki.provider.ProviderDescriptor
import tachiyomi.domain.tsuzuki.provider.ProviderFacetRef
import tachiyomi.domain.tsuzuki.provider.ProviderId
import tachiyomi.domain.tsuzuki.provider.ProviderLifecycleStatus
import tachiyomi.domain.tsuzuki.provider.ProviderNetworkPermission
import tachiyomi.domain.tsuzuki.provider.ProviderOrigin
import tachiyomi.domain.tsuzuki.provider.ProviderPermissionSet
import tachiyomi.domain.tsuzuki.provider.ProviderRegistration
import tachiyomi.domain.tsuzuki.provider.ProviderRuntimeKind
import tachiyomi.domain.tsuzuki.provider.ProviderVersion
import tachiyomi.domain.tsuzuki.provider.reading.ProviderBindingRef
import tachiyomi.domain.tsuzuki.provider.reading.ProviderCallResult
import tachiyomi.domain.tsuzuki.provider.reading.ProviderReadingChaptersRequest
import tachiyomi.domain.tsuzuki.provider.reading.ProviderReadingGateway
import java.io.File
import java.net.InetAddress
import java.util.concurrent.atomic.AtomicInteger

/** Real isolated JS archive and Android runtime, synthetic responses only. */
@RunWith(AndroidJUnit4::class)
class MangaFireInventoryEvidenceIsolationTest {
    @Test(timeout = 120_000L)
    fun captureRealAdapterWithoutNetwork() = runBlocking {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val context = instrument.targetContext
        assertEquals("app.tsuzuki.dev", context.packageName)
        assertEquals("true", InstrumentationRegistry.getArguments().getString("mangaFireInventoryFixtureOptIn"))
        val bytes = instrument.context.assets.open("mangaall-fire-variants-unsigned.zip").use { it.readBytes() }
        val digest = instrument.context.assets.open("mangaall-fire-variants-unsigned.sha256")
            .bufferedReader().use { it.readText().trim() }
        assertEquals(digest, sha256Hex(bytes))
        val parsed = ProviderPackageParser().parse(bytes)
        val manifest = parsed.manifest
        val id = ProviderId("app.tsuzuki.mangaall")
        val repository = "mangaall-isolated-unsigned-research"
        assertEquals(id.value, manifest.id)
        assertEquals(11L, manifest.version.code)
        val origins = requireNotNull(manifest.permissions.network).origins
        assertTrue(origins.none { it.contains("mangadex") || it.contains("mangadot") })
        val browserOrigins = requireNotNull(manifest.permissions.browser).origins
        val descriptor = ProviderDescriptor(
            id = id,
            name = manifest.name,
            version = ProviderVersion(manifest.version.name, manifest.version.code),
            origin = ProviderOrigin.Repository(repository),
            runtime = ProviderRuntimeKind.SCRIPT,
            capabilities = setOf(ProviderCapabilities.ReadingChaptersV1),
            permissions = ProviderPermissionSet(
                network = ProviderNetworkPermission(origins, localNetwork = false),
                browser = ProviderBrowserPermission(browserOrigins),
            ),
            settings = emptyList(),
            contentLanguages = setOf("en"),
        )
        val registry = DefaultProviderRegistry(
            registrations = {
                listOf(
                    ProviderRegistration(
                        descriptor = descriptor,
                        lifecycleStatus = ProviderLifecycleStatus.ENABLED,
                        facets = listOf(ProviderFacetRef(id, "en")),
                        configurationFingerprint = "fire-inventory-offline",
                    ),
                )
            },
        )
        val calls = AtomicInteger()
        val client = OkHttpClient.Builder()
            .dns { listOf(InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8))) }
            .addInterceptor { chain ->
                val request = chain.request()
                assertEquals("GET", request.method)
                assertEquals("mangafire.to", request.url.host)
                assertEquals("/api/titles/sample/chapters", request.url.encodedPath)
                val page = request.url.queryParameter("page")
                calls.incrementAndGet()
                val body = when (page) {
                    "1" -> """
                        {"items":[
                          {"id":"101","number":510,"name":"S7-44","type":"fan","language":"en","createdAt":123},
                          {"id":"102","number":510,"name":"S7-44","type":"official","language":"en","createdAt":456},
                          {"id":"103","number":510,"name":"S7-45","type":"fan","language":"en","createdAt":789}
                        ],"meta":{"hasNext":true,"lastPage":2}}
                    """.trimIndent()
                    "2" -> """
                        {"items":[{"id":"104","number":511,"name":"S7-46","language":"en"}],
                          "meta":{"hasNext":false,"lastPage":2}}
                    """.trimIndent()
                    else -> error("Unexpected synthetic page")
                }
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("Offline fixture")
                    .body(body.toResponseBody())
                    .build()
            }.build()
        val root = File(context.cacheDir, "fire-inventory-offline").apply { mkdirs() }
        val runtime = ProviderRuntimeClient(
            context = context,
            hostInvocationFactory = ProviderHostInvocationFactory(
                context = context,
                storageRoot = root,
                baseHttpClient = client,
            ),
        )
        val gateway = ScriptProviderReadingGateway(
            registry = registry,
            packageSource = ActiveProviderScriptPackageSource {
                ActiveProviderScriptPackage(repository, manifest.version.code, bytes, parsed)
            },
            invokePackage = ProviderPackageCapabilityInvoker(runtime::invokePackage),
            mangaFireInventoryFixtureSha256 = digest,
        )
        val binding = ProviderBindingRef(id, "en", "mangafire:sample")
        val diagnostic = object : ProviderReadingGateway by gateway {
            override suspend fun chapters(
                providerId: ProviderId,
                request: ProviderReadingChaptersRequest,
            ) = gateway.captureMangaFireInventoryEvidence(providerId, request)
        }
        try {
            val normal = gateway.chapters(id, ProviderReadingChaptersRequest(binding)) as ProviderCallResult.Success
            assertEquals(listOf("mangafire:102"), normal.value.items.map { it.providerChapterId })
            val inventory = CaptureUnboundSourceInventory(diagnostic, System::currentTimeMillis)
                .execute(binding, maxPages = 3)
            assertEquals(SourceInventoryStop.TERMINAL, inventory.stop)
            assertEquals(2, inventory.acceptedPages)
            assertEquals(
                listOf("mangafire:101", "mangafire:102", "mangafire:103", "mangafire:104"),
                inventory.releases.map { it.id },
            )
            assertEquals(listOf(510.0, 510.0, 510.0, 511.0), inventory.releases.map { it.rawNumber })
            assertEquals(listOf("fan", "official", "fan", null), inventory.releases.map { it.scanlationGroup })
            assertEquals(listOf(123000L, 456000L, 789000L, null), inventory.releases.map { it.releaseDateMillis })
            val observations = inventory.releases.map { ObserveSeasonalChapterNumbering().execute(it) }
            assertEquals(listOf(44, 44, 45, 46), observations.map { it?.seasonChapter })
            assertEquals(3, calls.get())
            println("FIRE_INVENTORY_OFFLINE|variants=4|pages=2|normal=1|network=NOT_RUN|canonical=NOT_GRANTED")
        } finally {
            root.deleteRecursively()
        }
    }
}
