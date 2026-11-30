package tachiyomi.domain.tsuzuki.identity.v2

import kotlinx.serialization.Serializable

/** Stable, namespaced identity. A reading HID is never a catalog work ID. */
@Serializable
enum class EvidenceEntity {
    WORK,
    PERSON,
    EDITION,
    HID,
    CHAPTER,
    RELEASE,
}

@Serializable
data class EvidenceRef(
    val provider: String,
    val entity: EvidenceEntity,
    val id: String,
) {
    init {
        require(provider.matches(Regex("[a-z][a-z0-9.-]{0,127}")))
        require(id.isNotBlank() && id.length <= 512 && id.none { it.isISOControl() })
    }
}

@Serializable
enum class ObservationState {
    COMPLETE,
    PARTIAL,
    UNAVAILABLE,
    NOT_OBSERVED,
}

@Serializable
enum class WorkFormat {
    MANGA,
    MANHWA,
    MANHUA,
    ONE_SHOT,
    NOVEL,
    UNKNOWN,
}

@Serializable
enum class CreditRole {
    AUTHOR,
    ARTIST,
}

/** Only detail-published, role-scoped names and person identifiers. */
@Serializable
data class CreditEvidence(
    val role: CreditRole,
    val name: String,
    val person: EvidenceRef? = null,
) {
    init {
        require(name.isNotBlank() && name.length <= 128 && name.none { it.isISOControl() })
        require(person == null || person.entity == EvidenceEntity.PERSON)
    }
}

/** Direct claims published by this exact detail record; no inferred crosswalks. */
@Serializable
data class WorkEvidence(
    val ref: EvidenceRef,
    val state: ObservationState,
    val observedAt: Long,
    val titles: Set<String> = emptySet(),
    val nativeTitles: Set<String> = emptySet(),
    val format: WorkFormat = WorkFormat.UNKNOWN,
    val startYear: Int? = null,
    val credits: List<CreditEvidence> = emptyList(),
    val creditsComplete: Boolean = false,
    val publishedLinks: Set<EvidenceRef> = emptySet(),
    val edition: EvidenceRef? = null,
) {
    init {
        require(ref.entity == EvidenceEntity.WORK)
        require(observedAt >= 0)
        require(titles.size <= 32 && nativeTitles.size <= 16)
        require((titles + nativeTitles).all { it.isNotBlank() && it.length <= 256 && it.none(Char::isISOControl) })
        require(startYear == null || startYear in 1000..3000)
        require(credits.size <= 32)
        require(publishedLinks.size <= 16 && publishedLinks.all { it.entity == EvidenceEntity.WORK })
        require(edition == null || edition.entity == EvidenceEntity.EDITION)
        require(!creditsComplete || state == ObservationState.COMPLETE)
        if (state in setOf(ObservationState.UNAVAILABLE, ObservationState.NOT_OBSERVED)) {
            require(titles.isEmpty() && nativeTitles.isEmpty() && credits.isEmpty() && publishedLinks.isEmpty())
            require(format == WorkFormat.UNKNOWN && startYear == null && edition == null)
        }
    }
}

@Serializable
data class PersonEvidence(
    val ref: EvidenceRef,
    val state: ObservationState,
    val observedAt: Long,
    val names: Set<String> = emptySet(),
    val publishedLinks: Set<EvidenceRef> = emptySet(),
) {
    init {
        require(ref.entity == EvidenceEntity.PERSON && observedAt >= 0)
        require(names.size <= 32 && names.all { it.isNotBlank() && it.length <= 128 && it.none(Char::isISOControl) })
        require(publishedLinks.size <= 16 && publishedLinks.all { it.entity == EvidenceEntity.PERSON })
        if (state in setOf(ObservationState.UNAVAILABLE, ObservationState.NOT_OBSERVED)) {
            require(names.isEmpty() && publishedLinks.isEmpty())
        }
    }
}

/**
 * Transport-neutral replay envelope. Contains only normalized bibliographic facts.
 * No credentials, HTTP payloads, page URLs or user/library identifiers.
 */
@Serializable
data class EvidenceReplay(
    val schemaVersion: Int = 1,
    val works: List<WorkEvidence>,
    val people: List<PersonEvidence> = emptyList(),
) {
    init {
        require(schemaVersion == 1)
        require(works.size <= 128 && people.size <= 256)
        require(works.map { it.ref }.distinct().size == works.size)
        require(people.map { it.ref }.distinct().size == people.size)
    }
}
