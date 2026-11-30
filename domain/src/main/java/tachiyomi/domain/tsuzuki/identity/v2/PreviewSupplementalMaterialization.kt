package tachiyomi.domain.tsuzuki.identity.v2

/** Local editorial identity, never encoded as an ordinary chapter number. */
data class CanonicalSupplementalIdentity(
    val canonicalTitleId: String,
    val section: EditorialSection,
) {
    init {
        require(canonicalTitleId.isNotBlank())
    }

    /** Same versioned key as the SQLDelight candidate ledger. */
    val localKey: String
        get() = EvaluateCatalogReplay.sha256(
            listOf(
                "supplemental-section-v1",
                canonicalTitleId,
                section.work.provider,
                section.work.id,
                section.edition.provider,
                section.edition.id,
                section.sectionId,
            ).joinToString("") { "${it.length}:$it" }.encodeToByteArray(),
        )
}

/** Exact source release; observed numbers are descriptive, never canonical identity. */
data class SupplementalMaterializationUnit(
    val identity: CanonicalSupplementalIdentity,
    val sourceProvider: String,
    val hid: String,
    val language: String,
    val releaseId: String,
    val captureSha256: String,
)

/**
 * Host must independently validate title, edition, release content and the
 * review provenance. A structural match or a stored candidate is insufficient.
 * There is deliberately no production authority implementation.
 */
fun interface SupplementalMaterializationAuthority {
    fun approvedScope(canonicalTitleId: String): CaptureBoundSupplementalReview?
}

/** Read-only preflight: no canonical chapter writes, variant creation or Reader access. */
class PreviewSupplementalMaterialization(
    private val authority: SupplementalMaterializationAuthority = SupplementalMaterializationAuthority { null },
) {
    fun execute(
        canonicalTitleId: String,
        bytes: ByteArray,
        review: CaptureBoundSupplementalReview,
    ): List<SupplementalMaterializationUnit> {
        if (canonicalTitleId.isBlank()) return emptyList()
        if (authority.approvedScope(canonicalTitleId) != review) return emptyList()
        val inventory = review.scope.inventory
        val language = inventory.facet ?: return emptyList()
        val proposals = ProposeCaptureBoundSupplementalSections().execute(bytes, review)
        if (proposals.size != review.scope.reviews.size) return emptyList()
        val units = proposals.map { proposal ->
            SupplementalMaterializationUnit(
                identity = CanonicalSupplementalIdentity(canonicalTitleId, proposal.section),
                sourceProvider = inventory.provider,
                hid = proposal.hid,
                language = language,
                releaseId = proposal.releaseId,
                captureSha256 = review.captureSha256,
            )
        }
        // A revoked or replaced approval invalidates the entire preview.
        if (authority.approvedScope(canonicalTitleId) != review) return emptyList()
        return units
    }
}
