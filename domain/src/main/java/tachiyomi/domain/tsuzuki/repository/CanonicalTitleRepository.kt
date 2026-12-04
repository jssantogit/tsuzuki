package tachiyomi.domain.tsuzuki.repository

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import tachiyomi.domain.tsuzuki.model.CanonicalTitle
import tachiyomi.domain.tsuzuki.model.ExternalIdentity
import tachiyomi.domain.tsuzuki.model.MangaDexWorkAssociationRequest
import tachiyomi.domain.tsuzuki.model.MangaDexWorkAssociationResult
import tachiyomi.domain.tsuzuki.model.VerifiedInventoryWorkAssociationRequest
import tachiyomi.domain.tsuzuki.model.VerifiedInventoryWorkAssociationResult

interface CanonicalTitleRepository {
    suspend fun getById(id: String): CanonicalTitle?
    fun getByIdAsFlow(id: String): Flow<CanonicalTitle?>
    fun getAllAsFlow(): Flow<List<CanonicalTitle>> = flowOf(emptyList())
    suspend fun getByExternalIdentity(provider: String, externalId: String): CanonicalTitle?
    suspend fun getExternalIdentities(canonicalTitleId: String): List<ExternalIdentity> = emptyList()

    /** Production repositories must serialize catalog identity preflight and writes in one transaction. */
    suspend fun resolveCatalogIdentityAtomically(resolve: suspend () -> CanonicalTitle): CanonicalTitle = resolve()

    suspend fun getOrCreateByExternalIdentity(
        title: CanonicalTitle,
        identity: ExternalIdentity,
    ): CanonicalTitle
    suspend fun insert(title: CanonicalTitle)

    suspend fun upsert(title: CanonicalTitle) {
        val existing = getById(title.id)
        if (existing == null) {
            insert(title)
        } else {
            require(existing == title) {
                "Repository does not support updating an existing canonical title"
            }
        }
    }

    /** Replace only when persisted evidence attributes the current name exclusively to AniList. */
    suspend fun replaceLegacyAniListDisplayTitleIfUnchanged(
        canonicalTitleId: String,
        expectedDisplayTitle: String,
        newDisplayTitle: String,
        updatedAt: Long,
    ): Boolean = false

    suspend fun addExternalIdentity(identity: ExternalIdentity)

    /**
     * Transactional work-only association shared by inventory producers.
     * The default remains fail-closed for repositories without an implementation.
     */
    suspend fun associateVerifiedInventoryWorkIfCurrent(
        request: VerifiedInventoryWorkAssociationRequest,
        isAuthorized: () -> Boolean,
    ): VerifiedInventoryWorkAssociationResult =
        if (isAuthorized()) {
            VerifiedInventoryWorkAssociationResult.UNSUPPORTED
        } else {
            VerifiedInventoryWorkAssociationResult.REFUSED
        }

    /**
     * Associates one verified MangaDex work only when persisted permission and
     * the exact verified crosswalk are current; otherwise fails closed.
     */
    suspend fun associateMangaDexWorkIfCurrent(
        request: MangaDexWorkAssociationRequest,
        isAuthorized: () -> Boolean,
    ): MangaDexWorkAssociationResult =
        if (isAuthorized()) MangaDexWorkAssociationResult.UNSUPPORTED else MangaDexWorkAssociationResult.REFUSED
}
