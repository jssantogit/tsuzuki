package tachiyomi.domain.tsuzuki.identity.v2

import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test

class CanonicalV2AlignmentTest {
    private val work = EvidenceRef("mal", EvidenceEntity.WORK, "work")
    private val edition = EditionEvidence(
        EvidenceRef("editorial", EvidenceEntity.EDITION, "base"),
        work,
        ObservationState.COMPLETE,
        EditionVariant.BASE,
    )
    private val engine = AlignChapterEvidence()

    private fun inventory(provider: String, labels: List<String>, terminal: Boolean = true): ChapterInventoryEvidence =
        ChapterInventoryEvidence(
            HidEvidence(
                EvidenceRef(provider, EvidenceEntity.HID, "hid"),
                work,
                edition.ref,
                "en",
                ObservationState.COMPLETE,
            ),
            if (terminal) ObservationState.COMPLETE else ObservationState.PARTIAL,
            terminal,
            labels.mapIndexed { index, label ->
                ReleaseEvidence(EvidenceRef(provider, EvidenceEntity.RELEASE, "r$index"), label)
            },
        )

    private fun anchor(left: ChapterInventoryEvidence, right: ChapterInventoryEvidence, i: Int, j: Int) =
        ChapterAnchor(
            EvidenceRef("editorial", EvidenceEntity.CHAPTER, "c$i"),
            left.hid.ref,
            left.releases[i].ref,
            right.hid.ref,
            right.releases[j].ref,
        )

    private fun replay(
        leftLabels: List<String>,
        rightLabels: List<String>,
        points: List<Pair<Int, Int>>,
    ): ChapterAlignmentReplay {
        val left = inventory("mangadex", leftLabels)
        val right = inventory("mangadot", rightLabels)
        return ChapterAlignmentReplay(
            edition = edition,
            left = left,
            right = right,
            anchors = points.map { (i, j) -> anchor(left, right, i, j) },
        )
    }

    @Test
    fun `bounded alignment proposes exact interior releases and preserves unsupported ends`() {
        val input = replay(
            (1..6).map { "Chapter $it" },
            (1..7).map { "Chapter $it" },
            listOf(1 to 1, 4 to 4),
        )
        val result = engine.execute(input)
        result.state shouldBe AlignmentState.PROPOSED
        result.pairs.map { it.numericOffset } shouldBe listOf(0, 0)
        result.pairs.map { it.left.id } shouldBe listOf("r2", "r3")
        result.unsupportedLeft shouldBe 2
        result.unsupportedRight shouldBe 3
        val json = Json.encodeToString(ChapterAlignmentReplay.serializer(), input)
        engine.execute(Json.decodeFromString<ChapterAlignmentReplay>(json)) shouldBe result
    }

    @Test
    fun `number offset is only a proposal between independent anchors`() {
        val input = replay(
            (1..4).map { "Chapter $it" },
            (84..87).map { "Chapter $it" },
            listOf(0 to 0, 3 to 3),
        )
        engine.execute(input).pairs.map { it.numericOffset } shouldBe listOf(83, 83)
        engine.execute(input.copy(anchors = emptyList())).state shouldBe AlignmentState.INSUFFICIENT_ANCHORS
    }

    @Test
    fun `same numeric coverage without verified edition is insufficient`() {
        val input = replay(
            listOf("Chapter 1", "Chapter 2"),
            listOf("Chapter 1", "Chapter 2"),
            listOf(0 to 0, 1 to 1),
        )
        val changed = input.right.copy(hid = input.right.hid.copy(edition = null))
        engine.execute(input.copy(right = changed)).state shouldBe AlignmentState.EDITION_UNVERIFIED
        val foreign = input.right.copy(hid = input.right.hid.copy(language = "es"))
        engine.execute(input.copy(right = foreign)).state shouldBe AlignmentState.LANGUAGE_MISMATCH
    }

    @Test
    fun `gaps and fractional or semantic rows are never inferred as whole chapters`() {
        val cases = listOf(
            listOf("Chapter 1", "Chapter 3", "Chapter 4"),
            listOf("Chapter 1", "Chapter 2.5", "Chapter 4"),
            listOf("Chapter 1", "Extra", "Chapter 4"),
        )
        for (labels in cases) {
            val input = replay(labels, listOf("Chapter 1", "Chapter 2", "Chapter 4"), listOf(0 to 0, 2 to 2))
            engine.execute(input).pairs shouldBe emptyList()
        }
    }

    @Test
    fun `duplicate numbering and crossing anchors stay ambiguous`() {
        val repeated = replay(
            listOf("Chapter 1", "Chapter 2", "Chapter 2", "Chapter 3"),
            listOf("Chapter 1", "Chapter 2", "Chapter 3"),
            listOf(0 to 0, 3 to 2),
        )
        engine.execute(repeated).state shouldBe AlignmentState.AMBIGUOUS_SEQUENCE
        val crossing = replay(
            listOf("Chapter 1", "Chapter 2", "Chapter 3"),
            listOf("Chapter 1", "Chapter 2", "Chapter 3"),
            listOf(0 to 2, 2 to 0),
        )
        engine.execute(crossing).state shouldBe AlignmentState.INVALID_ANCHOR
    }

    @Test
    fun `volume contradiction cannot become an aligned release`() {
        val input = replay(
            (1..3).map { "Chapter $it" },
            (1..3).map { "Chapter $it" },
            listOf(0 to 0, 2 to 2),
        )
        val left = input.left.copy(releases = input.left.releases.map { it.copy(volume = 1) })
        val right = input.right.copy(
            releases = input.right.releases.mapIndexed { index, row ->
                row.copy(volume = if (index == 1) 2 else 1)
            },
        )
        engine.execute(input.copy(left = left, right = right)).pairs shouldBe emptyList()
    }

    @Test
    fun `same provider release IDs retain separate HID scopes in proposals`() {
        val left = inventory("mangadot", (1..3).map { "Chapter $it" })
        val right = left.copy(hid = left.hid.copy(ref = left.hid.ref.copy(id = "other-hid")))
        val input = ChapterAlignmentReplay(
            edition = edition,
            left = left,
            right = right,
            anchors = listOf(anchor(left, right, 0, 0), anchor(left, right, 2, 2)),
        )
        val pair = engine.execute(input).pairs.single()
        pair.left shouldBe pair.right
        pair.leftHid shouldBe left.hid.ref
        pair.rightHid shouldBe right.hid.ref
        pair.language shouldBe "en"
        pair.edition shouldBe edition.ref
    }

    @Test
    fun `partial inventory cannot extrapolate beyond verified segment`() {
        val input = replay(
            (1..4).map { "Chapter $it" },
            (1..4).map { "Chapter $it" },
            listOf(0 to 0, 2 to 2),
        )
        val partial = input.right.copy(state = ObservationState.PARTIAL, terminalObserved = false)
        val result = engine.execute(input.copy(right = partial))
        result.pairs.map { it.right.id } shouldBe listOf("r1")
        result.unsupportedRight shouldBe 1
    }
}
