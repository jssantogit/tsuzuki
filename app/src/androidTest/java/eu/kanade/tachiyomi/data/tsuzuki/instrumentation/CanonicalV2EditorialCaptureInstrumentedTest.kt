package eu.kanade.tachiyomi.data.tsuzuki.instrumentation

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.tachiyomi.provider.reading.ActiveProviderScriptPackage
import eu.kanade.tachiyomi.provider.reading.ActiveProviderScriptPackageSource
import eu.kanade.tachiyomi.provider.reading.ScriptProviderReadingGateway
import eu.kanade.tachiyomi.provider.runtime.ProviderHostInvocationFactory
import eu.kanade.tachiyomi.provider.runtime.ProviderRuntimeClient
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.core.provider.packageformat.ProviderPackageParser
import tachiyomi.domain.tsuzuki.identity.v2.CaptureUnboundSourceDiscovery
import tachiyomi.domain.tsuzuki.identity.v2.CaptureUnboundSourceInventory
import tachiyomi.domain.tsuzuki.identity.v2.EvaluateCatalogReplay
import tachiyomi.domain.tsuzuki.identity.v2.UnboundSourceDiscovery
import tachiyomi.domain.tsuzuki.identity.v2.UnboundSourceInventory
import tachiyomi.domain.tsuzuki.provider.DefaultProviderRegistry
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
import tachiyomi.domain.tsuzuki.provider.reading.evidenceProducerId
import java.io.File

/** Recover exact historical HID scopes without selecting editions or invoking the Reader. */
@RunWith(AndroidJUnit4::class)
class CanonicalV2EditorialCaptureInstrumentedTest {
    @Serializable
    data class Request(
        val caseId: String,
        val queries: List<String>,
        val expectedDigests: Set<String>,
    )

    @Serializable
    data class Capture(
        val requestSha256: String,
        val packageSha256: String,
        val caseId: String,
        val discovery: UnboundSourceDiscovery,
        val recoveredDigests: Set<String>,
        val missingDigests: Set<String>,
        val inventories: List<UnboundSourceInventory>,
    )

    @Test(timeout = 1_800_000L)
    fun captureEditorialCandidates() = runBlocking {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        assertEquals("I_ACCEPT_EDITORIAL_METADATA_ONLY", args.getString("canonicalV2EditorialOptIn"))
        val context = instrument.targetContext
        assertEquals("app.tsuzuki.dev", context.packageName)
        assertTrue(
            Build.FINGERPRINT.contains("generic") ||
                Build.HARDWARE in setOf("ranchu", "goldfish") ||
                Build.PRODUCT.startsWith("sdk_gphone"),
        )
        val requestSha = requireNotNull(args.getString("canonicalV2RequestSha256"))
        val packageSha = requireNotNull(args.getString("canonicalV2PackageSha256"))
        val input = File(context.filesDir, "canonical-v2-editorial-request.json")
        require(input.isFile && input.length() in 1L..16_000L)
        val raw = input.readBytes()
        require(EvaluateCatalogReplay.sha256(raw) == requestSha)
        val request = Json.decodeFromString<Request>(raw.decodeToString())
        require(request.caseId.matches(Regex("fv30[abc]-[0-9]{2}")))
        require(request.expectedDigests.size in 1..8)
        require(request.expectedDigests.all { it.matches(Regex("[0-9a-f]{64}")) })
        val packageName = "mangaall-fv30-ja-unsigned-research.zip"
        val bytes = instrument.context.assets.open(packageName)
            .use { it.readBytes() }
        assertEquals(args.getString("canonicalV2PackageSha256"), EvaluateCatalogReplay.sha256(bytes))
        val parsed = ProviderPackageParser().parse(bytes)
        val manifest = parsed.manifest
        assertEquals("app.tsuzuki.mangaall", manifest.id)
        assertEquals(11L, manifest.version.code)
        assertEquals("MangaAll — frozen 30 manga source research", manifest.name)
        val origins = requireNotNull(manifest.permissions.network).origins
        assertTrue(origins.none { it.contains("mangafire", true) || it.contains("mfcdn", true) })
        val id = ProviderId(manifest.id)
        val repositoryId = "mangaall-frozen30-unsigned-research"
        val registration = ProviderRegistration(
            descriptor = ProviderDescriptor(
                id = id,
                name = manifest.name,
                version = ProviderVersion(manifest.version.name, manifest.version.code),
                origin = ProviderOrigin.Repository(repositoryId),
                runtime = ProviderRuntimeKind.SCRIPT,
                capabilities = setOf(
                    ProviderCapabilities.ReadingLookupV1,
                    ProviderCapabilities.ReadingChaptersV1,
                    ProviderCapabilities.ReadingPagesV1,
                ),
                permissions = ProviderPermissionSet(
                    network = ProviderNetworkPermission(origins, localNetwork = false),
                ),
                settings = emptyList(),
                contentLanguages = setOf("en"),
            ),
            lifecycleStatus = ProviderLifecycleStatus.ENABLED,
            facets = listOf(ProviderFacetRef(id, "en")),
            configurationFingerprint = "frozen30-canonical-research",
        )
        val registry = DefaultProviderRegistry(registrations = { listOf(registration) })
        val runtimeRoot = File(context.cacheDir, "canonical-v2-editorial-runtime")
        val actualGateway = ScriptProviderReadingGateway(
            registry = registry,
            packageSource = ActiveProviderScriptPackageSource { requested ->
                if (requested != id) {
                    null
                } else {
                    ActiveProviderScriptPackage(repositoryId, manifest.version.code, bytes, parsed)
                }
            },
            runtimeClient = ProviderRuntimeClient(
                context = context,
                hostInvocationFactory = ProviderHostInvocationFactory(context = context, storageRoot = runtimeRoot),
            ),
        )


        try {
            val discovery = CaptureUnboundSourceDiscovery(actualGateway, System::currentTimeMillis)
                .execute(id, "en", request.queries)
            val matches = discovery.candidates.map { it.hid }.distinct().filter {
                it.matches(Regex("mangadot:[1-9][0-9]{0,15}|mangadex:[a-fA-F0-9-]{36}"))
            }.map { ProviderBindingRef(id, "en", it) }.associateBy {
                EvaluateCatalogReplay.sha256(it.evidenceProducerId().encodeToByteArray())
            }.filterKeys { it in request.expectedDigests }
            val inventories = matches.values.sortedBy { it.externalWorkId }.map {
                CaptureUnboundSourceInventory(actualGateway, System::currentTimeMillis).execute(it, maxPages = 12)
            }
            val capture = Capture(
                requestSha,
                packageSha,
                request.caseId,
                discovery,
                matches.keys,
                request.expectedDigests - matches.keys,
                inventories,
            )
            val output = File(context.filesDir, "canonical-v2-editorial-capture.json")
            require(!output.exists())
            val encoded = Json.encodeToString(Capture.serializer(), capture)
            require(encoded.encodeToByteArray().size in 1..4_000_000)
            output.writeText(encoded)
        } finally {
            runtimeRoot.deleteRecursively()
        }
    }
}
