package tachiyomi.domain.tsuzuki.identity.v2

import kotlinx.serialization.Serializable

/** Credit presentation is evidence about a particular record, not a person crosswalk. */
@Serializable
enum class EditorialCreditRole {
    CREATOR,
    AUTHOR,
    SCRIPT,
    ARTIST,
    ASSISTANT,
    TRANSLATOR,
    EDITOR,
    UNSPECIFIED,
}

@Serializable
enum class EditorialCreditScope {
    ORIGINAL_WORK,
    EDITION,
    UNKNOWN,
}

@Serializable
enum class EditorialCreditCoverage {
    COMPLETE_DECLARED,
    PARTIAL,
    UNKNOWN,
}

@Serializable
data class EditorialCreditClaim(
    val role: EditorialCreditRole,
    val name: String,
    val publishedRole: String? = null,
    val person: EvidenceRef? = null,
) {
    init {
        require(name.isNotBlank() && name.length <= 128 && name.none(Char::isISOControl))
        require(
            publishedRole == null || (
                publishedRole.isNotBlank() && publishedRole.length <= 128 && publishedRole.none(Char::isISOControl)
                ),
        )
        require(person == null || person.entity == EvidenceEntity.PERSON)
    }
}

/**
 * Only the exact publisher/catalog detail record may attest scope or coverage.
 * Unknown roles and missing identifiers remain unknown; names never generate IDs.
 * This envelope is not part of the shipping v1 replay or Reader authorization.
 */
@Serializable
data class EditorialCreditPresentation(
    val record: EvidenceRef,
    val observedAt: Long,
    val scope: EditorialCreditScope,
    val coverage: EditorialCreditCoverage,
    val claims: List<EditorialCreditClaim>,
    val edition: EvidenceRef? = null,
) {
    init {
        require(record.entity == EvidenceEntity.WORK && observedAt >= 0)
        require(claims.size <= 32 && claims.distinct().size == claims.size)
        require((scope == EditorialCreditScope.EDITION) == (edition != null))
        require(
            edition == null || (
                edition.entity == EvidenceEntity.EDITION && edition.provider == record.provider
                ),
        )
    }
}

data class EditorialCreditProjection(
    val explicitWorkClaims: List<CreditEvidence>,
    val unprojectedClaims: List<EditorialCreditClaim>,
    val compositeEligible: Boolean,
)

/**
 * Diagnostic bridge to the legacy AUTHOR/ARTIST model. No inferred
 * CREATOR -> AUTHOR, SCRIPT -> AUTHOR, or edition -> work conversion.
 * Never directly mutate WorkEvidence or use this result as binding authority.
 */
class ProjectEditorialCredits {
    fun execute(presentation: EditorialCreditPresentation): EditorialCreditProjection {
        if (presentation.scope != EditorialCreditScope.ORIGINAL_WORK) {
            return EditorialCreditProjection(emptyList(), presentation.claims, false)
        }
        val mapped = mutableListOf<CreditEvidence>()
        val remaining = mutableListOf<EditorialCreditClaim>()
        for (claim in presentation.claims) {
            val role = when (claim.role) {
                EditorialCreditRole.AUTHOR -> CreditRole.AUTHOR
                EditorialCreditRole.ARTIST -> CreditRole.ARTIST
                else -> null
            }
            if (role == null) {
                remaining += claim
            } else {
                mapped += CreditEvidence(role, claim.name, claim.person)
            }
        }
        val distinct = mapped.distinct()
        val eligible = presentation.coverage == EditorialCreditCoverage.COMPLETE_DECLARED &&
            distinct.isNotEmpty() && distinct.size == mapped.size &&
            distinct.all { it.person != null } && remaining.isEmpty()
        return EditorialCreditProjection(distinct, remaining.toList(), eligible)
    }
}
