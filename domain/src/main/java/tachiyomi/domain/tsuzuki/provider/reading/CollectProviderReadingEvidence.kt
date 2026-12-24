package tachiyomi.domain.tsuzuki.provider.reading

import dev.zacsweers.metro.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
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
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSourceScheduleReason
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticStage
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSubsystem
import tachiyomi.domain.tsuzuki.diagnostics.NoOpStructuredDiagnosticRecorder
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticEvent
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticRecorder
import tachiyomi.domain.tsuzuki.integration.IntegrationId
import tachiyomi.domain.tsuzuki.integration.IntegrationRegistry
import tachiyomi.domain.tsuzuki.integration.interactor.ResolveCanonicalMetadata
import tachiyomi.domain.tsuzuki.integration.model.IntegrationCapability
import tachiyomi.domain.tsuzuki.integration.model.ProvenancedMetadata
import tachiyomi.domain.tsuzuki.integration.model.ResolvedMetadata
import tachiyomi.domain.tsuzuki.integration.repository.CanonicalMetadataSnapshotRepository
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
import java.util.UUID
import kotlin.math.roundToLong

/** One complete chapter inventory emitted by one exact Provider binding. */
data class ProviderReadingEvidenceSnapshot(
    val producerId: String,
    val observedAt: Long,
    val evidence: List<ChapterEvidence>,
    /** Prior durable native pages, rechecked inside reconciliation before detaching anything. */
    val resumedFrom: ProviderProvisionalCursorCheckpoint? = null,
    val bindingRef: ProviderBindingRef? = null,
) {
    init {
        require(producerId.isNotBlank()) { "Provider evidence producer ID must not be blank" }
        require(observedAt >= 0L) { "Provider evidence timestamp must not be negative" }
        require(bindingRef == null || bindingRef.evidenceProducerId() == producerId)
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
        resumedFrom?.let { checkpoint ->
            val prefix = requireNotNull(checkpoint.nativePrefix)
            require(checkpoint.ref.evidenceProducerId() == producerId)
            require(prefix.observedAt == observedAt && prefix.matches(checkpoint.ref, checkpoint.nextCursor))
            require(MangaAllNativeChapterCoverage.supports(checkpoint.providerVersionCode, checkpoint.ref))
            require(evidence.isNotEmpty() && evidence.all { it.canonicalTitleId == checkpoint.canonicalTitleId })
            val priorKeys = prefix.chapterKeys.toHashSet()
            require(evidence.none { it.externalChapterKey in priorKeys })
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
    @Suppress("UNUSED_PARAMETER") constructorMarker: Unit,
) {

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
        constructorMarker = Unit,
    )

    suspend fun execute(canonicalTitleId: String): ProviderReadingEvidenceCollection =
        executeProgressively(canonicalTitleId) { it }

    /**
     * Exact current local source grants for mapping-only replay. This does not
     * perform lookup or transport, promote a provisional association, or treat
     * a cache observation as an editorial binding.
     */
    internal suspend fun replayableMangaAllRefs(canonicalTitleId: String): List<ProviderBindingRef> {
        providerRegistry.awaitReady()
        val targets = readingTargets()
        val bindings = bindingRepository.getByTitle(canonicalTitleId)
        val associations = workSourceAssociationRepository?.getByTitle(canonicalTitleId).orEmpty()
        return (bindings.map { it.ref } + associations.map { it.ref }).distinct().filter { ref ->
            val target = targets.singleOrNull {
                it.registration.descriptor.id == ref.providerId && it.facetId == ref.facetId
            } ?: return@filter false
            if (ref.providerId.value != "app.tsuzuki.mangaall" ||
                !MangaAllReadingIdentity.supportsRequestedLanguage(ref, target.registration.descriptor.version.code)
            ) {
                return@filter false
            }
            val preferred = bindings.singleOrNull { it.ref == ref }
            if (preferred != null && preferredBindingStillCurrent(preferred) && !blocksCollection(preferred)) {
                true
            } else {
                provisionalAssociationAuthorized(canonicalTitleId, ref)
            }
        }
    }

    /** Publish each completed target independently of slower sibling facets. */
    suspend fun executeProgressively(
        canonicalTitleId: String,
        onTargetCollected: suspend (ProviderReadingEvidenceCollection) -> ProviderReadingEvidenceCollection,
    ): ProviderReadingEvidenceCollection {
        require(canonicalTitleId.isNotBlank()) { "Canonical title ID must not be blank" }
        providerRegistry.awaitReady()
        val canonicalTitle = canonicalTitleRepository.getById(canonicalTitleId)
            ?: return ProviderReadingEvidenceCollection(complete = false)
        val targets = readingTargets()
        integrationRegistry?.awaitReady()
        // Own reading-provider IDs are not independent bibliographic anchors.
        suspend fun bibliographicIdentities() = canonicalTitleRepository.getExternalIdentities(canonicalTitleId)
            .filter { it.verified && !it.provider.startsWith("app.tsuzuki.mangaall") }.toSet()
        val initialIdentities = bibliographicIdentities()
        val initialConfiguration = integrationRegistry?.configurationFingerprint()
        val identityGuard = ProviderCollectionIdentityGuard(canonicalTitleId) {
            bibliographicIdentities() == initialIdentities &&
                integrationRegistry?.configurationFingerprint() == initialConfiguration
        }
        // Bootstrap a missing canonical metadata snapshot once via ICE's
        // verified external IDs. The resolver pins active integration config,
        // deduplicates concurrent fetches and never authorizes title-only HIDs.
        // Test fixtures without that resolver use the isolated snapshot store.
        var canonicalAuthorState = DiagnosticProviderCanonicalAuthorState.METADATA_MISSING
        var canonicalCreditBasis = DiagnosticProviderCanonicalCreditBasis.NONE
        var mangaAllCreatorAliases = emptySet<String>()
        val canonicalCreators = try {
            val snapshot = if (canonicalMetadataResolver != null) {
                canonicalMetadataResolver.cached(canonicalTitleId)
            } else {
                canonicalMetadataSnapshotRepository?.get(canonicalTitleId)?.metadata
            }
            // A Kitsu/MU pair can contain a legacy decimal crosswalk whose
            // provenance was not persisted. A general Details snapshot cannot
            // attest that bridge for reading; let the narrow resolver check it.
            val requiresMuRevalidation = canonicalMetadataResolver != null &&
                initialIdentities.any { it.provider == "kitsu" } &&
                initialIdentities.any { it.provider == "mangaupdates" }
            val cached = if (requiresMuRevalidation) {
                snapshot?.copy(
                    authors = snapshot.authors?.takeUnless { it.providerId.value == "mangaupdates" },
                    artists = snapshot.artists?.takeUnless { it.providerId.value == "mangaupdates" },
                )
            } else {
                snapshot
            }
            // A negative snapshot is not evidence that credits are absent.
            // Bootstrap the narrow reading resolver when neither role has
            // usable work-correlated evidence.
            val useCached = cached != null && (
                canonicalMetadataResolver == null ||
                    verifiedCreatorNames(cached, cached.authors).isNotEmpty() ||
                    verifiedCreatorNames(cached, cached.artists).isNotEmpty()
                )
            var usedCached = useCached
            val metadata = if (useCached) {
                canonicalAuthorState = DiagnosticProviderCanonicalAuthorState.UNVERIFIED_CACHED
                val partialCredits = cached != null &&
                    (
                        verifiedCreatorNames(cached, cached.authors).isEmpty() ||
                            verifiedCreatorNames(cached, cached.artists).isEmpty()
                        )
                if (partialCredits && canonicalMetadataResolver != null && targets.any {
                        it.registration.descriptor.id.value == "app.tsuzuki.mangaall" &&
                            it.registration.descriptor.version.code in 17L..20L
                    }
                ) {
                    // A valid writer alone is not proof that the illustrator
                    // credit is absent. A source may expose only the latter.
                    val fresh = try {
                        withTimeoutOrNull(MAX_CANONICAL_AUTHOR_BOOTSTRAP_MILLIS) {
                            canonicalMetadataResolver.resolveReadingIdentity(canonicalTitleId)
                        }?.getOrNull()
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Exception) {
                        null
                    }
                    val supplemented = supplementCachedReadingCredits(checkNotNull(cached), fresh)
                    usedCached = supplemented == cached
                    supplemented
                } else {
                    cached
                }
            } else if (canonicalMetadataResolver != null) {
                val resolved = withTimeoutOrNull(MAX_CANONICAL_AUTHOR_BOOTSTRAP_MILLIS) {
                    canonicalMetadataResolver.resolveReadingIdentity(canonicalTitleId)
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
                mangaAllCreatorAliases = if (original.isNotEmpty() &&
                    targets.any { it.registration.descriptor.id.value == "app.tsuzuki.mangaall" }
                ) {
                    resolvePublishedCreatorAliases(canonicalTitleId, resolved)
                } else {
                    emptySet()
                }
                original.takeIf { it.isNotEmpty() }
            }?.also {
                canonicalAuthorState = if (usedCached) {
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

        // Metadata resolution can persist newly acquired, consented titles.
        // Read them only after that bootstrap, so the first refresh can use them.
        val queryTitles = providerTitleLookupQueries(
            canonicalTitleId,
            canonicalTitle.displayTitle,
            titleNameObservationRepository,
            integrationRegistry,
            maxVariants = MANGAALL_QUERY_VARIANTS,
        )
        if (!identityGuard.isCurrent()) {
            trace(canonicalTitleId, null, DiagnosticStage.SUMMARY, DiagnosticOutcome.REJECTED, completed = false)
            return ProviderReadingEvidenceCollection(complete = false)
        }
        val results = coroutineScope {
            val gate = Semaphore(MAX_CONCURRENT_PROVIDERS)
            val providerGates = targets.map { it.registration.descriptor.id }.distinct()
                .associateWith { Semaphore(MAX_CONCURRENT_FACETS_PER_PROVIDER) }
            targets.map { target ->
                val scope = ProviderReadingDiagnosticScope(
                    target.operationId,
                    runCatching { diagnostics.canonicalTitleReference(canonicalTitleId) }.getOrNull(),
                    target.facetId,
                )
                async(scope + identityGuard) {
                    val collected = withTargetPermit(
                        canonicalTitleId,
                        target,
                        providerGates.getValue(target.registration.descriptor.id),
                        DiagnosticSourceScheduleReason.FACET_PERMIT_WAIT,
                    ) {
                        withTargetPermit(
                            canonicalTitleId,
                            target,
                            gate,
                            DiagnosticSourceScheduleReason.GLOBAL_PERMIT_WAIT,
                        ) collect@{
                            if (!providerCollectionIdentityCurrent(canonicalTitleId) ||
                                providerRegistry.registration(target.registration.descriptor.id) != target.registration
                            ) {
                                trace(
                                    canonicalTitleId,
                                    target,
                                    DiagnosticStage.RESOLVE,
                                    DiagnosticOutcome.REJECTED,
                                    scheduleReason = DiagnosticSourceScheduleReason.AUTHORIZATION_CHANGED,
                                )
                                return@collect ProviderReadingEvidenceCollection(complete = false)
                            }
                            val targetTitles = if (target.registration.descriptor.id.value == "app.tsuzuki.mangaall") {
                                queryTitles
                            } else {
                                queryTitles.take(DEFAULT_PROVIDER_QUERY_VARIANTS)
                            }
                            val targetCreators = if (target.registration.descriptor.id.value ==
                                "app.tsuzuki.mangaall"
                            ) {
                                canonicalCreators?.plus(mangaAllCreatorAliases)
                            } else {
                                canonicalCreators
                            }
                            // Keep accepted pages across the bounded coroutine cancellation. They
                            // remain additive evidence only, not an authoritative full inventory.
                            val partial = mutableListOf<ChapterEvidence>()
                            // Source progress can finish before the 20 s Provider deadline.
                            // Retain it only after those pages entered the provisional evidence buffer.
                            val readyCursors = mutableListOf<ProviderProvisionalCursorProgress>()
                            var activeStage = DiagnosticStage.LOOKUP
                            var preferredBinding: ProviderReadingBinding? = null
                            var blockedPreferredBinding: ProviderReadingBinding? = null
                            var discoveredPortfolio: BindingDiscovery? = null
                            var preferredInventoryEmpty = false
                            val finished = withTimeoutOrNull(MAX_PROVIDER_COLLECTION_MILLIS) {
                                collectTarget(
                                    canonicalTitleId = canonicalTitleId,
                                    titles = targetTitles,
                                    target = target,
                                    canonicalCreators = targetCreators,
                                    onStageChanged = { activeStage = it },
                                    onPreferredBindingSelected = { preferredBinding = it },
                                    onBlockedBinding = { blockedPreferredBinding = it },
                                    onDiscoverySourcesReady = { discoveredPortfolio = it },
                                    onPreferredInventoryComplete = { preferredInventoryEmpty = it },
                                    onProvisionalCursorReady = { advance ->
                                        readyCursors.removeAll { it.ref == advance.ref }
                                        readyCursors += advance
                                    },
                                    onPageCollected = { binding, page, observedAt ->
                                        evidenceAdapter.toEvidence(
                                            canonicalTitleId = canonicalTitleId,
                                            binding = binding,
                                            observations = page,
                                            observedAt = observedAt,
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
                            val registrationUnchanged = providerRegistry.registration(
                                target.registration.descriptor.id,
                            ) == target.registration
                            val stillEnabled = providerCollectionIdentityCurrent(canonicalTitleId) &&
                                registrationUnchanged &&
                                (
                                    preferredBinding?.let { binding ->
                                        preferredBindingStillCurrent(binding) &&
                                            !blocksCollection(binding) &&
                                            (
                                                !MangaAllNativeChapterCoverage.supports(
                                                    target.registration.descriptor.version.code,
                                                    binding.ref,
                                                ) || nativeCoverageStillAuthorized(target, binding.ref)
                                                )
                                    } ?: true
                                    )
                            if (!stillEnabled) {
                                trace(
                                    canonicalTitleId,
                                    target,
                                    DiagnosticStage.PERSIST,
                                    DiagnosticOutcome.REJECTED,
                                    bindings = if (preferredBinding != null) 1 else 0,
                                    observed = finished?.snapshots.orEmpty().sumOf { it.evidence.size },
                                    partialCount = finished?.partialEvidence?.size ?: partial.size,
                                    completed = false,
                                    scheduleReason = DiagnosticSourceScheduleReason.AUTHORIZATION_CHANGED,
                                )
                            }
                            val primary = (
                                finished ?: ProviderReadingEvidenceCollection(
                                    // READ is entered only after a verified binding was selected
                                    // and persisted. A later timeout cannot erase that fact.
                                    bindingCount = if (preferredBinding != null) 1 else 0,
                                    complete = false,
                                )
                                ).copy(
                                snapshots = if (stillEnabled) finished?.snapshots.orEmpty() else emptyList(),
                                complete = stillEnabled && finished?.complete == true,
                                partialEvidence = when {
                                    !stillEnabled -> emptyList()
                                    finished == null -> partial.toList()
                                    else -> finished.partialEvidence
                                },
                                cursorProgress = if (stillEnabled) {
                                    finished?.cursorProgress ?: readyCursors.toList()
                                } else {
                                    emptyList()
                                },
                            )
                            // A completed preferred snapshot is not contingent on another
                            // internal source being available. Give supplementation its
                            // own bounded lane after the primary deadline has finished.
                            val blockedFallback = preferredBinding == null && blockedPreferredBinding != null &&
                                target.registration.descriptor.id.value == "app.tsuzuki.mangaall" &&
                                target.registration.descriptor.version.code in 11L..20L
                            val selected = preferredBinding ?: blockedPreferredBinding.takeIf { blockedFallback }
                            val independent = discoveredPortfolio
                            if (stillEnabled && finished != null && selected == null && independent != null) {
                                collectIndependentUnresolvedSources(canonicalTitleId, target, independent)
                            } else if (stillEnabled && targetCreators != null && selected != null &&
                                (blockedFallback || !blocksCollection(selected))
                            ) {
                                collectSupplementarySources(
                                    canonicalTitleId,
                                    targetTitles,
                                    target,
                                    targetCreators,
                                    primary,
                                    selected,
                                    preferredInventoryEmpty,
                                    discovery = independent?.takeIf { it.binding == selected },
                                )
                            } else {
                                primary
                            }
                        }
                    }
                    // Release network permits before potentially slow local reconciliation.
                    val publicationStart = System.nanoTime()
                    val publishable = if (providerCollectionIdentityCurrent(canonicalTitleId) &&
                        providerRegistry.registration(target.registration.descriptor.id) == target.registration
                    ) {
                        collected
                    } else {
                        traceTargetPublication(
                            canonicalTitleId,
                            target,
                            collected,
                            DiagnosticOutcome.REJECTED,
                            publicationStart,
                        )
                        ProviderReadingEvidenceCollection(complete = false)
                    }
                    traceTargetPublication(canonicalTitleId, target, publishable, DiagnosticOutcome.STARTED)
                    try {
                        onTargetCollected(publishable).also { published ->
                            traceTargetPublication(
                                canonicalTitleId,
                                target,
                                published,
                                if (published.complete) DiagnosticOutcome.SUCCEEDED else DiagnosticOutcome.PARTIAL,
                                publicationStart,
                            )
                        }
                    } catch (_: ProviderCollectionIdentityChanged) {
                        traceTargetPublication(
                            canonicalTitleId,
                            target,
                            publishable,
                            DiagnosticOutcome.REJECTED,
                            publicationStart,
                        )
                        ProviderReadingEvidenceCollection(complete = false)
                    } catch (error: CancellationException) {
                        traceTargetPublication(
                            canonicalTitleId,
                            target,
                            collected,
                            error.interruptionOutcome(),
                            publicationStart,
                        )
                        throw error
                    } catch (error: Exception) {
                        traceTargetPublication(
                            canonicalTitleId,
                            target,
                            collected,
                            DiagnosticOutcome.FAILED,
                            publicationStart,
                        )
                        throw error
                    }
                }
            }.awaitAll()
        }

        val collection = ProviderReadingEvidenceCollection(
            snapshots = results.flatMap(ProviderReadingEvidenceCollection::snapshots),
            bindingCount = results.sumOf(ProviderReadingEvidenceCollection::bindingCount),
            partialEvidence = results.flatMap(ProviderReadingEvidenceCollection::partialEvidence),
            cursorProgress = results.flatMap(ProviderReadingEvidenceCollection::cursorProgress),
            complete = results.all(ProviderReadingEvidenceCollection::complete),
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
            }
        }
    }

    /**
     * Invoked only after RefreshChapterEvidence has durably reconciled this
     * round's provisional observations. Never advance over unwritten pages.
     */
    suspend fun commitProvisionalCursors(
        progress: List<ProviderProvisionalCursorProgress>,
        verifiedTechnicalInventories: Set<ProviderProvisionalCursorProgress> = emptySet(),
    ): Set<ProviderBindingRef> {
        val repository = provisionalCursorRepository ?: return progress.mapTo(linkedSetOf()) { it.ref }
        // Rejected/failed attempts, not a CAS acknowledgement of successful ones.
        val rejected = linkedSetOf<ProviderBindingRef>()
        for (advance in progress) {
            val persistenceOperation = UUID.randomUUID().toString()
            fun report(reason: DiagnosticSourceScheduleReason, outcome: DiagnosticOutcome) =
                traceSourceSchedule(
                    advance.canonicalTitleId,
                    advance.ref,
                    reason,
                    outcome,
                    name = DiagnosticEventName.PROVIDER_READING_CURSOR_PERSISTENCE,
                    operationId = persistenceOperation,
                )

            val authorized = try {
                val registration = providerRegistry.registration(advance.ref.providerId)
                if (registration == null ||
                    registration.lifecycleStatus != ProviderLifecycleStatus.ENABLED ||
                    registration.descriptor.version.code != advance.providerVersionCode ||
                    registration.configurationFingerprint != advance.configurationFingerprint
                ) {
                    report(DiagnosticSourceScheduleReason.CURSOR_COMMIT_SKIPPED, DiagnosticOutcome.SKIPPED)
                    false
                } else if (!provisionalAssociationAuthorized(advance.canonicalTitleId, advance.ref) ||
                    (
                        MangaAllNativeChapterCoverage.supports(advance.providerVersionCode, advance.ref) &&
                            !gateway.supportsNativeChapterCoverage(advance.ref, advance.providerVersionCode)
                        )
                ) {
                    report(DiagnosticSourceScheduleReason.CURSOR_COMMIT_SKIPPED, DiagnosticOutcome.REJECTED)
                    false
                } else if (!providerCollectionIdentityCurrent(advance.canonicalTitleId)) {
                    report(DiagnosticSourceScheduleReason.AUTHORIZATION_CHANGED, DiagnosticOutcome.REJECTED)
                    false
                } else {
                    true
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (advance.providerVersionCode !in 17L..20L ||
                    error is ProviderCollectionIdentityChanged ||
                    !providerCollectionIdentityCurrent(advance.canonicalTitleId)
                ) {
                    throw error
                }
                report(DiagnosticSourceScheduleReason.AUTHORIZATION_CHECK_FAILED, DiagnosticOutcome.THREW)
                false
            }
            if (!authorized) {
                rejected += advance.ref
                continue
            }
            val receipt = advance.technicalInventory.takeIf { advance in verifiedTechnicalInventories }
            report(DiagnosticSourceScheduleReason.CURSOR_COMMIT_REQUESTED, DiagnosticOutcome.STARTED)
            try {
                repository.commit(advance.copy(technicalInventory = receipt))
            } catch (error: CancellationException) {
                report(DiagnosticSourceScheduleReason.CURSOR_COMMIT_FAILED, DiagnosticOutcome.CANCELLED)
                throw error
            } catch (error: Exception) {
                report(DiagnosticSourceScheduleReason.CURSOR_COMMIT_FAILED, DiagnosticOutcome.FAILED)
                if (advance.providerVersionCode !in 17L..20L ||
                    error is ProviderCollectionIdentityChanged ||
                    !providerCollectionIdentityCurrent(advance.canonicalTitleId)
                ) {
                    throw error
                }
                // Evidence was reconciled before this call. Leave the failed
                // generation for safe replay; do not block other cursor writes.
                rejected += advance.ref
                continue
            }
            if (diagnostics.detailedCaptureActive && advance.technicalInventory != null) {
                val receiptOperation = UUID.randomUUID().toString()
                fun reportReceipt(reason: DiagnosticSourceScheduleReason, outcome: DiagnosticOutcome) =
                    traceSourceSchedule(
                        advance.canonicalTitleId,
                        advance.ref,
                        reason,
                        outcome,
                        observed = receipt?.chapterCount,
                        name = DiagnosticEventName.PROVIDER_READING_CURSOR_PERSISTENCE,
                        operationId = receiptOperation,
                    )
                try {
                    val readback = if (receipt != null) {
                        repository.getTechnicalInventory(
                            advance.canonicalTitleId,
                            advance.ref,
                            advance.providerVersionCode,
                            advance.configurationFingerprint,
                        )
                    } else {
                        null
                    }
                    val recorded = receipt != null && readback == receipt &&
                        provisionalAssociationAuthorized(advance.canonicalTitleId, advance.ref)
                    reportReceipt(
                        if (recorded) {
                            DiagnosticSourceScheduleReason.TECHNICAL_INVENTORY_RECORDED
                        } else {
                            DiagnosticSourceScheduleReason.TECHNICAL_INVENTORY_NOT_VERIFIED
                        },
                        if (recorded) DiagnosticOutcome.SUCCEEDED else DiagnosticOutcome.PARTIAL,
                    )
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    reportReceipt(
                        DiagnosticSourceScheduleReason.TECHNICAL_INVENTORY_READBACK_FAILED,
                        DiagnosticOutcome.FAILED,
                    )
                }
            }
            // Readback is diagnostic only, not an atomic CAS acknowledgement.
            // Another refresh can legitimately advance the row before this read.
            if (diagnostics.detailedCaptureActive) {
                try {
                    val persisted = repository.get(
                        advance.canonicalTitleId,
                        advance.ref,
                        advance.providerVersionCode,
                        advance.configurationFingerprint,
                    )
                    val matches = if (advance.nextCursor == null) {
                        persisted == null
                    } else {
                        persisted != null && persisted.nextCursor == advance.nextCursor &&
                            persisted.completedPages == advance.completedPages &&
                            persisted.nativePrefix == advance.nativePrefix
                    }
                    report(
                        if (matches) {
                            DiagnosticSourceScheduleReason.CURSOR_READBACK_MATCHED
                        } else {
                            DiagnosticSourceScheduleReason.CURSOR_READBACK_DIFFERENT
                        },
                        if (matches) DiagnosticOutcome.SUCCEEDED else DiagnosticOutcome.PARTIAL,
                    )
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    report(DiagnosticSourceScheduleReason.CURSOR_READBACK_FAILED, DiagnosticOutcome.FAILED)
                }
            }
        }
        return rejected
    }

    /** Recheck the exact persisted generation and current authorization before terminal promotion. */
    suspend fun canPublishResumedSnapshot(checkpoint: ProviderProvisionalCursorCheckpoint): Boolean = try {
        checkResumedSnapshotAuthorization(checkpoint)
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        if (checkpoint.providerVersionCode !in 17L..20L ||
            error is ProviderCollectionIdentityChanged ||
            !providerCollectionIdentityCurrent(checkpoint.canonicalTitleId)
        ) {
            throw error
        }
        // No readable witness means no snapshot promotion or additive suffix
        // fallback. This rejection must not abort publication of sibling facets.
        traceSourceSchedule(
            checkpoint.canonicalTitleId,
            checkpoint.ref,
            DiagnosticSourceScheduleReason.AUTHORIZATION_CHECK_FAILED,
            DiagnosticOutcome.THREW,
            name = DiagnosticEventName.PROVIDER_READING_CURSOR_PERSISTENCE,
            operationId = UUID.randomUUID().toString(),
        )
        false
    }

    private suspend fun checkResumedSnapshotAuthorization(checkpoint: ProviderProvisionalCursorCheckpoint): Boolean {
        val prefix = checkpoint.nativePrefix ?: return false
        if (!prefix.matches(checkpoint.ref, checkpoint.nextCursor) ||
            !MangaAllNativeChapterCoverage.supports(checkpoint.providerVersionCode, checkpoint.ref)
        ) {
            return false
        }
        val registration = providerRegistry.registration(checkpoint.ref.providerId) ?: return false
        if (registration.lifecycleStatus != ProviderLifecycleStatus.ENABLED ||
            registration.descriptor.version.code != checkpoint.providerVersionCode ||
            registration.configurationFingerprint != checkpoint.configurationFingerprint ||
            !provisionalAssociationAuthorized(checkpoint.canonicalTitleId, checkpoint.ref) ||
            !gateway.supportsNativeChapterCoverage(checkpoint.ref, checkpoint.providerVersionCode)
        ) {
            return false
        }
        val binding = bindingRepository.get(
            checkpoint.canonicalTitleId,
            checkpoint.ref.providerId,
            checkpoint.ref.facetId,
        ) ?: return false
        if (binding.ref != checkpoint.ref || binding.availability != ProviderBindingAvailability.AVAILABLE ||
            blocksCollection(binding)
        ) {
            return false
        }
        return provisionalCursorRepository?.get(
            checkpoint.canonicalTitleId,
            checkpoint.ref,
            checkpoint.providerVersionCode,
            checkpoint.configurationFingerprint,
        ) == checkpoint
    }

    private suspend fun collectTarget(
        canonicalTitleId: String,
        titles: List<String>,
        target: ReadingTarget,
        canonicalCreators: Set<String>?,
        onStageChanged: (DiagnosticStage) -> Unit,
        onPreferredBindingSelected: (ProviderReadingBinding) -> Unit,
        onBlockedBinding: (ProviderReadingBinding) -> Unit,
        onDiscoverySourcesReady: (BindingDiscovery) -> Unit,
        onPreferredInventoryComplete: (Boolean) -> Unit,
        onProvisionalCursorReady: (ProviderProvisionalCursorProgress) -> Unit,
        onPageCollected: suspend (ProviderBindingRef, List<ProviderChapterObservation>, Long) -> List<ChapterEvidence>,
    ): ProviderReadingEvidenceCollection {
        var diagnosticStage = DiagnosticStage.LOOKUP
        return try {
            val existing = bindingRepository.get(
                canonicalTitleId = canonicalTitleId,
                providerId = target.registration.descriptor.id,
                facetId = target.facetId,
            )?.takeIf { it.availability == ProviderBindingAvailability.AVAILABLE }
            if (existing != null) {
                if (blocksCollection(existing)) {
                    // Preserve the preferred slot, but let independently verified
                    // alternatives use the separate supplementary deadline if
                    // revalidation fails or times out. Never read the blocked HID.
                    onBlockedBinding(existing)
                    if (!revalidateBlockedBinding(existing, titles, target, canonicalCreators)) {
                        trace(canonicalTitleId, target, DiagnosticStage.BINDING, DiagnosticOutcome.REJECTED)
                        return ProviderReadingEvidenceCollection(complete = false)
                    }
                }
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
                    discovery.value.also { resolved ->
                        if (resolved.binding != null && resolved.workSources.isNotEmpty()) {
                            onDiscoverySourcesReady(resolved)
                        }
                    }.binding ?: return if (discovery.value.workSources.isNotEmpty()) {
                        diagnosticStage = DiagnosticStage.READ
                        onStageChanged(diagnosticStage)
                        val descriptor = target.registration.descriptor
                        if (descriptor.id.value == "app.tsuzuki.mangaall" && descriptor.version.code in 17L..20L) {
                            // Keep the independently verified portfolio, but do not spend
                            // the remaining discovery deadline on its chapter collection.
                            onDiscoverySourcesReady(discovery.value)
                            ProviderReadingEvidenceCollection(complete = false)
                        } else {
                            collectUnresolvedWorkSources(
                                canonicalTitleId = canonicalTitleId,
                                target = target,
                                sources = discovery.value.workSources,
                                nativePreviews = discovery.value.nativePreviews,
                                onPageCollected = onPageCollected,
                                onProvisionalCursorReady = onProvisionalCursorReady,
                            )
                        }
                    } else {
                        ProviderReadingEvidenceCollection(complete = !discovery.value.unresolved)
                    }
            }

            if (existing == null) {
                traceBoundWork(canonicalTitleId, target, binding, DiagnosticOutcome.ACCEPTED)
            }
            if (!preferredBindingStillCurrent(binding) ||
                providerRegistry.registration(target.registration.descriptor.id) != target.registration ||
                !providerCollectionIdentityCurrent(canonicalTitleId)
            ) {
                trace(canonicalTitleId, target, DiagnosticStage.BINDING, DiagnosticOutcome.REJECTED)
                return ProviderReadingEvidenceCollection(complete = false)
            }
            onPreferredBindingSelected(binding)
            diagnosticStage = DiagnosticStage.READ
            onStageChanged(diagnosticStage)
            val descriptor = target.registration.descriptor
            if (descriptor.id.value == "app.tsuzuki.mangaall" &&
                !MangaAllReadingIdentity.supportsRequestedLanguage(binding.ref, descriptor.version.code)
            ) {
                return ProviderReadingEvidenceCollection(complete = false)
            }
            val fingerprint = target.registration.configurationFingerprint
            val cursorStore = provisionalCursorRepository
            val checkpointAuthorized = descriptor.id.value == "app.tsuzuki.mangaall" &&
                cursorStore != null &&
                provisionalAssociationAuthorized(canonicalTitleId, binding.ref) &&
                (
                    !MangaAllNativeChapterCoverage.supports(descriptor.version.code, binding.ref) ||
                        nativeCoverageStillAuthorized(target, binding.ref)
                    )
            val saved = if (checkpointAuthorized) {
                cursorStore?.get(canonicalTitleId, binding.ref, descriptor.version.code, fingerprint)
            } else {
                null
            }
            if (saved != null && saved.completedPages >= MAX_PROVISIONAL_CURSOR_PAGES) {
                cursorStore?.discard(saved, clock())
                return ProviderReadingEvidenceCollection(bindingCount = 1, complete = false)
            }
            val nativeCheckpoint = checkpointAuthorized &&
                MangaAllNativeChapterCoverage.supports(descriptor.version.code, binding.ref)
            val initialPrefix = saved?.let { checkpoint ->
                checkpoint.nativePrefix?.takeIf { nativeCheckpoint && it.matches(binding.ref, checkpoint.nextCursor) }
            }
            var proofCursor = saved?.nextCursor
            var nativePrefix = initialPrefix
            var proofActive = nativeCheckpoint && (saved == null || initialPrefix != null)
            var terminalProof: NativeMangaDotInventoryPrefix? = null
            var pageKeys: List<String>? = null
            var pageObservedAt = 0L
            var progress: ProviderProvisionalCursorProgress? = null
            var acceptedPages = 0
            var reachedTerminalPage = false
            val validatedEvidence = mutableListOf<ChapterEvidence>()
            var lastPageNumber = 0
            val refresher = RefreshProviderReadingChapters(
                gateway = gateway,
                evidenceAdapter = evidenceAdapter,
                // Reuse the evidence already materialized for timeout salvage.
                // Promote it only after a successful, explicitly terminal scan.
                // Resumed generations still require durable prefix reconstruction.
                publishSnapshot = null,
                clock = { initialPrefix?.observedAt ?: clock() },
                onPageStarted = { pageIndex ->
                    traceChapterRequest(canonicalTitleId, target, binding.ref, pageIndex, DiagnosticOutcome.STARTED)
                },
                onPageFinished = { pageIndex, count, errorCode, elapsedMillis ->
                    traceChapterRequest(
                        canonicalTitleId,
                        target,
                        binding.ref,
                        pageIndex,
                        if (errorCode == null) DiagnosticOutcome.SUCCEEDED else DiagnosticOutcome.FAILED,
                        itemCount = count,
                        errorCode = errorCode,
                        elapsedMillis = elapsedMillis,
                    )
                },
                onPageInterrupted = { pageIndex, error, elapsedMillis ->
                    traceChapterRequest(
                        canonicalTitleId,
                        target,
                        binding.ref,
                        pageIndex,
                        error.interruptionOutcome(),
                        elapsedMillis = elapsedMillis,
                    )
                },
                onPageCollected = { page, observedAt ->
                    if (diagnostics.detailedCaptureActive) {
                        traceReadingPageDetail(canonicalTitleId, target, binding.ref, lastPageNumber, page)
                    }
                    val accepted = onPageCollected(binding.ref, page, observedAt)
                    validatedEvidence += accepted
                    traceSourceProgress(
                        canonicalTitleId,
                        binding.ref,
                        DiagnosticEventName.PROVIDER_READING_PAGE_EVIDENCE,
                        page = lastPageNumber,
                        received = page.size,
                        accepted = accepted.size,
                        operationId = target.operationId,
                    )
                    pageObservedAt = observedAt
                    if (proofActive) {
                        pageKeys = page.takeIf { rows ->
                            rows.all { MangaAllReadingIdentity.accepts(binding.ref, it.providerChapterId, it.language) }
                        }?.map(ProviderChapterObservation::providerChapterId)
                    }
                },
                onPageAccepted = { next ->
                    acceptedPages++
                    reachedTerminalPage = next == null
                    traceSourceProgress(
                        canonicalTitleId,
                        binding.ref,
                        DiagnosticEventName.PROVIDER_READING_CURSOR_STATE,
                        page = acceptedPages + (saved?.completedPages ?: 0),
                        terminal = next == null,
                        operationId = target.operationId,
                    )
                    if (proofActive) {
                        val extended = pageKeys?.let { keys ->
                            NativeMangaDotInventoryPrefix.extend(
                                binding.ref,
                                proofCursor,
                                nativePrefix,
                                next,
                                keys,
                                pageObservedAt,
                            )
                        }
                        if (next == null) terminalProof = extended
                        nativePrefix = extended
                        proofActive = next != null && extended != null
                        proofCursor = next
                    }
                    if (checkpointAuthorized &&
                        provisionalAssociationAuthorized(canonicalTitleId, binding.ref) &&
                        (saved?.completedPages ?: 0) + acceptedPages <= MAX_PROVISIONAL_CURSOR_PAGES
                    ) {
                        val advance = ProviderProvisionalCursorProgress(
                            canonicalTitleId = canonicalTitleId,
                            ref = binding.ref,
                            providerVersionCode = descriptor.version.code,
                            configurationFingerprint = fingerprint,
                            expectedCursor = saved?.nextCursor,
                            nextCursor = next,
                            completedPages = (saved?.completedPages ?: 0) + acceptedPages,
                            recordedAt = clock(),
                            nativePrefix = nativePrefix.takeIf { proofActive },
                        )
                        progress = advance
                        onProvisionalCursorReady(advance)
                    }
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
            when (
                val result = refresher.execute(
                    binding,
                    startingCursor = saved?.nextCursor,
                    allowPartialPageLimit = checkpointAuthorized,
                    nativeSnapshotVersionCode = descriptor.version.code.takeIf { checkpointAuthorized },
                    completedPagesBeforeResume = saved?.completedPages ?: 0,
                    priorNativeChapterKeys = initialPrefix?.chapterKeys.orEmpty().toSet(),
                )
            ) {
                is ProviderCallResult.Failure -> {
                    trace(
                        canonicalTitleId,
                        target,
                        DiagnosticStage.READ,
                        DiagnosticOutcome.FAILED,
                        bindings = 1,
                        errorCode = result.error.code,
                    )
                    // A transport failure after verified pages is not an empty
                    // inventory. Keep those pages additive, never authoritative.
                    // Structural limits and malformed results still fail closed.
                    val recoverable = isRecoverableTransportFailure(result.error) &&
                        preferredBindingStillCurrent(binding) && !blocksCollection(binding)
                    if (saved != null && acceptedPages == 0 &&
                        result.error.code == ProviderErrorCode.SOURCE_READ_ERROR &&
                        result.error.httpStatus == null &&
                        result.error.sourceFailureCode == null &&
                        result.error.pageFailureStage == null &&
                        result.error.malformedStage == null
                    ) {
                        // Expired native snapshots can be safely restarted on
                        // the next refresh; discard the exact old generation.
                        cursorStore?.discard(saved, clock())
                    }
                    ProviderReadingEvidenceCollection(
                        bindingCount = 1,
                        complete = false,
                        partialEvidence = if (recoverable) validatedEvidence else emptyList(),
                        cursorProgress = if (recoverable) listOfNotNull(progress) else emptyList(),
                    )
                }
                is ProviderCallResult.Success -> {
                    if (!preferredBindingStillCurrent(binding) || blocksCollection(binding)) {
                        return ProviderReadingEvidenceCollection(complete = false)
                    }
                    val resumed = if (saved != null && initialPrefix != null &&
                        terminalProof != null && progress?.let { it.nextCursor == null } == true &&
                        canPublishResumedSnapshot(saved)
                    ) {
                        ProviderReadingEvidenceSnapshot(
                            producerId = binding.ref.evidenceProducerId(),
                            observedAt = initialPrefix.observedAt,
                            evidence = validatedEvidence,
                            resumedFrom = saved,
                            bindingRef = binding.ref,
                        )
                    } else {
                        null
                    }
                    val fresh = if (saved == null && reachedTerminalPage) {
                        ProviderReadingEvidenceSnapshot(
                            producerId = binding.ref.evidenceProducerId(),
                            observedAt = pageObservedAt,
                            evidence = validatedEvidence,
                            bindingRef = binding.ref,
                        )
                    } else {
                        null
                    }
                    val snapshot = fresh ?: resumed ?: return ProviderReadingEvidenceCollection(
                        bindingCount = 1,
                        complete = false,
                        partialEvidence = validatedEvidence,
                        cursorProgress = listOfNotNull(progress),
                    ).also {
                        trace(canonicalTitleId, target, DiagnosticStage.READ, DiagnosticOutcome.PARTIAL, bindings = 1)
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
                    // Finish the preferred inventory before any independent
                    // source lookup can consume its deadline.
                    onPreferredInventoryComplete(result.value == 0)
                    ProviderReadingEvidenceCollection(
                        snapshots = listOf(snapshot),
                        bindingCount = 1,
                        complete = true,
                        cursorProgress = listOfNotNull(progress),
                    )
                }
            }
        } catch (error: CancellationException) {
            // The caller records a timed-out Provider separately. Do not label
            // that deadline as a user/navigation cancellation in diagnostics.
            if (error !is TimeoutCancellationException) {
                trace(canonicalTitleId, target, diagnosticStage, DiagnosticOutcome.CANCELLED)
            }
            throw error
        } catch (_: Throwable) {
            trace(canonicalTitleId, target, diagnosticStage, DiagnosticOutcome.THREW)
            ProviderReadingEvidenceCollection(complete = false)
        }
    }

    private suspend fun preferredBindingStillCurrent(binding: ProviderReadingBinding): Boolean =
        binding.availability == ProviderBindingAvailability.AVAILABLE &&
            bindingRepository.get(binding.canonicalTitleId, binding.ref.providerId, binding.ref.facetId) == binding

    private suspend fun blocksCollection(binding: ProviderReadingBinding): Boolean {
        val association = workSourceAssociationRepository?.get(binding.ref)
        if (binding.needsBibliographicRevalidation(association)) return true
        if (association == null) return false
        return association.canonicalTitleId != binding.canonicalTitleId ||
            association.workVerification.blocksReadingSource() ||
            (
                binding.verification != ProviderBindingVerification.USER_CONFIRMED &&
                    association.editionQualification == ProviderSourceEditionQualification.SOURCE_ATTESTED_VARIANT
                )
    }

    // A historical negative observation must not permanently poison the exact
    // binding after independently verified metadata is corrected. Never switch HIDs.
    private suspend fun revalidateBlockedBinding(
        binding: ProviderReadingBinding,
        titles: List<String>,
        target: ReadingTarget,
        canonicalCreators: Set<String>?,
    ): Boolean {
        if (binding.ref.providerId.value != "app.tsuzuki.mangaall" || canonicalCreators.isNullOrEmpty()) return false
        val repository = workSourceAssociationRepository ?: return false
        val previous = repository.get(binding.ref)
        if (previous != null && previous.canonicalTitleId != binding.canonicalTitleId) return false
        if (!binding.needsBibliographicRevalidation(previous) &&
            previous?.workVerification?.blocksReadingSource() != true
        ) {
            return false
        }
        for (title in titles.take(MAX_EMPTY_BINDING_FALLBACK_QUERIES)) {
            val result = collectLookup(binding.ref.providerId, title, target.facetId)
            val lookup = (result as? ProviderCallResult.Success)?.value ?: continue
            val exact = exactFacetMatches(binding.ref.providerId, title, target.facetId, lookup.items)
                .filter { it.externalWorkId == binding.ref.externalWorkId }
            val assessment = ProviderWorkSourcePortfolio.assess(
                binding.ref.providerId,
                target.facetId,
                title,
                canonicalCreators,
                exact,
            ).singleOrNull() ?: continue
            if (assessment.ref != binding.ref ||
                assessment.workVerification != ProviderWorkVerification.AUTHOR_CORROBORATED ||
                assessment.editionQualification != ProviderSourceEditionQualification.UNRESOLVED
            ) {
                continue
            }
            if (providerRegistry.registration(binding.ref.providerId) != target.registration ||
                bindingRepository.get(binding.canonicalTitleId, binding.ref.providerId, binding.ref.facetId) != binding
            ) {
                return false
            }
            if (!providerCollectionIdentityCurrent(binding.canonicalTitleId)) return false
            if (repository.observe(
                    ProviderWorkSourceAssociation(
                        binding.canonicalTitleId,
                        binding.ref,
                        assessment.workVerification,
                        assessment.editionQualification,
                        clock(),
                    ),
                )
            ) {
                traceWorkSourceAssociation(binding.canonicalTitleId, target, assessment, DiagnosticOutcome.ACCEPTED)
                return !blocksCollection(binding)
            }
        }
        return false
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
        var incompleteLookup = false
        val collectedWorkSources = linkedMapOf<ProviderBindingRef, ProviderWorkSourceAssessment>()
        val nativePreviews = mutableMapOf<ProviderBindingRef, NativePreview>()
        val fairDiscovery = target.registration.descriptor.id.value == "app.tsuzuki.mangaall" &&
            target.registration.descriptor.version.code in 12L..20L
        val boundedDiscovery = fairDiscovery && target.registration.descriptor.version.code in 14L..20L
        val supportedFamilies = supportedCollectionFamilies(target)
        val sourceCollectionLimit = maxOf(MAX_COVERAGE_CONTENDERS, supportedFamilies.size)
        fun coverageFamiliesSatisfied(sources: List<ProviderWorkSourceAssessment>): Boolean =
            !fairDiscovery || sources.mapNotNull { MangaAllReadingIdentity.sourceId(it.ref) }
                .toSet().containsAll(supportedFamilies)

        fun shouldStartProvisionalCollection(
            sources: List<ProviderWorkSourceAssessment>,
            lookupBudgetExhausted: Boolean = false,
        ): Boolean = sources.isNotEmpty() &&
            (coverageFamiliesSatisfied(sources) || (boundedDiscovery && lookupBudgetExhausted))

        // Keep the discovery lane shorter than the outer 20 s target budget.
        // This leaves a guaranteed window for provisional chapter collection.
        suspend fun runDiscovery(): ProviderCallResult<BindingDiscovery> {
            for ((queryIndex, title) in titles.withIndex()) {
                val queryStarted = System.nanoTime()
                traceLookupAttempt(canonicalTitleId, target, queryIndex, title, DiagnosticOutcome.STARTED)
                val lookup = when (
                    val result = traceLookupInterruption(canonicalTitleId, target, queryIndex, title, queryStarted) {
                        collectLookup(
                            target.registration.descriptor.id,
                            title,
                            target.facetId,
                            timeoutMillis = MAX_CODE14_LOOKUP_MILLIS.takeIf { boundedDiscovery },
                            diagnosticTitleVariants = titles.takeIf { diagnostics.detailedCaptureActive }.orEmpty(),
                        )
                    }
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
                        if (target.registration.descriptor.id.value == "app.tsuzuki.mangaall" &&
                            isRecoverableTransportFailure(result.error)
                        ) {
                            incompleteLookup = true
                            unresolved = true
                            val confirmed = collectedWorkSources.values
                                .filter(ProviderWorkSourceAssessment::canCollectProvisionalChapters)
                            if (shouldStartProvisionalCollection(
                                    confirmed,
                                    lookupBudgetExhausted = result.error.code == ProviderErrorCode.TIMEOUT,
                                )
                            ) {
                                return ProviderCallResult.Success(
                                    BindingDiscovery(
                                        unresolved = true,
                                        workSources = balanceWorkSources(confirmed).take(sourceCollectionLimit),
                                        nativePreviews = nativePreviews.toMap(),
                                    ),
                                )
                            }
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
                            errorCode = result.value.partialErrorCode,
                            sourceFailureCode = result.value.partialSourceFailure?.sourceFailureCode,
                            httpStatus = result.value.partialSourceFailure?.httpStatus,
                        )
                        result.value
                    }
                }
                val candidates = lookup.items
                val normalizedTitle = normalize(title)
                val matches = exactFacetMatches(target.registration.descriptor.id, title, target.facetId, candidates)
                val mangaAll = target.registration.descriptor.id.value == "app.tsuzuki.mangaall"
                // Source association is deliberately a shadow work-level portfolio.
                // Multiple corroborated HIDs never become one preferred edition or
                // Reader authority merely because their authors/title match.
                observeSourcePortfolio(
                    canonicalTitleId,
                    title,
                    target,
                    canonicalCreators,
                    matches,
                    nativePreviews = nativePreviews.takeIf { !lookup.complete || incompleteLookup },
                    onRetained = { assessment -> collectedWorkSources[assessment.ref] = assessment },
                )
                if (!lookup.complete || incompleteLookup) {
                    incompleteLookup = true
                    unresolved = true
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
                    val confirmed = collectedWorkSources.values
                        .filter(ProviderWorkSourceAssessment::canCollectProvisionalChapters)
                    // Do not wait for every installed source family. A missing or blocked
                    // family is not evidence against a source already verified independently.
                    if (shouldStartProvisionalCollection(
                            confirmed,
                            lookupBudgetExhausted = lookup.partialErrorCode == ProviderErrorCode.TIMEOUT,
                        )
                    ) {
                        return ProviderCallResult.Success(
                            BindingDiscovery(
                                unresolved = true,
                                workSources = balanceWorkSources(confirmed).take(sourceCollectionLimit),
                                nativePreviews = nativePreviews.toMap(),
                            ),
                        )
                    }
                    // A different independently observed title may expose a verified
                    // source. It cannot erase the earlier incomplete edition search.
                    continue
                }
                val sourcePrimaryMatches = matches.filter { normalize(it.title) == normalizedTitle }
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
                val canonicalCreatorKeys = canonicalCreators?.mapNotNull(::normalizedCreator)?.toSet()
                val authorCorroborated = matches.takeIf { it.size > 1 }?.singleOrNull { contender ->
                    canonicalCreators != null &&
                        !ProviderWorkSourcePortfolio.hasSourceAttestedAlternateEdition(
                            target.registration.descriptor.id,
                            contender,
                            title,
                        ) &&
                        contender.authors.any { normalizedCreator(it) in canonicalCreatorKeys.orEmpty() } &&
                        matches.filter { it.externalWorkId != contender.externalWorkId }.all { rival ->
                            rival.authors.isNotEmpty() &&
                                rival.authors.none { normalizedCreator(it) in canonicalCreatorKeys.orEmpty() }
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
                                work.authors.any { normalizedCreator(it) in canonicalCreatorKeys.orEmpty() }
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
                val proposedCandidate = when {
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
                val candidate = proposedCandidate?.takeUnless { proposed ->
                    mangaAll && ProviderWorkSourcePortfolio.assess(
                        providerId = target.registration.descriptor.id,
                        facetId = target.facetId,
                        queryTitle = title,
                        independentlyVerifiedAuthors = canonicalCreators,
                        candidates = listOf(proposed),
                    ).single().workVerification.blocksReadingSource()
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
                    // Defer native I/O until the preferred-binding decision is
                    // known; a selected binding would otherwise repeat this
                    // preview in the supplementary lane.
                    observeSourcePortfolio(
                        canonicalTitleId,
                        title,
                        target,
                        canonicalCreators,
                        matches.filter { it.externalWorkId.startsWith("mangadot:") },
                        nativePreviews,
                        onRetained = { assessment -> collectedWorkSources[assessment.ref] = assessment },
                    )
                    // A verified work may be represented by several HIDs. The
                    // provisional portfolio is collected when all supported families are
                    // covered or when the bounded code14 discovery lane expires.
                    // Unknown rivals and missing families stay unresolved for later refreshes.
                    val confirmedSources = collectedWorkSources.values
                        .filter(ProviderWorkSourceAssessment::canCollectProvisionalChapters)
                    if (shouldStartProvisionalCollection(confirmedSources)) {
                        return ProviderCallResult.Success(
                            BindingDiscovery(
                                unresolved = true,
                                workSources = balanceWorkSources(confirmedSources).take(sourceCollectionLimit),
                                nativePreviews = nativePreviews.toMap(),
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
                if (blocksCollection(binding)) {
                    trace(canonicalTitleId, target, DiagnosticStage.BINDING, DiagnosticOutcome.REJECTED)
                    return ProviderCallResult.Success(BindingDiscovery(unresolved = true))
                }
                if (!providerCollectionIdentityCurrent(canonicalTitleId) ||
                    !bindingRepository.insertIfAbsent(binding)
                ) {
                    // A user-confirmed edition or another discovery won the same slot.
                    // Never create a second Provider identity or fetch chapters using this stale result.
                    trace(canonicalTitleId, target, DiagnosticStage.BINDING, DiagnosticOutcome.REJECTED)
                    return ProviderCallResult.Success(BindingDiscovery(unresolved = true))
                }
                return ProviderCallResult.Success(
                    BindingDiscovery(
                        binding = binding,
                        workSources = if (boundedDiscovery && target.registration.descriptor.version.code >= 17L) {
                            collectedWorkSources.values
                                .filter(ProviderWorkSourceAssessment::canCollectProvisionalChapters)
                        } else {
                            emptyList()
                        },
                        nativePreviews = nativePreviews.toMap(),
                    ),
                )
            }
            return ProviderCallResult.Success(
                BindingDiscovery(
                    unresolved = unresolved,
                    workSources = balanceWorkSources(
                        collectedWorkSources.values.filter(ProviderWorkSourceAssessment::canCollectProvisionalChapters),
                    ).take(sourceCollectionLimit),
                    nativePreviews = nativePreviews.toMap(),
                ),
            )
        }

        val discovery = if (boundedDiscovery) {
            withTimeoutOrNull(MAX_CODE14_DISCOVERY_MILLIS) { runDiscovery() }
        } else {
            runDiscovery()
        }
        if (discovery == null) {
            trace(canonicalTitleId, target, DiagnosticStage.LOOKUP, DiagnosticOutcome.TIMEOUT)
        }
        return discovery ?: ProviderCallResult.Success(
            BindingDiscovery(
                unresolved = true,
                workSources = balanceWorkSources(
                    collectedWorkSources.values.filter(ProviderWorkSourceAssessment::canCollectProvisionalChapters),
                ).take(sourceCollectionLimit),
                nativePreviews = nativePreviews.toMap(),
            ),
        )
    }

    private data class NativePreview(
        val candidate: ProviderWorkCandidate,
        val page: ProviderPage<ProviderChapterObservation>,
        val checkpoint: ProviderProvisionalCursorCheckpoint?,
    )

    private suspend fun nativeCoverageStillAuthorized(
        target: ReadingTarget,
        ref: ProviderBindingRef,
    ): Boolean = try {
        providerRegistry.registration(ref.providerId) == target.registration &&
            gateway.supportsNativeChapterCoverage(ref, target.registration.descriptor.version.code)
    } catch (error: CancellationException) {
        throw error
    } catch (_: Exception) {
        false
    }

    private suspend fun observeNativeSourcePreviews(
        canonicalTitleId: String,
        queryTitle: String,
        target: ReadingTarget,
        canonicalCreators: Set<String>?,
        matches: List<ProviderWorkCandidate>,
        previews: MutableMap<ProviderBindingRef, NativePreview>,
        onObserved: suspend (ProviderWorkCandidate) -> Unit,
    ) {
        if (canonicalCreators.isNullOrEmpty()) return
        val descriptor = target.registration.descriptor
        val contenders = matches.filter { candidate ->
            MangaAllNativeChapterCoverage.acceptsCandidate(
                descriptor.version.code,
                ProviderBindingRef(descriptor.id, target.facetId, candidate.externalWorkId),
                candidate,
            )
        }
        val expanded = descriptor.version.code in 17L..20L
        if (!expanded && contenders.size > MAX_COVERAGE_CONTENDERS) return
        val byId = contenders.associateBy { it.externalWorkId }
        val corroborated = ProviderWorkSourcePortfolio.assess(
            descriptor.id,
            target.facetId,
            queryTitle,
            canonicalCreators,
            contenders,
        ).filter { assessment ->
            assessment.workVerification == ProviderWorkVerification.AUTHOR_CORROBORATED &&
                assessment.editionQualification == ProviderSourceEditionQualification.UNRESOLVED
        }
        // Unverified rivals do not consume the native preview budget. More
        // than three corroborated HIDs remain separate, with bounded rotation
        // across refreshes rather than a count-based preferred edition.
        val selected = if (expanded) {
            MangaAllNativeChapterCoverage.selectPreviewSources(
                corroborated,
                canonicalTitleId,
                clock() / 1_000L,
                MAX_COVERAGE_CONTENDERS,
            )
        } else {
            corroborated
        }
        if (expanded && selected.size < corroborated.size) {
            val selectedRefs = selected.mapTo(hashSetOf()) { it.ref }
            corroborated.filterNot { it.ref in selectedRefs }.forEach { assessment ->
                traceSourceSchedule(
                    canonicalTitleId,
                    assessment.ref,
                    DiagnosticSourceScheduleReason.CONTENDER_LIMIT,
                    DiagnosticOutcome.PARTIAL,
                    operationId = target.operationId,
                )
            }
        }
        suspend fun observeOne(assessment: ProviderWorkSourceAssessment) {
            val ref = assessment.ref
            val candidate = byId.getValue(ref.externalWorkId)
            if (!nativeCoverageStillAuthorized(target, ref)) return
            try {
                val checkpoint = provisionalCursorRepository?.get(
                    canonicalTitleId,
                    ref,
                    descriptor.version.code,
                    target.registration.configurationFingerprint,
                )
                if (checkpoint != null && checkpoint.completedPages >= MAX_PROVISIONAL_CURSOR_PAGES) {
                    // Match preferred inventory recovery: retire only the exhausted
                    // checkpoint, not its persisted evidence or any newer generation.
                    if (providerCollectionIdentityCurrent(canonicalTitleId) &&
                        nativeCoverageStillAuthorized(target, ref)
                    ) {
                        provisionalCursorRepository?.discard(checkpoint, clock())
                    }
                    traceSourceSchedule(
                        canonicalTitleId,
                        ref,
                        DiagnosticSourceScheduleReason.CURSOR_PAGE_LIMIT,
                        DiagnosticOutcome.PARTIAL,
                        operationId = target.operationId,
                    )
                    return
                }
                val initial = fetchNativePreview(canonicalTitleId, target, ref, checkpoint?.nextCursor)
                // A native snapshot may expire between process launches. Only
                // the unclassified continuation failure can restart the same
                // authorized HID once; never retry a typed HTTP or policy error.
                val restart = checkpoint != null &&
                    initial is ProviderCallResult.Failure &&
                    initial.error.code == ProviderErrorCode.SOURCE_READ_ERROR &&
                    initial.error.httpStatus == null &&
                    initial.error.sourceFailureCode == null &&
                    initial.error.pageFailureStage == null &&
                    initial.error.malformedStage == null
                if (!nativeCoverageStillAuthorized(target, ref)) return
                val result = if (restart) {
                    fetchNativePreview(canonicalTitleId, target, ref, null)
                } else {
                    initial
                }
                val page = (result as? ProviderCallResult.Success)?.value ?: return
                val projected = MangaAllNativeChapterCoverage.project(
                    descriptor.version.code,
                    ref,
                    candidate,
                    page,
                ) ?: return
                if (!nativeCoverageStillAuthorized(target, ref)) return
                if (restart && checkpoint != null) {
                    val cursors = provisionalCursorRepository ?: return
                    // Clear only this obsolete generation, after the fresh
                    // page passed identity and grant checks. Replay is safe if
                    // the process stops here; no evidence has been detached.
                    if (cursors.get(
                            canonicalTitleId,
                            ref,
                            descriptor.version.code,
                            target.registration.configurationFingerprint,
                        ) != checkpoint
                    ) {
                        return
                    }
                    cursors.discard(checkpoint, clock())
                    if (cursors.get(
                            canonicalTitleId,
                            ref,
                            descriptor.version.code,
                            target.registration.configurationFingerprint,
                        ) != null
                    ) {
                        return
                    }
                }
                previews[ref] = NativePreview(candidate, page, checkpoint.takeUnless { restart })
                // Retain each exact source before another preview can suspend.
                onObserved(projected)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                if (error is ProviderCollectionIdentityChanged ||
                    !providerCollectionIdentityCurrent(canonicalTitleId)
                ) {
                    throw error
                }
                // Do not fabricate an HTTP attempt for a local checkpoint or
                // association failure. Actual requests close in fetchNativePreview.
                traceSourceSchedule(
                    canonicalTitleId,
                    ref,
                    DiagnosticSourceScheduleReason.COLLECTION_FAILED,
                    DiagnosticOutcome.THREW,
                    operationId = target.operationId,
                )
            }
        }
        withTimeoutOrNull(MAX_NATIVE_PREVIEW_MILLIS) {
            for (assessment in selected) {
                if (expanded) {
                    // Preserve the existing total preview budget, but do not
                    // let one stalled HID consume the share of every sibling.
                    val perSourceBudget = MAX_NATIVE_PREVIEW_MILLIS / selected.size
                    withTimeoutOrNull(perSourceBudget) { observeOne(assessment) }
                } else {
                    observeOne(assessment)
                }
            }
        }
    }

    private suspend fun fetchNativePreview(
        canonicalTitleId: String,
        target: ReadingTarget,
        ref: ProviderBindingRef,
        cursor: ProviderCursor?,
    ): ProviderCallResult<ProviderPage<ProviderChapterObservation>> {
        val started = System.nanoTime()
        traceChapterRequest(canonicalTitleId, target, ref, 1, DiagnosticOutcome.STARTED)
        val result = try {
            gateway.chapters(ref.providerId, ProviderReadingChaptersRequest(ref, cursor))
        } catch (error: CancellationException) {
            traceChapterRequest(
                canonicalTitleId,
                target,
                ref,
                1,
                error.interruptionOutcome(),
                elapsedMillis = (System.nanoTime() - started) / 1_000_000L,
            )
            throw error
        } catch (error: Exception) {
            traceChapterRequest(
                canonicalTitleId,
                target,
                ref,
                1,
                DiagnosticOutcome.FAILED,
                errorCode = ProviderErrorCode.SOURCE_READ_ERROR,
                elapsedMillis = (System.nanoTime() - started) / 1_000_000L,
            )
            throw error
        }
        val page = (result as? ProviderCallResult.Success)?.value
        val error = (result as? ProviderCallResult.Failure)?.error
        traceChapterRequest(
            canonicalTitleId,
            target,
            ref,
            1,
            if (page != null) DiagnosticOutcome.SUCCEEDED else DiagnosticOutcome.FAILED,
            itemCount = page?.items?.size,
            errorCode = error?.code,
            elapsedMillis = (System.nanoTime() - started) / 1_000_000L,
        )
        return result
    }

    private suspend fun observeSourcePortfolio(
        canonicalTitleId: String,
        queryTitle: String,
        target: ReadingTarget,
        canonicalCreators: Set<String>?,
        matches: List<ProviderWorkCandidate>,
        nativePreviews: MutableMap<ProviderBindingRef, NativePreview>? = null,
        onRetained: (ProviderWorkSourceAssessment) -> Unit = {},
    ): List<ProviderWorkSourceAssessment> {
        val repository = workSourceAssociationRepository ?: return emptyList()
        val providerVersionCode = target.registration.descriptor.version.code
        if (diagnostics.detailedCaptureActive &&
            target.registration.descriptor.id.value == "app.tsuzuki.mangaall" &&
            providerVersionCode in 13L..20L
        ) {
            val expandedSources = setOf("mangaball", "atsumaru", "webcomics", "webtoon")
            for ((source, rows) in matches.groupBy { it.externalWorkId.substringBefore(':') }) {
                if (source !in expandedSources) continue
                val rejected = rows.mapNotNull { candidate ->
                    ProviderWorkSourcePortfolio.trustRejectionReasons(
                        target.registration.descriptor.id,
                        target.facetId,
                        candidate,
                        providerVersionCode,
                    ).takeIf { it.isNotEmpty() }
                }
                traceSourcePortfolioRejections(
                    canonicalTitleId = canonicalTitleId,
                    target = target,
                    source = source,
                    candidateCount = rows.size,
                    rejected = rejected,
                )
            }
        }
        val retained = mutableListOf<ProviderWorkSourceAssessment>()
        val assessedRefs = mutableSetOf<ProviderBindingRef>()

        suspend fun retain(candidates: List<ProviderWorkCandidate>) {
            if (candidates.isEmpty()) return
            val assessed = ProviderWorkSourcePortfolio.assess(
                providerId = target.registration.descriptor.id,
                facetId = target.facetId,
                queryTitle = queryTitle,
                independentlyVerifiedAuthors = canonicalCreators,
                candidates = candidates,
            )
            for (assessment in assessed) {
                if (!assessedRefs.add(assessment.ref)) continue
                if (!providerCollectionIdentityCurrent(canonicalTitleId)) return
                try {
                    val recorded = repository.observe(
                        ProviderWorkSourceAssociation(
                            canonicalTitleId = canonicalTitleId,
                            ref = assessment.ref,
                            workVerification = assessment.workVerification,
                            editionQualification = assessment.editionQualification,
                            observedAt = clock(),
                        ),
                    )
                    if (recorded) {
                        retained += assessment
                        onRetained(assessment)
                    }
                    traceWorkSourceAssociation(
                        canonicalTitleId,
                        target,
                        assessment,
                        if (recorded) DiagnosticOutcome.ACCEPTED else DiagnosticOutcome.REJECTED,
                    )
                    if (!recorded) {
                        // A conflicting canonical association cannot be overwritten.
                        trace(canonicalTitleId, target, DiagnosticStage.BINDING, DiagnosticOutcome.REJECTED)
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    trace(canonicalTitleId, target, DiagnosticStage.BINDING, DiagnosticOutcome.FAILED)
                }
            }
        }

        // The discovery deadline must not erase already recorded source
        // associations while waiting on a later native chapter preview.
        retain(
            ProviderWorkSourcePortfolio.trustedCandidates(
                providerId = target.registration.descriptor.id,
                facetId = target.facetId,
                candidates = matches,
                providerVersionCode = providerVersionCode,
            ),
        )
        // Native coverage is attested only by the exact authorized chapter
        // request, never by lookup counts. Publish each assessment incrementally.
        if (nativePreviews != null) {
            observeNativeSourcePreviews(
                canonicalTitleId,
                queryTitle,
                target,
                canonicalCreators,
                matches,
                nativePreviews,
                onObserved = { candidate -> retain(listOf(candidate)) },
            )
        }
        return retained
    }

    /**
     * Supplement a completed preferred inventory without changing its edition
     * or letting alternative-source delays invalidate its terminal snapshot.
     * All alternative evidence remains additive and source-scoped.
     */
    private suspend fun collectSupplementarySources(
        canonicalTitleId: String,
        titles: List<String>,
        target: ReadingTarget,
        canonicalCreators: Set<String>,
        primary: ProviderReadingEvidenceCollection,
        selected: ProviderReadingBinding,
        preferredInventoryEmpty: Boolean,
        discovery: BindingDiscovery? = null,
    ): ProviderReadingEvidenceCollection {
        val descriptor = target.registration.descriptor
        val fullSupplementation = descriptor.version.code in 11L..20L
        val supportedFacets = if (fullSupplementation) MANGAALL_MANGADEX_LANGUAGES else setOf("en", "pt-br")
        if (descriptor.id.value != "app.tsuzuki.mangaall" ||
            target.facetId !in supportedFacets ||
            workSourceAssociationRepository == null
        ) {
            return primary
        }
        return try {
            val preferred = bindingRepository.get(canonicalTitleId, descriptor.id, target.facetId)
                ?.takeIf { it == selected && it.availability == ProviderBindingAvailability.AVAILABLE }
                ?: return ProviderReadingEvidenceCollection(complete = false)
            // A failed primary transport is NOT proof of an empty inventory.
            // Only the explicit native grant can open this independent lane.
            // On code11 a terminal preferred snapshot, populated or empty, is
            // not the end of discovery. Independently verified alternatives
            // from every supported adapter remain eligible for collection.
            // Keep the conservative native-only recovery after primary failure,
            // and do not change the older signed package's discovery contract.
            val nativeOnly = !fullSupplementation && (primary.snapshots.isEmpty() || !preferredInventoryEmpty)
            if (nativeOnly && (
                    MangaAllReadingIdentity.sourceId(preferred.ref) == "mangadot" ||
                        !gateway.supportsNativeMangaDotCoverage(descriptor.id, target.facetId, descriptor.version.code)
                    )
            ) {
                return primary
            }
            val accepted = mutableListOf<Pair<ProviderBindingRef, ChapterEvidence>>()
            val ready = mutableListOf<ProviderProvisionalCursorProgress>()
            val supplementary = withTimeoutOrNull(MAX_SUPPLEMENTARY_COLLECTION_MILLIS) {
                collectEmptyBindingAlternatives(
                    canonicalTitleId = canonicalTitleId,
                    titles = titles,
                    target = target,
                    canonicalCreators = canonicalCreators,
                    preferredRef = preferred.ref,
                    nativeOnly = nativeOnly,
                    discovery = discovery,
                    onPageCollected = { ref, page, observedAt ->
                        evidenceAdapter.toEvidence(canonicalTitleId, ref, page, observedAt).also { evidence ->
                            accepted += evidence.map { ref to it }
                        }
                    },
                    onProvisionalCursorReady = { ready += it },
                )
            }
            if (providerRegistry.registration(descriptor.id) != target.registration ||
                !providerCollectionIdentityCurrent(canonicalTitleId) ||
                bindingRepository.get(canonicalTitleId, descriptor.id, target.facetId) != preferred
            ) {
                // The primary result has not been published yet. Do not retain
                // a stale snapshot or cursor across a registration/binding change.
                return ProviderReadingEvidenceCollection(complete = false)
            }
            if (supplementary == null) {
                trace(canonicalTitleId, target, DiagnosticStage.READ, DiagnosticOutcome.TIMEOUT)
            }
            // Retain only fully processed source contributions. The final
            // grant check covers a revocation while another source was busy.
            val refs = (accepted.map { it.first } + ready.map { it.ref }).distinct()
            val allowed = refs.filter { ref ->
                provisionalSourceStillAuthorized(canonicalTitleId, target, ref) &&
                    (
                        !MangaAllNativeChapterCoverage.supports(descriptor.version.code, ref) ||
                            nativeCoverageStillAuthorized(target, ref)
                        )
            }.toSet()
            val acceptedEvidence = accepted.filter { it.first in allowed }.map { it.second }
            val acceptedProgress = ready.filter { it.ref in allowed }
            val primaryStillAuthorized = preferredBindingStillCurrent(preferred) && !blocksCollection(preferred) &&
                (
                    !MangaAllNativeChapterCoverage.supports(descriptor.version.code, preferred.ref) ||
                        nativeCoverageStillAuthorized(target, preferred.ref)
                    )
            if (providerRegistry.registration(descriptor.id) != target.registration ||
                !providerCollectionIdentityCurrent(canonicalTitleId) ||
                !preferredBindingStillCurrent(preferred)
            ) {
                return ProviderReadingEvidenceCollection(complete = false)
            }
            val retainedPrimary = if (primaryStillAuthorized) {
                primary
            } else {
                ProviderReadingEvidenceCollection(complete = false)
            }
            retainedPrimary.copy(
                complete = retainedPrimary.complete && supplementary?.complete == true && refs.all { it in allowed },
                partialEvidence = retainedPrimary.partialEvidence + acceptedEvidence,
                cursorProgress = retainedPrimary.cursorProgress + acceptedProgress,
            )
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            trace(canonicalTitleId, target, DiagnosticStage.READ, DiagnosticOutcome.FAILED)
            if (providerRegistry.registration(descriptor.id) == target.registration &&
                providerCollectionIdentityCurrent(canonicalTitleId) &&
                preferredBindingStillCurrent(selected) && !blocksCollection(selected) &&
                (
                    !MangaAllNativeChapterCoverage.supports(descriptor.version.code, selected.ref) ||
                        nativeCoverageStillAuthorized(target, selected.ref)
                    )
            ) {
                primary.copy(complete = false)
            } else {
                ProviderReadingEvidenceCollection(complete = false)
            }
        }
    }

    /**
     * The no-preferred-binding path receives the same bounded independent read
     * lane as supplementation. Reuse discovery's verified portfolio and exact
     * native previews; never repeat lookup, create a preferred binding or turn
     * an independently collected terminal page into a complete inventory.
     */
    private suspend fun collectIndependentUnresolvedSources(
        canonicalTitleId: String,
        target: ReadingTarget,
        discovery: BindingDiscovery,
    ): ProviderReadingEvidenceCollection {
        val descriptor = target.registration.descriptor
        val incomplete = ProviderReadingEvidenceCollection(complete = false)
        suspend fun stillUnbound(): Boolean =
            providerRegistry.registration(descriptor.id) == target.registration &&
                providerCollectionIdentityCurrent(canonicalTitleId) &&
                bindingRepository.get(canonicalTitleId, descriptor.id, target.facetId)
                    ?.availability != ProviderBindingAvailability.AVAILABLE

        return try {
            if (!stillUnbound()) return incomplete
            val accepted = mutableListOf<Pair<ProviderBindingRef, ChapterEvidence>>()
            val ready = mutableListOf<ProviderProvisionalCursorProgress>()
            val collected = withTimeoutOrNull(MAX_SUPPLEMENTARY_COLLECTION_MILLIS) {
                collectUnresolvedWorkSources(
                    canonicalTitleId = canonicalTitleId,
                    target = target,
                    sources = discovery.workSources,
                    nativePreviews = discovery.nativePreviews,
                    onPageCollected = { ref, page, observedAt ->
                        evidenceAdapter.toEvidence(canonicalTitleId, ref, page, observedAt).also { evidence ->
                            accepted += evidence.map { ref to it }
                        }
                    },
                    onProvisionalCursorReady = { ready += it },
                )
            }
            if (collected == null) {
                trace(canonicalTitleId, target, DiagnosticStage.READ, DiagnosticOutcome.TIMEOUT)
            }
            if (!stillUnbound()) {
                trace(canonicalTitleId, target, DiagnosticStage.PERSIST, DiagnosticOutcome.REJECTED)
                return incomplete
            }
            val refs = (accepted.map { it.first } + ready.map { it.ref }).distinct()
            val authorized = refs.filter { ref ->
                provisionalSourceStillAuthorized(canonicalTitleId, target, ref) &&
                    (
                        !MangaAllNativeChapterCoverage.supports(descriptor.version.code, ref) ||
                            nativeCoverageStillAuthorized(target, ref)
                        )
            }.toSet()
            // Final identity/binding check also covers suspension during grant checks.
            if (!stillUnbound()) return incomplete
            incomplete.copy(
                partialEvidence = accepted.filter { it.first in authorized }.map { it.second },
                cursorProgress = ready.filter { it.ref in authorized },
            )
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            trace(canonicalTitleId, target, DiagnosticStage.READ, DiagnosticOutcome.FAILED)
            incomplete
        }
    }

    private suspend fun collectEmptyBindingAlternatives(
        canonicalTitleId: String,
        titles: List<String>,
        target: ReadingTarget,
        canonicalCreators: Set<String>,
        preferredRef: ProviderBindingRef,
        nativeOnly: Boolean = false,
        discovery: BindingDiscovery? = null,
        onPageCollected: suspend (ProviderBindingRef, List<ProviderChapterObservation>, Long) -> List<ChapterEvidence>,
        onProvisionalCursorReady: (ProviderProvisionalCursorProgress) -> Unit,
    ): ProviderReadingEvidenceCollection {
        var allLookupsComplete = titles.size <= MAX_EMPTY_BINDING_FALLBACK_QUERIES
        val fullSupplementation =
            target.registration.descriptor.version.code in 11L..20L
        val attemptedRefs = mutableSetOf<ProviderBindingRef>()
        val accumulatedEvidence = mutableListOf<ChapterEvidence>()
        val accumulatedProgress = mutableListOf<ProviderProvisionalCursorProgress>()
        fun partialResult() = ProviderReadingEvidenceCollection(
            complete = false,
            partialEvidence = accumulatedEvidence.toList(),
            cursorProgress = accumulatedProgress.toList(),
        )
        val supportedFamilies = supportedCollectionFamilies(target)
        val preferredFamily = MangaAllReadingIdentity.sourceId(preferredRef)
        val sourceLimit = maxOf(MAX_COVERAGE_CONTENDERS, supportedFamilies.size)
        val retainUnscheduled = target.registration.descriptor.version.code in 17L..20L
        val pendingAlternatives = linkedMapOf<ProviderBindingRef, ProviderWorkSourceAssessment>()
        val pendingPreviews = mutableMapOf<ProviderBindingRef, NativePreview>()
        fun remember(
            sources: List<ProviderWorkSourceAssessment>,
            previews: Map<ProviderBindingRef, NativePreview>,
        ) {
            if (!retainUnscheduled) return
            sources.forEach { source ->
                if (source.ref !in attemptedRefs && source.ref != preferredRef) {
                    pendingAlternatives[source.ref] = source
                    previews[source.ref]?.let { pendingPreviews[source.ref] = it }
                }
            }
        }
        fun markAttempted(sources: List<ProviderWorkSourceAssessment>) {
            sources.forEach { source ->
                attemptedRefs += source.ref
                pendingAlternatives.remove(source.ref)
                pendingPreviews.remove(source.ref)
            }
        }
        suspend fun collectRemainingKnownSources(): ProviderReadingEvidenceCollection {
            // The reservation protects still-undiscovered families during lookup.
            // Once lookup is exhausted, spend unused slots on already corroborated
            // HIDs instead of discarding their potentially complementary chapters.
            val pending = pendingAlternatives.values.filter { it.ref !in attemptedRefs }
            val rotation = sourceFamilyRotationIndex(canonicalTitleId, pending, clock() / 1_000L)
            val remaining = balanceWorkSources(pending, startFamilyIndex = rotation)
                .filter { MangaAllReadingIdentity.sourceId(it.ref) in supportedFamilies }
                .take((sourceLimit - attemptedRefs.size).coerceAtLeast(0))
            if (remaining.isNotEmpty()) {
                val previews = pendingPreviews.toMap()
                markAttempted(remaining)
                val collected = collectUnresolvedWorkSources(
                    canonicalTitleId = canonicalTitleId,
                    target = target,
                    sources = remaining,
                    nativePreviews = previews,
                    onPageCollected = onPageCollected,
                    onProvisionalCursorReady = onProvisionalCursorReady,
                )
                accumulatedEvidence += collected.partialEvidence
                accumulatedProgress += collected.cursorProgress
                allLookupsComplete = false
            }
            return partialResult()
        }
        // Fresh work-level evidence from discovery is already scoped to this
        // target and was recorded in the association repository. Collect it
        // before repeating lookup, while keeping the preferred binding intact.
        val discoveredAlternatives = discovery?.workSources.orEmpty().filter { assessment ->
            assessment.ref != preferredRef && assessment.canCollectProvisionalChapters &&
                (!nativeOnly || MangaAllReadingIdentity.sourceId(assessment.ref) == "mangadot")
        }
        remember(discoveredAlternatives, discovery?.nativePreviews.orEmpty())
        val retained = reserveSourceFamilySlots(
            discoveredAlternatives,
            attemptedRefs,
            preferredFamily,
            supportedFamilies,
            sourceLimit,
            startFamilyIndex = sourceFamilyRotationIndex(canonicalTitleId, discoveredAlternatives, clock() / 1_000L),
        )
        if (retained.isNotEmpty()) {
            markAttempted(retained)
            val collected = collectUnresolvedWorkSources(
                canonicalTitleId = canonicalTitleId,
                target = target,
                sources = retained,
                nativePreviews = discovery?.nativePreviews.orEmpty(),
                onPageCollected = onPageCollected,
                onProvisionalCursorReady = onProvisionalCursorReady,
            )
            accumulatedEvidence += collected.partialEvidence
            accumulatedProgress += collected.cursorProgress
            allLookupsComplete = false
            val visited = attemptedRefs.mapNotNull(MangaAllReadingIdentity::sourceId).toSet() +
                listOfNotNull(preferredFamily)
            if (attemptedRefs.size >= sourceLimit || visited.containsAll(supportedFamilies)) {
                return collectRemainingKnownSources()
            }
        }
        for ((queryIndex, title) in titles.take(MAX_EMPTY_BINDING_FALLBACK_QUERIES).withIndex()) {
            val started = System.nanoTime()
            traceLookupAttempt(canonicalTitleId, target, queryIndex, title, DiagnosticOutcome.STARTED)
            // A first-page trusted HID is sufficient for a *provisional* read,
            // not a complete edition lookup. Do not consume every MangaDot page
            // after a source-verified MangaFire alternative has been found.
            val lookupResult = traceLookupInterruption(canonicalTitleId, target, queryIndex, title, started) {
                collectLookup(
                    providerId = target.registration.descriptor.id,
                    title = title,
                    requestedLanguage = target.facetId,
                    maxPages = if (fullSupplementation) MAX_LOOKUP_PAGES else MAX_EMPTY_BINDING_FALLBACK_LOOKUP_PAGES,
                    timeoutMillis = MAX_CODE14_LOOKUP_MILLIS.takeIf { retainUnscheduled },
                    stopWhen = if (fullSupplementation) {
                        null
                    } else {
                        { candidates ->
                            val exact = exactFacetMatches(
                                target.registration.descriptor.id,
                                title,
                                target.facetId,
                                candidates,
                            )
                            val trusted = if (nativeOnly) {
                                emptyList()
                            } else {
                                ProviderWorkSourcePortfolio.trustedCandidates(
                                    providerId = target.registration.descriptor.id,
                                    facetId = target.facetId,
                                    candidates = exact,
                                    providerVersionCode = target.registration.descriptor.version.code,
                                )
                            }
                            ProviderWorkSourcePortfolio.assess(
                                providerId = target.registration.descriptor.id,
                                facetId = target.facetId,
                                queryTitle = title,
                                independentlyVerifiedAuthors = canonicalCreators,
                                candidates = trusted,
                            ).any { it.ref != preferredRef && it.canCollectProvisionalChapters }
                        }
                    },
                )
            }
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
                    if (retainUnscheduled && lookupResult.error.code == ProviderErrorCode.TIMEOUT &&
                        pendingAlternatives.isNotEmpty()
                    ) {
                        break
                    }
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
                errorCode = lookup.partialErrorCode,
                sourceFailureCode = lookup.partialSourceFailure?.sourceFailureCode,
                httpStatus = lookup.partialSourceFailure?.httpStatus,
            )
            val matches = exactFacetMatches(target.registration.descriptor.id, title, target.facetId, lookup.items)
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
            val nativePreviews = mutableMapOf<ProviderBindingRef, NativePreview>()
            val alternatives = matches.filter {
                it.externalWorkId != preferredRef.externalWorkId &&
                    (!nativeOnly || it.externalWorkId.startsWith("mangadot:"))
            }
            val eligible = observeSourcePortfolio(
                canonicalTitleId,
                title,
                target,
                canonicalCreators,
                alternatives,
                nativePreviews,
            ).filter { assessment ->
                assessment.ref != preferredRef && assessment.canCollectProvisionalChapters
            }
            remember(eligible, nativePreviews)
            val verified = if (target.registration.descriptor.version.code in 12L..20L) {
                reserveSourceFamilySlots(
                    eligible,
                    attemptedRefs,
                    preferredFamily,
                    supportedFamilies,
                    maxOf(MAX_COVERAGE_CONTENDERS, supportedFamilies.size),
                    startFamilyIndex = sourceFamilyRotationIndex(canonicalTitleId, eligible, clock() / 1_000L),
                )
            } else {
                balanceWorkSources(eligible)
                    .filterNot { it.ref in attemptedRefs }
                    .take((MAX_COVERAGE_CONTENDERS - attemptedRefs.size).coerceAtLeast(0))
            }
            // A successful search is not proof that every matching source is
            // empty. Explicit alternate editions and positively contradicted
            // works can be excluded; missing author/detail/coverage cannot.
            val alternativeAssessments = ProviderWorkSourcePortfolio.assess(
                target.registration.descriptor.id,
                target.facetId,
                title,
                canonicalCreators,
                alternatives,
            ).associateBy { it.ref.externalWorkId }
            if (alternatives.any { candidate ->
                    val assessment = alternativeAssessments[candidate.externalWorkId]
                    val explicitlyExcluded = assessment?.editionQualification ==
                        ProviderSourceEditionQualification.SOURCE_ATTESTED_VARIANT ||
                        assessment?.workVerification == ProviderWorkVerification.AUTHOR_CONFLICT
                    val native = MangaAllNativeChapterCoverage.supports(
                        target.registration.descriptor.version.code,
                        ProviderBindingRef(
                            target.registration.descriptor.id,
                            target.facetId,
                            candidate.externalWorkId,
                        ),
                    )
                    val verifiedEmpty = !native &&
                        assessment?.workVerification == ProviderWorkVerification.AUTHOR_CORROBORATED &&
                        candidate.coverageOutcome == ProviderCoverageOutcome.EMPTY &&
                        candidate.coverageObservedCount == 0 &&
                        candidate.coverageHasMore == false
                    !explicitlyExcluded && !verifiedEmpty
                }
            ) {
                allLookupsComplete = false
            }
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
                markAttempted(verified)
                val collected = collectUnresolvedWorkSources(
                    canonicalTitleId = canonicalTitleId,
                    target = target,
                    sources = verified,
                    nativePreviews = nativePreviews,
                    onPageCollected = onPageCollected,
                    onProvisionalCursorReady = onProvisionalCursorReady,
                )
                if (!fullSupplementation) return collected
                accumulatedEvidence += collected.partialEvidence
                accumulatedProgress += collected.cursorProgress
                val visitedFamilies = attemptedRefs.mapNotNull(MangaAllReadingIdentity::sourceId).toSet() +
                    listOfNotNull(preferredFamily)
                if (attemptedRefs.size >= sourceLimit || visitedFamilies.containsAll(supportedFamilies)) {
                    return collectRemainingKnownSources()
                }
                // Another independently attested title may expose the missing
                // source. Already collected HIDs are not read again in this round.
                allLookupsComplete = false
            }
            if (retainUnscheduled && lookup.partialErrorCode == ProviderErrorCode.TIMEOUT &&
                pendingAlternatives.isNotEmpty()
            ) {
                break
            }
        }
        if (pendingAlternatives.isNotEmpty()) return collectRemainingKnownSources()
        // Only an exhaustively checked set of alternative queries can affirm
        // that the previously completed preferred-empty snapshot is complete.
        // Failed or bounded lookups remain partial and are retried later.
        return if (attemptedRefs.isEmpty()) {
            ProviderReadingEvidenceCollection(complete = allLookupsComplete)
        } else {
            partialResult()
        }
    }

    /** Derive active families from the installed version, not the theoretical research registry. */
    private fun supportedCollectionFamilies(target: ReadingTarget): Set<String> =
        PLANNED_MANGAALL_FAMILIES.filterTo(linkedSetOf()) { family ->
            MangaAllReadingIdentity.supportsSourceLanguage(
                family,
                target.facetId,
                target.registration.descriptor.version.code,
            )
        }

    private fun exactFacetMatches(
        providerId: ProviderId,
        title: String,
        facetId: String?,
        candidates: List<ProviderWorkCandidate>,
    ): List<ProviderWorkCandidate> {
        val normalizedTitle = normalize(title)
        return candidates.asSequence()
            .filter { candidate ->
                facetId == null || candidate.language == null ||
                    candidate.language.equals(facetId, ignoreCase = true)
            }
            .filter { candidate ->
                sequenceOf(candidate.title)
                    .plus(candidate.aliases.asSequence())
                    .any { candidateTitle ->
                        if (providerId.value == "app.tsuzuki.mangaall") {
                            MangaAllReadingIdentity.matchesExactTitle(title, candidateTitle)
                        } else {
                            normalize(candidateTitle) == normalizedTitle
                        }
                    }
            }
            .distinctBy(ProviderWorkCandidate::externalWorkId)
            .toList()
    }

    /**
     * A work can have more than one author-corroborated source HID. Collect
     * separately from each bounded source without declaring any edition
     * canonical, overriding a preferred binding or publishing an authoritative
     * snapshot. Source chapter IDs remain scoped to their own HID.
     */
    private suspend fun provisionalAssociationAuthorized(
        canonicalTitleId: String,
        ref: ProviderBindingRef,
    ): Boolean {
        if (!providerCollectionIdentityCurrent(canonicalTitleId)) return false
        val association = workSourceAssociationRepository?.get(ref) ?: return false
        if (association.canonicalTitleId != canonicalTitleId ||
            association.workVerification != ProviderWorkVerification.AUTHOR_CORROBORATED ||
            association.editionQualification != ProviderSourceEditionQualification.UNRESOLVED ||
            association.requiresBibliographicRevalidation
        ) {
            return false
        }
        val matchingBinding = bindingRepository.get(canonicalTitleId, ref.providerId, ref.facetId)
            ?.takeIf { it.ref == ref }
        return matchingBinding?.needsBibliographicRevalidation(association) != true
    }

    private suspend fun provisionalSourceStillAuthorized(
        canonicalTitleId: String,
        target: ReadingTarget,
        ref: ProviderBindingRef,
    ): Boolean = try {
        provisionalAssociationAuthorized(canonicalTitleId, ref)
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        if (target.registration.descriptor.version.code !in 17L..20L ||
            error is ProviderCollectionIdentityChanged ||
            !providerCollectionIdentityCurrent(canonicalTitleId)
        ) {
            throw error
        }
        // An unreadable grant is never an authorization. Retain independent
        // source contributions, but do not collect or publish this HID.
        traceSourceSchedule(
            canonicalTitleId,
            ref,
            DiagnosticSourceScheduleReason.AUTHORIZATION_CHECK_FAILED,
            DiagnosticOutcome.THREW,
            operationId = target.operationId,
        )
        false
    }

    private suspend fun collectUnresolvedWorkSources(
        canonicalTitleId: String,
        target: ReadingTarget,
        sources: List<ProviderWorkSourceAssessment>,
        nativePreviews: Map<ProviderBindingRef, NativePreview> = emptyMap(),
        onPageCollected: suspend (ProviderBindingRef, List<ProviderChapterObservation>, Long) -> List<ChapterEvidence>,
        onProvisionalCursorReady: (ProviderProvisionalCursorProgress) -> Unit,
    ): ProviderReadingEvidenceCollection {
        val evidence = mutableListOf<ChapterEvidence>()
        val progress = mutableListOf<ProviderProvisionalCursorProgress>()
        val rotation = sourceFamilyRotationIndex(canonicalTitleId, sources, clock() / 1_000L)
        val ordered = balanceWorkSources(sources, startFamilyIndex = rotation)
        val activeFamilies = supportedCollectionFamilies(target)
        val limit = maxOf(MAX_COVERAGE_CONTENDERS, activeFamilies.size)
        val selected = ordered.take(limit)
        val selectedRefs = selected.mapTo(hashSetOf()) { it.ref }
        ordered.forEach { source ->
            val queued = source.ref in selectedRefs
            traceSourceSchedule(
                canonicalTitleId,
                source.ref,
                if (queued) DiagnosticSourceScheduleReason.QUEUED else DiagnosticSourceScheduleReason.CONTENDER_LIMIT,
                if (queued) DiagnosticOutcome.ACCEPTED else DiagnosticOutcome.PARTIAL,
                operationId = target.operationId,
            )
        }
        // Keep the production deadline unchanged; explicitly identify queued sources
        // that never started if the outer collection was cancelled.
        val remaining = selectedRefs.toMutableSet()
        // A slow source must not consume the entire alternative-source deadline.
        // Keep two independent lanes only for the expanded candidate; serialize
        // publication so callback-owned evidence and cursor buffers stay atomic.
        val parallelism = if (target.registration.descriptor.version.code in 13L..20L) 2 else 1
        val publicationMutex = Mutex()
        try {
            collectSourceLanes(selected, parallelism) { source ->
                synchronized(remaining) { remaining.remove(source.ref) }
                if (!source.canCollectProvisionalChapters ||
                    !provisionalSourceStillAuthorized(canonicalTitleId, target, source.ref)
                ) {
                    traceSourceSchedule(
                        canonicalTitleId,
                        source.ref,
                        DiagnosticSourceScheduleReason.IDENTITY_OR_EDITION_REJECTED,
                        DiagnosticOutcome.REJECTED,
                        operationId = target.operationId,
                    )
                    return@collectSourceLanes
                }
                val versionCode = target.registration.descriptor.version.code
                val fingerprint = target.registration.configurationFingerprint
                val saved = try {
                    provisionalCursorRepository?.get(
                        canonicalTitleId,
                        source.ref,
                        versionCode,
                        fingerprint,
                    )
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    if (versionCode !in 17L..20L || error is ProviderCollectionIdentityChanged ||
                        !providerCollectionIdentityCurrent(canonicalTitleId)
                    ) {
                        throw error
                    }
                    // An unreadable checkpoint is not an absent checkpoint. Do not
                    // restart this HID or cancel independent, authorized siblings.
                    traceSourceSchedule(
                        canonicalTitleId,
                        source.ref,
                        DiagnosticSourceScheduleReason.CURSOR_READ_FAILED,
                        DiagnosticOutcome.THREW,
                        operationId = target.operationId,
                    )
                    return@collectSourceLanes
                }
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
                val preview = nativePreviews[source.ref]
                val requiresNativeGrant = MangaAllNativeChapterCoverage.supports(versionCode, source.ref)
                if (requiresNativeGrant && !nativeCoverageStillAuthorized(target, source.ref)) {
                    traceSourceSchedule(
                        canonicalTitleId,
                        source.ref,
                        DiagnosticSourceScheduleReason.AUTHORIZATION_CHANGED,
                        DiagnosticOutcome.REJECTED,
                        operationId = target.operationId,
                    )
                    return@collectSourceLanes
                }
                if (saved != null && saved.completedPages >= MAX_PROVISIONAL_CURSOR_PAGES) {
                    if (providerRegistry.registration(source.ref.providerId) == target.registration &&
                        provisionalSourceStillAuthorized(canonicalTitleId, target, source.ref)
                    ) {
                        provisionalCursorRepository?.discard(saved, clock())
                    }
                    traceSourceSchedule(
                        canonicalTitleId,
                        source.ref,
                        DiagnosticSourceScheduleReason.CURSOR_PAGE_LIMIT,
                        DiagnosticOutcome.PARTIAL,
                        operationId = target.operationId,
                    )
                    return@collectSourceLanes
                }
                if (preview != null && preview.checkpoint != saved) {
                    traceSourceSchedule(
                        canonicalTitleId,
                        source.ref,
                        DiagnosticSourceScheduleReason.STALE_PREVIEW,
                        DiagnosticOutcome.REJECTED,
                        operationId = target.operationId,
                    )
                    return@collectSourceLanes
                }
                val sourceGateway = if (preview == null) {
                    gateway
                } else {
                    // The preview already came from this exact HID and cursor.
                    // Reuse it once rather than restarting the native snapshot.
                    object : ProviderReadingGateway by gateway {
                        private var first = true

                        override suspend fun chapters(
                            providerId: ProviderId,
                            request: ProviderReadingChaptersRequest,
                        ): ProviderCallResult<ProviderPage<ProviderChapterObservation>> {
                            if (providerId != source.ref.providerId || request.binding != source.ref ||
                                !nativeCoverageStillAuthorized(target, source.ref)
                            ) {
                                return ProviderCallResult.Failure(ProviderError(ProviderErrorCode.UNAVAILABLE, false))
                            }
                            val result = if (first) {
                                first = false
                                if (request.cursor != preview.checkpoint?.nextCursor) return malformed()
                                ProviderCallResult.Success(preview.page)
                            } else {
                                gateway.chapters(providerId, request)
                            }
                            if (!nativeCoverageStillAuthorized(target, source.ref)) {
                                return ProviderCallResult.Failure(ProviderError(ProviderErrorCode.UNAVAILABLE, false))
                            }
                            // An empty terminal continuation is valid; a nonterminal
                            // empty page must not attest coverage or skip a cursor.
                            if (result is ProviderCallResult.Success &&
                                (result.value.items.isNotEmpty() || result.value.nextCursor != null) &&
                                MangaAllNativeChapterCoverage.project(
                                    versionCode,
                                    source.ref,
                                    preview.candidate,
                                    result.value,
                                ) == null
                            ) {
                                return malformed()
                            }
                            return result
                        }
                    }
                }
                val initialPrefix = saved?.let { checkpoint ->
                    checkpoint.nativePrefix?.takeIf {
                        requiresNativeGrant && it.matches(source.ref, checkpoint.nextCursor)
                    }
                }
                val observedAt = initialPrefix?.observedAt ?: clock()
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
                var lastAcceptedCursor: ProviderCursor? = saved?.nextCursor
                var acceptedPages = 0
                var proofCursor = saved?.nextCursor
                var nativePrefix = initialPrefix
                var proofActive = requiresNativeGrant && (saved == null || initialPrefix != null)
                traceSourceSchedule(
                    canonicalTitleId,
                    source.ref,
                    DiagnosticSourceScheduleReason.COLLECTION_STARTED,
                    DiagnosticOutcome.STARTED,
                    operationId = target.operationId,
                )
                suspend fun publishAcceptedPages(terminalScan: Boolean = false) = publicationMutex.withLock {
                    // Revalidate after waiting for another source's publication.
                    // Revoked identity may not advance the cursor or leak evidence.
                    if (providerRegistry.registration(source.ref.providerId) != target.registration ||
                        (requiresNativeGrant && !nativeCoverageStillAuthorized(target, source.ref)) ||
                        !provisionalSourceStillAuthorized(canonicalTitleId, target, source.ref)
                    ) {
                        traceSourceSchedule(
                            canonicalTitleId,
                            source.ref,
                            DiagnosticSourceScheduleReason.AUTHORIZATION_CHANGED,
                            DiagnosticOutcome.REJECTED,
                            operationId = target.operationId,
                        )
                        return@withLock
                    }
                    var allRowsAccepted = true
                    trustedPages.forEachIndexed { index, (page, pageObservedAt) ->
                        // Reuse the provisional evidence already built for timeout salvage.
                        // Rehashing the same chapter IDs would allocate a second copy.
                        val accepted = onPageCollected(source.ref, page, pageObservedAt)
                        evidence += accepted
                        if (accepted.size != page.size || page.any {
                                !MangaAllReadingIdentity.accepts(
                                    source.ref,
                                    it.providerChapterId,
                                    it.language,
                                    versionCode,
                                )
                            }
                        ) {
                            allRowsAccepted = false
                        }
                        traceSourceProgress(
                            canonicalTitleId,
                            source.ref,
                            DiagnosticEventName.PROVIDER_READING_PAGE_EVIDENCE,
                            page = index + 1 + (saved?.completedPages ?: 0),
                            received = page.size,
                            accepted = accepted.size,
                            operationId = target.operationId,
                        )
                    }
                    if (trustedPages.isNotEmpty() && acceptedPages > 0) {
                        val pageCount = (saved?.completedPages ?: 0) + acceptedPages
                        if (pageCount <= MAX_PROVISIONAL_CURSOR_PAGES) {
                            val recordedAt = clock()
                            val prefix = initialPrefix.takeIf { requiresNativeGrant }
                            val chapterCount = trustedPages.sumOf { it.first.size } + (prefix?.chapterKeys?.size ?: 0)
                            val receipt = if (source.ref.providerId.value == "app.tsuzuki.mangaall" &&
                                terminalScan && (saved == null || prefix != null) && lastAcceptedCursor == null &&
                                recordedAt >= observedAt && acceptedPages == trustedPages.size && allRowsAccepted &&
                                chapterCount in 1..16_000 && trustedPages.all { it.second == observedAt }
                            ) {
                                ProviderTechnicalInventoryReceipt(observedAt, pageCount, chapterCount)
                            } else {
                                null
                            }
                            val advance = ProviderProvisionalCursorProgress(
                                canonicalTitleId = canonicalTitleId,
                                ref = source.ref,
                                providerVersionCode = versionCode,
                                configurationFingerprint = fingerprint,
                                expectedCursor = saved?.nextCursor,
                                nextCursor = lastAcceptedCursor,
                                completedPages = pageCount,
                                recordedAt = recordedAt,
                                nativePrefix = nativePrefix.takeIf { proofActive },
                                technicalInventory = receipt,
                                terminalNativePrefix = prefix.takeIf { terminalScan && lastAcceptedCursor == null },
                            )
                            progress += advance
                            // Safe for the outer deadline: the validated source pages have
                            // already been converted to additive evidence by onPageCollected.
                            onProvisionalCursorReady(advance)
                        }
                    }
                }
                val result = try {
                    withTimeoutOrNull(MAX_WORK_SOURCE_COLLECTION_MILLIS) {
                        RefreshProviderReadingChapters(
                            gateway = sourceGateway,
                            evidenceAdapter = evidenceAdapter,
                            // A complete technical page sequence is not an editorial
                            // snapshot. Never detach chapters from an unverified edition.
                            publishSnapshot = null,
                            clock = { observedAt },
                            onPageAccepted = { nextCursor ->
                                lastAcceptedCursor = nextCursor
                                acceptedPages++
                                if (proofActive) {
                                    val (page, pageObservedAt) = trustedPages.last()
                                    val keys = page.takeIf { rows ->
                                        rows.all {
                                            MangaAllReadingIdentity.accepts(
                                                source.ref,
                                                it.providerChapterId,
                                                it.language,
                                            )
                                        }
                                    }?.map(ProviderChapterObservation::providerChapterId)
                                    nativePrefix = keys?.let {
                                        NativeMangaDotInventoryPrefix.extend(
                                            source.ref,
                                            proofCursor,
                                            nativePrefix,
                                            nextCursor,
                                            it,
                                            pageObservedAt,
                                        )
                                    }
                                    proofActive = nextCursor != null && nativePrefix != null
                                    proofCursor = nextCursor
                                }
                                traceSourceProgress(
                                    canonicalTitleId,
                                    source.ref,
                                    DiagnosticEventName.PROVIDER_READING_CURSOR_STATE,
                                    page = acceptedPages + (saved?.completedPages ?: 0),
                                    terminal = nextCursor == null,
                                    operationId = target.operationId,
                                )
                            },
                            onPageStarted = { index ->
                                if (preview == null || index > 1) {
                                    traceChapterRequest(
                                        canonicalTitleId,
                                        target,
                                        source.ref,
                                        index,
                                        DiagnosticOutcome.STARTED,
                                    )
                                }
                            },
                            onPageFinished = { index, count, errorCode, elapsedMillis ->
                                if (preview == null || index > 1 || errorCode != null) {
                                    traceChapterRequest(
                                        canonicalTitleId,
                                        target,
                                        source.ref,
                                        index,
                                        if (errorCode == null) {
                                            DiagnosticOutcome.SUCCEEDED
                                        } else {
                                            DiagnosticOutcome.FAILED
                                        },
                                        itemCount = count,
                                        errorCode = errorCode,
                                        elapsedMillis = elapsedMillis,
                                    )
                                }
                            },
                            onPageInterrupted = { index, error, elapsedMillis ->
                                if (preview == null || index > 1) {
                                    traceChapterRequest(
                                        canonicalTitleId,
                                        target,
                                        source.ref,
                                        index,
                                        error.interruptionOutcome(),
                                        elapsedMillis = elapsedMillis,
                                    )
                                }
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
                            nativeSnapshotVersionCode = versionCode,
                            completedPagesBeforeResume = saved?.completedPages ?: 0,
                            priorNativeChapterKeys = initialPrefix?.chapterKeys.orEmpty().toSet(),
                        )
                    }
                } catch (error: kotlinx.coroutines.TimeoutCancellationException) {
                    // The enclosing facet deadline can expire before the per-source deadline.
                    // Salvage only already validated pages into the caller's in-memory buffer.
                    // Recheck authorization and bound cleanup; never publish a complete snapshot here.
                    traceSourceSchedule(
                        canonicalTitleId,
                        source.ref,
                        DiagnosticSourceScheduleReason.COLLECTION_TIMEOUT,
                        DiagnosticOutcome.TIMEOUT,
                        observed = trustedPages.sumOf { it.first.size },
                        operationId = target.operationId,
                    )
                    withContext(NonCancellable) {
                        withTimeoutOrNull(MAX_TIMEOUT_SALVAGE_MILLIS) { publishAcceptedPages() }
                    }
                    throw error
                } catch (error: CancellationException) {
                    traceSourceSchedule(
                        canonicalTitleId,
                        source.ref,
                        DiagnosticSourceScheduleReason.COLLECTION_CANCELLED,
                        DiagnosticOutcome.CANCELLED,
                        operationId = target.operationId,
                    )
                    throw error
                } catch (error: Exception) {
                    traceSourceSchedule(
                        canonicalTitleId,
                        source.ref,
                        DiagnosticSourceScheduleReason.COLLECTION_FAILED,
                        DiagnosticOutcome.THREW,
                        operationId = target.operationId,
                    )
                    if (versionCode !in 17L..20L || error is ProviderCollectionIdentityChanged ||
                        !providerCollectionIdentityCurrent(canonicalTitleId)
                    ) {
                        throw error
                    }
                    // Discard the failed HID generation, not independently
                    // authorized sibling collections or their cursor progress.
                    trustedPages.clear()
                    return@collectSourceLanes
                }
                if (result is ProviderCallResult.Failure &&
                    !isRecoverableTransportFailure(result.error)
                ) {
                    // Apply the same fail-closed rule as preferred inventory collection.
                    // Permission, identity, policy and structural failures invalidate this
                    // HID's pending pages and must never advance its provisional cursor.
                    trustedPages.clear()
                }
                when (result) {
                    null -> {
                        // A bounded partial fetch is technical evidence, never an
                        // editorial snapshot. Interrupted network attempts are already
                        // closed by onPageInterrupted, not inferred from the last page.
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
                val terminal = result is ProviderCallResult.Success && acceptedPages > 0 && lastAcceptedCursor == null
                val scheduleReason = when (result) {
                    null -> DiagnosticSourceScheduleReason.COLLECTION_TIMEOUT
                    is ProviderCallResult.Failure -> DiagnosticSourceScheduleReason.COLLECTION_FAILED
                    is ProviderCallResult.Success -> if (terminal) {
                        DiagnosticSourceScheduleReason.COLLECTION_FINISHED
                    } else {
                        DiagnosticSourceScheduleReason.COLLECTION_PARTIAL
                    }
                }
                traceSourceSchedule(
                    canonicalTitleId,
                    source.ref,
                    scheduleReason,
                    when (result) {
                        null -> DiagnosticOutcome.TIMEOUT
                        is ProviderCallResult.Failure -> DiagnosticOutcome.FAILED
                        is ProviderCallResult.Success -> {
                            if (terminal) DiagnosticOutcome.SUCCEEDED else DiagnosticOutcome.PARTIAL
                        }
                    },
                    observed = trustedPages.sumOf { it.first.size },
                    operationId = target.operationId,
                )
                publishAcceptedPages(terminalScan = terminal)
            }
        } finally {
            remaining.forEach { ref ->
                traceSourceSchedule(
                    canonicalTitleId,
                    ref,
                    DiagnosticSourceScheduleReason.COLLECTION_DEFERRED,
                    DiagnosticOutcome.PARTIAL,
                    operationId = target.operationId,
                )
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
        stopWhen: ((List<ProviderWorkCandidate>) -> Boolean)? = null,
        timeoutMillis: Long? = null,
        diagnosticTitleVariants: List<String> = emptyList(),
    ): ProviderCallResult<LookupSnapshot> {
        val items = mutableListOf<ProviderWorkCandidate>()
        if (timeoutMillis == null) {
            return collectLookupPages(
                providerId,
                title,
                requestedLanguage,
                maxPages,
                stopWhen,
                items,
                diagnosticTitleVariants,
            )
        }
        require(providerId.value == "app.tsuzuki.mangaall")
        return withTimeoutOrNull(timeoutMillis) {
            collectLookupPages(providerId, title, requestedLanguage, maxPages, stopWhen, items, diagnosticTitleVariants)
        } ?: if (items.isNotEmpty()) {
            ProviderCallResult.Success(
                LookupSnapshot(items.toList(), complete = false, partialErrorCode = ProviderErrorCode.TIMEOUT),
            )
        } else {
            ProviderCallResult.Failure(ProviderError(ProviderErrorCode.TIMEOUT, retryable = true))
        }
    }

    private suspend fun collectLookupPages(
        providerId: ProviderId,
        title: String,
        requestedLanguage: String?,
        maxPages: Int,
        stopWhen: ((List<ProviderWorkCandidate>) -> Boolean)?,
        items: MutableList<ProviderWorkCandidate>,
        diagnosticTitleVariants: List<String>,
    ): ProviderCallResult<LookupSnapshot> {
        val mangaAll = providerId.value == "app.tsuzuki.mangaall"
        val registration = providerRegistry.registration(providerId)
        val reviewedDeferredFailure = mangaAll &&
            registration?.descriptor?.version?.code?.let { it in 17L..20L } == true
        val seenWorks = mutableMapOf<String, ProviderWorkCandidate>()
        val seenCursors = mutableSetOf<String>()
        var cursor: ProviderCursor? = null
        var pageCount = 0
        while (true) {
            if (++pageCount > maxPages) {
                return if (providerId.value == "app.tsuzuki.mangaall") {
                    ProviderCallResult.Success(LookupSnapshot(items.toList(), complete = false))
                } else {
                    malformed()
                }
            }
            val page = when (
                val result = gateway.lookup(
                    providerId = providerId,
                    request = ProviderReadingLookupRequest(
                        titles = listOf(title),
                        diagnosticTitleVariants = diagnosticTitleVariants,
                        cursor = cursor,
                        requestedLanguage = requestedLanguage,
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
                    // A reviewed v2 terminal cursor explicitly defers a
                    // different source's closed failure until healthy pages
                    // are delivered. Require the actual matching failure and
                    // unchanged registration; never salvage an arbitrary
                    // malformed page, challenge response or forged cursor.
                    val deferred = reviewedDeferredFailure &&
                        providerRegistry.registration(providerId) == registration &&
                        MangaAllDeferredLookupFailure.matches(cursor, requestedLanguage, result.error)
                    if (mangaAll && items.isNotEmpty() && (isRecoverableTransportFailure(result.error) || deferred)) {
                        return ProviderCallResult.Success(
                            LookupSnapshot(
                                items = items.toList(),
                                complete = false,
                                partialErrorCode = result.error.code,
                                partialSourceFailure = result.error.takeIf { deferred },
                            ),
                        )
                    }
                    return result
                }
                is ProviderCallResult.Success -> result.value
            }
            if (mangaAll) {
                for (candidate in page.items) {
                    val key = if (candidate.externalWorkId.startsWith("mangadex:")) {
                        candidate.externalWorkId.lowercase()
                    } else {
                        candidate.externalWorkId
                    }
                    val normalized = candidate.copy(externalWorkId = key)
                    val previous = seenWorks.putIfAbsent(key, normalized)
                    // Repeated rows are harmless only when every observed field
                    // agrees. Never let contradictory duplicate HIDs self-attest.
                    if (previous != null && previous != normalized) return malformed()
                    if (previous == null) items += normalized
                }
            } else {
                items += page.items
            }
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
            if (!seenCursors.add(next.value)) return malformed()
            if (stopWhen?.invoke(items) == true) {
                return ProviderCallResult.Success(LookupSnapshot(items.toList(), complete = false))
            }
            cursor = next
        }
        return ProviderCallResult.Success(LookupSnapshot(items.toList(), complete = true))
    }

    private fun readingTargets(): List<ReadingTarget> = providerRegistry.providers()
        .asSequence()
        .filter { registration -> registration.lifecycleStatus == ProviderLifecycleStatus.ENABLED }
        .filter { registration -> registration.descriptor.runtime == ProviderRuntimeKind.SCRIPT }
        .filter { registration -> REQUIRED_CAPABILITIES.all { it in registration.enabledCapabilities } }
        .flatMap { registration ->
            val facets = registration.facets.map { it.facetId }.ifEmpty { listOf(null) }
            facets.asSequence().map { facetId -> ReadingTarget(registration, facetId) }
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
    private suspend fun <T> withTargetPermit(
        titleId: String,
        target: ReadingTarget,
        semaphore: Semaphore,
        reason: DiagnosticSourceScheduleReason,
        block: suspend () -> T,
    ): T {
        if (!diagnostics.detailedCaptureActive) return semaphore.withPermit { block() }
        val started = System.nanoTime()
        var entered = false
        fun report(outcome: DiagnosticOutcome) = trace(
            titleId,
            target,
            DiagnosticStage.RESOLVE,
            outcome,
            name = DiagnosticEventName.PROVIDER_READING_TARGET_ADMISSION,
            scheduleReason = reason,
            elapsedMillis = (System.nanoTime() - started) / 1_000_000L,
        )
        report(DiagnosticOutcome.STARTED)
        return try {
            semaphore.withPermit {
                entered = true
                report(DiagnosticOutcome.SUCCEEDED)
                block()
            }
        } catch (error: CancellationException) {
            if (!entered) report(error.interruptionOutcome())
            throw error
        }
    }

    private fun traceTargetPublication(
        titleId: String,
        target: ReadingTarget,
        collection: ProviderReadingEvidenceCollection,
        outcome: DiagnosticOutcome,
        startedNanos: Long? = null,
    ) {
        if (!diagnostics.detailedCaptureActive &&
            outcome !in setOf(DiagnosticOutcome.CANCELLED, DiagnosticOutcome.TIMEOUT, DiagnosticOutcome.FAILED)
        ) {
            return
        }
        trace(
            titleId,
            target,
            DiagnosticStage.PERSIST,
            outcome,
            bindings = collection.bindingCount,
            observed = collection.snapshots.sumOf { it.evidence.size },
            partialCount = collection.partialEvidence.size,
            completed = outcome == DiagnosticOutcome.SUCCEEDED && collection.complete,
            name = DiagnosticEventName.PROVIDER_READING_TARGET_PUBLICATION,
            elapsedMillis = startedNanos?.let { (System.nanoTime() - it) / 1_000_000L },
        )
    }

    private fun CancellationException.interruptionOutcome(): DiagnosticOutcome =
        if (this is TimeoutCancellationException) DiagnosticOutcome.TIMEOUT else DiagnosticOutcome.CANCELLED

    private suspend fun <T> traceLookupInterruption(
        titleId: String,
        target: ReadingTarget,
        queryIndex: Int,
        queryTitle: String,
        startedNanos: Long,
        block: suspend () -> T,
    ): T = try {
        block()
    } catch (error: CancellationException) {
        traceLookupAttempt(
            titleId,
            target,
            queryIndex,
            queryTitle,
            error.interruptionOutcome(),
            elapsedMillis = (System.nanoTime() - startedNanos) / 1_000_000L,
        )
        throw error
    }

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
                target.facetId?.let { put("language", DiagnosticAttributeValue.Text(it)) }
                if (target.registration.descriptor.id.value in setOf("app.tsuzuki.mangafire", "app.tsuzuki.mangaall")) {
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
                    operationId = target.operationId,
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
            if (providerId == "app.tsuzuki.mangaall") {
                // Count every returned row before the bounded detail sample. These
                // counters do not imply that a missing family was queried upstream.
                val exactIds = matches.mapTo(hashSetOf()) { it.externalWorkId }
                val groups = candidates.groupBy { work ->
                    ReaderCandidateFacet.from(
                        ProviderBindingRef(
                            target.registration.descriptor.id,
                            work.language ?: target.facetId,
                            work.externalWorkId,
                        ),
                    )
                }
                for ((facet, rows) in groups) {
                    val matched = rows.count { it.externalWorkId in exactIds }
                    val attributes = buildMap<String, DiagnosticAttributeValue> {
                        put("provider_id", DiagnosticAttributeValue.Text(providerId))
                        put("mangaall_network_source", DiagnosticAttributeValue.Code(facet.source))
                        facet.language?.let { put("language", DiagnosticAttributeValue.Text(it)) }
                        target.facetId?.let { put("requested_language", DiagnosticAttributeValue.Text(it)) }
                        diagnostics.canonicalTitleReference(canonicalTitleId)?.let {
                            put("canonical_title_ref", DiagnosticAttributeValue.Text(it))
                        }
                        put("query_index", DiagnosticAttributeValue.Number((queryIndex + 1).toLong()))
                        put("candidate_count", DiagnosticAttributeValue.Number(rows.size.toLong()))
                        put("accepted_count", DiagnosticAttributeValue.Number(matched.toLong()))
                        put("rejected_count", DiagnosticAttributeValue.Number((rows.size - matched).toLong()))
                    }
                    diagnostics.record(
                        StructuredDiagnosticEvent(
                            timestampMillis = clock().coerceAtLeast(0L),
                            severity = DiagnosticSeverity.DEBUG,
                            subsystem = DiagnosticSubsystem.CHAPTER,
                            name = DiagnosticEventName.PROVIDER_READING_LOOKUP_COUNTS,
                            sessionId = diagnostics.sessionId,
                            operationId = null,
                            stage = DiagnosticStage.LOOKUP,
                            outcome = if (matched > 0) DiagnosticOutcome.CANDIDATES else DiagnosticOutcome.EMPTY,
                            attributes = attributes,
                        ),
                    )
                }
            }
            // MangaAll is one Provider with several content sources. Sampling
            // only the first 20 hits hides later sources when MangaDex fills
            // the front of the lookup. Keep a bounded, source-balanced sample
            // while preserving the upstream candidate index in diagnostics.
            val sampled = if (providerId == "app.tsuzuki.mangaall") {
                val perSource = mutableMapOf<String, Int>()
                candidates.withIndex().filter { (_, work) ->
                    val source = work.externalWorkId.substringBefore(':')
                    if (source !in PLANNED_MANGAALL_FAMILIES) {
                        false
                    } else {
                        val seen = perSource[source] ?: 0
                        if (seen >= MAX_DIAGNOSTIC_CANDIDATES_PER_SOURCE) {
                            false
                        } else {
                            perSource[source] = seen + 1
                            true
                        }
                    }
                }.take(MAX_DIAGNOSTIC_CANDIDATES)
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
                    exactMatch && normalize(work.title) == normalize(queryTitle) ->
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
        errorCode: ProviderErrorCode? = null,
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
                target.facetId?.let { put("requested_language", DiagnosticAttributeValue.Text(it)) }
                if (target.registration.descriptor.id.value == "app.tsuzuki.mangafire") {
                    put("provider_work_id", DiagnosticAttributeValue.Text(ref.externalWorkId))
                }
                // Keep failures attributable to one internal MangaAll adapter
                // without exposing external chapter IDs or source-written URLs.
                val source = if (ref.providerId.value == "app.tsuzuki.mangaall") {
                    ReaderCandidateFacet.from(ref).source
                } else {
                    null
                }
                source?.let { put("mangaall_network_source", DiagnosticAttributeValue.Code(it)) }
                diagnostics.catalogItemReference(ref.providerId.value, ref.externalWorkId)?.let {
                    put("catalog_item_ref", DiagnosticAttributeValue.Text(it))
                }
                itemCount?.let { put("item_count", DiagnosticAttributeValue.Number(it.toLong())) }
                errorCode?.let { put("provider_error_code", DiagnosticAttributeValue.Text(it.name)) }
            }
            diagnostics.record(
                StructuredDiagnosticEvent(
                    timestampMillis = clock().coerceAtLeast(0L),
                    severity = DiagnosticSeverity.DEBUG,
                    subsystem = DiagnosticSubsystem.CHAPTER,
                    name = DiagnosticEventName.PROVIDER_READING_CHAPTER_ATTEMPT,
                    sessionId = diagnostics.sessionId,
                    operationId = target.operationId,
                    stage = DiagnosticStage.READ,
                    outcome = outcome,
                    durationMillis = elapsedMillis?.coerceIn(0L, 86_400_000L),
                    attributes = attributes,
                ),
            )
        }
    }

    /**
     * Detailed-capture-only aggregate of the exact expanded-source admission gate.
     * No titles, HIDs, author names, URLs or response text are recorded.
     */
    private fun traceSourcePortfolioRejections(
        canonicalTitleId: String,
        target: ReadingTarget,
        source: String,
        candidateCount: Int,
        rejected: List<Set<ProviderWorkSourceTrustRejectionReason>>,
    ) {
        if (!diagnostics.detailedCaptureActive || rejected.isEmpty()) return
        runCatching {
            val reasonCounts = rejected.flatMap { it }.groupingBy { it }.eachCount()
            val summary = reasonCounts.entries
                .sortedBy { it.key.name }
                .take(12)
                .joinToString(",") { "${it.key.name}=${it.value}" }
            if (summary.isEmpty() || summary.length > 512) return@runCatching
            val attributes = buildMap<String, DiagnosticAttributeValue> {
                put("provider_id", DiagnosticAttributeValue.Text(target.registration.descriptor.id.value))
                put(
                    "provider_version_code",
                    DiagnosticAttributeValue.Number(target.registration.descriptor.version.code.toLong()),
                )
                put(
                    "mangaall_network_source",
                    DiagnosticAttributeValue.Code(
                        DiagnosticMangaAllNetworkSource.valueOf(source.uppercase()),
                    ),
                )
                target.facetId?.let { put("requested_language", DiagnosticAttributeValue.Text(it)) }
                put("candidate_count", DiagnosticAttributeValue.Number(candidateCount.toLong()))
                put("rejected_count", DiagnosticAttributeValue.Number(rejected.size.toLong()))
                put("provider_source_rejection_summary", DiagnosticAttributeValue.Text(summary))
                diagnostics.canonicalTitleReference(canonicalTitleId)?.let {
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
                    outcome = DiagnosticOutcome.REJECTED,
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
                    "provider_version_code",
                    DiagnosticAttributeValue.Number(target.registration.descriptor.version.code),
                )
                if (assessment.ref.providerId.value == "app.tsuzuki.mangaall") {
                    val facet = ReaderCandidateFacet.from(assessment.ref)
                    put("mangaall_network_source", DiagnosticAttributeValue.Code(facet.source))
                    facet.language?.let { put("requested_language", DiagnosticAttributeValue.Text(it)) }
                    diagnostics.catalogItemReference(
                        assessment.ref.providerId.value,
                        assessment.ref.externalWorkId,
                    )?.let { put("catalog_item_ref", DiagnosticAttributeValue.Text(it)) }
                }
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
                if (assessment.workVerification in setOf(
                        ProviderWorkVerification.AUTHOR_CONFLICT,
                        ProviderWorkVerification.MISSING_AUTHOR_EVIDENCE,
                        ProviderWorkVerification.CANONICAL_METADATA_UNVERIFIED,
                    )
                ) {
                    put(
                        "provider_source_creator_count",
                        DiagnosticAttributeValue.Number(assessment.sourceCreatorNames.size.toLong()),
                    )
                    put(
                        "provider_verified_creator_count",
                        DiagnosticAttributeValue.Number(assessment.verifiedCreatorNames.size.toLong()),
                    )
                }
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
                    operationId = target.operationId,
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
        val mangaAll = providerId == "app.tsuzuki.mangaall"
        val source = MangaAllReadingIdentity.sourceId(sourceRef)
        val mangaAllFire = mangaAll && source == "mangafire"
        val mangaAllDot = mangaAll && source == "mangadot"
        if (!diagnostics.detailedCaptureActive ||
            (providerId != "app.tsuzuki.mangafire" && !mangaAllFire && !mangaAllDot)
        ) {
            return
        }
        runCatching {
            val numbers = page.mapNotNull { observation ->
                observation.rawNumber
                    ?.takeIf { it.isFinite() && it >= 0.0 && it <= 1_000_000.0 }
                    ?.times(1_000.0)
                    ?.roundToLong()
            }
            val firstId = page.firstOrNull()?.providerChapterId
                ?.takeIf { !mangaAllDot && it.matches(NUMERIC_CHAPTER_ID) }
            val lastId = page.lastOrNull()?.providerChapterId
                ?.takeIf { !mangaAllDot && it.matches(NUMERIC_CHAPTER_ID) }
            val attributes = buildMap<String, DiagnosticAttributeValue> {
                put("provider_id", DiagnosticAttributeValue.Text(target.registration.descriptor.id.value))
                if (!mangaAllDot) {
                    put("provider_work_id", DiagnosticAttributeValue.Text(sourceRef.externalWorkId))
                }
                if (mangaAllFire || mangaAllDot) {
                    val facet = ReaderCandidateFacet.from(sourceRef)
                    put("mangaall_network_source", DiagnosticAttributeValue.Code(facet.source))
                    facet.language?.let { put("requested_language", DiagnosticAttributeValue.Text(it)) }
                    diagnostics.catalogItemReference(sourceRef.providerId.value, sourceRef.externalWorkId)?.let {
                        put("catalog_item_ref", DiagnosticAttributeValue.Text(it))
                    }
                }
                if (mangaAllDot) {
                    val structure = MangaAllNativeChapterCoverage.diagnosePage(page)
                    put(
                        "provider_page_missing_number_count",
                        DiagnosticAttributeValue.Number(structure.missingNumber.toLong()),
                    )
                    put(
                        "provider_page_unknown_identity_count",
                        DiagnosticAttributeValue.Number(structure.unknownIdentity.toLong()),
                    )
                    put(
                        "provider_page_low_confidence_count",
                        DiagnosticAttributeValue.Number(structure.lowConfidence.toLong()),
                    )
                    put(
                        "provider_page_hint_conflict_count",
                        DiagnosticAttributeValue.Number(structure.hintConflict.toLong()),
                    )
                    put(
                        "provider_page_unsafe_shape_count",
                        DiagnosticAttributeValue.Number(structure.unsafeShape.toLong()),
                    )
                    put(
                        "provider_page_reliable_identity_count",
                        DiagnosticAttributeValue.Number(structure.reliableIdentity.toLong()),
                    )
                    put(
                        "provider_page_native_title_blocks_number_count",
                        DiagnosticAttributeValue.Number(structure.nativeTitleBlocksNumber.toLong()),
                    )
                    put(
                        "provider_page_volume_count",
                        DiagnosticAttributeValue.Number(structure.volumePresent.toLong()),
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
                    operationId = target.operationId,
                    stage = DiagnosticStage.READ,
                    outcome = DiagnosticOutcome.PARTIAL,
                    attributes = attributes,
                ),
            )
        }
    }

    /** Explains why a known source never reached collection, even with another source available. */
    private fun traceSourceSchedule(
        titleId: String,
        ref: ProviderBindingRef,
        reason: DiagnosticSourceScheduleReason,
        outcome: DiagnosticOutcome,
        observed: Int? = null,
        name: DiagnosticEventName = DiagnosticEventName.PROVIDER_READING_SOURCE_SCHEDULE,
        operationId: String? = null,
    ) {
        if (!diagnostics.detailedCaptureActive || ref.providerId.value != "app.tsuzuki.mangaall") return
        runCatching {
            val facet = ReaderCandidateFacet.from(ref)
            diagnostics.record(
                StructuredDiagnosticEvent(
                    timestampMillis = clock().coerceAtLeast(0L),
                    severity = DiagnosticSeverity.DEBUG,
                    subsystem = DiagnosticSubsystem.CHAPTER,
                    name = name,
                    sessionId = diagnostics.sessionId,
                    operationId = operationId,
                    stage = DiagnosticStage.READ,
                    outcome = outcome,
                    attributes = buildMap {
                        put("provider_id", DiagnosticAttributeValue.Text(ref.providerId.value))
                        put("mangaall_network_source", DiagnosticAttributeValue.Code(facet.source))
                        put("source_schedule_reason", DiagnosticAttributeValue.Code(reason))
                        facet.language?.let { put("requested_language", DiagnosticAttributeValue.Text(it)) }
                        diagnostics.canonicalTitleReference(titleId)?.let {
                            put("canonical_title_ref", DiagnosticAttributeValue.Text(it))
                        }
                        diagnostics.catalogItemReference(ref.providerId.value, ref.externalWorkId)?.let {
                            put("catalog_item_ref", DiagnosticAttributeValue.Text(it))
                        }
                        observed?.let { put("observation_count", DiagnosticAttributeValue.Number(it.toLong())) }
                    },
                ),
            )
        }
    }

    /** Per-facet conversion and pagination counters. No cursor, release ID or source text. */
    private fun traceSourceProgress(
        titleId: String,
        ref: ProviderBindingRef,
        name: DiagnosticEventName,
        page: Int,
        received: Int? = null,
        accepted: Int? = null,
        terminal: Boolean? = null,
        operationId: String? = null,
    ) {
        if (!diagnostics.detailedCaptureActive || ref.providerId.value != "app.tsuzuki.mangaall") return
        runCatching {
            val facet = ReaderCandidateFacet.from(ref)
            val outcome = when {
                terminal == false -> DiagnosticOutcome.PARTIAL
                received != null && accepted == 0 && received > 0 -> DiagnosticOutcome.REJECTED
                received != null && accepted != null && accepted < received -> DiagnosticOutcome.PARTIAL
                received == 0 -> DiagnosticOutcome.EMPTY
                else -> DiagnosticOutcome.SUCCEEDED
            }
            diagnostics.record(
                StructuredDiagnosticEvent(
                    timestampMillis = clock().coerceAtLeast(0L),
                    severity = DiagnosticSeverity.DEBUG,
                    subsystem = DiagnosticSubsystem.CHAPTER,
                    name = name,
                    sessionId = diagnostics.sessionId,
                    operationId = operationId,
                    stage = DiagnosticStage.READ,
                    outcome = outcome,
                    attributes = buildMap {
                        put("provider_id", DiagnosticAttributeValue.Text(ref.providerId.value))
                        put("mangaall_network_source", DiagnosticAttributeValue.Code(facet.source))
                        facet.language?.let { put("requested_language", DiagnosticAttributeValue.Text(it)) }
                        diagnostics.canonicalTitleReference(titleId)?.let {
                            put("canonical_title_ref", DiagnosticAttributeValue.Text(it))
                        }
                        diagnostics.catalogItemReference(ref.providerId.value, ref.externalWorkId)?.let {
                            put("catalog_item_ref", DiagnosticAttributeValue.Text(it))
                        }
                        put("page_index", DiagnosticAttributeValue.Number(page.toLong()))
                        received?.let { put("observation_count", DiagnosticAttributeValue.Number(it.toLong())) }
                        accepted?.let { put("accepted_count", DiagnosticAttributeValue.Number(it.toLong())) }
                        if (received != null && accepted != null) {
                            val rejected = (received - accepted).coerceAtLeast(0)
                            put("rejected_count", DiagnosticAttributeValue.Number(rejected.toLong()))
                        }
                        terminal?.let { put("provider_coverage_has_more", DiagnosticAttributeValue.Flag(!it)) }
                    },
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
        scheduleReason: DiagnosticSourceScheduleReason? = null,
        elapsedMillis: Long? = null,
    ) {
        runCatching {
            val attributes = buildMap<String, DiagnosticAttributeValue> {
                target?.let {
                    put("provider_id", DiagnosticAttributeValue.Text(it.registration.descriptor.id.value))
                    it.facetId?.let { facet -> put("requested_language", DiagnosticAttributeValue.Text(facet)) }
                }
                diagnostics.canonicalTitleReference(titleId)?.let {
                    put("canonical_title_ref", DiagnosticAttributeValue.Text(it))
                }
                scheduleReason?.let { put("source_schedule_reason", DiagnosticAttributeValue.Code(it)) }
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
                    operationId = target?.operationId,
                    stage = stage,
                    outcome = outcome,
                    durationMillis = elapsedMillis?.coerceIn(0L, 86_400_000L),
                    attributes = attributes,
                ),
            )
        }
    }

    private suspend fun resolvePublishedCreatorAliases(
        canonicalTitleId: String,
        metadata: ResolvedMetadata,
    ): Set<String> {
        val integrations = integrationRegistry ?: return emptySet()
        return try {
            val verifiedIds = canonicalTitleRepository.getExternalIdentities(canonicalTitleId)
                .filter { it.verified }
                .groupBy { IntegrationId(it.provider) }
                .mapNotNull { (provider, entries) ->
                    entries.map { it.externalId }.distinct().singleOrNull()?.let { provider to it }
                }.toMap()
            val providers = integrations.metadataProviders(IntegrationCapability.METADATA_STAFF)
            resolveVerifiedCreatorAliases(metadata, verifiedIds, providers)
                .map(String::trim).filter(String::isNotBlank).toSet()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            emptySet()
        }
    }

    private fun supplementCachedReadingCredits(
        cached: ResolvedMetadata,
        fresh: ResolvedMetadata?,
    ): ResolvedMetadata {
        if (fresh == null || cached.externalIds != fresh.externalIds ||
            cached.hasConflictingPublicationOrigins || fresh.hasConflictingPublicationOrigins ||
            (cached.publicationOrigins.values + fresh.publicationOrigins.values).distinct().size > 1
        ) {
            return cached
        }
        val freshAuthors = verifiedCreatorNames(fresh, fresh.authors)
        val freshArtists = verifiedCreatorNames(fresh, fresh.artists)
        if (freshAuthors.isNotEmpty() && freshArtists.isNotEmpty()) return fresh
        // Supplement a cached role from the very same native record only.
        // Never combine an uncorroborated lower-priority catalog with it.
        fun sameRecord(a: ProvenancedMetadata<List<String>>?, b: ProvenancedMetadata<List<String>>?): Boolean =
            a != null && b != null && a.providerId == b.providerId &&
                a.externalId != null && a.externalId == b.externalId
        return when {
            verifiedCreatorNames(cached, cached.authors).isNotEmpty() &&
                verifiedCreatorNames(cached, cached.artists).isEmpty() &&
                freshArtists.isNotEmpty() && sameRecord(cached.authors, fresh.artists) ->
                cached.copy(artists = fresh.artists)
            verifiedCreatorNames(cached, cached.artists).isNotEmpty() &&
                verifiedCreatorNames(cached, cached.authors).isEmpty() &&
                freshAuthors.isNotEmpty() && sameRecord(cached.artists, fresh.authors) ->
                cached.copy(authors = fresh.authors)
            else -> cached
        }
    }

    private fun verifiedCreatorNames(
        metadata: ResolvedMetadata,
        credit: ProvenancedMetadata<List<String>>?,
    ): Set<String> = credit
        ?.takeIf { it.externalId != null && metadata.externalIds[it.providerId] == it.externalId }
        ?.value.orEmpty().map(String::trim).filter(String::isNotBlank).toSet()

    private fun normalizedCreator(value: String): String? {
        // Author order can differ across sources (e.g. ARAKAWA Hiromu).
        // The complete token multiset must match; surname-only fuzzy guesses
        // must never authorize a work/edition binding.
        val tokens = value.trim().lowercase().split(CREATOR_SEPARATORS).filter(String::isNotBlank)
        return tokens.takeIf { it.isNotEmpty() }?.sorted()?.joinToString(" ")
    }

    private fun normalize(value: String): String = ProviderWorkSourcePortfolio.normalizeTitle(value)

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

    private data class LookupSnapshot(
        val items: List<ProviderWorkCandidate>,
        val complete: Boolean,
        // Closed transport failure type for partial diagnostics; no upstream text.
        val partialErrorCode: ProviderErrorCode? = null,
        val partialSourceFailure: ProviderError? = null,
    )

    private data class BindingDiscovery(
        val binding: ProviderReadingBinding? = null,
        val unresolved: Boolean = false,
        val workSources: List<ProviderWorkSourceAssessment> = emptyList(),
        val nativePreviews: Map<ProviderBindingRef, NativePreview> = emptyMap(),
    )

    private data class ReadingTarget(
        val registration: ProviderRegistration,
        val facetId: String?,
        val operationId: String = UUID.randomUUID().toString(),
    )

    private companion object {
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
        const val MAX_TIMEOUT_SALVAGE_MILLIS = 500L
        const val MAX_NATIVE_PREVIEW_MILLIS = 7_000L
        const val MAX_SUPPLEMENTARY_COLLECTION_MILLIS = 15_000L
        const val MAX_CONCURRENT_PROVIDERS = 4
        const val MAX_CONCURRENT_FACETS_PER_PROVIDER = 2
        const val MAX_PROVIDER_COLLECTION_MILLIS = 20_000L

        // Leave time for work association and the actual chapter inventory
        // instead of spending the entire outer deadline on one lookup cursor.
        const val MAX_CODE14_LOOKUP_MILLIS = 8_000L
        const val MAX_CODE14_DISCOVERY_MILLIS = 12_000L

        // A missing catalog snapshot gets one bounded independent identity
        // fetch before source lookup, not an unbounded provider discovery.
        const val MAX_CANONICAL_AUTHOR_BOOTSTRAP_MILLIS = 8_000L
        private val RECOVERABLE_LOOKUP_ERRORS = setOf(
            ProviderErrorCode.TIMEOUT,
            ProviderErrorCode.NETWORK_ERROR,
            ProviderErrorCode.SOURCE_READ_ERROR,
            ProviderErrorCode.HOST_ERROR,
        )

        // Typed identity/access failures must not be mistaken for transient
        // SOURCE_READ_ERROR or NETWORK_ERROR solely because of the outer code.
        private fun isRecoverableTransportFailure(error: ProviderError): Boolean =
            error.code in RECOVERABLE_LOOKUP_ERRORS &&
                error.sourceFailureCode != ProviderLookupFailureCode.CHALLENGE_BLOCKED &&
                error.sourceFailureCode != ProviderLookupFailureCode.INVALID_RESPONSE &&
                error.httpStatus?.let { it !in 400..499 || it == 408 } != false &&
                error.pageFailureStage == null

        const val MAX_LOOKUP_PAGES = 8
        const val MAX_EMPTY_BINDING_FALLBACK_LOOKUP_PAGES = 2
        const val MAX_EMPTY_BINDING_FALLBACK_QUERIES = 3
        const val MAX_LOOKUP_ITEMS = 2_000
        const val MAX_DIAGNOSTIC_CANDIDATES = 20
        const val MAX_DIAGNOSTIC_CANDIDATES_PER_SOURCE = 6
    }
}
