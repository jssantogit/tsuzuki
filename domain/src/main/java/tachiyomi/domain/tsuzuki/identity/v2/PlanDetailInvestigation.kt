package tachiyomi.domain.tsuzuki.identity.v2

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.text.Normalizer
import java.util.Locale

@Serializable
enum class DetailInvestigationReason {
    PUBLISHED_CROSSWALK_TARGET,
    SINGLE_COMPLETE_SEARCH_RESULT,
    RECORDED_TITLE_VARIANT,
}

@Serializable
data class DetailInvestigationTarget(
    val ref: EvidenceRef,
    val reasons: Set<DetailInvestigationReason>,
)

@Serializable
data class DetailInvestigationPlan(
    val originalSha256: String,
    val supplementalSha256: String,
    val targets: List<DetailInvestigationTarget>,
    val overflowProviders: Set<String>,
)

/**
 * A bounded queue of detail lookups, not a set of confirmed identities.
 * Never promote a singleton, punctuation match or unverified search row.
 * The immutable artifacts, rather than arbitrary caller IDs, define the queue.
 */
class PlanDetailInvestigation {
    fun execute(
        originalBytes: ByteArray,
        originalSha256: String,
        supplementalBytes: ByteArray,
        supplementalSha256: String,
    ): DetailInvestigationPlan {
        val merged = ReconcileCatalogSnapshots().execute(
            originalBytes,
            originalSha256,
            supplementalBytes,
            supplementalSha256,
        )
        val original = Json.decodeFromString<PairedCatalogCapture>(originalBytes.decodeToString())
        val capture = merged.capture
        val providers = capture.reports.map { it.provider }.toSet()
        val known = capture.reports.flatMap { it.verifiedDetails }.toSet()
        val quarantined = merged.provenance.filter { it.contradictory }.map { it.ref }.toSet()
        val pending = mutableMapOf<EvidenceRef, MutableSet<DetailInvestigationReason>>()
        fun add(ref: EvidenceRef, reason: DetailInvestigationReason) {
            if (ref.provider in providers && ref !in known && ref !in quarantined) {
                pending.getOrPut(ref) { mutableSetOf() }.add(reason)
            }
        }
        val seedWorks = capture.replay.works.filter { it.ref in known && it.state == ObservationState.COMPLETE }
        seedWorks.flatMap { it.publishedLinks }.forEach {
            add(it, DetailInvestigationReason.PUBLISHED_CROSSWALK_TARGET)
        }
        capture.reports.filter { it.state == CatalogCaptureState.COMPLETE && it.observed.size == 1 }
            .forEach { add(it.observed.single(), DetailInvestigationReason.SINGLE_COMPLETE_SEARCH_RESULT) }
        val titles = (seedWorks.flatMap { it.titles + it.nativeTitles } + original.title)
            .map(::retrievalKey).filter { it.length >= 4 }.toSet()
        val observed = capture.reports.flatMap { it.observed }.toSet()
        original.v1.calls.filter { it.query != null && it.state == RecordedCallState.SUCCESS }
            .flatMap { it.rows }.forEach { row ->
                val ref = EvidenceRef(row.provider, EvidenceEntity.WORK, row.id)
                if (ref in observed && (listOf(row.title) + row.titles.values).any { retrievalKey(it) in titles }) {
                    add(ref, DetailInvestigationReason.RECORDED_TITLE_VARIANT)
                }
            }
        val grouped = pending.entries.groupBy { it.key.provider }
        // Never silently discard rivals in favor of whichever result ranked first.
        val overflow = grouped.filterValues { it.size > 4 }.keys
        val targets = grouped.filterKeys { it !in overflow }.values.flatten().map {
            DetailInvestigationTarget(it.key, it.value.toSet())
        }.sortedWith(compareBy({ it.ref.provider }, { it.ref.id }))
        return DetailInvestigationPlan(originalSha256, supplementalSha256, targets, overflow)
    }

    private fun retrievalKey(value: String): String =
        Normalizer.normalize(value, Normalizer.Form.NFKC).lowercase(Locale.ROOT)
            .filter { it.isLetterOrDigit() }
}
