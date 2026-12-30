package tachiyomi.domain.tsuzuki.catalog.interactor

import dev.zacsweers.metro.Inject
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import tachiyomi.domain.tsuzuki.catalog.model.CatalogError
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPage
import tachiyomi.domain.tsuzuki.catalog.model.DiscoverFeed
import tachiyomi.domain.tsuzuki.catalog.model.interleaveCatalogProviders
import tachiyomi.domain.tsuzuki.catalog.model.mergeCatalogItemsByVerifiedIdentity
import tachiyomi.domain.tsuzuki.catalog.model.mergeSearchCatalogItemsByVerifiedIdentity
import tachiyomi.domain.tsuzuki.catalog.model.prioritizeCatalogSearchResults
import tachiyomi.domain.tsuzuki.integration.IntegrationRegistry
import kotlin.coroutines.cancellation.CancellationException

@Inject
class GetDiscoverFeed(
    private val integrationRegistry: IntegrationRegistry,
    private val searchIntegrations: SearchIntegrations,
) {

    internal constructor(integrationRegistry: IntegrationRegistry) : this(
        integrationRegistry = integrationRegistry,
        searchIntegrations = SearchIntegrations(integrationRegistry),
    )

    suspend fun await(
        trendingLimit: Int = 10,
        popularLimit: Int = 20,
    ): DiscoverFeed = enrich(awaitBase(trendingLimit, popularLimit))

    suspend fun awaitBase(
        trendingLimit: Int = 10,
        popularLimit: Int = 20,
    ): DiscoverFeed = coroutineScope {
        val providers = integrationRegistry.discoveryProviders()
        if (providers.isEmpty()) {
            val error = CatalogError.ProviderUnavailable("No discovery Integration is enabled")
            return@coroutineScope DiscoverFeed(
                trending = Result.failure(error),
                popular = Result.failure(error),
            )
        }

        val trendingDeferred = async {
            combinedCatalogPage(providers, trendingLimit) { it.trending(offset = 0, limit = trendingLimit) }
        }
        val popularDeferred = async {
            combinedCatalogPage(providers, popularLimit) { it.popular(offset = 0, limit = popularLimit) }
        }

        DiscoverFeed(
            trending = trendingDeferred.await(),
            popular = popularDeferred.await(),
        )
    }

    suspend fun enrich(feed: DiscoverFeed): DiscoverFeed = coroutineScope {
        val trendingDeferred = async { enrichRatings(feed.trending) }
        val popularDeferred = async { enrichRatings(feed.popular) }
        DiscoverFeed(
            trending = trendingDeferred.await(),
            popular = popularDeferred.await(),
        )
    }

    /** Rebuild aggregate ratings after a presentation projection merges source scores. */
    fun refreshProjectedRatings(items: List<CatalogItem>): List<CatalogItem> =
        searchIntegrations.refreshProjectedRatings(items)

    private suspend fun enrichRatings(result: Result<CatalogPage>): Result<CatalogPage> {
        val error = result.exceptionOrNull()
        if (error is CancellationException) throw error
        if (error != null) return Result.failure(error)

        val page = result.getOrThrow()
        return Result.success(
            page.copy(
                items = searchIntegrations.enrichRatings(page.items),
            ),
        )
    }

    suspend operator fun invoke(
        trendingLimit: Int = 10,
        popularLimit: Int = 20,
    ): DiscoverFeed = await(trendingLimit, popularLimit)

    suspend fun execute(limit: Int = 20): DiscoverFeed = await(trendingLimit = limit, popularLimit = limit)
}

internal suspend fun <T> combinedCatalogPage(
    providers: List<T>,
    limit: Int,
    offset: Int = 0,
    query: String? = null,
    request: suspend (T) -> Result<CatalogPage>,
): Result<CatalogPage> = coroutineScope {
    val results = providers.map { provider ->
        async {
            try {
                request(provider).also { result ->
                    val error = result.exceptionOrNull()
                    if (error is CancellationException) throw error
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                Result.failure<CatalogPage>(error)
            }
        }
    }.awaitAll()
    val pages = results.mapNotNull { it.getOrNull() }
    if (pages.isEmpty() || providers.size == 1) return@coroutineScope results.first()
    val native = pages.flatMap { it.items }.interleaveCatalogProviders()
    val merged = if (query.isNullOrBlank()) {
        mergeCatalogItemsByVerifiedIdentity(native).interleaveCatalogProviders()
    } else {
        prioritizeCatalogSearchResults(query, mergeSearchCatalogItemsByVerifiedIdentity(native))
    }
    Result.success(
        CatalogPage(
            items = merged.drop(offset).take(limit),
            hasNextPage = merged.size > offset + limit || pages.any { it.hasNextPage },
        ),
    )
}
