package tachiyomi.data.tsuzuki.provider

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import app.cash.sqldelight.coroutines.asFlow
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import tachiyomi.data.Database
import tachiyomi.domain.tsuzuki.model.ExternalIdentity
import tachiyomi.domain.tsuzuki.provider.ProviderId
import tachiyomi.domain.tsuzuki.provider.reading.ProviderBindingAvailability
import tachiyomi.domain.tsuzuki.provider.reading.ProviderBindingRef
import tachiyomi.domain.tsuzuki.provider.reading.ProviderBindingVerification
import tachiyomi.domain.tsuzuki.provider.reading.ProviderReadingBinding
import tachiyomi.domain.tsuzuki.provider.reading.ProviderReadingBindingRepository
import tachiyomi.domain.tsuzuki.provider.reading.requireProviderCollectionIdentityCurrent

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class ProviderReadingBindingRepositoryImpl(
    private val database: Database,
) : ProviderReadingBindingRepository {

    override suspend fun get(
        canonicalTitleId: String,
        providerId: ProviderId,
        facetId: String?,
    ): ProviderReadingBinding? {
        val binding = database.tsuzuki_provider_bindingsQueries
            .getTsuzukiProviderBinding(
                canonicalTitleId = canonicalTitleId,
                providerId = providerId.value,
                facetId = facetId.orEmpty(),
                mapper = ::mapBinding,
            )
            .awaitAsOneOrNull() ?: return null
        return if (binding.isAutomaticMangaAll()) {
            binding.withCurrentAnchor(latestBibliographicAnchor(canonicalTitleId))
        } else {
            binding
        }
    }

    override suspend fun getByTitle(canonicalTitleId: String): List<ProviderReadingBinding> {
        val bindings = database.tsuzuki_provider_bindingsQueries
            .getTsuzukiProviderBindingsByTitle(
                canonicalTitleId = canonicalTitleId,
                mapper = ::mapBinding,
            )
            .awaitAsList()
        if (bindings.none { it.isAutomaticMangaAll() }) return bindings
        val latest = latestBibliographicAnchor(canonicalTitleId)
        return bindings.map { it.withCurrentAnchor(latest) }
    }

    private fun ProviderReadingBinding.isAutomaticMangaAll(): Boolean =
        ref.providerId.value == "app.tsuzuki.mangaall" && verification == ProviderBindingVerification.EXACT

    private fun ProviderReadingBinding.withCurrentAnchor(latest: Long?): ProviderReadingBinding =
        // Availability updates are not bibliographic attestations. A legacy binding
        // has no separate verification timestamp; use its conservative creation boundary.
        if (isAutomaticMangaAll()) copy(newerBibliographicAnchorAt = latest?.takeIf { it > createdAt }) else this

    private suspend fun latestBibliographicAnchor(canonicalTitleId: String): Long? =
        database.tsuzuki_external_identitiesQueries
            .getTsuzukiExternalIdentitiesByTitle(canonicalTitleId, ::ExternalIdentity)
            .awaitAsList()
            .filter { it.verified && !it.provider.startsWith("app.tsuzuki.mangaall") }
            .maxOfOrNull(ExternalIdentity::createdAt)

    override fun observeChanges(canonicalTitleId: String): Flow<Unit> =
        database.tsuzuki_provider_bindingsQueries
            .getTsuzukiProviderBindingsByTitle(canonicalTitleId, ::mapBinding)
            .asFlow().map { Unit }

    override suspend fun insertIfAbsent(binding: ProviderReadingBinding): Boolean = database.transactionWithResult {
        requireProviderCollectionIdentityCurrent(binding.canonicalTitleId)
        if (!associationOwnerMatches(binding)) return@transactionWithResult false
        database.tsuzuki_provider_bindingsQueries.insertTsuzukiProviderBindingIfAbsent(
            id = binding.id,
            canonicalTitleId = binding.canonicalTitleId,
            providerId = binding.ref.providerId.value,
            facetId = binding.ref.facetId.orEmpty(),
            externalWorkId = binding.ref.externalWorkId,
            verification = binding.verification.name,
            availability = binding.availability.name,
            createdAt = binding.createdAt,
            updatedAt = binding.updatedAt,
        )
        // The insert is one SQLite statement. A competing edition cannot be added to
        // the same canonical-title / Provider / facet slot between its check and write.
        val inserted = get(
            binding.canonicalTitleId,
            binding.ref.providerId,
            binding.ref.facetId,
        )?.id == binding.id
        requireProviderCollectionIdentityCurrent(binding.canonicalTitleId)
        inserted
    }

    override suspend fun upsert(binding: ProviderReadingBinding) = database.transaction {
        requireProviderCollectionIdentityCurrent(binding.canonicalTitleId)
        require(associationOwnerMatches(binding)) { "Provider work is associated to another canonical title" }
        database.tsuzuki_provider_bindingsQueries.upsertTsuzukiProviderBinding(
            id = binding.id,
            canonicalTitleId = binding.canonicalTitleId,
            providerId = binding.ref.providerId.value,
            facetId = binding.ref.facetId.orEmpty(),
            externalWorkId = binding.ref.externalWorkId,
            verification = binding.verification.name,
            availability = binding.availability.name,
            createdAt = binding.createdAt,
            updatedAt = binding.updatedAt,
        )
        requireProviderCollectionIdentityCurrent(binding.canonicalTitleId)
    }

    // The portfolio enforces ownership against existing bindings. Enforce the
    // inverse in the same SQLite transaction before creating or updating a binding.
    private suspend fun associationOwnerMatches(binding: ProviderReadingBinding): Boolean {
        val owner = database.tsuzuki_provider_work_sourcesQueries.getTsuzukiProviderWorkSource(
            providerId = binding.ref.providerId.value,
            facetId = binding.ref.facetId.orEmpty(),
            externalWorkId = binding.ref.externalWorkId,
            mapper = { titleId, _, _, _, _, _, _, _ -> titleId },
        ).awaitAsOneOrNull()
        return owner == null || owner == binding.canonicalTitleId
    }

    override suspend fun markUnavailable(bindingId: String, updatedAt: Long) {
        database.tsuzuki_provider_bindingsQueries.markTsuzukiProviderBindingUnavailable(
            id = bindingId,
            updatedAt = updatedAt,
        )
    }

    private fun mapBinding(
        id: String,
        canonicalTitleId: String,
        providerId: String,
        facetId: String,
        externalWorkId: String,
        verification: String,
        availability: String,
        createdAt: Long,
        updatedAt: Long,
    ) = ProviderReadingBinding(
        id = id,
        canonicalTitleId = canonicalTitleId,
        ref = ProviderBindingRef(
            providerId = ProviderId(providerId),
            facetId = facetId.ifBlank { null },
            externalWorkId = externalWorkId,
        ),
        verification = ProviderBindingVerification.valueOf(verification),
        availability = ProviderBindingAvailability.valueOf(availability),
        createdAt = createdAt,
        updatedAt = updatedAt,
    )
}
