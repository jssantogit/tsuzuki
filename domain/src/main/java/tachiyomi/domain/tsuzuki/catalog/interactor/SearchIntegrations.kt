package tachiyomi.domain.tsuzuki.catalog.interactor

import dev.zacsweers.metro.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import tachiyomi.domain.tsuzuki.catalog.cache.BaseCatalogSearchCache
import tachiyomi.domain.tsuzuki.catalog.cache.RatingEnrichmentCache
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPage
import tachiyomi.domain.tsuzuki.catalog.model.CatalogQuery
import tachiyomi.domain.tsuzuki.catalog.model.CatalogScore
import tachiyomi.domain.tsuzuki.catalog.model.applySearchDuplicateEvidence
import tachiyomi.domain.tsuzuki.catalog.model.collapseCorroboratedSearchDuplicates
import tachiyomi.domain.tsuzuki.catalog.model.mergeCatalogItemsByVerifiedIdentity
import tachiyomi.domain.tsuzuki.catalog.model.prioritizeCatalogSearchResults
import tachiyomi.domain.tsuzuki.catalog.model.searchDuplicateCandidateGroups
import tachiyomi.domain.tsuzuki.catalog.model.withQuarantinedIdentity
import tachiyomi.domain.tsuzuki.integration.CreatorAliasProvider
import tachiyomi.domain.tsuzuki.integration.CreatorCreditRole
import tachiyomi.domain.tsuzuki.integration.IntegrationRegistry
import tachiyomi.domain.tsuzuki.integration.TSUZUKI_INTEGRATION_ID
import tachiyomi.domain.tsuzuki.integration.interactor.ComputeTsuzukiRating
import tachiyomi.domain.tsuzuki.integration.model.CatalogRatingMatch
import tachiyomi.domain.tsuzuki.integration.model.ExternalRating
import tachiyomi.domain.tsuzuki.integration.model.IntegrationCapability
import tachiyomi.domain.tsuzuki.integration.model.TsuzukiRatingSource
import tachiyomi.domain.tsuzuki.integration.model.matchRatingOnlyCandidate
import tachiyomi.domain.tsuzuki.integration.verifiedCatalogCreatorAliasGroups

data class SearchDuplicateEvidence(
    val details: Map<Pair<String, String>, CatalogItem> = emptyMap(),
    val creatorAliases: Map<Pair<String, String>, List<Set<String>>> = emptyMap(),
)

@Inject
class SearchIntegrations(
    private val registry: IntegrationRegistry,
    private val ratingEnrichmentCache: RatingEnrichmentCache = RatingEnrichmentCache(),
    private val baseSearchCache: BaseCatalogSearchCache = BaseCatalogSearchCache(),
) {

    private val ratingLookupGate = Semaphore(RATING_LOOKUP_CONCURRENCY)
    private val itemEnrichmentGate = Semaphore(ITEM_ENRICHMENT_CONCURRENCY)

    suspend fun execute(query: CatalogQuery): List<CatalogItem> =
        consolidateEnrichedResults(enrichRatings(executeBaseNative(query)))

    /** Reconcile mappings discovered during enrichment and compute the aggregate from merged scores. */
    fun consolidateEnrichedResults(items: List<CatalogItem>): List<CatalogItem> =
        refreshProjectedRatings(mergeCatalogItemsByVerifiedIdentity(items))

    /**
     * Refresh rating provenance after a projection has already decided which cards to display.
     * Do not merge again: Discover may intentionally separate conflicting editions.
     */
    fun refreshProjectedRatings(items: List<CatalogItem>): List<CatalogItem> {
        val activeProviderIds = registry.ratingsProviders().map { it.integrationId.value }.toSet()
        return items.map { item ->
            val safeItem = if (item.hasIdentityConflict) item.withQuarantinedIdentity() else item
            safeItem.withRatingScores(safeItem.activeScores(activeProviderIds))
        }
    }

    /**
     * Resolve only ambiguous search groups using the original provider's native ID.
     * Missing bibliographic facts are filled for presentation, never crosswalked by title.
     * Requests are bounded, independent of rating capability, and preserve cancellation.
     */
    suspend fun enrichSearchDuplicateEvidence(items: List<CatalogItem>): List<CatalogItem> =
        applySearchDuplicateEvidence(items, fetchSearchDuplicateEvidence(items).details, collapse = false)

    suspend fun fetchSearchDuplicateEvidence(
        items: List<CatalogItem>,
        onDetailsReady: suspend (SearchDuplicateEvidence) -> Unit = {},
    ): SearchDuplicateEvidence =
        coroutineScope {
            val providers = registry.metadataProviders().associateBy { it.integrationId.value }
            val groups = searchDuplicateCandidateGroups(items).filter { indices ->
                collapseCorroboratedSearchDuplicates(indices.map { items[it] }).size > 1
            }
            val candidates = groups.flatten().distinct().map { items[it] }.filter { item ->
                item.provider in providers && (
                    (item.authors + item.artists).isEmpty() || item.startDate.isNullOrBlank() ||
                        (item.chapterCount == null && item.volumeCount == null)
                    )
            }.distinctBy { it.provider to it.providerId }.take(8)
            val gate = Semaphore(3)
            val details = candidates.map { item ->
                async {
                    val details = gate.withPermit {
                        withTimeoutOrNull(8_000L) {
                            try {
                                providers.getValue(
                                    item.provider,
                                ).getDetails(item.providerId).getOrNullPreservingCancellation()
                            } catch (error: CancellationException) {
                                throw error
                            } catch (_: Throwable) {
                                null
                            }
                        }
                    }
                    details?.let { (item.provider to item.providerId) to it }
                }
            }.awaitAll().filterNotNull().toMap()
            val unresolved = groups.filter { indices ->
                applySearchDuplicateEvidence(indices.map { items[it] }, details, collapse = true).size > 1
            }
            val aliasCandidates = unresolved.flatten().distinct().map { items[it] }.mapNotNull { item ->
                val provider = providers[item.provider] as? CreatorAliasProvider ?: return@mapNotNull null
                val detail = details[item.provider to item.providerId] ?: item
                if (detail.provider != item.provider || detail.providerId != item.providerId) return@mapNotNull null
                if (detail.authors.isEmpty() && detail.artists.isEmpty()) return@mapNotNull null
                detail to provider
            }.distinctBy { (item, _) -> item.provider to item.providerId }.take(4)
            // Native details can settle duplicates without waiting for the separate alias phase.
            if (details.isNotEmpty() && aliasCandidates.isNotEmpty()) {
                onDetailsReady(SearchDuplicateEvidence(details = details))
            }
            val aliases = aliasCandidates.map { (item, provider) ->
                async {
                    val names = gate.withPermit {
                        withTimeoutOrNull(8_000L) {
                            try {
                                val evidence =
                                    provider.creatorAliases(item.providerId).getOrNullPreservingCancellation()
                                        ?: return@withTimeoutOrNull emptyList()
                                val credits = item.authors.map { CreatorCreditRole.AUTHOR to it } +
                                    item.artists.map { CreatorCreditRole.ARTIST to it }
                                verifiedCatalogCreatorAliasGroups(item.providerId, credits, evidence).map { it.names }
                            } catch (error: CancellationException) {
                                throw error
                            } catch (_: Exception) {
                                emptyList()
                            }
                        }.orEmpty()
                    }
                    (item.provider to item.providerId) to names
                }
            }.awaitAll().toMap()
            SearchDuplicateEvidence(details, aliases)
        }

    fun projectSearchResults(
        items: List<CatalogItem>,
        evidence: SearchDuplicateEvidence,
    ): List<CatalogItem> = applySearchDuplicateEvidence(
        items,
        evidence.details,
        collapse = true,
        creatorAliases = evidence.creatorAliases,
    )

    fun projectSearchResults(
        items: List<CatalogItem>,
        details: Map<Pair<String, String>, CatalogItem>,
    ): List<CatalogItem> = applySearchDuplicateEvidence(items, details, collapse = true)

    /** Returns the merged display projection while the cache retains every native provider row. */
    suspend fun executeBase(query: CatalogQuery): List<CatalogItem> =
        projectBaseItems(query, executeBaseNative(query))

    /**
     * Preserves the original progressive API: callbacks and the return value are merged display rows.
     * Search UI that enriches identities must use [executeBaseProgressivelyWithNativeRows].
     */
    suspend fun executeBaseProgressively(
        query: CatalogQuery,
        onItems: suspend (List<CatalogItem>) -> Unit,
    ): List<CatalogItem> {
        val nativeItems = executeBaseProgressivelyWithNativeRows(query, onItems)
        return projectBaseItems(query, nativeItems)
    }

    /**
     * Returns source-native rows for enrichment and late conflict recovery.
     * [onVisibleItems] receives the merged, ranked projection for immediate presentation.
     * The cache stores the native rows, never the lossy merged projection.
     */
    suspend fun executeBaseProgressivelyWithNativeRows(
        query: CatalogQuery,
        onVisibleItems: suspend (List<CatalogItem>) -> Unit,
    ): List<CatalogItem> {
        val providers = registry.searchProviders()
        if (providers.isEmpty()) return emptyList()
        val cacheKey = baseSearchCacheKey(query, providers.map { it.integrationId.value })
        baseSearchCache.get(cacheKey)?.let { cachedNativeItems ->
            onVisibleItems(projectBaseItems(query, cachedNativeItems))
            return cachedNativeItems
        }

        val loaded = computeBase(query, providers, onVisibleItems)
        if (loaded.cacheable) {
            baseSearchCache.put(cacheKey, loaded.items)
        }
        return loaded.items
    }

    private suspend fun executeBaseNative(query: CatalogQuery): List<CatalogItem> {
        val providers = registry.searchProviders()
        if (providers.isEmpty()) return emptyList()
        val cacheKey = baseSearchCacheKey(query, providers.map { it.integrationId.value })
        return baseSearchCache.getOrFetch(cacheKey) {
            computeBase(query, providers) { }
        }
    }

    private suspend fun computeBase(
        query: CatalogQuery,
        providers: List<tachiyomi.domain.tsuzuki.integration.SearchProvider>,
        onItems: suspend (List<CatalogItem>) -> Unit,
    ): BaseCatalogSearchCache.LoadResult = coroutineScope {
        val providerItems = MutableList<List<CatalogItem>?>(providers.size) { null }
        var complete = true
        val pending = providers.mapIndexed { index, provider ->
            async {
                val result = provider.search(query)
                val error = result.exceptionOrNull()
                if (error is CancellationException) throw error
                Triple(
                    index,
                    result.getOrElse { CatalogPage(items = emptyList(), hasNextPage = false) }.items,
                    result.isSuccess,
                )
            }
        }.toMutableList()

        var nativeItems = emptyList<CatalogItem>()
        while (pending.isNotEmpty()) {
            val (completed, result) = awaitNext(pending)
            pending.remove(completed)
            val (index, items, succeeded) = result
            complete = complete && succeeded
            providerItems[index] = items
            nativeItems = providerItems.filterNotNull().flatten()
            onItems(projectBaseItems(query, nativeItems))
        }
        BaseCatalogSearchCache.LoadResult(
            items = nativeItems,
            cacheable = complete,
        )
    }

    private fun projectBaseItems(
        query: CatalogQuery,
        nativeItems: List<CatalogItem>,
    ): List<CatalogItem> = prioritizeCatalogSearchResults(
        query.query,
        mergeCatalogItemsByVerifiedIdentity(nativeItems),
    )

    private fun baseSearchCacheKey(
        query: CatalogQuery,
        providerIds: List<String>,
    ) = BaseCatalogSearchCache.Key(
        query = query,
        providerIds = providerIds,
        configurationFingerprint = registry.configurationFingerprint(),
    )

    /**
     * Ratings describe the canonical work, not the catalog that happened to list it.
     *
     * Every enabled ratings provider may contribute. Exact provider IDs and provider-published
     * mappings remain the only identities persisted into the canonical graph. Providers may also
     * contribute a non-persistent rating-only match when title/alias is corroborated by publication
     * year or creator identity and the candidate is unambiguous.
     */
    suspend fun enrichRatings(items: List<CatalogItem>): List<CatalogItem> =
        enrichRatingsProgressively(items) { _, _ -> }

    suspend fun enrichRatingsProgressively(
        items: List<CatalogItem>,
        onItem: suspend (index: Int, item: CatalogItem) -> Unit,
    ): List<CatalogItem> = coroutineScope {
        val providers = registry.ratingsProviders()
        if (providers.isEmpty()) {
            val cleared = items.map { item ->
                val safeItem = if (item.hasIdentityConflict) item.withQuarantinedIdentity() else item
                safeItem.copy(
                    score = null,
                    scores = emptyList(),
                    tsuzukiRating = null,
                )
            }
            cleared.forEachIndexed { index, item -> onItem(index, item) }
            return@coroutineScope cleared
        }

        val activeProviderIds = providers.map { it.integrationId.value }.toSet()
        val configurationFingerprint = registry.configurationFingerprint()
        val publishMutex = Mutex()

        val preparedItems = items.map { item ->
            val safeItem = if (item.hasIdentityConflict) item.withQuarantinedIdentity() else item
            safeItem.withRatingScores(safeItem.activeScores(activeProviderIds))
        }
        preparedItems.forEachIndexed { index, prepared ->
            if (prepared != items[index]) {
                onItem(index, prepared)
            }
        }

        val enrichedItems = preparedItems.toMutableList()
        preparedItems.indices
            .map { index ->
                async {
                    val enriched = itemEnrichmentGate.withPermit {
                        enrichRatingItem(
                            item = preparedItems[index],
                            candidates = preparedItems,
                            providers = providers,
                            activeProviderIds = activeProviderIds,
                            configurationFingerprint = configurationFingerprint,
                            semaphore = ratingLookupGate,
                        )
                    }
                    if (enriched != preparedItems[index]) {
                        publishMutex.withLock {
                            onItem(index, enriched)
                        }
                    }
                    index to enriched
                }
            }
            .awaitAll()
            .forEach { (index, enriched) ->
                enrichedItems[index] = enriched
            }
        enrichedItems
    }

    private suspend fun enrichRatingItem(
        item: CatalogItem,
        candidates: List<CatalogItem>,
        providers: List<tachiyomi.domain.tsuzuki.integration.RatingsProvider>,
        activeProviderIds: Set<String>,
        configurationFingerprint: String,
        semaphore: Semaphore,
    ): CatalogItem = coroutineScope {
        // A quarantined row must not acquire new crosswalks from rating enrichment.
        if (item.hasIdentityConflict) return@coroutineScope item
        val existingScores = item.activeScores(activeProviderIds)
        val existingProviders = existingScores.map(CatalogScore::provider).toSet()
        val providersNeedingRating = providers.filterNot { provider ->
            provider.integrationId.value in existingProviders
        }

        val resolvedIdentities = providersNeedingRating
            .map { provider ->
                async {
                    try {
                        semaphore.withPermit {
                            ratingEnrichmentCache.resolveExternalIds(
                                item = item,
                                provider = provider,
                                configurationFingerprint = configurationFingerprint,
                            )
                                .getOrNullPreservingCancellation()
                                .orEmpty()
                        }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Throwable) {
                        emptyMap()
                    }
                }
            }
            .awaitAll()
            .flatMap { it.toList() }

        val identifiedItem = item.reconcileRatingIdentities(resolvedIdentities)
        if (identifiedItem.hasIdentityConflict) return@coroutineScope identifiedItem

        val matches = providersNeedingRating
            .map { provider ->
                async {
                    localRatingMatch(
                        item = identifiedItem,
                        providerId = provider.integrationId.value,
                        candidates = candidates,
                    ) ?: try {
                        semaphore.withPermit {
                            ratingEnrichmentCache.ratingFor(
                                item = identifiedItem,
                                provider = provider,
                                configurationFingerprint = configurationFingerprint,
                            )
                                .getOrNullPreservingCancellation()
                        }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Throwable) {
                        null
                    }
                }
            }
            .awaitAll()
            .filterNotNull()

        val verifiedClaims = matches.filter(CatalogRatingMatch::verifiedIdentity).map { match ->
            match.rating.providerId to match.externalId
        }
        val reconciled = identifiedItem.reconcileRatingIdentities(verifiedClaims)
        if (reconciled.hasIdentityConflict) return@coroutineScope reconciled

        val resolvedScores = matches.map { match ->
            CatalogScore(
                provider = match.rating.providerId,
                value = match.rating.value,
                maxValue = match.rating.scaleMax,
                voteCount = match.rating.voteCount,
                identityEvidence = match.identityEvidence,
            )
        }
        val scores = (existingScores + resolvedScores)
            .distinctBy(CatalogScore::provider)
            .sortedWith(
                compareBy<CatalogScore>(
                    { score ->
                        RATING_PROVIDER_ORDER.indexOf(score.provider)
                            .takeIf { index -> index >= 0 }
                            ?: Int.MAX_VALUE
                    },
                    CatalogScore::provider,
                ),
            )

        reconciled.withRatingScores(scores)
    }

    // Retain all claims until conflict checking, rather than silently overwriting a namespace.
    // The native ID is an independent anchor, even when it is absent from externalIds.
    private fun CatalogItem.reconcileRatingIdentities(claims: List<Pair<String, String>>): CatalogItem {
        if (hasIdentityConflict) return withQuarantinedIdentity()
        val known = mutableMapOf(provider to providerId)
        val resolved = linkedMapOf<String, String>()
        for ((namespace, id) in externalIds.toList() + claims) {
            if (namespace.isBlank() || id.isBlank()) continue
            val previous = known.putIfAbsent(namespace, id)
            if (previous != null && previous != id) return withQuarantinedIdentity()
            resolved[namespace] = id
        }
        return copy(externalIds = resolved)
    }

    private fun CatalogItem.activeScores(activeProviderIds: Set<String>): List<CatalogScore> =
        scores
            .ifEmpty { listOfNotNull(score) }
            .filter { score -> score.provider in activeProviderIds }
            .distinctBy(CatalogScore::provider)
            .sortedWith(
                compareBy<CatalogScore>(
                    { score ->
                        RATING_PROVIDER_ORDER.indexOf(score.provider)
                            .takeIf { index -> index >= 0 }
                            ?: Int.MAX_VALUE
                    },
                    CatalogScore::provider,
                ),
            )

    private fun CatalogItem.withRatingScores(scores: List<CatalogScore>): CatalogItem = copy(
        score = scores.firstOrNull(),
        scores = scores,
        tsuzukiRating = if (
            registry.isGlobalCapabilityActive(
                TSUZUKI_INTEGRATION_ID,
                IntegrationCapability.RATINGS,
            )
        ) {
            ComputeTsuzukiRating(
                scores.map { score ->
                    TsuzukiRatingSource(
                        providerId = score.provider,
                        value = score.value,
                        maxValue = score.maxValue,
                        voteCount = score.voteCount,
                        identityEvidence = score.identityEvidence,
                    )
                },
            )
        } else {
            null
        },
    )

    private fun localRatingMatch(
        item: CatalogItem,
        providerId: String,
        candidates: List<CatalogItem>,
    ): CatalogRatingMatch? {
        val providerCandidates = candidates.filter { candidate ->
            candidate.provider == providerId
        }
        val candidate = matchRatingOnlyCandidate(item, providerCandidates) ?: return null
        val score = candidate.scores
            .ifEmpty { listOfNotNull(candidate.score) }
            .firstOrNull { it.provider == providerId }
            ?: return null
        return CatalogRatingMatch(
            externalId = candidate.providerId,
            rating = ExternalRating(
                providerId = providerId,
                label = providerId,
                value = score.value,
                scaleMax = score.maxValue,
                voteCount = score.voteCount,
            ),
            verifiedIdentity = false,
        )
    }

    private fun <T> Result<T>.getOrNullPreservingCancellation(): T? {
        val error = exceptionOrNull()
        if (error is CancellationException) throw error
        return getOrNull()
    }

    private suspend fun <T> awaitNext(
        pending: List<Deferred<T>>,
    ): Pair<Deferred<T>, T> = select {
        pending.forEach { deferred ->
            deferred.onAwait { value -> deferred to value }
        }
    }

    private companion object {
        const val RATING_LOOKUP_CONCURRENCY = 4
        const val ITEM_ENRICHMENT_CONCURRENCY = 3
        val RATING_PROVIDER_ORDER = listOf("mal", "kitsu", "mangaupdates", "bangumi", "shikimori", "hikka")
    }
}
