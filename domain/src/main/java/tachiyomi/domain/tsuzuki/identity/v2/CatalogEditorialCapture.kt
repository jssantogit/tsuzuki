package tachiyomi.domain.tsuzuki.identity.v2

import kotlinx.serialization.Serializable

/** Opt-in sidecar; legacy replay and work identity resolution remain unchanged. */
@Serializable
data class CatalogEditorialCapture(
    val capture: CatalogEvidenceCapture,
    val presentations: List<EditorialCreditPresentation>,
) {
    init {
        val verified = capture.reports.flatMap { it.verifiedDetails }.toSet()
        require(presentations.size <= 128)
        require(presentations.map { it.record }.distinct().size == presentations.size)
        require(
            presentations.all { row ->
                row.record in verified && capture.replay.works.any {
                    it.ref == row.record && it.state == ObservationState.COMPLETE && it.observedAt == row.observedAt
                }
            },
        )
    }
}
