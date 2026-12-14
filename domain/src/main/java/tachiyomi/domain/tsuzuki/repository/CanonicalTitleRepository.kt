package tachiyomi.domain.tsuzuki.repository

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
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
    suspend fun getExternalIdentitiesByTitles(
        canonicalTitleIds: Collection<String>,
    ): Map<String, List<ExternalIdentity>> =
        canonicalTitleIds.distinct().associateWith { getExternalIdentities(it) }

    fun observeExternalIdentitiesByTitles(
        canonicalTitleIds: Collection<String>,
    ): Flow<Map<String, List<ExternalIdentity>>> =
        flow { emit(getExternalIdentitiesByTitles(canonicalTitleIds)) }

    /** Production repositories serialize identity preflight and writes in one transaction. */
    suspend fun resolveCatalogIdentityAtomically(resolve: suspend () -> CanonicalTitle): CanonicalTitle = resolve()

    suspend fun getOrCreateByExternalIdentity(
        title: CanonicalTitle,
        identity: ExternalIdentity,
    ): CanonicalTitle

    /**
     * Materialize a native catalog identity and attach its compatible published mappings.
     * Persistent implementations must run the complete operation in one transaction.
     * Never merge existing canonical titles or add a second external ID for the same provider.
     */
    suspend fun materializeCatalogIdentities(
        candidate: () -> CanonicalTitle,
        provider: String,
        externalId: String,
        externalIds: Map<String, String>,
        observedAt: Long,
    ): CanonicalTitle {
        require(provider.isNotBlank() && externalId.isNotBlank())
        val primary = provider to externalId
        val mappings = externalIds.filter { (key, value) -> key.isNotBlank() && value.isNotBlank() }
        val claims = if (mappings[provider]?.let { it != externalId } == true) {
            mapOf(primary)
        } else {
            mappings + primary
        }
        val owners = claims.entries.mapNotNull { (key, value) ->
            getByExternalIdentity(key, value)?.let { (key to value) to it }
        }.toMap()
        val primaryOwner = owners[primary]
        val distinctOwners = owners.values.distinctBy(CanonicalTitle::id)

        suspend fun compatible(title: CanonicalTitle): Boolean {
            val links = getExternalIdentities(title.id)
            val ownedClaims = owners.filterValues { it.id == title.id }.keys
            // An unverified existing link cannot authorize new mappings.
            if (ownedClaims.any { (key, value) ->
                    links.none { it.provider == key && it.externalId == value && it.verified }
                }
            ) {
                return false
            }
            return links.none { link -> claims[link.provider]?.let { it != link.externalId } == true }
        }

        val reusable = distinctOwners.singleOrNull()?.takeIf { compatible(it) }
        val resolved = when {
            primaryOwner != null -> primaryOwner
            reusable != null -> {
                addExternalIdentity(ExternalIdentity(reusable.id, provider, externalId, true, observedAt))
                reusable
            }
            else -> {
                val title = candidate()
                getOrCreateByExternalIdentity(
                    title,
                    ExternalIdentity(title.id, provider, externalId, true, observedAt),
                )
            }
        }

        // A bridge between already materialized works is unresolved. Keep native
        // ownership, without attaching even the previously unowned remainder.
        if (owners.values.any { it.id != resolved.id } || !compatible(resolved)) return resolved
        val current = getExternalIdentities(resolved.id)
        if (current.none { it.provider == provider && it.externalId == externalId && it.verified }) return resolved
        for ((key, value) in claims) {
            if (key == provider) continue
            val owner = getByExternalIdentity(key, value)
            if (owner != null && owner.id != resolved.id) return resolved
        }
        for ((key, value) in claims) {
            if (key != provider && getByExternalIdentity(key, value) == null) {
                addExternalIdentity(ExternalIdentity(resolved.id, key, value, true, observedAt))
            }
        }
        return resolved
    }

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

    /** Compare-and-set repair of legacy AniList-only display titles; unsupported stores fail closed. */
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
