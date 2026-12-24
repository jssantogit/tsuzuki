package eu.kanade.tachiyomi.provider.repository

import tachiyomi.core.provider.supplychain.EnrolledProviderRepository
import tachiyomi.core.provider.supplychain.ProviderArtifactStore
import tachiyomi.core.provider.supplychain.ProviderRepositoryEnrollment
import tachiyomi.core.provider.supplychain.ProviderRepositoryEnrollmentStore
import tachiyomi.core.provider.supplychain.ProviderRepositoryManager
import tachiyomi.core.provider.supplychain.ProviderRepositorySigningKey

/**
 * Smoke-only delivery of the signed MangaALL package that fixes live search
 * pagination. The official repository index on main still publishes code19.
 * First launch enrolls the official repository when needed, reads the smoke
 * branch index, and installs code 20 without a manual update step.
 */
class MangaAllSmokePackageUpdate(
    private val enrollmentStore: ProviderRepositoryEnrollmentStore,
    private val repositoryManager: ProviderRepositoryManager,
    private val artifactStore: ProviderArtifactStore,
) {
    suspend fun installIfNeeded() {
        val enrolled = enrollmentStore.get(REPOSITORY_ID) ?: officialEnrollment()
        if (enrolled.enrollment.indexUrl != SMOKE_INDEX_URL) {
            repositoryManager.enroll(
                enrolled.copy(
                    enrollment = enrolled.enrollment.copy(indexUrl = SMOKE_INDEX_URL),
                ),
            )
        } else if (enrollmentStore.get(REPOSITORY_ID) == null) {
            repositoryManager.enroll(enrolled)
        }
        val installed = artifactStore.current(PROVIDER_ID)
        if (installed != null && installed.versionCode >= SMOKE_VERSION_CODE) return
        val snapshot = repositoryManager.refresh(REPOSITORY_ID)
        val offered = snapshot.entries.singleOrNull { it.descriptor.providerId == PROVIDER_ID } ?: return
        if (offered.descriptor.versionCode < SMOKE_VERSION_CODE) return
        repositoryManager.install(REPOSITORY_ID, PROVIDER_ID)
    }

    private fun officialEnrollment() = EnrolledProviderRepository(
        displayName = "Tsuzuki Providers",
        enrollment = ProviderRepositoryEnrollment(
            repositoryId = REPOSITORY_ID,
            indexUrl = SMOKE_INDEX_URL,
            signingKey = ProviderRepositorySigningKey(
                keyId = "tsuzuki-provider-root-2026-02",
                publicKeyBase64 = SMOKE_PUBLIC_KEY,
            ),
        ),
    )

    private companion object {
        const val REPOSITORY_ID = "app.tsuzuki.providers"
        const val PROVIDER_ID = "app.tsuzuki.mangaall"
        const val SMOKE_VERSION_CODE = 20L
        const val SMOKE_PUBLIC_KEY =
            "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEbMgJgxuSDFzFOgh+kTtDlUAgVwh4dtXEz4J5" +
                "rn2udb1fdw7eKDHrkJBXP3l13k35/42i8NBs7pCGSCO3o75nnw=="
        const val SMOKE_INDEX_URL =
            "https://raw.githubusercontent.com/jssantogit/providers-tsuzuki/fix/smoke18-mangafire-search-pagination-0e02/dist/index.json"
    }
}
