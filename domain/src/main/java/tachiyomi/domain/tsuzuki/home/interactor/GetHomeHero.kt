package tachiyomi.domain.tsuzuki.home.interactor

import dev.zacsweers.metro.Inject
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPage
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttribute
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttributeValue
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticEventName
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticHomeHeroDiscoverySource
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticOutcome
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticStage
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSubsystem
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticTrace
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticWorkflow
import tachiyomi.domain.tsuzuki.diagnostics.NoOpStructuredDiagnosticRecorder
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticRecorder
import tachiyomi.domain.tsuzuki.integration.DiscoveryProvider
import tachiyomi.domain.tsuzuki.integration.IntegrationRegistry
import kotlin.coroutines.cancellation.CancellationException

/** Selects lightweight provider-neutral Home highlights without enriching or executing Collections. */
@Inject
class GetHomeHero(
    private val integrationRegistry: IntegrationRegistry,
    private val diagnosticRecorder: StructuredDiagnosticRecorder = NoOpStructuredDiagnosticRecorder,
) {

    fun subscribe(
        limit: Int = DEFAULT_LIMIT,
        count: Int = DEFAULT_COUNT,
    ): Flow<List<CatalogItem>> = subscribeWithLoading(limit, count).map { it.orEmpty() }

    /** Null indicates discovery in flight; a non-null list is the completed result. */
    fun subscribeWithLoading(
        limit: Int = DEFAULT_LIMIT,
        count: Int = DEFAULT_COUNT,
    ): Flow<List<CatalogItem>?> = channelFlow {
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
            send(null)
            send(await(limit, count))
        }
    }

    suspend fun await(
        limit: Int = DEFAULT_LIMIT,
        count: Int = DEFAULT_COUNT,
    ): List<CatalogItem> {
        require(limit > 0) { "Hero discovery limit must be positive" }
        require(count > 0) { "Hero candidate count must be positive" }
        val trace = DiagnosticTrace.start(
            recorder = diagnosticRecorder,
            workflow = DiagnosticWorkflow.HOME_HERO_DISCOVERY,
            subsystem = DiagnosticSubsystem.INTEGRATION,
        )
        try {
            integrationRegistry.awaitReady()
            trace.event(
                subsystem = DiagnosticSubsystem.INTEGRATION,
                name = DiagnosticEventName.HOME_HERO_REGISTRY_READY,
                stage = DiagnosticStage.LOOKUP,
                outcome = DiagnosticOutcome.READY,
            )
            val first = discover(limit, count, trace, 1)
            val result = if (first.items.isEmpty() && first.hadFailure) {
                delay(RETRY_DELAY_MILLIS)
                discover(limit, count, trace, 2)
            } else {
                first
            }
            trace.event(
                subsystem = DiagnosticSubsystem.INTEGRATION,
                name = DiagnosticEventName.WORKFLOW_COMPLETED,
                stage = DiagnosticStage.COMPLETE,
                outcome = when {
                    result.items.isNotEmpty() -> DiagnosticOutcome.SUCCEEDED
                    result.hadFailure -> DiagnosticOutcome.FAILED
                    else -> DiagnosticOutcome.EMPTY
                },
                attributes = mapOf(
                    DiagnosticAttribute.ITEM_COUNT to DiagnosticAttributeValue.Number(result.items.size.toLong()),
                ),
            )
            return result.items
        } catch (error: CancellationException) {
            trace.event(
                subsystem = DiagnosticSubsystem.INTEGRATION,
                name = DiagnosticEventName.WORKFLOW_COMPLETED,
                stage = DiagnosticStage.COMPLETE,
                outcome = DiagnosticOutcome.CANCELLED,
            )
            throw error
        }
    }

    private suspend fun discover(limit: Int, count: Int, trace: DiagnosticTrace, attempt: Int): DiscoveryResult {
        val candidates = mutableListOf<CatalogItem>()
        var hadFailure = false
        val providers = integrationRegistry.discoveryProviders()
        trace.event(
            subsystem = DiagnosticSubsystem.INTEGRATION,
            name = DiagnosticEventName.HOME_HERO_PROVIDER_COUNT,
            stage = DiagnosticStage.LOOKUP,
            outcome = if (providers.isEmpty()) DiagnosticOutcome.EMPTY else DiagnosticOutcome.CANDIDATES,
            attempt = attempt,
            attributes = mapOf(
                DiagnosticAttribute.SOURCE_COUNT to DiagnosticAttributeValue.Number(providers.size.toLong()),
            ),
        )
        for (provider in providers) {
            val remaining = (count - candidates.distinctBy { it.provider to it.providerId }.size).coerceAtLeast(0)
            if (remaining == 0) break

            val trending = loadProviderPage(
                provider = provider,
                source = DiagnosticHomeHeroDiscoverySource.TRENDING,
                limit = limit,
                trace = trace,
                attempt = attempt,
            ) { provider.trending(offset = 0, limit = limit) }
            hadFailure = hadFailure || trending.failed
            val providerCandidates = trending.usable.distinctBy { it.provider to it.providerId }.toMutableList()

            // Bangumi and MyAnimeList expose popularity rankings rather than a trending endpoint.
            // Use popular as a bounded fallback and to fill missing artwork slots.
            if (providerCandidates.size < remaining) {
                val popular = loadProviderPage(
                    provider = provider,
                    source = DiagnosticHomeHeroDiscoverySource.POPULAR,
                    limit = limit,
                    trace = trace,
                    attempt = attempt,
                ) { provider.popular(offset = 0, limit = limit) }
                hadFailure = hadFailure || popular.failed
                val existing = providerCandidates.map { it.provider to it.providerId }.toSet()
                providerCandidates += popular.usable.filterNot { (it.provider to it.providerId) in existing }
            }

            candidates += providerCandidates
            if (candidates.distinctBy { it.provider to it.providerId }.size >= count) break
        }

        val unique = candidates.distinctBy { it.provider to it.providerId }
        val banners = unique.filter { !it.bannerUrl.isNullOrBlank() }
        val coverOnly = unique.filter { it.bannerUrl.isNullOrBlank() && !it.coverUrl.isNullOrBlank() }
        return DiscoveryResult((banners + coverOnly).take(count), hadFailure)
    }

    private suspend fun loadProviderPage(
        provider: DiscoveryProvider,
        source: DiagnosticHomeHeroDiscoverySource,
        limit: Int,
        trace: DiagnosticTrace,
        attempt: Int,
        fetch: suspend () -> Result<CatalogPage>,
    ): ProviderPageResult {
        var failure = DiagnosticOutcome.TIMEOUT
        val items = try {
            withTimeoutOrNull(PROVIDER_TIMEOUT_MILLIS) {
                fetch().getOrThrow().items
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            failure = DiagnosticOutcome.FAILED
            null
        }
        val usable = items.orEmpty().filter { !it.bannerUrl.isNullOrBlank() || !it.coverUrl.isNullOrBlank() }
        trace.event(
            subsystem = DiagnosticSubsystem.INTEGRATION,
            name = DiagnosticEventName.HOME_HERO_PROVIDER_RESULT,
            stage = DiagnosticStage.SEARCH,
            outcome = when {
                items == null -> failure
                usable.isEmpty() -> DiagnosticOutcome.EMPTY
                else -> DiagnosticOutcome.SUCCEEDED
            },
            attempt = attempt,
            attributes = mapOf(
                DiagnosticAttribute.PROVIDER_ID to DiagnosticAttributeValue.Text(provider.integrationId.value),
                DiagnosticAttribute.ITEM_COUNT to DiagnosticAttributeValue.Number(items.orEmpty().size.toLong()),
                DiagnosticAttribute.CANDIDATE_COUNT to DiagnosticAttributeValue.Number(usable.size.toLong()),
                DiagnosticAttribute.HOME_HERO_DISCOVERY_SOURCE to DiagnosticAttributeValue.Code(source),
            ),
        )
        return ProviderPageResult(usable = usable, failed = items == null)
    }

    private data class ProviderPageResult(
        val usable: List<CatalogItem>,
        val failed: Boolean,
    )

    private data class DiscoveryResult(val items: List<CatalogItem>, val hadFailure: Boolean)

    private companion object {
        const val DEFAULT_LIMIT = 12
        const val DEFAULT_COUNT = 4
        const val PROVIDER_TIMEOUT_MILLIS = 5_000L
        const val RETRY_DELAY_MILLIS = 1_000L
    }
}
