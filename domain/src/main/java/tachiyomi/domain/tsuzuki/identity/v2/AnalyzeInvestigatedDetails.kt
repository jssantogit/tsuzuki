package tachiyomi.domain.tsuzuki.identity.v2

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
data class InvestigatedRelation(
    val anchor: EvidenceRef,
    val candidate: EvidenceRef,
    val detailState: ObservationState,
    val relation: String,
    val reason: String,
    val originalSearchComplete: Boolean,
    val originalSearchObservedId: Boolean,
    val supplementalSearchComplete: Boolean,
    val supplementalSearchObservedId: Boolean,
)

/** Record-level corroboration is explicitly distinct from search completeness and approval. */
@Serializable
data class InvestigatedDetailsDiagnostic(
    val originalSha256: String,
    val supplementalSha256: String,
    val detailsSha256: String,
    val relations: List<InvestigatedRelation>,
    val disputedPeople: List<EvidenceRef>,
    val oracleStatus: String = "UNREVIEWED",
    val chapterCanonical: String = "NOT_EXECUTED",
)

/**
 * Inspect exact detail observations against the original anchors. Do not
 * add verifiedDetails to search reports retroactively. A direct published
 * relationship can exist even where enumeration of rivals is incomplete.
 */
class AnalyzeInvestigatedDetails {
    fun execute(
        original: ByteArray,
        supplemental: ByteArray,
        details: ByteArray,
        originalSha256: String,
        supplementalSha256: String,
        detailsSha256: String,
    ): InvestigatedDetailsDiagnostic {
        require(details.size in 1..4_000_000)
        require(EvaluateCatalogReplay.sha256(details) == detailsSha256)
        val combined = ReconcileCatalogSnapshots().execute(
            original,
            originalSha256,
            supplemental,
            supplementalSha256,
        )
        val captured = Json.decodeFromString<DetailInvestigationCapture>(
            details.decodeToString(throwOnInvalidSequence = true),
        )
        require(
            captured.plan == PlanDetailInvestigation().execute(
                original,
                originalSha256,
                supplemental,
                supplementalSha256,
            ),
        )
        val first = Json.decodeFromString<PairedCatalogCapture>(original.decodeToString()).v2
        val extra = Json.decodeFromString<SupplementalDiscoveryCapture>(supplemental.decodeToString()).capture
        val known = combined.capture.replay
        val recovered = captured.details.map { it.work }
        val people = (known.people + captured.details.flatMap { it.people }).groupBy { it.ref }
        val disputed = people.filterValues { rows ->
            rows.filter { it.state == ObservationState.COMPLETE }.map { it.copy(observedAt = 0) }.distinct().size > 1 ||
                rows.any { it.state == ObservationState.PARTIAL }
        }.keys
        val safePeople = people.map { (ref, rows) ->
            if (ref in disputed) {
                PersonEvidence(ref, ObservationState.PARTIAL, rows.minOf { it.observedAt })
            } else {
                rows.first()
            }
        }
        val works = (known.works.filterNot { work -> recovered.any { it.ref == work.ref } } + recovered).map { work ->
            if (work.credits.any { it.person in disputed }) work.copy(creditsComplete = false) else work
        }
        val replay = EvidenceReplay(works = works, people = safePeople)
        val complete = first.reports.groupBy { it.provider }
            .filterValues { rows -> rows.all { it.state == CatalogCaptureState.COMPLETE } }.keys
        val verified = first.reports.flatMap { it.verifiedDetails }.toSet()
        val anchors = known.works.filter {
            it.ref in verified && it.ref.provider in complete && it.state == ObservationState.COMPLETE
        }.map { it.ref }
        fun completeSearch(rows: List<CatalogCaptureReport>): Boolean =
            rows.isNotEmpty() && rows.all { it.state == CatalogCaptureState.COMPLETE }

        val relations = anchors.flatMap { anchor ->
            val result = ResolveWorkEvidence().execute(replay, anchor)
            captured.details.map { record ->
                val candidate = record.work.ref
                val decision = result.decisions.single { it.candidate == candidate }
                val initialReports = first.reports.filter { it.provider == candidate.provider }
                val additionalReports = extra.reports.filter { it.provider == candidate.provider }
                InvestigatedRelation(
                    anchor,
                    candidate,
                    record.work.state,
                    decision.relation.name,
                    decision.reason.name,
                    completeSearch(initialReports),
                    initialReports.any { candidate in it.observed },
                    completeSearch(additionalReports),
                    additionalReports.any { candidate in it.observed },
                )
            }
        }
        return InvestigatedDetailsDiagnostic(
            originalSha256,
            supplementalSha256,
            detailsSha256,
            relations,
            disputed.sortedWith(compareBy({ it.provider }, { it.id })),
        )
    }
}
