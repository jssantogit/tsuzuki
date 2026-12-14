package tachiyomi.domain.tsuzuki.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.tsuzuki.model.CanonicalIdentityState
import tachiyomi.domain.tsuzuki.model.CanonicalTitle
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
        require(!provider.equals("anilist", ignoreCase = true)) {
            "AniList-native identities cannot be persisted as canonical anchors"
        }
        return repository.materializeCatalogIdentities(
            candidate = {
                val now = clock()
                CanonicalTitle(
                    id = idFactory(),
                    displayTitle = displayTitle,
                    identityState = CanonicalIdentityState.RESOLVED,
                    createdAt = now,
                    updatedAt = now,
                )
            },
            provider = provider,
            externalId = externalId,
            externalIds = externalIds,
            observedAt = clock(),
        )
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
