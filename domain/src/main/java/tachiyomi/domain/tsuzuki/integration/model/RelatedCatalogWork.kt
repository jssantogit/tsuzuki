package tachiyomi.domain.tsuzuki.integration.model

import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem

data class RelatedCatalogWork(
    val item: CatalogItem,
    val relationType: String? = null,
    val recommendationRating: Int? = null,
)
