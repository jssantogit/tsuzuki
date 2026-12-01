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
import tachiyomi.core.provider.runtime.MangaAllSnapshotDiagnostic
import tachiyomi.core.provider.runtime.ProviderHttpDiagnostic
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
import java.io.File
import java.text.Normalizer
import java.util.Locale

/** Capture unbound candidate inventories for pending cases only; no edition approval. */
@RunWith(AndroidJUnit4::class)
class CanonicalV2PendingCaptureInstrumentedTest {
    @Serializable
    data class Request(
        val caseId: String,
        val queries: List<String>,
        val profile: String,
    )

    @Serializable
    data class SnapshotFailure(
        val operationId: String,
        val operation: String,
        val stage: String,
        val failure: String,
    )

    @Serializable
    data class SnapshotHttpDiagnostic(
        val operationId: String,
        val requestContextId: String,
        val phase: String,
        val statusCode: Int?,
        val failureFamily: String?,
        val elapsedMs: Long,
        val timeoutMs: Long,
    )

    @Serializable
    data class Capture(
        val requestSha256: String,
        val packageSha256: String,
        val caseId: String,
        val discovery: UnboundSourceDiscovery,
        val overflowSources: Set<String>,
        val inventories: List<UnboundSourceInventory>,
        val plannedInventoryHids: List<String>,
        val skippedInventoryHids: List<String> = emptyList(),
        val snapshotFailures: List<SnapshotFailure>,
        val snapshotFailureOverflow: Boolean,
        val snapshotHttpDiagnostics: List<SnapshotHttpDiagnostic>,
        val snapshotHttpDiagnosticOverflow: Boolean,
    )

    @Test(timeout = 1_800_000L)
    fun capturePendingCandidates() = runBlocking {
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
        val input = File(context.filesDir, "canonical-v2-pending-request.json")
        require(input.isFile && input.length() in 1L..16_000L)
        val raw = input.readBytes()
        require(EvaluateCatalogReplay.sha256(raw) == requestSha)
        val request = Json.decodeFromString<Request>(raw.decodeToString())
        require(request.caseId.matches(Regex("(fv30[ac]|mk30)-[0-9]{2}")))
        val expectedName = when (request.profile) {
            "ja" -> "MangaAll — frozen 30 manga source research"
            "ko" -> "MangaAll — frozen 30 manhwa source research"
            "zh" -> "MangaAll — manhua source research"
            else -> error("Unknown research profile")
        }
        val packageName = "mangaall-fv30-${request.profile}-unsigned-research.zip"
        val bytes = instrument.context.assets.open(packageName)
            .use { it.readBytes() }
        assertEquals(args.getString("canonicalV2PackageSha256"), EvaluateCatalogReplay.sha256(bytes))
        val parsed = ProviderPackageParser().parse(bytes)
        val manifest = parsed.manifest
        assertEquals("app.tsuzuki.mangaall", manifest.id)
        assertEquals(11L, manifest.version.code)
        assertEquals(expectedName, manifest.name)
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
        val runtimeRoot = File(context.cacheDir, "canonical-v2-pending-runtime")
        val snapshotFailures = mutableListOf<SnapshotFailure>()
        var snapshotFailureOverflow = false
        val snapshotSink: (MangaAllSnapshotDiagnostic) -> Unit = { event ->
            synchronized(snapshotFailures) {
                if (snapshotFailures.size < 24) {
                    snapshotFailures += SnapshotFailure(
                        event.operationId,
                        event.operation.name,
                        event.stage.name,
                        event.failure.name,
                    )
                } else {
                    snapshotFailureOverflow = true
                }
            }
        }
        val snapshotHttpDiagnostics = mutableListOf<SnapshotHttpDiagnostic>()
        var snapshotHttpDiagnosticOverflow = false
        val httpSink: (String, ProviderHttpDiagnostic) -> Unit = { providerId, detail ->
            val requestContextId = detail.requestContextId
            if (providerId == manifest.id && requestContextId != null) {
                synchronized(snapshotHttpDiagnostics) {
                    if (snapshotHttpDiagnostics.size < 64) {
                        snapshotHttpDiagnostics += SnapshotHttpDiagnostic(
                            operationId = detail.operationId.orEmpty(),
                            requestContextId = requestContextId,
                            phase = detail.phase.name,
                            statusCode = detail.statusCode?.takeIf { it in 100..599 },
                            failureFamily = detail.failureFamily?.name,
                            elapsedMs = detail.elapsedMs.coerceIn(0L, 86_400_000L),
                            timeoutMs = detail.timeoutMs.coerceIn(1L, 86_400_000L),
                        )
                    } else {
                        snapshotHttpDiagnosticOverflow = true
                    }
                }
            }
        }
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
                hostInvocationFactory = ProviderHostInvocationFactory(
                    context = context,
                    storageRoot = runtimeRoot,
                    snapshotDiagnosticSink = snapshotSink,
                    httpDiagnosticSink = httpSink,
                ),
            ),
        )

        try {
            val discovery = CaptureUnboundSourceDiscovery(actualGateway, System::currentTimeMillis)
                .execute(id, "en", request.queries)
            fun key(value: String): String =
                Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
                    .filter { it.isLetterOrDigit() }
            val keys = request.queries.map(::key).filter { it.isNotBlank() }.toSet()
            val candidates = discovery.candidates.filter { row ->
                row.hid.matches(Regex("mangadot:[1-9][0-9]{0,15}|mangadex:[a-fA-F0-9-]{36}")) &&
                    (listOf(row.title) + row.aliases).any { key(it) in keys }
            }.map { it.hid }.distinct().groupBy { it.substringBefore(':') }
            val overflow = candidates.filterValues { it.size > 3 }.keys
            val targetHids = candidates.filterKeys { it !in overflow }.values.flatten().sorted()
            val inventories = if (discovery.accessRefused) {
                emptyList()
            } else {
                CaptureUnboundSourceInventory(actualGateway, System::currentTimeMillis).executeBatch(
                    targetHids.map { ProviderBindingRef(id, "en", it) },
                    maxPages = 12,
                )
            }
            val skippedHids = targetHids - inventories.map { it.hid }.toSet()
            val (failures, overflowed) = synchronized(snapshotFailures) {
                snapshotFailures.toList() to snapshotFailureOverflow
            }
            val (httpEvents, httpOverflowed) = synchronized(snapshotHttpDiagnostics) {
                snapshotHttpDiagnostics.toList() to snapshotHttpDiagnosticOverflow
            }
            val capture = Capture(
                requestSha,
                packageSha,
                request.caseId,
                discovery,
                overflow,
                inventories,
                targetHids,
                skippedHids,
                failures,
                overflowed,
                httpEvents,
                httpOverflowed,
            )
            val output = File(context.filesDir, "canonical-v2-pending-capture.json")
            require(!output.exists())
            val encoded = Json.encodeToString(Capture.serializer(), capture)
            require(encoded.encodeToByteArray().size in 1..4_000_000)
            output.writeText(encoded)
        } finally {
            runtimeRoot.deleteRecursively()
        }
    }
}
