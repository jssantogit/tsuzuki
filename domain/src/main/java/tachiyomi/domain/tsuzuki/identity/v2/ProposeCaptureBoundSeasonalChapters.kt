package tachiyomi.domain.tsuzuki.identity.v2

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.jsonObject
import java.nio.charset.CharacterCodingException

/** Independently reviewed content correspondence, never generated from source numbering. */
@Serializable
data class ReviewedSeasonalRelease(
    val observed: SeasonalChapterObservation,
    val chapter: EvidenceRef,
)

data class CaptureBoundSeasonalReview(
    val captureSha256: String,
    val inventory: UnboundSourceInventory,
    val hid: HidEvidence,
    val edition: EditionEvidence,
    val reviews: List<ReviewedSeasonalRelease>,
)

/** A diagnostic proposal only, not a persisted canonical chapter or Reader grant. */
@Serializable
data class SeasonalChapterProposal(
    val hid: EvidenceRef,
    val edition: EvidenceRef,
    val language: String,
    val observed: SeasonalChapterObservation,
    val chapter: EvidenceRef,
)

/**
 * Validate an independently supplied review against the exact capture bytes.
 * A matching digest is not proof of reviewer authority or editorial truth.
 * No offset inference, automatic review, persistence or permission changes.
 */
class ProposeCaptureBoundSeasonalChapters {
    private val observer = ObserveSeasonalChapterNumbering()

    fun execute(bytes: ByteArray, review: CaptureBoundSeasonalReview): List<SeasonalChapterProposal> {
        if (bytes.size !in 1..4_000_000 || review.reviews.size !in 1..256) return emptyList()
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
        val hid = review.hid
        val edition = review.edition
        val inventory = inventories.singleOrNull {
            it.provider == hid.ref.provider && it.hid == hid.ref.id && it.facet == hid.language
        } ?: return emptyList()
        if (inventory != review.inventory || !inventory.terminalObserved || inventory.failure != null ||
            inventory.releases.size !in 1..10_000 || hid.state != ObservationState.COMPLETE ||
            edition.state != ObservationState.COMPLETE || edition.variant == EditionVariant.UNKNOWN ||
            hid.work != edition.work || hid.edition != edition.ref
        ) {
            return emptyList()
        }
        if (inventory.releases.map { it.id }.distinct().size != inventory.releases.size) return emptyList()
        val observations = mutableListOf<SeasonalChapterObservation>()
        for (row in inventory.releases) {
            if (row.reportedLanguage != hid.language || !observer.hasExplicitSeasonMarker(row)) continue
            observations += observer.execute(row) ?: return emptyList()
        }
        // Conservatively reject conflicting source observations within a season/volume.
        val groups = observations.groupBy { it.season to it.volume }
        for (rows in groups.values) {
            val local = rows.groupBy { it.seasonChapter }
            if (local.values.any { it.mapNotNull { row -> row.collectionNumber }.distinct().size > 1 }) {
                return emptyList()
            }
        }
        // Collection numbers may restart across volumes, but not across seasons
        // in the same observed volume namespace. Never use a collision to infer an offset.
        val collection = observations.filter { it.collectionNumber != null }
            .groupBy { it.volume to it.collectionNumber }
        if (collection.values.any { it.map { row -> row.season to row.seasonChapter }.distinct().size > 1 }) {
            return emptyList()
        }
        val byId = observations.associateBy { it.releaseId }
        val reviews = review.reviews.toList()
        if (reviews.map { it.observed.releaseId }.distinct().size != reviews.size) return emptyList()
        if (reviews.any {
                it.chapter.entity != EvidenceEntity.CHAPTER || byId[it.observed.releaseId] != it.observed
            }
        ) {
            return emptyList()
        }
        val bySlot = reviews.groupBy { slot(it.observed) }
        if (bySlot.values.any { it.map { row -> row.chapter }.distinct().size > 1 }) return emptyList()
        val byChapter = reviews.groupBy { it.chapter }
        if (byChapter.values.any { it.map { row -> slot(row.observed) }.distinct().size > 1 }) return emptyList()
        return reviews.sortedBy { it.observed.releaseId }.map {
            SeasonalChapterProposal(hid.ref, edition.ref, hid.language, it.observed, it.chapter)
        }
    }

    private fun slot(row: SeasonalChapterObservation): Triple<Int, Int?, Int> =
        Triple(row.season, row.volume, row.seasonChapter)
}
