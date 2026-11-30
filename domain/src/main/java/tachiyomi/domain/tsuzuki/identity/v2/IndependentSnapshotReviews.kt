package tachiyomi.domain.tsuzuki.identity.v2

import kotlinx.serialization.Serializable
import java.net.URI

/** A review applies to one exact unordered pair, never to a title string. */
@Serializable
data class IndependentWorkReview(
    val anchor: EvidenceRef,
    val candidate: EvidenceRef,
    val expected: ReplayOracleState,
    val references: List<String>,
    val rationale: String,
) {
    init {
        require(anchor.entity == EvidenceEntity.WORK && candidate.entity == EvidenceEntity.WORK)
        require(anchor != candidate)
        require(expected != ReplayOracleState.UNREVIEWED)
        require(references.size in 2..8 && references.distinct().size == references.size)
        val hosts = references.map { reference ->
            require(reference.length in 1..2048)
            val uri = URI(reference)
            require(uri.scheme == "https" && uri.host != null && uri.userInfo == null)
            uri.host.lowercase().removePrefix("www.")
        }
        require(hosts.distinct().size >= 2)
        require(rationale.isNotBlank() && rationale.length <= 1024 && rationale.none(Char::isISOControl))
    }
}

/**
 * An external review packet is bound to the two original artifacts, not to
 * an engine output. Structural validation is not verification of the URLs
 * or a claim that the reviewer actually inspected them.
 */
@Serializable
data class IndependentSnapshotReviews(
    val originalSha256: String,
    val supplementalSha256: String,
    val reviews: List<IndependentWorkReview>,
) {
    init {
        require(originalSha256.matches(Regex("[0-9a-f]{64}")))
        require(supplementalSha256.matches(Regex("[0-9a-f]{64}")))
        require(reviews.size <= 128)
        require(reviews.map { setOf(it.anchor, it.candidate) }.distinct().size == reviews.size)
    }
}

@Serializable
enum class ReviewedPairVerdict {
    TRUE_POSITIVE,
    FALSE_POSITIVE,
    TRUE_NEGATIVE,
    FALSE_NEGATIVE,
    NOT_REPLAYABLE,
}

@Serializable
data class ReviewedPairResult(
    val anchor: EvidenceRef,
    val candidate: EvidenceRef,
    val verdict: ReviewedPairVerdict,
)

/**
 * Review labels never influence discovery or resolution. Evaluate only the
 * supplied pair after verifying the capture digests; a missing or incomplete
 * observation is not a true negative. No Reader permission is produced.
 */
class EvaluateIndependentSnapshotReviews {
    fun execute(
        originalBytes: ByteArray,
        supplementalBytes: ByteArray,
        packet: IndependentSnapshotReviews,
    ): List<ReviewedPairResult> {
        val capture = ReconcileCatalogSnapshots().execute(
            originalBytes,
            packet.originalSha256,
            supplementalBytes,
            packet.supplementalSha256,
        ).capture
        val observed = capture.replay.works.associateBy { it.ref }
        val verified = capture.reports.flatMap { it.verifiedDetails }.toSet()
        val complete = capture.reports.groupBy { it.provider }
            .filterValues { rows -> rows.all { it.state == CatalogCaptureState.COMPLETE } }.keys
        fun eligible(ref: EvidenceRef): Boolean =
            observed[ref]?.state == ObservationState.COMPLETE && ref in verified && ref.provider in complete

        return packet.reviews.map { review ->
            val verdict = if (!eligible(review.anchor) || !eligible(review.candidate)) {
                ReviewedPairVerdict.NOT_REPLAYABLE
            } else {
                val forward = capture.resolve(review.anchor)
                val reverse = capture.resolve(review.candidate)
                val a = forward.decisions.single { it.candidate == review.candidate }
                val b = reverse.decisions.single { it.candidate == review.anchor }
                val proposed = review.candidate in forward.corroborated &&
                    review.anchor in reverse.corroborated
                if (a.relation == WorkRelation.INCOMPLETE || b.relation == WorkRelation.INCOMPLETE) {
                    ReviewedPairVerdict.NOT_REPLAYABLE
                } else if (review.expected == ReplayOracleState.CONFIRMED) {
                    if (proposed) ReviewedPairVerdict.TRUE_POSITIVE else ReviewedPairVerdict.FALSE_NEGATIVE
                } else {
                    if (proposed) ReviewedPairVerdict.FALSE_POSITIVE else ReviewedPairVerdict.TRUE_NEGATIVE
                }
            }
            ReviewedPairResult(review.anchor, review.candidate, verdict)
        }
    }
}
