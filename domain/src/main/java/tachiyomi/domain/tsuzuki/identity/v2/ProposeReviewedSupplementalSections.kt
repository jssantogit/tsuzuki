package tachiyomi.domain.tsuzuki.identity.v2

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import java.nio.charset.CharacterCodingException

/** Editorial section identity is scoped to the exact work and edition. */
@Serializable
data class EditorialSection(
    val work: EvidenceRef,
    val edition: EvidenceRef,
    val sectionId: String,
    val volume: Int,
    val ordinal: Int,
) {
    init {
        require(work.entity == EvidenceEntity.WORK && edition.entity == EvidenceEntity.EDITION)
        require(sectionId.isNotBlank() && sectionId.length <= 128 && sectionId.none(Char::isISOControl))
        require(volume in 1..1_000_000 && ordinal in 1..1_000_000)
    }
}

/**
 * Independent review of an exact observed release. The section is not derived
 * from the source's nested sequence name or number. Review must establish
 * content correspondence, not merely the existence of an editorial section.
 */
@Serializable
data class ReviewedSectionRelease(
    val hid: String,
    val releaseId: String,
    val observedCollectionNumber: Int,
    val observedSequence: String,
    val observedSequenceNumber: Int,
    val section: EditorialSection,
)

@Serializable
data class SupplementalSectionProposal(
    val hid: String,
    val releaseId: String,
    val section: EditorialSection,
    val observedCollectionNumber: Int,
    val observedSequence: String,
    val observedSequenceNumber: Int,
)

/**
 * Review scope for an exact inventory and edition snapshot. This is a structural
 * binding, not proof of reviewer authority or provenance of the capture bytes.
 */
data class SupplementalSectionReviewScope(
    val inventory: UnboundSourceInventory,
    val edition: EditionEvidence,
    val reviews: List<ReviewedSectionRelease>,
)

/**
 * Structural gate only. The caller must independently establish the editorial
 * review and bind it to the immutable capture. Never manufacture a review from
 * a title match, and never modify SQLite or grant Reader access here.
 */
class ProposeReviewedSupplementalSections {
    fun execute(
        inventory: UnboundSourceInventory,
        edition: EditionEvidence,
        scope: SupplementalSectionReviewScope,
    ): List<SupplementalSectionProposal> {
        if (scope.inventory != inventory || scope.edition != edition) return emptyList()
        return execute(inventory, edition, scope.reviews)
    }

    fun execute(
        inventory: UnboundSourceInventory,
        edition: EditionEvidence,
        reviews: List<ReviewedSectionRelease>,
    ): List<SupplementalSectionProposal> {
        if (reviews.size > 256 || reviews.map { it.releaseId }.distinct().size != reviews.size) return emptyList()
        if (!inventory.terminalObserved || edition.state != ObservationState.COMPLETE ||
            edition.variant == EditionVariant.UNKNOWN || inventory.facet == null
        ) {
            return emptyList()
        }
        if (reviews.any {
                it.hid != inventory.hid || it.section.work != edition.work ||
                    it.section.edition != edition.ref
            }
        ) {
            return emptyList()
        }
        val observed = inventory.releases.groupBy { it.id }
        if (observed.values.any { it.size != 1 }) return emptyList()
        val sections = reviews.groupBy { it.section.volume to it.section.ordinal }
        if (sections.values.any { rows -> rows.map { it.section }.distinct().size != 1 }) return emptyList()
        if (reviews.groupBy {
                it.section.sectionId
            }.values.any { rows -> rows.map { it.section }.distinct().size != 1 }
        ) {
            return emptyList()
        }
        val observer = ObserveNestedChapterNumbering()
        return reviews.mapNotNull { review ->
            val row = observed[review.releaseId]?.singleOrNull() ?: return@mapNotNull null
            if (row.reportedLanguage != inventory.facet || row.volume?.let { it != review.section.volume } == true) {
                return@mapNotNull null
            }
            val numbering = observer.execute(row) ?: return@mapNotNull null
            if (numbering.collectionNumber != review.observedCollectionNumber ||
                numbering.namedSequence != review.observedSequence ||
                numbering.sequenceNumber != review.observedSequenceNumber
            ) {
                return@mapNotNull null
            }
            SupplementalSectionProposal(
                inventory.hid,
                row.id,
                review.section,
                numbering.collectionNumber,
                numbering.namedSequence,
                numbering.sequenceNumber,
            )
        }
    }
}

/** A review of the capture bytes, not an attestation of reviewer authority. */
data class CaptureBoundSupplementalReview(
    val captureSha256: String,
    val scope: SupplementalSectionReviewScope,
) {
    init {
        require(captureSha256.matches(Regex("[0-9a-f]{64}")))
    }
}

/**
 * Decode inventory exclusively from the verified capture, never from an
 * independently supplied inventory. Malformed captures fail closed.
 * Edition evidence and the review itself still require independent validation.
 */
class ProposeCaptureBoundSupplementalSections {
    fun execute(
        bytes: ByteArray,
        review: CaptureBoundSupplementalReview,
    ): List<SupplementalSectionProposal> {
        if (bytes.size !in 1..4_000_000) return emptyList()
        val snapshot = bytes.copyOf()
        if (EvaluateCatalogReplay.sha256(snapshot) != review.captureSha256) return emptyList()
        val inventories = try {
            val doc = Json.parseToJsonElement(snapshot.decodeToString(throwOnInvalidSequence = true)).jsonObject
            val element = doc["inventories"] ?: return emptyList()
            Json.decodeFromJsonElement<List<UnboundSourceInventory>>(element)
        } catch (_: CharacterCodingException) {
            return emptyList()
        } catch (_: IllegalArgumentException) {
            return emptyList()
        }
        if (inventories.size !in 1..8) return emptyList()
        val scope = review.scope
        val inventory = inventories.singleOrNull { it.hid == scope.inventory.hid && it.facet == scope.inventory.facet }
            ?: return emptyList()
        return ProposeReviewedSupplementalSections().execute(inventory, scope.edition, scope)
    }
}
