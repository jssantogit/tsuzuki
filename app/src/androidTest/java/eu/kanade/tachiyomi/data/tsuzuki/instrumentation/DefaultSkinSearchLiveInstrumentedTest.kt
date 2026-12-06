package eu.kanade.tachiyomi.data.tsuzuki.instrumentation

import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.tachiyomi.App
import eu.kanade.tachiyomi.data.tsuzuki.integration.BangumiIntegrationProvider
import eu.kanade.tachiyomi.data.tsuzuki.integration.KitsuIntegrationProvider
import eu.kanade.tachiyomi.data.tsuzuki.integration.MangaUpdatesIntegrationProvider
import kotlinx.coroutines.delay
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
import tachiyomi.domain.tsuzuki.catalog.model.prioritizeCatalogSearchResults
import tachiyomi.domain.tsuzuki.catalog.model.secondaryUnrelatedSearchResults
import tachiyomi.domain.tsuzuki.diagnostics.NoOpStructuredDiagnosticRecorder
import tachiyomi.domain.tsuzuki.integration.ChapterEvidenceProvider
import tachiyomi.domain.tsuzuki.integration.DiscoveryProvider
import tachiyomi.domain.tsuzuki.integration.IntegrationRegistry
import tachiyomi.domain.tsuzuki.integration.MetadataProvider
import tachiyomi.domain.tsuzuki.integration.RatingsProvider
import tachiyomi.domain.tsuzuki.integration.SearchProvider
import tachiyomi.domain.tsuzuki.integration.TrackingProvider
import java.text.Normalizer
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/** Explicit public-catalog probe; no accounts, ratings, persistent library or reader. */
@RunWith(AndroidJUnit4::class)
class DefaultSkinSearchLiveInstrumentedTest {
    @Test(timeout = 600_000L)
    fun independentProviderCombinationsExerciseProductionSearch() = runBlocking {
        val instrument = InstrumentationRegistry.getInstrumentation()
        assertEquals("true", InstrumentationRegistry.getArguments().getString("defaultSkinLiveSearchOptIn"))
        assertEquals("app.tsuzuki.dev", instrument.targetContext.packageName)
        assertTrue(
            "Live search CI requires a disposable emulator",
            Build.FINGERPRINT.contains("generic") ||
                Build.HARDWARE in setOf("ranchu", "goldfish") ||
                Build.PRODUCT.startsWith("sdk_gphone"),
        )
        val app = instrument.targetContext.applicationContext as App
        val kitsu = KitsuIntegrationProvider(
            KitsuCatalogProvider(KitsuHttpClient(app.graph.networkHelper, app.graph.json)),
            app.graph.trackerManager,
        )
        val updates = MangaUpdatesIntegrationProvider(app.graph.trackerManager)
        val bangumi = BangumiIntegrationProvider(app.graph.trackerManager)
        val profiles: List<List<SearchProvider>> = listOf(
            listOf(kitsu, updates),
            listOf(kitsu, updates, bangumi),
        )
        val queries = listOf("Naruto", "Bleach", "One Piece", "Boku no Hero")
        val failures = mutableListOf<String>()
        val receipts = mutableListOf<String>()
        for (providers in profiles) {
            for (query in queries) {
                val outcomes = ConcurrentHashMap<String, Int>()
                val observed = providers.map { provider ->
                    object : SearchProvider by provider {
                        override suspend fun search(query: CatalogQuery): Result<CatalogPage> {
                            val result = provider.search(query)
                            outcomes[provider.integrationId.value] = result.getOrNull()?.items?.size ?: -1
                            return result
                        }
                    }
                }
                val registry = object : IntegrationRegistry {
                    override fun searchProviders(): List<SearchProvider> = observed
                    override fun metadataProviders(): List<MetadataProvider> = providers.map { it as MetadataProvider }
                    override fun discoveryProviders(): List<DiscoveryProvider> = emptyList()
                    override fun chapterEvidenceProviders(): List<ChapterEvidenceProvider> = emptyList()
                    override fun ratingsProviders(): List<RatingsProvider> = emptyList()
                    override fun trackingProviders(): List<TrackingProvider> = emptyList()
                }
                val search = SearchIntegrations(registry, NoOpStructuredDiagnosticRecorder)
                val base = withTimeout(45_000L) {
                    search.executeBaseProgressively(CatalogQuery(query = query)) {}
                }
                val evidence = withTimeout(60_000L) { search.fetchSearchDuplicateEvidence(base) }
                val details = evidence.details
                val projected = prioritizeCatalogSearchResults(query, search.projectSearchResults(base, evidence))
                val secondary = secondaryUnrelatedSearchResults(query, projected)
                val heroQuery = query == "Boku no Hero"
                val expectedNames = if (heroQuery) {
                    setOf("Boku no Hero Academia", "My Hero Academia")
                } else {
                    setOf(query)
                }
                // Kitsu Volume Zero shares the original Japanese alias of the series.
                // A shared alias cannot turn a distinct numbered volume into the main work.
                val exact = projected.count { item -> expectedNames.any { item.isExactManga(it) } }
                if (heroQuery) {
                    val main = projected.singleOrNull { item -> expectedNames.any { item.isExactManga(it) } }
                    val distinctVolume = base.firstOrNull { it.provider == "kitsu" && it.providerId == "41032" }
                    if (distinctVolume != null && projected.none {
                            it.provider == distinctVolume.provider && it.providerId == distinctVolume.providerId
                        }
                    ) {
                        failures += "$query: distinct Volume Zero was suppressed"
                    }
                    if (main != null && main.externalIds["kitsu"] != "26004" &&
                        !(main.provider == "kitsu" && main.providerId == "26004")
                    ) {
                        failures += "$query: wrong series identity"
                    }
                }
                val secondaryKeys = secondary.map { it.provider to it.providerId }.toSet()
                val firstManga = projected.firstOrNull {
                    it.format == CatalogItemFormat.MANGA && (it.provider to it.providerId) !in secondaryKeys
                }
                if (heroQuery && (firstManga == null || expectedNames.none { firstManga.isExactManga(it) })) {
                    failures += "$query: primary manga did not lead the relevant results"
                }
                val profile = providers.joinToString("+") { it.integrationId.value }
                val complete = providers.all { (outcomes[it.integrationId.value] ?: -1) > 0 }
                val line = "DEFAULT_SKIN_LIVE|profile=$profile|query=$query" +
                    "|providers=${outcomes.toSortedMap()}|base=${base.size}|details=${details.size}" +
                    "|aliases=${evidence.creatorAliases.mapValues { it.value.size }}" +
                    "|projected=${projected.size}|secondary=${secondary.size}|exactManga=$exact"
                instrument.sendStatus(1, Bundle().apply { putString("stream", "$line\n") })
                Log.i("DefaultSkinLive", line)
                receipts += line
                base.filter { row -> expectedNames.any { row.isExactManga(it) } }.forEach { row ->
                    val native = details[row.provider to row.providerId]
                    val facts =
                        "$profile/$query base=${row.evidenceSummary()} " +
                            "native=${native?.evidenceSummary() ?: "not-returned"}" +
                            "|aliases=${evidence.creatorAliases[row.provider to row.providerId].orEmpty()}"
                    Log.i("DefaultSkinLive", facts)
                    receipts += facts
                }
                if (!complete || exact != 1) failures += "$profile/$query: incomplete=${!complete}, exactManga=$exact"
                assertTrue(
                    "Presentation cannot introduce a new native identity",
                    projected.all { result ->
                        base.any { it.provider == result.provider && it.providerId == result.providerId }
                    },
                )
                delay(1_000L)
            }
        }
        assertTrue(
            "Incomplete profiles or unresolved exact-title rows: $failures\n${receipts.joinToString("\n")}",
            failures.isEmpty(),
        )
    }

    private fun CatalogItem.evidenceSummary(): String =
        listOf(
            "owner=$provider:$providerId",
            "title=${title.take(120)}",
            "aliases=${titles.values.take(8).map { it.take(120) }}",
            "format=$format",
            "date=$startDate",
            "authors=${authors.take(8).map { it.take(120) }}",
            "artists=${artists.take(8).map { it.take(120) }}",
            "chapters=$chapterCount",
            "volumes=$volumeCount",
            "externalIds=$externalIds",
        ).joinToString(";")

    private fun CatalogItem.isExactManga(query: String): Boolean =
        format == CatalogItemFormat.MANGA && (listOf(title) + titles.values).any { key(it) == key(query) }

    private fun key(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.ROOT).trim()
}
