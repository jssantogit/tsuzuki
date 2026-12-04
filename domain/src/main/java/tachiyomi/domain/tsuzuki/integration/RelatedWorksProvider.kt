package tachiyomi.domain.tsuzuki.integration

import tachiyomi.domain.tsuzuki.integration.model.RelatedCatalogWork

interface RelatedWorksProvider {
    val integrationId: IntegrationId

    suspend fun relatedWorks(externalId: String): Result<List<RelatedCatalogWork>>

    suspend fun recommendations(
        externalId: String,
        limit: Int = 20,
    ): Result<List<RelatedCatalogWork>>
}
