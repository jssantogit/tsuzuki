package tachiyomi.domain.tsuzuki.identity.v2

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat

@Serializable
enum class CaptureDiagnostic {
    NO_VERIFIED_DETAIL,
    INCOMPLETE_ACQUISITION,
    NO_COMPLETE_CREDITS,
    NO_PUBLISHED_PERSON_LINKS,
    NO_WORK_CORROBORATION,
    UNREVIEWED_WORK_PROPOSALS,
}

@Serializable
data class ProviderDiagnostic(
    val provider: String,
    val state: CatalogCaptureState,
    val observed: Int,
    val detailCandidates: Int,
    val verifiedDetails: Int,
)

@Serializable
data class AnchorDiagnostic(
    val anchor: EvidenceRef,
    val candidate: EvidenceRef,
    val relation: String,
    val reason: String,
    val proposed: Boolean,
)

/** No independent review has been supplied: this report has no accuracy or promotion counts. */
@Serializable
data class PairedCaptureDiagnostic(
    val schemaVersion: Int = 1,
    val captureSha256: String,
    val title: String,
    val v1State: String,
    val v1Status: String?,
    val v1Selected: EvidenceRef?,
    val providers: List<ProviderDiagnostic>,
    val acquisition: SharedAcquisitionReport,
    val anchors: List<EvidenceRef>,
    val decisions: List<AnchorDiagnostic>,
    val diagnostics: Set<CaptureDiagnostic>,
    val discoveryHints: List<String> = emptyList(),
    val oracleStatus: String = "UNREVIEWED",
    val chapterCanonical: String = "NOT_EXECUTED",
)

/**
 * Diagnose every independently observed eligible anchor, without choosing
 * one by the legacy output, popularity, or a V2 proposal. Replay V1 using
 * its recorded calls, never the normalized V2 candidate list.
 */
class AnalyzePairedCapture {
    suspend fun execute(bytes: ByteArray, expectedSha256: String): PairedCaptureDiagnostic {
        require(bytes.size in 1..4_000_000)
        require(EvaluateCatalogReplay.sha256(bytes) == expectedSha256)
        val paired = Json.decodeFromString<PairedCatalogCapture>(bytes.decodeToString(throwOnInvalidSequence = true))
        val capture = paired.v2
        val legacy = ReplayV1CatalogTape().execute(paired.v1, paired.title, CatalogItemFormat.valueOf(paired.format))
        val complete = capture.reports.groupBy { it.provider }
            .filterValues { rows -> rows.all { it.state == CatalogCaptureState.COMPLETE } }.keys
        val verified = capture.reports.flatMap { it.verifiedDetails }.toSet()
        val anchors = capture.replay.works.filter {
            it.ref in verified && it.ref.provider in complete && it.state == ObservationState.COMPLETE
        }.map { it.ref }.sortedWith(compareBy({ it.provider }, { it.id }))
        val decisions = anchors.flatMap { anchor ->
            val resolved = capture.resolve(anchor)
            resolved.decisions.map { decision ->
                AnchorDiagnostic(
                    anchor,
                    decision.candidate,
                    decision.relation.name,
                    decision.reason.name,
                    decision.candidate in resolved.corroborated,
                )
            }
        }
        val flags = buildSet {
            if (anchors.isEmpty()) add(CaptureDiagnostic.NO_VERIFIED_DETAIL)
            if (capture.reports.any { it.state != CatalogCaptureState.COMPLETE }) {
                add(CaptureDiagnostic.INCOMPLETE_ACQUISITION)
            }
            if (capture.replay.works.none { it.creditsComplete }) add(CaptureDiagnostic.NO_COMPLETE_CREDITS)
            if (capture.replay.people.none { it.publishedLinks.isNotEmpty() }) {
                add(CaptureDiagnostic.NO_PUBLISHED_PERSON_LINKS)
            }
            if (decisions.none { it.proposed }) {
                add(CaptureDiagnostic.NO_WORK_CORROBORATION)
            } else {
                add(CaptureDiagnostic.UNREVIEWED_WORK_PROPOSALS)
            }
        }
        return PairedCaptureDiagnostic(
            captureSha256 = expectedSha256,
            title = paired.title,
            v1State = legacy.state.name,
            v1Status = legacy.status,
            v1Selected = legacy.selected,
            providers = capture.reports.map {
                ProviderDiagnostic(
                    it.provider,
                    it.state,
                    it.observed.size,
                    it.detailCandidates.size,
                    it.verifiedDetails.size,
                )
            },
            acquisition = paired.acquisition,
            anchors = anchors,
            decisions = decisions,
            diagnostics = flags,
            discoveryHints = PlanCatalogDiscovery().execute(paired.title, capture),
        )
    }
}
