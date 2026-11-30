package tachiyomi.domain.tsuzuki.identity.v2

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.Serializable
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPage
import tachiyomi.domain.tsuzuki.catalog.model.CatalogQuery
import tachiyomi.domain.tsuzuki.integration.CatalogCreatorAliasEvidence
import tachiyomi.domain.tsuzuki.integration.ChapterEvidenceProvider
import tachiyomi.domain.tsuzuki.integration.CreatorAliasProvider
import tachiyomi.domain.tsuzuki.integration.DiscoveryProvider
import tachiyomi.domain.tsuzuki.integration.IntegrationRegistry
import tachiyomi.domain.tsuzuki.integration.MetadataProvider
import tachiyomi.domain.tsuzuki.integration.RatingsProvider
import tachiyomi.domain.tsuzuki.integration.SearchProvider
import tachiyomi.domain.tsuzuki.integration.TrackingProvider

@Serializable
data class AcquisitionCounts(
    val requests: Int,
    val reused: Int,
    val upstream: Int,
    val failed: Int,
    val blocked: Int = 0,
) {
    init {
        require(requests >= 0 && reused >= 0 && upstream >= 0 && failed >= 0 && blocked >= 0)
        require(requests == reused + upstream + blocked && failed <= upstream)
    }
}

@Serializable
data class SharedAcquisitionReport(
    val searches: AcquisitionCounts,
    val details: AcquisitionCounts,
    val aliases: AcquisitionCounts,
)

private class SuccessCache<K, V>(private val capacity: Int) {
    private val lock = Mutex()
    private val values = mutableMapOf<K, V>()
    private var requested = 0
    private var reused = 0
    private var upstream = 0
    private var failed = 0
    private var blocked = 0

    suspend fun get(key: K, load: suspend () -> Result<V>): Result<V> = lock.withLock {
        requested++
        values[key]?.let {
            reused++
            return@withLock Result.success(it)
        }
        // No eviction; failed attempts are bounded too. A local rejection
        // is not an upstream request and has a separate diagnostic counter.
        if (values.size >= capacity || upstream >= capacity * 2) {
            blocked++
            return@withLock Result.failure(IllegalStateException("SESSION_CAPACITY"))
        }
        upstream++
        val result = try {
            load()
        } catch (error: CancellationException) {
            failed++
            throw error
        } catch (error: Exception) {
            Result.failure(error)
        }
        val failure = result.exceptionOrNull()
        if (failure is CancellationException) {
            failed++
            throw failure
        }
        if (result.isSuccess) {
            values[key] = result.getOrThrow()
        } else {
            failed++
        }
        result
    }

    suspend fun counts(): AcquisitionCounts = lock.withLock {
        AcquisitionCounts(requested, reused, upstream, failed, blocked)
    }
}

/**
 * One bounded research session for one work. Only identical successful adapter
 * requests are reused. Sort, filters, limit, offset, provider and operation
 * remain part of the key. Failures are not cached; cancellation is propagated.
 * No production cache or cross-work persistence.
 */
class SharedCatalogAcquisition private constructor(
    searchSources: List<SearchProvider>,
    metadataSources: List<MetadataProvider>,
) : IntegrationRegistry {
    private class ProviderSession {
        val searches = SuccessCache<RecordedCatalogQuery, CatalogPage>(128)
        val details = SuccessCache<String, CatalogItem>(64)
        val aliases = SuccessCache<String, List<CatalogCreatorAliasEvidence>>(64)
    }

    private val sessions = searchSources.map { it.integrationId.value }
        .associateWith { ProviderSession() }

    private val searches = searchSources.map { provider ->
        val session = sessions.getValue(provider.integrationId.value)
        object : SearchProvider by provider {
            override suspend fun search(query: CatalogQuery): Result<CatalogPage> =
                session.searches.get(RecordedCatalogQuery.from(query)) { provider.search(query) }
        }
    }

    private val metadata = metadataSources.filter { it.integrationId.value in sessions }.map { provider ->
        val session = sessions.getValue(provider.integrationId.value)
        val aliases = provider as? CreatorAliasProvider
        if (aliases == null) {
            object : MetadataProvider by provider {
                override suspend fun getDetails(externalId: String): Result<CatalogItem> =
                    session.details.get(externalId) { provider.getDetails(externalId) }
            }
        } else {
            object : CreatorAliasProvider by aliases {
                override suspend fun getDetails(externalId: String): Result<CatalogItem> =
                    session.details.get(externalId) { aliases.getDetails(externalId) }

                override suspend fun creatorAliases(externalId: String): Result<List<CatalogCreatorAliasEvidence>> =
                    session.aliases.get(externalId) { aliases.creatorAliases(externalId) }
            }
        }
    }

    override fun searchProviders(): List<SearchProvider> = searches
    override fun metadataProviders(): List<MetadataProvider> = metadata
    override fun discoveryProviders(): List<DiscoveryProvider> = emptyList()
    override fun chapterEvidenceProviders(): List<ChapterEvidenceProvider> = emptyList()
    override fun ratingsProviders(): List<RatingsProvider> = emptyList()
    override fun trackingProviders(): List<TrackingProvider> = emptyList()

    suspend fun report(): SharedAcquisitionReport {
        fun sum(rows: List<AcquisitionCounts>) = AcquisitionCounts(
            rows.sumOf { it.requests },
            rows.sumOf { it.reused },
            rows.sumOf { it.upstream },
            rows.sumOf { it.failed },
            rows.sumOf { it.blocked },
        )
        return SharedAcquisitionReport(
            sum(sessions.values.map { it.searches.counts() }),
            sum(sessions.values.map { it.details.counts() }),
            sum(sessions.values.map { it.aliases.counts() }),
        )
    }

    companion object {
        suspend fun open(source: IntegrationRegistry): SharedCatalogAcquisition {
            source.awaitReady()
            val searchSources = source.searchProviders().toList()
            val metadataSources = source.metadataProviders().toList()
            val searches = searchSources.map { it.integrationId.value }
            val metadata = metadataSources.map { it.integrationId.value }
            require(searches.size in 1..10 && searches.distinct().size == searches.size)
            require(searches.none { it.startsWith("app.tsuzuki.mangaall") })
            require(metadata.distinct().size == metadata.size)
            return SharedCatalogAcquisition(searchSources, metadataSources)
        }
    }
}

@Serializable
data class PairedCatalogCapture(
    val schemaVersion: Int = 1,
    val title: String,
    val format: String,
    val v1: V1CatalogTape,
    val v2: CatalogEvidenceCapture,
    val acquisition: SharedAcquisitionReport,
) {
    init {
        require(schemaVersion == 1)
        require(title.isNotBlank() && title.length <= 256)
        require(v1.providers.toSet() == v2.reports.map { it.provider }.toSet())
    }
}

/** Shared successful observations, not a claim of identical discovery policies. */
class CapturePairedCatalogEvidence(
    private val registry: IntegrationRegistry,
    private val clock: () -> Long,
) {
    suspend fun execute(title: String, format: CatalogItemFormat): PairedCatalogCapture {
        val session = SharedCatalogAcquisition.open(registry)
        val providers = session.searchProviders().map { it.integrationId.value }.toSet()
        // Execute sequentially within the session: V1's normal retries and
        // timeouts are not coupled to V2's cancellation.
        val v1 = RecordV1CatalogTape(session).execute(title, format)
        val v2 = CaptureCanonicalCatalogEvidence(session, clock).execute(listOf(title), providers, format)
        return PairedCatalogCapture(
            title = title,
            format = format.name,
            v1 = v1,
            v2 = v2,
            acquisition = session.report(),
        )
    }
}
