package tachiyomi.domain.tsuzuki.identity.v2

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.text.Normalizer
import java.util.Locale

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

@Serializable
data class InvestigatedPairDiagnostic(
    val left: EvidenceRef,
    val right: EvidenceRef,
    val forward: String,
    val reverse: String,
    val sharedTitleHints: Set<String>,
    val sharedCreditRoles: Set<CreditRole>,
    val missingCompleteCredits: Boolean,
    val missingPersonCrosswalk: Boolean,
)

/** Record-level corroboration is explicitly distinct from search completeness and approval. */
@Serializable
data class InvestigatedDetailsDiagnostic(
    val originalSha256: String,
    val supplementalSha256: String,
    val detailsSha256: String,
    val relations: List<InvestigatedRelation>,
    val disputedPeople: List<EvidenceRef>,
    val pairs: List<InvestigatedPairDiagnostic> = emptyList(),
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
        val completeWorks = replay.works.filter { it.state == ObservationState.COMPLETE }
            .sortedWith(compareBy({ it.ref.provider }, { it.ref.id }))
        val resolutions = completeWorks.associate { it.ref to ResolveWorkEvidence().execute(replay, it.ref) }
        val peopleByRef = replay.people.associateBy { it.ref }
        val pairs = completeWorks.flatMapIndexed { index, left ->
            completeWorks.drop(index + 1).map { right ->
                val forward = resolutions.getValue(left.ref).decisions.single { it.candidate == right.ref }
                val reverse = resolutions.getValue(right.ref).decisions.single { it.candidate == left.ref }
                val sharedTitles = (left.titles + left.nativeTitles).map(::hintKey).toSet()
                    .intersect((right.titles + right.nativeTitles).map(::hintKey).toSet())
                    .filter { it.length >= 4 }.toSet()
                val sharedRoles = CreditRole.entries.filter { role ->
                    val l = left.credits.filter { it.role == role }.map { hintKey(it.name) }.toSet()
                    val r = right.credits.filter { it.role == role }.map { hintKey(it.name) }.toSet()
                    l.intersect(r).any { it.length >= 2 }
                }.toSet()
                val unlinked = sharedRoles.any { role ->
                    val l = left.credits.filter { it.role == role }.mapNotNull { it.person }
                    val r = right.credits.filter { it.role == role }.mapNotNull { it.person }
                    l.isEmpty() || r.isEmpty() || l.none { x ->
                        r.any { y ->
                            val a = peopleByRef[x]?.takeIf { it.state == ObservationState.COMPLETE }
                            val b = peopleByRef[y]?.takeIf { it.state == ObservationState.COMPLETE }
                            a != null && b != null &&
                                (a.publishedLinks + x).intersect(b.publishedLinks + y).isNotEmpty() &&
                                (a.publishedLinks + x + b.publishedLinks + y).groupBy { it.provider }
                                    .values.none { it.size > 1 }
                        }
                    }
                }
                InvestigatedPairDiagnostic(
                    left.ref,
                    right.ref,
                    forward.relation.name,
                    reverse.relation.name,
                    sharedTitles,
                    sharedRoles,
                    !left.creditsComplete || !right.creditsComplete,
                    unlinked,
                )
            }
        }
        return InvestigatedDetailsDiagnostic(
            originalSha256,
            supplementalSha256,
            detailsSha256,
            relations,
            disputed.sortedWith(compareBy({ it.provider }, { it.id })),
            pairs,
        )
    }

    private fun hintKey(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
            .filter { it.isLetterOrDigit() }
}
