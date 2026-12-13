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
import tachiyomi.domain.tsuzuki.provider.ProviderId
import tachiyomi.domain.tsuzuki.provider.reading.ProviderBindingRef
import tachiyomi.domain.tsuzuki.provider.reading.ProviderSourceEditionQualification
import tachiyomi.domain.tsuzuki.provider.reading.ProviderWorkSourceAssociation
import tachiyomi.domain.tsuzuki.provider.reading.ProviderWorkSourceAssociationRepository
import tachiyomi.domain.tsuzuki.provider.reading.ProviderWorkVerification
import tachiyomi.domain.tsuzuki.provider.reading.requireProviderCollectionIdentityCurrent

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class ProviderWorkSourceAssociationRepositoryImpl(
    private val database: Database,
) : ProviderWorkSourceAssociationRepository {

    override suspend fun observe(association: ProviderWorkSourceAssociation): Boolean = database.transactionWithResult {
        requireProviderCollectionIdentityCurrent(association.canonicalTitleId)
        database.tsuzuki_provider_work_sourcesQueries.observeTsuzukiProviderWorkSource(
            canonicalTitleId = association.canonicalTitleId,
            providerId = association.ref.providerId.value,
            facetId = association.ref.facetId.orEmpty(),
            externalWorkId = association.ref.externalWorkId,
            workVerification = association.workVerification.name,
            editionQualification = association.editionQualification.name,
            observedAt = association.observedAt,
        )
        // SQLite's source identity key guarantees that a rival title can never
        // silently steal this HID, even if two collectors race concurrently.
        val accepted = get(association.ref)?.canonicalTitleId == association.canonicalTitleId
        requireProviderCollectionIdentityCurrent(association.canonicalTitleId)
        accepted
    }

    override suspend fun get(ref: ProviderBindingRef): ProviderWorkSourceAssociation? =
        database.tsuzuki_provider_work_sourcesQueries.getTsuzukiProviderWorkSource(
            providerId = ref.providerId.value,
            facetId = ref.facetId.orEmpty(),
            externalWorkId = ref.externalWorkId,
            mapper = ::mapAssociation,
        ).awaitAsOneOrNull()

    override suspend fun getByTitle(canonicalTitleId: String): List<ProviderWorkSourceAssociation> =
        database.tsuzuki_provider_work_sourcesQueries.getTsuzukiProviderWorkSourcesByTitle(
            canonicalTitleId = canonicalTitleId,
            mapper = ::mapAssociation,
        ).awaitAsList()

    override fun observeChanges(canonicalTitleId: String): Flow<Unit> =
        database.tsuzuki_provider_work_sourcesQueries
            .getTsuzukiProviderWorkSourcesByTitle(canonicalTitleId, ::mapAssociation)
            .asFlow().map { Unit }

    private fun mapAssociation(
        canonicalTitleId: String,
        providerId: String,
        facetId: String,
        externalWorkId: String,
        workVerification: String,
        editionQualification: String,
        observedAt: Long,
        catalogIdentityFingerprint: String?,
    ): ProviderWorkSourceAssociation = ProviderWorkSourceAssociation(
        canonicalTitleId = canonicalTitleId,
        ref = ProviderBindingRef(
            providerId = ProviderId(providerId),
            facetId = facetId.ifBlank { null },
            externalWorkId = externalWorkId,
        ),
        // Historical research-only or unknown statuses never grant Reader authority.
        // A newer production observation can replace them without losing the HID.
        workVerification = if (catalogIdentityFingerprint != null) {
            ProviderWorkVerification.TITLE_UNVERIFIED
        } else {
            ProviderWorkVerification.entries.firstOrNull { it.name == workVerification }
                ?: ProviderWorkVerification.TITLE_UNVERIFIED
        },
        editionQualification = ProviderSourceEditionQualification.valueOf(editionQualification),
        observedAt = observedAt,
    )
}
