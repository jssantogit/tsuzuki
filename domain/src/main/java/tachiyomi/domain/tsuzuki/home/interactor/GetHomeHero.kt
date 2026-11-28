package tachiyomi.domain.tsuzuki.home.interactor

import dev.zacsweers.metro.Inject
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.integration.IntegrationRegistry
import kotlin.coroutines.cancellation.CancellationException

/** Selects lightweight provider-neutral Home highlights without enriching or executing Collections. */
@Inject
class GetHomeHero(
    private val integrationRegistry: IntegrationRegistry,
) {

    fun subscribe(
        limit: Int = DEFAULT_LIMIT,
        count: Int = DEFAULT_COUNT,
    ): Flow<List<CatalogItem>> = channelFlow {
        // Subscribe before the first lookup so a configuration change cannot be missed during it.
        val refreshes = Channel<Unit>(Channel.CONFLATED)
        launch(start = CoroutineStart.UNDISPATCHED) {
            integrationRegistry.observeChanges().collect {
                refreshes.trySend(Unit)
            }
        }
        refreshes.trySend(Unit)
        refreshes.receiveAsFlow().collectLatest {
            // Do not retain highlights belonging to a previous provider configuration.
            send(emptyList())
            send(await(limit, count))
        }
    }

    suspend fun await(
        limit: Int = DEFAULT_LIMIT,
        count: Int = DEFAULT_COUNT,
    ): List<CatalogItem> {
        require(limit > 0) { "Hero discovery limit must be positive" }
        require(count > 0) { "Hero candidate count must be positive" }
        integrationRegistry.awaitReady()

        val first = discover(limit, count)
        if (first.items.isNotEmpty() || !first.hadFailure) return first.items

        // One bounded retry only for actual failures, not for an empty or disabled catalog.
        delay(RETRY_DELAY_MILLIS)
        return discover(limit, count).items
    }

    private suspend fun discover(limit: Int, count: Int): DiscoveryResult {
        val candidates = mutableListOf<CatalogItem>()
        var hadFailure = false
        for (provider in integrationRegistry.discoveryProviders()) {
            val items = try {
                withTimeoutOrNull(PROVIDER_TIMEOUT_MILLIS) {
                    provider.trending(offset = 0, limit = limit).getOrThrow().items
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null
            }
            if (items == null) {
                hadFailure = true
                continue
            }

            candidates += items.filter { !it.bannerUrl.isNullOrBlank() || !it.coverUrl.isNullOrBlank() }
            if (candidates.distinctBy { it.provider to it.providerId }.size >= count) break
        }

        val unique = candidates.distinctBy { it.provider to it.providerId }
        val banners = unique.filter { !it.bannerUrl.isNullOrBlank() }
        val coverOnly = unique.filter { it.bannerUrl.isNullOrBlank() && !it.coverUrl.isNullOrBlank() }
        return DiscoveryResult((banners + coverOnly).take(count), hadFailure)
    }

    private data class DiscoveryResult(val items: List<CatalogItem>, val hadFailure: Boolean)

    private companion object {
        const val DEFAULT_LIMIT = 12
        const val DEFAULT_COUNT = 4
        const val PROVIDER_TIMEOUT_MILLIS = 5_000L
        const val RETRY_DELAY_MILLIS = 1_000L
    }
}
