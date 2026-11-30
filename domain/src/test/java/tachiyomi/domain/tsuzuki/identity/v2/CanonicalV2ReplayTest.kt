package tachiyomi.domain.tsuzuki.identity.v2

import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test

class CanonicalV2ReplayTest {
    private val anchor = EvidenceRef("mal", EvidenceEntity.WORK, "1")
    private val candidate = EvidenceRef("kitsu", EvidenceEntity.WORK, "2")
    private val missing = EvidenceRef("shikimori", EvidenceEntity.WORK, "3")
    private val evaluator = EvaluateCatalogReplay()

    private fun capture(linked: Boolean = true, complete: Boolean = true): ByteArray {
        val works = listOf(
            WorkEvidence(anchor, ObservationState.COMPLETE, 1, titles = setOf("Work")),
            WorkEvidence(
                candidate,
                ObservationState.COMPLETE,
                1,
                titles = setOf("Work"),
                publishedLinks = if (linked) setOf(anchor) else emptySet(),
            ),
        )
        val reports = works.map {
            CatalogCaptureReport(
                it.ref.provider,
                "Work",
                if (it.ref == candidate && !complete) CatalogCaptureState.PARTIAL else CatalogCaptureState.COMPLETE,
                1,
                setOf(it.ref),
                setOf(it.ref),
                setOf(it.ref),
            )
        }
        val input = CatalogEvidenceCapture(EvidenceReplay(works = works), reports)
        return Json.encodeToString(CatalogEvidenceCapture.serializer(), input).encodeToByteArray()
    }

    private fun case(bytes: ByteArray, oracle: List<ReplayWorkOracle>) = CatalogReplayCase(
        "synthetic-case",
        ReplayOrigin.SYNTHETIC,
        EvaluateCatalogReplay.sha256(bytes),
        anchor,
        oracle,
    )

    @Test
    fun `independent oracle measures correct and incorrect proposals`() {
        val bytes = capture()
        val yes = ReplayWorkOracle(candidate, ReplayOracleState.CONFIRMED, "synthetic oracle")
        val no = yes.copy(expected = ReplayOracleState.EXCLUDED)
        evaluator.execute(case(bytes, listOf(yes)), bytes).counts[ReplayVerdict.TRUE_POSITIVE] shouldBe 1
        evaluator.execute(case(bytes, listOf(no)), bytes).counts[ReplayVerdict.FALSE_POSITIVE] shouldBe 1
        val unlinked = capture(linked = false)
        evaluator.execute(case(unlinked, listOf(yes)), unlinked).counts[ReplayVerdict.FALSE_NEGATIVE] shouldBe 1
        evaluator.execute(case(unlinked, listOf(no)), unlinked).counts[ReplayVerdict.TRUE_NEGATIVE] shouldBe 1
    }

    @Test
    fun `unreviewed and unobserved are not correct answers`() {
        val bytes = capture()
        val oracle = ReplayWorkOracle(missing, ReplayOracleState.EXCLUDED, "synthetic oracle")
        val result = evaluator.execute(case(bytes, listOf(oracle)), bytes)
        result.counts[ReplayVerdict.UNREVIEWED_PROPOSAL] shouldBe 1
        result.counts[ReplayVerdict.NOT_REPLAYABLE] shouldBe 1
        result.counts[ReplayVerdict.TRUE_NEGATIVE] shouldBe 0
    }

    @Test
    fun `partial search is not a false negative or an exclusion`() {
        val bytes = capture(complete = false)
        val oracle = ReplayWorkOracle(candidate, ReplayOracleState.CONFIRMED, "synthetic oracle")
        evaluator.execute(case(bytes, listOf(oracle)), bytes).counts[ReplayVerdict.NOT_REPLAYABLE] shouldBe 1
        val unlinked = capture(linked = false, complete = false)
        val excluded = oracle.copy(expected = ReplayOracleState.EXCLUDED)
        evaluator.execute(case(unlinked, listOf(excluded)), unlinked).counts[ReplayVerdict.NOT_REPLAYABLE] shouldBe 1
    }

    @Test
    fun `altered capture and absent independent references fail closed`() {
        val bytes = capture()
        shouldThrow<IllegalArgumentException> {
            evaluator.execute(case(bytes, emptyList()), bytes + byteArrayOf(32))
        }
        shouldThrow<IllegalArgumentException> {
            ReplayWorkOracle(candidate, ReplayOracleState.CONFIRMED)
        }
    }

    @Test
    fun `replay result is deterministic and cannot claim live recovery`() {
        val bytes = capture()
        val input = case(bytes, emptyList())
        val result = evaluator.execute(input, bytes)
        evaluator.execute(input, bytes) shouldBe result
        result.origin shouldBe ReplayOrigin.SYNTHETIC
        result.counts[ReplayVerdict.UNREVIEWED_PROPOSAL] shouldBe 1
    }
}
