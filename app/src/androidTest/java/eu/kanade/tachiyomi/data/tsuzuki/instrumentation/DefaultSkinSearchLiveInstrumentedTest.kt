package eu.kanade.tachiyomi.data.tsuzuki.instrumentation

import android.os.Build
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
import tachiyomi.domain.tsuzuki.catalog.interactor.SearchIntegrations
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPage
import tachiyomi.domain.tsuzuki.catalog.model.CatalogQuery
import tachiyomi.domain.tsuzuki.catalog.model.collapseCorroboratedSearchDuplicates
import tachiyomi.domain.tsuzuki.catalog.model.preferredDisplayTitle
import tachiyomi.domain.tsuzuki.integration.ChapterEvidenceProvider
import tachiyomi.domain.tsuzuki.integration.DiscoveryProvider
import tachiyomi.domain.tsuzuki.integration.IntegrationRegistry
import tachiyomi.domain.tsuzuki.integration.MetadataProvider
import tachiyomi.domain.tsuzuki.integration.RatingsProvider
import tachiyomi.domain.tsuzuki.integration.SearchProvider
import tachiyomi.domain.tsuzuki.integration.TrackingProvider

/** Bounded opt-in replay of the reported Naruto search through production catalog adapters. */
@RunWith(AndroidJUnit4::class)
class DefaultSkinSearchLiveInstrumentedTest {
    @Test(timeout = 360_000L)
    fun narutoSearchMustConsolidateAcrossRealProviders() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        assertEquals("true", InstrumentationRegistry.getArguments().getString("fifthAuditLiveOptIn"))
        assertEquals("app.tsuzuki.dev", instrumentation.targetContext.packageName)
        assertTrue(Build.HARDWARE in setOf("ranchu", "goldfish") || Build.PRODUCT.startsWith("sdk_gphone"))
        val app = instrumentation.targetContext.applicationContext as App
        val providers = buildList<SearchProvider> {
            add(KitsuIntegrationProvider(KitsuCatalogProvider(KitsuHttpClient(app.graph.networkHelper, app.graph.json)), app.graph.trackerManager))
            if (app.graph.trackerManager.myAnimeList.hasClientId()) add(MalIntegrationProvider(app.graph.trackerManager))
            add(BangumiIntegrationProvider(app.graph.trackerManager))
            add(MangaUpdatesIntegrationProvider(app.graph.trackerManager))
            add(ShikimoriIntegrationProvider(app.graph.trackerManager, ShikimoriRequestGate()))
        }
        val query = CatalogQuery(query = "Naruto", limit = 12)
        val observed = mutableListOf<CatalogItem>()
        val successful = mutableListOf<SearchProvider>()
        val pages = mutableMapOf<String, CatalogPage>()
        for (provider in providers) {
            val result = runCatching { withTimeout(45_000L) { provider.search(query).getOrThrow() } }
            val page = result.getOrNull()
            val id = provider.integrationId.value
            Log.i("FifthAuditSearch", "provider=$id success=${page != null} rows=${page?.items?.size ?: 0}")
            if (page != null) {
                successful += provider
                pages[id] = page
                observed += page.items
            }
        }
        fun CatalogItem.isMainWork(): Boolean =
            format == CatalogItemFormat.MANGA &&
                (listOf(title, preferredDisplayTitle()) + titles.values).any { it.equals("Naruto", ignoreCase = true) } &&
                startDate?.take(4) == "1999"

        val main = observed.filter { it.isMainWork() }
        main.forEach { item ->
            Log.i(
                "FifthAuditSearch",
                "raw provider=${item.provider} id=${item.providerId} date=${item.startDate} " +
                    "creators=${(item.authors + item.artists).size} chapters=${item.chapterCount} " +
                    "volumes=${item.volumeCount} externalProviders=${item.externalIds.keys.sorted()}",
            )
        }
        assertTrue("Inconclusive: fewer than two real providers supplied the original manga", main.map { it.provider }.distinct().size >= 2)
        // Reuse the exact observed live pages: no second search or unbounded catalog crawl.
        val replayProviders = successful.map { provider ->
            object : SearchProvider by provider {
                override suspend fun search(query: CatalogQuery): Result<CatalogPage> =
                    Result.success(pages.getValue(provider.integrationId.value))
            }
        }
        val registry = object : IntegrationRegistry {
            override fun searchProviders(): List<SearchProvider> = replayProviders
            override fun ratingsProviders(): List<RatingsProvider> = successful.filterIsInstance<RatingsProvider>()
            override fun metadataProviders(): List<MetadataProvider> = successful.filterIsInstance<MetadataProvider>()
            override fun discoveryProviders(): List<DiscoveryProvider> = emptyList()
            override fun chapterEvidenceProviders(): List<ChapterEvidenceProvider> = emptyList()
            override fun trackingProviders(): List<TrackingProvider> = emptyList()
        }
        val search = SearchIntegrations(registry)
        val base = search.executeBase(query)
        val partial = collapseCorroboratedSearchDuplicates(base)
        // Only enrich the original-work candidates to bound the real HTTP rating lookups.
        val enriched = withTimeout(90_000L) { search.enrichRatings(base.filter { it.isMainWork() }) }
        val identityMerged = search.consolidateEnrichedResults(enriched)
        val nativeEvidence = search.fetchSearchDuplicateEvidence(base.filter { it.isMainWork() })
        val attested = nativeEvidence.values.toList()
        attested.forEach { item ->
            Log.i(
                "FifthAuditSearch",
                "nativeEvidence provider=${item.provider} id=${item.providerId} date=${item.startDate} " +
                    "creators=${(item.authors + item.artists).joinToString(";")} " +
                    "chapters=${item.chapterCount} volumes=${item.volumeCount}",
            )
        }
        val consolidated = search.projectSearchResults(identityMerged, nativeEvidence)
        Log.i("FifthAuditSearch", "originalRaw=${main.size} base=${base.count { it.isMainWork() }} partial=${partial.count { it.isMainWork() }} final=${consolidated.size}")
        assertEquals("Expected one original Naruto after enrichment", 1, consolidated.size)
        val related = base.filterNot { it.isMainWork() }
        val projected = collapseCorroboratedSearchDuplicates(consolidated + related)
        val gaiden = related.filter { it.title.contains("Gaiden", ignoreCase = true) }
        if (gaiden.isNotEmpty()) {
            assertTrue("Related work disappeared", projected.any { it.title.contains("Gaiden", ignoreCase = true) })
        }
    }
}
