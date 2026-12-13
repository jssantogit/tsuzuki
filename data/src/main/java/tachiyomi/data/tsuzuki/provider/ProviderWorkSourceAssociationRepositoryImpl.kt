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
import kotlinx.coroutines.flow.merge
import tachiyomi.data.Database
import tachiyomi.domain.tsuzuki.model.ExternalIdentity
import tachiyomi.domain.tsuzuki.provider.ProviderId
import tachiyomi.domain.tsuzuki.provider.reading.ProviderBindingRef
import tachiyomi.domain.tsuzuki.provider.reading.ProviderSourceEditionQualification
import tachiyomi.domain.tsuzuki.provider.reading.ProviderWorkSourceAssociation
import tachiyomi.domain.tsuzuki.provider.reading.ProviderWorkSourceAssociationRepository
import tachiyomi.domain.tsuzuki.provider.reading.ProviderWorkVerification
import tachiyomi.domain.tsuzuki.provider.reading.requireProviderCollectionIdentityCurrent
import java.security.MessageDigest

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class ProviderWorkSourceAssociationRepositoryImpl(
    private val database: Database,
) : ProviderWorkSourceAssociationRepository {

    override suspend fun observe(association: ProviderWorkSourceAssociation): Boolean = database.transactionWithResult {
        requireProviderCollectionIdentityCurrent(association.canonicalTitleId)
        val anchors = database.providerBibliographicAnchors(association.canonicalTitleId)
        database.tsuzuki_provider_work_sourcesQueries.observeTsuzukiProviderWorkSourceWithFingerprint(
            canonicalTitleId = association.canonicalTitleId,
            providerId = association.ref.providerId.value,
            facetId = association.ref.facetId.orEmpty(),
            externalWorkId = association.ref.externalWorkId,
            workVerification = association.workVerification.name,
            editionQualification = association.editionQualification.name,
            observedAt = association.observedAt,
            catalogIdentityFingerprint = catalogIdentityFingerprint(anchors),
        )
        // SQLite's source identity key guarantees that a rival title can never
        // silently steal this HID, even if two collectors race concurrently.
        val accepted = get(association.ref)?.canonicalTitleId == association.canonicalTitleId
        requireProviderCollectionIdentityCurrent(association.canonicalTitleId)
        accepted
    }

    override suspend fun get(ref: ProviderBindingRef): ProviderWorkSourceAssociation? {
        val row = database.tsuzuki_provider_work_sourcesQueries.getTsuzukiProviderWorkSource(
            providerId = ref.providerId.value,
            facetId = ref.facetId.orEmpty(),
            externalWorkId = ref.externalWorkId,
            mapper = ::mapAssociation,
        ).awaitAsOneOrNull() ?: return null
        return row.project(database.providerBibliographicAnchors(row.association.canonicalTitleId))
    }

    override suspend fun getByTitle(canonicalTitleId: String): List<ProviderWorkSourceAssociation> {
        val rows = database.tsuzuki_provider_work_sourcesQueries.getTsuzukiProviderWorkSourcesByTitle(
            canonicalTitleId = canonicalTitleId,
            mapper = ::mapAssociation,
        ).awaitAsList()
        if (rows.isEmpty()) return emptyList()
        val anchors = database.providerBibliographicAnchors(canonicalTitleId)
        return rows.map { it.project(anchors) }
    }

    override fun observeChanges(canonicalTitleId: String): Flow<Unit> = merge(
        database.tsuzuki_provider_work_sourcesQueries
            .getTsuzukiProviderWorkSourcesByTitle(canonicalTitleId, ::mapAssociation)
            .asFlow().map { Unit },
        database.tsuzuki_external_identitiesQueries
            .getTsuzukiExternalIdentitiesByTitle(canonicalTitleId, ::ExternalIdentity)
            .asFlow().map { Unit },
    )

    private data class AssociationRow(
        val association: ProviderWorkSourceAssociation,
        val fingerprint: String?,
    )

    private fun AssociationRow.project(anchors: List<ExternalIdentity>): ProviderWorkSourceAssociation {
        // Old research-only fingerprints must never be promoted as production attestations.
        if (fingerprint != null && !fingerprint.startsWith(FINGERPRINT_PREFIX)) {
            return association.copy(workVerification = ProviderWorkVerification.TITLE_UNVERIFIED)
        }
        val stale = if (fingerprint == null) {
            anchors.any { it.createdAt > association.observedAt }
        } else {
            fingerprint != catalogIdentityFingerprint(anchors)
        }
        if (!stale || association.workVerification == ProviderWorkVerification.AUTHOR_CONFLICT) return association
        return association.copy(
            workVerification = if (association.workVerification == ProviderWorkVerification.TITLE_UNVERIFIED) {
                ProviderWorkVerification.TITLE_UNVERIFIED
            } else {
                ProviderWorkVerification.CANONICAL_METADATA_UNVERIFIED
            },
            requiresBibliographicRevalidation = true,
        )
    }

    private fun mapAssociation(
        canonicalTitleId: String,
        providerId: String,
        facetId: String,
        externalWorkId: String,
        workVerification: String,
        editionQualification: String,
        observedAt: Long,
        catalogIdentityFingerprint: String?,
    ): AssociationRow = AssociationRow(
        association = ProviderWorkSourceAssociation(
            canonicalTitleId = canonicalTitleId,
            ref = ProviderBindingRef(
                providerId = ProviderId(providerId),
                facetId = facetId.ifBlank { null },
                externalWorkId = externalWorkId,
            ),
            workVerification = ProviderWorkVerification.entries.firstOrNull { it.name == workVerification }
                ?: ProviderWorkVerification.TITLE_UNVERIFIED,
            editionQualification = ProviderSourceEditionQualification.valueOf(editionQualification),
            observedAt = observedAt,
        ),
        fingerprint = catalogIdentityFingerprint,
    )

}

private const val FINGERPRINT_PREFIX = "catalog-v1:"

internal suspend fun Database.providerBibliographicAnchors(canonicalTitleId: String): List<ExternalIdentity> =
    tsuzuki_external_identitiesQueries
        .getTsuzukiExternalIdentitiesByTitle(canonicalTitleId, ::ExternalIdentity)
        .awaitAsList()
        .filter { it.verified && !it.provider.startsWith("app.tsuzuki.mangaall") }

internal fun catalogIdentityFingerprint(anchors: List<ExternalIdentity>): String {
    val payload = anchors.sortedWith(
        compareBy<ExternalIdentity> { it.provider }.thenBy { it.externalId }.thenBy { it.createdAt },
    ).joinToString("") {
        "${it.provider.length}:${it.provider}${it.externalId.length}:${it.externalId}:${it.createdAt};"
    }
    return FINGERPRINT_PREFIX + MessageDigest.getInstance("SHA-256")
        .digest(payload.encodeToByteArray()).joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
