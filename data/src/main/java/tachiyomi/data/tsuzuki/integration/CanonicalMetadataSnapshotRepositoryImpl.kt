package tachiyomi.data.tsuzuki.integration

import app.cash.sqldelight.async.coroutines.awaitAsList
import app.cash.sqldelight.async.coroutines.awaitAsOneOrNull
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesBinding
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.SingleIn
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import tachiyomi.data.Database
import tachiyomi.data.subscribeToList
import tachiyomi.domain.tsuzuki.integration.model.allowsPersistentSnapshot
import tachiyomi.domain.tsuzuki.integration.repository.CanonicalMetadataSnapshot
import tachiyomi.domain.tsuzuki.integration.repository.CanonicalMetadataSnapshotRepository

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
        return try {
            CanonicalMetadataSnapshot(
                canonicalTitleId = row.canonicalTitleId,
                configurationFingerprint = row.configurationFingerprint,
                metadata = CanonicalMetadataSnapshotJsonCodec.decode(row.payloadJson),
                refreshedAt = row.refreshedAt,
            ).takeIf { it.metadata.allowsPersistentSnapshot() }
        } catch (_: Exception) {
            invalidateTitle(canonicalTitleId)
            null
        }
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
                val snapshot = try {
                    row.toSnapshot().takeIf { it.metadata.allowsPersistentSnapshot() }
                } catch (_: Exception) {
                    null
                }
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
                        try {
                            row.toSnapshot().takeIf { it.metadata.allowsPersistentSnapshot() }
                        } catch (_: Exception) {
                            null
                        }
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
            require(snapshot.metadata.allowsPersistentSnapshot()) {
                "Snapshot contains non-retainable provider metadata"
            }
            val existing = get(snapshot.canonicalTitleId)
            if (existing != null && existing.refreshedAt > snapshot.refreshedAt) {
                return@transactionWithResult existing
            }
            database.tsuzuki_metadata_snapshotQueries.upsertTsuzukiMetadataSnapshot(
                canonicalTitleId = snapshot.canonicalTitleId,
                configurationFingerprint = snapshot.configurationFingerprint,
                payloadJson = CanonicalMetadataSnapshotJsonCodec.encode(snapshot.metadata),
                refreshedAt = snapshot.refreshedAt,
            )
            snapshot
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
