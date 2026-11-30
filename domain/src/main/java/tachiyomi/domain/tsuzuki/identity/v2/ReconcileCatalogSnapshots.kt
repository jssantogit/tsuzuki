package tachiyomi.domain.tsuzuki.identity.v2

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class SnapshotProvenance(
    val ref: EvidenceRef,
    val sources: Set<String>,
    val contradictory: Boolean,
)

@Serializable
data class ReconciledCatalogSnapshots(
    val originalSha256: String,
    val supplementalSha256: String,
    val capture: CatalogEvidenceCapture,
    val provenance: List<SnapshotProvenance>,
)

/**
 * Combine independently acquired observations without filling gaps in either
 * search or inventing a crosswalk. Contradictory records are quarantined,
 * not unioned or replaced by the most recent answer.
 */
class ReconcileCatalogSnapshots {
    fun execute(
        originalBytes: ByteArray,
        originalSha256: String,
        supplementalBytes: ByteArray,
        supplementalSha256: String,
    ): ReconciledCatalogSnapshots {
        require(originalBytes.size in 1..4_000_000 && supplementalBytes.size in 1..4_000_000)
        require(EvaluateCatalogReplay.sha256(originalBytes) == originalSha256)
        require(EvaluateCatalogReplay.sha256(supplementalBytes) == supplementalSha256)
        val original = Json.decodeFromString<PairedCatalogCapture>(originalBytes.decodeToString())
        val additional = Json.decodeFromString<SupplementalDiscoveryCapture>(supplementalBytes.decodeToString())
        require(additional.plan == PlanSupplementalDiscovery().execute(originalBytes, originalSha256))
        val captures = listOf(originalSha256 to original.v2, supplementalSha256 to additional.capture)
        val provenance = mutableListOf<SnapshotProvenance>()
        val works = captures.flatMap { (digest, capture) ->
            capture.replay.works.map { digest to it }
        }.groupBy { it.second.ref }.map { (ref, rows) ->
            val records = rows.map { it.second }
            val complete = records.filter { it.state == ObservationState.COMPLETE }
            val conflict = complete.map { it.copy(observedAt = 0) }.distinct().size > 1
            provenance += SnapshotProvenance(ref, rows.map { it.first }.toSet(), conflict)
            if (conflict || complete.isEmpty()) {
                WorkEvidence(ref, ObservationState.PARTIAL, records.minOf { it.observedAt })
            } else {
                complete.minBy { it.observedAt }
            }
        }
        val people = captures.flatMap { (digest, capture) ->
            capture.replay.people.map { digest to it }
        }.groupBy { it.second.ref }.map { (ref, rows) ->
            val records = rows.map { it.second }
            val complete = records.filter { it.state == ObservationState.COMPLETE }
            val conflict = complete.map { it.copy(observedAt = 0) }.distinct().size > 1
            provenance += SnapshotProvenance(ref, rows.map { it.first }.toSet(), conflict)
            if (conflict || complete.isEmpty()) {
                PersonEvidence(ref, ObservationState.PARTIAL, records.minOf { it.observedAt })
            } else {
                complete.minBy { it.observedAt }
            }
        }
        val quarantined = provenance.filter { it.contradictory }.map { it.ref }.toSet()
        // A disputed person also prevents its work from donating credit proof.
        val safeWorks = works.map { work ->
            if (work.credits.any { it.person in quarantined }) {
                work.copy(creditsComplete = false)
            } else {
                work
            }
        }
        val reports = captures.flatMap { it.second.reports }.map { report ->
            val verified = report.verifiedDetails - quarantined
            if (verified == report.verifiedDetails) {
                report
            } else {
                report.copy(state = CatalogCaptureState.PARTIAL, verifiedDetails = verified)
            }
        }
        return ReconciledCatalogSnapshots(
            originalSha256,
            supplementalSha256,
            CatalogEvidenceCapture(EvidenceReplay(works = safeWorks, people = people), reports),
            provenance.sortedWith(compareBy({ it.ref.provider }, { it.ref.entity.name }, { it.ref.id })),
        )
    }
}
