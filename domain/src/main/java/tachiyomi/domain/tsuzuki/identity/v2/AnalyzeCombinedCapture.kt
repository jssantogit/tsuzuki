package tachiyomi.domain.tsuzuki.identity.v2

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class SnapshotCoverage(
    val observed: Int,
    val verified: Int,
    val completeQueries: Int,
    val incompleteQueries: Int,
)

@Serializable
data class ProviderCoverageDelta(
    val provider: String,
    val original: SnapshotCoverage,
    val combined: SnapshotCoverage,
)

@Serializable
data class CombinedCaptureDiagnostic(
    val originalSha256: String,
    val supplementalSha256: String,
    val coverage: List<ProviderCoverageDelta>,
    val anchors: List<EvidenceRef>,
    val decisions: List<AnchorDiagnostic>,
    val quarantined: List<EvidenceRef>,
    val oracleStatus: String = "UNREVIEWED",
    val chapterCanonical: String = "NOT_EXECUTED",
)

/** Compare coverage, not accuracy, using the same independently stored snapshots. */
class AnalyzeCombinedCapture {
    fun execute(
        originalBytes: ByteArray,
        originalSha256: String,
        supplementalBytes: ByteArray,
        supplementalSha256: String,
    ): CombinedCaptureDiagnostic {
        val reconciled = ReconcileCatalogSnapshots().execute(
            originalBytes,
            originalSha256,
            supplementalBytes,
            supplementalSha256,
        )
        val original = Json.decodeFromString<PairedCatalogCapture>(originalBytes.decodeToString()).v2
        val combined = reconciled.capture
        fun coverage(rows: List<CatalogCaptureReport>) = SnapshotCoverage(
            rows.flatMap { it.observed }.toSet().size,
            rows.flatMap { it.verifiedDetails }.toSet().size,
            rows.count { it.state == CatalogCaptureState.COMPLETE },
            rows.count { it.state != CatalogCaptureState.COMPLETE },
        )
        val providers = combined.reports.map { it.provider }.distinct().sorted()
        val deltas = providers.map { provider ->
            ProviderCoverageDelta(
                provider,
                coverage(original.reports.filter { it.provider == provider }),
                coverage(combined.reports.filter { it.provider == provider }),
            )
        }
        val complete = combined.reports.groupBy { it.provider }
            .filterValues { rows -> rows.all { it.state == CatalogCaptureState.COMPLETE } }.keys
        val verified = combined.reports.flatMap { it.verifiedDetails }.toSet()
        val anchors = combined.replay.works.filter {
            it.state == ObservationState.COMPLETE && it.ref in verified && it.ref.provider in complete
        }.map { it.ref }.sortedWith(compareBy({ it.provider }, { it.id }))
        val decisions = anchors.flatMap { anchor ->
            val result = combined.resolve(anchor)
            result.decisions.map {
                AnchorDiagnostic(
                    anchor,
                    it.candidate,
                    it.relation.name,
                    it.reason.name,
                    it.candidate in result.corroborated,
                )
            }
        }
        return CombinedCaptureDiagnostic(
            originalSha256,
            supplementalSha256,
            deltas,
            anchors,
            decisions,
            reconciled.provenance.filter { it.contradictory }.map { it.ref },
        )
    }
}
