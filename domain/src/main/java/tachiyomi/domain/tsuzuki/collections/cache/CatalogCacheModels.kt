package tachiyomi.domain.tsuzuki.collections.cache

import tachiyomi.domain.tsuzuki.catalog.model.CatalogPage
import tachiyomi.domain.tsuzuki.collections.model.CollectionSortSelection
import tachiyomi.domain.tsuzuki.collections.query.QueryExpression

data class CatalogCacheKey(
    val providerId: String,
    val normalizedQueryKey: String,
    val sort: CollectionSortSelection,
    val rawOffset: Int,
    val pageSize: Int,
) {
    init {
        require(providerId.isNotBlank()) { "Cache providerId cannot be blank" }
        require(normalizedQueryKey.isNotBlank()) { "Cache query key cannot be blank" }
        require(rawOffset >= 0) { "Cache rawOffset cannot be negative" }
        require(pageSize > 0) { "Cache pageSize must be positive" }
    }

    companion object {
        const val NO_QUERY_KEY: String = "<no-query>"

        fun fromExpression(
            providerId: String,
            expression: QueryExpression?,
            sort: CollectionSortSelection,
            rawOffset: Int,
            pageSize: Int,
        ): CatalogCacheKey = CatalogCacheKey(
            providerId = providerId,
            normalizedQueryKey = expression?.normalizedKey() ?: NO_QUERY_KEY,
            sort = sort,
            rawOffset = rawOffset,
            pageSize = pageSize,
        )
    }
}

enum class CacheFreshness {
    FRESH,
    STALE,
}

sealed interface CatalogCacheLookup {
    data object Miss : CatalogCacheLookup

    data class Hit(
        val page: CatalogPage,
        val freshness: CacheFreshness,
        val fetchedAt: Long,
    ) : CatalogCacheLookup
}

fun classifyCacheWindow(
    now: Long,
    expiresAt: Long,
    staleUntil: Long,
): CacheFreshness? = when {
    now <= expiresAt -> CacheFreshness.FRESH
    now <= staleUntil -> CacheFreshness.STALE
    else -> null
}

fun safeCacheDeadline(
    base: Long,
    duration: Long,
): Long {
    require(duration >= 0) { "Cache duration cannot be negative" }
    return if (Long.MAX_VALUE - base < duration) Long.MAX_VALUE else base + duration
}

// Retention is separate from permission to fetch or display public metadata.
// A foreign target ID alone is not evidence that its target provider supplied the data.
fun CatalogCacheKey.allowsPersistentPage(page: CatalogPage? = null): Boolean =
    !providerId.isAniListSource() && page?.items.orEmpty().none { item ->
        item.provider.isAniListSource() ||
            item.titleEvidence.any { it.provider.isAniListSource() } ||
            item.metadataEvidence.any { it.provider.isAniListSource() } ||
            item.tagEvidence.any { it.provider.isAniListSource() } ||
            item.identityEvidence.any { it.sourceProvider.isAniListSource() } ||
            item.score?.provider?.isAniListSource() == true ||
            item.scores.any { it.provider.isAniListSource() } ||
            item.tsuzukiRating?.sources.orEmpty().any { it.providerId.isAniListSource() } ||
            item.titles.keys.any { it.equals("source:anilist", ignoreCase = true) }
    }

private fun String.isAniListSource(): Boolean = equals("anilist", ignoreCase = true)
