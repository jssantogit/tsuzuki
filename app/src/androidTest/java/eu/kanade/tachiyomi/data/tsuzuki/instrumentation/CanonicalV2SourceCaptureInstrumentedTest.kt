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
import tachiyomi.domain.tsuzuki.identity.v2.DetailInvestigationCapture
import tachiyomi.domain.tsuzuki.identity.v2.EvaluateCatalogReplay
import tachiyomi.domain.tsuzuki.identity.v2.PairedCatalogCapture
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
import java.io.File
import java.text.Normalizer
import java.util.Locale

/** Isolated source evidence only. No repository writes, binding approval or Reader delivery. */
@RunWith(AndroidJUnit4::class)
class CanonicalV2SourceCaptureInstrumentedTest {
    @Serializable
    data class Capture(
        val originalSha256: String,
        val detailsSha256: String,
        val packageSha256: String,
        val discovery: UnboundSourceDiscovery,
        val inventories: List<UnboundSourceInventory>,
        val overflowSources: Set<String>,
        val previousSourceSha256: String? = null,
    )

    @Test(timeout = 1_800_000L)
    fun captureSourceInventories() = runBlocking {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        assertEquals("I_ACCEPT_UNBOUND_SOURCE_CAPTURE_ONLY", args.getString("canonicalV2SourceOptIn"))
        val context = instrument.targetContext
        assertEquals("app.tsuzuki.dev", context.packageName)
        assertTrue(
            Build.FINGERPRINT.contains("generic") ||
                Build.HARDWARE in setOf("ranchu", "goldfish") ||
                Build.PRODUCT.startsWith("sdk_gphone"),
        )
        fun read(name: String, digest: String): ByteArray {
            val file = File(context.filesDir, name)
            require(file.isFile && file.length() in 1L..4_000_000L)
            return file.readBytes().also { require(EvaluateCatalogReplay.sha256(it) == digest) }
        }
        val firstDigest = requireNotNull(args.getString("canonicalV2OriginalSha256"))
        val detailDigest = requireNotNull(args.getString("canonicalV2DetailsSha256"))
        val packageDigest = requireNotNull(args.getString("canonicalV2PackageSha256"))
        val previousDigest = args.getString("canonicalV2PreviousSourceSha256")
        val previous = previousDigest?.let {
            Json.decodeFromString<Capture>(read("canonical-v2-previous-source.json", it).decodeToString())
        }
        require(previous == null || previous.previousSourceSha256 == null)
        require(previous == null || previous.originalSha256 == firstDigest)
        require(previous == null || previous.detailsSha256 == detailDigest)
        require(previous == null || previous.packageSha256 == packageDigest)
        val original = Json.decodeFromString<PairedCatalogCapture>(
            read("canonical-v2-original.json", firstDigest).decodeToString(),
        )
        val details = Json.decodeFromString<DetailInvestigationCapture>(
            read("canonical-v2-details.json", detailDigest).decodeToString(),
        )
        require(details.plan.originalSha256 == firstDigest)
        require(original.format == "MANHWA")
        val seeds = original.v2.replay.works.filter { it.state.name == "COMPLETE" }
        val published = seeds.flatMap { it.publishedLinks }.toSet()
        val linked = details.details.map { it.work }.filter { it.ref in published && it.state.name == "COMPLETE" }
        val terms = (listOf(original.title) + seeds.flatMap { it.titles } + linked.flatMap { it.nativeTitles })
            .distinct().take(6)
        val packageName = "mangaall-fv30-ko-unsigned-research.zip"
        val bytes = instrument.context.assets.open(packageName)
            .use { it.readBytes() }
        assertEquals(args.getString("canonicalV2PackageSha256"), EvaluateCatalogReplay.sha256(bytes))
        val parsed = ProviderPackageParser().parse(bytes)
        val manifest = parsed.manifest
        assertEquals("app.tsuzuki.mangaall", manifest.id)
        assertEquals(11L, manifest.version.code)
        assertEquals("MangaAll — frozen 30 manhwa source research", manifest.name)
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
        val runtimeRoot = File(context.cacheDir, "canonical-v2-source-runtime")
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
            val discovery =
                previous?.discovery ?: CaptureUnboundSourceDiscovery(actualGateway, System::currentTimeMillis)
                    .execute(id, "en", terms)
            fun key(value: String): String =
                Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
                    .filter { it.isLetterOrDigit() }
            val keys = terms.map(::key).filter { it.isNotBlank() }.toSet()
            val candidates = discovery.candidates.filter { row ->
                row.hid.matches(Regex("mangadot:[1-9][0-9]{0,15}|mangadex:[a-fA-F0-9-]{36}")) &&
                    (listOf(row.title) + row.aliases).any { key(it) in keys }
            }.map { it.hid }.distinct().groupBy { it.substringBefore(':') }
            val overflow = candidates.filterValues { it.size > 3 }.keys
            val eligible = candidates.filterKeys { it !in overflow }.values.flatten().sorted()
            val targets = if (previous == null) {
                eligible
            } else {
                require(previous.discovery.provider == id.value && previous.discovery.language == "en")
                require(previous.discovery.queries == terms && previous.overflowSources == overflow)
                require(previous.inventories.map { it.hid }.distinct().size == previous.inventories.size)
                require(previous.inventories.all { it.hid in eligible && it.provider == id.value && it.facet == "en" })
                previous.inventories.filter { !it.terminalObserved || it.releases.isEmpty() }.map { it.hid }.sorted()
            }
            require(previous == null || targets.isNotEmpty())
            val inventories = targets.map { hid ->
                CaptureUnboundSourceInventory(actualGateway, System::currentTimeMillis)
                    .execute(ProviderBindingRef(id, "en", hid), maxPages = 12)
            }
            val output = File(context.filesDir, "canonical-v2-source.json")
            require(!output.exists())
            val capture = Capture(
                firstDigest,
                detailDigest,
                packageDigest,
                discovery,
                inventories,
                overflow,
                previousDigest,
            )
            val json = Json.encodeToString(Capture.serializer(), capture)
            require(json.encodeToByteArray().size in 1..4_000_000)
            output.writeText(json)
        } finally {
            runtimeRoot.deleteRecursively()
        }
    }
}
