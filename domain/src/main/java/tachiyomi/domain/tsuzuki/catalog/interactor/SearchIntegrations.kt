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
import tachiyomi.domain.tsuzuki.catalog.diagnostics.recordCatalogProviderResult
import tachiyomi.domain.tsuzuki.catalog.diagnostics.recordCatalogProviderSet
import tachiyomi.domain.tsuzuki.catalog.diagnostics.toCatalogDiagnosticOutcome
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPage
import tachiyomi.domain.tsuzuki.catalog.model.CatalogPresentationProjection
import tachiyomi.domain.tsuzuki.catalog.model.CatalogQuery
import tachiyomi.domain.tsuzuki.catalog.model.CatalogScore
import tachiyomi.domain.tsuzuki.catalog.model.CatalogSort
import tachiyomi.domain.tsuzuki.catalog.model.SearchCreatorAliasGroup
import tachiyomi.domain.tsuzuki.catalog.model.applySearchDuplicateEvidence
import tachiyomi.domain.tsuzuki.catalog.model.applySearchDuplicateEvidenceWithGroups
import tachiyomi.domain.tsuzuki.catalog.model.canSeparateUnrefreshedCatalogRecord
import tachiyomi.domain.tsuzuki.catalog.model.catalogIdentityRecoveryGroups
import tachiyomi.domain.tsuzuki.catalog.model.collapseCorroboratedSearchDuplicates
import tachiyomi.domain.tsuzuki.catalog.model.conflictsCatalogOrigin
import tachiyomi.domain.tsuzuki.catalog.model.exactCatalogSearchName
import tachiyomi.domain.tsuzuki.catalog.model.mergeSearchCatalogItemsByVerifiedIdentity
import tachiyomi.domain.tsuzuki.catalog.model.mergeVerifiedNativeBibliographyMetadata
import tachiyomi.domain.tsuzuki.catalog.model.mergeVerifiedNativeRatingMetadata
import tachiyomi.domain.tsuzuki.catalog.model.prioritizeCatalogSearchResults
import tachiyomi.domain.tsuzuki.catalog.model.reconcileSearchIdentityGroupsAfterDetails
import tachiyomi.domain.tsuzuki.catalog.model.recoverVerifiedCatalogIdentity
import tachiyomi.domain.tsuzuki.catalog.model.safeExternalIdsOrNull
import tachiyomi.domain.tsuzuki.catalog.model.safeScores
import tachiyomi.domain.tsuzuki.catalog.model.searchDuplicateCandidateGroups
import tachiyomi.domain.tsuzuki.catalog.model.sparseManhuaNativeSearchHint
import tachiyomi.domain.tsuzuki.catalog.model.verifiesNativeCatalogDetail
import tachiyomi.domain.tsuzuki.catalog.model.withQuarantinedIdentity
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttribute
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttributeValue
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticCacheStatus
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticCreatorAliasQueryOutcome
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticEventName
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticOutcome
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticStage
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSubsystem
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticTrace
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticWorkflow
import tachiyomi.domain.tsuzuki.diagnostics.NoOpStructuredDiagnosticRecorder
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticRecorder
import tachiyomi.domain.tsuzuki.integration.CreatorAliasProvider
import tachiyomi.domain.tsuzuki.integration.CreatorCreditRole
import tachiyomi.domain.tsuzuki.integration.IntegrationRegistry
import tachiyomi.domain.tsuzuki.integration.TSUZUKI_INTEGRATION_ID
import tachiyomi.domain.tsuzuki.integration.interactor.ComputeTsuzukiRating
import tachiyomi.domain.tsuzuki.integration.model.CatalogRatingMatch
import tachiyomi.domain.tsuzuki.integration.model.ExternalRating
import tachiyomi.domain.tsuzuki.integration.model.IntegrationCapability
import tachiyomi.domain.tsuzuki.integration.model.RatingIdentityEvidence
import tachiyomi.domain.tsuzuki.integration.model.TsuzukiRatingSource
import tachiyomi.domain.tsuzuki.integration.model.matchRatingOnlyCandidate
import tachiyomi.domain.tsuzuki.integration.verifiedCatalogCreatorAliasGroups

data class SearchDuplicateEvidence(
    val details: Map<Pair<String, String>, CatalogItem> = emptyMap(),
    val creatorAliases: Map<Pair<String, String>, List<SearchCreatorAliasGroup>> = emptyMap(),
    /** Settings identity under which these details were fetched; null means legacy/untrusted. */
    val configurationFingerprint: String? = null,
)

@Inject
class SearchIntegrations(
    private val registry: IntegrationRegistry,
    private val diagnosticRecorder: StructuredDiagnosticRecorder,
    private val ratingEnrichmentCache: RatingEnrichmentCache = RatingEnrichmentCache(),
    private val baseSearchCache: BaseCatalogSearchCache = BaseCatalogSearchCache(),
) {

    /** Test-only convenience constructors; production injection must supply the real recorder. */
    internal constructor(registry: IntegrationRegistry) : this(
        registry = registry,
        diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
    )

    internal constructor(
        registry: IntegrationRegistry,
        ratingEnrichmentCache: RatingEnrichmentCache,
    ) : this(
        registry = registry,
        diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
        ratingEnrichmentCache = ratingEnrichmentCache,
    )

    internal constructor(
        registry: IntegrationRegistry,
        baseSearchCache: BaseCatalogSearchCache,
    ) : this(
        registry = registry,
        diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
        baseSearchCache = baseSearchCache,
    )

    internal constructor(
        registry: IntegrationRegistry,
        ratingEnrichmentCache: RatingEnrichmentCache,
        baseSearchCache: BaseCatalogSearchCache,
    ) : this(
        registry = registry,
        diagnosticRecorder = NoOpStructuredDiagnosticRecorder,
        ratingEnrichmentCache = ratingEnrichmentCache,
        baseSearchCache = baseSearchCache,
    )

    val detailRatingChanges get() = ratingEnrichmentCache.detailRatingChanges

    /** Apply only to final presentation rows, never to native identity reconciliation. */
    fun projectDetailRatings(items: List<CatalogItem>): List<CatalogItem> {
        val fingerprint = registry.configurationFingerprint()
        val activeProviderIds = registry.ratingsProviders().map { it.integrationId.value }.toSet()
        return items.map { item ->
            if (ratingEnrichmentCache.hasBlockedTransfers(item, fingerprint)) {
                val native = item.safeScores().filter {
                    it.provider == item.provider && it.provider in activeProviderIds
                }
                return@map item.copy(score = native.firstOrNull(), scores = native, tsuzukiRating = null)
            }
            val scores = ratingEnrichmentCache.detailRatingsFor(item, fingerprint) ?: return@map item
            val updated = item.copy(score = scores.firstOrNull(), scores = scores)
            updated.withRatingScores(updated.activeScores(activeProviderIds))
        }
    }

    private val ratingLookupGate = Semaphore(RATING_LOOKUP_CONCURRENCY)
    private val itemEnrichmentGate = Semaphore(ITEM_ENRICHMENT_CONCURRENCY)

    suspend fun execute(query: CatalogQuery): List<CatalogItem> {
        val fingerprint = registry.configurationFingerprint()
        val base = executeBaseNative(query)
        requireSearchConfiguration(fingerprint)
        val enriched = enrichRatings(base)
        requireSearchConfiguration(fingerprint)
        return consolidateEnrichedResults(enriched).also { requireSearchConfiguration(fingerprint) }
    }

    /** Reconcile mappings discovered during enrichment and compute the aggregate from merged scores. */
    fun consolidateEnrichedResults(items: List<CatalogItem>): List<CatalogItem> =
        consolidateEnrichedResults(items, emptyMap())

    fun consolidateEnrichedResults(
        items: List<CatalogItem>,
        nativeDetails: Map<Pair<String, String>, CatalogItem>,
        creatorAliases: Map<Pair<String, String>, List<SearchCreatorAliasGroup>> = emptyMap(),
    ): List<CatalogItem> = refreshProjectedRatings(
        mergeSearchCatalogItemsByVerifiedIdentity(
            reconcileSearchIdentityGroupsAfterDetails(items, nativeDetails, creatorAliases),
            creatorAliases,
        ),
    )

    /**
     * Refresh rating provenance after a projection has already decided which cards to display.
     * Do not merge again: Discover may intentionally separate conflicting editions.
     */
    fun refreshProjectedRatings(items: List<CatalogItem>): List<CatalogItem> {
        val activeProviderIds = registry.ratingsProviders().map { it.integrationId.value }.toSet()
        return items.map { item ->
            val safeItem = if (item.safeExternalIdsOrNull() == null) item.withQuarantinedIdentity() else item
            safeItem.withRatingScores(safeItem.activeScores(activeProviderIds))
        }
    }

    /**
     * Resolve only ambiguous search groups using the original provider's native ID.
     * Missing bibliographic facts are filled for presentation, never crosswalked by title.
     * Duplicate-evidence requests are independent of rating capability; sparse rating detail is separately
     * opt-in and bounded. All requests preserve cancellation.
     */
    suspend fun enrichSearchDuplicateEvidence(items: List<CatalogItem>): List<CatalogItem> =
        applySearchDuplicateEvidence(items, fetchSearchDuplicateEvidence(items).details, collapse = false)

    /**
     * Native detail facts may improve rating matching even when a row has no duplicate peer.
     * This path deliberately never copies external IDs or suppresses native candidates.
     */
    fun enrichSearchRatingMetadata(
        items: List<CatalogItem>,
        details: Map<Pair<String, String>, CatalogItem>,
    ): List<CatalogItem> = items.map { item ->
        val response = details[item.provider to item.providerId] ?: return@map item
        mergeVerifiedNativeRatingMetadata(item, response) ?: item
    }

    /** Keep verified native bibliography for materialization without importing comparison-only IDs. */
    fun enrichSearchNativeBibliography(
        item: CatalogItem,
        details: Map<Pair<String, String>, CatalogItem>,
    ): CatalogItem {
        val response = details[item.provider to item.providerId] ?: return item
        return mergeVerifiedNativeBibliographyMetadata(item, response) ?: item
    }

    suspend fun fetchSearchDuplicateEvidence(
        items: List<CatalogItem>,
        onDetailsReady: suspend (SearchDuplicateEvidence) -> Unit = {},
        trace: DiagnosticTrace? = null,
    ): SearchDuplicateEvidence =
        coroutineScope {
            val configurationFingerprint = registry.configurationFingerprint()
            val providers = uniqueSearchMetadataProviders()
            requireSearchConfiguration(configurationFingerprint)
            val groups = searchDuplicateCandidateGroups(items)
            // Only these providers publish explicit cross-catalog IDs on native details.
            // Hikka/Shikimori/AniList publish MAL; Kitsu also publishes AniList and MangaUpdates.
            val mappingNamespacesByProvider = mapOf(
                "shikimori" to setOf("mal"),
                "hikka" to setOf("mal"),
                "anilist" to setOf("mal"),
                "kitsu" to setOf("mal", "anilist", "mangaupdates"),
            )
            val mappingAnchorNamespaces = mappingNamespacesByProvider.values.flatten().toSet()
            val mappingAnchors = items.filter { item ->
                !item.hasIdentityConflict &&
                    item.providerId.isNotBlank() &&
                    item.externalIds[item.provider]?.let { it != item.providerId } != true &&
                    (
                        item.provider in mappingAnchorNamespaces ||
                            item.externalIds.any { (namespace, id) ->
                                namespace in mappingAnchorNamespaces &&
                                    id.isNotBlank()
                            }
                        )
            }
            fun canAcquireMapping(candidate: CatalogItem, peer: CatalogItem, allowUnpublishedPeer: Boolean): Boolean {
                val supportedNamespaces = mappingNamespacesByProvider[candidate.provider] ?: return false
                if (candidate.provider == peer.provider && candidate.providerId == peer.providerId) return false
                if (candidate.hasIdentityConflict || peer.hasIdentityConflict ||
                    candidate.providerId.isBlank() || peer.providerId.isBlank()
                ) {
                    return false
                }
                if (candidate.externalIds[candidate.provider]?.let { it != candidate.providerId } == true ||
                    peer.externalIds[peer.provider]?.let { it != peer.providerId } == true
                ) {
                    return false
                }
                val candidateIds = candidate.externalIds + (candidate.provider to candidate.providerId)
                val peerIds = peer.externalIds + (peer.provider to peer.providerId)
                val hasConflictingIdentityClaim = candidateIds.any { (provider, id) ->
                    peerIds[provider]?.let { it != id } == true
                } || peerIds.any { (provider, id) ->
                    candidateIds[provider]?.let { it != id } == true
                }
                if (hasConflictingIdentityClaim || conflictsCatalogOrigin(candidate, peer)) return false
                if (
                    candidate.format != CatalogItemFormat.UNKNOWN &&
                    peer.format != CatalogItemFormat.UNKNOWN &&
                    candidate.format != peer.format
                ) {
                    return false
                }
                val peerNamespaces = mappingNamespacesByProvider[peer.provider].orEmpty()
                return supportedNamespaces.any { namespace ->
                    candidateIds[namespace].isNullOrBlank() &&
                        (!peerIds[namespace].isNullOrBlank() || (allowUnpublishedPeer && namespace in peerNamespaces))
                }
            }
            val groupedMappingCandidates = groups.flatMap { indices ->
                val rows = indices.map { items[it] }
                rows.filter { candidate ->
                    rows.any { peer -> canAcquireMapping(candidate, peer, allowUnpublishedPeer = true) }
                }
            }
            // A translated native title may not share a search-title bucket with its peer.
            // Outside a title group, acquire only when another row already publishes a
            // compatible identity namespace. Inside a group, two capable providers can
            // independently publish the same crosswalk even without a MAL/AniList/MU row.
            val ungroupedMappingCandidates = if (mappingAnchors.isEmpty()) {
                emptyList()
            } else {
                items.filter { candidate ->
                    mappingAnchors.any { anchor -> canAcquireMapping(candidate, anchor, allowUnpublishedPeer = false) }
                }
            }
            val mappingCandidates = (groupedMappingCandidates + ungroupedMappingCandidates)
                .distinctBy { it.provider to it.providerId }
                .filter { it.provider in providers }
            val unresolvedGroups = groups.filter { indices ->
                collapseCorroboratedSearchDuplicates(indices.map { items[it] }).size > 1
            }
            val sparseCandidates = unresolvedGroups.flatten().distinct().map { items[it] }.filter { item ->
                item.provider in providers && (
                    (item.authors + item.artists).none(String::isNotBlank) || item.startDate.isNullOrBlank() ||
                        (item.chapterCount?.let { it > 0 } != true && item.volumeCount?.let { it > 0 } != true)
                    )
            }
            // A lone sparse result has no duplicate group to trigger native detail
            // acquisition. Rating-only matching needs a creator or a publication year;
            // fetch at most two rows missing either fact so details can safely improve
            // the later rating pass without turning Search into an unbounded detail crawl.
            val ratingProviderIds = registry.ratingsProviders().map { it.integrationId.value }.toSet()
            val ratingCandidates = if (ratingProviderIds.isEmpty()) {
                emptyList()
            } else {
                items.filter { item ->
                    val hasCreator = (item.authors + item.artists).any(String::isNotBlank)
                    val hasYear = item.startDate?.take(4)?.toIntOrNull()?.let { it in 1800..2200 } == true
                    item.provider in providers &&
                        !item.hasIdentityConflict &&
                        item.title.isNotBlank() &&
                        (!hasCreator || !hasYear) &&
                        ratingProviderIds.any { providerId ->
                            providerId != item.provider && item.externalIds[providerId].isNullOrBlank()
                        }
                }.sortedByDescending { item ->
                    val missingCreator = (item.authors + item.artists).none(String::isNotBlank)
                    val missingYear = item.startDate?.take(4)?.toIntOrNull()?.let { it in 1800..2200 } != true
                    (if (missingCreator) 1 else 0) + (if (missingYear) 1 else 0)
                }.take(2)
            }
            // Recovery requires a complete fresh set, including rich native rows.
            // Reserve complete quarantined groups before spending the existing
            // eight-request budget on individual sparse or rating-only candidates.
            val recoveryCandidates = mutableListOf<CatalogItem>()
            val recoveryGroups = catalogIdentityRecoveryGroups(items)
            recoveryGroups.forEach { indices ->
                val rows = indices.map(items::get).distinctBy { it.provider to it.providerId }
                if (rows.any(CatalogItem::hasIdentityConflict) &&
                    rows.size <= 8 - recoveryCandidates.size &&
                    rows.all { it.provider in providers }
                ) {
                    recoveryCandidates.addAll(rows)
                }
            }
            // A missing provider or a large title group must not suppress a
            // fully verifiable component that is positively distinct from every
            // outside row. Spend only the remaining original request budget.
            recoveryGroups.forEach { indices ->
                val rows = indices.map(items::get).distinctBy { it.provider to it.providerId }
                if (rows.none(CatalogItem::hasIdentityConflict)) return@forEach
                val reserved = recoveryCandidates.map { it.provider to it.providerId }.toSet()
                val pending = rows.indices.toMutableSet()
                while (pending.isNotEmpty()) {
                    val component = mutableListOf(pending.first())
                    pending.remove(component.first())
                    var cursor = 0
                    while (cursor < component.size) {
                        val current = rows[component[cursor++]]
                        val connected = pending.filter { !canSeparateUnrefreshedCatalogRecord(current, rows[it]) }
                        component.addAll(connected)
                        pending.removeAll(connected.toSet())
                    }
                    val members = component.map(rows::get)
                    if (members.size < 2 || members.none(CatalogItem::hasIdentityConflict)) continue
                    if (members.map { it.provider }.distinct().size < 2) continue
                    if (members.any { it.provider !in providers || (it.provider to it.providerId) in reserved }) {
                        continue
                    }
                    if (members.size > 8 - recoveryCandidates.size) continue
                    recoveryCandidates.addAll(members)
                }
            }
            val candidates = (recoveryCandidates + mappingCandidates + sparseCandidates + ratingCandidates)
                .distinctBy { it.provider to it.providerId }.take(8)
            val gate = Semaphore(3)
            val details = candidates.map { item ->
                async {
                    val startedAtNanos = System.nanoTime()
                    var thrown: Throwable? = null
                    val result: Result<CatalogItem>? = gate.withPermit {
                        requireSearchConfiguration(configurationFingerprint)
                        withTimeoutOrNull(8_000L) {
                            try {
                                providers.getValue(item.provider).getDetails(item.providerId)
                            } catch (error: CancellationException) {
                                throw error
                            } catch (error: Exception) {
                                thrown = error
                                null
                            }
                        }
                    }
                    val error = thrown ?: result?.exceptionOrNull()
                    if (error is CancellationException || error is Error) throw error
                    val response = result?.getOrNull()
                    val identityVerified = response != null && verifiesNativeCatalogDetail(item, response)
                    if (trace != null && diagnosticRecorder.detailedCaptureActive) {
                        val attributes = buildMap {
                            put(DiagnosticAttribute.PROVIDER_ID, DiagnosticAttributeValue.Text(item.provider))
                            put(DiagnosticAttribute.IDENTITY_VERIFIED, DiagnosticAttributeValue.Flag(identityVerified))
                            response?.let {
                                put(
                                    DiagnosticAttribute.CREATOR_COUNT,
                                    DiagnosticAttributeValue.Number(it.authors.size.toLong()),
                                )
                                put(
                                    DiagnosticAttribute.ARTIST_COUNT,
                                    DiagnosticAttributeValue.Number(it.artists.size.toLong()),
                                )
                            }
                            diagnosticRecorder.catalogItemReference(item.provider, item.providerId)?.let { reference ->
                                put(DiagnosticAttribute.CATALOG_ITEM_REF, DiagnosticAttributeValue.Text(reference))
                            }
                        }
                        trace.child().event(
                            subsystem = DiagnosticSubsystem.CATALOG,
                            name = DiagnosticEventName.CATALOG_DETAIL_RESULT,
                            stage = DiagnosticStage.MATCH,
                            outcome = when {
                                result == null && thrown == null -> DiagnosticOutcome.TIMEOUT
                                error != null -> error.toCatalogDiagnosticOutcome()
                                response == null -> DiagnosticOutcome.EMPTY
                                !identityVerified -> DiagnosticOutcome.REJECTED
                                else -> DiagnosticOutcome.SUCCEEDED
                            },
                            durationMillis = (System.nanoTime() - startedAtNanos).div(1_000_000L).coerceAtLeast(0L),
                            attributes = attributes,
                        )
                    }
                    response?.let { (item.provider to item.providerId) to it }
                }
            }.awaitAll().filterNotNull().toMap()
            requireSearchConfiguration(configurationFingerprint)
            // Native details can settle duplicates without waiting for the separate alias phase.
            if (details.isNotEmpty()) {
                onDetailsReady(
                    SearchDuplicateEvidence(
                        details = details,
                        configurationFingerprint = configurationFingerprint,
                    ),
                )
            }
            requireSearchConfiguration(configurationFingerprint)
            val aliases = fetchVerifiedCreatorAliases(items, details, trace = trace)
            requireSearchConfiguration(configurationFingerprint)
            SearchDuplicateEvidence(details, aliases, configurationFingerprint)
        }

    /**
     * Reuse already acquired native details to obtain source-attested creator aliases.
     * This keeps smoke and normal Search on the same role-aware comparison path
     * without issuing duplicate detail requests or persisting aliases as credits.
     */
    suspend fun fetchVerifiedCreatorAliases(
        items: List<CatalogItem>,
        details: Map<Pair<String, String>, CatalogItem>,
        existing: Map<Pair<String, String>, List<SearchCreatorAliasGroup>> = emptyMap(),
        trace: DiagnosticTrace? = null,
    ): Map<Pair<String, String>, List<SearchCreatorAliasGroup>> = coroutineScope {
        val configurationFingerprint = registry.configurationFingerprint()
        val providers = uniqueSearchMetadataProviders()
        requireSearchConfiguration(configurationFingerprint)
        // Explicit quarantined crosswalks can connect translated titles or
        // records with unknown format that never enter visual duplicate groups.
        // Give their verified native details the first share of the existing
        // four-request budget; aliases still cannot establish a work identity.
        val unresolvedIdentityGroups = catalogIdentityRecoveryGroups(items).filter { indices ->
            val rows = indices.map(items::get)
            rows.any { (it.provider to it.providerId) in details } &&
                recoverVerifiedCatalogIdentity(rows, details) == null
        }
        val unresolvedGroups = searchDuplicateCandidateGroups(items).filter { indices ->
            applySearchDuplicateEvidence(indices.map { items[it] }, details, collapse = true).size > 1
        }
        val unresolvedIndices = (unresolvedIdentityGroups + unresolvedGroups).flatten().distinct()
        val aliasCandidates = unresolvedIndices.map { items[it] }.mapNotNull { item ->
            val key = item.provider to item.providerId
            if (key in existing) return@mapNotNull null
            val provider = providers[item.provider] as? CreatorAliasProvider ?: return@mapNotNull null
            val detail = details[item.provider to item.providerId] ?: item
            if (detail.hasIdentityConflict || !verifiesNativeCatalogDetail(item, detail)) {
                return@mapNotNull null
            }
            if (detail.authors.isEmpty() && detail.artists.isEmpty()) return@mapNotNull null
            detail to provider
        }.distinctBy { (item, _) -> item.provider to item.providerId }.take(4)
        if (trace != null && diagnosticRecorder.detailedCaptureActive) {
            trace.child().event(
                subsystem = DiagnosticSubsystem.CATALOG,
                name = DiagnosticEventName.CATALOG_CREATOR_ALIAS_BATCH,
                stage = DiagnosticStage.MATCH,
                outcome = if (aliasCandidates.isEmpty()) DiagnosticOutcome.EMPTY else DiagnosticOutcome.CANDIDATES,
                attributes = mapOf(
                    DiagnosticAttribute.CREATOR_ALIAS_CANDIDATE_COUNT to
                        DiagnosticAttributeValue.Number(aliasCandidates.size.toLong()),
                ),
            )
        }
        data class AliasFetchResult(
            val groups: List<SearchCreatorAliasGroup>,
            val outcome: DiagnosticCreatorAliasQueryOutcome,
        )
        val gate = Semaphore(3)
        aliasCandidates.map { (item, provider) ->
            async {
                val startedAtNanos = System.nanoTime()
                val fetched = gate.withPermit {
                    requireSearchConfiguration(configurationFingerprint)
                    withTimeoutOrNull(8_000L) {
                        try {
                            val result = provider.creatorAliases(item.providerId)
                            val failure = result.exceptionOrNull()
                            if (failure is CancellationException) throw failure
                            if (failure != null) {
                                AliasFetchResult(emptyList(), DiagnosticCreatorAliasQueryOutcome.FAILED)
                            } else {
                                val evidence = result.getOrNull().orEmpty()
                                val credits = item.authors.map { CreatorCreditRole.AUTHOR to it } +
                                    item.artists.map { CreatorCreditRole.ARTIST to it }
                                val groups = verifiedCatalogCreatorAliasGroups(item.providerId, credits, evidence)
                                    .flatMap { group ->
                                        group.credits.map { it.first }.distinct().map { role ->
                                            SearchCreatorAliasGroup(role, group.names)
                                        }
                                    }
                                val outcome = when {
                                    evidence.isEmpty() -> DiagnosticCreatorAliasQueryOutcome.EMPTY
                                    groups.isEmpty() -> DiagnosticCreatorAliasQueryOutcome.REJECTED
                                    else -> DiagnosticCreatorAliasQueryOutcome.SUCCEEDED
                                }
                                AliasFetchResult(groups, outcome)
                            }
                        } catch (error: CancellationException) {
                            throw error
                        } catch (_: Exception) {
                            AliasFetchResult(emptyList(), DiagnosticCreatorAliasQueryOutcome.FAILED)
                        }
                    }
                }
                val result = fetched ?: AliasFetchResult(
                    emptyList(),
                    DiagnosticCreatorAliasQueryOutcome.TIMEOUT,
                )
                if (trace != null && diagnosticRecorder.detailedCaptureActive) {
                    val attributes = buildMap {
                        diagnosticRecorder.catalogItemReference(item.provider, item.providerId)?.let {
                            put(DiagnosticAttribute.CATALOG_ITEM_REF, DiagnosticAttributeValue.Text(it))
                        }
                        put(DiagnosticAttribute.PROVIDER_ID, DiagnosticAttributeValue.Text(item.provider))
                        put(
                            DiagnosticAttribute.CREATOR_ALIAS_GROUP_COUNT,
                            DiagnosticAttributeValue.Number(result.groups.size.toLong()),
                        )
                        put(
                            DiagnosticAttribute.CREATOR_ALIAS_NAME_COUNT,
                            DiagnosticAttributeValue.Number(result.groups.sumOf { it.names.size }.toLong()),
                        )
                        put(
                            DiagnosticAttribute.CREATOR_ALIAS_QUERY_OUTCOME,
                            DiagnosticAttributeValue.Code(result.outcome),
                        )
                    }
                    val outcome = when (result.outcome) {
                        DiagnosticCreatorAliasQueryOutcome.SUCCEEDED -> DiagnosticOutcome.SUCCEEDED
                        DiagnosticCreatorAliasQueryOutcome.EMPTY -> DiagnosticOutcome.EMPTY
                        DiagnosticCreatorAliasQueryOutcome.REJECTED -> DiagnosticOutcome.REJECTED
                        DiagnosticCreatorAliasQueryOutcome.TIMEOUT -> DiagnosticOutcome.TIMEOUT
                        DiagnosticCreatorAliasQueryOutcome.FAILED -> DiagnosticOutcome.FAILED
                    }
                    trace.child().event(
                        subsystem = DiagnosticSubsystem.CATALOG,
                        name = DiagnosticEventName.CATALOG_CREATOR_ALIAS_RESULT,
                        stage = DiagnosticStage.MATCH,
                        outcome = outcome,
                        durationMillis = (System.nanoTime() - startedAtNanos).div(1_000_000L).coerceAtLeast(0L),
                        attributes = attributes,
                    )
                }
                (item.provider to item.providerId) to result.groups
            }
        }.awaitAll().toMap().also { requireSearchConfiguration(configurationFingerprint) }
    }

    fun projectSearchResults(
        items: List<CatalogItem>,
        evidence: SearchDuplicateEvidence,
    ): List<CatalogItem> = projectSearchResultsWithGroups(items, evidence).items

    fun projectSearchResultsWithGroups(
        items: List<CatalogItem>,
        evidence: SearchDuplicateEvidence,
    ): CatalogPresentationProjection = applySearchDuplicateEvidenceWithGroups(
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
        val fingerprint = registry.configurationFingerprint()
        val original = executeBaseProgressivelySingleQuery(query, onVisibleItems)
        requireSearchConfiguration(fingerprint)
        if (query.offset != 0 || query.sort != CatalogSort.RELEVANCE) return original
        val target = query.query ?: return original
        val hint = sparseManhuaNativeSearchHint(target, original) ?: return original
        // The source-attested native spelling is only a retrieval hint. Keep the
        // original search results and never infer a published crosswalk from it.
        val additional = withTimeoutOrNull(5_000L) {
            executeBaseProgressivelySingleQuery(query.copy(query = hint)) { }
        }.orEmpty()
        requireSearchConfiguration(fingerprint)
        val known = original.map { it.provider to it.providerId }.toSet()
        val discovered = additional.filter {
            (it.provider to it.providerId) !in known &&
                exactCatalogSearchName(target, it) &&
                exactCatalogSearchName(hint, it)
        }.toMutableList()
        // MangaUpdates search summaries omit associated titles even when the
        // independent native detail publishes both exact names. Rank is only
        // a bounded retrieval hint; the native detail must attest the names.
        if (discovered.none { it.provider == "mangaupdates" }) {
            val nativeSummaries = additional.asSequence()
                .filter { it.provider == "mangaupdates" && (it.provider to it.providerId) !in known }
                .distinctBy(CatalogItem::providerId)
                .sortedByDescending { exactCatalogSearchName(hint, it) || exactCatalogSearchName(target, it) }
                .take(3)
                .toList()
            val owner = registry.metadataProviders().singleOrNull { it.integrationId.value == "mangaupdates" }
            if (owner != null && nativeSummaries.isNotEmpty()) {
                // Rank is a retrieval hint only. A lower-ranked summary can hold
                // the exact native record. Retain every independently verified
                // candidate in the bounded batch; never select one by rank.
                val details = coroutineScope {
                    nativeSummaries.map { summary ->
                        async {
                            requireSearchConfiguration(fingerprint)
                            val detail = withTimeoutOrNull(3_000L) {
                                try {
                                    owner.getDetails(summary.providerId).getOrThrow()
                                } catch (error: CancellationException) {
                                    throw error
                                } catch (_: Exception) {
                                    null
                                }
                            }
                            detail?.takeIf {
                                verifiesNativeCatalogDetail(summary, it) &&
                                    it.format == CatalogItemFormat.MANHUA &&
                                    !it.hasIdentityConflict && !it.identityConflict &&
                                    it.safeExternalIdsOrNull() != null && it.authors.any(String::isNotBlank) &&
                                    exactCatalogSearchName(target, it) && exactCatalogSearchName(hint, it)
                            }
                        }
                    }.awaitAll().filterNotNull()
                }
                requireSearchConfiguration(fingerprint)
                discovered += details
            }
        }
        if (discovered.isEmpty()) return original
        val combined = original + discovered.distinctBy { it.provider to it.providerId }
        onVisibleItems(projectBaseItems(query, combined))
        requireSearchConfiguration(fingerprint)
        return combined
    }

    private suspend fun executeBaseProgressivelySingleQuery(
        query: CatalogQuery,
        onVisibleItems: suspend (List<CatalogItem>) -> Unit,
    ): List<CatalogItem> {
        val configurationFingerprint = registry.configurationFingerprint()
        val providers = registry.searchProviders()
        requireSearchConfiguration(configurationFingerprint)
        val trace = DiagnosticTrace.start(
            recorder = diagnosticRecorder,
            workflow = DiagnosticWorkflow.CATALOG_SEARCH,
            subsystem = DiagnosticSubsystem.CATALOG,
        )
        trace.recordCatalogProviderSet(
            providerIds = providers.map { it.integrationId.value },
            stage = DiagnosticStage.SEARCH,
        )
        if (providers.isEmpty()) {
            trace.child().event(
                subsystem = DiagnosticSubsystem.CATALOG,
                name = DiagnosticEventName.WORKFLOW_COMPLETED,
                stage = DiagnosticStage.COMPLETE,
                outcome = DiagnosticOutcome.EMPTY,
            )
            return emptyList()
        }
        val cacheKey = baseSearchCacheKey(query, providers.map { it.integrationId.value }, configurationFingerprint)
        baseSearchCache.get(cacheKey)?.let { cachedNativeItems ->
            requireSearchConfiguration(configurationFingerprint)
            trace.child().event(
                subsystem = DiagnosticSubsystem.CATALOG,
                name = DiagnosticEventName.CACHE_LOOKUP,
                stage = DiagnosticStage.SEARCH,
                outcome = DiagnosticOutcome.REUSED,
                attributes = mapOf(
                    DiagnosticAttribute.CACHE_STATUS to DiagnosticAttributeValue.Code(DiagnosticCacheStatus.HIT),
                    DiagnosticAttribute.ITEM_COUNT to DiagnosticAttributeValue.Number(cachedNativeItems.size.toLong()),
                ),
            )
            onVisibleItems(projectBaseItems(query, cachedNativeItems))
            requireSearchConfiguration(configurationFingerprint)
            trace.child().event(
                subsystem = DiagnosticSubsystem.CATALOG,
                name = DiagnosticEventName.WORKFLOW_COMPLETED,
                stage = DiagnosticStage.COMPLETE,
                outcome = DiagnosticOutcome.REUSED,
                attributes = mapOf(
                    DiagnosticAttribute.ITEM_COUNT to DiagnosticAttributeValue.Number(cachedNativeItems.size.toLong()),
                ),
            )
            return cachedNativeItems
        }

        val loaded = try {
            computeBase(query, providers, configurationFingerprint, trace, onVisibleItems)
        } catch (error: Throwable) {
            trace.child().event(
                subsystem = DiagnosticSubsystem.CATALOG,
                name = DiagnosticEventName.WORKFLOW_COMPLETED,
                stage = DiagnosticStage.COMPLETE,
                outcome = error.toCatalogDiagnosticOutcome(),
            )
            throw error
        }
        requireSearchConfiguration(configurationFingerprint)
        if (loaded.cacheable) {
            baseSearchCache.put(cacheKey, loaded.items)
        }
        requireSearchConfiguration(configurationFingerprint)
        trace.child().event(
            subsystem = DiagnosticSubsystem.CATALOG,
            name = DiagnosticEventName.WORKFLOW_COMPLETED,
            stage = DiagnosticStage.COMPLETE,
            outcome = if (loaded.cacheable) DiagnosticOutcome.SUCCEEDED else DiagnosticOutcome.PARTIAL,
            attributes = mapOf(
                DiagnosticAttribute.ITEM_COUNT to DiagnosticAttributeValue.Number(loaded.items.size.toLong()),
            ),
        )
        return loaded.items
    }

    private suspend fun executeBaseNative(query: CatalogQuery): List<CatalogItem> {
        val configurationFingerprint = registry.configurationFingerprint()
        val providers = registry.searchProviders()
        requireSearchConfiguration(configurationFingerprint)
        val trace = DiagnosticTrace.start(
            recorder = diagnosticRecorder,
            workflow = DiagnosticWorkflow.CATALOG_SEARCH,
            subsystem = DiagnosticSubsystem.CATALOG,
        )
        trace.recordCatalogProviderSet(
            providerIds = providers.map { it.integrationId.value },
            stage = DiagnosticStage.SEARCH,
        )
        if (providers.isEmpty()) {
            trace.child().event(
                subsystem = DiagnosticSubsystem.CATALOG,
                name = DiagnosticEventName.WORKFLOW_COMPLETED,
                stage = DiagnosticStage.COMPLETE,
                outcome = DiagnosticOutcome.EMPTY,
            )
            return emptyList()
        }
        val cacheKey = baseSearchCacheKey(query, providers.map { it.integrationId.value }, configurationFingerprint)
        val items = try {
            baseSearchCache.getOrFetch(cacheKey) {
                computeBase(query, providers, configurationFingerprint, trace) { }
            }.also { requireSearchConfiguration(configurationFingerprint) }
        } catch (error: Throwable) {
            trace.child().event(
                subsystem = DiagnosticSubsystem.CATALOG,
                name = DiagnosticEventName.WORKFLOW_COMPLETED,
                stage = DiagnosticStage.COMPLETE,
                outcome = error.toCatalogDiagnosticOutcome(),
            )
            throw error
        }
        trace.child().event(
            subsystem = DiagnosticSubsystem.CATALOG,
            name = DiagnosticEventName.WORKFLOW_COMPLETED,
            stage = DiagnosticStage.COMPLETE,
            outcome = DiagnosticOutcome.SUCCEEDED,
            attributes = mapOf(
                DiagnosticAttribute.ITEM_COUNT to DiagnosticAttributeValue.Number(items.size.toLong()),
            ),
        )
        return items
    }

    private suspend fun computeBase(
        query: CatalogQuery,
        providers: List<tachiyomi.domain.tsuzuki.integration.SearchProvider>,
        configurationFingerprint: String,
        trace: DiagnosticTrace,
        onItems: suspend (List<CatalogItem>) -> Unit,
    ): BaseCatalogSearchCache.LoadResult = coroutineScope {
        requireSearchConfiguration(configurationFingerprint)
        val providerItems = MutableList<List<CatalogItem>?>(providers.size) { null }
        var complete = true
        val pending = providers.mapIndexed { index, provider ->
            async {
                requireSearchConfiguration(configurationFingerprint)
                val startedAtNanos = System.nanoTime()
                val result = try {
                    provider.search(query)
                } catch (error: CancellationException) {
                    trace.recordCatalogProviderResult(
                        providerId = provider.integrationId.value,
                        stage = DiagnosticStage.SEARCH,
                        outcome = error.toCatalogDiagnosticOutcome(),
                        candidateCount = 0,
                        durationMillis = (System.nanoTime() - startedAtNanos).div(1_000_000L).coerceAtLeast(0L),
                    )
                    throw error
                } catch (error: Exception) {
                    // A provider may throw before returning its Result. Treat
                    // ordinary exceptions like returned failures so healthy
                    // siblings survive and the incomplete page is not cached.
                    Result.failure(error)
                }
                val error = result.exceptionOrNull()
                if (error is Error) throw error
                if (error is CancellationException) {
                    trace.recordCatalogProviderResult(
                        providerId = provider.integrationId.value,
                        stage = DiagnosticStage.SEARCH,
                        outcome = error.toCatalogDiagnosticOutcome(),
                        candidateCount = 0,
                        durationMillis = (System.nanoTime() - startedAtNanos).div(1_000_000L).coerceAtLeast(0L),
                    )
                    throw error
                }
                val items = result.getOrElse { CatalogPage(items = emptyList(), hasNextPage = false) }.items
                trace.recordCatalogProviderResult(
                    providerId = provider.integrationId.value,
                    stage = DiagnosticStage.SEARCH,
                    outcome = when {
                        error != null -> error.toCatalogDiagnosticOutcome()
                        items.isEmpty() -> DiagnosticOutcome.EMPTY
                        else -> DiagnosticOutcome.SUCCEEDED
                    },
                    candidateCount = items.size,
                    durationMillis = (System.nanoTime() - startedAtNanos).div(1_000_000L).coerceAtLeast(0L),
                )
                Triple(
                    index,
                    items,
                    result.isSuccess,
                )
            }
        }.toMutableList()

        var nativeItems = emptyList<CatalogItem>()
        while (pending.isNotEmpty()) {
            val (completed, result) = awaitNext(pending)
            requireSearchConfiguration(configurationFingerprint)
            pending.remove(completed)
            val (index, items, succeeded) = result
            complete = complete && succeeded
            providerItems[index] = items
            nativeItems = providerItems.filterNotNull().flatten()
            onItems(projectBaseItems(query, nativeItems))
            requireSearchConfiguration(configurationFingerprint)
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
        mergeSearchCatalogItemsByVerifiedIdentity(nativeItems),
    )

    private fun baseSearchCacheKey(
        query: CatalogQuery,
        providerIds: List<String>,
        configurationFingerprint: String,
    ) = BaseCatalogSearchCache.Key(
        query = query,
        providerIds = providerIds,
        configurationFingerprint = configurationFingerprint,
    )

    private fun uniqueSearchMetadataProviders() = registry.metadataProviders()
        .groupBy { it.integrationId.value }
        .mapNotNull { (id, providers) -> providers.singleOrNull()?.let { id to it } }
        .toMap()

    private fun requireSearchConfiguration(expected: String) {
        if (registry.configurationFingerprint() != expected) {
            throw CancellationException("Catalog integration configuration changed")
        }
    }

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
    ): List<CatalogItem> = enrichRatingsProgressively(items, emptyList(), onItem)

    /**
     * Additional native rows participate in local rating comparison only.
     * They are not scheduled for network enrichment or emitted to the caller.
     */
    suspend fun enrichRatingsProgressively(
        items: List<CatalogItem>,
        additionalCandidates: List<CatalogItem>,
        onItem: suspend (index: Int, item: CatalogItem) -> Unit,
    ): List<CatalogItem> = coroutineScope {
        val configurationFingerprint = registry.configurationFingerprint()
        val providers = registry.ratingsProviders()
        fun configurationCurrent(): Boolean =
            registry.configurationFingerprint() == configurationFingerprint

        val trace = DiagnosticTrace.start(
            recorder = diagnosticRecorder,
            workflow = DiagnosticWorkflow.CATALOG_RATING_ENRICHMENT,
            subsystem = DiagnosticSubsystem.CATALOG,
        )
        trace.recordCatalogProviderSet(
            providerIds = providers.map { it.integrationId.value },
            stage = DiagnosticStage.LOOKUP,
        )
        suspend fun restoreCurrentRatings(): List<CatalogItem> {
            // Restore the original native rows, not crosswalks acquired by the
            // obsolete operation. A subsequent settings change belongs to the
            // caller's configuration observer.
            val restored = refreshProjectedRatings(items)
            restored.forEachIndexed { index, item -> onItem(index, item) }
            trace.child().event(
                subsystem = DiagnosticSubsystem.CATALOG,
                name = DiagnosticEventName.WORKFLOW_COMPLETED,
                stage = DiagnosticStage.COMPLETE,
                outcome = DiagnosticOutcome.REJECTED,
            )
            return restored
        }

        if (!configurationCurrent()) return@coroutineScope restoreCurrentRatings()
        if (providers.isEmpty()) {
            val cleared = items.map { item ->
                val safeItem = if (item.safeExternalIdsOrNull() == null) item.withQuarantinedIdentity() else item
                safeItem.copy(
                    score = null,
                    scores = emptyList(),
                    tsuzukiRating = null,
                )
            }
            for ((index, item) in cleared.withIndex()) {
                if (!configurationCurrent()) return@coroutineScope restoreCurrentRatings()
                onItem(index, item)
            }
            if (!configurationCurrent()) return@coroutineScope restoreCurrentRatings()
            trace.child().event(
                subsystem = DiagnosticSubsystem.CATALOG,
                name = DiagnosticEventName.WORKFLOW_COMPLETED,
                stage = DiagnosticStage.COMPLETE,
                outcome = DiagnosticOutcome.EMPTY,
                attributes = mapOf(
                    DiagnosticAttribute.ITEM_COUNT to DiagnosticAttributeValue.Number(items.size.toLong()),
                ),
            )
            return@coroutineScope cleared
        }

        val activeProviderIds = providers.map { it.integrationId.value }.toSet()
        val publishMutex = Mutex()

        val preparedItems = items.map { item ->
            val safeItem = if (item.safeExternalIdsOrNull() == null) item.withQuarantinedIdentity() else item
            safeItem.withRatingScores(safeItem.activeScores(activeProviderIds))
        }
        preparedItems.forEachIndexed { index, prepared ->
            if (prepared != items[index] && configurationCurrent()) {
                onItem(index, prepared)
            }
        }

        val preparedPeers = additionalCandidates.map { item ->
            val safeItem = if (item.safeExternalIdsOrNull() == null) item.withQuarantinedIdentity() else item
            safeItem.withRatingScores(safeItem.activeScores(activeProviderIds))
        }
        val candidatesByProvider = (preparedItems + preparedPeers).groupBy(CatalogItem::provider)
        val enrichedItems = preparedItems.toMutableList()
        try {
            preparedItems.indices
                .map { index ->
                    async {
                        var lastPublished = preparedItems[index]
                        suspend fun publish(updated: CatalogItem) {
                            if (updated != lastPublished) {
                                publishMutex.withLock {
                                    if (configurationCurrent()) {
                                        onItem(index, updated)
                                        lastPublished = updated
                                    }
                                }
                            }
                        }
                        val enriched = itemEnrichmentGate.withPermit {
                            if (!configurationCurrent()) return@withPermit preparedItems[index]
                            enrichRatingItem(
                                item = preparedItems[index],
                                candidatesByProvider = candidatesByProvider,
                                providers = providers,
                                activeProviderIds = activeProviderIds,
                                configurationFingerprint = configurationFingerprint,
                                semaphore = ratingLookupGate,
                                trace = trace,
                                onPartial = ::publish,
                            )
                        }
                        publish(enriched)
                        index to enriched
                    }
                }
                .awaitAll()
                .forEach { (index, enriched) ->
                    enrichedItems[index] = enriched
                }
        } catch (error: Throwable) {
            trace.child().event(
                subsystem = DiagnosticSubsystem.CATALOG,
                name = DiagnosticEventName.WORKFLOW_COMPLETED,
                stage = DiagnosticStage.COMPLETE,
                outcome = error.toCatalogDiagnosticOutcome(),
            )
            throw error
        }
        if (!configurationCurrent()) return@coroutineScope restoreCurrentRatings()
        trace.child().event(
            subsystem = DiagnosticSubsystem.CATALOG,
            name = DiagnosticEventName.WORKFLOW_COMPLETED,
            stage = DiagnosticStage.COMPLETE,
            outcome = DiagnosticOutcome.SUCCEEDED,
            attributes = mapOf(
                DiagnosticAttribute.ITEM_COUNT to DiagnosticAttributeValue.Number(enrichedItems.size.toLong()),
                DiagnosticAttribute.ACCEPTED_COUNT to DiagnosticAttributeValue.Number(
                    enrichedItems.count { it.scores.isNotEmpty() || it.score != null }.toLong(),
                ),
                DiagnosticAttribute.REJECTED_COUNT to DiagnosticAttributeValue.Number(
                    enrichedItems.count { it.scores.isEmpty() && it.score == null }.toLong(),
                ),
            ),
        )
        enrichedItems
    }

    private suspend fun enrichRatingItem(
        item: CatalogItem,
        candidatesByProvider: Map<String, List<CatalogItem>>,
        providers: List<tachiyomi.domain.tsuzuki.integration.RatingsProvider>,
        activeProviderIds: Set<String>,
        configurationFingerprint: String,
        semaphore: Semaphore,
        trace: DiagnosticTrace,
        onPartial: suspend (CatalogItem) -> Unit,
    ): CatalogItem = coroutineScope {
        // A quarantined row must not acquire new crosswalks from rating enrichment.
        if (item.hasIdentityConflict) {
            recordCatalogRatingSummary(trace, item, item)
            return@coroutineScope item
        }
        val existingScores = item.activeScores(activeProviderIds)
        val existingProviders = existingScores.map(CatalogScore::provider).toSet()
        val providersNeedingRating = providers.filterNot { provider ->
            provider.integrationId.value in existingProviders
        }

        val itemReference = diagnosticRecorder.catalogItemReference(item.provider, item.providerId)
        val resolvedIdentities = providersNeedingRating
            .map { provider ->
                async {
                    val startedAtNanos = System.nanoTime()
                    val result = try {
                        semaphore.withPermit {
                            if (registry.configurationFingerprint() != configurationFingerprint) {
                                return@withPermit Result.success(emptyMap())
                            }
                            ratingEnrichmentCache.resolveExternalIds(
                                item = item,
                                provider = provider,
                                configurationFingerprint = configurationFingerprint,
                            )
                        }
                    } catch (error: CancellationException) {
                        if (diagnosticRecorder.detailedCaptureActive) {
                            trace.recordRatingProviderResult(
                                itemReference = itemReference,
                                providerId = provider.integrationId.value,
                                stage = DiagnosticStage.LOOKUP,
                                outcome = error.toCatalogDiagnosticOutcome(),
                                identityVerified = false,
                                ratingPresent = false,
                                externalIdCount = 0,
                                durationMillis = (System.nanoTime() - startedAtNanos).div(1_000_000L).coerceAtLeast(0L),
                            )
                        }
                        throw error
                    } catch (error: Exception) {
                        Result.failure(error)
                    }
                    val error = result.exceptionOrNull()
                    if (error is Error) throw error
                    if (error is CancellationException) {
                        if (diagnosticRecorder.detailedCaptureActive) {
                            trace.recordRatingProviderResult(
                                itemReference = itemReference,
                                providerId = provider.integrationId.value,
                                stage = DiagnosticStage.LOOKUP,
                                outcome = error.toCatalogDiagnosticOutcome(),
                                identityVerified = false,
                                ratingPresent = false,
                                externalIdCount = 0,
                                durationMillis = (System.nanoTime() - startedAtNanos).div(1_000_000L).coerceAtLeast(0L),
                            )
                        }
                        throw error
                    }
                    val externalIds = result.getOrNull().orEmpty()
                    if (diagnosticRecorder.detailedCaptureActive) {
                        trace.recordRatingProviderResult(
                            itemReference = itemReference,
                            providerId = provider.integrationId.value,
                            stage = DiagnosticStage.LOOKUP,
                            outcome = when {
                                error != null -> error.toCatalogDiagnosticOutcome()
                                externalIds.isEmpty() -> DiagnosticOutcome.EMPTY
                                else -> DiagnosticOutcome.SUCCEEDED
                            },
                            // Resolution exposes candidate IDs; only the rating match can verify identity.
                            identityVerified = false,
                            ratingPresent = false,
                            externalIdCount = externalIds.size,
                            durationMillis = (System.nanoTime() - startedAtNanos).div(1_000_000L).coerceAtLeast(0L),
                        )
                    }
                    externalIds.toList()
                }
            }
            .awaitAll()
            .flatten()

        if (registry.configurationFingerprint() != configurationFingerprint) return@coroutineScope item
        val identifiedItem = item.reconcileRatingIdentities(resolvedIdentities)
        if (identifiedItem.hasIdentityConflict) {
            recordCatalogRatingSummary(trace, item, identifiedItem)
            return@coroutineScope identifiedItem
        }

        val pendingMatches = providersNeedingRating
            .map { provider ->
                async {
                    val localMatch = localRatingMatch(
                        item = identifiedItem,
                        providerId = provider.integrationId.value,
                        providerCandidates = candidatesByProvider[provider.integrationId.value].orEmpty(),
                    )
                    if (localMatch != null) {
                        if (diagnosticRecorder.detailedCaptureActive) {
                            trace.recordRatingProviderResult(
                                itemReference = itemReference,
                                providerId = provider.integrationId.value,
                                stage = DiagnosticStage.MATCH,
                                outcome = DiagnosticOutcome.ACCEPTED,
                                identityVerified = localMatch.verifiedIdentity,
                                ratingPresent = true,
                                externalIdCount = 1,
                            )
                        }
                        localMatch
                    } else {
                        val startedAtNanos = System.nanoTime()
                        val result = try {
                            semaphore.withPermit {
                                if (registry.configurationFingerprint() != configurationFingerprint) {
                                    return@withPermit Result.success(null)
                                }
                                ratingEnrichmentCache.ratingFor(
                                    item = identifiedItem,
                                    provider = provider,
                                    configurationFingerprint = configurationFingerprint,
                                )
                            }
                        } catch (error: CancellationException) {
                            if (diagnosticRecorder.detailedCaptureActive) {
                                trace.recordRatingProviderResult(
                                    itemReference = itemReference,
                                    providerId = provider.integrationId.value,
                                    stage = DiagnosticStage.MATCH,
                                    outcome = error.toCatalogDiagnosticOutcome(),
                                    identityVerified = false,
                                    ratingPresent = false,
                                    externalIdCount = 0,
                                    durationMillis = (System.nanoTime() - startedAtNanos).div(
                                        1_000_000L,
                                    ).coerceAtLeast(0L),
                                )
                            }
                            throw error
                        } catch (error: Exception) {
                            Result.failure(error)
                        }
                        val error = result.exceptionOrNull()
                        if (error is Error) throw error
                        if (error is CancellationException) {
                            if (diagnosticRecorder.detailedCaptureActive) {
                                trace.recordRatingProviderResult(
                                    itemReference = itemReference,
                                    providerId = provider.integrationId.value,
                                    stage = DiagnosticStage.MATCH,
                                    outcome = error.toCatalogDiagnosticOutcome(),
                                    identityVerified = false,
                                    ratingPresent = false,
                                    externalIdCount = 0,
                                    durationMillis = (System.nanoTime() - startedAtNanos).div(
                                        1_000_000L,
                                    ).coerceAtLeast(0L),
                                )
                            }
                            throw error
                        }
                        val owner = provider.integrationId.value
                        val knownId = if (identifiedItem.provider == owner) {
                            identifiedItem.providerId
                        } else {
                            identifiedItem.externalIds[owner]
                        }
                        val match = result.getOrNull()?.takeIf {
                            it.rating.providerId == owner && it.externalId.isNotBlank() &&
                                (it.verifiedIdentity || knownId == null)
                        }
                        if (diagnosticRecorder.detailedCaptureActive) {
                            trace.recordRatingProviderResult(
                                itemReference = itemReference,
                                providerId = provider.integrationId.value,
                                stage = DiagnosticStage.MATCH,
                                outcome = when {
                                    error != null -> error.toCatalogDiagnosticOutcome()
                                    match == null -> DiagnosticOutcome.EMPTY
                                    else -> DiagnosticOutcome.SUCCEEDED
                                },
                                identityVerified = match?.verifiedIdentity ?: false,
                                ratingPresent = match != null,
                                externalIdCount = if (match == null) 0 else 1,
                                durationMillis = (System.nanoTime() - startedAtNanos).div(1_000_000L).coerceAtLeast(0L),
                            )
                        }
                        match
                    }
                }
            }
            .toMutableList()

        val completedMatches = mutableMapOf<Deferred<CatalogRatingMatch?>, CatalogRatingMatch>()
        val providerOrder = pendingMatches.toList()
        while (pendingMatches.isNotEmpty()) {
            val (completed, match) = awaitNext(pendingMatches)
            pendingMatches.remove(completed)
            if (match != null) completedMatches[completed] = match
            // Publish only ratings whose identity is already anchored in the original row,
            // or explicitly corroborated for rating-only use. Do not publish new crosswalks
            // until every provider has finished and claims have been reconciled.
            if (pendingMatches.isNotEmpty() && match != null) {
                val partialMatches = providerOrder.mapNotNull(completedMatches::get)
                val claims = partialMatches.filter(CatalogRatingMatch::verifiedIdentity).map {
                    it.rating.providerId to it.externalId
                }
                val checked = identifiedItem.reconcileRatingIdentities(claims)
                if (checked.hasIdentityConflict) {
                    onPartial(checked)
                } else {
                    val safeMatches = partialMatches.filter {
                        !it.verifiedIdentity ||
                            item.externalIds[it.rating.providerId] == it.externalId ||
                            (item.provider == it.rating.providerId && item.providerId == it.externalId)
                    }
                    onPartial(item.withRatingScores(mergeRatingScores(existingScores, safeMatches)))
                }
            }
        }
        val matches = providerOrder.mapNotNull(completedMatches::get)
        val verifiedClaims = matches.filter(CatalogRatingMatch::verifiedIdentity).map { match ->
            match.rating.providerId to match.externalId
        }
        val reconciled = identifiedItem.reconcileRatingIdentities(verifiedClaims)
        if (reconciled.hasIdentityConflict) {
            recordCatalogRatingSummary(trace, item, reconciled)
            return@coroutineScope reconciled
        }

        val scores = mergeRatingScores(existingScores, matches)
        val enriched = reconciled.withRatingScores(scores)
        if (registry.configurationFingerprint() == configurationFingerprint) {
            ratingEnrichmentCache.rememberCorroborated(enriched, matches, configurationFingerprint)
        }
        recordCatalogRatingSummary(trace, item, enriched)
        enriched
    }

    private fun mergeRatingScores(
        existingScores: List<CatalogScore>,
        matches: List<CatalogRatingMatch>,
    ): List<CatalogScore> {
        val resolvedScores = matches.map { match ->
            CatalogScore(
                provider = match.rating.providerId,
                value = match.rating.value,
                maxValue = match.rating.scaleMax,
                voteCount = match.rating.voteCount,
                identityEvidence = match.identityEvidence,
                ratingExternalId = match.externalId,
            )
        }
        return (existingScores + resolvedScores)
            .groupBy(CatalogScore::provider)
            .values.map { scores ->
                scores.firstOrNull { it.identityEvidence == RatingIdentityEvidence.VERIFIED } ?: scores.first()
            }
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
            .groupBy(CatalogScore::provider)
            .values.map { scores ->
                scores.firstOrNull { it.identityEvidence == RatingIdentityEvidence.VERIFIED } ?: scores.first()
            }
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

    private fun recordCatalogRatingSummary(
        trace: DiagnosticTrace,
        original: CatalogItem,
        item: CatalogItem,
    ) {
        if (!diagnosticRecorder.detailedCaptureActive) return
        val itemReference = diagnosticRecorder.catalogItemReference(original.provider, original.providerId) ?: return
        val scores = item.scores.ifEmpty { listOfNotNull(item.score) }
        val verifiedCount = scores.count {
            it.identityEvidence == tachiyomi.domain.tsuzuki.integration.model.RatingIdentityEvidence.VERIFIED
        }
        val corroboratedCount = scores.count {
            it.identityEvidence ==
                tachiyomi.domain.tsuzuki.integration.model.RatingIdentityEvidence.CORROBORATED_RATING_ONLY
        }
        trace.child().event(
            subsystem = DiagnosticSubsystem.CATALOG,
            name = DiagnosticEventName.TSUZUKI_RATING_COMPUTED,
            stage = DiagnosticStage.SUMMARY,
            outcome = if (item.tsuzukiRating == null) DiagnosticOutcome.EMPTY else DiagnosticOutcome.SUCCEEDED,
            attributes = mapOf(
                DiagnosticAttribute.CATALOG_ITEM_REF to DiagnosticAttributeValue.Text(itemReference),
                DiagnosticAttribute.PROVIDER_ID to DiagnosticAttributeValue.Text(item.provider),
                DiagnosticAttribute.RATING_SOURCE_COUNT to DiagnosticAttributeValue.Number(scores.size.toLong()),
                DiagnosticAttribute.RATING_VERIFIED_SOURCE_COUNT to
                    DiagnosticAttributeValue.Number(verifiedCount.toLong()),
                DiagnosticAttribute.RATING_CORROBORATED_SOURCE_COUNT to
                    DiagnosticAttributeValue.Number(corroboratedCount.toLong()),
                DiagnosticAttribute.TSUZUKI_RATING_PRESENT to DiagnosticAttributeValue.Flag(item.tsuzukiRating != null),
                DiagnosticAttribute.TSUZUKI_RATING_SOURCE_COUNT to
                    DiagnosticAttributeValue.Number(item.tsuzukiRating?.sourceCount?.toLong() ?: 0L),
            ),
        )
    }

    private fun DiagnosticTrace.recordRatingProviderResult(
        itemReference: String?,
        providerId: String,
        stage: DiagnosticStage,
        outcome: DiagnosticOutcome,
        identityVerified: Boolean,
        ratingPresent: Boolean,
        externalIdCount: Int,
        durationMillis: Long = 0L,
    ) {
        val reference = itemReference ?: return
        child().event(
            subsystem = DiagnosticSubsystem.CATALOG,
            name = DiagnosticEventName.RATING_PROVIDER_RESULT,
            stage = stage,
            outcome = outcome,
            durationMillis = durationMillis.coerceAtLeast(0L),
            attributes = mapOf(
                DiagnosticAttribute.CATALOG_ITEM_REF to DiagnosticAttributeValue.Text(reference),
                DiagnosticAttribute.PROVIDER_ID to DiagnosticAttributeValue.Text(providerId),
                DiagnosticAttribute.IDENTITY_VERIFIED to DiagnosticAttributeValue.Flag(identityVerified),
                DiagnosticAttribute.RATING_PRESENT to DiagnosticAttributeValue.Flag(ratingPresent),
                DiagnosticAttribute.EXTERNAL_ID_COUNT to DiagnosticAttributeValue.Number(externalIdCount.toLong()),
            ),
        )
    }

    private fun localRatingMatch(
        item: CatalogItem,
        providerId: String,
        providerCandidates: List<CatalogItem>,
    ): CatalogRatingMatch? {
        val candidate = matchRatingOnlyCandidate(item, providerCandidates) ?: return null
        if (candidate.safeExternalIdsOrNull() == null || item.safeExternalIdsOrNull() == null) return null
        val knownId = if (item.provider == providerId) item.providerId else item.externalIds[providerId]
        if (knownId != null && candidate.providerId != knownId) return null
        val score = (candidate.scores + listOfNotNull(candidate.score))
            .firstOrNull {
                it.provider == providerId && it.identityEvidence == RatingIdentityEvidence.VERIFIED
            } ?: return null
        return CatalogRatingMatch(
            externalId = candidate.providerId,
            rating = ExternalRating(
                providerId = providerId,
                label = providerId,
                value = score.value,
                scaleMax = score.maxValue,
                voteCount = score.voteCount,
            ),
            verifiedIdentity = knownId == candidate.providerId,
        )
    }

    private fun <T> Result<T>.getOrNullPreservingCancellation(): T? {
        val error = exceptionOrNull()
        if (error is CancellationException || error is Error) throw error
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
