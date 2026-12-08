package tachiyomi.domain.tsuzuki.catalog.model

/**
 * Identity evidence used to find a title logo. Names are intentionally excluded:
 * a logo is eligible only when a supported provider identifier maps to Wikidata.
 */
data class CatalogTitleIdentity(
    val format: CatalogItemFormat,
    val provider: String? = null,
    val providerId: String? = null,
    val externalIds: Map<String, String> = emptyMap(),
) {
    fun clearLogoIdentifiers(): List<ClearLogoExternalId>? {
        if (format !in ELIGIBLE_FORMATS) return null

        val values = mutableMapOf<String, String>()
        var conflict = false

        fun add(source: String, rawId: String) {
            val property = propertyFor(source) ?: return
            val id = when (property) {
                "P11501", "P14042", "P7886" -> rawId.trim().uppercase()
                else -> rawId.trim().lowercase()
            }
            val valid = when (property) {
                "P11149" -> MANGA_UPDATES_ID.matches(id)
                "P11348" -> SLUG_ID.matches(id)
                "P5849" -> DIGIT_ID.matches(id)
                "P11501" -> COMIC_WALKER_ID.matches(id)
                "P14042" -> DLSITE_ID.matches(id)
                "P7886" -> MEDIA_ARTS_ID.matches(id)
                else -> NUMERIC_ID.matches(id)
            }
            if (!valid) return
            val previous = values.putIfAbsent(property, id)
            if (previous != null && previous != id) conflict = true
        }

        if (provider != null && providerId != null) add(provider, providerId)
        externalIds.forEach { (source, id) -> add(source, id) }

        if (conflict) return null
        return values.entries
            .sortedBy { it.key }
            .map { (property, id) -> ClearLogoExternalId(property, id) }
    }

    fun clearLogoLookupKey(): String? {
        val identifiers = clearLogoIdentifiers()?.takeIf { it.isNotEmpty() } ?: return null
        return buildString {
            append(format.name)
            identifiers.forEach { identifier ->
                append('|')
                append(identifier.propertyId)
                append(':')
                append(identifier.value)
            }
        }
    }

    companion object {
        private val ELIGIBLE_FORMATS = setOf(
            CatalogItemFormat.MANGA,
            CatalogItemFormat.ONE_SHOT,
            CatalogItemFormat.MANHWA,
            CatalogItemFormat.MANHUA,
            CatalogItemFormat.DOUJIN,
            CatalogItemFormat.WEBTOON,
        )
        private val NUMERIC_ID = Regex("[1-9][0-9]*")
        private val MANGA_UPDATES_ID = Regex("[a-z0-9]{7}")
        private val SLUG_ID = Regex("[a-z0-9-]+")
        private val DIGIT_ID = Regex("[0-9]+")
        private val COMIC_WALKER_ID = Regex("KDCW_[A-Z]{2}[0-9]{2}[012]0[0-9]{4}0[123]0000_68")
        private val DLSITE_ID = Regex("[RV]J[0-9]+")
        private val MEDIA_ARTS_ID = Regex("[MC][0-9]+")

        private fun propertyFor(source: String): String? {
            val normalized = source.trim().lowercase()
                .substringAfterLast('.')
                .filter(Char::isLetterOrDigit)
            return when (normalized) {
                "mal", "myanimelist", "shikimori" -> "P4087"
                "anilist" -> "P8731"
                "kitsu" -> "P11494"
                "mangaupdates", "bakaupdates", "mu" -> "P11149"
                "animeplanet" -> "P11348"
                "bangumi", "bgm", "bgmtv" -> "P5732"
                "animeclick" -> "P5849"
                "bookwalker", "bookwalkerglobal" -> "P11363"
                "bookwalkerjp" -> "P11259"
                "comicwalker" -> "P11501"
                "dlsite" -> "P14042"
                "ebookjapan" -> "P11476"
                "mediaartsdb", "mediaartsdatabase" -> "P7886"
                "mediaartsdbmanga", "bunkacho" -> "P6369"
                "ann", "animenewsnetwork" -> "P1984"
                "mangabaka" -> "P14262"
                "mangaseek" -> "P11515"
                else -> null
            }
        }
    }
}

data class ClearLogoExternalId(
    val propertyId: String,
    val value: String,
)

fun CatalogItem.toCatalogTitleIdentity(): CatalogTitleIdentity = CatalogTitleIdentity(
    format = format,
    provider = provider,
    providerId = providerId,
    externalIds = externalIds,
)

fun catalogTitleIdentityFromMetadata(
    format: String?,
    externalIds: Map<String, String>,
): CatalogTitleIdentity {
    val parsedFormat = CatalogItemFormat.entries.firstOrNull { it.name.equals(format, ignoreCase = true) }
        ?: CatalogItemFormat.UNKNOWN
    return CatalogTitleIdentity(format = parsedFormat, externalIds = externalIds)
}
