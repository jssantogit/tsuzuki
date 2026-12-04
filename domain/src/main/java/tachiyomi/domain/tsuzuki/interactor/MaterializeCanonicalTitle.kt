package tachiyomi.domain.tsuzuki.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.tsuzuki.model.CanonicalIdentityState
import tachiyomi.domain.tsuzuki.model.CanonicalTitle
import tachiyomi.domain.tsuzuki.model.ExternalIdentity
import tachiyomi.domain.tsuzuki.repository.CanonicalTitleRepository
import java.util.UUID
import kotlin.time.Clock

class MaterializeCanonicalTitle internal constructor(
    private val repository: CanonicalTitleRepository,
    private val idFactory: () -> String,
    private val clock: () -> Long,
) {

    @Inject
    constructor(
        repository: CanonicalTitleRepository,
    ) : this(
        repository = repository,
        idFactory = { UUID.randomUUID().toString() },
        clock = { Clock.System.now().toEpochMilliseconds() },
    )

    suspend fun fromCatalog(
        displayTitle: String,
        provider: String,
        externalId: String,
        externalIds: Map<String, String> = emptyMap(),
    ): CanonicalTitle {
        require(provider.isNotBlank() && externalId.isNotBlank())
        require(!provider.equals("anilist", ignoreCase = true)) {
            "AniList-native identities cannot be persisted"
        }
        return repository.resolveCatalogIdentityAtomically {
            val primary = repository.getByExternalIdentity(provider, externalId)
            val claims = externalIds.filter { (key, value) -> key.isNotBlank() && value.isNotBlank() }
            val proposed = claims + (provider to externalId)
            val owners = proposed.mapNotNull { (key, value) ->
                if (key == provider) primary else repository.getByExternalIdentity(key, value)
            }.distinctBy(CanonicalTitle::id)

            val target = owners.singleOrNull()
            val conflicting = (claims[provider] != null && claims[provider] != externalId) ||
                owners.size > 1 || (target != null && !compatibleWithStoredIdentities(target, proposed))
            if (conflicting) {
                // Keep the native identity; never propagate ambiguous claims into storage.
                return@resolveCatalogIdentityAtomically primary ?: createPrimary(displayTitle, provider, externalId)
            }

            val resolved = target ?: createPrimary(displayTitle, provider, externalId)
            if (claims.isEmpty()) return@resolveCatalogIdentityAtomically resolved
            // Recheck after creation in case an atomic get-or-create returned a pre-existing title.
            if (!compatibleWithStoredIdentities(resolved, proposed)) {
                return@resolveCatalogIdentityAtomically primary ?: createPrimary(displayTitle, provider, externalId)
            }
            for ((key, value) in proposed) {
                val owner = repository.getByExternalIdentity(key, value)
                if (owner != null && owner.id != resolved.id) {
                    // The production transaction rolls back any changes on an ownership race.
                    error("Catalog identity ownership changed during reconciliation")
                }
                if (owner == null) {
                    repository.addExternalIdentity(
                        ExternalIdentity(
                            canonicalTitleId = resolved.id,
                            provider = key,
                            externalId = value,
                            verified = true,
                            createdAt = clock(),
                        ),
                    )
                }
            }
            resolved
        }
    }

    suspend fun replaceLegacyAniListDisplayTitleIfUnchanged(
        title: CanonicalTitle,
        displayTitle: String,
    ): CanonicalTitle {
        val normalized = displayTitle.trim()
        if (normalized.isEmpty() || normalized == title.displayTitle) return title
        val updatedAt = clock()
        val updated = repository.replaceLegacyAniListDisplayTitleIfUnchanged(
            canonicalTitleId = title.id,
            expectedDisplayTitle = title.displayTitle,
            newDisplayTitle = normalized,
            updatedAt = updatedAt,
        )
        return if (updated) {
            title.copy(displayTitle = normalized, updatedAt = updatedAt)
        } else {
            repository.getById(title.id) ?: title
        }
    }

    private suspend fun compatibleWithStoredIdentities(
        title: CanonicalTitle,
        proposed: Map<String, String>,
    ): Boolean {
        val stored = repository.getExternalIdentities(title.id)
        return (stored.map { it.provider to it.externalId } + proposed.toList())
            .groupBy({ it.first }, { it.second })
            .values.all { ids -> ids.distinct().size == 1 }
    }

    private suspend fun createPrimary(displayTitle: String, provider: String, externalId: String): CanonicalTitle {
        val now = clock()
        val title = CanonicalTitle(
            id = idFactory(),
            displayTitle = displayTitle,
            identityState = CanonicalIdentityState.RESOLVED,
            createdAt = now,
            updatedAt = now,
        )
        return repository.getOrCreateByExternalIdentity(
            title,
            ExternalIdentity(
                canonicalTitleId = title.id,
                provider = provider,
                externalId = externalId,
                verified = true,
                createdAt = now,
            ),
        )
    }

    suspend fun fromSource(displayTitle: String): CanonicalTitle {
        val now = clock()
        return CanonicalTitle(
            id = idFactory(),
            displayTitle = displayTitle,
            identityState = CanonicalIdentityState.SOURCE_ONLY,
            createdAt = now,
            updatedAt = now,
        ).also { repository.insert(it) }
    }
}
