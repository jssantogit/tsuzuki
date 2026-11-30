package tachiyomi.domain.tsuzuki.identity.v2

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.security.MessageDigest

@Serializable
enum class ReplayOracleState {
    CONFIRMED,
    EXCLUDED,
    UNREVIEWED,
}

@Serializable
enum class ReplayOrigin {
    SYNTHETIC,
    PROVIDER_CAPTURE,
}

/** Reviewed independently of the engine; never derived from its output. */
@Serializable
data class ReplayWorkOracle(
    val candidate: EvidenceRef,
    val expected: ReplayOracleState,
    val reference: String? = null,
) {
    init {
        require(candidate.entity == EvidenceEntity.WORK)
        require(reference == null || (reference.isNotBlank() && reference.length <= 512))
        require(expected == ReplayOracleState.UNREVIEWED || reference != null)
    }
}

@Serializable
data class CatalogReplayCase(
    val caseId: String,
    val origin: ReplayOrigin,
    val captureSha256: String,
    val anchor: EvidenceRef,
    val oracle: List<ReplayWorkOracle>,
) {
    init {
        require(caseId.matches(Regex("[a-z0-9][a-z0-9-]{0,63}")))
        require(captureSha256.matches(Regex("[0-9a-f]{64}")))
        require(anchor.entity == EvidenceEntity.WORK)
        require(oracle.size <= 128)
        require(oracle.map { it.candidate }.distinct().size == oracle.size)
        require(oracle.none { it.candidate == anchor })
    }
}

enum class ReplayVerdict {
    TRUE_POSITIVE,
    FALSE_POSITIVE,
    TRUE_NEGATIVE,
    FALSE_NEGATIVE,
    UNREVIEWED_PROPOSAL,
    UNREVIEWED_ABSTENTION,
    NOT_REPLAYABLE,
}

data class ReplayCandidateResult(
    val candidate: EvidenceRef,
    val verdict: ReplayVerdict,
    val relation: WorkRelation?,
)

data class CatalogReplayResult(
    val caseId: String,
    val origin: ReplayOrigin,
    val candidates: List<ReplayCandidateResult>,
) {
    val counts: Map<ReplayVerdict, Int>
        get() = ReplayVerdict.entries.associateWith { verdict -> candidates.count { it.verdict == verdict } }
}

/**
 * Only the recorded bytes are decoded. Evaluation is deterministic, offline,
 * and separate from acquisition. Missing observations are never true negatives.
 * A positive work hypothesis is not a Reader authorization or historical pass.
 */
class EvaluateCatalogReplay {
    fun execute(case: CatalogReplayCase, bytes: ByteArray): CatalogReplayResult {
        require(bytes.size in 1..4_000_000)
        require(sha256(bytes) == case.captureSha256)
        val capture = Json.decodeFromString<CatalogEvidenceCapture>(bytes.decodeToString(throwOnInvalidSequence = true))
        val observations = capture.replay.works.associateBy { it.ref }
        val expected = case.oracle.associateBy { it.candidate }
        val candidates = (observations.keys - case.anchor + expected.keys)
            .sortedWith(compareBy({ it.provider }, { it.id }))
        val resolved = if (case.anchor in observations) capture.resolve(case.anchor) else null
        val decisions = resolved?.decisions.orEmpty().associateBy { it.candidate }
        val completeProviders = capture.reports.groupBy { it.provider }
            .filterValues { rows -> rows.all { it.state == CatalogCaptureState.COMPLETE } }.keys
        val verifiedDetails = capture.reports.flatMap { it.verifiedDetails }.toSet()
        val rows = candidates.map { candidate ->
            val decision = decisions[candidate]
            val observed = observations[candidate]
            val verdict = if (
                decision == null || observed?.state != ObservationState.COMPLETE ||
                decision.relation == WorkRelation.INCOMPLETE ||
                observations[case.anchor]?.state != ObservationState.COMPLETE ||
                candidate.provider !in completeProviders || case.anchor.provider !in completeProviders ||
                candidate !in verifiedDetails || case.anchor !in verifiedDetails
            ) {
                ReplayVerdict.NOT_REPLAYABLE
            } else {
                val proposed = candidate in resolved?.corroborated.orEmpty()
                when (expected[candidate]?.expected ?: ReplayOracleState.UNREVIEWED) {
                    ReplayOracleState.CONFIRMED ->
                        if (proposed) ReplayVerdict.TRUE_POSITIVE else ReplayVerdict.FALSE_NEGATIVE
                    ReplayOracleState.EXCLUDED ->
                        if (proposed) ReplayVerdict.FALSE_POSITIVE else ReplayVerdict.TRUE_NEGATIVE
                    ReplayOracleState.UNREVIEWED ->
                        if (proposed) ReplayVerdict.UNREVIEWED_PROPOSAL else ReplayVerdict.UNREVIEWED_ABSTENTION
                }
            }
            ReplayCandidateResult(candidate, verdict, decision?.relation)
        }
        return CatalogReplayResult(case.caseId, case.origin, rows)
    }

    companion object {
        fun sha256(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
    }
}
