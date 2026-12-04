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
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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

    private val retentionSweepMutex = Mutex()

    @Volatile
    private var retentionSweepComplete = false

    override suspend fun get(canonicalTitleId: String): CanonicalMetadataSnapshot? {
        ensureRetentionSweep()
        return getAfterRetentionSweep(canonicalTitleId)
    }

    private suspend fun getAfterRetentionSweep(canonicalTitleId: String): CanonicalMetadataSnapshot? {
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
        ensureRetentionSweep()
        val snapshots = mutableMapOf<String, CanonicalMetadataSnapshot>()
        canonicalTitleIds.distinct().chunked(MAX_BATCH_SIZE).forEach { ids ->
            val rows = database.tsuzuki_metadata_snapshotQueries
                .getManyTsuzukiMetadataSnapshots(ids) { titleId, fingerprint, payload, refreshedAt ->
                    SnapshotRow(titleId, fingerprint, payload, refreshedAt)
                }
                .awaitAsList()
            rows.forEach { row ->
                row.toRetainableSnapshotOrInvalidate()?.let { snapshot ->
                    snapshots[snapshot.canonicalTitleId] = snapshot
                }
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
                    val validSnapshots = mutableMapOf<String, CanonicalMetadataSnapshot>()
                    rows.forEach { row ->
                        row.toRetainableSnapshotOrInvalidate()?.let { snapshot ->
                            validSnapshots[snapshot.canonicalTitleId] = snapshot
                        }
                    }
                    validSnapshots
                }
        }
        val observed = combine(batches) { snapshots ->
            snapshots.fold(emptyMap<String, CanonicalMetadataSnapshot>()) { all, batch ->
                all + batch
            }
        }.distinctUntilChanged()
        return flow {
            ensureRetentionSweep()
            emitAll(observed)
        }
    }

    override suspend fun upsertIfNewer(snapshot: CanonicalMetadataSnapshot): CanonicalMetadataSnapshot {
        require(snapshot.metadata.allowsPersistentSnapshot()) {
            "Snapshot contains non-retainable provider metadata"
        }
        // Acquire the sweep lock before the database transaction, never in reverse order.
        ensureRetentionSweep()
        return database.transactionWithResult {
            val existing = getAfterRetentionSweep(snapshot.canonicalTitleId)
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

    private suspend fun ensureRetentionSweep() {
        if (retentionSweepComplete) return
        retentionSweepMutex.withLock {
            if (retentionSweepComplete) return@withLock
            database.tsuzuki_metadata_snapshotQueries
                .getAllTsuzukiMetadataSnapshots { titleId, fingerprint, payload, refreshedAt ->
                    SnapshotRow(titleId, fingerprint, payload, refreshedAt)
                }
                .awaitAsList()
                .forEach { row -> row.toRetainableSnapshotOrInvalidate() }
            retentionSweepComplete = true
        }
    }

    private suspend fun SnapshotRow.toRetainableSnapshotOrInvalidate(): CanonicalMetadataSnapshot? {
        val snapshot = try {
            toSnapshot().takeIf { it.metadata.allowsPersistentSnapshot() }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            null
        }
        if (snapshot == null) {
            // Never erase a newer, independently sourced replacement of this observed row.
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
