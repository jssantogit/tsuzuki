package tachiyomi.domain.tsuzuki.identity.v2

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.Serializable
import tachiyomi.domain.tsuzuki.catalog.interactor.ResolveMangaAllIndependentCatalogIdentity
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemStatus
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPage
import tachiyomi.domain.tsuzuki.catalog.model.CatalogQuery
import tachiyomi.domain.tsuzuki.integration.ChapterEvidenceProvider
import tachiyomi.domain.tsuzuki.integration.DiscoveryProvider
import tachiyomi.domain.tsuzuki.integration.IntegrationId
import tachiyomi.domain.tsuzuki.integration.IntegrationRegistry
import tachiyomi.domain.tsuzuki.integration.MetadataProvider
import tachiyomi.domain.tsuzuki.integration.RatingsProvider
import tachiyomi.domain.tsuzuki.integration.SearchProvider
import tachiyomi.domain.tsuzuki.integration.TrackingProvider

/** Preserve exact adapter request geometry, not just the resulting title IDs. */
@Serializable
data class RecordedCatalogQuery(
    val query: String?,
    val sort: String,
    val genres: List<String>,
    val format: String?,
    val status: String?,
    val offset: Int,
    val limit: Int,
) {
    companion object {
        fun from(value: CatalogQuery) = RecordedCatalogQuery(
            value.query,
            value.sort.name,
            value.genres,
            value.format?.name,
            value.status?.name,
            value.offset,
            value.limit,
        )
    }
}

/** Only fields used by the V1 identity decision and verified-identity merger. */
@Serializable
data class RecordedCatalogRow(
    val provider: String,
    val id: String,
    val title: String,
    val titles: Map<String, String>,
    val format: String,
    val status: String,
    val externalIds: Map<String, String>,
    val authors: List<String>,
    val artists: List<String>,
    val chapterCount: Int?,
    val volumeCount: Int?,
) {
    fun item() = CatalogItem(
        provider = provider,
        providerId = id,
        title = title,
        titles = titles,
        format = CatalogItemFormat.valueOf(format),
        status = CatalogItemStatus.valueOf(status),
        externalIds = externalIds,
        authors = authors,
        artists = artists,
        chapterCount = chapterCount,
        volumeCount = volumeCount,
    )

    companion object {
        fun from(item: CatalogItem) = RecordedCatalogRow(
            item.provider,
            item.providerId,
            item.title,
            item.titles,
            item.format.name,
            item.status.name,
            item.externalIds,
            item.authors,
            item.artists,
            item.chapterCount,
            item.volumeCount,
        )
    }
}

@Serializable
enum class RecordedCallState {
    SUCCESS,
    FAILURE,
    CANCELLED,
}

@Serializable
data class RecordedCatalogCall(
    val provider: String,
    val query: RecordedCatalogQuery? = null,
    val detailId: String? = null,
    val state: RecordedCallState,
    val rows: List<RecordedCatalogRow> = emptyList(),
    val hasNext: Boolean? = null,
    val total: Int? = null,
) {
    init {
        require((query == null) != (detailId == null))
        require(rows.size <= 100)
        if (state != RecordedCallState.SUCCESS) {
            require(rows.isEmpty() && hasNext == null && total == null)
        } else if (query != null) {
            require(hasNext != null)
        } else {
            require(rows.size == 1 && hasNext == null && total == null)
        }
    }
}

@Serializable
data class V1CatalogTape(
    val schemaVersion: Int = 1,
    val providers: List<String>,
    val calls: List<RecordedCatalogCall>,
    val metadataProviders: List<String> = providers,
) {
    init {
        require(schemaVersion == 1)
        require(providers.size in 1..10 && providers.distinct().size == providers.size)
        require(providers.all { it.matches(Regex("[a-z][a-z0-9.-]{0,127}")) })
        require(calls.size <= 512 && calls.all { it.provider in providers })
        require(metadataProviders.distinct().size == metadataProviders.size && providers.containsAll(metadataProviders))
    }
}

private abstract class TapeRegistry : IntegrationRegistry {
    override fun discoveryProviders(): List<DiscoveryProvider> = emptyList()
    override fun chapterEvidenceProviders(): List<ChapterEvidenceProvider> = emptyList()
    override fun ratingsProviders(): List<RatingsProvider> = emptyList()
    override fun trackingProviders(): List<TrackingProvider> = emptyList()
}

/**
 * Records the actual V1 resolver's requests. No exceptions, URLs, raw bodies,
 * credentials, ratings or artwork are serialized. A cancelled call is retained
 * but cannot certify a faithful replay because wall-clock timing is absent.
 */
class RecordV1CatalogTape(private val registry: IntegrationRegistry) {
    suspend fun execute(title: String, format: CatalogItemFormat): V1CatalogTape {
        registry.awaitReady()
        val searches = registry.searchProviders()
            .filterNot { it.integrationId.value.startsWith("app.tsuzuki.mangaall") }
        val providers = searches.map { it.integrationId.value }
        require(providers.size in 1..10 && providers.distinct().size == providers.size)
        val records = mutableListOf<RecordedCatalogCall>()
        fun append(call: RecordedCatalogCall) {
            synchronized(records) {
                require(records.size < 512)
                records += call
            }
        }
        val wrapped = searches.map { source ->
            object : SearchProvider by source {
                override suspend fun search(query: CatalogQuery): Result<CatalogPage> {
                    val key = RecordedCatalogQuery.from(query)
                    val call =
                        RecordedCatalogCall(source.integrationId.value, query = key, state = RecordedCallState.FAILURE)
                    val result = try {
                        source.search(query)
                    } catch (error: CancellationException) {
                        append(call.copy(state = RecordedCallState.CANCELLED))
                        throw error
                    } catch (error: Exception) {
                        Result.failure(error)
                    }
                    val failure = result.exceptionOrNull()
                    if (failure is CancellationException) {
                        append(call.copy(state = RecordedCallState.CANCELLED))
                        throw failure
                    }
                    val page = result.getOrNull()
                    append(
                        if (page == null) {
                            call
                        } else {
                            call.copy(
                                state = RecordedCallState.SUCCESS,
                                rows = page.items.map(RecordedCatalogRow::from),
                                hasNext = page.hasNextPage,
                                total = page.totalCount,
                            )
                        },
                    )
                    return result
                }
            }
        }
        val metadata = registry.metadataProviders().filter { it.integrationId.value in providers }.map { source ->
            object : MetadataProvider by source {
                override suspend fun getDetails(externalId: String): Result<CatalogItem> {
                    val call = RecordedCatalogCall(
                        source.integrationId.value,
                        detailId = externalId,
                        state = RecordedCallState.FAILURE,
                    )
                    val result = try {
                        source.getDetails(externalId)
                    } catch (error: CancellationException) {
                        append(call.copy(state = RecordedCallState.CANCELLED))
                        throw error
                    } catch (error: Exception) {
                        Result.failure(error)
                    }
                    val failure = result.exceptionOrNull()
                    if (failure is CancellationException) {
                        append(call.copy(state = RecordedCallState.CANCELLED))
                        throw failure
                    }
                    val item = result.getOrNull()
                    append(
                        if (item == null) {
                            call
                        } else {
                            call.copy(
                                state = RecordedCallState.SUCCESS,
                                rows = listOf(RecordedCatalogRow.from(item)),
                            )
                        },
                    )
                    return result
                }
            }
        }
        val recording = object : TapeRegistry() {
            override fun searchProviders(): List<SearchProvider> = wrapped
            override fun metadataProviders(): List<MetadataProvider> = metadata
        }
        ResolveMangaAllIndependentCatalogIdentity(recording).execute(title, format)
        return V1CatalogTape(
            providers = providers,
            calls = records.toList(),
            metadataProviders = metadata.map { it.integrationId.value },
        )
    }
}

enum class V1ReplayState {
    REPLAYED,
    NOT_REPLAYABLE,
}

data class V1ReplayResult(
    val state: V1ReplayState,
    val status: String? = null,
    val selected: EvidenceRef? = null,
)

/**
 * Reexecute the unchanged V1 resolver without any network access. Missing,
 * cancelled or unconsumed calls invalidate the comparison instead of silently
 * returning an empty page. Request sort, offset and limit must match exactly.
 */
class ReplayV1CatalogTape {
    suspend fun execute(tape: V1CatalogTape, title: String, format: CatalogItemFormat): V1ReplayResult {
        if (tape.calls.any { it.state == RecordedCallState.CANCELLED }) {
            return V1ReplayResult(V1ReplayState.NOT_REPLAYABLE)
        }
        val pending = tape.calls.toMutableList()
        var missing = false
        fun take(provider: String, query: RecordedCatalogQuery?, detailId: String?): RecordedCatalogCall? =
            synchronized(pending) {
                val index = pending.indexOfFirst {
                    it.provider == provider && it.query == query && it.detailId == detailId
                }
                if (index < 0) {
                    missing = true
                    null
                } else {
                    pending.removeAt(index)
                }
            }
        val providers = tape.providers.map { provider ->
            object : SearchProvider, MetadataProvider {
                override val integrationId = IntegrationId(provider)
                override suspend fun search(query: CatalogQuery): Result<CatalogPage> {
                    val call = take(provider, RecordedCatalogQuery.from(query), null)
                    if (call?.state != RecordedCallState.SUCCESS) return Result.failure(IllegalStateException())
                    return Result.success(
                        CatalogPage(
                            call.rows.map {
                                it.item()
                            },
                            requireNotNull(call.hasNext),
                            call.total,
                        ),
                    )
                }

                override suspend fun getDetails(externalId: String): Result<CatalogItem> {
                    val call = take(provider, null, externalId)
                    if (call?.state != RecordedCallState.SUCCESS) return Result.failure(IllegalStateException())
                    return Result.success(call.rows.single().item())
                }
            }
        }
        val registry = object : TapeRegistry() {
            override fun searchProviders(): List<SearchProvider> = providers
            override fun metadataProviders(): List<MetadataProvider> =
                providers.filter { it.integrationId.value in tape.metadataProviders }
        }
        val result = ResolveMangaAllIndependentCatalogIdentity(registry).execute(title, format)
        if (missing || pending.isNotEmpty()) return V1ReplayResult(V1ReplayState.NOT_REPLAYABLE)
        return V1ReplayResult(
            V1ReplayState.REPLAYED,
            result.status.name,
            result.identity?.let { EvidenceRef(it.provider, EvidenceEntity.WORK, it.providerId) },
        )
    }
}
