package tachiyomi.data.tsuzuki

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import tachiyomi.data.Database
import tachiyomi.domain.tsuzuki.identity.v2.CaptureBoundSupplementalReview
import tachiyomi.domain.tsuzuki.identity.v2.EditorialSection
import tachiyomi.domain.tsuzuki.identity.v2.EvaluateCatalogReplay
import tachiyomi.domain.tsuzuki.identity.v2.ProposeCaptureBoundSupplementalSections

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
            proposals.map { proposal ->
                val section = proposal.section
                val key = sectionKey(canonicalTitleId, section)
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

    private fun sectionKey(canonicalTitleId: String, section: EditorialSection): String {
        val identity = listOf(
            "supplemental-section-v1",
            canonicalTitleId,
            section.work.provider,
            section.work.id,
            section.edition.provider,
            section.edition.id,
            section.sectionId,
        )
        return EvaluateCatalogReplay.sha256(
            identity.joinToString("") { "${it.length}:$it" }.encodeToByteArray(),
        )
    }
}
