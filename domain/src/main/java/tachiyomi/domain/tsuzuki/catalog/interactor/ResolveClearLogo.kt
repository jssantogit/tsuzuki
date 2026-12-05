package tachiyomi.domain.tsuzuki.catalog.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.tsuzuki.catalog.model.CatalogTitleIdentity
import tachiyomi.domain.tsuzuki.catalog.model.ClearLogo
import tachiyomi.domain.tsuzuki.catalog.repository.ClearLogoRepository

@Inject
class ResolveClearLogo(
    private val repository: ClearLogoRepository,
) {
    suspend fun execute(identity: CatalogTitleIdentity): ClearLogo? = repository.resolve(identity)
}
