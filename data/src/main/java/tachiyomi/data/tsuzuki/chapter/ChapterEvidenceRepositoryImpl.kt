package tachiyomi.data.tsuzuki.chapter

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
import tachiyomi.domain.tsuzuki.chapter.evidence.ChapterEvidence
import tachiyomi.domain.tsuzuki.chapter.evidence.ChapterEvidenceAuthority
import tachiyomi.domain.tsuzuki.chapter.evidence.ChapterEvidenceRepository
import tachiyomi.domain.tsuzuki.chapter.evidence.ChapterEvidenceSupportSnapshot
import tachiyomi.domain.tsuzuki.chapter.evidence.ChapterEvidenceWrite
import tachiyomi.domain.tsuzuki.chapter.evidence.PersistedChapterEvidence
import tachiyomi.domain.tsuzuki.chapter.evidence.ProducerKind
import tachiyomi.domain.tsuzuki.chapter.evidence.ProviderEvidenceMetadataCodec

@Inject
@SingleIn(AppScope::class)
@ContributesBinding(AppScope::class)
class ChapterEvidenceRepositoryImpl(
    private val database: Database,
) : ChapterEvidenceRepository {

    override suspend fun <T> withTransaction(block: suspend () -> T): T =
        database.transactionWithResult { block() }

    override suspend fun getByCanonicalTitleId(
        canonicalTitleId: String,
    ): List<PersistedChapterEvidence> {
        return database.tsuzuki_chapter_evidenceQueries
            .getTsuzukiChapterEvidenceByTitle(canonicalTitleId, ::mapEvidence)
            .awaitAsList()
    }

    override suspend fun getByMappedChapter(
        canonicalTitleId: String,
        canonicalChapterId: String,
    ): List<PersistedChapterEvidence> =
        database.tsuzuki_chapter_evidenceQueries
            .getTsuzukiChapterEvidenceByMappedChapter(canonicalChapterId, ::mapEvidence)
            .awaitAsList()
            .filter { it.evidence.canonicalTitleId == canonicalTitleId }

    override fun observeReadingChanges(canonicalTitleId: String, canonicalChapterId: String): Flow<Unit> =
        merge(
            database.tsuzuki_chapter_evidenceQueries
                .getTsuzukiChapterEvidenceByMappedChapter(canonicalChapterId, ::mapEvidence)
                .asFlow().map { Unit },
            database.tsuzuki_chapter_evidenceQueries
                .getProviderInventoryWatermarks(canonicalTitleId) { producerId, observedAt -> producerId to observedAt }
                .asFlow().map { Unit },
        )

    override suspend fun providerInventoryWatermarks(canonicalTitleId: String): Map<String, Long> =
        database.tsuzuki_chapter_evidenceQueries
            .getProviderInventoryWatermarks(canonicalTitleId) { producerId, observedAt -> producerId to observedAt }
            .awaitAsList()
            .toMap()

    override suspend fun markProviderInventoryComplete(
        canonicalTitleId: String,
        producerId: String,
        observedAt: Long,
    ) {
        database.tsuzuki_chapter_evidenceQueries.markProviderInventoryComplete(canonicalTitleId, producerId, observedAt)
    }

    override suspend fun getSupportSnapshot(canonicalTitleId: String): ChapterEvidenceSupportSnapshot {
        val rows = database.tsuzuki_chapter_evidenceQueries
            .getTsuzukiChapterEvidenceSupportByTitle(canonicalTitleId) {
                    producerKind,
                    producerId,
                    mappedCanonicalChapterId,
                ->
                SupportRow(producerKind, producerId, mappedCanonicalChapterId)
            }
            .awaitAsList()

        val mappedCanonicalChapterIds = rows.mapNotNullTo(linkedSetOf()) { it.mappedCanonicalChapterId }
        val addonMappedChapterIds = rows.asSequence()
            .filter { it.producerKind == ProducerKind.ADDON.name }
            .mapNotNull { row ->
                row.mappedCanonicalChapterId?.let { chapterId -> row.producerId to chapterId }
            }
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, chapterIds) -> chapterIds.toSet() }

        return ChapterEvidenceSupportSnapshot(
            mappedCanonicalChapterIds = mappedCanonicalChapterIds,
            addonMappedChapterIds = addonMappedChapterIds,
        )
    }

    override suspend fun getByProducerExternalKey(
        producerKind: ProducerKind,
        producerId: String,
        externalChapterKey: String,
    ): PersistedChapterEvidence? {
        return database.tsuzuki_chapter_evidenceQueries
            .getTsuzukiChapterEvidenceByProducerExternalKey(
                producerKind = producerKind.name,
                producerId = producerId,
                externalChapterKey = externalChapterKey,
                mapper = ::mapEvidence,
            )
            .awaitAsOneOrNull()
    }

    override suspend fun upsert(
        evidence: ChapterEvidence,
        mappedCanonicalChapterId: String?,
    ): PersistedChapterEvidence = upsertBatch(
        listOf(ChapterEvidenceWrite(evidence, mappedCanonicalChapterId)),
    ).single()

    override suspend fun upsertResolvedBatch(
        values: List<PersistedChapterEvidence>,
    ): List<PersistedChapterEvidence> = database.transactionWithResult {
        if (values.isEmpty()) return@transactionWithResult emptyList()
        val canonicalTitleIds = values.map { it.evidence.canonicalTitleId }.distinct()
        require(canonicalTitleIds.size == 1) { "Resolved chapter evidence batch must belong to one canonical title" }

        values.map { persisted ->
            val evidence = persisted.evidence
            val rawMetadata = resolvedMetadata(evidence, persisted.rawMetadata)
            database.tsuzuki_chapter_evidenceQueries.upsertTsuzukiChapterEvidence(
                id = evidence.id,
                canonicalTitleId = evidence.canonicalTitleId,
                producerKind = evidence.producerKind.name,
                producerId = evidence.producerId,
                externalChapterKey = evidence.externalChapterKey,
                rawLabel = evidence.rawLabel,
                rawNumber = evidence.rawNumber,
                volume = evidence.volume?.toLong(),
                title = evidence.title,
                observedAt = evidence.observedAt,
                confidence = evidence.confidence,
                authorityClass = evidence.authority.name,
                mappedCanonicalChapterId = persisted.mappedCanonicalChapterId,
                rawMetadata = rawMetadata,
            )
            persisted.copy(rawMetadata = rawMetadata)
        }
    }

    override suspend fun upsertBatch(writes: List<ChapterEvidenceWrite>): List<PersistedChapterEvidence> =
        database.transactionWithResult {
            if (writes.isEmpty()) return@transactionWithResult emptyList()
            val canonicalTitleIds = writes.map { it.evidence.canonicalTitleId }.distinct()
            require(canonicalTitleIds.size == 1) { "Chapter evidence batch must belong to one canonical title" }

            val existingByTitle = getByCanonicalTitleId(canonicalTitleIds.single())
            val byId = existingByTitle.associateByTo(linkedMapOf()) { it.evidence.id }
            val byExternalKey = existingByTitle.mapNotNull { persisted ->
                persisted.evidence.externalChapterKey?.let { key ->
                    ExternalEvidenceKey(
                        persisted.evidence.producerKind,
                        persisted.evidence.producerId,
                        key,
                    ) to persisted
                }
            }.toMap().toMutableMap()

            writes.map { write ->
                val evidence = write.evidence
                val externalKey = evidence.externalChapterKey?.let {
                    ExternalEvidenceKey(evidence.producerKind, evidence.producerId, it)
                }
                val existingByExternalKey = externalKey?.let(byExternalKey::get)
                val existing = existingByExternalKey ?: byId[evidence.id]
                val stableEvidence = if (existing != null) evidence.copy(id = existing.evidence.id) else evidence
                val rawMetadata = resolvedMetadata(stableEvidence, existing?.rawMetadata ?: byteArrayOf())

                database.tsuzuki_chapter_evidenceQueries.upsertTsuzukiChapterEvidence(
                    id = stableEvidence.id,
                    canonicalTitleId = stableEvidence.canonicalTitleId,
                    producerKind = stableEvidence.producerKind.name,
                    producerId = stableEvidence.producerId,
                    externalChapterKey = stableEvidence.externalChapterKey,
                    rawLabel = stableEvidence.rawLabel,
                    rawNumber = stableEvidence.rawNumber,
                    volume = stableEvidence.volume?.toLong(),
                    title = stableEvidence.title,
                    observedAt = stableEvidence.observedAt,
                    confidence = stableEvidence.confidence,
                    authorityClass = stableEvidence.authority.name,
                    mappedCanonicalChapterId = write.mappedCanonicalChapterId,
                    rawMetadata = rawMetadata,
                )

                val persisted = PersistedChapterEvidence(
                    evidence = stableEvidence,
                    mappedCanonicalChapterId = write.mappedCanonicalChapterId,
                    rawMetadata = rawMetadata,
                )
                existing?.evidence?.externalChapterKey?.let { previousKey ->
                    if (previousKey != stableEvidence.externalChapterKey) {
                        byExternalKey.remove(
                            ExternalEvidenceKey(
                                existing.evidence.producerKind,
                                existing.evidence.producerId,
                                previousKey,
                            ),
                        )
                    }
                }
                byId[stableEvidence.id] = persisted
                if (externalKey != null) byExternalKey[externalKey] = persisted
                persisted
            }
        }

    private fun mapEvidence(
        id: String,
        canonicalTitleId: String,
        producerKind: String,
        producerId: String,
        externalChapterKey: String?,
        rawLabel: String,
        rawNumber: Double?,
        volume: Long?,
        title: String?,
        observedAt: Long,
        confidence: Double,
        authorityClass: String,
        mappedCanonicalChapterId: String?,
        rawMetadata: ByteArray,
    ) = PersistedChapterEvidence(
        evidence = ChapterEvidence(
            id = id,
            canonicalTitleId = canonicalTitleId,
            producerKind = ProducerKind.valueOf(producerKind),
            producerId = producerId,
            externalChapterKey = externalChapterKey,
            rawLabel = rawLabel,
            rawNumber = rawNumber,
            volume = volume?.toInt(),
            title = title,
            observedAt = observedAt,
            confidence = confidence,
            authority = ChapterEvidenceAuthority.valueOf(authorityClass),
            providerMetadata = if (
                producerKind == ProducerKind.PROVIDER.name &&
                authorityClass == ChapterEvidenceAuthority.PROVIDER_PROVISIONAL.name
            ) {
                ProviderEvidenceMetadataCodec.decode(rawMetadata)
            } else {
                null
            },
        ),
        mappedCanonicalChapterId = mappedCanonicalChapterId,
        rawMetadata = rawMetadata,
    )

    private fun resolvedMetadata(evidence: ChapterEvidence, previousBytes: ByteArray): ByteArray {
        if (evidence.producerKind != ProducerKind.PROVIDER ||
            evidence.authority != ChapterEvidenceAuthority.PROVIDER_PROVISIONAL
        ) {
            return previousBytes
        }
        // Unknown BLOBs may contain private or third-party data. Do not
        // reinterpret, discard, or replace them, even with new observations.
        if (previousBytes.isNotEmpty() && !ProviderEvidenceMetadataCodec.isPortable(previousBytes)) {
            return previousBytes
        }
        return evidence.providerMetadata?.let(ProviderEvidenceMetadataCodec::encode) ?: byteArrayOf()
    }

    private data class SupportRow(
        val producerKind: String,
        val producerId: String,
        val mappedCanonicalChapterId: String?,
    )

    private data class ExternalEvidenceKey(
        val producerKind: ProducerKind,
        val producerId: String,
        val externalChapterKey: String,
    )
}
