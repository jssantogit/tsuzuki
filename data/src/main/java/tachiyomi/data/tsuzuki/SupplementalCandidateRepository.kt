package tachiyomi.data.tsuzuki

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import tachiyomi.data.Database
import tachiyomi.domain.tsuzuki.chapter.evidence.CanonicalChapterConfirmation
import tachiyomi.domain.tsuzuki.chapter.interactor.ChapterMutationGate
import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapter
import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapterType
import tachiyomi.domain.tsuzuki.chapter.model.orderCanonicalChapters
import tachiyomi.domain.tsuzuki.identity.v2.CanonicalSupplementalIdentity
import tachiyomi.domain.tsuzuki.identity.v2.CaptureBoundSupplementalReview
import tachiyomi.domain.tsuzuki.identity.v2.PreviewSupplementalMaterialization
import tachiyomi.domain.tsuzuki.identity.v2.ProposeCaptureBoundSupplementalSections
import tachiyomi.domain.tsuzuki.identity.v2.SupplementalMaterializationAuthority
import tachiyomi.domain.tsuzuki.identity.v2.SupplementalMaterializationUnit

/**
 * Research-only candidate storage. Not injected, and never grants reading.
 * A caller-supplied review is not publisher authentication.
 */
internal class SupplementalCandidateRepository(private val database: Database) {
    suspend fun stage(
        canonicalTitleId: String,
        bytes: ByteArray,
        review: CaptureBoundSupplementalReview,
    ): List<String> {
        require(canonicalTitleId.isNotBlank())
        val scope = review.scope
        val language = requireNotNull(scope.inventory.facet)
        val proposals = ProposeCaptureBoundSupplementalSections().execute(bytes, review)
        require(proposals.size == scope.reviews.size) { "Incomplete candidate batch" }
        if (proposals.isEmpty()) return emptyList()
        val queries = database.tsuzuki_supplemental_candidatesQueries
        return database.transactionWithResult {
            requireCurrentScope(canonicalTitleId, review, language)
            proposals.map { proposal ->
                val section = proposal.section
                val key = CanonicalSupplementalIdentity(canonicalTitleId, section).localKey
                val storedSection = queries.getSupplementalSectionCandidate(key).awaitAsOneOrNull()
                if (storedSection == null) {
                    queries.insertSupplementalSectionCandidate(
                        key, canonicalTitleId, section.work.provider, section.work.id,
                        section.edition.provider, section.edition.id, section.sectionId,
                        section.volume.toLong(), section.ordinal.toLong(),
                    )
                } else {
                    check(
                        storedSection.canonical_title_id == canonicalTitleId &&
                            storedSection.work_provider == section.work.provider &&
                            storedSection.work_id == section.work.id &&
                            storedSection.edition_provider == section.edition.provider &&
                            storedSection.edition_id == section.edition.id &&
                            storedSection.section_id == section.sectionId &&
                            storedSection.volume == section.volume.toLong() &&
                            storedSection.ordinal == section.ordinal.toLong(),
                    ) { "Conflicting section candidate" }
                }
                val provider = scope.inventory.provider
                val existing = queries.getSupplementalReleaseCandidate(
                    provider,
                    proposal.hid,
                    language,
                    proposal.releaseId,
                ).awaitAsOneOrNull()
                if (existing == null) {
                    queries.insertSupplementalReleaseCandidate(
                        provider, proposal.hid, language, proposal.releaseId, key,
                        review.captureSha256, proposal.observedCollectionNumber.toLong(),
                        proposal.observedSequence, proposal.observedSequenceNumber.toLong(),
                    )
                } else {
                    check(
                        existing.section_key == key && existing.capture_sha256 == review.captureSha256 &&
                            existing.collection_number == proposal.observedCollectionNumber.toLong() &&
                            existing.sequence_name == proposal.observedSequence &&
                            existing.sequence_number == proposal.observedSequenceNumber.toLong(),
                    ) { "Conflicting release candidate" }
                }
                key
            }.distinct()
        }
    }

    suspend fun releaseIds(sectionKey: String): List<String> =
        database.tsuzuki_supplemental_candidatesQueries.getSupplementalReleaseCandidatesBySection(sectionKey)
            .awaitAsList().map { it.release_id }

    /**
     * Read-only preflight over the exact persisted candidate. No chapter or
     * release is created here; a future writer must repeat the checks in its
     * own mutation-gated transaction and check approval again before commit.
     */
    suspend fun previewPersisted(
        canonicalTitleId: String,
        bytes: ByteArray,
        review: CaptureBoundSupplementalReview,
        authority: SupplementalMaterializationAuthority,
    ): List<SupplementalMaterializationUnit> = database.transactionWithResult {
        val units = PreviewSupplementalMaterialization(authority).execute(canonicalTitleId, bytes, review)
        if (units.isEmpty()) return@transactionWithResult emptyList()
        val language = requireNotNull(review.scope.inventory.facet)
        requireCurrentScope(canonicalTitleId, review, language)
        val queries = database.tsuzuki_supplemental_candidatesQueries
        val reviewed = review.scope.reviews.associateBy { it.releaseId }
        for (unit in units) {
            val section = unit.identity.section
            val key = unit.identity.localKey
            val storedSection = queries.getSupplementalSectionCandidate(key).awaitAsOneOrNull()
            val storedRelease = queries.getSupplementalReleaseCandidate(
                unit.sourceProvider,
                unit.hid,
                unit.language,
                unit.releaseId,
            ).awaitAsOneOrNull()
            val row = reviewed.getValue(unit.releaseId)
            if (
                storedSection == null || storedRelease == null ||
                storedSection.canonical_title_id != canonicalTitleId ||
                storedSection.work_provider != section.work.provider ||
                storedSection.work_id != section.work.id ||
                storedSection.edition_provider != section.edition.provider ||
                storedSection.edition_id != section.edition.id ||
                storedSection.section_id != section.sectionId ||
                storedSection.volume != section.volume.toLong() ||
                storedSection.ordinal != section.ordinal.toLong() ||
                storedRelease.section_key != key ||
                storedRelease.capture_sha256 != unit.captureSha256 ||
                storedRelease.collection_number != row.observedCollectionNumber.toLong() ||
                storedRelease.sequence_name != row.observedSequence ||
                storedRelease.sequence_number != row.observedSequenceNumber.toLong()
            ) {
                return@transactionWithResult emptyList()
            }
        }
        if (authority.approvedScope(canonicalTitleId) != review) return@transactionWithResult emptyList()
        units
    }

    /**
     * Materialize only a local editorial receipt. The ordinary chapter and
     * Reader models still cannot represent this identity safely.
     */
    suspend fun commitEditorialReceipts(
        canonicalTitleId: String,
        bytes: ByteArray,
        review: CaptureBoundSupplementalReview,
        authority: SupplementalMaterializationAuthority,
        mutationGate: ChapterMutationGate,
    ): List<SupplementalMaterializationUnit> = mutationGate.withLock {
        try {
            database.transactionWithResult {
                val units = previewPersisted(canonicalTitleId, bytes, review, authority)
                if (units.isEmpty()) return@transactionWithResult emptyList()
                val queries = database.tsuzuki_supplemental_materialized_releasesQueries
                for (unit in units) {
                    val existing = queries.getMaterializedSupplementalRelease(
                        unit.sourceProvider,
                        unit.hid,
                        unit.language,
                        unit.releaseId,
                    ).awaitAsOneOrNull()
                    if (existing == null) {
                        queries.insertMaterializedSupplementalRelease(
                            unit.sourceProvider,
                            unit.hid,
                            unit.language,
                            unit.releaseId,
                            unit.identity.localKey,
                            unit.captureSha256,
                        )
                    }
                    val stored = queries.getMaterializedSupplementalRelease(
                        unit.sourceProvider,
                        unit.hid,
                        unit.language,
                        unit.releaseId,
                    ).awaitAsOneOrNull()
                    check(
                        stored?.section_key == unit.identity.localKey && stored.capture_sha256 == unit.captureSha256,
                    ) {
                        "Conflicting editorial receipt"
                    }
                }
                if (authority.approvedScope(canonicalTitleId) != review) throw ReceiptRevoked()
                requireCurrentScope(canonicalTitleId, review, requireNotNull(review.scope.inventory.facet))
                units
            }
        } catch (_: ReceiptRevoked) {
            emptyList()
        }
    }

    /**
     * Reconstruct the explicit chapter model from committed receipts, not from
     * the source label. This is a shadow projection, not a Reader target.
     */
    suspend fun readEditorialChapterProjection(
        canonicalTitleId: String,
        bytes: ByteArray,
        review: CaptureBoundSupplementalReview,
        authority: SupplementalMaterializationAuthority,
    ): List<CanonicalChapter> = database.transactionWithResult {
        val units = previewPersisted(canonicalTitleId, bytes, review, authority)
        if (units.isEmpty()) return@transactionWithResult emptyList()
        val queries = database.tsuzuki_supplemental_materialized_releasesQueries
        for (unit in units) {
            val stored = queries.getMaterializedSupplementalRelease(
                unit.sourceProvider,
                unit.hid,
                unit.language,
                unit.releaseId,
            ).awaitAsOneOrNull()
            if (stored?.section_key != unit.identity.localKey || stored.capture_sha256 != unit.captureSha256) {
                return@transactionWithResult emptyList()
            }
        }
        val chapters = units.map { unit ->
            val identity = unit.identity
            CanonicalChapter(
                id = "tsuzuki:supplemental:" + identity.localKey,
                canonicalTitleId = canonicalTitleId,
                displayNumber = identity.section.ordinal.toString(),
                volume = identity.section.volume,
                type = CanonicalChapterType.SUPPLEMENTAL,
                confirmation = CanonicalChapterConfirmation.PROVISIONAL,
                supplementalIdentity = identity,
            )
        }.distinctBy(CanonicalChapter::id)
        if (authority.approvedScope(canonicalTitleId) != review) return@transactionWithResult emptyList()
        orderCanonicalChapters(chapters)
    }

    private class ReceiptRevoked : IllegalStateException("Editorial receipt authorization withdrawn")

    private suspend fun requireCurrentScope(
        canonicalTitleId: String,
        review: CaptureBoundSupplementalReview,
        language: String,
    ) {
        val scope = review.scope
        // Work and source association are separate prerequisites, not edition authority.
        val work = scope.edition.work
        val identities = database.tsuzuki_external_identitiesQueries
            .getTsuzukiExternalIdentitiesByTitle(canonicalTitleId).awaitAsList()
        check(identities.any { it.provider == work.provider && it.external_id == work.id && it.verified }) {
            "Missing verified canonical work identity"
        }
        val association = database.tsuzuki_provider_work_sourcesQueries.getTsuzukiProviderWorkSource(
            scope.inventory.provider,
            language,
            scope.inventory.hid,
        ).awaitAsOneOrNull()
        check(
            association != null && association.canonical_title_id == canonicalTitleId &&
                association.work_verification in setOf("AUTHOR_CORROBORATED", "CATALOG_CORROBORATED"),
        ) { "Missing current corroborated source association" }
    }
}
