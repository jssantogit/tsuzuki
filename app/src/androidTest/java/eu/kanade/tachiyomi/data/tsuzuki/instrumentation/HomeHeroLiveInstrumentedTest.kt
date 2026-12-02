package eu.kanade.tachiyomi.data.tsuzuki.instrumentation

import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.tachiyomi.App
import eu.kanade.tachiyomi.data.tsuzuki.integration.BangumiIntegrationProvider
import eu.kanade.tachiyomi.data.tsuzuki.integration.KitsuIntegrationProvider
import eu.kanade.tachiyomi.data.tsuzuki.integration.MalIntegrationProvider
import eu.kanade.tachiyomi.data.tsuzuki.integration.MangaUpdatesIntegrationProvider
import eu.kanade.tachiyomi.data.tsuzuki.integration.ShikimoriIntegrationProvider
import eu.kanade.tachiyomi.data.tsuzuki.integration.ShikimoriRequestGate
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.data.tsuzuki.kitsu.KitsuCatalogProvider
import tachiyomi.data.tsuzuki.kitsu.client.KitsuHttpClient
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttributeValue
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticEventName
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticHomeHeroDiscoverySource
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticEvent
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticRecorder
import tachiyomi.domain.tsuzuki.home.interactor.GetHomeHero
import tachiyomi.domain.tsuzuki.integration.ChapterEvidenceProvider
import tachiyomi.domain.tsuzuki.integration.DiscoveryProvider
import tachiyomi.domain.tsuzuki.integration.IntegrationRegistry
import tachiyomi.domain.tsuzuki.integration.MetadataProvider
import tachiyomi.domain.tsuzuki.integration.RatingsProvider
import tachiyomi.domain.tsuzuki.integration.SearchProvider
import tachiyomi.domain.tsuzuki.integration.TrackingProvider

/** Live public-provider probe for the Home Hero acquisition path; no account data is read. */
@RunWith(AndroidJUnit4::class)
class HomeHeroLiveInstrumentedTest {
    @Test(timeout = 300_000L)
    fun publicDiscoveryProvidersCanSupplyHeroArtwork() = runBlocking {
        val instrument = InstrumentationRegistry.getInstrumentation()
        assertEquals("true", InstrumentationRegistry.getArguments().getString("homeHeroLiveOptIn"))
        assertEquals("app.tsuzuki.dev", instrument.targetContext.packageName)
        assertTrue(
            "Live Home Hero CI requires a disposable emulator",
            Build.FINGERPRINT.contains("generic") ||
                Build.HARDWARE in setOf("ranchu", "goldfish") ||
                Build.PRODUCT.startsWith("sdk_gphone"),
        )
        val app = instrument.targetContext.applicationContext as App
        val trackerManager = app.graph.trackerManager
        val providers: List<DiscoveryProvider> = listOf(
            KitsuIntegrationProvider(
                KitsuCatalogProvider(KitsuHttpClient(app.graph.networkHelper, app.graph.json)),
                trackerManager,
            ),
            MangaUpdatesIntegrationProvider(trackerManager),
            BangumiIntegrationProvider(trackerManager),
            MalIntegrationProvider(trackerManager),
            ShikimoriIntegrationProvider(trackerManager, ShikimoriRequestGate()),
        )
        val failures = mutableListOf<String>()
        val summaries = providers.map { provider ->
            val recorder = RecordingDiagnosticRecorder()
            val heroes = withTimeout(90_000L) {
                GetHomeHero(registry(provider), recorder).await(limit = 12, count = 4)
            }
            val providerEvents = recorder.events.filter {
                it.name == DiagnosticEventName.HOME_HERO_PROVIDER_RESULT
            }
            val sources = providerEvents.mapNotNull { event ->
                (event.attributes["home_hero_discovery_source"] as? DiagnosticAttributeValue.Code)?.value
            }
            val candidateCounts = providerEvents.mapNotNull { event ->
                (event.attributes["candidate_count"] as? DiagnosticAttributeValue.Number)?.value
            }
            val id = provider.integrationId.value
            val outcomes = providerEvents.map { it.outcome }
            val receipt = "HOME_HERO_LIVE|provider=$id|heroes=${heroes.size}|" +
                "sources=${sources.joinToString(",")}|candidates=${candidateCounts.joinToString(",")}|" +
                "outcomes=${outcomes.joinToString(",")}"
            instrument.sendStatus(1, Bundle().apply { putString("stream", "$receipt\n") })
            Log.i("HomeHeroLive", receipt)
            if (id in setOf("bangumi", "mal", "shikimori") && DiagnosticHomeHeroDiscoverySource.POPULAR !in sources) {
                failures += "$id did not try the popular fallback"
            }
            if (heroes.isEmpty()) failures += "$id returned no Home Hero candidates"
            if (heroes.any { it.bannerUrl.isNullOrBlank() && it.coverUrl.isNullOrBlank() }) {
                failures += "$id returned a hero without artwork"
            }
            id to heroes.size
        }
        assertEquals(providers.size, summaries.size)
        Log.i("HomeHeroLive", "HOME_HERO_LIVE_COMPLETE|providers=${summaries.size}|summaries=$summaries")
        assertTrue("Home Hero failures: $failures; summaries=$summaries", failures.isEmpty())
        Unit
    }

    private fun registry(provider: DiscoveryProvider): IntegrationRegistry =
        object : IntegrationRegistry {
            override fun searchProviders(): List<SearchProvider> = emptyList()

            override fun discoveryProviders(): List<DiscoveryProvider> = listOf(provider)

            override fun metadataProviders(): List<MetadataProvider> = emptyList()

            override fun chapterEvidenceProviders(): List<ChapterEvidenceProvider> = emptyList()

            override fun ratingsProviders(): List<RatingsProvider> = emptyList()

            override fun trackingProviders(): List<TrackingProvider> = emptyList()
        }

    private class RecordingDiagnosticRecorder : StructuredDiagnosticRecorder {
        override val sessionId = "d2719c3b-4518-4d6b-9b09-2834381a322c"
        override val detailedCaptureActive = false
        val events = mutableListOf<StructuredDiagnosticEvent>()

        override fun canonicalTitleReference(canonicalTitleId: String): String? = null

        override fun mihonMangaReference(mihonMangaId: Long): String? = null

        override fun record(event: StructuredDiagnosticEvent) {
            events += event
        }
    }
}
