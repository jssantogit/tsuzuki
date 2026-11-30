package eu.kanade.tachiyomi.data.tsuzuki.instrumentation

import android.os.Build
import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.tachiyomi.App
import eu.kanade.tachiyomi.data.tsuzuki.integration.KitsuIntegrationProvider
import eu.kanade.tachiyomi.data.tsuzuki.integration.MalIntegrationProvider
import eu.kanade.tachiyomi.data.tsuzuki.integration.MangaUpdatesIntegrationProvider
import eu.kanade.tachiyomi.data.tsuzuki.integration.ShikimoriIntegrationProvider
import eu.kanade.tachiyomi.data.tsuzuki.integration.ShikimoriRequestGate
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.data.tsuzuki.kitsu.KitsuCatalogProvider
import tachiyomi.data.tsuzuki.kitsu.client.KitsuHttpClient
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.identity.v2.CaptureInvestigatedDetails
import tachiyomi.domain.tsuzuki.identity.v2.CapturePairedCatalogEvidence
import tachiyomi.domain.tsuzuki.identity.v2.CaptureSupplementalDiscovery
import tachiyomi.domain.tsuzuki.identity.v2.DetailInvestigationCapture
import tachiyomi.domain.tsuzuki.identity.v2.EvaluateCatalogReplay
import tachiyomi.domain.tsuzuki.identity.v2.PairedCatalogCapture
import tachiyomi.domain.tsuzuki.identity.v2.SupplementalDiscoveryCapture
import tachiyomi.domain.tsuzuki.integration.ChapterEvidenceProvider
import tachiyomi.domain.tsuzuki.integration.DiscoveryProvider
import tachiyomi.domain.tsuzuki.integration.IntegrationRegistry
import tachiyomi.domain.tsuzuki.integration.MetadataProvider
import tachiyomi.domain.tsuzuki.integration.RatingsProvider
import tachiyomi.domain.tsuzuki.integration.SearchProvider
import tachiyomi.domain.tsuzuki.integration.TrackingProvider
import java.io.File

/** Research-only catalog acquisition; V1 bibliographic decision only, no chapter writes or Reader. */
@RunWith(AndroidJUnit4::class)
class CanonicalV2CatalogCaptureInstrumentedTest {
    @Serializable
    data class Request(
        val caseId: String,
        val title: String,
        val format: String,
    )

    @Test(timeout = 900_000L)
    fun captureOneFrozenCase() = runBlocking {
        val instrument = InstrumentationRegistry.getInstrumentation()
        val args = InstrumentationRegistry.getArguments()
        assertEquals("I_ACCEPT_CANONICAL_V2_CAPTURE_ONLY", args.getString("canonicalV2CaptureOptIn"))
        val supplementalDigest = args.getString("canonicalV2SupplementalSha256")
        val detailDigest = args.getString("canonicalV2DetailSha256")
        require(detailDigest == null || supplementalDigest != null)
        val target = instrument.targetContext
        assertEquals("app.tsuzuki.dev", target.packageName)
        assertTrue(
            Build.FINGERPRINT.contains("generic") ||
                Build.HARDWARE in setOf("ranchu", "goldfish") ||
                Build.PRODUCT.startsWith("sdk_gphone"),
        )
        val encoded = requireNotNull(args.getString("canonicalV2Request"))
        require(encoded.length in 1..4096)
        val request = Json.decodeFromString<Request>(
            Base64.decode(encoded, Base64.NO_WRAP).toString(Charsets.UTF_8),
        )
        require(request.caseId.matches(Regex("(fv30[abc]|mk30)-[0-9]{2}")))
        require(request.title.isNotBlank() && request.title.length <= 256)
        val format = CatalogItemFormat.valueOf(request.format)
        require(format in setOf(CatalogItemFormat.MANGA, CatalogItemFormat.MANHWA, CatalogItemFormat.MANHUA))
        val app = target.applicationContext as App
        val credential = File(target.filesDir, "mangaall-mal-client-id.ci")
        val clientId = try {
            require(credential.isFile && credential.length() in 1L..256L)
            credential.readText().trim()
        } finally {
            credential.delete()
        }
        require(clientId.matches(Regex("[A-Za-z0-9_-]{8,256}")))
        app.graph.trackerManager.myAnimeList.setClientId(clientId)
        require(app.graph.trackerManager.myAnimeList.hasClientId())
        val catalogs: List<SearchProvider> = listOf(
            MalIntegrationProvider(app.graph.trackerManager),
            KitsuIntegrationProvider(
                KitsuCatalogProvider(KitsuHttpClient(app.graph.networkHelper, app.graph.json)),
                app.graph.trackerManager,
            ),
            ShikimoriIntegrationProvider(app.graph.trackerManager, ShikimoriRequestGate()),
            MangaUpdatesIntegrationProvider(app.graph.trackerManager),
        )
        val registry = object : IntegrationRegistry {
            override fun searchProviders(): List<SearchProvider> = if (detailDigest == null) catalogs else emptyList()
            override fun metadataProviders(): List<MetadataProvider> = catalogs.filterIsInstance<MetadataProvider>()
            override fun discoveryProviders(): List<DiscoveryProvider> = emptyList()
            override fun chapterEvidenceProviders(): List<ChapterEvidenceProvider> = emptyList()
            override fun ratingsProviders(): List<RatingsProvider> = emptyList()
            override fun trackingProviders(): List<TrackingProvider> = emptyList()
        }
        val output = File(target.filesDir, "canonical-v2-capture.json")
        require(!output.exists())
        val bytes = if (detailDigest != null) {
            val file = File(target.filesDir, "canonical-v2-original.json")
            val extra = File(target.filesDir, "canonical-v2-supplemental.json")
            require(file.isFile && file.length() in 1L..4_000_000L)
            require(extra.isFile && extra.length() in 1L..4_000_000L)
            val original = file.readBytes()
            val paired = Json.decodeFromString<PairedCatalogCapture>(original.decodeToString())
            require(paired.title == request.title && paired.format == format.name)
            val capture = withTimeout(780_000L) {
                CaptureInvestigatedDetails(registry, System::currentTimeMillis).execute(
                    original,
                    requireNotNull(supplementalDigest),
                    extra.readBytes(),
                    detailDigest,
                )
            }
            Json.encodeToString(DetailInvestigationCapture.serializer(), capture).encodeToByteArray()
        } else if (supplementalDigest == null) {
            val capture = withTimeout(780_000L) {
                CapturePairedCatalogEvidence(registry, System::currentTimeMillis).execute(request.title, format)
            }
            Json.encodeToString(PairedCatalogCapture.serializer(), capture).encodeToByteArray()
        } else {
            val file = File(target.filesDir, "canonical-v2-original.json")
            require(file.isFile && file.length() in 1L..4_000_000L)
            val original = file.readBytes()
            require(EvaluateCatalogReplay.sha256(original) == supplementalDigest)
            val paired = Json.decodeFromString<PairedCatalogCapture>(original.decodeToString())
            require(paired.title == request.title && paired.format == format.name)
            val capture = withTimeout(780_000L) {
                requireNotNull(
                    CaptureSupplementalDiscovery(
                        registry,
                        System::currentTimeMillis,
                    ).execute(original, supplementalDigest),
                )
            }
            Json.encodeToString(SupplementalDiscoveryCapture.serializer(), capture).encodeToByteArray()
        }
        require(bytes.size in 1..4_000_000)
        // Private file, extracted by run-as. Never log raw HTTP, headers or response data.
        output.writeBytes(bytes)
        assertTrue(output.isFile)
    }
}
