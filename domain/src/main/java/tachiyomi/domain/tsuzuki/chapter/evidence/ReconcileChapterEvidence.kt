package tachiyomi.domain.tsuzuki.chapter.evidence

import dev.zacsweers.metro.Inject
import tachiyomi.domain.tsuzuki.chapter.diagnostics.ChapterInventoryDiagnosticEvent
import tachiyomi.domain.tsuzuki.chapter.diagnostics.ChapterInventoryDiagnosticLabels
import tachiyomi.domain.tsuzuki.chapter.diagnostics.ChapterInventoryDiagnosticOutcome
import tachiyomi.domain.tsuzuki.chapter.diagnostics.ChapterInventoryDiagnosticReason
import tachiyomi.domain.tsuzuki.chapter.diagnostics.ChapterInventoryDiagnosticStage
import tachiyomi.domain.tsuzuki.chapter.diagnostics.ChapterInventoryDiagnostics
import tachiyomi.domain.tsuzuki.chapter.diagnostics.NoOpChapterInventoryDiagnostics
import tachiyomi.domain.tsuzuki.chapter.diagnostics.recordIfEnabled
import tachiyomi.domain.tsuzuki.chapter.interactor.CanonicalChapterCandidateResolution
import tachiyomi.domain.tsuzuki.chapter.interactor.CanonicalChapterCandidateResolver
import tachiyomi.domain.tsuzuki.chapter.interactor.ChapterMutationGate
import tachiyomi.domain.tsuzuki.chapter.interactor.ParseCanonicalChapterLabel
import tachiyomi.domain.tsuzuki.chapter.interactor.ParseCanonicalChapterVolume
import tachiyomi.domain.tsuzuki.chapter.interactor.hasConflictingIntegerChapterHint
import tachiyomi.domain.tsuzuki.chapter.interactor.isUnsafeProvisionalChapterEvidence
import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapter
import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapterIdentity
import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapterType
import tachiyomi.domain.tsuzuki.chapter.repository.CanonicalChapterRepository
import tachiyomi.domain.tsuzuki.provider.reading.MangaAllNativeChapterCoverage
import tachiyomi.domain.tsuzuki.provider.reading.MangaAllReadingIdentity
import tachiyomi.domain.tsuzuki.provider.reading.ProviderBindingRef
import tachiyomi.domain.tsuzuki.provider.reading.ProviderProvisionalCursorCheckpoint
import tachiyomi.domain.tsuzuki.provider.reading.ProviderProvisionalCursorProgress
import tachiyomi.domain.tsuzuki.provider.reading.evidenceProducerId
import tachiyomi.domain.tsuzuki.provider.reading.requireProviderCollectionIdentityCurrent
import java.util.UUID
import kotlin.time.Clock

internal data class ProviderInventoryReconciliation(
    val evidence: List<ChapterEvidence>,
    val writes: List<PersistedChapterEvidence>,
    val detached: List<PersistedChapterEvidence>,
)

private data class ChapterEvidenceReconciliationResult(
    val writes: List<PersistedChapterEvidence>,
    val snapshot: List<PersistedChapterEvidence>,
)

class ReconcileChapterEvidence internal constructor(
    private val parser: ParseCanonicalChapterLabel,
    private val canonicalChapterRepository: CanonicalChapterRepository,
    private val evidenceRepository: ChapterEvidenceRepository,
    private val idFactory: () -> String,
    private val clock: () -> Long,
    private val mutationGate: ChapterMutationGate = ChapterMutationGate(),
    private val diagnostics: ChapterInventoryDiagnostics = NoOpChapterInventoryDiagnostics,
    private val volumeParser: ParseCanonicalChapterVolume = ParseCanonicalChapterVolume(),
) {

    @Inject
    constructor(
        parser: ParseCanonicalChapterLabel,
        canonicalChapterRepository: CanonicalChapterRepository,
        evidenceRepository: ChapterEvidenceRepository,
        mutationGate: ChapterMutationGate,
        diagnostics: ChapterInventoryDiagnostics,
    ) : this(
        parser = parser,
        canonicalChapterRepository = canonicalChapterRepository,
        evidenceRepository = evidenceRepository,
        idFactory = { UUID.randomUUID().toString() },
        clock = { Clock.System.now().toEpochMilliseconds() },
        mutationGate = mutationGate,
        diagnostics = diagnostics,
    )

    constructor(
        parser: ParseCanonicalChapterLabel,
        canonicalChapterRepository: CanonicalChapterRepository,
        evidenceRepository: ChapterEvidenceRepository,
    ) : this(
        parser = parser,
        canonicalChapterRepository = canonicalChapterRepository,
        evidenceRepository = evidenceRepository,
        idFactory = { UUID.randomUUID().toString() },
        clock = { Clock.System.now().toEpochMilliseconds() },
        diagnostics = NoOpChapterInventoryDiagnostics,
    )

    suspend fun execute(
        canonicalTitleId: String,
        evidence: List<ChapterEvidence>,
    ) {
        executeAndProject(canonicalTitleId, evidence) {}
    }

    /**
     * Re-evaluate previously stored Provider chapter observations after a
     * parser/identity improvement, independently of network availability.
     * This is a mapping-only local repair, never a new source observation:
     * retain raw metadata, timestamps, canonical/user state and inventory
     * watermarks. Uniquely corroborated existing chapters only.
     */
    internal suspend fun reconcilePersistedProviderMappings(
        canonicalTitleId: String,
        currentRefs: suspend () -> List<ProviderBindingRef>,
    ): Int = mutationGate.withLock {
        evidenceRepository.withTransaction {
            requireProviderCollectionIdentityCurrent(canonicalTitleId)
            val snapshot = evidenceRepository.getByCanonicalTitleId(canonicalTitleId)
            val hasUnmappedProvider = snapshot.any {
                it.mappedCanonicalChapterId == null &&
                    it.evidence.producerKind == ProducerKind.PROVIDER &&
                    it.evidence.authority == ChapterEvidenceAuthority.PROVIDER_PROVISIONAL
            }
            // Most successful refreshes are already mapped. Do not query
            // Provider registrations or bibliography for a no-op replay.
            if (!hasUnmappedProvider) return@withTransaction 0
            val refs = currentRefs().associateBy { it.evidenceProducerId() }
            if (refs.isEmpty()) return@withTransaction 0
            val watermarks = evidenceRepository.providerInventoryWatermarks(canonicalTitleId)
            val chapters = canonicalChapterRepository.getByCanonicalTitleId(canonicalTitleId)
                .filter { it.identity.isSpecific }.groupBy { it.identity }
            val mappedSupport = snapshot.filter { it.mappedCanonicalChapterId != null }
                .groupBy { it.mappedCanonicalChapterId }
            val parseCache = ChapterEvidenceParseCache { label, number -> parser.execute(label, number) }
            fun current(row: ChapterEvidence): Boolean {
                if (row.producerKind != ProducerKind.PROVIDER) return true
                val ref = refs[row.producerId] ?: return false
                val key = row.externalChapterKey ?: return false
                return ref.providerId.value == "app.tsuzuki.mangaall" &&
                    (watermarks[row.producerId]?.let { row.observedAt >= it } ?: true) &&
                    MangaAllReadingIdentity.accepts(ref, key, row.providerMetadata?.language)
            }
            fun volumeConsistent(row: ChapterEvidence): Boolean {
                val explicit = volumeParser.execute(row.rawLabel)
                return !volumeParser.hasConflictingChapterMarkers(row.rawLabel) &&
                    (!volumeParser.hasExplicitVolumeMarker(row.rawLabel) || explicit != null) &&
                    (row.volume == null || explicit == null || row.volume == explicit)
            }
            fun attestedVolume(row: ChapterEvidence): Int? = row.volume ?: volumeParser.execute(row.rawLabel)
            val repaired = snapshot.mapNotNull { row ->
                val observation = row.evidence
                if (row.mappedCanonicalChapterId != null ||
                    observation.producerKind != ProducerKind.PROVIDER ||
                    observation.authority != ChapterEvidenceAuthority.PROVIDER_PROVISIONAL ||
                    !current(observation) || !volumeConsistent(observation)
                ) {
                    return@mapNotNull null
                }
                val parsed = parseCache.parse(observation)
                // Do not invent a semantic release or downgrade an exact v2
                // chapter. Legacy positive ordinal mapping requires a unique
                // existing, independently supported canonical identity.
                if (parsed.identity.type != CanonicalChapterType.REGULAR ||
                    (parsed.identity.baseNumber ?: 0) <= 0
                ) {
                    return@mapNotNull null
                }
                val candidates = chapters[parsed.identity].orEmpty()
                val explicitVolume = attestedVolume(observation)
                // A raw explicit volume marker can attest the same edition
                // even when the structured source field is absent. Never
                // break an unqualified tie or treat a sole different volume
                // as equivalent. The raw observation remains unchanged.
                if (candidates.size > 1 && explicitVolume == null) return@mapNotNull null
                val resolved = CanonicalChapterCandidateResolver.resolve(
                    candidates = candidates,
                    observedVolume = explicitVolume,
                ) as? CanonicalChapterCandidateResolution.UniqueMatch ?: return@mapNotNull null
                val chapter = resolved.chapter
                if (chapter.confirmation == CanonicalChapterConfirmation.CONFLICTED ||
                    chapter.numberingKind != null || chapter.volume != explicitVolume ||
                    !isReliableSupportFor(observation, chapter, candidates.size > 1, parseCache, explicitVolume)
                ) {
                    return@mapNotNull null
                }
                val supporters = mappedSupport[chapter.id].orEmpty().map { it.evidence }.filter { support ->
                    val supportVolume = attestedVolume(support)
                    support.producerId != observation.producerId &&
                        current(support) && volumeConsistent(support) && supportVolume == chapter.volume &&
                        isReliableSupportFor(support, chapter, candidates.size > 1, parseCache, supportVolume)
                }
                if (supporters.isEmpty()) return@mapNotNull null
                row.copy(mappedCanonicalChapterId = chapter.id) to supporters
            }
            if (repaired.isEmpty()) return@withTransaction 0
            // Recheck the collection permits before committing a repair. A
            // concurrent bibliographic/provider revocation must not resurrect
            // any old mapping. Read-side authorization remains authoritative.
            val stillCurrent = currentRefs().mapTo(hashSetOf()) { it.evidenceProducerId() }
            val authorized = repaired.mapNotNull { (row, supporters) ->
                row.takeIf {
                    it.evidence.producerId in stillCurrent && supporters.any { support ->
                        support.producerKind != ProducerKind.PROVIDER || support.producerId in stillCurrent
                    }
                }
            }
            if (authorized.isEmpty()) return@withTransaction 0
            val writes = evidenceRepository.upsertResolvedBatch(authorized)
            requireProviderCollectionIdentityCurrent(canonicalTitleId)
            diagnostics.recordIfEnabled(
                canonicalTitleId,
                ChapterInventoryDiagnosticEvent(
                    stage = ChapterInventoryDiagnosticStage.RECONCILIATION,
                    outcome = ChapterInventoryDiagnosticOutcome.SUCCESS,
                    received = authorized.size,
                    accepted = writes.size,
                    reasons = mapOf(ChapterInventoryDiagnosticReason.CACHE_SNAPSHOT to writes.size),
                ),
            )
            writes.size
        }
    }

    /**
     * Verify a fresh source's additive rows after reconciliation, without
     * detaching older rows or setting an editorial replacement watermark.
     * A newer or incomplete generation must not receive a technical receipt.
     */
    internal suspend fun verifyTechnicalInventoryReceipts(
        canonicalTitleId: String,
        progress: List<ProviderProvisionalCursorProgress>,
        evidence: List<ChapterEvidence>,
    ): Set<ProviderProvisionalCursorProgress> {
        val candidates = progress.filter { it.technicalInventory != null }
        if (candidates.isEmpty()) return emptySet()
        return mutationGate.withLock {
            evidenceRepository.withTransaction {
                requireProviderCollectionIdentityCurrent(canonicalTitleId)
                val persisted = evidenceRepository.getByCanonicalTitleId(canonicalTitleId).map { it.evidence }
                val byProducer = persisted.groupBy(ChapterEvidence::producerId)
                val expectedByProducer = evidence.groupBy(ChapterEvidence::producerId)
                candidates.filterTo(linkedSetOf()) { advance ->
                    val producer = advance.ref.evidenceProducerId()
                    verifiesFreshTechnicalInventory(
                        canonicalTitleId,
                        advance,
                        expectedByProducer[producer].orEmpty(),
                        byProducer[producer].orEmpty(),
                    )
                }
            }
        }
    }

    /**
     * Reconciles one complete native Provider chapter inventory.
     *
     * Evidence that belonged to the same exact Provider binding but disappeared from a newer
     * complete snapshot is detached from canonical chapters rather than deleted. Historical
     * observations remain available for audit/recovery, while stale Provider reading options stop
     * being offered. A delayed older snapshot may never detach evidence observed by a newer one.
     */
    suspend fun executeProviderSnapshot(
        canonicalTitleId: String,
        producerId: String,
        snapshotObservedAt: Long,
        evidence: List<ChapterEvidence>,
    ) {
        executeProviderSnapshotAndReport(canonicalTitleId, producerId, snapshotObservedAt, evidence)
    }

    internal suspend fun executeProviderSnapshotAndReport(
        canonicalTitleId: String,
        producerId: String,
        snapshotObservedAt: Long,
        evidence: List<ChapterEvidence>,
    ): ProviderInventoryReconciliation? =
        reconcileProviderInventory(canonicalTitleId, producerId, snapshotObservedAt, evidence, null)

    /**
     * Restore the previously committed prefix from the exact native generation.
     * Returns null without detachment when a durable row is missing or a newer
     * inventory superseded it. The caller may retain the suffix additively.
     */
    suspend fun executeResumedProviderSnapshot(
        checkpoint: ProviderProvisionalCursorCheckpoint,
        evidence: List<ChapterEvidence>,
    ): List<ChapterEvidence>? = executeResumedProviderSnapshotAndReport(checkpoint, evidence)?.evidence

    internal suspend fun executeResumedProviderSnapshotAndReport(
        checkpoint: ProviderProvisionalCursorCheckpoint,
        evidence: List<ChapterEvidence>,
    ): ProviderInventoryReconciliation? {
        val prefix = checkpoint.nativePrefix ?: return null
        if (!MangaAllNativeChapterCoverage.supports(checkpoint.providerVersionCode, checkpoint.ref) ||
            !prefix.matches(checkpoint.ref, checkpoint.nextCursor) ||
            evidence.isEmpty() ||
            evidence.any {
                !MangaAllReadingIdentity.accepts(
                    checkpoint.ref,
                    it.externalChapterKey.orEmpty(),
                    it.providerMetadata?.language,
                )
            }
        ) {
            return null
        }
        return reconcileProviderInventory(
            checkpoint.canonicalTitleId,
            checkpoint.ref.evidenceProducerId(),
            prefix.observedAt,
            evidence,
            checkpoint,
        )
    }

    private suspend fun reconcileProviderInventory(
        canonicalTitleId: String,
        producerId: String,
        snapshotObservedAt: Long,
        evidence: List<ChapterEvidence>,
        checkpoint: ProviderProvisionalCursorCheckpoint?,
    ): ProviderInventoryReconciliation? {
        require(canonicalTitleId.isNotBlank()) { "Canonical title id is required" }
        require(producerId.isNotBlank()) { "Provider evidence producer id is required" }
        require(snapshotObservedAt >= 0L) { "Provider snapshot timestamp must not be negative" }
        require(
            evidence.all { observation ->
                observation.canonicalTitleId == canonicalTitleId &&
                    observation.producerKind == ProducerKind.PROVIDER &&
                    observation.producerId == producerId &&
                    observation.authority == ChapterEvidenceAuthority.PROVIDER_PROVISIONAL &&
                    !observation.externalChapterKey.isNullOrBlank() &&
                    observation.observedAt == snapshotObservedAt
            },
        ) {
            "Provider snapshot evidence must belong to one exact Provider binding and timestamp"
        }

        val prefixKeys = checkpoint?.nativePrefix?.chapterKeys.orEmpty()
        val retainedExternalKeys = prefixKeys + evidence.map { requireNotNull(it.externalChapterKey) }
        require(retainedExternalKeys.distinct().size == retainedExternalKeys.size) {
            "Provider snapshot contains duplicate external chapter keys"
        }
        val retainedKeySet = retainedExternalKeys.toHashSet()

        return mutationGate.withLock {
            evidenceRepository.withTransaction {
                requireProviderCollectionIdentityCurrent(canonicalTitleId)
                val inventoryWatermarks = evidenceRepository.providerInventoryWatermarks(canonicalTitleId)
                val watermark = inventoryWatermarks[producerId]
                if (watermark != null && watermark >= snapshotObservedAt) return@withTransaction null
                // A newer additive page is also evidence of a newer generation, even
                // before that generation has committed its complete inventory watermark.
                // Apply this check to fresh and resumed complete snapshots alike.
                val evidenceSnapshot = evidenceRepository.getByCanonicalTitleId(canonicalTitleId)
                val sourceRows = evidenceSnapshot.filter {
                    it.evidence.producerKind == ProducerKind.PROVIDER &&
                        it.evidence.producerId == producerId
                }
                if (sourceRows.any { persisted ->
                        val observation = persisted.evidence
                        observation.observedAt > snapshotObservedAt ||
                            (
                                observation.observedAt == snapshotObservedAt &&
                                    observation.externalChapterKey !in retainedKeySet
                                )
                    }
                ) {
                    // Equal timestamps do not order two different inventories. A
                    // complete claim must also account for every already stored row
                    // of this generation, including a previously accepted prefix.
                    return@withTransaction null
                }
                val byKey = sourceRows.associateBy { it.evidence.externalChapterKey }
                if (evidence.any { incoming ->
                        val prior = byKey[incoming.externalChapterKey]?.evidence
                        prior != null &&
                            prior.observedAt == snapshotObservedAt &&
                            incoming.copy(id = prior.id) != prior
                    }
                ) {
                    return@withTransaction null
                }
                val restored = if (checkpoint == null) {
                    emptyList()
                } else {
                    val prefix = mutableListOf<ChapterEvidence>()
                    for (key in prefixKeys) {
                        val row = byKey[key]?.evidence ?: return@withTransaction null
                        if (row.observedAt != snapshotObservedAt ||
                            row.authority != ChapterEvidenceAuthority.PROVIDER_PROVISIONAL ||
                            !MangaAllReadingIdentity.accepts(checkpoint.ref, key, row.providerMetadata?.language)
                        ) {
                            return@withTransaction null
                        }
                        prefix += row
                    }
                    prefix
                }
                val reconciliation = if (evidence.isNotEmpty()) {
                    reconcileUncontended(
                        canonicalTitleId = canonicalTitleId,
                        evidence = evidence,
                        initialEvidenceSnapshot = evidenceSnapshot,
                        initialProviderWatermarks = inventoryWatermarks,
                    )
                } else {
                    null
                }
                val writes = reconciliation?.writes.orEmpty()
                // The reconciler returns its post-write snapshot, including any
                // safe legacy consolidation and the newly persisted evidence.
                // Reuse it for detachment instead of issuing another full-title query.
                val persistedSnapshot = reconciliation?.snapshot ?: evidenceSnapshot

                val detached = persistedSnapshot.asSequence()
                    .filter { persisted ->
                        val observation = persisted.evidence
                        observation.producerKind == ProducerKind.PROVIDER &&
                            observation.producerId == producerId &&
                            persisted.mappedCanonicalChapterId != null &&
                            observation.observedAt < snapshotObservedAt &&
                            observation.externalChapterKey !in retainedKeySet
                    }
                    .map { persisted ->
                        persisted.copy(mappedCanonicalChapterId = null)
                    }
                    .toList()

                if (detached.isNotEmpty()) {
                    evidenceRepository.upsertResolvedBatch(detached)
                }
                evidenceRepository.markProviderInventoryComplete(canonicalTitleId, producerId, snapshotObservedAt)
                requireProviderCollectionIdentityCurrent(canonicalTitleId)
                ProviderInventoryReconciliation(restored + evidence, writes, detached)
            }
        }
    }

    /**
     * Runs an optional operational projection after the canonical/evidence writes
     * but before the same persistence transaction commits. A projection failure
     * rolls back all three kinds of rows. The projection may only use the
     * persisted result, never infer a chapter ID from a raw source label.
     */
    suspend fun <T> executeAndProject(
        canonicalTitleId: String,
        evidence: List<ChapterEvidence>,
        project: suspend (List<PersistedChapterEvidence>) -> T,
    ): T {
        require(canonicalTitleId.isNotBlank()) { "Canonical title id is required" }
        require(evidence.all { it.canonicalTitleId == canonicalTitleId }) {
            "All chapter evidence must belong to canonical title $canonicalTitleId"
        }
        if (evidence.isEmpty()) {
            diagnostics.recordIfEnabled(
                canonicalTitleId,
                ChapterInventoryDiagnosticEvent(
                    stage = ChapterInventoryDiagnosticStage.RECONCILIATION,
                    outcome = ChapterInventoryDiagnosticOutcome.EMPTY,
                    received = 0,
                    accepted = 0,
                    provisional = 0,
                    discarded = 0,
                ),
            )
            return mutationGate.withLock {
                evidenceRepository.withTransaction {
                    project(emptyList())
                }
            }
        }
        return mutationGate.withLock {
            evidenceRepository.withTransaction {
                requireProviderCollectionIdentityCurrent(canonicalTitleId)
                val reconciliation = reconcileUncontended(canonicalTitleId, evidence)
                val projected = project(reconciliation.writes)
                requireProviderCollectionIdentityCurrent(canonicalTitleId)
                projected
            }
        }
    }

    private suspend fun consolidateExactLegacyDuplicates(
        canonicalTitleId: String,
        chapters: List<CanonicalChapter>,
        persistedEvidence: List<PersistedChapterEvidence>,
    ): Boolean {
        val supportCountByChapter = persistedEvidence
            .mapNotNull(PersistedChapterEvidence::mappedCanonicalChapterId)
            .groupingBy { it }
            .eachCount()
        val groups = chapters
            .filter {
                it.type == tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapterType.REGULAR &&
                    it.identity.isNumbered
            }
            .groupBy { it.identity to it.volume }
            .values
            .filter { group ->
                group.size > 1 && group.any { supportCountByChapter.getOrDefault(it.id, 0) > 0 }
            }

        var changed = false
        groups.forEach { duplicateGroup ->
            val ordered = duplicateGroup.sortedWith(
                compareByDescending<CanonicalChapter> { supportCountByChapter.getOrDefault(it.id, 0) }
                    .thenByDescending { it.confirmation == CanonicalChapterConfirmation.CONFIRMED }
                    .thenBy { it.createdAt }
                    .thenBy { it.id },
            )
            var preferred = ordered.first()
            ordered.drop(1).forEach { candidate ->
                val forward = canonicalChapterRepository.consolidateExactDuplicateIfSafe(
                    canonicalTitleId = canonicalTitleId,
                    preferredChapterId = preferred.id,
                    duplicateChapterId = candidate.id,
                )
                if (forward) {
                    changed = true
                } else {
                    val reverse = canonicalChapterRepository.consolidateExactDuplicateIfSafe(
                        canonicalTitleId = canonicalTitleId,
                        preferredChapterId = candidate.id,
                        duplicateChapterId = preferred.id,
                    )
                    if (reverse) {
                        preferred = candidate
                        changed = true
                    }
                }
            }
        }
        return changed
    }

    private suspend fun reconcileUncontended(
        canonicalTitleId: String,
        evidence: List<ChapterEvidence>,
        initialEvidenceSnapshot: List<PersistedChapterEvidence>? = null,
        initialProviderWatermarks: Map<String, Long>? = null,
    ): ChapterEvidenceReconciliationResult {
        var chapterSnapshot = canonicalChapterRepository.getByCanonicalTitleId(canonicalTitleId)
        var evidenceSnapshot = initialEvidenceSnapshot ?: evidenceRepository.getByCanonicalTitleId(canonicalTitleId)
        val consolidated = consolidateExactLegacyDuplicates(
            canonicalTitleId = canonicalTitleId,
            chapters = chapterSnapshot,
            persistedEvidence = evidenceSnapshot,
        )
        if (consolidated) {
            chapterSnapshot = canonicalChapterRepository.getByCanonicalTitleId(canonicalTitleId)
            evidenceSnapshot = evidenceRepository.getByCanonicalTitleId(canonicalTitleId)
        }
        val chapters = chapterSnapshot.associateByTo(linkedMapOf(), CanonicalChapter::id)
        val persistedEvidence = evidenceSnapshot
            .associateBy { it.evidence.id }
            .toMutableMap()
        val persistedEvidenceByExternalKey = persistedEvidence.values
            .mapNotNull { persisted ->
                persisted.evidence.externalChapterKey?.let { externalKey ->
                    EvidenceExternalKey(
                        producerKind = persisted.evidence.producerKind,
                        producerId = persisted.evidence.producerId,
                        externalChapterKey = externalKey,
                    ) to persisted
                }
            }
            .toMap()
            .toMutableMap()
        val reconciliationIndex = ChapterEvidenceReconciliationIndex(persistedEvidence.values)
        val parseCache = ChapterEvidenceParseCache { rawLabel, rawNumber ->
            parser.execute(rawLabel, rawNumber)
        }
        val chaptersByIdentity = linkedMapOf<CanonicalChapterIdentity, MutableList<CanonicalChapter>>()
        chapters.values.forEach { chapter ->
            if (chapter.identity.isSpecific) {
                chaptersByIdentity.getOrPut(chapter.identity) { mutableListOf() }.add(chapter)
            }
        }
        val chapterUpserts = linkedMapOf<String, CanonicalChapter>()
        val evidenceUpserts = mutableListOf<PersistedChapterEvidence>()

        fun indexChapter(chapter: CanonicalChapter) {
            if (!chapter.identity.isSpecific) return
            val candidates = chaptersByIdentity.getOrPut(chapter.identity) { mutableListOf() }
            val index = candidates.indexOfFirst { it.id == chapter.id }
            if (index < 0) {
                candidates += chapter
            } else {
                candidates[index] = chapter
            }
        }

        fun stageEvidence(observation: ChapterEvidence, mappedCanonicalChapterId: String?) {
            val externalKey = observation.externalChapterKey?.let {
                EvidenceExternalKey(observation.producerKind, observation.producerId, it)
            }
            val existing = externalKey?.let(persistedEvidenceByExternalKey::get)
                ?: persistedEvidence[observation.id]
            // Two in-flight provider refreshes can complete out of order even
            // though their writes share the chapter mutation gate. A delayed
            // response may never overwrite a newer persisted observation.
            val previousObservation = existing?.evidence
            if (previousObservation != null) {
                require(observation.observedAt >= previousObservation.observedAt) {
                    "Stale chapter evidence cannot replace a newer observation"
                }
                // Add-on source inventories carry the provider fetch-start timestamp.
                // Equal starts do not establish ordering, so only exact replays are safe.
                // Editorial Integration evidence can use caller timestamps and is not
                // subject to this source-inventory rule.
                val hasStableProviderSourceIdentity =
                    observation.isStableReadingProviderObservation() &&
                        !observation.externalChapterKey.isNullOrBlank()
                if (hasStableProviderSourceIdentity) {
                    require(
                        observation.observedAt != previousObservation.observedAt ||
                            observation.copy(id = previousObservation.id) == previousObservation,
                    ) { "Conflicting reading-provider evidence shares the same provider fetch timestamp" }
                }
            }
            val stableId = existing?.evidence?.id ?: observation.id
            existing?.evidence?.externalChapterKey?.let { previousExternalKey ->
                if (previousExternalKey != observation.externalChapterKey) {
                    persistedEvidenceByExternalKey.remove(
                        EvidenceExternalKey(
                            existing.evidence.producerKind,
                            existing.evidence.producerId,
                            previousExternalKey,
                        ),
                    )
                }
            }
            val persisted = PersistedChapterEvidence(
                evidence = observation.copy(id = stableId),
                mappedCanonicalChapterId = mappedCanonicalChapterId,
                rawMetadata = existing?.rawMetadata ?: byteArrayOf(),
            )
            reconciliationIndex.replace(previous = existing, current = persisted)
            persistedEvidence[stableId] = persisted
            if (externalKey != null) persistedEvidenceByExternalKey[externalKey] = persisted
            evidenceUpserts += persisted
        }

        val initialChapterCount = chapters.size
        val reasonCounts = mutableMapOf<ChapterInventoryDiagnosticReason, Int>()
        val diagnosticLabels = mutableListOf<String>()
        var acceptedCount = 0
        var provisionalCount = 0
        var discardedCount = 0
        val providerWatermarks = if (evidence.any { it.producerKind == ProducerKind.PROVIDER }) {
            // Reuse the validation read under the same mutation gate and transaction.
            // After legacy consolidation, read again rather than assume its state is unchanged.
            initialProviderWatermarks?.takeUnless { consolidated }
                ?: evidenceRepository.providerInventoryWatermarks(canonicalTitleId)
        } else {
            emptyMap()
        }

        for (observation in evidence) {
            val watermark = providerWatermarks[observation.producerId]
            if (observation.producerKind == ProducerKind.PROVIDER &&
                watermark != null && observation.observedAt <= watermark
            ) {
                discardedCount++
                reasonCounts.increment(ChapterInventoryDiagnosticReason.IDENTITY_MISMATCH)
                continue
            }
            if (
                isSupersededSameProducerObservation(
                    observation = observation,
                    persistedEvidence = persistedEvidence,
                    persistedEvidenceByExternalKey = persistedEvidenceByExternalKey,
                )
            ) {
                discardedCount++
                reasonCounts.increment(ChapterInventoryDiagnosticReason.IDENTITY_MISMATCH)
                continue
            }

            val parsed = try {
                parseCache.parse(observation)
            } catch (error: Throwable) {
                diagnostics.recordIfEnabled(
                    canonicalTitleId,
                    ChapterInventoryDiagnosticEvent(
                        stage = ChapterInventoryDiagnosticStage.RECONCILIATION,
                        outcome = ChapterInventoryDiagnosticOutcome.EXTENSION_ERROR,
                        received = evidence.size,
                        accepted = acceptedCount,
                        provisional = provisionalCount,
                        discarded = discardedCount,
                        reasons = mapOf(ChapterInventoryDiagnosticReason.PARSER_ERROR to 1),
                    ),
                )
                throw error
            }
            ChapterInventoryDiagnosticLabels.fromIdentity(parsed.identity)?.let(diagnosticLabels::add)
            val numericHintConflicts = hasConflictingIntegerChapterHint(parsed, observation.rawNumber)
            val unsafeProvisionalEvidence = observation.isProvisionalReadingEvidence() &&
                isUnsafeProvisionalChapterEvidence(
                    parsed,
                    observation.canonicalParsingLabel(),
                    observation.rawNumber,
                    observation.volume,
                )
            val identityEvidenceUnsafe = numericHintConflicts || unsafeProvisionalEvidence
            val parsedIdentityIsReliable = observation.confidence >= RELIABLE_CONFIDENCE &&
                parsed.confidence >= RELIABLE_CONFIDENCE &&
                parsed.identity.isSpecific &&
                !identityEvidenceUnsafe
            if (identityEvidenceUnsafe) {
                reasonCounts.increment(ChapterInventoryDiagnosticReason.IDENTITY_MISMATCH)
            }

            if (
                observation.producerKind == ProducerKind.ADDON &&
                isSupersededCrossProducerObservation(
                    observation = observation,
                    parsedIdentityIsReliable = parsedIdentityIsReliable,
                    parsedIdentity = parsed.identity,
                    currentChapters = chapters,
                    candidates = observation.externalChapterKey
                        ?.let(reconciliationIndex::externalKeyCandidates)
                        .orEmpty(),
                )
            ) {
                // The fetch began before newer evidence was recorded for this exact
                // Mihon source/chapter key. Do not persist a stale cross-producer row
                // or let its label create a second canonical identity.
                discardedCount++
                reasonCounts.increment(ChapterInventoryDiagnosticReason.IDENTITY_MISMATCH)
                continue
            }

            if (
                observation.isProvisionalReadingEvidence() &&
                !parsedIdentityIsReliable
            ) {
                provisionalCount++
                if (!identityEvidenceUnsafe) {
                    reasonCounts.increment(ChapterInventoryDiagnosticReason.LOW_CONFIDENCE)
                }
                stageEvidence(observation, mappedCanonicalChapterId = null)
                continue
            }

            val externalEvidence = observation.externalChapterKey?.let { externalKey ->
                persistedEvidenceByExternalKey[
                    EvidenceExternalKey(observation.producerKind, observation.producerId, externalKey),
                ]
            }
            val previousCrossProducerEvidence = crossProducerMappedEvidence(
                observation = observation,
                candidates = observation.externalChapterKey
                    ?.let(reconciliationIndex::externalKeyCandidates)
                    .orEmpty(),
            )
            val previousCrossProducerMappedChapterId = previousCrossProducerEvidence?.mappedCanonicalChapterId
            val previousCrossProducerMappedChapter = previousCrossProducerMappedChapterId?.let { chapterId ->
                (chapters[chapterId] ?: canonicalChapterRepository.getById(chapterId))?.also { chapter ->
                    require(chapter.canonicalTitleId == canonicalTitleId) {
                        "Cross-producer evidence mapping points to chapter from another canonical title"
                    }
                }
            }
            val previousEvidence =
                externalEvidence ?: persistedEvidence[observation.id] ?: previousCrossProducerEvidence
            val mappedChapterId = previousEvidence?.mappedCanonicalChapterId
            val mappedChapter = if (mappedChapterId != null) {
                (chapters[mappedChapterId] ?: canonicalChapterRepository.getById(mappedChapterId))?.also { chapter ->
                    require(chapter.canonicalTitleId == canonicalTitleId) {
                        "Evidence mapping points to chapter from another canonical title"
                    }
                }
            } else {
                null
            }

            val mappedVolumeConflicts = mappedChapter != null &&
                mappedChapter.volume != null &&
                observation.volume != null &&
                mappedChapter.volume != observation.volume
            val mappedIdentityConflicts = mappedChapter != null &&
                parsedIdentityIsReliable &&
                mappedChapter.identity.isSpecific &&
                (mappedChapter.identity != parsed.identity || mappedVolumeConflicts)
            if (mappedIdentityConflicts) {
                reasonCounts.increment(ChapterInventoryDiagnosticReason.IDENTITY_MISMATCH)
            }

            if (mappedIdentityConflicts && mappedChapter?.numberingKind != null) {
                // The active v1 parser cannot prove or replace a previously stored
                // exact v2 identity. A new label on the same stable source key
                // must not fork that chapter, downgrade it or re-home its source
                // mapping to a sibling legacy row with the same integer part.
                // Retain the raw evidence for an explicit future v2 review.
                provisionalCount++
                stageEvidence(observation, mappedCanonicalChapterId = null)
                continue
            }

            // Unnumbered semantic types (Extra, Prologue, One-shot, etc.) do not
            // identify an individual release across source keys. Reuse a stable
            // external-key mapping instead of merging every release of one type.
            val identityCandidates = if (parsed.identity.isNumbered) {
                chaptersByIdentity[parsed.identity].orEmpty()
            } else {
                emptyList()
            }
            val legacyUnqualifiedMergeTarget = if (
                parsedIdentityIsReliable &&
                observation.producerKind == ProducerKind.ADDON &&
                observation.authority == ChapterEvidenceAuthority.ADDON_PROVISIONAL &&
                observation.volume == null &&
                mappedChapter != null &&
                mappedChapter.volume == null
            ) {
                identityCandidates
                    .filter { it.id != mappedChapter.id }
                    .singleOrNull()
                    ?.takeIf { it.volume != null }
            } else {
                null
            }
            val candidateResolution = if (parsedIdentityIsReliable) {
                CanonicalChapterCandidateResolver.resolve(
                    candidates = identityCandidates,
                    observedVolume = observation.volume,
                    hasExplicitVolumePrefix = observation.volume == null &&
                        volumeParser.hasExplicitVolumePrefix(observation.rawLabel),
                    allowUnqualifiedCandidateCreation =
                    observation.isProvisionalReadingEvidence(),
                )
            } else {
                CanonicalChapterCandidateResolution.NoMatch
            }
            val ambiguousIdentity = candidateResolution == CanonicalChapterCandidateResolution.Ambiguous &&
                (mappedChapter == null || mappedIdentityConflicts)
            val reusableByIdentity = if (
                parsedIdentityIsReliable &&
                (mappedChapter == null || mappedIdentityConflicts) &&
                !ambiguousIdentity
            ) {
                (candidateResolution as? CanonicalChapterCandidateResolution.UniqueMatch)?.chapter
            } else {
                null
            }

            val mappedChapterHasVolumeVariants = mappedChapter != null &&
                chaptersByIdentity[mappedChapter.identity]
                    .orEmpty()
                    .map(CanonicalChapter::volume)
                    .distinct()
                    .size > 1
            val hasIndependentMappedSupport = mappedChapter != null &&
                mappedIdentityConflicts &&
                reconciliationIndex.mappedChapterCandidates(mappedChapter.id).any { support ->
                    support.evidence.id != previousEvidence?.evidence?.id &&
                        isReliableSupportFor(
                            evidence = support.evidence,
                            chapter = mappedChapter,
                            volumeIsAmbiguous = mappedChapterHasVolumeVariants,
                            parseCache = parseCache,
                        )
                }

            if (mappedIdentityConflicts && mappedChapter != null && !hasIndependentMappedSupport) {
                val conflicted = mappedChapter.copy(
                    confirmation = CanonicalChapterConfirmation.CONFLICTED,
                    updatedAt = clock(),
                )
                chapters[conflicted.id] = conflicted
                indexChapter(conflicted)
                chapterUpserts[conflicted.id] = conflicted
            }

            val conflictsWithOlderCrossProducerMapping = previousCrossProducerEvidence != null &&
                observation.observedAt > previousCrossProducerEvidence.evidence.observedAt &&
                previousCrossProducerMappedChapter != null &&
                parsedIdentityIsReliable &&
                previousCrossProducerMappedChapter.identity.isSpecific &&
                (
                    previousCrossProducerMappedChapter.identity != parsed.identity ||
                        (
                            previousCrossProducerMappedChapter.volume != null && observation.volume != null &&
                                previousCrossProducerMappedChapter.volume != observation.volume
                            )
                    )
            if (conflictsWithOlderCrossProducerMapping) {
                // A newer observation from the other Add-on path can disagree with
                // the label attached to this source key. Keep the mapped identity
                // and its user state intact until the conflict is resolved; retain
                // the newer evidence without forking a second readable chapter.
                provisionalCount++
                stageEvidence(observation, mappedCanonicalChapterId = null)
                continue
            }

            if (ambiguousIdentity) {
                provisionalCount++
                reasonCounts.increment(ChapterInventoryDiagnosticReason.IDENTITY_MISMATCH)
                stageEvidence(observation, mappedCanonicalChapterId = null)
                continue
            }

            // A reliable observation whose stable external key changed semantic
            // identity is re-homed to the correct logical chapter. The old
            // canonical row/user state is preserved; only the provider evidence
            // moves, preventing chapter 4 from ever resolving to chapter 126.
            val selected = when {
                legacyUnqualifiedMergeTarget != null -> legacyUnqualifiedMergeTarget
                mappedIdentityConflicts -> reusableByIdentity ?: newChapter(
                    canonicalTitleId = canonicalTitleId,
                    observation = observation,
                    parsedIdentity = parsed.identity,
                    displayNumber = parsed.displayNumber.ifBlank { observation.rawLabel.trim() },
                    parsedConfidence = parsed.confidence,
                )
                mappedChapter != null -> mappedChapter
                reusableByIdentity != null -> reusableByIdentity
                else -> newChapter(
                    canonicalTitleId = canonicalTitleId,
                    observation = observation,
                    parsedIdentity = parsed.identity,
                    displayNumber = parsed.displayNumber.ifBlank { observation.rawLabel.trim() },
                    parsedConfidence = parsed.confidence,
                )
            }

            val reconciled = selected.copy(
                volume = selected.volume ?: observation.volume,
                title = selected.title ?: observation.title,
                confidence = if (parsedIdentityIsReliable) {
                    maxOf(selected.confidence, minOf(observation.confidence, parsed.confidence))
                } else {
                    selected.confidence
                },
                confirmation = resolveConfirmation(
                    current = selected.confirmation,
                    authority = observation.authority,
                ),
                updatedAt = if (selected.id in chapters) clock() else selected.updatedAt,
            )

            chapters[reconciled.id] = reconciled
            indexChapter(reconciled)
            chapterUpserts[reconciled.id] = reconciled

            stageEvidence(observation, mappedCanonicalChapterId = reconciled.id)
            acceptedCount++
            reasonCounts.increment(ChapterInventoryDiagnosticReason.PERSISTED_MAPPED)
        }

        canonicalChapterRepository.upsertBatch(chapterUpserts.values.toList(), emptyList())
        val persistedWrites = evidenceRepository.upsertResolvedBatch(evidenceUpserts)
        persistedWrites.forEach { persisted ->
            persistedEvidence[persisted.evidence.id] = persisted
        }

        val normalizedLabels = ChapterInventoryDiagnosticLabels.boundariesAndGaps(diagnosticLabels)
        val reconciliationOutcome = when {
            provisionalCount > 0 && acceptedCount == 0 -> ChapterInventoryDiagnosticOutcome.LOW_CONFIDENCE
            provisionalCount > 0 || discardedCount > 0 -> ChapterInventoryDiagnosticOutcome.PARTIAL
            else -> ChapterInventoryDiagnosticOutcome.SUCCESS
        }
        diagnostics.recordIfEnabled(
            canonicalTitleId,
            ChapterInventoryDiagnosticEvent(
                stage = ChapterInventoryDiagnosticStage.RECONCILIATION,
                outcome = reconciliationOutcome,
                received = evidence.size,
                accepted = acceptedCount,
                provisional = provisionalCount,
                discarded = discardedCount,
                labels = normalizedLabels.first,
                gaps = normalizedLabels.second,
                reasons = reasonCounts.toMap(),
            ),
        )

        val persistedMapped = persistedEvidence.values.count { it.mappedCanonicalChapterId != null }
        val persistedUnmapped = persistedEvidence.size - persistedMapped
        diagnostics.recordIfEnabled(
            canonicalTitleId,
            ChapterInventoryDiagnosticEvent(
                stage = ChapterInventoryDiagnosticStage.PERSISTENCE,
                outcome = if (persistedUnmapped > 0) {
                    ChapterInventoryDiagnosticOutcome.PARTIAL
                } else {
                    ChapterInventoryDiagnosticOutcome.SUCCESS
                },
                received = initialChapterCount,
                accepted = chapters.size,
                provisional = chapters.values.count {
                    it.confirmation == CanonicalChapterConfirmation.PROVISIONAL
                },
                discarded = 0,
                reasons = buildMap {
                    put(ChapterInventoryDiagnosticReason.PERSISTED_MAPPED, persistedMapped)
                    put(ChapterInventoryDiagnosticReason.PERSISTED_UNMAPPED, persistedUnmapped)
                    put(ChapterInventoryDiagnosticReason.CACHE_SNAPSHOT, initialChapterCount)
                    put(ChapterInventoryDiagnosticReason.REFRESHED_SNAPSHOT, chapters.size)
                },
            ),
        )
        return ChapterEvidenceReconciliationResult(
            writes = persistedWrites,
            snapshot = persistedEvidence.values.toList(),
        )
    }

    private fun MutableMap<ChapterInventoryDiagnosticReason, Int>.increment(
        reason: ChapterInventoryDiagnosticReason,
    ) {
        this[reason] = (this[reason] ?: 0) + 1
    }

    private fun isReliableSupportFor(
        evidence: ChapterEvidence,
        chapter: CanonicalChapter,
        volumeIsAmbiguous: Boolean,
        parseCache: ChapterEvidenceParseCache,
        observedVolume: Int? = evidence.volume,
    ): Boolean {
        val parsed = parseCache.parse(evidence)
        val unsafeSourceEvidence = evidence.isProvisionalReadingEvidence() &&
            isUnsafeProvisionalChapterEvidence(
                parsed,
                evidence.canonicalParsingLabel(),
                evidence.rawNumber,
                observedVolume,
            )
        return evidence.confidence >= RELIABLE_CONFIDENCE &&
            parsed.confidence >= RELIABLE_CONFIDENCE &&
            parsed.identity.isSpecific &&
            !hasConflictingIntegerChapterHint(parsed, evidence.rawNumber) &&
            !unsafeSourceEvidence &&
            parsed.identity == chapter.identity &&
            when {
                observedVolume == null -> !volumeIsAmbiguous
                chapter.volume == null -> true
                else -> observedVolume == chapter.volume
            }
    }

    private fun isSupersededSameProducerObservation(
        observation: ChapterEvidence,
        persistedEvidence: Map<String, PersistedChapterEvidence>,
        persistedEvidenceByExternalKey: Map<EvidenceExternalKey, PersistedChapterEvidence>,
    ): Boolean {
        if (
            !observation.isStableReadingProviderObservation() ||
            observation.externalChapterKey.isNullOrBlank()
        ) {
            return false
        }
        val externalKey = EvidenceExternalKey(
            observation.producerKind,
            observation.producerId,
            observation.externalChapterKey,
        )
        val previous = persistedEvidenceByExternalKey[externalKey]
            ?: persistedEvidence[observation.id]
            ?: return false
        if (observation.observedAt < previous.evidence.observedAt) return true
        if (observation.observedAt > previous.evidence.observedAt) return false

        // Equal provider fetch-start timestamps do not establish ordering. A byte-for-byte
        // replay is idempotent; contradictory data is stale/ambiguous and must not abort
        // unrelated provider evidence in the same refresh.
        return observation.copy(id = previous.evidence.id) != previous.evidence
    }

    private suspend fun isSupersededCrossProducerObservation(
        observation: ChapterEvidence,
        parsedIdentityIsReliable: Boolean,
        parsedIdentity: CanonicalChapterIdentity,
        currentChapters: Map<String, CanonicalChapter>,
        candidates: Collection<PersistedChapterEvidence>,
    ): Boolean {
        val externalKey = observation.externalChapterKey ?: return false
        val crossProducerCandidates = candidates.filter { persisted ->
            persisted.evidence.producerKind == ProducerKind.ADDON &&
                persisted.evidence.producerId != observation.producerId &&
                (
                    observation.producerId.startsWith(LEGACY_PRODUCER_PREFIX) ||
                        persisted.evidence.producerId.startsWith(LEGACY_PRODUCER_PREFIX)
                    ) &&
                persisted.evidence.externalChapterKey == externalKey
        }
        if (crossProducerCandidates.isEmpty()) return false
        val latestObservedAt = crossProducerCandidates.maxOf { it.evidence.observedAt }
        if (latestObservedAt < observation.observedAt) return false
        val latest = crossProducerCandidates.filter { it.evidence.observedAt == latestObservedAt }
        val selected = latest.first()
        if (latest.drop(1).any { !samePersistedObservation(selected, it) }) return true

        val mappedChapterId = selected.mappedCanonicalChapterId ?: return true
        val mappedChapter = currentChapters[mappedChapterId]
            ?: canonicalChapterRepository.getById(mappedChapterId)
            ?: error("Newer chapter evidence maps to missing chapter $mappedChapterId")
        require(mappedChapter.canonicalTitleId == observation.canonicalTitleId) {
            "Newer chapter evidence maps to a chapter from another canonical title"
        }

        val sameReliableIdentity = parsedIdentityIsReliable &&
            mappedChapter.identity.isSpecific &&
            parsedIdentity == mappedChapter.identity
        return !sameReliableIdentity || observation.volume != mappedChapter.volume
    }

    private fun crossProducerMappedEvidence(
        observation: ChapterEvidence,
        candidates: Collection<PersistedChapterEvidence>,
    ): PersistedChapterEvidence? {
        if (observation.producerKind != ProducerKind.ADDON) return null
        val externalKey = observation.externalChapterKey ?: return null
        val observationIsLegacy = observation.producerId.startsWith(LEGACY_PRODUCER_PREFIX)
        return candidates
            .filter { persisted ->
                persisted.evidence.producerKind == ProducerKind.ADDON &&
                    persisted.evidence.producerId != observation.producerId &&
                    persisted.evidence.producerId.startsWith(LEGACY_PRODUCER_PREFIX) != observationIsLegacy &&
                    persisted.evidence.externalChapterKey == externalKey &&
                    persisted.mappedCanonicalChapterId != null
            }
            .maxByOrNull { it.evidence.observedAt }
    }

    private fun samePersistedObservation(
        first: PersistedChapterEvidence,
        second: PersistedChapterEvidence,
    ): Boolean = first.evidence.copy(id = "") == second.evidence.copy(id = "") &&
        first.mappedCanonicalChapterId == second.mappedCanonicalChapterId &&
        first.rawMetadata.contentEquals(second.rawMetadata)

    private fun newChapter(
        canonicalTitleId: String,
        observation: ChapterEvidence,
        parsedIdentity: CanonicalChapterIdentity,
        displayNumber: String,
        parsedConfidence: Double,
    ): CanonicalChapter {
        val now = clock()
        return CanonicalChapter(
            id = idFactory(),
            canonicalTitleId = canonicalTitleId,
            displayNumber = displayNumber,
            volume = observation.volume,
            title = observation.title,
            type = parsedIdentity.type,
            baseNumber = parsedIdentity.baseNumber,
            part = parsedIdentity.part,
            alphaSuffix = parsedIdentity.alphaSuffix,
            confidence = minOf(observation.confidence, parsedConfidence),
            createdAt = now,
            updatedAt = now,
            confirmation = when (observation.authority) {
                ChapterEvidenceAuthority.EDITORIAL -> CanonicalChapterConfirmation.CONFIRMED
                ChapterEvidenceAuthority.ADDON_PROVISIONAL,
                ChapterEvidenceAuthority.PROVIDER_PROVISIONAL,
                -> CanonicalChapterConfirmation.PROVISIONAL
            },
        )
    }

    private fun resolveConfirmation(
        current: CanonicalChapterConfirmation,
        authority: ChapterEvidenceAuthority,
    ): CanonicalChapterConfirmation = when {
        current == CanonicalChapterConfirmation.CONFLICTED -> CanonicalChapterConfirmation.CONFLICTED
        authority == ChapterEvidenceAuthority.EDITORIAL -> CanonicalChapterConfirmation.CONFIRMED
        current == CanonicalChapterConfirmation.CONFIRMED -> CanonicalChapterConfirmation.CONFIRMED
        else -> CanonicalChapterConfirmation.PROVISIONAL
    }

    private fun ChapterEvidence.isStableReadingProviderObservation(): Boolean =
        producerKind == ProducerKind.ADDON || producerKind == ProducerKind.PROVIDER

    private fun ChapterEvidence.isProvisionalReadingEvidence(): Boolean = when (producerKind) {
        ProducerKind.ADDON -> authority == ChapterEvidenceAuthority.ADDON_PROVISIONAL
        ProducerKind.PROVIDER -> authority == ChapterEvidenceAuthority.PROVIDER_PROVISIONAL
        ProducerKind.INTEGRATION -> false
    }

    private companion object {
        const val LEGACY_PRODUCER_PREFIX = "mihon-legacy:"
        const val RELIABLE_CONFIDENCE = 0.95
    }

    private data class EvidenceExternalKey(
        val producerKind: ProducerKind,
        val producerId: String,
        val externalChapterKey: String,
    )
}

/** Closed, non-destructive readback proof; older historical observations are allowed. */
internal fun verifiesFreshTechnicalInventory(
    canonicalTitleId: String,
    advance: ProviderProvisionalCursorProgress,
    expected: List<ChapterEvidence>,
    persisted: List<ChapterEvidence>,
): Boolean {
    val receipt = advance.technicalInventory ?: return false
    val prefix = advance.terminalNativePrefix
    val priorKeys = prefix?.chapterKeys.orEmpty()
    val cursor = advance.expectedCursor
    if (advance.canonicalTitleId != canonicalTitleId ||
        advance.ref.providerId.value != "app.tsuzuki.mangaall" ||
        advance.nextCursor != null ||
        expected.size + priorKeys.size != receipt.chapterCount
    ) {
        return false
    }
    if (cursor != null) {
        if (prefix == null || !MangaAllNativeChapterCoverage.supports(advance.providerVersionCode, advance.ref) ||
            !prefix.matches(advance.ref, cursor) || prefix.observedAt != receipt.observedAt
        ) {
            return false
        }
    } else if (prefix != null) {
        return false
    }
    val producer = advance.ref.evidenceProducerId()
    fun validRow(row: ChapterEvidence): Boolean =
        row.canonicalTitleId == canonicalTitleId &&
            row.producerKind == ProducerKind.PROVIDER &&
            row.producerId == producer &&
            row.authority == ChapterEvidenceAuthority.PROVIDER_PROVISIONAL &&
            row.observedAt == receipt.observedAt &&
            MangaAllReadingIdentity.accepts(
                advance.ref,
                row.externalChapterKey.orEmpty(),
                row.providerMetadata?.language,
                advance.providerVersionCode,
            )

    if (expected.any { !validRow(it) } || persisted.any { it.observedAt > receipt.observedAt }) return false
    val expectedKeys = (priorKeys + expected.map { it.externalChapterKey }).toSet()
    if (expectedKeys.size != receipt.chapterCount) return false
    val generation = persisted.filter { it.observedAt == receipt.observedAt }
    if (generation.size != receipt.chapterCount || !generation.all(::validRow)) return false
    val persistedByKey = generation.associateBy { it.externalChapterKey }
    return persistedByKey.keys == expectedKeys &&
        expected.all { incoming ->
            val stored = persistedByKey[incoming.externalChapterKey] ?: return@all false
            incoming.copy(id = stored.id) == stored
        }
}
