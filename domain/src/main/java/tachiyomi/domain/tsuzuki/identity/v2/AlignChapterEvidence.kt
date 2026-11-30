package tachiyomi.domain.tsuzuki.identity.v2

import tachiyomi.domain.tsuzuki.chapter.interactor.ParseCanonicalChapterLabel
import tachiyomi.domain.tsuzuki.chapter.interactor.ParseCanonicalChapterVolume
import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapterType

enum class AlignmentState {
    PROPOSED,
    EDITION_UNVERIFIED,
    LANGUAGE_MISMATCH,
    INSUFFICIENT_ANCHORS,
    INVALID_ANCHOR,
    AMBIGUOUS_SEQUENCE,
}

data class AlignmentPair(
    val left: EvidenceRef,
    val right: EvidenceRef,
    val numericOffset: Int,
    val leftHid: EvidenceRef,
    val rightHid: EvidenceRef,
    val language: String,
    val edition: EvidenceRef,
) {
    init {
        require(left.entity == EvidenceEntity.RELEASE && right.entity == EvidenceEntity.RELEASE)
        require(leftHid.entity == EvidenceEntity.HID && rightHid.entity == EvidenceEntity.HID)
        require(leftHid != rightHid && leftHid.provider == left.provider && rightHid.provider == right.provider)
        require(edition.entity == EvidenceEntity.EDITION)
        require(language.matches(Regex("[a-z]{2,3}(-[a-z0-9]{2,8})*")))
    }
}

data class AlignmentResult(
    val state: AlignmentState,
    val pairs: List<AlignmentPair> = emptyList(),
    val unsupportedLeft: Int = 0,
    val unsupportedRight: Int = 0,
)

/**
 * Bounded, read-only alignment between independently established anchors.
 * No inferred chapter IDs, automatic edition association, extrapolation,
 * deletion, or Reader permission. Offsets are proposals, never rewrites.
 */
class AlignChapterEvidence {
    private val parser = ParseCanonicalChapterLabel()
    private val volumes = ParseCanonicalChapterVolume()

    fun execute(replay: ChapterAlignmentReplay): AlignmentResult {
        val left = replay.left
        val right = replay.right
        val edition = replay.edition
        if (edition.state != ObservationState.COMPLETE || edition.variant == EditionVariant.UNKNOWN ||
            left.hid.state != ObservationState.COMPLETE || right.hid.state != ObservationState.COMPLETE ||
            left.hid.work != edition.work || right.hid.work != edition.work ||
            left.hid.edition != edition.ref || right.hid.edition != edition.ref
        ) {
            return AlignmentResult(AlignmentState.EDITION_UNVERIFIED)
        }
        if (left.hid.language != right.hid.language) return AlignmentResult(AlignmentState.LANGUAGE_MISMATCH)
        if (replay.anchors.size < 2) return AlignmentResult(AlignmentState.INSUFFICIENT_ANCHORS)

        val l = left.releases.map(::parse)
        val r = right.releases.map(::parse)
        val leftIndex = left.releases.mapIndexed { index, release -> release.ref to index }.toMap()
        val rightIndex = right.releases.mapIndexed { index, release -> release.ref to index }.toMap()
        val anchors = mutableListOf<Pair<Int, Int>>()
        for (anchor in replay.anchors) {
            val i = leftIndex[anchor.leftRelease] ?: return AlignmentResult(AlignmentState.INVALID_ANCHOR)
            val j = rightIndex[anchor.rightRelease] ?: return AlignmentResult(AlignmentState.INVALID_ANCHOR)
            val a = l[i] ?: return AlignmentResult(AlignmentState.INVALID_ANCHOR)
            val b = r[j] ?: return AlignmentResult(AlignmentState.INVALID_ANCHOR)
            if (!compatibleVolume(a, b)) return AlignmentResult(AlignmentState.INVALID_ANCHOR)
            anchors += i to j
        }
        val ordered = anchors.sortedBy { it.first }
        if (ordered.zipWithNext().any { (a, b) -> a.first >= b.first || a.second >= b.second }) {
            return AlignmentResult(AlignmentState.INVALID_ANCHOR)
        }
        // Repeated whole chapter numbers may be multiple releases or volume
        // resets. Neither interpretation may be guessed from the ordering.
        if (l.filterNotNull().groupBy { it.number }.any { it.value.size > 1 } ||
            r.filterNotNull().groupBy { it.number }.any { it.value.size > 1 }
        ) {
            return AlignmentResult(AlignmentState.AMBIGUOUS_SEQUENCE)
        }
        val proposals = mutableListOf<AlignmentPair>()
        for ((a, b) in ordered.zipWithNext()) {
            val leftSegment = l.subList(a.first, b.first + 1)
            val rightSegment = r.subList(a.second, b.second + 1)
            if (leftSegment.size != rightSegment.size ||
                leftSegment.any { it == null } || rightSegment.any { it == null }
            ) {
                continue
            }
            val ls = leftSegment.filterNotNull()
            val rs = rightSegment.filterNotNull()
            if (!consecutive(ls) || !consecutive(rs)) continue
            val offset = rs.first().number - ls.first().number
            if (ls.zip(rs).any { (x, y) -> y.number - x.number != offset || !compatibleVolume(x, y) }) {
                continue
            }
            // Only interior rows are inferred; independently reviewed anchors
            // remain external evidence rather than generated alignments.
            for (index in 1 until ls.lastIndex) {
                proposals += AlignmentPair(
                    ls[index].release,
                    rs[index].release,
                    offset,
                    left.hid.ref,
                    right.hid.ref,
                    left.hid.language,
                    edition.ref,
                )
            }
        }
        val supportedLeft = ordered.size + proposals.size
        val supportedRight = ordered.size + proposals.size
        return AlignmentResult(
            AlignmentState.PROPOSED,
            proposals,
            left.releases.size - supportedLeft,
            right.releases.size - supportedRight,
        )
    }

    private data class WholeChapter(val release: EvidenceRef, val number: Int, val volume: Int?)

    private fun parse(release: ReleaseEvidence): WholeChapter? {
        val parsed = parser.execute(release.rawLabel)
        val identity = parsed.identity
        val number = identity.baseNumber ?: return null
        if (identity.type != CanonicalChapterType.REGULAR || number !in 1..1_000_000 ||
            identity.part != null || identity.alphaSuffix != null || identity.decimalFraction != null ||
            identity.numberingKind != null
        ) {
            return null
        }
        val assessment = volumes.assessSourceVolume(release.rawLabel, release.volume)
        if (assessment.rejection != null) return null
        return WholeChapter(release.ref, number, assessment.observedVolume)
    }

    private fun consecutive(rows: List<WholeChapter>): Boolean =
        rows.zipWithNext().all { (a, b) -> b.number == a.number + 1 }

    private fun compatibleVolume(a: WholeChapter, b: WholeChapter): Boolean =
        a.volume == null || b.volume == null || a.volume == b.volume
}
