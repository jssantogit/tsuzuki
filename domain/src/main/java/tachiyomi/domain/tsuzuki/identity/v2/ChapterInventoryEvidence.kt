package tachiyomi.domain.tsuzuki.identity.v2

import kotlinx.serialization.Serializable

@Serializable
enum class EditionVariant {
    BASE,
    COLOR,
    OMNIBUS,
    ADAPTATION,
    OTHER,
    UNKNOWN,
}

/** Edition evidence does not inherit work-level identity automatically. */
@Serializable
data class EditionEvidence(
    val ref: EvidenceRef,
    val work: EvidenceRef,
    val state: ObservationState,
    val variant: EditionVariant,
    val publishedLinks: Set<EvidenceRef> = emptySet(),
) {
    init {
        require(ref.entity == EvidenceEntity.EDITION && work.entity == EvidenceEntity.WORK)
        require(publishedLinks.size <= 16 && publishedLinks.all { it.entity == EvidenceEntity.EDITION })
        if (state != ObservationState.COMPLETE) require(publishedLinks.isEmpty())
    }
}

@Serializable
data class HidEvidence(
    val ref: EvidenceRef,
    val work: EvidenceRef?,
    val edition: EvidenceRef?,
    val language: String,
    val state: ObservationState,
) {
    init {
        require(ref.entity == EvidenceEntity.HID)
        require(work == null || work.entity == EvidenceEntity.WORK)
        require(edition == null || edition.entity == EvidenceEntity.EDITION)
        require(language.matches(Regex("[a-z]{2,3}(-[a-z0-9]{2,8})*")))
        require(edition == null || work != null)
        if (state != ObservationState.COMPLETE) require(edition == null)
    }
}

/** Exact release identity remains scoped to the originating HID and language. */
@Serializable
data class ReleaseEvidence(
    val ref: EvidenceRef,
    val rawLabel: String,
    val volume: Int? = null,
) {
    init {
        require(ref.entity == EvidenceEntity.RELEASE)
        require(rawLabel.length <= 512 && rawLabel.none(Char::isISOControl))
        require(volume == null || volume in 0..1_000_000)
    }
}

/**
 * One ordered source inventory. Terminal pagination is an observation, not
 * a declaration that the work is complete or every canonical chapter exists.
 */
@Serializable
data class ChapterInventoryEvidence(
    val hid: HidEvidence,
    val state: ObservationState,
    val terminalObserved: Boolean,
    val releases: List<ReleaseEvidence>,
) {
    init {
        require(releases.size <= 10_000)
        require(releases.all { it.ref.provider == hid.ref.provider })
        require(releases.map { it.ref }.distinct().size == releases.size)
        require(!terminalObserved || state == ObservationState.COMPLETE)
        if (state == ObservationState.COMPLETE) require(terminalObserved)
        if (state in setOf(ObservationState.UNAVAILABLE, ObservationState.NOT_OBSERVED)) {
            require(releases.isEmpty())
        }
    }
}

/** Explicitly reviewed correspondence, supplied independently of alignment. */
@Serializable
data class ChapterAnchor(
    val chapter: EvidenceRef,
    val leftHid: EvidenceRef,
    val leftRelease: EvidenceRef,
    val rightHid: EvidenceRef,
    val rightRelease: EvidenceRef,
) {
    init {
        require(chapter.entity == EvidenceEntity.CHAPTER)
        require(leftHid.entity == EvidenceEntity.HID && rightHid.entity == EvidenceEntity.HID)
        require(leftHid != rightHid)
        require(leftRelease.entity == EvidenceEntity.RELEASE && rightRelease.entity == EvidenceEntity.RELEASE)
        require(leftHid.provider == leftRelease.provider && rightHid.provider == rightRelease.provider)
    }
}

@Serializable
data class ChapterAlignmentReplay(
    val schemaVersion: Int = 1,
    val edition: EditionEvidence,
    val left: ChapterInventoryEvidence,
    val right: ChapterInventoryEvidence,
    val anchors: List<ChapterAnchor>,
) {
    init {
        require(schemaVersion == 1)
        require(left.hid.ref != right.hid.ref)
        require(anchors.size <= 256)
        require(anchors.map { it.chapter }.distinct().size == anchors.size)
        require(anchors.all { it.leftHid == left.hid.ref && it.rightHid == right.hid.ref })
    }
}
