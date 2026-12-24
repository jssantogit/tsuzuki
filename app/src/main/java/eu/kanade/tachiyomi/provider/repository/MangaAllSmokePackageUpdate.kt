package eu.kanade.tachiyomi.provider.repository

import tachiyomi.core.provider.supplychain.ProviderArtifactStore
import tachiyomi.core.provider.supplychain.ProviderRepositoryEnrollmentStore
import tachiyomi.core.provider.supplychain.ProviderRepositoryManager

/**
 * Smoke-only delivery of the signed MangaALL package that fixes live search
 * pagination. The official repository index on main still publishes code19.
 * This retargets the already enrolled official repository to the smoke branch
 * index, then installs the newer signed artifact when the catalog offers it.
 */
class MangaAllSmokePackageUpdate(
    private val enrollmentStore: ProviderRepositoryEnrollmentStore,
    private val repositoryManager: ProviderRepositoryManager,
    private val artifactStore: ProviderArtifactStore,
) {
    suspend fun installIfNeeded() {
        val enrolled = enrollmentStore.get(REPOSITORY_ID) ?: return
        if (enrolled.enrollment.indexUrl != SMOKE_INDEX_URL) {
            enrollmentStore.save(
                enrolled.copy(
                    enrollment = enrolled.enrollment.copy(indexUrl = SMOKE_INDEX_URL),
                ),
            )
        }
        val installed = artifactStore.current(PROVIDER_ID)
        if (installed != null && installed.versionCode >= SMOKE_VERSION_CODE) return
        val snapshot = repositoryManager.refresh(REPOSITORY_ID)
        val offered = snapshot.entries.singleOrNull { it.descriptor.providerId == PROVIDER_ID } ?: return
        if (offered.descriptor.versionCode < SMOKE_VERSION_CODE) return
        repositoryManager.install(REPOSITORY_ID, PROVIDER_ID)
    }

    private companion object {
        const val REPOSITORY_ID = "app.tsuzuki.providers"
        const val PROVIDER_ID = "app.tsuzuki.mangaall"
        const val SMOKE_VERSION_CODE = 20L
        const val SMOKE_INDEX_URL =
            "https://raw.githubusercontent.com/jssantogit/providers-tsuzuki/fix/smoke18-mangafire-search-pagination-0e02/dist/index.json"
    }
}
