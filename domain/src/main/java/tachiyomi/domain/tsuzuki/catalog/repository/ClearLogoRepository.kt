package tachiyomi.domain.tsuzuki.catalog.repository

import tachiyomi.domain.tsuzuki.catalog.model.CatalogTitleIdentity
import tachiyomi.domain.tsuzuki.catalog.model.ClearLogo

interface ClearLogoRepository {
    suspend fun resolve(identity: CatalogTitleIdentity): ClearLogo?
}
