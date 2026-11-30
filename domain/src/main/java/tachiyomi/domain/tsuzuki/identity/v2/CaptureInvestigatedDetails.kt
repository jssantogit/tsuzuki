package tachiyomi.domain.tsuzuki.identity.v2

import kotlinx.serialization.Serializable
import tachiyomi.domain.tsuzuki.integration.IntegrationRegistry

@Serializable
data class InvestigatedCatalogDetail(
    val target: DetailInvestigationTarget,
    val work: WorkEvidence,
    val people: List<PersonEvidence>,
) {
    init {
        require(work.ref == target.ref)
        require(people.size <= 32 && people.all { it.ref.provider == target.ref.provider })
    }
}

@Serializable
data class DetailInvestigationCapture(
    val plan: DetailInvestigationPlan,
    val details: List<InvestigatedCatalogDetail>,
) {
    init {
        require(details.map { it.target } == plan.targets)
    }
}

/**
 * Only query details of IDs derived from the two immutable captures.
 * A returned record is an observation, not a title match or a work binding.
 * No search, pagination completion, database write or Reader authorization.
 */
class CaptureInvestigatedDetails(
    private val registry: IntegrationRegistry,
    private val clock: () -> Long,
) {
    suspend fun execute(
        originalBytes: ByteArray,
        originalSha256: String,
        supplementalBytes: ByteArray,
        supplementalSha256: String,
    ): DetailInvestigationCapture {
        val plan = PlanDetailInvestigation().execute(
            originalBytes,
            originalSha256,
            supplementalBytes,
            supplementalSha256,
        )
        registry.awaitReady()
        val metadata = registry.metadataProviders().groupBy { it.integrationId.value }
        val normalizer = CaptureCanonicalCatalogEvidence(registry, clock)
        val details = plan.targets.map { target ->
            val ref = target.ref
            val observedAt = clock()
            require(observedAt >= 0)
            val source = metadata[ref.provider]?.singleOrNull()
            val item = source?.let { normalizer.request { it.getDetails(ref.id) } }
                ?.takeIf { it.provider == ref.provider && it.providerId == ref.id }
            if (source == null || item == null) {
                InvestigatedCatalogDetail(target, WorkEvidence(ref, ObservationState.PARTIAL, observedAt), emptyList())
            } else {
                val (work, people) = normalizer.normalizeDetail(item, source, observedAt)
                InvestigatedCatalogDetail(target, work, people)
            }
        }
        return DetailInvestigationCapture(plan, details)
    }
}
