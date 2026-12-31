package tachiyomi.domain.tsuzuki.provider.reading

import dev.zacsweers.metro.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import tachiyomi.domain.tsuzuki.chapter.evidence.ChapterEvidence
import tachiyomi.domain.tsuzuki.chapter.evidence.ChapterEvidenceAuthority
import tachiyomi.domain.tsuzuki.chapter.evidence.ChapterEvidenceRepository
import tachiyomi.domain.tsuzuki.chapter.evidence.PersistedChapterEvidence
import tachiyomi.domain.tsuzuki.chapter.evidence.ProducerKind
import tachiyomi.domain.tsuzuki.chapter.evidence.ReconcileChapterEvidence
import tachiyomi.domain.tsuzuki.chapter.evidence.canonicalParsingLabel
import tachiyomi.domain.tsuzuki.chapter.evidence.invalidateContentOptionsAfterChapterRefresh
import tachiyomi.domain.tsuzuki.chapter.interactor.CanonicalChapterCandidateResolution
import tachiyomi.domain.tsuzuki.chapter.interactor.CanonicalChapterCandidateResolver
import tachiyomi.domain.tsuzuki.chapter.interactor.ParseCanonicalChapterLabel
import tachiyomi.domain.tsuzuki.chapter.interactor.ParseCanonicalChapterVolume
import tachiyomi.domain.tsuzuki.chapter.interactor.hasConflictingIntegerChapterHint
import tachiyomi.domain.tsuzuki.chapter.interactor.isUnsafeProvisionalChapterEvidence
import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapter
import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapterIdentity
import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapterType
import tachiyomi.domain.tsuzuki.chapter.repository.CanonicalChapterRepository
import tachiyomi.domain.tsuzuki.content.cache.ContentOptionCache
import tachiyomi.domain.tsuzuki.content.cache.InFlightContentResolution
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticProviderPageFailureStage
import tachiyomi.domain.tsuzuki.provider.ProviderCapabilities
import tachiyomi.domain.tsuzuki.provider.ProviderId
import tachiyomi.domain.tsuzuki.provider.ProviderLifecycleStatus
import tachiyomi.domain.tsuzuki.provider.ProviderRegistration
import tachiyomi.domain.tsuzuki.provider.ProviderRegistry
import tachiyomi.domain.tsuzuki.provider.ProviderRuntimeKind
import tachiyomi.domain.tsuzuki.reader.model.PreparedChapterContent
import tachiyomi.domain.tsuzuki.reader.model.PreparedHttpPage

data class ProviderChapterReadingOption(
    val canonicalChapterId: String,
    val bindingId: String,
    val providerId: ProviderId,
    val facetId: String?,
    val externalWorkId: String,
    val providerChapterId: String,
    /** Attribution from observed chapter evidence, not work-search candidates. */
    val scanlationGroup: String? = null,
    /** Historical identity remains useful to the selector, but is not a selectable source. */
    val accessBlockReason: ProviderReadingSourceAccessBlockReason? = null,
) {
    init {
        require(canonicalChapterId.isNotBlank()) { "Canonical chapter ID must not be blank" }
        require(bindingId.isNotBlank()) { "Provider binding ID must not be blank" }
        require(externalWorkId.isNotBlank()) { "Provider external work ID must not be blank" }
        require(providerChapterId.isNotBlank()) { "Provider chapter ID must not be blank" }
    }

    fun bindingRef() = ProviderBindingRef(
        providerId = providerId,
        facetId = facetId,
        externalWorkId = externalWorkId,
    )

    /** Name of the MangaAll content source, not a second installed Provider. */
    val contentSourceId: String?
        get() = MangaAllReadingIdentity.sourceId(bindingRef())

    /** Stable Reader UI selection identity; chapter credits do not define identity. */
    val readerSourceKey: String
        get() = listOf(
            canonicalChapterId,
            providerId.value,
            facetId.orEmpty(),
            externalWorkId,
            bindingId,
            providerChapterId,
        ).joinToString("\u0000")
}

/**
 * Causal, count-only audit for a Reader option lookup that returned no source.
 * Counts describe persisted evidence, not a promise that upstream still serves
 * every previously observed chapter.
 */
data class ProviderReadingNoMatchAudit(
    val eligibleSourceCount: Int,
    val providerEvidenceCount: Int,
    val matchingNumberEvidenceCount: Int,
    val mappedEvidenceCount: Int,
    val mappedEligibleSourceEvidenceCount: Int,
    /** Unique persisted work refs behind mapped evidence, even when ineligible. */
    val mappedKnownSourceCount: Int = 0,
    /** Unique mapped work refs whose Provider and facet are still Reader-enabled. */
    val mappedActiveSourceCount: Int = 0,
    /** Why saved mapped chapter provenance cannot become a Reader option. */
    val mappedSourceIneligibilityReason: ProviderReadingMappedSourceIneligibilityReason? = null,
    /** Source family of saved mapped evidence referencing an unregistered Provider. */
    val mappedMissingProviderFamily: ProviderReadingMappedMissingProviderFamily? = null,
    val reason: ProviderReadingNoMatchReason,
    val identityRejectionReason: ProviderReadingIdentityRejectionReason? = null,
)

/** Closed structural chapter metadata for an explicitly selected source, never source-written text. */
data class ProviderReadingSourceIdentityAudit(
    val sourceNumberMilli: Long?,
    val sourceVolume: Int?,
    val labelHasExplicitVolumeMarker: Boolean,
    val sourceTitleIsVolumeContainer: Boolean,
    val sourceTitlePresent: Boolean,
)

/** Closed reason codes; never source IDs, titles or network payloads. */
enum class ProviderReadingMappedSourceIneligibilityReason {
    SOURCE_REFERENCE_MISSING,
    PROVIDER_NOT_REGISTERED,
    PROVIDER_NOT_ENABLED,
    PROVIDER_RUNTIME_UNSUPPORTED,
    READING_CAPABILITY_MISSING,
    FACET_UNAVAILABLE,
    SOURCE_NOT_AUTHORIZED,
    ACCESS_PREREQUISITE_MISSING,
    MIXED_REASONS,
}

/** Never exports a Provider ID; only a fixed set of known retired identities. */
enum class ProviderReadingMappedMissingProviderFamily {
    MANGAALL,
    MANGAFIRE_STANDALONE,
    LEGACY_MANGADEX_ADAPTER,
    LEGACY_MANGADOT_ADAPTER,
    OTHER,
    MIXED,
}

enum class ProviderReadingNoMatchReason {
    NO_ELIGIBLE_SOURCE,
    SOURCE_EDITION_EXCLUDED,
    NO_PROVIDER_EVIDENCE,
    NO_MATCHING_SOURCE_CHAPTER,
    NO_CANONICAL_MAPPING,
    NO_ELIGIBLE_MAPPED_SOURCE,
    UNVERIFIED_EARLY_TITLE,
    IDENTITY_REJECTED,
}

/** Closed first-failing Reader source-identity invariant, without raw chapter text. */
enum class ProviderReadingIdentityRejectionReason {
    UNPARSEABLE_SOURCE_IDENTITY,
    UNVERIFIED_EARLY_TITLE,
    LOW_CONFIDENCE,
    CHAPTER_IDENTITY_MISMATCH,
    SOURCE_VOLUME_BUNDLE,
    CONFLICTING_NUMBER_HINT,
    CONFLICTING_CHAPTER_MARKERS,
    MALFORMED_VOLUME_LABEL,
    SOURCE_VOLUME_CONFLICT,
    CANONICAL_VOLUME_CONFLICT,
    MIXED_REJECTIONS,
}

/** Closed causes for individual mapped rows, even if another source is readable. */
enum class ProviderReadingOptionRejectionReason {
    STALE_CHAPTER_MAPPING,
    CHAPTER_IDENTITY_REJECTED,
    MISSING_CHAPTER_KEY,
    SOURCE_NOT_AUTHORIZED,
    SOURCE_LANGUAGE_MISSING,
    SOURCE_LANGUAGE_MISMATCH,
    SOURCE_KEY_OR_FACET_REJECTED,
    ACCESS_PREREQUISITE_MISSING,
}

/** Closed explanation for a known persisted source row that lacks a current Reader grant. */
enum class ProviderReadingSourceAuthorizationRejectionReason {
    BINDING_UNAVAILABLE,
    BIBLIOGRAPHIC_REVALIDATION_REQUIRED,
    FOREIGN_CANONICAL_OWNERSHIP,
    WORK_IDENTITY_NOT_CORROBORATED,
    EDITION_NOT_ELIGIBLE,
    PROVIDER_NOT_REGISTERED,
    PROVIDER_NOT_ENABLED,
    PROVIDER_RUNTIME_UNSUPPORTED,
    READING_CAPABILITY_MISSING,
    FACET_UNAVAILABLE,
    LANGUAGE_UNSUPPORTED,
    SOURCE_REFERENCE_NOT_CURRENT,
}

data class ProviderReadingOptionRejection(
    val reason: ProviderReadingOptionRejectionReason,
    val identityReason: ProviderReadingIdentityRejectionReason? = null,
    val authorizationReason: ProviderReadingSourceAuthorizationRejectionReason? = null,
)

/** Count-only persisted inventory audit, independent of the existence of a Reader chapter. */
data class ReaderWorkInventoryFacet(
    var knownWorks: Int = 0,
    var persistedRows: Int = 0,
    var unmappedRows: Int = 0,
    var mappedMissingChapter: Int = 0,
    var mappedNotPresented: Int = 0,
    var mappedPresented: Int = 0,
    val unmappedReasonCounts: MutableMap<ReaderWorkInventoryUnmappedReason, Int> = mutableMapOf(),
)

/** Closed, source-scoped explanation derived from already loaded chapter and evidence projections. */
enum class ReaderWorkInventoryUnmappedReason {
    PARSER_REJECTED,
    IDENTITY_UNAVAILABLE,
    EVIDENCE_CONFIDENCE_BELOW_THRESHOLD,
    PARSED_CONFIDENCE_BELOW_THRESHOLD,
    NUMERIC_HINT_CONFLICT,
    UNSAFE_PROVISIONAL_LABEL,
    CANONICAL_MATCH_AMBIGUOUS,
    CANONICAL_MATCH_UNAVAILABLE,
    UNIQUE_CURRENT_SNAPSHOT_CANDIDATE,
    UNCLASSIFIED,
}

data class ReaderWorkInventoryAudit(
    val facets: Map<ReaderCandidateFacet, ReaderWorkInventoryFacet>,
    val unattributedProviderRows: Int,
    val persistedCanonicalChapters: Int,
)

@Inject
class ResolveProviderChapterReading(
    private val canonicalChapterRepository: CanonicalChapterRepository,
    private val evidenceRepository: ChapterEvidenceRepository,
    private val bindingRepository: ProviderReadingBindingRepository,
    private val workSourceAssociationRepository: ProviderWorkSourceAssociationRepository =
        ProviderWorkSourceAssociationRepository.NoOp,
    private val providerRegistry: ProviderRegistry,
    private val gateway: ProviderReadingGateway,
    private val managedResources: ProviderManagedResourceResolver = ProviderManagedResourceResolver.DenyAll,
    private val chapterLabelParser: ParseCanonicalChapterLabel = ParseCanonicalChapterLabel(),
    private val volumeParser: ParseCanonicalChapterVolume = ParseCanonicalChapterVolume(),
    private val inventoryWriter: ReconcileChapterEvidence =
        ReconcileChapterEvidence(chapterLabelParser, canonicalChapterRepository, evidenceRepository),
    private val contentOptionCache: ContentOptionCache? = null,
    private val inFlightContentResolution: InFlightContentResolution? = null,
) {

    private val missingChapters = MissingChapterObservations.shared

    suspend fun options(canonicalChapterId: String): List<ProviderChapterReadingOption> =
        evaluateOptions(canonicalChapterId)

    /** Disabled historical options are for display only, never automatic delivery. */
    suspend fun selectorOptions(canonicalChapterId: String): List<ProviderChapterReadingOption> =
        evaluateOptions(canonicalChapterId, includeAccessBlocked = true)

    /** Invalidation only: the caller evaluates the same authoritative option pipeline. */
    fun observeOptionInvalidations(canonicalTitleId: String, canonicalChapterId: String): Flow<Unit> =
        merge(
            evidenceRepository.observeReadingChanges(canonicalTitleId, canonicalChapterId),
            bindingRepository.observeChanges(canonicalTitleId),
            workSourceAssociationRepository.observeChanges(canonicalTitleId),
            providerRegistry.observeChanges(),
            canonicalChapterRepository.observeByCanonicalTitleId(canonicalTitleId)
                .map { chapters -> chapters.firstOrNull { it.id == canonicalChapterId } }
                .distinctUntilChanged().map { Unit },
        ).onStart { emit(Unit) }.conflate()

    /** Observe the same evaluation that supplies the selector, without a second repository read. */
    suspend fun optionsWithFunnel(canonicalChapterId: String): ReaderCandidateEvaluation {
        val funnel = ReaderCandidateFunnel()
        val candidates = evaluateOptions(canonicalChapterId, funnel = funnel, includeAccessBlocked = true)
        return ReaderCandidateEvaluation(
            options = candidates.filter { it.accessBlockReason == null },
            funnel = funnel,
            blockedOptions = candidates.filter { it.accessBlockReason != null },
        )
    }

    /**
     * Diagnose the boundary before Reader selection, even if Details presents no chapters.
     * These are independent read-only observations, not an atomic inventory or an authorization.
     */
    suspend fun auditMangaAllWorkInventory(
        canonicalTitleId: String,
        presentedChapterIds: Set<String>,
    ): ReaderWorkInventoryAudit {
        val knownRefs = buildMap {
            bindingRepository.getByTitle(canonicalTitleId).forEach { put(it.ref.evidenceProducerId(), it.ref) }
            workSourceAssociationRepository.getByTitle(canonicalTitleId).forEach {
                putIfAbsent(it.ref.evidenceProducerId(), it.ref)
            }
        }
        val canonicalChapters = canonicalChapterRepository.getByCanonicalTitleId(canonicalTitleId)
        val canonicalIds = canonicalChapters.mapTo(hashSetOf()) { it.id }
        val chaptersByIdentity = canonicalChapters.filter { it.identity.isSpecific }.groupBy { it.identity }
        val facets = linkedMapOf<ReaderCandidateFacet, ReaderWorkInventoryFacet>()
        knownRefs.values.filter { it.providerId.value == "app.tsuzuki.mangaall" }.forEach { ref ->
            facets.getOrPut(ReaderCandidateFacet.from(ref)) { ReaderWorkInventoryFacet() }.knownWorks++
        }
        var unattributed = 0
        evidenceRepository.getByCanonicalTitleId(canonicalTitleId).forEach { persisted ->
            val evidence = persisted.evidence
            if (evidence.producerKind != ProducerKind.PROVIDER ||
                evidence.authority != ChapterEvidenceAuthority.PROVIDER_PROVISIONAL
            ) {
                return@forEach
            }
            val ref = knownRefs[evidence.producerId]
            if (ref == null) {
                // The producer cannot safely be attributed to MangaALL or another Provider.
                unattributed++
                return@forEach
            }
            if (ref.providerId.value != "app.tsuzuki.mangaall") return@forEach
            val row = facets.getOrPut(ReaderCandidateFacet.from(ref)) { ReaderWorkInventoryFacet() }
            row.persistedRows++
            val mapped = persisted.mappedCanonicalChapterId
            when {
                mapped == null -> {
                    row.unmappedRows++
                    val reason = unmappedEvidenceReason(evidence, chaptersByIdentity)
                    row.unmappedReasonCounts[reason] = (row.unmappedReasonCounts[reason] ?: 0) + 1
                }
                mapped !in canonicalIds -> row.mappedMissingChapter++
                mapped !in presentedChapterIds -> row.mappedNotPresented++
                else -> row.mappedPresented++
            }
        }
        return ReaderWorkInventoryAudit(facets, unattributed, canonicalIds.size)
    }

    private fun unmappedEvidenceReason(
        evidence: ChapterEvidence,
        chaptersByIdentity: Map<CanonicalChapterIdentity, List<CanonicalChapter>>,
    ): ReaderWorkInventoryUnmappedReason {
        val parsed = try {
            chapterLabelParser.execute(evidence.canonicalParsingLabel(), evidence.rawNumber)
        } catch (_: Exception) {
            return ReaderWorkInventoryUnmappedReason.PARSER_REJECTED
        }
        // Keep aligned with ReconcileChapterEvidence.RELIABLE_CONFIDENCE (0.95).
        val identityRejection = when {
            !parsed.identity.isSpecific -> ReaderWorkInventoryUnmappedReason.IDENTITY_UNAVAILABLE
            !(evidence.confidence >= MIN_CANONICAL_MAPPING_CONFIDENCE) ->
                ReaderWorkInventoryUnmappedReason.EVIDENCE_CONFIDENCE_BELOW_THRESHOLD
            !(parsed.confidence >= MIN_CANONICAL_MAPPING_CONFIDENCE) ->
                ReaderWorkInventoryUnmappedReason.PARSED_CONFIDENCE_BELOW_THRESHOLD
            hasConflictingIntegerChapterHint(parsed, evidence.rawNumber) ->
                ReaderWorkInventoryUnmappedReason.NUMERIC_HINT_CONFLICT
            evidence.authority == ChapterEvidenceAuthority.PROVIDER_PROVISIONAL &&
                isUnsafeProvisionalChapterEvidence(
                    parsed,
                    evidence.canonicalParsingLabel(),
                    evidence.rawNumber,
                    evidence.volume,
                ) ->
                ReaderWorkInventoryUnmappedReason.UNSAFE_PROVISIONAL_LABEL
            else -> null
        }
        if (identityRejection != null) return identityRejection
        val candidates = if (parsed.identity.isNumbered) {
            chaptersByIdentity[parsed.identity].orEmpty()
        } else {
            emptyList()
        }
        return when (
            CanonicalChapterCandidateResolver.resolve(
                candidates = candidates,
                observedVolume = evidence.volume,
                hasExplicitVolumePrefix = evidence.volume == null &&
                    volumeParser.hasExplicitVolumePrefix(evidence.rawLabel),
                allowUnqualifiedCandidateCreation = evidence.authority == ChapterEvidenceAuthority.PROVIDER_PROVISIONAL,
            )
        ) {
            CanonicalChapterCandidateResolution.Ambiguous ->
                ReaderWorkInventoryUnmappedReason.CANONICAL_MATCH_AMBIGUOUS
            CanonicalChapterCandidateResolution.NoMatch ->
                ReaderWorkInventoryUnmappedReason.CANONICAL_MATCH_UNAVAILABLE
            is CanonicalChapterCandidateResolution.UniqueMatch ->
                ReaderWorkInventoryUnmappedReason.UNIQUE_CURRENT_SNAPSHOT_CANDIDATE
        }
    }

    /** Uses exactly the same decision pipeline as Reader, without opening pages. */
    suspend fun auditMangaAllOptionRejections(
        canonicalChapterId: String,
    ): Map<String, Map<ProviderReadingOptionRejection, Int>> {
        val counts = mutableMapOf<String, MutableMap<ProviderReadingOptionRejection, Int>>()
        evaluateOptions(canonicalChapterId) { ref, rejection ->
            val source = ref?.let(MangaAllReadingIdentity::sourceId) ?: return@evaluateOptions
            val reasons = counts.getOrPut(source) { mutableMapOf() }
            reasons[rejection] = (reasons[rejection] ?: 0) + 1
        }
        return counts
    }

    // Legacy databases may contain a binding and a portfolio entry owned by
    // different canonical works. A user choice cannot override work ownership.
    private suspend fun foreignOwnedProducers(
        bindings: List<ProviderReadingBinding>,
        localAssociations: Map<ProviderBindingRef, ProviderWorkSourceAssociation>,
    ): Set<String> = bindings.filter { binding ->
        val association = localAssociations[binding.ref] ?: workSourceAssociationRepository.get(binding.ref)
        association != null && association.canonicalTitleId != binding.canonicalTitleId
    }.mapTo(hashSetOf()) { it.ref.evidenceProducerId() }

    private suspend fun evaluateOptions(
        canonicalChapterId: String,
        funnel: ReaderCandidateFunnel? = null,
        includeAccessBlocked: Boolean = false,
        audit: ((ProviderBindingRef?, ProviderReadingOptionRejection) -> Unit)? = null,
    ): List<ProviderChapterReadingOption> {
        val chapter = canonicalChapterRepository.getById(canonicalChapterId) ?: return emptyList()
        providerRegistry.awaitReady()
        val registrations = providerRegistry.providers().associateBy { it.descriptor.id }
        val associations = workSourceAssociationRepository.getByTitle(chapter.canonicalTitleId)
        // An editorial variant is negative evidence for automatic matching,
        // never proof that an alternate source is the original edition.
        // A later verified source lookup may reveal that a previously auto-bound
        // HID is a colored/omnibus variant. Never silently keep serving it as
        // the base edition. An explicit user-confirmed edition remains intact.
        val conflictingWorkProducers = associations.asSequence()
            .filter { it.workVerification.blocksReadingSource() }
            .map { it.ref.evidenceProducerId() }
            .toSet()
        val associationsByRef = associations.associateBy { it.ref }
        val attestedVariantProducers = associations.asSequence()
            // Source-attested negative edition evidence does not need author
            // corroboration: it cannot prove an alternate HID, only disqualify
            // an automatic base-edition assumption for this exact source.
            .filter { it.editionQualification == ProviderSourceEditionQualification.SOURCE_ATTESTED_VARIANT }
            .map { it.ref.evidenceProducerId() }
            .toSet()
        val allBindings = bindingRepository.getByTitle(chapter.canonicalTitleId)
        val foreignOwned = foreignOwnedProducers(allBindings, associationsByRef)
        val bindings = allBindings.asSequence()
            .filter { it.availability == ProviderBindingAvailability.AVAILABLE }
            .filter { it.ref.evidenceProducerId() !in conflictingWorkProducers }
            .filter { it.ref.evidenceProducerId() !in foreignOwned }
            .filter { binding ->
                binding.verification == ProviderBindingVerification.USER_CONFIRMED ||
                    (
                        binding.ref.evidenceProducerId() !in attestedVariantProducers &&
                            !binding.needsBibliographicRevalidation(associationsByRef[binding.ref])
                        )
            }
            .filter { binding ->
                registrations[binding.ref.providerId]?.isEligibleForReading(binding.ref) == true
            }
            .associateBy { it.ref.evidenceProducerId() }
        val sourceAssociations = associations.asSequence()
            // Matching canonical *work* alone never licenses editorial variants.
            // For a provisional Reader option, require an independently
            // corroborated author, the exact source HID, and a persisted
            // source chapter whose number/volume matches below.
            .filter { it.workVerification == ProviderWorkVerification.AUTHOR_CORROBORATED }
            .filter { it.editionQualification == ProviderSourceEditionQualification.UNRESOLVED }
            .filter { source ->
                !source.requiresBibliographicRevalidation &&
                    allBindings.none { it.ref == source.ref && it.needsBibliographicRevalidation(source) }
            }
            .filter { source ->
                registrations[source.ref.providerId]?.isEligibleForReading(source.ref) == true
            }
            .toList()
        val sources = buildMap<String, Pair<String, ProviderBindingRef>> {
            bindings.forEach { (producerId, binding) ->
                put(producerId, binding.id to binding.ref)
            }
            sourceAssociations.forEach { source ->
                val producerId = source.ref.evidenceProducerId()
                if (producerId !in this) {
                    put(producerId, "work-source:$producerId" to source.ref)
                }
            }
        }
        if (sources.isEmpty() && audit == null && funnel == null) return emptyList()
        val knownRefs = if (audit == null && funnel == null) {
            emptyMap()
        } else {
            buildMap {
                allBindings.forEach { put(it.ref.evidenceProducerId(), it.ref) }
                associations.forEach { putIfAbsent(it.ref.evidenceProducerId(), it.ref) }
            }.filterValues {
                if (funnel != null) {
                    it.providerId.value == "app.tsuzuki.mangaall"
                } else {
                    MangaAllReadingIdentity.sourceId(it) != null
                }
            }
        }
        funnel?.let { counts ->
            knownRefs.forEach { (producer, ref) ->
                counts.work(ref, producer in sources && sourceAccessBlock(ref, registrations) == null)
            }
        }
        // The detailed MangaALL-only audit has no work to do for other
        // providers. Avoid a second diagnostic evidence scan in that case.
        if (audit != null && knownRefs.isEmpty()) return emptyList()

        fun reject(
            persisted: PersistedChapterEvidence,
            reason: ProviderReadingOptionRejectionReason,
            identityReason: ProviderReadingIdentityRejectionReason? = null,
            authorizationReason: ProviderReadingSourceAuthorizationRejectionReason? = null,
        ): ProviderChapterReadingOption? {
            val rejection = ProviderReadingOptionRejection(reason, identityReason, authorizationReason)
            val ref = knownRefs[persisted.evidence.producerId]
            audit?.invoke(ref, rejection)
            if (ref != null) funnel?.reject(ref, rejection)
            return null
        }

        val observations = if (funnel != null) {
            // Full scan is reserved for diagnostics that count unmatched observations.
            evidenceRepository.getByCanonicalTitleId(chapter.canonicalTitleId)
        } else {
            evidenceRepository.getByMappedChapter(chapter.canonicalTitleId, canonicalChapterId)
        }
        val options = observations.asSequence()
            .filter { persisted ->
                if (funnel != null && persisted.evidence.producerKind == ProducerKind.PROVIDER &&
                    persisted.evidence.authority == ChapterEvidenceAuthority.PROVIDER_PROVISIONAL
                ) {
                    val ref = knownRefs[persisted.evidence.producerId]
                    if (ref != null) {
                        val mapped = persisted.mappedCanonicalChapterId == canonicalChapterId
                        funnel.observeMapping(
                            ref,
                            persisted.mappedCanonicalChapterId,
                            canonicalChapterId,
                            matchesIdentity = !mapped && identityRejectionReason(chapter, persisted.evidence) == null,
                        )
                    } else if (persisted.mappedCanonicalChapterId == canonicalChapterId) {
                        funnel.unattributedMapped++
                    }
                }
                persisted.mappedCanonicalChapterId == canonicalChapterId &&
                    persisted.evidence.producerKind == ProducerKind.PROVIDER &&
                    persisted.evidence.authority == ChapterEvidenceAuthority.PROVIDER_PROVISIONAL &&
                    (audit == null || persisted.evidence.producerId in knownRefs)
            }
            .mapNotNull { persisted ->
                val identityReason = identityRejectionReason(chapter, persisted.evidence)
                if (identityReason != null) {
                    return@mapNotNull reject(
                        persisted,
                        ProviderReadingOptionRejectionReason.CHAPTER_IDENTITY_REJECTED,
                        identityReason,
                    )
                }
                val providerChapterId = persisted.evidence.externalChapterKey
                    ?: return@mapNotNull reject(persisted, ProviderReadingOptionRejectionReason.MISSING_CHAPTER_KEY)
                val (bindingId, ref) = sources[persisted.evidence.producerId]
                    ?: return@mapNotNull reject(
                        persisted,
                        ProviderReadingOptionRejectionReason.SOURCE_NOT_AUTHORIZED,
                        authorizationReason = sourceAuthorizationRejectionReason(
                            producerId = persisted.evidence.producerId,
                            knownRef = knownRefs[persisted.evidence.producerId],
                            bindings = allBindings,
                            associations = associations,
                            conflictingWorkProducers = conflictingWorkProducers,
                            attestedVariantProducers = attestedVariantProducers,
                            foreignOwned = foreignOwned,
                            registrations = registrations,
                        ),
                    )
                val language = persisted.evidence.providerMetadata?.language
                if (!MangaAllReadingIdentity.accepts(
                        ref,
                        providerChapterId,
                        language,
                        registrations[ref.providerId]?.descriptor?.version?.code,
                    )
                ) {
                    val reason = when {
                        language == null -> ProviderReadingOptionRejectionReason.SOURCE_LANGUAGE_MISSING
                        !language.equals(ref.facetId, ignoreCase = true) ->
                            ProviderReadingOptionRejectionReason.SOURCE_LANGUAGE_MISMATCH
                        else -> ProviderReadingOptionRejectionReason.SOURCE_KEY_OR_FACET_REJECTED
                    }
                    return@mapNotNull reject(persisted, reason)
                }
                if (missingChapters.contains(persisted.evidence.id, persisted.evidence.observedAt)) {
                    return@mapNotNull reject(persisted, ProviderReadingOptionRejectionReason.STALE_CHAPTER_MAPPING)
                }
                val accessBlock = sourceAccessBlock(ref, registrations)
                if (accessBlock != null) {
                    reject(persisted, ProviderReadingOptionRejectionReason.ACCESS_PREREQUISITE_MISSING)
                    if (!includeAccessBlocked) return@mapNotNull null
                } else {
                    funnel?.accepted(ref)
                }
                ProviderChapterReadingOption(
                    canonicalChapterId = canonicalChapterId,
                    bindingId = bindingId,
                    providerId = ref.providerId,
                    facetId = ref.facetId,
                    externalWorkId = ref.externalWorkId,
                    providerChapterId = providerChapterId,
                    scanlationGroup = persisted.evidence.providerMetadata?.scanlationGroup
                        ?.trim()?.takeIf(String::isNotBlank),
                    accessBlockReason = accessBlock,
                )
            }
            .groupBy(ProviderChapterReadingOption::readerSourceKey)
            .values
            .map { releases ->
                // Credits are mutable observations, never another release identity.
                val credit = releases.mapNotNull { it.scanlationGroup }.distinct().singleOrNull()
                releases.first().copy(scanlationGroup = credit)
            }
            .sortedWith(
                compareBy<ProviderChapterReadingOption>(
                    { it.providerId.value },
                    { it.facetId.orEmpty() },
                    { it.bindingId },
                    { it.providerChapterId },
                ),
            )
            .toList()
        funnel?.let { counts ->
            options.filter { it.accessBlockReason == null }.forEach { counts.final(it.bindingRef()) }
        }
        return options
    }

    private fun identityRejectionReason(
        chapter: tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapter,
        evidence: tachiyomi.domain.tsuzuki.chapter.evidence.ChapterEvidence,
    ): ProviderReadingIdentityRejectionReason? {
        val parsed = chapterLabelParser.execute(evidence.canonicalParsingLabel(), evidence.rawNumber)
        val observedIdentity = if (chapter.numberingKind == null) {
            parsed.identity
        } else {
            chapterLabelParser.previewExactNumbering(evidence.rawLabel)
        }
        if (observedIdentity?.isSpecific != true) {
            return ProviderReadingIdentityRejectionReason.UNPARSEABLE_SOURCE_IDENTITY
        }
        if (isUnqualifiedEarlyScene(chapter, evidence)) {
            return ProviderReadingIdentityRejectionReason.UNVERIFIED_EARLY_TITLE
        }
        if (parsed.confidence < MIN_READING_IDENTITY_CONFIDENCE) {
            return ProviderReadingIdentityRejectionReason.LOW_CONFIDENCE
        }
        if (observedIdentity != chapter.identity) {
            return ProviderReadingIdentityRejectionReason.CHAPTER_IDENTITY_MISMATCH
        }
        if (
            chapter.type == CanonicalChapterType.REGULAR &&
            chapter.baseNumber == 0 &&
            evidence.title?.trim()?.matches(SOURCE_VOLUME_TITLE) == true
        ) {
            return ProviderReadingIdentityRejectionReason.SOURCE_VOLUME_BUNDLE
        }
        if (hasConflictingIntegerChapterHint(parsed, evidence.rawNumber)) {
            return ProviderReadingIdentityRejectionReason.CONFLICTING_NUMBER_HINT
        }
        if (volumeParser.hasConflictingChapterMarkers(evidence.rawLabel)) {
            return ProviderReadingIdentityRejectionReason.CONFLICTING_CHAPTER_MARKERS
        }

        val explicitLabelVolume = volumeParser.execute(evidence.rawLabel)
        if (volumeParser.hasExplicitVolumeMarker(evidence.rawLabel) && explicitLabelVolume == null) {
            return ProviderReadingIdentityRejectionReason.MALFORMED_VOLUME_LABEL
        }
        if (evidence.volume != null && explicitLabelVolume != null && evidence.volume != explicitLabelVolume) {
            return ProviderReadingIdentityRejectionReason.SOURCE_VOLUME_CONFLICT
        }

        val observedVolume = evidence.volume ?: explicitLabelVolume
        if (observedVolume == null || observedVolume == chapter.volume) return null
        // Volume absence in the catalog is not a reason to discard every
        // numbered chapter: global Ch. N cannot precede the source's
        // volume number. This conservative check never licenses a Ch. 0
        // or a high-volume local Ch. 1 as canonical Ch. 1.
        if (
            chapter.type == CanonicalChapterType.REGULAR &&
            chapter.volume == null &&
            chapter.part == null &&
            chapter.alphaSuffix == null &&
            chapter.decimalFraction == null &&
            chapter.baseNumber != null &&
            chapter.baseNumber >= 1 &&
            observedVolume >= 1 &&
            observedVolume <= chapter.baseNumber
        ) {
            return null
        }
        return ProviderReadingIdentityRejectionReason.CANONICAL_VOLUME_CONFLICT
    }

    /**
     * A source number is not independent editorial evidence when a Provider
     * constructs the chapter prefix. Accept a source-authored title that
     * explicitly names the same early chapter, or a genuine prologue heading.
     * Keep title-free labels and volume-qualified editions unchanged.
     */
    private fun isUnqualifiedEarlyScene(
        chapter: tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapter,
        evidence: tachiyomi.domain.tsuzuki.chapter.evidence.ChapterEvidence,
    ): Boolean = chapter.type == CanonicalChapterType.REGULAR &&
        chapter.baseNumber == 0 &&
        chapter.volume == null &&
        !evidence.title.isNullOrBlank() &&
        !hasEarlyChapterTitleAttestation(chapter, evidence.title)

    private fun hasEarlyChapterTitleAttestation(
        chapter: tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapter,
        title: String,
    ): Boolean {
        if (chapter.part == null && chapter.decimalFraction == null &&
            PROLOGUE_TITLE.matches(title.trim())
        ) {
            return true
        }
        val sourceIdentity = if (chapter.numberingKind == null) {
            chapterLabelParser.execute(title).identity
        } else {
            chapterLabelParser.previewExactNumbering(title)
        }
        return sourceIdentity?.isSpecific == true && sourceIdentity == chapter.identity
    }

    /**
     * Prefer exactly one source from an edition that the user explicitly
     * confirmed. A source found automatically or a corroborated work-level HID
     * does not acquire this authority. Multiple chapter variants even inside
     * that confirmed edition remain ambiguous.
     *
     * [options] must be the eligible, identity-checked options for this exact
     * chapter. Delivery independently revalidates the chosen option.
     */
    suspend fun uniqueUserConfirmedOption(
        canonicalChapterId: String,
        options: List<ProviderChapterReadingOption>,
    ): ProviderChapterReadingOption? {
        if (options.size < 2) return null
        val chapter = canonicalChapterRepository.getById(canonicalChapterId) ?: return null
        val confirmed = bindingRepository.getByTitle(chapter.canonicalTitleId)
            .asSequence()
            .filter { it.verification == ProviderBindingVerification.USER_CONFIRMED }
            .filter { it.availability == ProviderBindingAvailability.AVAILABLE }
            .associateBy { it.id }
        return options.filter { option ->
            val binding = confirmed[option.bindingId]
            option.accessBlockReason == null &&
                option.canonicalChapterId == canonicalChapterId &&
                binding != null &&
                binding.canonicalTitleId == chapter.canonicalTitleId &&
                binding.ref == option.bindingRef()
        }.singleOrNull()
    }

    /**
     * Explain why a canonical chapter has no Reader source without exporting
     * raw labels, URLs, or IDs. This is invoked only after options() was empty.
     * It never selects a different HID or mutates canonical evidence.
     */
    suspend fun auditNoMatch(canonicalChapterId: String): ProviderReadingNoMatchAudit {
        val chapter = canonicalChapterRepository.getById(canonicalChapterId)
            ?: return ProviderReadingNoMatchAudit(
                eligibleSourceCount = 0,
                providerEvidenceCount = 0,
                matchingNumberEvidenceCount = 0,
                mappedEvidenceCount = 0,
                mappedEligibleSourceEvidenceCount = 0,
                reason = ProviderReadingNoMatchReason.NO_ELIGIBLE_SOURCE,
            )

        providerRegistry.awaitReady()
        val registrations = providerRegistry.providers().associateBy { it.descriptor.id }
        val associations = workSourceAssociationRepository.getByTitle(chapter.canonicalTitleId)
        val allBindings = bindingRepository.getByTitle(chapter.canonicalTitleId)
        val conflictingWorkProducers = associations.asSequence()
            .filter { it.workVerification.blocksReadingSource() }
            .map { it.ref.evidenceProducerId() }
            .toSet()
        val associationsByRef = associations.associateBy { it.ref }
        val attestedVariantProducers = associations.asSequence()
            // Source-attested negative edition evidence does not need author
            // corroboration: it cannot prove an alternate HID, only disqualify
            // an automatic base-edition assumption for this exact source.
            .filter { it.editionQualification == ProviderSourceEditionQualification.SOURCE_ATTESTED_VARIANT }
            .map { it.ref.evidenceProducerId() }
            .toSet()
        val foreignOwned = foreignOwnedProducers(allBindings, associationsByRef)
        val eligibleProducers = buildSet {
            allBindings
                .filter { it.availability == ProviderBindingAvailability.AVAILABLE }
                .filter { it.ref.evidenceProducerId() !in conflictingWorkProducers }
                .filter { it.ref.evidenceProducerId() !in foreignOwned }
                .filter { binding ->
                    binding.verification == ProviderBindingVerification.USER_CONFIRMED ||
                        (
                            binding.ref.evidenceProducerId() !in attestedVariantProducers &&
                                !binding.needsBibliographicRevalidation(associationsByRef[binding.ref])
                            )
                }
                .filter { registrations[it.ref.providerId]?.isEligibleForReading(it.ref) == true }
                .filter { sourceAccessBlock(it.ref, registrations) == null }
                .forEach { add(it.ref.evidenceProducerId()) }

            associations
                .filter { it.workVerification == ProviderWorkVerification.AUTHOR_CORROBORATED }
                .filter { it.editionQualification == ProviderSourceEditionQualification.UNRESOLVED }
                .filter { source ->
                    !source.requiresBibliographicRevalidation &&
                        allBindings.none { it.ref == source.ref && it.needsBibliographicRevalidation(source) }
                }
                .filter { registrations[it.ref.providerId]?.isEligibleForReading(it.ref) == true }
                .filter { sourceAccessBlock(it.ref, registrations) == null }
                .forEach { add(it.ref.evidenceProducerId()) }
        }

        val observations = evidenceRepository.getByCanonicalTitleId(chapter.canonicalTitleId)
            .filter { it.evidence.producerKind == ProducerKind.PROVIDER }
            .filter { it.evidence.authority == ChapterEvidenceAuthority.PROVIDER_PROVISIONAL }

        val matchingNumberCount = observations.count { persisted ->
            val evidence = persisted.evidence
            val parsed = chapterLabelParser.execute(evidence.canonicalParsingLabel(), evidence.rawNumber)
            val identity = if (chapter.numberingKind == null) {
                parsed.identity
            } else {
                chapterLabelParser.previewExactNumbering(evidence.rawLabel)
            }
            identity?.isSpecific == true &&
                parsed.confidence >= MIN_READING_IDENTITY_CONFIDENCE &&
                identity == chapter.identity &&
                !hasConflictingIntegerChapterHint(parsed, evidence.rawNumber)
        }
        val mapped = observations.filter { it.mappedCanonicalChapterId == canonicalChapterId }
        val mappedEligible = mapped.count { it.evidence.producerId in eligibleProducers }
        // A mapped chapter can belong to an older, disabled, or untrusted source
        // while some unrelated source remains eligible for the same work.
        // Count unique producer identities without exporting the IDs or URLs.
        val knownRefs = buildMap {
            allBindings.forEach { put(it.ref.evidenceProducerId(), it.ref) }
            associations.forEach { putIfAbsent(it.ref.evidenceProducerId(), it.ref) }
        }
        val mappedKnownRefs = mapped.map { it.evidence.producerId }.distinct().mapNotNull(knownRefs::get)
        val mappedActiveCount = mappedKnownRefs.count { ref ->
            registrations[ref.providerId]?.isEligibleForReading(ref) == true &&
                sourceAccessBlock(ref, registrations) == null
        }
        val missingProviderFamilies = mappedKnownRefs.asSequence()
            .filter { it.providerId !in registrations }
            .map { ref ->
                when (ref.providerId.value) {
                    "app.tsuzuki.mangaall" -> ProviderReadingMappedMissingProviderFamily.MANGAALL
                    "app.tsuzuki.mangafire" -> ProviderReadingMappedMissingProviderFamily.MANGAFIRE_STANDALONE
                    "app.tsuzuki.mangaall.mangadex" ->
                        ProviderReadingMappedMissingProviderFamily.LEGACY_MANGADEX_ADAPTER
                    "app.tsuzuki.mangaall.mangadot" ->
                        ProviderReadingMappedMissingProviderFamily.LEGACY_MANGADOT_ADAPTER
                    else -> ProviderReadingMappedMissingProviderFamily.OTHER
                }
            }
            .distinct()
            .toList()
        val mappedIneligibilityReasons = mapped.map { observed ->
            mappedSourceIneligibilityReason(
                knownRefs[observed.evidence.producerId],
                registrations,
            )
        }.distinct()
        val reason = when {
            eligibleProducers.isEmpty() && attestedVariantProducers.isNotEmpty() ->
                ProviderReadingNoMatchReason.SOURCE_EDITION_EXCLUDED
            eligibleProducers.isEmpty() -> ProviderReadingNoMatchReason.NO_ELIGIBLE_SOURCE
            observations.isEmpty() -> ProviderReadingNoMatchReason.NO_PROVIDER_EVIDENCE
            matchingNumberCount == 0 -> ProviderReadingNoMatchReason.NO_MATCHING_SOURCE_CHAPTER
            mapped.isEmpty() -> ProviderReadingNoMatchReason.NO_CANONICAL_MAPPING
            mappedEligible == 0 -> ProviderReadingNoMatchReason.NO_ELIGIBLE_MAPPED_SOURCE
            mapped.any {
                it.evidence.producerId in eligibleProducers &&
                    isUnqualifiedEarlyScene(chapter, it.evidence)
            } -> ProviderReadingNoMatchReason.UNVERIFIED_EARLY_TITLE
            else -> ProviderReadingNoMatchReason.IDENTITY_REJECTED
        }

        // Retain mapped-source diagnostics even when *every* source is
        // ineligible. Otherwise a populated cache with zero authorized sources
        // hides the cause at exactly the point where this audit is most useful.
        val reportMappedIneligibility = mapped.isNotEmpty() && mappedEligible == 0

        val rejectedIdentityReasons = if (reason == ProviderReadingNoMatchReason.IDENTITY_REJECTED) {
            mapped.asSequence()
                .filter { it.evidence.producerId in eligibleProducers }
                .mapNotNull { identityRejectionReason(chapter, it.evidence) }
                .distinct()
                .toList()
        } else {
            emptyList()
        }
        val identityRejectionReason = when (rejectedIdentityReasons.size) {
            0 -> null
            1 -> rejectedIdentityReasons.single()
            else -> ProviderReadingIdentityRejectionReason.MIXED_REJECTIONS
        }

        return ProviderReadingNoMatchAudit(
            eligibleSourceCount = eligibleProducers.size,
            providerEvidenceCount = observations.size,
            matchingNumberEvidenceCount = matchingNumberCount,
            mappedEvidenceCount = mapped.size,
            mappedEligibleSourceEvidenceCount = mappedEligible,
            mappedKnownSourceCount = if (reportMappedIneligibility) {
                mappedKnownRefs.size
            } else {
                0
            },
            mappedActiveSourceCount = if (reportMappedIneligibility) {
                mappedActiveCount
            } else {
                0
            },
            mappedSourceIneligibilityReason = if (reportMappedIneligibility) {
                when (mappedIneligibilityReasons.size) {
                    0 -> null
                    1 -> mappedIneligibilityReasons.single()
                    else -> ProviderReadingMappedSourceIneligibilityReason.MIXED_REASONS
                }
            } else {
                null
            },
            mappedMissingProviderFamily = if (reportMappedIneligibility) {
                when (missingProviderFamilies.size) {
                    0 -> null
                    1 -> missingProviderFamilies.single()
                    else -> ProviderReadingMappedMissingProviderFamily.MIXED
                }
            } else {
                null
            },
            reason = reason,
            identityRejectionReason = identityRejectionReason,
        )
    }

    /**
     * Read a single exact persisted Provider chapter for opt-in Reader diagnostics.
     * The source HID and mapped chapter must match the already selected option.
     * Never include a raw title, label, source URL, or provider payload in logs.
     */
    suspend fun auditSourceIdentity(
        option: ProviderChapterReadingOption,
    ): ProviderReadingSourceIdentityAudit? {
        val persisted = evidenceRepository.getByProducerExternalKey(
            producerKind = ProducerKind.PROVIDER,
            producerId = option.bindingRef().evidenceProducerId(),
            externalChapterKey = option.providerChapterId,
        ) ?: return null
        val evidence = persisted.evidence
        if (
            persisted.mappedCanonicalChapterId != option.canonicalChapterId ||
            evidence.producerKind != ProducerKind.PROVIDER ||
            evidence.authority != ChapterEvidenceAuthority.PROVIDER_PROVISIONAL ||
            evidence.producerId != option.bindingRef().evidenceProducerId() ||
            evidence.externalChapterKey != option.providerChapterId ||
            !MangaAllReadingIdentity.accepts(
                option.bindingRef(),
                option.providerChapterId,
                evidence.providerMetadata?.language,
            )
        ) {
            return null
        }

        val sourceNumberMilli = evidence.rawNumber
            ?.takeIf { it.isFinite() && it >= 0.0 && it <= 1_000_000.0 }
            ?.let { kotlin.math.round(it * 1000).toLong() }
        return ProviderReadingSourceIdentityAudit(
            sourceNumberMilli = sourceNumberMilli,
            sourceVolume = evidence.volume?.takeIf { it in 0..10_000 },
            labelHasExplicitVolumeMarker = volumeParser.hasExplicitVolumeMarker(evidence.rawLabel),
            sourceTitleIsVolumeContainer = evidence.title?.trim()?.matches(SOURCE_VOLUME_TITLE) == true,
            sourceTitlePresent = !evidence.title.isNullOrBlank(),
        )
    }

    suspend fun delivery(
        option: ProviderChapterReadingOption,
    ): ProviderCallResult<ProviderReadingDelivery> {
        // Group credit is display metadata, not chapter identity. A corrected
        // scanlation-group name must not invalidate the exact selected source.
        val current = selectorOptions(option.canonicalChapterId)
            .firstOrNull {
                it.copy(scanlationGroup = null, accessBlockReason = null) ==
                    option.copy(scanlationGroup = null, accessBlockReason = null)
            }
            ?: return unavailable()
        current.accessBlockReason?.let { reason ->
            return ProviderCallResult.Failure(reason.toProviderError())
        }

        val selected = if (current.contentSourceId == "mangafire") {
            resolveCurrentFireOption(current) ?: return unavailable()
        } else {
            current
        }
        val result = gateway.pages(
            providerId = selected.providerId,
            request = ProviderReadingPagesRequest(
                binding = selected.bindingRef(),
                providerChapterId = selected.providerChapterId,
            ),
        )
        if (selected.contentSourceId == "mangafire" && result is ProviderCallResult.Failure &&
            result.error.pageFailureStage == DiagnosticProviderPageFailureStage.READER_404_ID_NOT_LISTED
        ) {
            fireEvidence(selected)?.let { missingChapters.record(it.id, it.observedAt) }
        }
        if (result is ProviderCallResult.Success &&
            options(current.canonicalChapterId).none {
                it.copy(scanlationGroup = null) == selected.copy(scanlationGroup = null)
            }
        ) {
            return unavailable()
        }
        // A bare numeric 'Ch. 0' can be an incorrectly numbered full-volume
        // bundle at the source. The 2026 physical smoke observed 182, 186 and
        // 191 pages on different works. Preserve valid chapter zeros and
        // fractions; reject only implausibly volume-sized page deliveries when
        // the canonical regular zero has no independent volume qualification.
        val chapter = canonicalChapterRepository.getById(current.canonicalChapterId)
        val pageList = (result as? ProviderCallResult.Success)?.value as? ProviderReadingDelivery.PageList
        if (
            chapter != null &&
            chapter.type == CanonicalChapterType.REGULAR &&
            chapter.baseNumber == 0 &&
            chapter.part == null &&
            chapter.alphaSuffix == null &&
            chapter.decimalFraction == null &&
            chapter.volume == null &&
            pageList != null &&
            pageList.pages.size >= MIN_SUSPECT_VOLUME_PAGE_COUNT
        ) {
            return ProviderCallResult.Failure(
                ProviderError(
                    code = ProviderErrorCode.CHAPTER_IDENTITY_UNVERIFIED,
                    retryable = false,
                    observedPageCount = pageList.pages.size,
                ),
            )
        }
        return result
    }

    suspend fun preparedContent(
        option: ProviderChapterReadingOption,
    ): ProviderCallResult<PreparedChapterContent> {
        return when (val result = delivery(option)) {
            is ProviderCallResult.Failure -> result
            is ProviderCallResult.Success -> when (val delivery = result.value) {
                is ProviderReadingDelivery.PageList -> ProviderCallResult.Success(
                    PreparedChapterContent.HttpPages(
                        delivery.pages.map { page ->
                            PreparedHttpPage(
                                url = page.url,
                                headers = page.headers,
                                allowedOrigins = page.allowedOrigins,
                                allowLocalNetwork = page.allowLocalNetwork,
                            )
                        },
                    ),
                )
                is ProviderReadingDelivery.ManagedFile -> {
                    val uri = managedResources.resolve(
                        providerId = option.providerId,
                        resource = delivery.resource,
                        format = delivery.format,
                    )
                    if (uri == null) {
                        ProviderCallResult.Failure(
                            ProviderError(
                                code = ProviderErrorCode.MALFORMED_RESULT,
                                retryable = false,
                            ),
                        )
                    } else {
                        ProviderCallResult.Success(
                            PreparedChapterContent.CanonicalDownload(
                                uri = uri,
                                format = delivery.format.name,
                            ),
                        )
                    }
                }
            }
        }
    }

    private fun mappedSourceIneligibilityReason(
        ref: ProviderBindingRef?,
        registrations: Map<ProviderId, ProviderRegistration>,
    ): ProviderReadingMappedSourceIneligibilityReason {
        if (ref == null) return ProviderReadingMappedSourceIneligibilityReason.SOURCE_REFERENCE_MISSING
        val registration = registrations[ref.providerId]
            ?: return ProviderReadingMappedSourceIneligibilityReason.PROVIDER_NOT_REGISTERED
        return when {
            registration.lifecycleStatus != ProviderLifecycleStatus.ENABLED ->
                ProviderReadingMappedSourceIneligibilityReason.PROVIDER_NOT_ENABLED
            registration.descriptor.runtime != ProviderRuntimeKind.SCRIPT ->
                ProviderReadingMappedSourceIneligibilityReason.PROVIDER_RUNTIME_UNSUPPORTED
            !REQUIRED_READING_CAPABILITIES.all { it in registration.enabledCapabilities } ->
                ProviderReadingMappedSourceIneligibilityReason.READING_CAPABILITY_MISSING
            registration.facets.isEmpty() && ref.facetId != null ->
                ProviderReadingMappedSourceIneligibilityReason.FACET_UNAVAILABLE
            registration.facets.isNotEmpty() && registration.facets.none { it.facetId == ref.facetId } ->
                ProviderReadingMappedSourceIneligibilityReason.FACET_UNAVAILABLE
            sourceAccessBlock(ref, registrations) != null ->
                ProviderReadingMappedSourceIneligibilityReason.ACCESS_PREREQUISITE_MISSING
            else -> ProviderReadingMappedSourceIneligibilityReason.SOURCE_NOT_AUTHORIZED
        }
    }

    private fun sourceAuthorizationRejectionReason(
        producerId: String,
        knownRef: ProviderBindingRef?,
        bindings: List<ProviderReadingBinding>,
        associations: List<ProviderWorkSourceAssociation>,
        conflictingWorkProducers: Set<String>,
        attestedVariantProducers: Set<String>,
        foreignOwned: Set<String>,
        registrations: Map<ProviderId, ProviderRegistration>,
    ): ProviderReadingSourceAuthorizationRejectionReason {
        if (producerId in conflictingWorkProducers) {
            return ProviderReadingSourceAuthorizationRejectionReason.WORK_IDENTITY_NOT_CORROBORATED
        }
        if (producerId in foreignOwned) {
            return ProviderReadingSourceAuthorizationRejectionReason.FOREIGN_CANONICAL_OWNERSHIP
        }
        if (producerId in attestedVariantProducers) {
            return ProviderReadingSourceAuthorizationRejectionReason.EDITION_NOT_ELIGIBLE
        }
        val matchingBindings = bindings.filter { it.ref.evidenceProducerId() == producerId }
        val matchingAssociations = associations.filter { it.ref.evidenceProducerId() == producerId }
        val registrationReason = knownRef?.let { ref ->
            val registration = registrations[ref.providerId]
                ?: return ProviderReadingSourceAuthorizationRejectionReason.PROVIDER_NOT_REGISTERED
            when {
                registration.lifecycleStatus != ProviderLifecycleStatus.ENABLED ->
                    ProviderReadingSourceAuthorizationRejectionReason.PROVIDER_NOT_ENABLED
                registration.descriptor.runtime != ProviderRuntimeKind.SCRIPT ->
                    ProviderReadingSourceAuthorizationRejectionReason.PROVIDER_RUNTIME_UNSUPPORTED
                !REQUIRED_READING_CAPABILITIES.all { it in registration.enabledCapabilities } ->
                    ProviderReadingSourceAuthorizationRejectionReason.READING_CAPABILITY_MISSING
                registration.facets.isEmpty() && ref.facetId != null ->
                    ProviderReadingSourceAuthorizationRejectionReason.FACET_UNAVAILABLE
                registration.facets.isNotEmpty() && registration.facets.none { it.facetId == ref.facetId } ->
                    ProviderReadingSourceAuthorizationRejectionReason.FACET_UNAVAILABLE
                ref.providerId.value == "app.tsuzuki.mangaall" &&
                    !MangaAllReadingIdentity.supportsRequestedLanguage(ref, registration.descriptor.version.code) ->
                    ProviderReadingSourceAuthorizationRejectionReason.LANGUAGE_UNSUPPORTED
                else -> null
            }
        }
        if (registrationReason != null) return registrationReason
        if (matchingAssociations.any { it.requiresBibliographicRevalidation }) {
            return ProviderReadingSourceAuthorizationRejectionReason.BIBLIOGRAPHIC_REVALIDATION_REQUIRED
        }
        if (matchingBindings.any {
                it.needsBibliographicRevalidation(
                    matchingAssociations.associateBy { association ->
                        association.ref
                    }[it.ref],
                )
            }
        ) {
            return ProviderReadingSourceAuthorizationRejectionReason.BIBLIOGRAPHIC_REVALIDATION_REQUIRED
        }
        if (
            matchingBindings.isNotEmpty() &&
            matchingBindings.none { it.availability == ProviderBindingAvailability.AVAILABLE }
        ) {
            return ProviderReadingSourceAuthorizationRejectionReason.BINDING_UNAVAILABLE
        }
        if (matchingAssociations.isNotEmpty() && matchingAssociations.none {
                it.workVerification == ProviderWorkVerification.AUTHOR_CORROBORATED
            }
        ) {
            return ProviderReadingSourceAuthorizationRejectionReason.WORK_IDENTITY_NOT_CORROBORATED
        }
        if (matchingAssociations.isNotEmpty() && matchingAssociations.none {
                it.editionQualification == ProviderSourceEditionQualification.UNRESOLVED
            }
        ) {
            return ProviderReadingSourceAuthorizationRejectionReason.EDITION_NOT_ELIGIBLE
        }
        return ProviderReadingSourceAuthorizationRejectionReason.SOURCE_REFERENCE_NOT_CURRENT
    }

    private fun sourceAccessBlock(
        ref: ProviderBindingRef,
        registrations: Map<ProviderId, ProviderRegistration>,
    ): ProviderReadingSourceAccessBlockReason? =
        registrations[ref.providerId]?.descriptor?.version?.code?.let { versionCode ->
            gateway.knownSourceAccessBlock(ref, versionCode)
        }

    private fun ProviderRegistration.isEligibleForReading(ref: ProviderBindingRef): Boolean =
        (
            ref.providerId.value != "app.tsuzuki.mangaall" ||
                MangaAllReadingIdentity.supportsRequestedLanguage(ref, descriptor.version.code)
            ) &&
            lifecycleStatus == ProviderLifecycleStatus.ENABLED &&
            descriptor.runtime == ProviderRuntimeKind.SCRIPT &&
            REQUIRED_READING_CAPABILITIES.all { it in enabledCapabilities } &&
            if (facets.isEmpty()) {
                ref.facetId == null
            } else {
                facets.any { it.facetId == ref.facetId }
            }

    private companion object {
        val PROLOGUE_TITLE = Regex(
            "^(?:prologue|prologo|intro|introduction|preface|pilot)(?:\\b|[\\s:.-]).*",
            RegexOption.IGNORE_CASE,
        )
        val SOURCE_VOLUME_TITLE = Regex("^vol(?:ume)?\\.?\\s*[0-9]+(?:$|[\\s:.-].*)$", RegexOption.IGNORE_CASE)
        const val MIN_READING_IDENTITY_CONFIDENCE = 0.90
        const val MIN_CANONICAL_MAPPING_CONFIDENCE = 0.95

        // Only a delivery shape safety limit, not a chapter-count/identity inference.
        // A54 code11 physically exposed a 102-page false Chapter 0 (One Punch-Man).
        // This is still a defensive heuristic, not positive proof of source identity.
        const val MIN_SUSPECT_VOLUME_PAGE_COUNT = 100

        val REQUIRED_READING_CAPABILITIES = setOf(
            ProviderCapabilities.ReadingLookupV1,
            ProviderCapabilities.ReadingChaptersV1,
            ProviderCapabilities.ReadingPagesV1,
        )
    }

    private suspend fun fireEvidence(option: ProviderChapterReadingOption): ChapterEvidence? =
        evidenceRepository.getByProducerExternalKey(
            ProducerKind.PROVIDER,
            option.bindingRef().evidenceProducerId(),
            option.providerChapterId,
        )?.takeIf { it.mappedCanonicalChapterId == option.canonicalChapterId }?.evidence

    private suspend fun resolveCurrentFireOption(option: ProviderChapterReadingOption): ProviderChapterReadingOption? {
        val saved = fireEvidence(option) ?: return null
        val title = saved.canonicalTitleId
        val ref = option.bindingRef()
        val registration = providerRegistry.providers().singleOrNull { it.descriptor.id == option.providerId }
            ?: return null
        val bindings = bindingRepository.getByTitle(title).filter { it.ref == ref }
        val associations = workSourceAssociationRepository.getByTitle(title).filter { it.ref == ref }
        val guard = ProviderCollectionIdentityGuard(title) {
            providerRegistry.providers().singleOrNull { it.descriptor.id == option.providerId }?.let {
                it.descriptor.version == registration.descriptor.version && it.isEligibleForReading(ref)
            } == true &&
                bindingRepository.getByTitle(title).filter { it.ref == ref } == bindings &&
                workSourceAssociationRepository.getByTitle(title).filter { it.ref == ref } == associations
        }
        val started = System.currentTimeMillis()
        var complete: List<ProviderChapterObservation>? = null
        val preferred = withTimeoutOrNull(5_000L) {
            resolveFireChapter(saved, ref, onComplete = { complete = it }) {
                gateway.chapters(option.providerId, it)
            }
        }
        if (!guard.isCurrent()) return null
        if (preferred == option.providerChapterId) {
            return options(option.canonicalChapterId).singleOrNull { it.readerSourceKey == option.readerSourceKey }
        }
        // A missing ID is actionable only after a complete, nonempty inventory for this binding.
        val rows = complete ?: return null
        if (fireEvidence(option) != saved) return null
        val evidence = ProviderChapterEvidenceAdapter().toEvidence(title, ref, rows, started)
        val committed = withContext(guard) {
            inventoryWriter.executeProviderSnapshotAndReport(title, ref.evidenceProducerId(), started, evidence)
        } ?: return null
        invalidateContentOptionsAfterChapterRefresh(
            invalidateInFlight = { inFlightContentResolution?.invalidateTitle(title) },
            invalidateCache = { contentOptionCache?.invalidateTitle(title) },
        )
        val keys = committed.evidence.mapTo(hashSetOf()) { it.externalChapterKey }
        // A new key must be independently mapped by the canonical reconciler and still be eligible.
        return options(option.canonicalChapterId).singleOrNull {
            it.bindingRef() == ref && it.providerChapterId in keys &&
                (preferred == null || it.providerChapterId == preferred) &&
                (option.scanlationGroup.isNullOrBlank() || option.scanlationGroup == it.scanlationGroup)
        }
    }

    private fun unavailable() =
        ProviderCallResult.Failure(
            ProviderError(
                code = ProviderErrorCode.UNAVAILABLE,
                retryable = false,
            ),
        )
}

/** A filtered inventory cannot justify destroying history. Only suppress the failed observation. */
internal class MissingChapterObservations(private val now: () -> Long = System::nanoTime) {
    private val entries = linkedMapOf<Pair<String, Long>, Long>()

    fun record(id: String, observedAt: Long) {
        synchronized(entries) {
            entries[id to observedAt] = now()
            if (entries.size > 256) entries.remove(entries.keys.first())
        }
    }

    fun contains(id: String, observedAt: Long): Boolean = synchronized(entries) {
        val key = id to observedAt
        val started = entries[key] ?: return@synchronized false
        if (now() - started < 15L * 60 * 1_000_000_000) return@synchronized true
        entries.remove(key)
        false
    }

    companion object {
        val shared = MissingChapterObservations()
    }
}
