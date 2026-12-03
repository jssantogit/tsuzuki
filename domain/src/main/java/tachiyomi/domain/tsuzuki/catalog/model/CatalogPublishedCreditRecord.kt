package tachiyomi.domain.tsuzuki.catalog.model

/**
 * Result of retrieving public credits for one exact catalog detail.
 * Non-success states are evidence, not empty/verified creator lists.
 */
enum class CatalogPublishedCreditStatus {
    NOT_REQUESTED,
    VERIFIED,
    UNAVAILABLE,
    INCOMPLETE,
    ACCESS_STOP,
    RATE_LIMITED,
    TRANSIENT_FAILURE,
    FAILED,
}

/** Raw published staff roles attached to the exact catalog detail, not inferred work identity. */
data class CatalogPublishedCredit(
    val role: String,
    val name: String,
    val personExternalId: String? = null,
) {
    init {
        require(role.isNotBlank() && role.length <= 128 && role.none(Char::isISOControl))
        require(name.isNotBlank() && name.length <= 128 && name.none(Char::isISOControl))
        require(
            personExternalId == null || (
                personExternalId.isNotBlank() && personExternalId.length <= 512 &&
                    personExternalId.none(Char::isISOControl)
                ),
        )
    }
}

data class CatalogPublishedCreditRecord(
    val provider: String,
    val workExternalId: String,
    val credits: List<CatalogPublishedCredit>,
) {
    init {
        require(provider.matches(Regex("[a-z][a-z0-9.-]{0,127}")))
        require(workExternalId.isNotBlank() && workExternalId.length <= 512 && workExternalId.none(Char::isISOControl))
        require(credits.size <= 32 && credits.distinct().size == credits.size)
    }
}
