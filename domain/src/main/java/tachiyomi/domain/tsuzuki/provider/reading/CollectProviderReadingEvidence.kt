package tachiyomi.domain.tsuzuki.provider.reading

import dev.zacsweers.metro.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import tachiyomi.domain.tsuzuki.chapter.evidence.ChapterEvidence
import tachiyomi.domain.tsuzuki.chapter.evidence.ChapterEvidenceAuthority
import tachiyomi.domain.tsuzuki.chapter.evidence.ProducerKind
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttributeValue
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticErrorCategory
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticEventName
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticMangaAllNetworkSource
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticOutcome
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticProviderCandidateReason
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticProviderCanonicalAuthorState
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticProviderCanonicalCreditBasis
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticProviderDetailOutcome
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticProviderEditionQualification
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticProviderLookupDecision
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticProviderMalformedResultStage
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticProviderWorkVerification
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSeverity
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticStage
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSubsystem
import tachiyomi.domain.tsuzuki.diagnostics.NoOpStructuredDiagnosticRecorder
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticEvent
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticRecorder
import tachiyomi.domain.tsuzuki.integration.IntegrationId
import tachiyomi.domain.tsuzuki.integration.IntegrationRegistry
import tachiyomi.domain.tsuzuki.integration.ReviewedCreatorAliasReference
import tachiyomi.domain.tsuzuki.integration.interactor.ResolveCanonicalMetadata
import tachiyomi.domain.tsuzuki.integration.model.IntegrationCapability
import tachiyomi.domain.tsuzuki.integration.model.ProvenancedMetadata
import tachiyomi.domain.tsuzuki.integration.model.ResolvedMetadata
import tachiyomi.domain.tsuzuki.integration.repository.CanonicalMetadataSnapshotRepository
import tachiyomi.domain.tsuzuki.integration.resolveReviewedCreatorAliases
import tachiyomi.domain.tsuzuki.integration.resolveVerifiedCreatorAliases
import tachiyomi.domain.tsuzuki.provider.ProviderCapabilities
import tachiyomi.domain.tsuzuki.provider.ProviderId
import tachiyomi.domain.tsuzuki.provider.ProviderLifecycleStatus
import tachiyomi.domain.tsuzuki.provider.ProviderRegistration
import tachiyomi.domain.tsuzuki.provider.ProviderRegistry
import tachiyomi.domain.tsuzuki.provider.ProviderRuntimeKind
import tachiyomi.domain.tsuzuki.repository.CanonicalTitleRepository
import tachiyomi.domain.tsuzuki.repository.TitleNameObservationRepository
import java.security.MessageDigest
import kotlin.math.roundToLong

private typealias CollectProviderPageEvidence =
    suspend (ProviderBindingRef, List<ProviderChapterObservation>, Long, String?) -> List<ChapterEvidence>

/** One complete chapter inventory emitted by one exact Provider binding. */
data class ProviderReadingEvidenceSnapshot(
    val producerId: String,
    val observedAt: Long,
    val evidence: List<ChapterEvidence>,
) {
    init {
        require(producerId.isNotBlank()) { "Provider evidence producer ID must not be blank" }
        require(observedAt >= 0L) { "Provider evidence timestamp must not be negative" }
        require(
            evidence.all { observation ->
                observation.producerKind == ProducerKind.PROVIDER &&
                    observation.producerId == producerId &&
                    observation.authority == ChapterEvidenceAuthority.PROVIDER_PROVISIONAL &&
                    observation.observedAt == observedAt
            },
        ) {
            "Provider evidence snapshot must contain one exact Provider binding and timestamp"
        }
    }
}

/**
 * Result of collecting every enabled SCRIPT reading Provider for one canonical title.
 *
 * Snapshots stay separated by exact Provider binding so reconciliation can detach stale support
 * when a later complete inventory becomes empty or drops chapters.
 */
data class ProviderReadingEvidenceCollection(
    val snapshots: List<ProviderReadingEvidenceSnapshot> = emptyList(),
    val bindingCount: Int = 0,
    val complete: Boolean = true,
    /** Source-attested pages from an incomplete inventory; additive only, never a snapshot. */
    val partialEvidence: List<ChapterEvidence> = emptyList(),
    /** Cursor advances become durable only after additive evidence reconciliation. */
    val cursorProgress: List<ProviderProvisionalCursorProgress> = emptyList(),
) {
    val evidence: List<ChapterEvidence>
        get() = snapshots.flatMap(ProviderReadingEvidenceSnapshot::evidence)
}

/**
 * Connects enabled SCRIPT chapter-inventory Providers to Tsuzuki's canonical chapter-evidence pipeline.
 *
 * Bindings are deliberately conservative: a Provider work is auto-bound only when exactly one
 * candidate is an exact normalized title/alias match for the canonical title and active facet.
 * Ambiguous results remain unbound rather than leaking fuzzy Provider identity into canonical state.
 */
class CollectProviderReadingEvidence private constructor(
    private val canonicalTitleRepository: CanonicalTitleRepository,
    private val providerRegistry: ProviderRegistry,
    private val gateway: ProviderReadingGateway,
    private val bindingRepository: ProviderReadingBindingRepository,
    private val evidenceAdapter: ProviderChapterEvidenceAdapter,
    private val clock: () -> Long,
    private val diagnostics: StructuredDiagnosticRecorder,
    private val titleNameObservationRepository: TitleNameObservationRepository?,
    private val integrationRegistry: IntegrationRegistry?,
    private val canonicalMetadataSnapshotRepository: CanonicalMetadataSnapshotRepository?,
    private val canonicalMetadataResolver: ResolveCanonicalMetadata?,
    private val workSourceAssociationRepository: ProviderWorkSourceAssociationRepository?,
    private val provisionalCursorRepository: ProviderProvisionalCursorRepository?,
    private val nativeMangaDotPortfolioResearch: Boolean,
    private val researchTitleQueryBatch: Int,
    private val researchCreatorReferences: List<ReviewedCreatorAliasReference>,
    private val researchRequiredCreatorGroups: List<Set<String>>,
    researchSourceIds: Set<String>?,
    @Suppress("UNUSED_PARAMETER") constructorMarker: Unit,
) {

    private val researchSourceIds = researchSourceIds?.toSet()

    init {
        require(this.researchSourceIds == null || nativeMangaDotPortfolioResearch)
        this.researchSourceIds?.let { sources ->
            require(sources.isNotEmpty() && sources.all { it in PORTFOLIO_RESEARCH_SOURCES })
        }
        require(researchTitleQueryBatch in 0..3)
        require(researchTitleQueryBatch == 0 || nativeMangaDotPortfolioResearch)
        require(researchCreatorReferences.isEmpty() || nativeMangaDotPortfolioResearch)
        require(researchRequiredCreatorGroups.isEmpty() || nativeMangaDotPortfolioResearch)
    }

    @Inject
    constructor(
        canonicalTitleRepository: CanonicalTitleRepository,
        providerRegistry: ProviderRegistry,
        gateway: ProviderReadingGateway,
        bindingRepository: ProviderReadingBindingRepository,
        diagnostics: StructuredDiagnosticRecorder,
        titleNameObservationRepository: TitleNameObservationRepository,
        integrationRegistry: IntegrationRegistry,
        canonicalMetadataSnapshotRepository: CanonicalMetadataSnapshotRepository,
        canonicalMetadataResolver: ResolveCanonicalMetadata,
        workSourceAssociationRepository: ProviderWorkSourceAssociationRepository,
        provisionalCursorRepository: ProviderProvisionalCursorRepository,
    ) : this(
        canonicalTitleRepository = canonicalTitleRepository,
        providerRegistry = providerRegistry,
        gateway = gateway,
        bindingRepository = bindingRepository,
        evidenceAdapter = ProviderChapterEvidenceAdapter(),
        clock = System::currentTimeMillis,
        diagnostics = diagnostics,
        titleNameObservationRepository = titleNameObservationRepository,
        integrationRegistry = integrationRegistry,
        canonicalMetadataSnapshotRepository = canonicalMetadataSnapshotRepository,
        canonicalMetadataResolver = canonicalMetadataResolver,
        workSourceAssociationRepository = workSourceAssociationRepository,
        provisionalCursorRepository = provisionalCursorRepository,
        nativeMangaDotPortfolioResearch = false,
        researchTitleQueryBatch = 0,
        researchCreatorReferences = emptyList(),
        researchRequiredCreatorGroups = emptyList(),
        researchSourceIds = null,
        constructorMarker = Unit,
    )

    constructor(
        canonicalTitleRepository: CanonicalTitleRepository,
        providerRegistry: ProviderRegistry,
        gateway: ProviderReadingGateway,
        bindingRepository: ProviderReadingBindingRepository,
        evidenceAdapter: ProviderChapterEvidenceAdapter,
        clock: () -> Long,
        diagnostics: StructuredDiagnosticRecorder = NoOpStructuredDiagnosticRecorder,
        titleNameObservationRepository: TitleNameObservationRepository? = null,
        integrationRegistry: IntegrationRegistry? = null,
        canonicalMetadataSnapshotRepository: CanonicalMetadataSnapshotRepository? = null,
        canonicalMetadataResolver: ResolveCanonicalMetadata? = null,
        workSourceAssociationRepository: ProviderWorkSourceAssociationRepository? = null,
        provisionalCursorRepository: ProviderProvisionalCursorRepository? = null,
        nativeMangaDotPortfolioResearch: Boolean = false,
        researchTitleQueryBatch: Int = 0,
        researchCreatorReferences: List<ReviewedCreatorAliasReference> = emptyList(),
        researchRequiredCreatorGroups: List<Set<String>> = emptyList(),
        researchSourceIds: Set<String>? = null,
    ) : this(
        canonicalTitleRepository = canonicalTitleRepository,
        providerRegistry = providerRegistry,
        gateway = gateway,
        bindingRepository = bindingRepository,
        evidenceAdapter = evidenceAdapter,
        clock = clock,
        diagnostics = diagnostics,
        titleNameObservationRepository = titleNameObservationRepository,
        integrationRegistry = integrationRegistry,
        canonicalMetadataSnapshotRepository = canonicalMetadataSnapshotRepository,
        canonicalMetadataResolver = canonicalMetadataResolver,
        workSourceAssociationRepository = workSourceAssociationRepository,
        provisionalCursorRepository = provisionalCursorRepository,
        nativeMangaDotPortfolioResearch = nativeMangaDotPortfolioResearch,
        researchTitleQueryBatch = researchTitleQueryBatch,
        researchCreatorReferences = researchCreatorReferences,
        researchRequiredCreatorGroups = researchRequiredCreatorGroups,
        researchSourceIds = researchSourceIds,
        constructorMarker = Unit,
    )

    suspend fun execute(canonicalTitleId: String): ProviderReadingEvidenceCollection {
        require(canonicalTitleId.isNotBlank()) { "Canonical title ID must not be blank" }
        providerRegistry.awaitReady()
        val canonicalTitle = canonicalTitleRepository.getById(canonicalTitleId)
            ?: return ProviderReadingEvidenceCollection(complete = false)
        val targets = readingTargets().flatMap { target ->
            supplementaryTargets(canonicalTitleId, target)
        }
        val queryTitles = providerTitleLookupQueries(
            canonicalTitleId,
            canonicalTitle.displayTitle,
            titleNameObservationRepository,
            integrationRegistry,
            maxVariants = if (nativeMangaDotPortfolioResearch) 6 else 3,
        )
        val researchQueryTitles = if (targets.any { it.researchSource != null }) {
            providerTitleLookupQueries(
                canonicalTitleId,
                canonicalTitle.displayTitle,
                titleNameObservationRepository,
                integrationRegistry,
                maxVariants = 6,
                researchBatch = researchTitleQueryBatch,
                researchSeparatorHints = true,
            )
        } else {
            queryTitles
        }
        // Bootstrap missing or insufficient canonical creator metadata via ICE's
        // verified external IDs. The resolver pins active integration config,
        // deduplicates concurrent fetches and never authorizes title-only HIDs.
        // Test fixtures without that resolver use the isolated snapshot store.
        var canonicalAuthorState = DiagnosticProviderCanonicalAuthorState.METADATA_MISSING
        var canonicalCreditBasis = DiagnosticProviderCanonicalCreditBasis.NONE
        val canonicalCreators = try {
            val cached = if (canonicalMetadataResolver != null) {
                canonicalMetadataResolver.cached(canonicalTitleId)
            } else {
                canonicalMetadataSnapshotRepository?.get(canonicalTitleId)?.metadata
            }
            // A negative cache entry is not permanent evidence that creators
            // are unavailable. Re-enter the normal TTL-aware resolver when
            // neither role has usable, work-correlated credits. Do not force
            // refresh: a fresh negative snapshot still prevents request storms.
            val useCached = cached != null && (
                canonicalMetadataResolver == null ||
                    verifiedCreatorNames(cached, cached.authors).isNotEmpty() ||
                    verifiedCreatorNames(cached, cached.artists).isNotEmpty()
                )
            val metadata = if (useCached) {
                canonicalAuthorState = DiagnosticProviderCanonicalAuthorState.UNVERIFIED_CACHED
                cached
            } else if (canonicalMetadataResolver != null) {
                val resolved = withTimeoutOrNull(MAX_CANONICAL_AUTHOR_BOOTSTRAP_MILLIS) {
                    canonicalMetadataResolver.execute(canonicalTitleId)
                }
                canonicalAuthorState = when {
                    resolved == null -> DiagnosticProviderCanonicalAuthorState.FETCH_TIMEOUT
                    resolved.isFailure -> DiagnosticProviderCanonicalAuthorState.FETCH_FAILED
                    else -> DiagnosticProviderCanonicalAuthorState.UNVERIFIED_FETCHED
                }
                resolved?.getOrNull()
            } else {
                null
            }
            metadata?.let { resolved ->
                // A publisher may credit a work to a writer and an illustrator.
                // Treat either as independent work-level corroboration only
                // when that staff role's own Provider/external-ID provenance
                // matches the active canonical metadata identity. Neither role
                // alone proves a preferred translation or chapter edition.
                val verifiedAuthors = verifiedCreatorNames(resolved, resolved.authors)
                val verifiedArtists = verifiedCreatorNames(resolved, resolved.artists)
                canonicalCreditBasis = when {
                    verifiedAuthors.isNotEmpty() && verifiedArtists.isNotEmpty() ->
                        DiagnosticProviderCanonicalCreditBasis.AUTHOR_AND_ARTIST
                    verifiedAuthors.isNotEmpty() -> DiagnosticProviderCanonicalCreditBasis.AUTHOR_ONLY
                    verifiedArtists.isNotEmpty() -> DiagnosticProviderCanonicalCreditBasis.ARTIST_ONLY
                    else -> DiagnosticProviderCanonicalCreditBasis.NONE
                }
                val original = verifiedAuthors + verifiedArtists
                val aliases = if (original.isNotEmpty() &&
                    targets.any { it.registration.descriptor.id.value == "app.tsuzuki.mangaall" }
                ) {
                    try {
                        val providers = integrationRegistry?.metadataProviders(IntegrationCapability.METADATA_STAFF)
                            .orEmpty()
                        val verifiedIds = canonicalTitleRepository.getExternalIdentities(canonicalTitleId)
                            .filter { it.verified }
                            .groupBy { IntegrationId(it.provider) }
                            .mapNotNull { (provider, entries) ->
                                entries.map { it.externalId }.distinct().singleOrNull()?.let { provider to it }
                            }.toMap()
                        val published = resolveVerifiedCreatorAliases(resolved, verifiedIds, providers)
                        val reviewed = resolveReviewedCreatorAliases(resolved, verifiedIds, researchCreatorReferences)
                        (published + reviewed).filter { normalizedCreator(it) != null }
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        emptyList()
                    }
                } else {
                    emptyList()
                }
                (original + aliases).takeIf { it.isNotEmpty() }
            }?.also {
                canonicalAuthorState = if (useCached) {
                    DiagnosticProviderCanonicalAuthorState.VERIFIED_CACHED
                } else {
                    DiagnosticProviderCanonicalAuthorState.VERIFIED_FETCHED
                }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            // Metadata is best-effort: an unavailable catalog cannot invalidate
            // previously reconciled chapters, bindings or chapter progress.
            canonicalAuthorState = DiagnosticProviderCanonicalAuthorState.FETCH_FAILED
            null
        }
        trace(
            canonicalTitleId,
            null,
            DiagnosticStage.SUMMARY,
            DiagnosticOutcome.STARTED,
            targets = targets.size,
            canonicalAuthorState = canonicalAuthorState,
            canonicalCreditBasis = canonicalCreditBasis,
        )

        val results = coroutineScope {
            val gate = Semaphore(MAX_CONCURRENT_PROVIDERS)
            targets.map { target ->
                async {
                    gate.withPermit {
                        // Keep accepted pages across the bounded coroutine cancellation. They
                        // remain additive evidence only, not an authoritative full inventory.
                        val partial = mutableListOf<ChapterEvidence>()
                        // Source progress can finish before the 20 s Provider deadline.
                        // Retain it only after those pages entered the provisional evidence buffer.
                        val readyCursors = mutableListOf<ProviderProvisionalCursorProgress>()
                        var activeStage = DiagnosticStage.LOOKUP
                        var preferredBinding: ProviderReadingBinding? = null
                        val finished = withTimeoutOrNull(MAX_PROVIDER_COLLECTION_MILLIS) {
                            collectTarget(
                                canonicalTitleId = canonicalTitleId,
                                titles = if (target.researchSource != null) researchQueryTitles else queryTitles,
                                target = target,
                                canonicalCreators = canonicalCreators,
                                onStageChanged = { activeStage = it },
                                onPreferredBindingSelected = { preferredBinding = it },
                                onProvisionalCursorReady = { readyCursors += it },
                                onPageCollected = { binding, page, observedAt, catalogProof ->
                                    evidenceAdapter.toEvidence(
                                        canonicalTitleId = canonicalTitleId,
                                        binding = binding,
                                        observations = page,
                                        observedAt = observedAt,
                                        catalogWorkFingerprint = catalogProof,
                                    ).also { partial += it }
                                },
                            )
                        }
                        if (finished == null) {
                            trace(
                                canonicalTitleId,
                                target,
                                activeStage,
                                DiagnosticOutcome.TIMEOUT,
                            )
                        }
                        // Preserve valid pages only for a genuine timeout. A malformed result,
                        // identity error or resource violation must not salvage untrusted pages.
                        val result = if (!targetStillAuthorized(canonicalTitleId, target, preferredBinding)) {
                            ProviderReadingEvidenceCollection(complete = false)
                        } else {
                            finished ?: ProviderReadingEvidenceCollection(
                                // READ is entered only after a verified binding was selected
                                // and persisted. A later timeout cannot erase that fact.
                                bindingCount = if (preferredBinding != null) 1 else 0,
                                complete = false,
                                partialEvidence = partial.toList(),
                                cursorProgress = readyCursors.toList(),
                            )
                        }
                        preferredBinding to result
                    }
                }
            }.awaitAll()
        }

        // Another lane may have been waiting on a slow source after this lane finished.
        // Recheck at the aggregate boundary, before handing any inventory to reconciliation.
        val authorizedResults = targets.zip(results).map { (target, lane) ->
            val (preferredBinding, result) = lane
            if (targetStillAuthorized(canonicalTitleId, target, preferredBinding)) {
                result
            } else {
                ProviderReadingEvidenceCollection(complete = false)
            }
        }
        val collection = ProviderReadingEvidenceCollection(
            snapshots = authorizedResults.flatMap(ProviderReadingEvidenceCollection::snapshots),
            bindingCount = authorizedResults.sumOf(ProviderReadingEvidenceCollection::bindingCount),
            partialEvidence = authorizedResults.flatMap(ProviderReadingEvidenceCollection::partialEvidence),
            cursorProgress = authorizedResults.flatMap(ProviderReadingEvidenceCollection::cursorProgress),
            complete = authorizedResults.all(ProviderReadingEvidenceCollection::complete),
        )
        val acceptedChapters = collection.snapshots.sumOf { it.evidence.size }
        trace(
            canonicalTitleId,
            null,
            DiagnosticStage.SUMMARY,
            when {
                !collection.complete -> DiagnosticOutcome.PARTIAL
                acceptedChapters == 0 -> DiagnosticOutcome.EMPTY
                else -> DiagnosticOutcome.SUCCEEDED
            },
            targets = targets.size,
            bindings = collection.bindingCount,
            accepted = acceptedChapters,
            partialCount = collection.partialEvidence.size.takeIf { it > 0 },
            completed = collection.complete,
        )
        return collection
    }

    suspend fun configurationTokens(): List<String> {
        providerRegistry.awaitReady()
        return readingTargets().map { target ->
            buildString {
                append("provider:")
                append(target.registration.descriptor.id.value)
                append(':')
                append(target.registration.descriptor.version.code)
                append(':')
                append(target.facetId.orEmpty())
                append(':')
                append(target.registration.configurationFingerprint)
                target.researchSource?.let { append(":research:").append(it) }
            }
        }
    }

    /**
     * Invoked only after RefreshChapterEvidence has durably reconciled this
     * round's provisional observations. Never advance over unwritten pages.
     */
    suspend fun commitProvisionalCursors(progress: List<ProviderProvisionalCursorProgress>) {
        val repository = provisionalCursorRepository ?: return
        for (advance in progress) {
            val registration = providerRegistry.registration(advance.ref.providerId) ?: continue
            if (registration.lifecycleStatus != ProviderLifecycleStatus.ENABLED ||
                registration.descriptor.version.code != advance.providerVersionCode
            ) {
                continue
            }
            val source = workSourceAssociationRepository?.get(advance.ref) ?: continue
            if (source.canonicalTitleId != advance.canonicalTitleId ||
                source.editionQualification != ProviderSourceEditionQualification.UNRESOLVED
            ) {
                continue
            }
            val fingerprint = when (source.workVerification) {
                ProviderWorkVerification.AUTHOR_CORROBORATED -> registration.configurationFingerprint
                ProviderWorkVerification.CATALOG_CORROBORATED -> {
                    if (registration.descriptor.version.code != 11L ||
                        MangaAllReadingIdentity.sourceId(advance.ref) != "mangadot"
                    ) {
                        continue
                    }
                    val identity = verifiedMangaUpdatesResearchIdentity(advance.canonicalTitleId) ?: continue
                    val proof = MangaAllCatalogWorkIdentityProof.fingerprint(
                        advance.canonicalTitleId,
                        advance.ref,
                        identity,
                        registration.descriptor.version.code,
                        registration.configurationFingerprint,
                    ) ?: continue
                    if (source.catalogIdentityFingerprint != proof) continue
                    catalogCursorFingerprint(registration.configurationFingerprint, identity)
                }
                else -> continue
            }
            if (fingerprint != advance.configurationFingerprint) continue
            repository.commit(advance)
        }
    }

    private suspend fun collectTarget(
        canonicalTitleId: String,
        titles: List<String>,
        target: ReadingTarget,
        canonicalCreators: Set<String>?,
        onStageChanged: (DiagnosticStage) -> Unit,
        onPreferredBindingSelected: (ProviderReadingBinding) -> Unit,
        onProvisionalCursorReady: (ProviderProvisionalCursorProgress) -> Unit,
        onPageCollected: CollectProviderPageEvidence,
    ): ProviderReadingEvidenceCollection {
        return try {
            if (target.researchSource != null) {
                if (!supplementaryTargetStillAuthorized(canonicalTitleId, target)) {
                    return ProviderReadingEvidenceCollection(complete = false)
                }
                return collectResearchSource(
                    canonicalTitleId = canonicalTitleId,
                    titles = titles,
                    target = target,
                    canonicalCreators = canonicalCreators,
                    onStageChanged = onStageChanged,
                    onPageCollected = onPageCollected,
                    onProvisionalCursorReady = onProvisionalCursorReady,
                )
            }
            val existing = bindingRepository.get(
                canonicalTitleId = canonicalTitleId,
                providerId = target.registration.descriptor.id,
                facetId = target.facetId,
            )?.takeIf { it.availability == ProviderBindingAvailability.AVAILABLE }
            if (existing != null) {
                trace(canonicalTitleId, target, DiagnosticStage.BINDING, DiagnosticOutcome.REUSED, bindings = 1)
                traceBoundWork(canonicalTitleId, target, existing, DiagnosticOutcome.REUSED)
            }
            val binding = existing ?: when (
                val discovery = discoverBinding(
                    canonicalTitleId = canonicalTitleId,
                    titles = titles,
                    target = target,
                    canonicalCreators = canonicalCreators,
                )
            ) {
                is ProviderCallResult.Failure -> return ProviderReadingEvidenceCollection(complete = false)
                is ProviderCallResult.Success ->
                    discovery.value.binding ?: return if (discovery.value.workSources.isNotEmpty()) {
                        onStageChanged(DiagnosticStage.READ)
                        collectUnresolvedWorkSources(
                            canonicalTitleId = canonicalTitleId,
                            target = target,
                            sources = discovery.value.workSources,
                            onPageCollected = onPageCollected,
                            onProvisionalCursorReady = onProvisionalCursorReady,
                            nativePreviews = discovery.value.nativePreviews,
                        )
                    } else {
                        ProviderReadingEvidenceCollection(complete = !discovery.value.unresolved)
                    }
            }

            if (existing == null) {
                traceBoundWork(canonicalTitleId, target, binding, DiagnosticOutcome.ACCEPTED)
            }
            onPreferredBindingSelected(binding)
            onStageChanged(DiagnosticStage.READ)
            var published: ProviderReadingEvidenceSnapshot? = null
            var lastPageNumber = 0
            val refresher = RefreshProviderReadingChapters(
                gateway = gateway,
                evidenceAdapter = evidenceAdapter,
                publishSnapshot = { titleId, producerId, observedAt, evidence ->
                    require(titleId == canonicalTitleId) {
                        "Provider reading snapshot belongs to another canonical title"
                    }
                    published = ProviderReadingEvidenceSnapshot(
                        producerId = producerId,
                        observedAt = observedAt,
                        evidence = evidence,
                    )
                },
                clock = clock,
                onPageStarted = { pageIndex ->
                    traceChapterRequest(canonicalTitleId, target, binding.ref, pageIndex, DiagnosticOutcome.STARTED)
                },
                onPageFinished = { pageIndex, count, errorCode, elapsedMillis ->
                    if (errorCode == null) {
                        traceChapterRequest(
                            canonicalTitleId,
                            target,
                            binding.ref,
                            pageIndex,
                            DiagnosticOutcome.SUCCEEDED,
                            itemCount = count,
                            elapsedMillis = elapsedMillis,
                        )
                    }
                },
                onPageFailure = { pageIndex, error, elapsedMillis ->
                    traceChapterRequest(
                        canonicalTitleId,
                        target,
                        binding.ref,
                        pageIndex,
                        DiagnosticOutcome.FAILED,
                        error = error,
                        elapsedMillis = elapsedMillis,
                    )
                },
                onPageCollected = { page, observedAt ->
                    if (diagnostics.detailedCaptureActive) {
                        traceReadingPageDetail(canonicalTitleId, target, binding.ref, lastPageNumber, page)
                    }
                    onPageCollected(binding.ref, page, observedAt, null)
                },
                onPageObserved = { pages, observations ->
                    lastPageNumber = pages
                    trace(
                        canonicalTitleId,
                        target,
                        DiagnosticStage.READ,
                        DiagnosticOutcome.PARTIAL,
                        observed = observations,
                        pageCount = pages,
                        name = DiagnosticEventName.PROVIDER_READING_PAGE,
                    )
                },
            )
            when (val result = refresher.execute(binding)) {
                is ProviderCallResult.Failure -> {
                    trace(
                        canonicalTitleId,
                        target,
                        DiagnosticStage.READ,
                        DiagnosticOutcome.FAILED,
                        bindings = 1,
                        errorCode = result.error.code,
                    )
                    ProviderReadingEvidenceCollection(bindingCount = 1, complete = false)
                }
                is ProviderCallResult.Success -> {
                    val snapshot = published ?: return ProviderReadingEvidenceCollection(
                        bindingCount = 1,
                        complete = false,
                    ).also {
                        trace(canonicalTitleId, target, DiagnosticStage.READ, DiagnosticOutcome.FAILED, bindings = 1)
                    }
                    trace(
                        canonicalTitleId,
                        target,
                        DiagnosticStage.READ,
                        if (result.value == 0) DiagnosticOutcome.EMPTY else DiagnosticOutcome.SUCCEEDED,
                        bindings = 1,
                        observed = result.value,
                        accepted = snapshot.evidence.size,
                    )
                    // A complete-empty preferred MangaAll facet does not prove that
                    // other *internal* sources lack source-attested chapters.
                    // Probe independently verified work sources without changing
                    // the saved edition, User progress or Reader authority.
                    val fallback = if (
                        result.value == 0 &&
                        !target.hasSupplementaryTargets &&
                        target.registration.descriptor.id.value == "app.tsuzuki.mangaall" &&
                        MangaAllReadingIdentity.supportsRequestedLanguage(binding.ref) &&
                        canonicalCreators != null &&
                        workSourceAssociationRepository != null
                    ) {
                        collectEmptyBindingAlternatives(
                            canonicalTitleId = canonicalTitleId,
                            titles = titles,
                            target = target,
                            canonicalCreators = canonicalCreators,
                            preferredRef = binding.ref,
                            onPageCollected = onPageCollected,
                            onProvisionalCursorReady = onProvisionalCursorReady,
                        )
                    } else {
                        null
                    }
                    ProviderReadingEvidenceCollection(
                        snapshots = listOf(snapshot),
                        bindingCount = 1,
                        // Alternate-source search is intentionally bounded and
                        // non-exhaustive, even if the preferred snapshot is complete.
                        complete = fallback?.complete ?: true,
                        partialEvidence = fallback?.partialEvidence.orEmpty(),
                        cursorProgress = fallback?.cursorProgress.orEmpty(),
                    )
                }
            }
        } catch (error: CancellationException) {
            // The caller records a timed-out Provider separately. Do not label
            // that deadline as a user/navigation cancellation in diagnostics.
            if (error !is kotlinx.coroutines.TimeoutCancellationException) {
                trace(canonicalTitleId, target, DiagnosticStage.READ, DiagnosticOutcome.CANCELLED)
            }
            throw error
        } catch (_: Throwable) {
            trace(canonicalTitleId, target, DiagnosticStage.READ, DiagnosticOutcome.THREW)
            ProviderReadingEvidenceCollection(complete = false)
        }
    }

    /**
     * Unsigned code11 research only. Separate internal-source lanes prevent
     * broad/slow lookups from consuming the other source's chapter budget.
     * A scoped lookup never establishes a complete Provider edition search.
     */
    private suspend fun collectResearchSource(
        canonicalTitleId: String,
        titles: List<String>,
        target: ReadingTarget,
        canonicalCreators: Set<String>?,
        onStageChanged: (DiagnosticStage) -> Unit,
        onPageCollected: CollectProviderPageEvidence,
        onProvisionalCursorReady: (ProviderProvisionalCursorProgress) -> Unit,
    ): ProviderReadingEvidenceCollection {
        val source = requireNotNull(target.researchSource)
        if (canonicalCreators.isNullOrEmpty()) return ProviderReadingEvidenceCollection(complete = false)
        val descriptor = target.registration.descriptor
        val independentCatalogId = if (source == "mangadot" && descriptor.version.code == 11L) {
            verifiedMangaUpdatesResearchIdentity(canonicalTitleId)
        } else {
            null
        }
        val discovered = linkedMapOf<ProviderBindingRef, ProviderWorkSourceAssessment>()
        val nativePreviews = mutableMapOf<ProviderBindingRef, NativeChapterPreview>()
        val initialCursor = ProviderCursor("""{"v":1,"remaining":{"$source":{"c":null,"o":0}}}""")

        // One page per independently observed title in round-robin order.
        // Broad primary-name pagination must not consume the entire alias
        // budget. Preserve each query's actual cursor, detect cycles across
        // rounds, and keep the original 12 s lookup / 20 s lane deadlines.
        data class QueryState(
            val index: Int,
            val title: String,
            var cursor: ProviderCursor = initialCursor,
            var pages: Int = 0,
            var done: Boolean = false,
            val seenCursors: MutableSet<String> = mutableSetOf(initialCursor.value),
            val seenCandidates: MutableSet<ProviderWorkCandidate> = mutableSetOf(),
        )
        val queries = titles.mapIndexed { index, title -> QueryState(index, title) }
        var nativeLookup: Pair<String, List<ProviderWorkCandidate>>? = null
        // Negative work evidence remains decisive throughout this lookup
        // invocation, even if another alias returns an apparently valid record.
        val workConflicts = mutableSetOf<String>()
        val laneRefused = withTimeoutOrNull(MAX_RESEARCH_LOOKUP_MILLIS) {
            while (queries.any { !it.done } && discovered.isEmpty() && nativeLookup == null) {
                for (query in queries) {
                    if (query.done) continue
                    val title = query.title
                    val queryIndex = query.index
                    traceLookupAttempt(canonicalTitleId, target, queryIndex, title, DiagnosticOutcome.STARTED)
                    val result = withTimeoutOrNull(MAX_RESEARCH_QUERY_MILLIS) {
                        collectLookup(
                            providerId = descriptor.id,
                            title = title,
                            requestedLanguage = target.facetId,
                            maxPages = 1,
                            startingCursor = query.cursor,
                            expectedSourcePrefix = "$source:",
                            catalogEvidenceVersion = if (independentCatalogId != null) 1 else null,
                        )
                    }
                    when (result) {
                        is ProviderCallResult.Success -> {
                            val page = result.value
                            query.pages++
                            val next = page.continuation
                            if (next != null && !query.seenCursors.add(next.value)) {
                                query.done = true
                                traceLookupAttempt(
                                    canonicalTitleId,
                                    target,
                                    queryIndex,
                                    title,
                                    DiagnosticOutcome.FAILED,
                                    errorCode = ProviderErrorCode.MALFORMED_RESULT,
                                )
                                continue
                            }
                            query.done = next == null || query.pages >= MAX_LOOKUP_PAGES
                            if (next != null) query.cursor = next
                            val matching = exactFacetMatches(
                                title,
                                target.facetId,
                                page.items,
                                retainConflictingObservations = true,
                            )
                            // Report the actual Host-visible page, including excluded candidates.
                            traceLookupCandidates(
                                canonicalTitleId,
                                target,
                                queryIndex,
                                title,
                                page.items,
                                matching,
                                selected = null,
                                primary = null,
                            )
                            val exact = matching.filter(query.seenCandidates::add)
                            if (exact.isNotEmpty()) {
                                val assessments = ProviderWorkSourcePortfolio.assess(
                                    descriptor.id,
                                    target.facetId,
                                    title,
                                    canonicalCreators,
                                    exact,
                                    independentlyVerifiedMangaUpdatesId = independentCatalogId,
                                    requiredCreatorGroups = researchRequiredCreatorGroups,
                                    onRequiredCredits = { required, matched, observed ->
                                        traceRequiredCredits(canonicalTitleId, target, required, matched, observed)
                                    },
                                )
                                assessments.forEach {
                                    traceWorkSourceAssociation(
                                        canonicalTitleId,
                                        target,
                                        it,
                                        DiagnosticOutcome.CANDIDATES,
                                    )
                                }
                                assessments.filter {
                                    it.workVerification == ProviderWorkVerification.AUTHOR_CONFLICT
                                }.forEach {
                                    workConflicts += it.ref.externalWorkId
                                    recordResearchWorkAssessment(canonicalTitleId, target, it)
                                }
                                assessments.filter {
                                    it.workVerification == ProviderWorkVerification.CATALOG_REFERENCE_CONFLICT
                                }.forEach { workConflicts += it.ref.externalWorkId }
                                if (source == "mangadot") {
                                    // Durable work observation only: never a creator credit,
                                    // chapter map or Reader permission.
                                    if (independentCatalogId != null) {
                                        assessments.filter {
                                            it.workVerification == ProviderWorkVerification.CATALOG_CORROBORATED ||
                                                it.workVerification ==
                                                ProviderWorkVerification.CATALOG_REFERENCE_CONFLICT
                                        }.filter {
                                            it.workVerification ==
                                                ProviderWorkVerification.CATALOG_REFERENCE_CONFLICT ||
                                                it.ref.externalWorkId !in workConflicts
                                        }.forEach {
                                            recordResearchWorkAssessment(
                                                canonicalTitleId,
                                                target,
                                                it,
                                                independentCatalogId,
                                            )
                                        }
                                    }
                                    // Save the exact author-qualified group before the lookup
                                    // deadline can cancel its native chapter preview. Preserve
                                    // every rival HID in the group and the existing bound.
                                    val eligible = assessments.any {
                                        (
                                            it.workVerification == ProviderWorkVerification.AUTHOR_CORROBORATED ||
                                                it.workVerification == ProviderWorkVerification.CATALOG_CORROBORATED
                                            ) &&
                                            it.editionQualification == ProviderSourceEditionQualification.UNRESOLVED &&
                                            it.ref.externalWorkId !in workConflicts
                                    }
                                    if (eligible &&
                                        exact.map { it.externalWorkId }.distinct().size <= MAX_COVERAGE_CONTENDERS
                                    ) {
                                        val remaining = exact.filterNot { it.externalWorkId in workConflicts }
                                        nativeLookup = title to remaining
                                    }
                                } else {
                                    observeSourcePortfolio(
                                        canonicalTitleId,
                                        title,
                                        target,
                                        canonicalCreators,
                                        exact.filterNot { it.externalWorkId in workConflicts },
                                        nativePreviews,
                                    )
                                        .filter(ProviderWorkSourceAssessment::canCollectProvisionalChapters)
                                        .forEach { discovered[it.ref] = it }
                                }
                            }
                            traceLookupAttempt(
                                canonicalTitleId,
                                target,
                                queryIndex,
                                title,
                                if (page.complete) DiagnosticOutcome.SUCCEEDED else DiagnosticOutcome.PARTIAL,
                                candidateCount = page.items.size,
                            )
                        }
                        is ProviderCallResult.Failure -> {
                            query.done = true
                            traceLookupAttempt(
                                canonicalTitleId,
                                target,
                                queryIndex,
                                title,
                                DiagnosticOutcome.FAILED,
                                errorCode = result.error.code,
                                sourceFailureCode = result.error.sourceFailureCode,
                                malformedStage = result.error.malformedStage,
                                httpStatus = result.error.httpStatus,
                            )
                            // No new alias or inventory request may follow a refusal in this exact lane.
                            if (isExplicitSourceRefusal(result.error)) return@withTimeoutOrNull true
                        }
                        null -> {
                            query.done = true
                            traceLookupAttempt(
                                canonicalTitleId,
                                target,
                                queryIndex,
                                title,
                                DiagnosticOutcome.TIMEOUT,
                            )
                        }
                    }
                    if (discovered.isNotEmpty() || nativeLookup != null) break
                }
            }
            false
        }
        if (laneRefused == true) return ProviderReadingEvidenceCollection(complete = false)
        // Native work attestation is a separate stage, not a search page.
        // The existing outer provider deadline still bounds the whole lane.
        nativeLookup?.let { (title, candidates) ->
            onStageChanged(DiagnosticStage.READ)
            observeSourcePortfolio(
                canonicalTitleId,
                title,
                target,
                canonicalCreators,
                candidates,
                nativePreviews,
                independentlyVerifiedMangaUpdatesId = independentCatalogId,
            )
                .filter(ProviderWorkSourceAssessment::canCollectProvisionalChapters)
                .forEach { discovered[it.ref] = it }
        }
        if (discovered.isEmpty()) return ProviderReadingEvidenceCollection(complete = false)
        onStageChanged(DiagnosticStage.READ)
        return collectUnresolvedWorkSources(
            canonicalTitleId = canonicalTitleId,
            target = target,
            sources = discovered.values.take(MAX_COVERAGE_CONTENDERS),
            onPageCollected = onPageCollected,
            onProvisionalCursorReady = onProvisionalCursorReady,
            nativePreviews = nativePreviews,
        )
    }

    private suspend fun verifiedMangaUpdatesResearchIdentity(canonicalTitleId: String): String? {
        if (!nativeMangaDotPortfolioResearch) return null
        val integrations = integrationRegistry ?: return null
        val owner = IntegrationId("mangaupdates")
        return try {
            if (!integrations.isGlobalCapabilityActive(owner, IntegrationCapability.METADATA_BASIC)) return null
            val records = canonicalTitleRepository.getExternalIdentities(canonicalTitleId)
                .filter { it.provider == owner.value }
            val record = records.singleOrNull() ?: return null
            record.externalId.takeIf {
                record.verified && record.canonicalTitleId == canonicalTitleId &&
                    it.matches(Regex("[1-9][0-9]{0,17}"))
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
    }

    // Scope continuation to the exact independently verified work, without
    // storing raw catalog IDs in the cursor or changing the database schema.
    private fun catalogCursorFingerprint(configuration: String, identity: String): String {
        // V1 cursors may point past observations without chapter-level proof.
        // Rebuild their inventory instead of silently skipping those chapters.
        val material = listOf("mangaall-code11-catalog-v2", configuration, identity).joinToString("\u0000")
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(material.encodeToByteArray())
            .joinToString("") { "%02x".format(it.toInt() and 0xFF) }
        return "catalog-v2:$digest"
    }

    private suspend fun recordResearchWorkAssessment(
        canonicalTitleId: String,
        target: ReadingTarget,
        assessment: ProviderWorkSourceAssessment,
        expectedCatalogId: String? = null,
    ) {
        val repository = workSourceAssociationRepository ?: return
        // Negative creator evidence needs no chapter preview. Catalog claims
        // still require the exact independently verified, consented identity.
        if (expectedCatalogId == null) {
            if (assessment.workVerification != ProviderWorkVerification.AUTHOR_CONFLICT) return
        } else if (verifiedMangaUpdatesResearchIdentity(canonicalTitleId) != expectedCatalogId) {
            return
        }
        val proof = if (assessment.workVerification == ProviderWorkVerification.CATALOG_CORROBORATED) {
            MangaAllCatalogWorkIdentityProof.fingerprint(
                canonicalTitleId,
                assessment.ref,
                expectedCatalogId ?: return,
                target.registration.descriptor.version.code,
                target.registration.configurationFingerprint,
            ) ?: return
        } else {
            null
        }
        try {
            val recorded = repository.observe(
                ProviderWorkSourceAssociation(
                    canonicalTitleId = canonicalTitleId,
                    ref = assessment.ref,
                    workVerification = assessment.workVerification,
                    editionQualification = assessment.editionQualification,
                    observedAt = clock(),
                    catalogIdentityFingerprint = proof,
                ),
            )
            traceWorkSourceAssociation(
                canonicalTitleId,
                target,
                assessment,
                if (recorded) DiagnosticOutcome.ACCEPTED else DiagnosticOutcome.REJECTED,
            )
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            trace(canonicalTitleId, target, DiagnosticStage.BINDING, DiagnosticOutcome.FAILED)
        }
    }

    private suspend fun discoverBinding(
        canonicalTitleId: String,
        titles: List<String>,
        target: ReadingTarget,
        canonicalCreators: Set<String>?,
    ): ProviderCallResult<BindingDiscovery> {
        // Work IDs are private to this Provider and are only used to narrow
        // earlier matches. They never cross a source, title, edition or facet.
        var ambiguousCandidates: List<ProviderWorkCandidate>? = null
        var unresolved = false
        var incompleteResearchLookup = false
        val mangaAll = target.registration.descriptor.id.value == "app.tsuzuki.mangaall"
        val collectedWorkSources = linkedMapOf<ProviderBindingRef, ProviderWorkSourceAssessment>()
        val nativePreviews = mutableMapOf<ProviderBindingRef, NativeChapterPreview>()
        for ((queryIndex, title) in titles.withIndex()) {
            val queryStarted = System.nanoTime()
            traceLookupAttempt(canonicalTitleId, target, queryIndex, title, DiagnosticOutcome.STARTED)
            val lookup = when (
                val result = collectLookup(
                    target.registration.descriptor.id,
                    title,
                    target.facetId,
                )
            ) {
                is ProviderCallResult.Failure -> {
                    traceLookupAttempt(
                        canonicalTitleId,
                        target,
                        queryIndex,
                        title,
                        DiagnosticOutcome.FAILED,
                        elapsedMillis = (System.nanoTime() - queryStarted) / 1_000_000L,
                        errorCode = result.error.code,
                        sourceFailureCode = result.error.sourceFailureCode,
                        malformedStage = result.error.malformedStage,
                        httpStatus = result.error.httpStatus,
                    )
                    trace(
                        canonicalTitleId,
                        target,
                        DiagnosticStage.LOOKUP,
                        DiagnosticOutcome.FAILED,
                        errorCode = result.error.code,
                        malformedStage = result.error.malformedStage,
                    )
                    if (mangaAll && queryIndex < titles.lastIndex && canContinueAliasLookup(result.error)) {
                        incompleteResearchLookup = true
                        unresolved = true
                        continue
                    }
                    return result
                }
                is ProviderCallResult.Success -> {
                    traceLookupAttempt(
                        canonicalTitleId,
                        target,
                        queryIndex,
                        title,
                        if (result.value.complete) DiagnosticOutcome.SUCCEEDED else DiagnosticOutcome.PARTIAL,
                        elapsedMillis = (System.nanoTime() - queryStarted) / 1_000_000L,
                        candidateCount = result.value.items.size,
                        errorCode = result.value.partialError?.code,
                        sourceFailureCode = result.value.partialError?.sourceFailureCode,
                        malformedStage = result.value.partialError?.malformedStage,
                        httpStatus = result.value.partialError?.httpStatus,
                    )
                    result.value
                }
            }
            val candidates = lookup.items
            val normalizedTitle = normalizeProviderWorkTitle(title)
            val matches = exactFacetMatches(title, target.facetId, candidates)
            // Source association is deliberately a shadow work-level portfolio.
            // Multiple corroborated HIDs never become one preferred edition or
            // Reader authority merely because their authors/title match.
            observeSourcePortfolio(
                canonicalTitleId,
                title,
                target,
                canonicalCreators,
                exactFacetMatches(title, target.facetId, candidates, retainConflictingObservations = true),
                nativePreviews,
            ).forEach { assessment -> collectedWorkSources[assessment.ref] = assessment }
            if (!lookup.complete || incompleteResearchLookup) {
                // MangaAll can have more upstream source pages than the Host's
                // bounded lookup permits. Retain verified work evidence, but
                // never choose an edition from a non-exhaustive candidate set.
                traceLookupCandidates(
                    canonicalTitleId,
                    target,
                    queryIndex,
                    title,
                    candidates,
                    matches,
                    selected = null,
                    primary = null,
                )
                trace(
                    canonicalTitleId,
                    target,
                    DiagnosticStage.LOOKUP,
                    DiagnosticOutcome.PARTIAL,
                    candidates = candidates.size,
                    exactMatches = matches.size,
                    bindings = 0,
                )
                val confirmedSources = collectedWorkSources.values
                    .filter(ProviderWorkSourceAssessment::canCollectProvisionalChapters)
                    .take(MAX_COVERAGE_CONTENDERS)
                // An incomplete primary-name search must not suppress independently
                // published aliases in the bounded research collector. Once any
                // query is incomplete, later aliases can contribute provisional
                // evidence only; they cannot create an exact edition binding.
                if (confirmedSources.isEmpty() && queryIndex < titles.lastIndex &&
                    (nativeMangaDotPortfolioResearch || mangaAll) &&
                    (lookup.partialError == null || canContinueAliasLookup(lookup.partialError))
                ) {
                    incompleteResearchLookup = true
                    unresolved = true
                    continue
                }
                return ProviderCallResult.Success(
                    BindingDiscovery(
                        unresolved = true,
                        workSources = confirmedSources,
                        nativePreviews = nativePreviews,
                    ),
                )
            }
            val sourcePrimaryMatches = matches.filter { normalizeProviderWorkTitle(it.title) == normalizedTitle }
            val priorAmbiguous = ambiguousCandidates
            val primary = sourcePrimaryMatches.singleOrNull()
            val unqualifiedPrimary = sourcePrimaryMatches
                .filterNot {
                    ProviderWorkSourcePortfolio.hasSourceAttestedAlternateEdition(
                        target.registration.descriptor.id,
                        it,
                        title,
                    )
                }
                .singleOrNull()
            // An exact name does not identify an edition. An independent
            // catalog author may eliminate a homonymous *different work*
            // only when every rival supplies positive, contradictory authors.
            // A missing creator, two same-author HIDs, or an explicit edition
            // qualifier remains unresolved.
            val strictCreatorKeys = canonicalCreators?.mapNotNull(::normalizedCreator)?.toSet()
            val authorCorroborated = matches.takeIf { it.size > 1 }?.singleOrNull { contender ->
                canonicalCreators != null &&
                    !ProviderWorkSourcePortfolio.hasSourceAttestedAlternateEdition(
                        target.registration.descriptor.id,
                        contender,
                        title,
                    ) &&
                    contender.authors.any { normalizedCreator(it) in strictCreatorKeys.orEmpty() } &&
                    matches.filter { it.externalWorkId != contender.externalWorkId }.all { rival ->
                        rival.authors.isNotEmpty() &&
                            rival.authors.none { normalizedCreator(it) in strictCreatorKeys.orEmpty() } &&
                            !ProviderWorkSourcePortfolio.hasPossibleCreatorMatch(
                                target.registration.descriptor.id,
                                rival,
                                canonicalCreators.orEmpty(),
                            )
                    }
            }
            // Only one currently readable English source may be selected when
            // independently verified canonical authors match *every* exact HID
            // and all other HIDs explicitly attest a completely empty English
            // first page. An unknown, failed, unprobed, colored or also-readable
            // alternative remains ambiguous. This is a reading-source decision,
            // not a claim of unique canonical edition or chapter total.
            val uniqueReadable = matches
                .takeIf { priorAmbiguous == null && it.size in 2..MAX_COVERAGE_CONTENDERS }
                ?.takeIf {
                    canonicalCreators != null && it.all { work ->
                        !ProviderWorkSourcePortfolio.hasSourceAttestedAlternateEdition(
                            target.registration.descriptor.id,
                            work,
                            title,
                        ) &&
                            work.authors.isNotEmpty() &&
                            work.authors.any { normalizedCreator(it) in strictCreatorKeys.orEmpty() }
                    }
                }
                ?.singleOrNull { work ->
                    work.coverageOutcome == ProviderCoverageOutcome.OBSERVED &&
                        work.coverageObservedCount?.let { it > 0 } == true &&
                        matches.filter { it.externalWorkId != work.externalWorkId }.all { rival ->
                            rival.coverageOutcome == ProviderCoverageOutcome.EMPTY &&
                                rival.coverageObservedCount == 0 &&
                                rival.coverageHasMore == false
                        }
                }
            val candidate = when {
                uniqueReadable != null -> uniqueReadable
                priorAmbiguous == null && matches.size > 1 && authorCorroborated != null ->
                    authorCorroborated
                // An ambiguous first lookup may only be narrowed to a work
                // already seen. All rivals must explicitly identify a different
                // editorial variant: title similarity and chapter count alone
                // cannot establish canonical edition identity.
                priorAmbiguous != null -> primary?.takeIf { selected ->
                    !ProviderWorkSourcePortfolio.hasSourceAttestedAlternateEdition(
                        target.registration.descriptor.id,
                        selected,
                        title,
                    ) &&
                        priorAmbiguous.any { it.externalWorkId == selected.externalWorkId } &&
                        priorAmbiguous
                            .filter { it.externalWorkId != selected.externalWorkId }
                            .all {
                                ProviderWorkSourcePortfolio.hasSourceAttestedAlternateEdition(
                                    target.registration.descriptor.id,
                                    it,
                                    selected.title,
                                )
                            }
                }
                matches.size == 1 &&
                    !ProviderWorkSourcePortfolio.hasSourceAttestedAlternateEdition(
                        target.registration.descriptor.id,
                        matches.single(),
                        title,
                    ) -> matches.single()
                primary != null &&
                    !ProviderWorkSourcePortfolio.hasSourceAttestedAlternateEdition(
                        target.registration.descriptor.id,
                        primary,
                        title,
                    ) &&
                    matches
                        .filter { it.externalWorkId != primary.externalWorkId }
                        .all {
                            ProviderWorkSourcePortfolio.hasSourceAttestedAlternateEdition(
                                target.registration.descriptor.id,
                                it,
                                primary.title,
                            )
                        } -> primary
                // Two work IDs may carry the same primary title, while only
                // one source entry explicitly declares itself a special edition
                // in its own alternative names. This is affirmative source
                // metadata, not a popularity/rank/chapter-count guess.
                unqualifiedPrimary != null && matches
                    .filter { it.externalWorkId != unqualifiedPrimary.externalWorkId }
                    .all {
                        ProviderWorkSourcePortfolio.hasSourceAttestedAlternateEdition(
                            target.registration.descriptor.id,
                            it,
                            unqualifiedPrimary.title,
                        )
                    } -> unqualifiedPrimary
                matches.size > 1 -> {
                    ambiguousCandidates = matches
                    null
                }
                else -> null
            }
            val decision = when {
                candidate != null && candidate == uniqueReadable ->
                    DiagnosticProviderLookupDecision.UNIQUE_READABLE_SOURCE
                candidate != null && candidate == authorCorroborated ->
                    DiagnosticProviderLookupDecision.AUTHOR_CORROBORATED
                candidate != null -> DiagnosticProviderLookupDecision.SELECTED
                sourcePrimaryMatches.size > 1 -> DiagnosticProviderLookupDecision.MULTIPLE_PRIMARY_IDENTITIES
                matches.isNotEmpty() -> DiagnosticProviderLookupDecision.AMBIGUOUS_EDITION
                else -> DiagnosticProviderLookupDecision.NO_MATCH
            }
            if (decision == DiagnosticProviderLookupDecision.MULTIPLE_PRIMARY_IDENTITIES ||
                decision == DiagnosticProviderLookupDecision.AMBIGUOUS_EDITION
            ) {
                unresolved = true
            }
            traceLookupCandidates(
                canonicalTitleId = canonicalTitleId,
                target = target,
                queryIndex = queryIndex,
                queryTitle = title,
                candidates = candidates,
                matches = matches,
                selected = candidate,
                primary = primary,
            )
            trace(
                canonicalTitleId,
                target,
                DiagnosticStage.LOOKUP,
                when {
                    candidate != null -> DiagnosticOutcome.ACCEPTED
                    matches.isEmpty() -> DiagnosticOutcome.EMPTY
                    else -> DiagnosticOutcome.REJECTED
                },
                candidates = candidates.size,
                exactMatches = matches.size,
                bindings = if (candidate != null) 1 else 0,
                lookupDecision = decision,
            )
            if (candidate == null) {
                // A verified work may be represented by several HIDs. Once
                // even one source independently corroborates its author AND an
                // observed chapter page, record those chapters provisionally
                // without selecting an edition. Unknown rivals stay unresolved.
                // Extra title lookups cannot turn this work-level proof into
                // editorial authority, and would consume the 20-second budget.
                val confirmedSources = collectedWorkSources.values
                    .filter(ProviderWorkSourceAssessment::canCollectProvisionalChapters)
                if (confirmedSources.isNotEmpty()) {
                    return ProviderCallResult.Success(
                        BindingDiscovery(
                            unresolved = true,
                            workSources = confirmedSources.take(MAX_COVERAGE_CONTENDERS),
                            nativePreviews = nativePreviews,
                        ),
                    )
                }
                continue
            }

            val now = clock()
            val binding = ProviderReadingBinding(
                id = bindingId(
                    canonicalTitleId = canonicalTitleId,
                    providerId = target.registration.descriptor.id,
                    facetId = target.facetId,
                    externalWorkId = candidate.externalWorkId,
                ),
                canonicalTitleId = canonicalTitleId,
                ref = ProviderBindingRef(
                    providerId = target.registration.descriptor.id,
                    facetId = target.facetId,
                    externalWorkId = candidate.externalWorkId,
                ),
                verification = ProviderBindingVerification.EXACT,
                availability = ProviderBindingAvailability.AVAILABLE,
                createdAt = now,
                updatedAt = now,
            )
            if (!bindingRepository.insertIfAbsent(binding)) {
                // A user-confirmed edition or another discovery won the same slot.
                // Never create a second Provider identity or fetch chapters using this stale result.
                trace(canonicalTitleId, target, DiagnosticStage.BINDING, DiagnosticOutcome.REJECTED)
                return ProviderCallResult.Success(BindingDiscovery(unresolved = true))
            }
            return ProviderCallResult.Success(BindingDiscovery(binding = binding))
        }
        return ProviderCallResult.Success(
            BindingDiscovery(
                unresolved = unresolved,
                nativePreviews = nativePreviews,
                workSources = if (incompleteResearchLookup) {
                    collectedWorkSources.values
                        .filter(ProviderWorkSourceAssessment::canCollectProvisionalChapters)
                        .take(MAX_COVERAGE_CONTENDERS)
                } else {
                    emptyList()
                },
            ),
        )
    }

    private data class NativeChapterPreview(
        val checkpoint: ProviderProvisionalCursorCheckpoint?,
        val page: ProviderPage<ProviderChapterObservation>,
        val observedAt: Long,
    ) {
        val cursor: ProviderCursor? get() = checkpoint?.nextCursor
    }

    /**
     * Native coverage requires either the isolated research contract or an
     * explicit grant from the installed-package Host. Neither source lookup
     * metadata nor a package version by itself grants this normal-app path.
     */
    private suspend fun observeNativeSourcePreviews(
        canonicalTitleId: String,
        target: ReadingTarget,
        queryTitle: String,
        canonicalCreators: Set<String>?,
        candidates: List<ProviderWorkCandidate>,
        nativePreviews: MutableMap<ProviderBindingRef, NativeChapterPreview>?,
        independentlyVerifiedMangaUpdatesId: String?,
    ): List<ProviderWorkCandidate> {
        val descriptor = target.registration.descriptor
        if (canonicalCreators.isNullOrEmpty()) return emptyList()
        val scoped = candidates.filter {
            MangaAllNativeChapterCoverage.supports(
                descriptor.version.code,
                ProviderBindingRef(descriptor.id, target.facetId, it.externalWorkId),
            )
        }
        if (scoped.map { it.externalWorkId }.distinct().size > MAX_COVERAGE_CONTENDERS) return emptyList()
        val contenders = if (nativeMangaDotPortfolioResearch) {
            scoped
        } else {
            val allowed = scoped.map { it.externalWorkId }.distinct().filter { id ->
                gateway.supportsNativeChapterCoverage(
                    ProviderBindingRef(descriptor.id, target.facetId, id),
                    descriptor.version.code,
                )
            }.toSet()
            scoped.filter { it.externalWorkId in allowed }
        }
        if (contenders.isEmpty()) return emptyList()
        val assessments = ProviderWorkSourcePortfolio.assess(
            descriptor.id,
            target.facetId,
            queryTitle,
            canonicalCreators,
            contenders,
            independentlyVerifiedMangaUpdatesId,
            requiredCreatorGroups = researchRequiredCreatorGroups,
        ).associateBy { it.ref.externalWorkId }
        val previews = mutableListOf<ProviderWorkCandidate>()
        var activePreview: ProviderBindingRef? = null
        suspend fun catalogIsCurrent(identity: String?): Boolean =
            identity == null || verifiedMangaUpdatesResearchIdentity(canonicalTitleId) == identity

        suspend fun fetchPreview(
            ref: ProviderBindingRef,
            cursor: ProviderCursor?,
        ): ProviderCallResult<ProviderPage<ProviderChapterObservation>> {
            activePreview = ref
            val started = System.nanoTime()
            traceChapterRequest(canonicalTitleId, target, ref, 1, DiagnosticOutcome.STARTED)
            val result = gateway.chapters(descriptor.id, ProviderReadingChaptersRequest(ref, cursor = cursor))
            val page = (result as? ProviderCallResult.Success)?.value
            val error = (result as? ProviderCallResult.Failure)?.error
            traceChapterRequest(
                canonicalTitleId,
                target,
                ref,
                1,
                if (page != null) DiagnosticOutcome.SUCCEEDED else DiagnosticOutcome.FAILED,
                itemCount = page?.items?.size,
                error = error,
                elapsedMillis = (System.nanoTime() - started) / 1_000_000L,
            )
            activePreview = null
            return result
        }

        // Keep completed native previews even if a later contender consumes
        // the bounded preview budget. The 20 s outer lane deadline stays intact.
        withTimeoutOrNull(MAX_RESEARCH_NATIVE_PREVIEW_MILLIS) {
            for (candidate in contenders) {
                if (previews.any { it.externalWorkId == candidate.externalWorkId }) continue
                val assessment = assessments[candidate.externalWorkId] ?: continue
                val catalogOnly = assessment.workVerification == ProviderWorkVerification.CATALOG_CORROBORATED
                val catalogIdentity = if (catalogOnly) {
                    independentlyVerifiedMangaUpdatesId ?: continue
                } else {
                    if (assessment.workVerification != ProviderWorkVerification.AUTHOR_CORROBORATED) continue
                    null
                }
                if (assessment.editionQualification != ProviderSourceEditionQualification.UNRESOLVED) continue
                // A positive duplicate cannot lend its identity to an incomplete
                // candidate row used for the actual native chapter attestation.
                val individual = ProviderWorkSourcePortfolio.assess(
                    descriptor.id,
                    target.facetId,
                    queryTitle,
                    canonicalCreators,
                    listOf(candidate),
                    independentlyVerifiedMangaUpdatesId,
                    requiredCreatorGroups = researchRequiredCreatorGroups,
                ).single()
                if (individual.workVerification != assessment.workVerification ||
                    individual.editionQualification != assessment.editionQualification
                ) {
                    continue
                }
                if (!catalogIsCurrent(catalogIdentity)) continue
                val fingerprint = if (catalogIdentity != null) {
                    catalogCursorFingerprint(target.registration.configurationFingerprint, catalogIdentity)
                } else {
                    target.registration.configurationFingerprint
                }
                // A fresh preview of this exact HID can replace its saved generation.
                // Validate a saved continuation before attempting a fresh start.
                val saved = provisionalCursorRepository?.get(
                    canonicalTitleId,
                    assessment.ref,
                    descriptor.version.code,
                    fingerprint,
                )
                if (saved != null && saved.completedPages >= MAX_PROVISIONAL_CURSOR_PAGES) continue
                val previewObservedAt = clock()
                val initial = fetchPreview(assessment.ref, saved?.nextCursor)
                val restart = saved != null && initial is ProviderCallResult.Failure &&
                    initial.error.code == ProviderErrorCode.SOURCE_READ_ERROR &&
                    initial.error.httpStatus == null && initial.error.sourceFailureCode == null
                if (!catalogIsCurrent(catalogIdentity)) continue
                val result = if (restart) {
                    // Exact same independently corroborated work; the old snapshot may
                    // have expired or been replaced. Only one fresh start, not
                    // an arbitrary retry or an authoritative inventory.
                    fetchPreview(assessment.ref, null)
                } else {
                    initial
                }
                val page = (result as? ProviderCallResult.Success)?.value ?: continue
                val preview = if (catalogIdentity != null) {
                    MangaAllMangaDotNativeCoverage.fromObservedPage(
                        descriptor.version.code,
                        assessment.ref,
                        candidate,
                        page,
                        independentlyVerifiedMangaUpdatesId = catalogIdentity,
                    )
                } else {
                    MangaAllNativeChapterCoverage.project(descriptor.version.code, assessment.ref, candidate, page)
                }
                if (preview == null) {
                    traceChapterRequest(canonicalTitleId, target, assessment.ref, 1, DiagnosticOutcome.REJECTED)
                    continue
                }
                if (!catalogIsCurrent(catalogIdentity) ||
                    !supplementaryTargetStillAuthorized(canonicalTitleId, target) ||
                    (
                        !nativeMangaDotPortfolioResearch &&
                            !gateway.supportsNativeChapterCoverage(assessment.ref, descriptor.version.code)
                        )
                ) {
                    continue
                }
                if (restart && saved != null) {
                    // Clearing an unusable operational hint never advances past
                    // unwritten evidence. CAS protects a concurrently newer cursor.
                    provisionalCursorRepository?.discard(saved, clock())
                }
                nativePreviews?.set(
                    assessment.ref,
                    NativeChapterPreview(if (restart) null else saved, page, previewObservedAt),
                )
                previews += preview
            }
        }
        activePreview?.let {
            traceChapterRequest(canonicalTitleId, target, it, 1, DiagnosticOutcome.TIMEOUT)
        }
        return previews
    }

    private suspend fun observeSourcePortfolio(
        canonicalTitleId: String,
        queryTitle: String,
        target: ReadingTarget,
        canonicalCreators: Set<String>?,
        matches: List<ProviderWorkCandidate>,
        nativePreviews: MutableMap<ProviderBindingRef, NativeChapterPreview>? = null,
        independentlyVerifiedMangaUpdatesId: String? = null,
    ): List<ProviderWorkSourceAssessment> {
        val repository = workSourceAssociationRepository ?: return emptyList()
        // Keep source-specific trust. Native coverage contracts additionally
        // require a real exact-HID chapter request under a trusted Host grant.
        // A title match alone never qualifies an internal source.
        val trusted = ProviderWorkSourcePortfolio.trustedCandidates(
            providerId = target.registration.descriptor.id,
            facetId = target.facetId,
            candidates = matches,
        ) + observeNativeSourcePreviews(
            canonicalTitleId,
            target,
            queryTitle,
            canonicalCreators,
            matches,
            nativePreviews,
            independentlyVerifiedMangaUpdatesId,
        )
        if (trusted.isEmpty()) return emptyList()
        val assessed = ProviderWorkSourcePortfolio.assess(
            providerId = target.registration.descriptor.id,
            facetId = target.facetId,
            queryTitle = queryTitle,
            independentlyVerifiedAuthors = canonicalCreators,
            candidates = trusted,
            independentlyVerifiedMangaUpdatesId = independentlyVerifiedMangaUpdatesId,
            requiredCreatorGroups = researchRequiredCreatorGroups,
        )
        val retained = mutableListOf<ProviderWorkSourceAssessment>()
        for (assessment in assessed) {
            val catalogIdentity = if (assessment.workVerification == ProviderWorkVerification.CATALOG_CORROBORATED) {
                independentlyVerifiedMangaUpdatesId ?: continue
            } else {
                null
            }
            if (catalogIdentity != null && verifiedMangaUpdatesResearchIdentity(canonicalTitleId) != catalogIdentity) {
                continue
            }
            val proof = if (catalogIdentity != null) {
                MangaAllCatalogWorkIdentityProof.fingerprint(
                    canonicalTitleId,
                    assessment.ref,
                    catalogIdentity,
                    target.registration.descriptor.version.code,
                    target.registration.configurationFingerprint,
                ) ?: continue
            } else {
                null
            }
            try {
                val recorded = repository.observe(
                    ProviderWorkSourceAssociation(
                        canonicalTitleId = canonicalTitleId,
                        ref = assessment.ref,
                        workVerification = assessment.workVerification,
                        editionQualification = assessment.editionQualification,
                        observedAt = clock(),
                        catalogIdentityFingerprint = proof,
                    ),
                )
                if (recorded) {
                    val current = repository.get(assessment.ref)
                    val agrees = current?.canonicalTitleId == canonicalTitleId &&
                        current.workVerification == assessment.workVerification &&
                        current.editionQualification == assessment.editionQualification &&
                        current.catalogIdentityFingerprint == proof
                    if (agrees && catalogIdentity == null) {
                        retained += assessment
                    } else if (agrees && catalogIdentity != null) {
                        // Only the native preview path above can furnish this
                        // in-memory proof. The stored association is not enough.
                        retained += assessment.copy(researchCatalogIdentity = catalogIdentity)
                    }
                }
                traceWorkSourceAssociation(
                    canonicalTitleId,
                    target,
                    assessment,
                    if (recorded) DiagnosticOutcome.ACCEPTED else DiagnosticOutcome.REJECTED,
                )
                if (!recorded) {
                    // The same HID was already associated with another canonical
                    // work. Do not overwrite that independent identity.
                    trace(canonicalTitleId, target, DiagnosticStage.BINDING, DiagnosticOutcome.REJECTED)
                }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                // Local shadow observation failure cannot invalidate existing
                // chapters, user-selected edition, or the Reader's current sources.
                trace(canonicalTitleId, target, DiagnosticStage.BINDING, DiagnosticOutcome.FAILED)
            }
        }
        return retained
    }

    /**
     * An existing MangaAll edition can have a *complete* empty inventory for
     * one language while another internal source has independently corroborated
     * work identity and real numbered chapters. Never replace the preferred
     * ProviderReadingBinding or invent edition equivalence: retain these as
     * source-scoped, additive provisional chapter evidence only.
     */
    private suspend fun collectEmptyBindingAlternatives(
        canonicalTitleId: String,
        titles: List<String>,
        target: ReadingTarget,
        canonicalCreators: Set<String>,
        preferredRef: ProviderBindingRef,
        onPageCollected: CollectProviderPageEvidence,
        onProvisionalCursorReady: (ProviderProvisionalCursorProgress) -> Unit,
    ): ProviderReadingEvidenceCollection {
        var allLookupsComplete = titles.size <= MAX_EMPTY_BINDING_FALLBACK_QUERIES
        for ((queryIndex, title) in titles.take(MAX_EMPTY_BINDING_FALLBACK_QUERIES).withIndex()) {
            val started = System.nanoTime()
            traceLookupAttempt(canonicalTitleId, target, queryIndex, title, DiagnosticOutcome.STARTED)
            // A first-page trusted HID is sufficient for a *provisional* read,
            // not a complete edition lookup. Do not consume every MangaDot page
            // after a source-verified MangaFire alternative has been found.
            val lookupResult = collectLookup(
                providerId = target.registration.descriptor.id,
                title = title,
                requestedLanguage = target.facetId,
                maxPages = MAX_EMPTY_BINDING_FALLBACK_LOOKUP_PAGES,
                stopWhen = { candidates ->
                    val exact = exactFacetMatches(title, target.facetId, candidates)
                    val trusted = ProviderWorkSourcePortfolio.trustedCandidates(
                        providerId = target.registration.descriptor.id,
                        facetId = target.facetId,
                        candidates = exact,
                    )
                    ProviderWorkSourcePortfolio.assess(
                        providerId = target.registration.descriptor.id,
                        facetId = target.facetId,
                        queryTitle = title,
                        independentlyVerifiedAuthors = canonicalCreators,
                        candidates = trusted,
                        requiredCreatorGroups = researchRequiredCreatorGroups,
                    ).any { it.ref != preferredRef && it.canCollectProvisionalChapters }
                },
            )
            val lookup = when (lookupResult) {
                is ProviderCallResult.Failure -> {
                    traceLookupAttempt(
                        canonicalTitleId,
                        target,
                        queryIndex,
                        title,
                        DiagnosticOutcome.FAILED,
                        elapsedMillis = (System.nanoTime() - started) / 1_000_000L,
                        errorCode = lookupResult.error.code,
                        sourceFailureCode = lookupResult.error.sourceFailureCode,
                        malformedStage = lookupResult.error.malformedStage,
                        httpStatus = lookupResult.error.httpStatus,
                    )
                    allLookupsComplete = false
                    continue
                }
                is ProviderCallResult.Success -> lookupResult.value
            }
            if (!lookup.complete) allLookupsComplete = false
            traceLookupAttempt(
                canonicalTitleId,
                target,
                queryIndex,
                title,
                if (lookup.complete) DiagnosticOutcome.SUCCEEDED else DiagnosticOutcome.PARTIAL,
                elapsedMillis = (System.nanoTime() - started) / 1_000_000L,
                candidateCount = lookup.items.size,
                errorCode = lookup.partialError?.code,
                sourceFailureCode = lookup.partialError?.sourceFailureCode,
                malformedStage = lookup.partialError?.malformedStage,
                httpStatus = lookup.partialError?.httpStatus,
            )
            val matches = exactFacetMatches(title, target.facetId, lookup.items, retainConflictingObservations = true)
            traceLookupCandidates(
                canonicalTitleId = canonicalTitleId,
                target = target,
                queryIndex = queryIndex,
                queryTitle = title,
                candidates = lookup.items,
                matches = matches,
                selected = null,
                primary = null,
            )
            val nativePreviews = mutableMapOf<ProviderBindingRef, NativeChapterPreview>()
            val verified = observeSourcePortfolio(
                canonicalTitleId,
                title,
                target,
                canonicalCreators,
                matches.filterNot { it.externalWorkId == preferredRef.externalWorkId },
                nativePreviews,
            ).filter { assessment ->
                assessment.ref != preferredRef && assessment.canCollectProvisionalChapters
            }.take(MAX_COVERAGE_CONTENDERS)
            if (verified.isNotEmpty()) {
                trace(
                    canonicalTitleId,
                    target,
                    DiagnosticStage.LOOKUP,
                    DiagnosticOutcome.PARTIAL,
                    candidates = lookup.items.size,
                    exactMatches = matches.size,
                    bindings = 0,
                )
                return collectUnresolvedWorkSources(
                    canonicalTitleId = canonicalTitleId,
                    target = target,
                    sources = verified,
                    onPageCollected = onPageCollected,
                    onProvisionalCursorReady = onProvisionalCursorReady,
                    nativePreviews = nativePreviews,
                )
            }
        }
        // Only an exhaustively checked set of alternative queries can affirm
        // that the previously completed preferred-empty snapshot is complete.
        // Failed or bounded lookups remain partial and are retried later.
        return ProviderReadingEvidenceCollection(complete = allLookupsComplete)
    }

    private fun exactFacetMatches(
        title: String,
        facetId: String?,
        candidates: List<ProviderWorkCandidate>,
        retainConflictingObservations: Boolean = false,
    ): List<ProviderWorkCandidate> {
        val normalizedTitle = normalizeProviderWorkTitle(title)
        val matching = candidates.asSequence()
            .filter { candidate ->
                facetId == null || candidate.language == null ||
                    candidate.language.equals(facetId, ignoreCase = true)
            }
            .filter { candidate ->
                sequenceOf(candidate.title)
                    .plus(candidate.aliases.asSequence())
                    .any { normalizeProviderWorkTitle(it) == normalizedTitle }
            }
        return if (retainConflictingObservations) {
            matching.distinct().toList()
        } else {
            matching.distinctBy(ProviderWorkCandidate::externalWorkId).toList()
        }
    }

    /**
     * A work can have more than one author-corroborated source HID. Collect
     * separately from each bounded source without declaring any edition
     * canonical, overriding a preferred binding or publishing an authoritative
     * snapshot. Source chapter IDs remain scoped to their own HID.
     */
    private suspend fun collectUnresolvedWorkSources(
        canonicalTitleId: String,
        target: ReadingTarget,
        sources: List<ProviderWorkSourceAssessment>,
        onPageCollected: CollectProviderPageEvidence,
        onProvisionalCursorReady: (ProviderProvisionalCursorProgress) -> Unit,
        nativePreviews: Map<ProviderBindingRef, NativeChapterPreview> = emptyMap(),
    ): ProviderReadingEvidenceCollection {
        val evidence = mutableListOf<ChapterEvidence>()
        val progress = mutableListOf<ProviderProvisionalCursorProgress>()
        for (source in sources.take(MAX_COVERAGE_CONTENDERS)) {
            if (!source.canCollectProvisionalChapters) continue
            val versionCode = target.registration.descriptor.version.code
            val catalogIdentity = source.researchCatalogIdentity
            val proof = if (catalogIdentity != null) {
                MangaAllCatalogWorkIdentityProof.fingerprint(
                    canonicalTitleId,
                    source.ref,
                    catalogIdentity,
                    target.registration.descriptor.version.code,
                    target.registration.configurationFingerprint,
                ) ?: continue
            } else {
                null
            }
            suspend fun sourceStillCurrent(): Boolean {
                if (!supplementaryTargetStillAuthorized(canonicalTitleId, target)) return false
                if (catalogIdentity != null &&
                    verifiedMangaUpdatesResearchIdentity(canonicalTitleId) != catalogIdentity
                ) {
                    return false
                }
                val current = workSourceAssociationRepository?.get(source.ref) ?: return false
                return current.canonicalTitleId == canonicalTitleId &&
                    current.workVerification == source.workVerification &&
                    current.editionQualification == ProviderSourceEditionQualification.UNRESOLVED &&
                    current.catalogIdentityFingerprint == proof
            }
            if (!sourceStillCurrent()) continue
            val fingerprint = if (catalogIdentity != null) {
                catalogCursorFingerprint(target.registration.configurationFingerprint, catalogIdentity)
            } else {
                target.registration.configurationFingerprint
            }
            val saved = provisionalCursorRepository?.get(
                canonicalTitleId,
                source.ref,
                versionCode,
                fingerprint,
            )
            if (saved != null) {
                // Content-free evidence that a previous refresh resumed this HID;
                // no raw cursor, title or chapter identifier is exported.
                trace(
                    canonicalTitleId,
                    target,
                    DiagnosticStage.PERSIST,
                    DiagnosticOutcome.REUSED,
                    pageCount = saved.completedPages,
                )
            }
            val remainingPageBudget = MAX_PROVISIONAL_CURSOR_PAGES - (saved?.completedPages ?: 0)
            if (remainingPageBudget <= 0) {
                trace(
                    canonicalTitleId,
                    target,
                    DiagnosticStage.READ,
                    DiagnosticOutcome.FAILED,
                    errorCode = ProviderErrorCode.RESOURCE_LIMIT,
                )
                continue
            }
            val observedAt = clock()
            val sourceBinding = ProviderReadingBinding(
                // Only an ephemeral transport to the existing paginated fetcher.
                // It is NEVER inserted into ProviderReadingBindingRepository.
                id = bindingId(
                    canonicalTitleId,
                    source.ref.providerId,
                    source.ref.facetId,
                    source.ref.externalWorkId,
                ),
                canonicalTitleId = canonicalTitleId,
                ref = source.ref,
                verification = ProviderBindingVerification.EXACT,
                availability = ProviderBindingAvailability.AVAILABLE,
                createdAt = observedAt,
                updatedAt = observedAt,
            )
            val trustedPages = mutableListOf<Pair<List<ProviderChapterObservation>, Long>>()
            var lastPage = 0
            var activePage = 0
            var lastAcceptedCursor: ProviderCursor? = saved?.nextCursor
            var acceptedPages = 0
            // The preview belongs to this invocation and exact checkpoint, not
            // just its opaque cursor string. A changed page count can indicate
            // a new generation even if the source reuses the same cursor.
            // Reuse the original observation timestamp, not the later collection time.
            val preview = nativePreviews[source.ref]?.takeIf { it.checkpoint == saved }
            val chapterGateway = object : ProviderReadingGateway by gateway {
                private var firstRequest = true

                override suspend fun chapters(
                    providerId: ProviderId,
                    request: ProviderReadingChaptersRequest,
                ): ProviderCallResult<ProviderPage<ProviderChapterObservation>> {
                    if (!sourceStillCurrent()) return malformed()
                    val reuse = preview != null && firstRequest && providerId == source.ref.providerId &&
                        request.binding == source.ref && request.cursor == preview.cursor
                    firstRequest = false
                    val result = if (reuse && preview != null) {
                        ProviderCallResult.Success(preview.page)
                    } else {
                        gateway.chapters(providerId, request)
                    }
                    return if (sourceStillCurrent()) result else malformed()
                }
            }
            val result = withTimeoutOrNull(MAX_WORK_SOURCE_COLLECTION_MILLIS) {
                RefreshProviderReadingChapters(
                    gateway = chapterGateway,
                    evidenceAdapter = evidenceAdapter,
                    // A complete technical page sequence is not an editorial
                    // snapshot. Never detach chapters from an unverified edition.
                    publishSnapshot = null,
                    clock = { preview?.observedAt ?: clock() },
                    onPageAccepted = { nextCursor ->
                        lastAcceptedCursor = nextCursor
                        acceptedPages++
                    },
                    onPageStarted = { index ->
                        activePage = index
                        traceChapterRequest(canonicalTitleId, target, source.ref, index, DiagnosticOutcome.STARTED)
                    },
                    onPageFinished = { index, count, errorCode, elapsedMillis ->
                        if (errorCode == null) {
                            traceChapterRequest(
                                canonicalTitleId,
                                target,
                                source.ref,
                                index,
                                DiagnosticOutcome.SUCCEEDED,
                                itemCount = count,
                                elapsedMillis = elapsedMillis,
                            )
                        }
                    },
                    onPageFailure = { index, error, elapsedMillis ->
                        traceChapterRequest(
                            canonicalTitleId,
                            target,
                            source.ref,
                            index,
                            DiagnosticOutcome.FAILED,
                            error = error,
                            elapsedMillis = elapsedMillis,
                        )
                    },
                    onPageCollected = { page, pageObservedAt ->
                        trustedPages += page.toList() to pageObservedAt
                        if (diagnostics.detailedCaptureActive) {
                            traceReadingPageDetail(canonicalTitleId, target, source.ref, lastPage, page)
                        }
                    },
                    onPageObserved = { pageCount, observations ->
                        lastPage = pageCount
                        trace(
                            canonicalTitleId,
                            target,
                            DiagnosticStage.READ,
                            DiagnosticOutcome.PARTIAL,
                            observed = observations,
                            pageCount = pageCount,
                            name = DiagnosticEventName.PROVIDER_READING_PAGE,
                        )
                    },
                ).execute(
                    sourceBinding,
                    startingCursor = saved?.nextCursor,
                    allowPartialPageLimit = true,
                    remainingPageBudget = remainingPageBudget,
                )
            }
            if (result is ProviderCallResult.Failure && !canRetainProvisionalPages(result.error)) {
                // Authorization, identity, policy and structural failures invalidate
                // this HID's pending pages. Other independent source lanes survive.
                trustedPages.clear()
            }
            when (result) {
                null -> {
                    // A bounded partial fetch is technical evidence, never an
                    // editorial snapshot. Report the exact unfinished page only
                    // under explicit detailed capture (public MangaFire HID).
                    if (activePage > 0) {
                        traceChapterRequest(
                            canonicalTitleId,
                            target,
                            source.ref,
                            activePage,
                            DiagnosticOutcome.TIMEOUT,
                        )
                    }
                    trace(
                        canonicalTitleId,
                        target,
                        DiagnosticStage.READ,
                        DiagnosticOutcome.TIMEOUT,
                        observed = trustedPages.sumOf { it.first.size },
                        pageCount = lastPage,
                    )
                }
                is ProviderCallResult.Failure -> trace(
                    canonicalTitleId,
                    target,
                    DiagnosticStage.READ,
                    DiagnosticOutcome.FAILED,
                    errorCode = result.error.code,
                )
                is ProviderCallResult.Success -> trace(
                    canonicalTitleId,
                    target,
                    DiagnosticStage.READ,
                    DiagnosticOutcome.PARTIAL,
                    observed = result.value,
                )
            }
            if (!sourceStillCurrent()) continue
            trustedPages.forEach { (page, pageObservedAt) ->
                // Reuse the provisional evidence already built for timeout salvage.
                // Rehashing the same chapter IDs would allocate a second copy.
                evidence += onPageCollected(source.ref, page, pageObservedAt, proof)
            }
            if (trustedPages.isNotEmpty() && acceptedPages > 0) {
                val pageCount = (saved?.completedPages ?: 0) + acceptedPages
                if (pageCount <= MAX_PROVISIONAL_CURSOR_PAGES) {
                    val advance = ProviderProvisionalCursorProgress(
                        canonicalTitleId = canonicalTitleId,
                        ref = source.ref,
                        providerVersionCode = versionCode,
                        configurationFingerprint = fingerprint,
                        expectedCursor = saved?.nextCursor,
                        nextCursor = lastAcceptedCursor,
                        completedPages = pageCount,
                        recordedAt = clock(),
                    )
                    progress += advance
                    // Safe for the outer deadline: the validated source pages have
                    // already been converted to additive evidence by onPageCollected.
                    onProvisionalCursorReady(advance)
                }
            }
        }
        return ProviderReadingEvidenceCollection(
            bindingCount = 0,
            complete = false,
            partialEvidence = evidence,
            cursorProgress = progress,
        )
    }

    private suspend fun collectLookup(
        providerId: ProviderId,
        title: String,
        requestedLanguage: String?,
        maxPages: Int = MAX_LOOKUP_PAGES,
        stopWhen: (suspend (List<ProviderWorkCandidate>) -> Boolean)? = null,
        startingCursor: ProviderCursor? = null,
        expectedSourcePrefix: String? = null,
        catalogEvidenceVersion: Int? = null,
    ): ProviderCallResult<LookupSnapshot> {
        val items = mutableListOf<ProviderWorkCandidate>()
        val seenCursors = mutableSetOf<String>()
        startingCursor?.let { seenCursors.add(it.value) }
        var cursor: ProviderCursor? = startingCursor
        var pageCount = 0
        while (true) {
            if (++pageCount > maxPages) {
                return if (providerId.value == "app.tsuzuki.mangaall") {
                    ProviderCallResult.Success(
                        LookupSnapshot(items.toList(), complete = false, continuation = cursor),
                    )
                } else {
                    malformed()
                }
            }
            val page = when (
                val result = gateway.lookup(
                    providerId = providerId,
                    request = ProviderReadingLookupRequest(
                        titles = listOf(title),
                        cursor = cursor,
                        requestedLanguage = requestedLanguage,
                        catalogEvidenceVersion = catalogEvidenceVersion,
                        coverageEvidenceVersion = if (
                            providerId.value == "app.tsuzuki.mangafire" ||
                            providerId.value == "app.tsuzuki.mangaall"
                        ) {
                            1
                        } else {
                            null
                        },
                    ),
                )
            ) {
                is ProviderCallResult.Failure -> {
                    // A later transient source outage cannot invalidate already
                    // decoded and bounded source candidates. MangaAll may retain
                    // them only as an INCOMPLETE work lookup: never auto-bind
                    // an edition or publish a canonical chapter snapshot.
                    // Malformed/schema/policy failures still fail closed.
                    if (
                        providerId.value == "app.tsuzuki.mangaall" &&
                        items.isNotEmpty() &&
                        result.error.code in RECOVERABLE_LOOKUP_ERRORS
                    ) {
                        return ProviderCallResult.Success(
                            LookupSnapshot(items.toList(), complete = false, partialError = result.error),
                        )
                    }
                    return result
                }
                is ProviderCallResult.Success -> result.value
            }
            if (expectedSourcePrefix != null &&
                page.items.any { !it.externalWorkId.startsWith(expectedSourcePrefix) }
            ) {
                return malformed()
            }
            items += page.items
            if (items.size > MAX_LOOKUP_ITEMS) {
                return if (providerId.value == "app.tsuzuki.mangaall") {
                    ProviderCallResult.Success(
                        LookupSnapshot(items.take(MAX_LOOKUP_ITEMS), complete = false),
                    )
                } else {
                    malformed()
                }
            }
            val next = page.nextCursor ?: break
            // Evidence-only early exit is deliberately INCOMPLETE; it cannot
            // auto-select an edition or claim an authoritative chapter total.
            if (stopWhen?.invoke(items) == true) {
                return ProviderCallResult.Success(LookupSnapshot(items.toList(), complete = false))
            }
            if (!seenCursors.add(next.value)) return malformed()
            cursor = next
        }
        return ProviderCallResult.Success(LookupSnapshot(items.toList(), complete = true))
    }

    /**
     * Keep the preferred inventory in its own bounded target. Supplemental
     * source lanes use the same global semaphore and cannot replace a binding.
     * The Host must attest scoped native support before any lane is created.
     */
    private suspend fun targetStillAuthorized(
        canonicalTitleId: String,
        target: ReadingTarget,
        preferredBinding: ProviderReadingBinding?,
    ): Boolean {
        if (providerRegistry.registration(target.registration.descriptor.id) != target.registration ||
            !supplementaryTargetStillAuthorized(canonicalTitleId, target)
        ) {
            return false
        }
        val selected = preferredBinding ?: return true
        return try {
            val current = bindingRepository.get(canonicalTitleId, selected.ref.providerId, selected.ref.facetId)
            current?.id == selected.id && current.ref == selected.ref &&
                current.availability == ProviderBindingAvailability.AVAILABLE
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun supplementaryTargetStillAuthorized(
        canonicalTitleId: String,
        target: ReadingTarget,
    ): Boolean {
        val preferred = target.supplementaryPreferred ?: return true
        return try {
            val current = bindingRepository.get(canonicalTitleId, preferred.providerId, preferred.facetId)
            current?.ref == preferred && current.availability == ProviderBindingAvailability.AVAILABLE &&
                providerRegistry.registration(preferred.providerId) == target.registration &&
                target.researchSource in gateway.nativeCoverageSourceIds(
                    preferred.providerId,
                    preferred.facetId,
                    target.registration.descriptor.version.code,
                )
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            false
        }
    }

    private suspend fun supplementaryTargets(
        canonicalTitleId: String,
        target: ReadingTarget,
    ): List<ReadingTarget> {
        if (target.researchSource != null ||
            target.registration.descriptor.id.value != "app.tsuzuki.mangaall" ||
            workSourceAssociationRepository == null
        ) {
            return listOf(target)
        }
        return try {
            val descriptor = target.registration.descriptor
            val preferred = bindingRepository.get(canonicalTitleId, descriptor.id, target.facetId)
                ?.takeIf { it.availability == ProviderBindingAvailability.AVAILABLE }?.ref
                ?: return listOf(target)
            val preferredSource = MangaAllReadingIdentity.sourceId(preferred) ?: return listOf(target)
            val authorized = gateway.nativeCoverageSourceIds(descriptor.id, target.facetId, descriptor.version.code)
                .intersect(MangaAllNativeChapterCoverage.sourceIds(descriptor.version.code, target.facetId))
                .filterNot { it == preferredSource }
                .sorted()
            if (authorized.isEmpty()) return listOf(target)
            listOf(target.copy(hasSupplementaryTargets = true)) + authorized.map { source ->
                target.copy(researchSource = source, supplementaryPreferred = preferred)
            }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            listOf(target)
        }
    }

    private fun readingTargets(): List<ReadingTarget> = providerRegistry.providers()
        .asSequence()
        .filter { registration -> registration.lifecycleStatus == ProviderLifecycleStatus.ENABLED }
        .filter { registration -> registration.descriptor.runtime == ProviderRuntimeKind.SCRIPT }
        .filter { registration -> REQUIRED_CAPABILITIES.all { it in registration.enabledCapabilities } }
        .flatMap { registration ->
            val facets = registration.facets.map { it.facetId }.ifEmpty { listOf(null) }
            facets.asSequence().flatMap { facetId ->
                if (nativeMangaDotPortfolioResearch &&
                    registration.descriptor.id.value == "app.tsuzuki.mangaall" &&
                    registration.descriptor.version.code == 11L
                ) {
                    PORTFOLIO_RESEARCH_SOURCES.asSequence()
                        .filter { MangaAllReadingIdentity.supportsSourceLanguage(it, facetId) }
                        .filter { researchSourceIds == null || it in researchSourceIds }
                        .map { ReadingTarget(registration, facetId, it) }
                } else if (researchSourceIds == null) {
                    sequenceOf(ReadingTarget(registration, facetId))
                } else {
                    emptySequence()
                }
            }
        }
        .sortedWith(
            compareBy<ReadingTarget>(
                { it.registration.descriptor.id.value },
                { it.facetId.orEmpty() },
            ),
        )
        .toList()

    /**
     * Source requests that never return still leave an unmatched STARTED event,
     * followed by the collector's timeout event. This records the exact query
     * index at which the budget expired without logging upstream error text.
     */
    private fun traceLookupAttempt(
        titleId: String,
        target: ReadingTarget,
        queryIndex: Int,
        queryTitle: String,
        outcome: DiagnosticOutcome,
        elapsedMillis: Long? = null,
        candidateCount: Int? = null,
        errorCode: ProviderErrorCode? = null,
        sourceFailureCode: ProviderLookupFailureCode? = null,
        malformedStage: DiagnosticProviderMalformedResultStage? = null,
        httpStatus: Int? = null,
    ) {
        if (!diagnostics.detailedCaptureActive) return
        runCatching {
            val attributes = buildMap<String, DiagnosticAttributeValue> {
                put("provider_id", DiagnosticAttributeValue.Text(target.registration.descriptor.id.value))
                put(
                    "provider_version_code",
                    DiagnosticAttributeValue.Number(target.registration.descriptor.version.code.toLong()),
                )
                diagnostics.canonicalTitleReference(titleId)?.let {
                    put("canonical_title_ref", DiagnosticAttributeValue.Text(it))
                }
                put("query_index", DiagnosticAttributeValue.Number((queryIndex + 1).toLong()))
                when (target.researchSource) {
                    "mangadex" -> DiagnosticMangaAllNetworkSource.MANGADEX
                    "mangadot" -> DiagnosticMangaAllNetworkSource.MANGADOT
                    else -> null
                }?.let { put("mangaall_network_source", DiagnosticAttributeValue.Code(it)) }
                if (target.registration.descriptor.id.value == "app.tsuzuki.mangafire") {
                    put("provider_lookup_title", DiagnosticAttributeValue.Text(queryTitle.take(256)))
                }
                candidateCount?.let { put("candidate_count", DiagnosticAttributeValue.Number(it.toLong())) }
                errorCode?.let { put("provider_error_code", DiagnosticAttributeValue.Text(it.name)) }
                malformedStage?.let { put("provider_malformed_stage", DiagnosticAttributeValue.Code(it)) }
                sourceFailureCode?.let { reason ->
                    val category = when (reason) {
                        ProviderLookupFailureCode.CHALLENGE_BLOCKED -> DiagnosticErrorCategory.CAPTCHA
                        ProviderLookupFailureCode.HTTP_ERROR -> DiagnosticErrorCategory.HTTP
                        ProviderLookupFailureCode.INVALID_RESPONSE -> DiagnosticErrorCategory.MALFORMED_RESPONSE
                        ProviderLookupFailureCode.UNCLASSIFIED_ERROR -> DiagnosticErrorCategory.UNKNOWN
                    }
                    put("error_category", DiagnosticAttributeValue.Code(category))
                }
                httpStatus?.let { put("http_status", DiagnosticAttributeValue.Number(it.toLong())) }
            }
            diagnostics.record(
                StructuredDiagnosticEvent(
                    timestampMillis = clock().coerceAtLeast(0L),
                    severity = DiagnosticSeverity.DEBUG,
                    subsystem = DiagnosticSubsystem.CHAPTER,
                    name = DiagnosticEventName.PROVIDER_READING_LOOKUP_ATTEMPT,
                    sessionId = diagnostics.sessionId,
                    operationId = null,
                    stage = DiagnosticStage.LOOKUP,
                    outcome = outcome,
                    durationMillis = elapsedMillis?.coerceIn(0L, 86_400_000L),
                    attributes = attributes,
                ),
            )
        }
    }

    /**
     * Intentionally includes public MangaFire identifiers and names ONLY during a user-triggered
     * detailed capture. The normal diagnostic stream remains pseudonymized. The sanitizer limits
     * IDs/text and only permits public HTTPS MangaFire title paths (no tokens/query/fragment).
     * Chapter counts are emitted only when explicitly attested by the Provider.
     */
    private fun traceLookupCandidates(
        canonicalTitleId: String,
        target: ReadingTarget,
        queryIndex: Int,
        queryTitle: String,
        candidates: List<ProviderWorkCandidate>,
        matches: List<ProviderWorkCandidate>,
        selected: ProviderWorkCandidate?,
        primary: ProviderWorkCandidate?,
    ) {
        val providerId = target.registration.descriptor.id.value
        if (!diagnostics.detailedCaptureActive || providerId !in setOf(
                "app.tsuzuki.mangafire",
                "app.tsuzuki.mangaall",
            )
        ) {
            return
        }
        runCatching {
            // MangaAll is one Provider with several content sources. Sampling
            // only the first 20 hits hides later sources when MangaDex fills
            // the front of the lookup. Keep a bounded, source-balanced sample
            // while preserving the upstream candidate index in diagnostics.
            val sampled = if (providerId == "app.tsuzuki.mangaall") {
                balancedSourceCandidateSample(
                    candidates = candidates,
                    maxTotal = MAX_DIAGNOSTIC_CANDIDATES,
                    maxPerSource = MAX_DIAGNOSTIC_CANDIDATES_PER_SOURCE,
                ) { work ->
                    MangaAllReadingIdentity.sourceId(
                        ProviderBindingRef(target.registration.descriptor.id, target.facetId, work.externalWorkId),
                    )
                }
            } else {
                candidates.withIndex().take(MAX_DIAGNOSTIC_CANDIDATES)
            }
            sampled.forEach { (index, work) ->
                val facetMatches = target.facetId == null ||
                    work.language == null ||
                    work.language.equals(target.facetId, ignoreCase = true)
                val exactMatch = matches.any { it.externalWorkId == work.externalWorkId }
                val reason = when {
                    selected?.externalWorkId == work.externalWorkId -> DiagnosticProviderCandidateReason.SELECTED
                    !facetMatches -> DiagnosticProviderCandidateReason.FACET_MISMATCH
                    ProviderWorkSourcePortfolio.hasSourceAttestedAlternateEdition(
                        target.registration.descriptor.id,
                        work,
                        selected?.title ?: primary?.title ?: queryTitle,
                    ) ->
                        DiagnosticProviderCandidateReason.ALTERNATE_EDITION
                    exactMatch && normalizeProviderWorkTitle(work.title) == normalizeProviderWorkTitle(queryTitle) ->
                        DiagnosticProviderCandidateReason.PRIMARY_MATCH_BLOCKED
                    exactMatch -> DiagnosticProviderCandidateReason.ALIAS_MATCH_BLOCKED
                    else -> DiagnosticProviderCandidateReason.TITLE_MISMATCH
                }
                val aliases = work.aliases
                    .asSequence()
                    .map(String::trim)
                    .filter { it.isNotEmpty() }
                    .take(3)
                    .map { it.take(128) }
                    .joinToString(" | ")
                val attributes = buildMap<String, DiagnosticAttributeValue> {
                    put("provider_id", DiagnosticAttributeValue.Text(target.registration.descriptor.id.value))
                    put(
                        "provider_version_code",
                        DiagnosticAttributeValue.Number(target.registration.descriptor.version.code.toLong()),
                    )
                    work.language?.let { put("language", DiagnosticAttributeValue.Text(it)) }
                    diagnostics.canonicalTitleReference(canonicalTitleId)?.let {
                        put("canonical_title_ref", DiagnosticAttributeValue.Text(it))
                    }
                    put("query_index", DiagnosticAttributeValue.Number((queryIndex + 1).toLong()))
                    put("provider_lookup_title", DiagnosticAttributeValue.Text(queryTitle.take(256)))
                    put("candidate_index", DiagnosticAttributeValue.Number(index.toLong()))
                    put("provider_work_id", DiagnosticAttributeValue.Text(work.externalWorkId))
                    put("provider_work_title", DiagnosticAttributeValue.Text(work.title.take(256)))
                    work.url?.let { put("provider_work_url", DiagnosticAttributeValue.Text(it)) }
                    if (aliases.isNotEmpty()) put("provider_work_aliases", DiagnosticAttributeValue.Text(aliases))
                    work.chapterCount?.let {
                        put("provider_work_chapter_count", DiagnosticAttributeValue.Number(it.toLong()))
                    }
                    work.coverageOutcome?.let {
                        put(
                            "provider_coverage_outcome",
                            DiagnosticAttributeValue.Code(
                                tachiyomi.domain.tsuzuki.diagnostics.DiagnosticProviderCoverageOutcome.valueOf(it.name),
                            ),
                        )
                    }
                    work.coverageObservedCount?.let {
                        put("provider_coverage_observed_count", DiagnosticAttributeValue.Number(it.toLong()))
                    }
                    work.coverageHasMore?.let {
                        put("provider_coverage_has_more", DiagnosticAttributeValue.Flag(it))
                    }
                    work.coverageMinMilli?.let {
                        put("chapter_number_min_milli", DiagnosticAttributeValue.Number(it.toLong()))
                    }
                    work.coverageMaxMilli?.let {
                        put("chapter_number_max_milli", DiagnosticAttributeValue.Number(it.toLong()))
                    }
                    put("provider_candidate_reason", DiagnosticAttributeValue.Code(reason))
                    work.detailOutcome?.let {
                        put(
                            "provider_detail_outcome",
                            DiagnosticAttributeValue.Code(DiagnosticProviderDetailOutcome.valueOf(it.name)),
                        )
                    }
                    work.detailHttpStatus?.let { put("http_status", DiagnosticAttributeValue.Number(it.toLong())) }
                }
                diagnostics.record(
                    StructuredDiagnosticEvent(
                        timestampMillis = clock().coerceAtLeast(0L),
                        severity = DiagnosticSeverity.DEBUG,
                        subsystem = DiagnosticSubsystem.CHAPTER,
                        name = DiagnosticEventName.PROVIDER_READING_CANDIDATE,
                        sessionId = diagnostics.sessionId,
                        operationId = null,
                        stage = DiagnosticStage.LOOKUP,
                        outcome = if (selected?.externalWorkId == work.externalWorkId) {
                            DiagnosticOutcome.ACCEPTED
                        } else if (exactMatch) {
                            DiagnosticOutcome.REJECTED
                        } else {
                            DiagnosticOutcome.SKIPPED
                        },
                        attributes = attributes,
                    ),
                )
            }
        }
    }

    /**
     * A missing finish event plus a READ timeout identifies the exact chapter
     * page where the source stopped responding. No cursor or HTTP body is logged.
     */
    private fun traceChapterRequest(
        titleId: String,
        target: ReadingTarget,
        ref: ProviderBindingRef,
        pageIndex: Int,
        outcome: DiagnosticOutcome,
        itemCount: Int? = null,
        error: ProviderError? = null,
        elapsedMillis: Long? = null,
    ) {
        if (!diagnostics.detailedCaptureActive) return
        runCatching {
            val attributes = buildMap<String, DiagnosticAttributeValue> {
                put("provider_id", DiagnosticAttributeValue.Text(target.registration.descriptor.id.value))
                put(
                    "provider_version_code",
                    DiagnosticAttributeValue.Number(target.registration.descriptor.version.code.toLong()),
                )
                diagnostics.canonicalTitleReference(titleId)?.let {
                    put("canonical_title_ref", DiagnosticAttributeValue.Text(it))
                }
                put("page_index", DiagnosticAttributeValue.Number(pageIndex.toLong()))
                if (target.registration.descriptor.id.value == "app.tsuzuki.mangafire") {
                    put("provider_work_id", DiagnosticAttributeValue.Text(ref.externalWorkId))
                }
                // Keep failures attributable to one internal MangaAll adapter
                // without exposing external chapter IDs or source-written URLs.
                val source = when (MangaAllReadingIdentity.sourceId(ref)) {
                    "mangadex" -> DiagnosticMangaAllNetworkSource.MANGADEX
                    "mangadot" -> DiagnosticMangaAllNetworkSource.MANGADOT
                    "mangafire" -> DiagnosticMangaAllNetworkSource.MANGAFIRE
                    else -> null
                }
                source?.let { put("mangaall_network_source", DiagnosticAttributeValue.Code(it)) }
                itemCount?.let { put("item_count", DiagnosticAttributeValue.Number(it.toLong())) }
                error?.let {
                    put("provider_error_code", DiagnosticAttributeValue.Text(it.code.name))
                    it.malformedStage?.let { stage ->
                        put("provider_malformed_stage", DiagnosticAttributeValue.Code(stage))
                    }
                    it.sourceFailureCode?.let { reason ->
                        val category = when (reason) {
                            ProviderLookupFailureCode.CHALLENGE_BLOCKED -> DiagnosticErrorCategory.CAPTCHA
                            ProviderLookupFailureCode.HTTP_ERROR -> DiagnosticErrorCategory.HTTP
                            ProviderLookupFailureCode.INVALID_RESPONSE -> DiagnosticErrorCategory.MALFORMED_RESPONSE
                            ProviderLookupFailureCode.UNCLASSIFIED_ERROR -> DiagnosticErrorCategory.UNKNOWN
                        }
                        put("error_category", DiagnosticAttributeValue.Code(category))
                    }
                    it.httpStatus?.let { status ->
                        put("http_status", DiagnosticAttributeValue.Number(status.toLong()))
                    }
                }
            }
            diagnostics.record(
                StructuredDiagnosticEvent(
                    timestampMillis = clock().coerceAtLeast(0L),
                    severity = DiagnosticSeverity.DEBUG,
                    subsystem = DiagnosticSubsystem.CHAPTER,
                    name = DiagnosticEventName.PROVIDER_READING_CHAPTER_ATTEMPT,
                    sessionId = diagnostics.sessionId,
                    operationId = null,
                    stage = DiagnosticStage.READ,
                    outcome = outcome,
                    durationMillis = elapsedMillis?.coerceIn(0L, 86_400_000L),
                    attributes = attributes,
                ),
            )
        }
    }

    /**
     * Only an explicitly activated detailed capture can disclose a public HID.
     * Typed reason codes distinguish an unverified work, conflicting creator,
     * source-attested variant and a valid work with unresolved edition.
     */
    private fun traceRequiredCredits(
        titleId: String,
        target: ReadingTarget,
        required: Int,
        matched: Int,
        observed: Int,
    ) {
        if (!diagnostics.detailedCaptureActive) return
        runCatching {
            val attributes = buildMap<String, DiagnosticAttributeValue> {
                put("provider_id", DiagnosticAttributeValue.Text(target.registration.descriptor.id.value))
                diagnostics.canonicalTitleReference(titleId)?.let {
                    put("canonical_title_ref", DiagnosticAttributeValue.Text(it))
                }
                when (target.researchSource) {
                    "mangadex" -> DiagnosticMangaAllNetworkSource.MANGADEX
                    "mangadot" -> DiagnosticMangaAllNetworkSource.MANGADOT
                    else -> null
                }?.let { put("mangaall_network_source", DiagnosticAttributeValue.Code(it)) }
                put("target_source_count", DiagnosticAttributeValue.Number(required.toLong()))
                put("accepted_count", DiagnosticAttributeValue.Number(matched.toLong()))
                put("observation_count", DiagnosticAttributeValue.Number(observed.toLong()))
            }
            diagnostics.record(
                StructuredDiagnosticEvent(
                    timestampMillis = clock().coerceAtLeast(0L),
                    severity = DiagnosticSeverity.DEBUG,
                    subsystem = DiagnosticSubsystem.CHAPTER,
                    name = DiagnosticEventName.PROVIDER_READING_SOURCE_ASSOCIATION,
                    sessionId = diagnostics.sessionId,
                    operationId = null,
                    stage = DiagnosticStage.BINDING,
                    outcome = DiagnosticOutcome.CANDIDATES,
                    attributes = attributes,
                ),
            )
        }
    }

    private fun traceWorkSourceAssociation(
        titleId: String,
        target: ReadingTarget,
        assessment: ProviderWorkSourceAssessment,
        outcome: DiagnosticOutcome,
    ) {
        if (!diagnostics.detailedCaptureActive) return
        runCatching {
            val attributes = buildMap<String, DiagnosticAttributeValue> {
                put("provider_id", DiagnosticAttributeValue.Text(target.registration.descriptor.id.value))
                put("provider_work_id", DiagnosticAttributeValue.Text(assessment.ref.externalWorkId))
                put(
                    "provider_work_verification",
                    DiagnosticAttributeValue.Code(
                        DiagnosticProviderWorkVerification.valueOf(assessment.workVerification.name),
                    ),
                )
                put(
                    "provider_edition_qualification",
                    DiagnosticAttributeValue.Code(
                        DiagnosticProviderEditionQualification.valueOf(assessment.editionQualification.name),
                    ),
                )
                diagnostics.canonicalTitleReference(titleId)?.let {
                    put("canonical_title_ref", DiagnosticAttributeValue.Text(it))
                }
            }
            diagnostics.record(
                StructuredDiagnosticEvent(
                    timestampMillis = clock().coerceAtLeast(0L),
                    severity = DiagnosticSeverity.DEBUG,
                    subsystem = DiagnosticSubsystem.CHAPTER,
                    name = DiagnosticEventName.PROVIDER_READING_SOURCE_ASSOCIATION,
                    sessionId = diagnostics.sessionId,
                    operationId = null,
                    stage = DiagnosticStage.BINDING,
                    outcome = outcome,
                    attributes = attributes,
                ),
            )
        }
    }

    /** The selected HID must remain observable even when lookup was skipped for an existing binding. */
    private fun traceBoundWork(
        titleId: String,
        target: ReadingTarget,
        binding: ProviderReadingBinding,
        outcome: DiagnosticOutcome,
    ) {
        if (!diagnostics.detailedCaptureActive || target.registration.descriptor.id.value != "app.tsuzuki.mangafire") {
            return
        }
        runCatching {
            val attributes = buildMap<String, DiagnosticAttributeValue> {
                put("provider_id", DiagnosticAttributeValue.Text(target.registration.descriptor.id.value))
                put("provider_work_id", DiagnosticAttributeValue.Text(binding.ref.externalWorkId))
                binding.ref.facetId?.let { put("language", DiagnosticAttributeValue.Text(it)) }
                diagnostics.canonicalTitleReference(titleId)?.let {
                    put("canonical_title_ref", DiagnosticAttributeValue.Text(it))
                }
            }
            diagnostics.record(
                StructuredDiagnosticEvent(
                    timestampMillis = clock().coerceAtLeast(0L),
                    severity = DiagnosticSeverity.DEBUG,
                    subsystem = DiagnosticSubsystem.CHAPTER,
                    name = DiagnosticEventName.PROVIDER_READING_BINDING,
                    sessionId = diagnostics.sessionId,
                    operationId = null,
                    stage = DiagnosticStage.BINDING,
                    outcome = outcome,
                    attributes = attributes,
                ),
            )
        }
    }

    /**
     * User-triggered capture only. Source chapter identities are numeric (MangaFire),
     * never recorded as unbounded URLs/labels, and range is encoded in thousandths
     * to preserve decimal specials (e.g. 0.5). These are observations, not chapters
     * guaranteed to be canonical.
     */
    private fun traceReadingPageDetail(
        titleId: String,
        target: ReadingTarget,
        sourceRef: ProviderBindingRef,
        pageNumber: Int,
        page: List<ProviderChapterObservation>,
    ) {
        val providerId = target.registration.descriptor.id.value
        val mangaAllFire = providerId == "app.tsuzuki.mangaall" &&
            MangaAllReadingIdentity.sourceId(sourceRef) == "mangafire"
        if (!diagnostics.detailedCaptureActive || (providerId != "app.tsuzuki.mangafire" && !mangaAllFire)) {
            return
        }
        runCatching {
            val numbers = page.mapNotNull { observation ->
                observation.rawNumber
                    ?.takeIf { it.isFinite() && it >= 0.0 && it <= 1_000_000.0 }
                    ?.times(1_000.0)
                    ?.roundToLong()
            }
            val firstId = page.firstOrNull()?.providerChapterId?.takeIf { it.matches(NUMERIC_CHAPTER_ID) }
            val lastId = page.lastOrNull()?.providerChapterId?.takeIf { it.matches(NUMERIC_CHAPTER_ID) }
            val attributes = buildMap<String, DiagnosticAttributeValue> {
                put("provider_id", DiagnosticAttributeValue.Text(target.registration.descriptor.id.value))
                put("provider_work_id", DiagnosticAttributeValue.Text(sourceRef.externalWorkId))
                if (mangaAllFire) {
                    put(
                        "mangaall_network_source",
                        DiagnosticAttributeValue.Code(DiagnosticMangaAllNetworkSource.MANGAFIRE),
                    )
                }
                diagnostics.canonicalTitleReference(titleId)?.let {
                    put("canonical_title_ref", DiagnosticAttributeValue.Text(it))
                }
                put("page_index", DiagnosticAttributeValue.Number(pageNumber.toLong()))
                put("item_count", DiagnosticAttributeValue.Number(page.size.toLong()))
                if (numbers.isNotEmpty()) {
                    put("chapter_number_min_milli", DiagnosticAttributeValue.Number(numbers.min()))
                    put("chapter_number_max_milli", DiagnosticAttributeValue.Number(numbers.max()))
                }
                firstId?.let { put("provider_chapter_first_id", DiagnosticAttributeValue.Text(it)) }
                lastId?.let { put("provider_chapter_last_id", DiagnosticAttributeValue.Text(it)) }
            }
            diagnostics.record(
                StructuredDiagnosticEvent(
                    timestampMillis = clock().coerceAtLeast(0L),
                    severity = DiagnosticSeverity.DEBUG,
                    subsystem = DiagnosticSubsystem.CHAPTER,
                    name = DiagnosticEventName.PROVIDER_READING_PAGE_DETAIL,
                    sessionId = diagnostics.sessionId,
                    operationId = null,
                    stage = DiagnosticStage.READ,
                    outcome = DiagnosticOutcome.PARTIAL,
                    attributes = attributes,
                ),
            )
        }
    }

    /** Sanitized counters only; no title, alias, URL, external work ID, or chapter labels. */
    private fun trace(
        titleId: String,
        target: ReadingTarget?,
        stage: DiagnosticStage,
        outcome: DiagnosticOutcome,
        targets: Int? = null,
        candidates: Int? = null,
        exactMatches: Int? = null,
        bindings: Int? = null,
        lookupDecision: DiagnosticProviderLookupDecision? = null,
        observed: Int? = null,
        accepted: Int? = null,
        partialCount: Int? = null,
        pageCount: Int? = null,
        completed: Boolean? = null,
        errorCode: ProviderErrorCode? = null,
        malformedStage: DiagnosticProviderMalformedResultStage? = null,
        canonicalAuthorState: DiagnosticProviderCanonicalAuthorState? = null,
        canonicalCreditBasis: DiagnosticProviderCanonicalCreditBasis? = null,
        name: DiagnosticEventName = DiagnosticEventName.PROVIDER_READING_EVIDENCE,
    ) {
        runCatching {
            val attributes = buildMap<String, DiagnosticAttributeValue> {
                target?.let { put("provider_id", DiagnosticAttributeValue.Text(it.registration.descriptor.id.value)) }
                diagnostics.canonicalTitleReference(titleId)?.let {
                    put("canonical_title_ref", DiagnosticAttributeValue.Text(it))
                }
                targets?.let { put("target_source_count", DiagnosticAttributeValue.Number(it.toLong())) }
                candidates?.let { put("candidate_count", DiagnosticAttributeValue.Number(it.toLong())) }
                exactMatches?.let { put("accepted_count", DiagnosticAttributeValue.Number(it.toLong())) }
                bindings?.let { put("binding_count", DiagnosticAttributeValue.Number(it.toLong())) }
                lookupDecision?.let { put("lookup_decision", DiagnosticAttributeValue.Code(it)) }
                canonicalAuthorState?.let {
                    put("provider_canonical_author_state", DiagnosticAttributeValue.Code(it))
                }
                canonicalCreditBasis?.let {
                    put("provider_canonical_credit_basis", DiagnosticAttributeValue.Code(it))
                }
                observed?.let { put("observation_count", DiagnosticAttributeValue.Number(it.toLong())) }
                pageCount?.let { put("page_count", DiagnosticAttributeValue.Number(it.toLong())) }
                accepted?.let { put("chapter_count", DiagnosticAttributeValue.Number(it.toLong())) }
                partialCount?.let { put("partial_evidence_count", DiagnosticAttributeValue.Number(it.toLong())) }
                completed?.let { put("completed", DiagnosticAttributeValue.Flag(it)) }
                errorCode?.let { put("provider_error_code", DiagnosticAttributeValue.Text(it.name)) }
                malformedStage?.let { put("provider_malformed_stage", DiagnosticAttributeValue.Code(it)) }
            }
            diagnostics.record(
                StructuredDiagnosticEvent(
                    timestampMillis = clock().coerceAtLeast(0L),
                    severity = if (outcome in setOf(DiagnosticOutcome.FAILED, DiagnosticOutcome.THREW)) {
                        DiagnosticSeverity.WARN
                    } else {
                        DiagnosticSeverity.INFO
                    },
                    subsystem = DiagnosticSubsystem.CHAPTER,
                    name = name,
                    sessionId = diagnostics.sessionId,
                    operationId = null,
                    stage = stage,
                    outcome = outcome,
                    attributes = attributes,
                ),
            )
        }
    }

    private fun verifiedCreatorNames(
        metadata: ResolvedMetadata,
        credit: ProvenancedMetadata<List<String>>?,
    ): Set<String> = credit
        ?.takeIf { it.externalId != null && metadata.externalIds[it.providerId] == it.externalId }
        ?.value.orEmpty().filter { normalizedCreator(it) != null }.toSet()

    private fun normalizedCreator(value: String): String? {
        // Author order can differ across sources (e.g. ARAKAWA Hiromu).
        // The complete token multiset must match; surname-only fuzzy guesses
        // must never authorize a work/edition binding.
        val tokens = value.trim().lowercase().split(CREATOR_SEPARATORS).filter(String::isNotBlank)
        return tokens.takeIf { it.isNotEmpty() }?.sorted()?.joinToString(" ")
    }

    private fun bindingId(
        canonicalTitleId: String,
        providerId: ProviderId,
        facetId: String?,
        externalWorkId: String,
    ): String {
        val material = listOf(
            canonicalTitleId,
            providerId.value,
            facetId.orEmpty(),
            externalWorkId,
        ).joinToString("\u0000")
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(material.encodeToByteArray())
            .joinToString("") { byte -> "%02x".format(byte.toInt() and 0xFF) }
        return "provider-binding:$digest"
    }

    private fun <T> malformed(): ProviderCallResult<T> = ProviderCallResult.Failure(
        ProviderError(
            code = ProviderErrorCode.MALFORMED_RESULT,
            retryable = false,
        ),
    )

    // Continue a different consented alias only after a transient failure.
    // Do not repeat access refusals, rate limits, malformed/policy failures,
    // or a source's explicit authorization challenge.
    private fun canContinueAliasLookup(error: ProviderError): Boolean =
        error.retryable && !isExplicitSourceRefusal(error) &&
            error.sourceFailureCode != ProviderLookupFailureCode.INVALID_RESPONSE &&
            error.code in RECOVERABLE_LOOKUP_ERRORS

    private fun isExplicitSourceRefusal(error: ProviderError): Boolean =
        error.httpStatus in setOf(401, 403, 429) ||
            error.sourceFailureCode == ProviderLookupFailureCode.CHALLENGE_BLOCKED ||
            error.code in setOf(
                ProviderErrorCode.AUTH_REQUIRED,
                ProviderErrorCode.PERMISSION_DENIED,
                ProviderErrorCode.NETWORK_POLICY,
            )

    private fun canRetainProvisionalPages(error: ProviderError): Boolean =
        error.code in RECOVERABLE_LOOKUP_ERRORS &&
            error.sourceFailureCode != ProviderLookupFailureCode.INVALID_RESPONSE

    private data class LookupSnapshot(
        val items: List<ProviderWorkCandidate>,
        val complete: Boolean,
        // Closed transport failure type for partial diagnostics; no upstream text.
        val partialError: ProviderError? = null,
        // Exact bounded continuation; never an authoritative snapshot.
        val continuation: ProviderCursor? = null,
    )

    private data class BindingDiscovery(
        val binding: ProviderReadingBinding? = null,
        val unresolved: Boolean = false,
        val workSources: List<ProviderWorkSourceAssessment> = emptyList(),
        val nativePreviews: Map<ProviderBindingRef, NativeChapterPreview> = emptyMap(),
    )

    private data class ReadingTarget(
        val registration: ProviderRegistration,
        val facetId: String?,
        val researchSource: String? = null,
        val supplementaryPreferred: ProviderBindingRef? = null,
        val hasSupplementaryTargets: Boolean = false,
    )

    private companion object {
        val PORTFOLIO_RESEARCH_SOURCES = setOf("mangadex", "mangadot")

        // ICE only needs work lookup and chapter observations. ReadingPagesV1
        // belongs to the Reader path, not the independent evidence collector.
        val REQUIRED_CAPABILITIES = setOf(
            ProviderCapabilities.ReadingLookupV1,
            ProviderCapabilities.ReadingChaptersV1,
        )
        val CREATOR_SEPARATORS = Regex("[^\\p{L}\\p{N}]+")
        val NUMERIC_CHAPTER_ID = Regex("^[0-9]{1,32}$")
        const val MAX_COVERAGE_CONTENDERS = 3

        // A54 Bleach code13: page eight began 30 ms before the old
        // 5 s limit after seven successful pages (~0.6 s per request).
        // This small grace never overrides the outer 20 s Provider deadline;
        // incomplete work-source collections remain additive and provisional.
        const val MAX_WORK_SOURCE_COLLECTION_MILLIS = 5_800L
        const val MAX_CONCURRENT_PROVIDERS = 4
        const val MAX_PROVIDER_COLLECTION_MILLIS = 20_000L
        const val MAX_RESEARCH_LOOKUP_MILLIS = 12_000L
        const val MAX_RESEARCH_QUERY_MILLIS = 6_000L
        const val MAX_RESEARCH_NATIVE_PREVIEW_MILLIS = 7_000L

        // A missing catalog snapshot gets one bounded independent identity
        // fetch before source lookup, not an unbounded provider discovery.
        const val MAX_CANONICAL_AUTHOR_BOOTSTRAP_MILLIS = 4_000L
        private val RECOVERABLE_LOOKUP_ERRORS = setOf(
            ProviderErrorCode.TIMEOUT,
            ProviderErrorCode.NETWORK_ERROR,
            ProviderErrorCode.SOURCE_READ_ERROR,
            ProviderErrorCode.HOST_ERROR,
        )
        const val MAX_LOOKUP_PAGES = 8
        const val MAX_EMPTY_BINDING_FALLBACK_LOOKUP_PAGES = 2
        const val MAX_EMPTY_BINDING_FALLBACK_QUERIES = 3
        const val MAX_LOOKUP_ITEMS = 2_000
        const val MAX_DIAGNOSTIC_CANDIDATES = 20
        const val MAX_DIAGNOSTIC_CANDIDATES_PER_SOURCE = 6
    }
}
