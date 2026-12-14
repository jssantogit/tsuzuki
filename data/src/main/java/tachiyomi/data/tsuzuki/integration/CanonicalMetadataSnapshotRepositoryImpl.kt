package tachiyomi.data.tsuzuki.integration

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import tachiyomi.data.Database
import tachiyomi.data.subscribeToList
import tachiyomi.domain.tsuzuki.integration.IntegrationId
import tachiyomi.domain.tsuzuki.integration.model.allowsPersistentSnapshot
import tachiyomi.domain.tsuzuki.integration.repository.CanonicalMetadataSnapshot
import tachiyomi.domain.tsuzuki.integration.repository.CanonicalMetadataSnapshotRepository
import tachiyomi.domain.tsuzuki.model.ExternalIdentity

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class CanonicalMetadataSnapshotRepositoryImpl(
    private val database: Database,
) : CanonicalMetadataSnapshotRepository {

    override suspend fun get(canonicalTitleId: String): CanonicalMetadataSnapshot? {
        val row = database.tsuzuki_metadata_snapshotQueries
            .getTsuzukiMetadataSnapshot(canonicalTitleId) {
                    titleId,
                    configurationFingerprint,
                    payloadJson,
                    refreshedAt,
                ->
                SnapshotRow(titleId, configurationFingerprint, payloadJson, refreshedAt)
            }
            .awaitAsOneOrNull()
            ?: return null
        return row.toRetainableSnapshotOrInvalidate()
    }

    override suspend fun getMany(canonicalTitleIds: Collection<String>): Map<String, CanonicalMetadataSnapshot> {
        if (canonicalTitleIds.isEmpty()) return emptyMap()
        val snapshots = mutableMapOf<String, CanonicalMetadataSnapshot>()
        canonicalTitleIds.distinct().chunked(MAX_BATCH_SIZE).forEach { ids ->
            val rows = database.tsuzuki_metadata_snapshotQueries
                .getManyTsuzukiMetadataSnapshots(ids) { titleId, fingerprint, payload, refreshedAt ->
                    SnapshotRow(titleId, fingerprint, payload, refreshedAt)
                }
                .awaitAsList()
            rows.forEach { row ->
                val snapshot = row.toRetainableSnapshotOrInvalidate()
                if (snapshot != null) snapshots[snapshot.canonicalTitleId] = snapshot
            }
        }
        return snapshots
    }

    override fun observeMany(canonicalTitleIds: Collection<String>): Flow<Map<String, CanonicalMetadataSnapshot>> {
        if (canonicalTitleIds.isEmpty()) return flowOf(emptyMap())
        val batches = canonicalTitleIds.distinct().chunked(MAX_BATCH_SIZE).map { ids ->
            database.tsuzuki_metadata_snapshotQueries
                .getManyTsuzukiMetadataSnapshots(ids) { titleId, fingerprint, payload, refreshedAt ->
                    SnapshotRow(titleId, fingerprint, payload, refreshedAt)
                }
                .subscribeToList()
                .map { rows ->
                    rows.mapNotNull { row ->
                        row.toRetainableSnapshotOrInvalidate()
                    }.associateBy(CanonicalMetadataSnapshot::canonicalTitleId)
                }
        }
        return combine(batches) { snapshots ->
            snapshots.fold(emptyMap<String, CanonicalMetadataSnapshot>()) { all, batch ->
                all +
                    batch
            }
        }
            .distinctUntilChanged()
    }

    override suspend fun upsertIfNewer(snapshot: CanonicalMetadataSnapshot): CanonicalMetadataSnapshot =
        database.transactionWithResult {
            val existing = get(snapshot.canonicalTitleId)
            if (existing != null && existing.refreshedAt > snapshot.refreshedAt) {
                return@transactionWithResult existing
            }
            writeSnapshot(snapshot)
        }

    override suspend fun upsertIfIdentitiesCurrent(
        snapshot: CanonicalMetadataSnapshot,
        expectedVerifiedIdentities: List<ExternalIdentity>,
    ): CanonicalMetadataSnapshot? = database.transactionWithResult {
        val current = database.tsuzuki_external_identitiesQueries
            .getTsuzukiExternalIdentitiesByTitle(snapshot.canonicalTitleId, ::ExternalIdentity)
            .awaitAsList()
            .filter(ExternalIdentity::verified)
        if (current.toSet() != expectedVerifiedIdentities.toSet()) return@transactionWithResult null

        val activeIds = current.groupBy(ExternalIdentity::provider).mapNotNull { (provider, identities) ->
            identities.map(ExternalIdentity::externalId).distinct().singleOrNull()?.let {
                IntegrationId(provider) to it
            }
        }.toMap()
        if (!snapshot.metadata.allowsPersistentSnapshot() || snapshot.metadata.externalIds != activeIds) {
            return@transactionWithResult null
        }

        val existing = get(snapshot.canonicalTitleId)
        val ambiguous = current.groupBy(ExternalIdentity::provider).values.any { rows ->
            rows.map(ExternalIdentity::externalId).distinct().size > 1
        }
        if (!ambiguous && existing != null && existing.configurationFingerprint == snapshot.configurationFingerprint &&
            existing.metadata.externalIds == activeIds && existing.refreshedAt > snapshot.refreshedAt
        ) {
            return@transactionWithResult existing
        }
        // A newer timestamp from an obsolete identity set is not evidence of freshness.
        writeSnapshot(snapshot)
    }

    private suspend fun writeSnapshot(snapshot: CanonicalMetadataSnapshot): CanonicalMetadataSnapshot {
        require(snapshot.metadata.allowsPersistentSnapshot()) {
            "Snapshot contains invalid provider provenance"
        }
        database.tsuzuki_metadata_snapshotQueries.upsertTsuzukiMetadataSnapshot(
            canonicalTitleId = snapshot.canonicalTitleId,
            configurationFingerprint = snapshot.configurationFingerprint,
            payloadJson = CanonicalMetadataSnapshotJsonCodec.encode(snapshot.metadata),
            refreshedAt = snapshot.refreshedAt,
        )
        return snapshot
    }

    override suspend fun invalidateTitle(canonicalTitleId: String) {
        database.tsuzuki_metadata_snapshotQueries.deleteTsuzukiMetadataSnapshot(canonicalTitleId)
    }

    private data class SnapshotRow(
        val canonicalTitleId: String,
        val configurationFingerprint: String,
        val payloadJson: String,
        val refreshedAt: Long,
    )

    private suspend fun SnapshotRow.toRetainableSnapshotOrInvalidate(): CanonicalMetadataSnapshot? {
        val snapshot = try {
            toSnapshot().takeIf { it.metadata.allowsPersistentSnapshot() }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
        if (snapshot == null) {
            // The observed row may already have been replaced by a valid concurrent write.
            database.tsuzuki_metadata_snapshotQueries.deleteTsuzukiMetadataSnapshotIfUnchanged(
                canonicalTitleId = canonicalTitleId,
                configurationFingerprint = configurationFingerprint,
                payloadJson = payloadJson,
                refreshedAt = refreshedAt,
            )
        }
        return snapshot
    }

    private fun SnapshotRow.toSnapshot() = CanonicalMetadataSnapshot(
        canonicalTitleId = canonicalTitleId,
        configurationFingerprint = configurationFingerprint,
        metadata = CanonicalMetadataSnapshotJsonCodec.decode(payloadJson),
        refreshedAt = refreshedAt,
    )

    private companion object {
        const val MAX_BATCH_SIZE = 900
    }
}
