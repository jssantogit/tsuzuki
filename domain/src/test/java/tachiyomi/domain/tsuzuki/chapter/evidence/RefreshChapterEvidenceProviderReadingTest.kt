package tachiyomi.domain.tsuzuki.chapter.evidence

import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttributeValue
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticEventName
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticMangaAllNetworkSource
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticOutcome
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticEvent
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticRecorder
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticSanitizer
import tachiyomi.domain.tsuzuki.integration.IntegrationRegistry
import tachiyomi.domain.tsuzuki.provider.ProviderId
import tachiyomi.domain.tsuzuki.provider.reading.CollectProviderReadingEvidence
import tachiyomi.domain.tsuzuki.provider.reading.NativeMangaDotInventoryPrefix
import tachiyomi.domain.tsuzuki.provider.reading.ProviderBindingRef
import tachiyomi.domain.tsuzuki.provider.reading.ProviderCursor
import tachiyomi.domain.tsuzuki.provider.reading.ProviderProvisionalCursorCheckpoint
import tachiyomi.domain.tsuzuki.provider.reading.ProviderProvisionalCursorProgress
import tachiyomi.domain.tsuzuki.provider.reading.ProviderReadingEvidenceCollection
import tachiyomi.domain.tsuzuki.provider.reading.ProviderReadingEvidenceSnapshot
import tachiyomi.domain.tsuzuki.provider.reading.ProviderTechnicalInventoryReceipt
import tachiyomi.domain.tsuzuki.provider.reading.evidenceProducerId

class RefreshChapterEvidenceProviderReadingTest {

    @Test
    fun `technical inventory receipt requires exact durable source generation without detachment`() {
        val titleId = "title-1"
        val ref = ProviderBindingRef(ProviderId("app.tsuzuki.mangaall"), "en", "mangadot:317")
        val progress = ProviderProvisionalCursorProgress(
            canonicalTitleId = titleId,
            ref = ref,
            providerVersionCode = 18L,
            configurationFingerprint = "active",
            expectedCursor = null,
            nextCursor = null,
            completedPages = 2,
            recordedAt = 80L,
            technicalInventory = ProviderTechnicalInventoryReceipt(42L, 2, 2),
        )
        fun row(key: String, time: Long = 42L) = ChapterEvidence(
            id = "evidence-$key",
            canonicalTitleId = titleId,
            producerKind = ProducerKind.PROVIDER,
            producerId = ref.evidenceProducerId(),
            externalChapterKey = key,
            rawLabel = "Chapter 1",
            rawNumber = 1.0,
            volume = null,
            title = null,
            observedAt = time,
            confidence = 0.95,
            authority = ChapterEvidenceAuthority.PROVIDER_PROVISIONAL,
            providerMetadata = ProviderEvidenceMetadata(language = "en"),
        )
        val rows = listOf(row("mangadot:uploads:1"), row("mangadot:uploads:2"))
        fun verifies(persisted: List<ChapterEvidence>, expected: List<ChapterEvidence> = rows) =
            verifiesFreshTechnicalInventory(titleId, progress, expected, persisted)

        verifies(rows) shouldBe true
        verifies(rows + row("mangadot:uploads:3", 41L)) shouldBe true
        verifies(rows.dropLast(1)) shouldBe false
        verifies(rows + row("mangadot:uploads:3")) shouldBe false
        verifies(rows + row("mangadot:uploads:3", 43L)) shouldBe false
        verifies(listOf(rows.first(), rows.first())) shouldBe false
        verifies(rows, listOf(rows.first(), rows.first())) shouldBe false
        verifies(rows, rows.map { it.copy(providerMetadata = ProviderEvidenceMetadata(language = "es")) }) shouldBe
            false
        verifies(rows, rows.map { it.copy(producerId = "other") }) shouldBe false
        verifies(rows.map { it.copy(rawLabel = "Different label") }) shouldBe false

        val prefix = NativeMangaDotInventoryPrefix(
            "0123456789abcdef",
            42L,
            listOf("mangadot:uploads:1"),
        )
        val resumed = progress.copy(
            expectedCursor = ProviderCursor("m1:317:en:0123456789abcdef:1"),
            terminalNativePrefix = prefix,
        )
        verifiesFreshTechnicalInventory(titleId, resumed, rows.drop(1), rows) shouldBe true
        verifiesFreshTechnicalInventory(titleId, resumed, rows.drop(1), rows.drop(1)) shouldBe false
        verifiesFreshTechnicalInventory(titleId, resumed, rows.take(1), rows) shouldBe false
        verifiesFreshTechnicalInventory(titleId, resumed, rows.drop(1), rows.map { it.copy(observedAt = 43L) }) shouldBe
            false
        val emptyTerminal = resumed.copy(
            technicalInventory = ProviderTechnicalInventoryReceipt(42L, 2, 1),
        )
        verifiesFreshTechnicalInventory(titleId, emptyTerminal, emptyList(), rows.take(1)) shouldBe true
        verifiesFreshTechnicalInventory(
            titleId,
            progress.copy(technicalInventory = null),
            rows,
            rows,
        ) shouldBe false
    }

    @Test
    fun `canonical refresh publishes complete SCRIPT Provider snapshots through provider reconciliation`() = runTest {
        val canonicalTitleId = "title-1"
        val producerId = "provider-binding:fixture"
        val evidence = ChapterEvidence(
            id = "provider-evidence-1",
            canonicalTitleId = canonicalTitleId,
            producerKind = ProducerKind.PROVIDER,
            producerId = producerId,
            externalChapterKey = "chapter-1",
            rawLabel = "Chapter 1",
            rawNumber = 1.0,
            volume = null,
            title = null,
            observedAt = 42L,
            confidence = 0.95,
            authority = ChapterEvidenceAuthority.PROVIDER_PROVISIONAL,
        )
        val collector = mockk<CollectProviderReadingEvidence>()
        stubProgressiveCollection(
            collector,
            canonicalTitleId,
            ProviderReadingEvidenceCollection(
                snapshots = listOf(
                    ProviderReadingEvidenceSnapshot(
                        producerId = producerId,
                        observedAt = 42L,
                        evidence = listOf(evidence),
                    ),
                ),
                bindingCount = 1,
                complete = true,
            ),
        )
        val registry = mockk<IntegrationRegistry>(relaxed = true)
        coEvery { registry.awaitReady() } returns Unit
        every { registry.chapterEvidenceProviders() } returns emptyList()
        val reconcile = mockk<ReconcileChapterEvidence>(relaxed = true)
        coEvery {
            reconcile.executeProviderSnapshotAndReport(canonicalTitleId, producerId, 42L, listOf(evidence))
        } returns ProviderInventoryReconciliation(listOf(evidence), emptyList(), emptyList())
        val refresh = RefreshChapterEvidence(
            registry = registry,
            reconcileChapterEvidence = reconcile,
            providerReadingEvidence = collector,
        )

        refresh.execute(canonicalTitleId).isSuccess shouldBe true

        coVerify(exactly = 1) {
            reconcile.executeProviderSnapshotAndReport(
                canonicalTitleId = canonicalTitleId,
                producerId = producerId,
                snapshotObservedAt = 42L,
                evidence = listOf(evidence),
            )
        }
    }

    @Test
    fun `incomplete Provider pages reconcile only additive provisional evidence without detaching support`() = runTest {
        val canonicalTitleId = "title-1"
        val evidence = ChapterEvidence(
            id = "provider-partial-1",
            canonicalTitleId = canonicalTitleId,
            producerKind = ProducerKind.PROVIDER,
            producerId = "provider-binding:fixture",
            externalChapterKey = "chapter-1",
            rawLabel = "Chapter 1",
            rawNumber = 1.0,
            volume = null,
            title = null,
            observedAt = 42L,
            confidence = 0.95,
            authority = ChapterEvidenceAuthority.PROVIDER_PROVISIONAL,
        )
        val collector = mockk<CollectProviderReadingEvidence>()
        stubProgressiveCollection(
            collector,
            canonicalTitleId,
            ProviderReadingEvidenceCollection(
                partialEvidence = listOf(evidence),
                bindingCount = 1,
                complete = false,
            ),
        )
        val registry = mockk<IntegrationRegistry>(relaxed = true)
        coEvery { registry.awaitReady() } returns Unit
        every { registry.chapterEvidenceProviders() } returns emptyList()
        val reconcile = mockk<ReconcileChapterEvidence>(relaxed = true)
        val events = mutableListOf<StructuredDiagnosticEvent>()
        val recorder = object : StructuredDiagnosticRecorder {
            override val sessionId = "00000000-0000-0000-0000-000000000001"
            override fun canonicalTitleReference(canonicalTitleId: String): String = "title-ref"
            override fun mihonMangaReference(mihonMangaId: Long): String = "manga-ref"
            override fun record(event: StructuredDiagnosticEvent) {
                events += event
            }
        }
        val refresh = RefreshChapterEvidence(registry, reconcile, collector, recorder)

        refresh.execute(canonicalTitleId).isSuccess shouldBe true
        val completed = events.single { it.name == DiagnosticEventName.CHAPTER_REFRESH_COMPLETED }
        completed.outcome shouldBe DiagnosticOutcome.PARTIAL
        completed.attributes["completed"] shouldBe DiagnosticAttributeValue.Flag(false)
        completed.attributes["item_count"] shouldBe DiagnosticAttributeValue.Number(1L)

        coVerify(exactly = 1) { reconcile.execute(canonicalTitleId, listOf(evidence)) }
        coVerify(exactly = 0) {
            reconcile.executeProviderSnapshotAndReport(any(), any(), any(), any())
        }
    }

    @Test
    fun `technical receipt requires additive write and readback before cursor publication`() = runTest {
        val titleId = "title-1"
        val ref = ProviderBindingRef(ProviderId("app.tsuzuki.mangaall"), "en", "mangadot:317")
        val progress = ProviderProvisionalCursorProgress(
            canonicalTitleId = titleId,
            ref = ref,
            providerVersionCode = 18L,
            configurationFingerprint = "active",
            expectedCursor = null,
            nextCursor = null,
            completedPages = 1,
            recordedAt = 80L,
            technicalInventory = ProviderTechnicalInventoryReceipt(42L, 1, 1),
        )
        val evidence = ChapterEvidence(
            id = "source-evidence",
            canonicalTitleId = titleId,
            producerKind = ProducerKind.PROVIDER,
            producerId = ref.evidenceProducerId(),
            externalChapterKey = "mangadot:uploads:1",
            rawLabel = "Chapter 1",
            rawNumber = 1.0,
            volume = null,
            title = null,
            observedAt = 42L,
            confidence = 0.95,
            authority = ChapterEvidenceAuthority.PROVIDER_PROVISIONAL,
            providerMetadata = ProviderEvidenceMetadata(language = "en"),
        )
        for (readbackSucceeds in listOf(true, false)) {
            val operations = mutableListOf<String>()
            val verified = if (readbackSucceeds) setOf(progress) else emptySet()
            val collector = mockk<CollectProviderReadingEvidence>()
            stubProgressiveCollection(
                collector,
                titleId,
                ProviderReadingEvidenceCollection(
                    partialEvidence = listOf(evidence),
                    cursorProgress = listOf(progress),
                    complete = false,
                ),
            )
            coEvery { collector.commitProvisionalCursors(listOf(progress), verified) } coAnswers {
                operations += "cursor"
                emptySet()
            }
            val reconcile = mockk<ReconcileChapterEvidence>(relaxed = true)
            coEvery { reconcile.execute(titleId, listOf(evidence)) } coAnswers { operations += "additive" }
            coEvery {
                reconcile.verifyTechnicalInventoryReceipts(titleId, listOf(progress), listOf(evidence))
            } coAnswers {
                operations += "readback"
                verified
            }
            val registry = mockk<IntegrationRegistry>(relaxed = true)
            coEvery { registry.awaitReady() } returns Unit
            every { registry.chapterEvidenceProviders() } returns emptyList()

            RefreshChapterEvidence(registry, reconcile, collector).execute(titleId).isSuccess shouldBe true

            operations shouldBe listOf("additive", "readback", "cursor")
            coVerify(exactly = 0) { reconcile.executeProviderSnapshotAndReport(any(), any(), any(), any()) }
        }
    }

    @Test
    fun `cursor commit follows durable complete snapshot and never follows a failed snapshot write`() = runTest {
        val titleId = "title-1"
        val producerId = "provider-binding:fixture"
        val progress = ProviderProvisionalCursorProgress(
            canonicalTitleId = titleId,
            ref = ProviderBindingRef(ProviderId("app.tsuzuki.mangaall"), "en", "mangadot:317"),
            providerVersionCode = 11L,
            configurationFingerprint = "active",
            expectedCursor = ProviderCursor("old"),
            nextCursor = ProviderCursor("next"),
            completedPages = 2,
            recordedAt = 42L,
        )
        for (writeSucceeds in listOf(true, false)) {
            val operations = mutableListOf<String>()
            val collector = mockk<CollectProviderReadingEvidence>()
            stubProgressiveCollection(
                collector,
                titleId,
                ProviderReadingEvidenceCollection(
                    snapshots = listOf(ProviderReadingEvidenceSnapshot(producerId, 42L, emptyList())),
                    cursorProgress = listOf(progress),
                ),
            )
            coEvery { collector.commitProvisionalCursors(listOf(progress)) } coAnswers {
                operations += "cursor"
                emptySet()
            }
            val reconcile = mockk<ReconcileChapterEvidence>(relaxed = true)
            coEvery { reconcile.executeProviderSnapshotAndReport(titleId, producerId, 42L, emptyList()) } coAnswers {
                operations += "snapshot"
                check(writeSucceeds) { "Simulated durable snapshot write failure" }
                ProviderInventoryReconciliation(emptyList(), emptyList(), emptyList())
            }
            val registry = mockk<IntegrationRegistry>(relaxed = true)
            coEvery { registry.awaitReady() } returns Unit
            every { registry.chapterEvidenceProviders() } returns emptyList()

            val result = RefreshChapterEvidence(registry, reconcile, collector).execute(titleId)

            result.isSuccess shouldBe writeSucceeds
            operations shouldBe if (writeSucceeds) listOf("snapshot", "cursor") else listOf("snapshot")
        }
    }

    @Test
    fun `resumed native snapshot falls back to additive evidence if durable prefix cannot be recovered`() = runTest {
        val titleId = "title-1"
        val ref = ProviderBindingRef(ProviderId("app.tsuzuki.mangaall"), "en", "mangadot:317")
        val generation = "0123456789abcdef"
        val checkpoint = ProviderProvisionalCursorCheckpoint(
            canonicalTitleId = titleId,
            ref = ref,
            providerVersionCode = 11L,
            configurationFingerprint = "active",
            nextCursor = ProviderCursor("m1:317:en:$generation:1"),
            completedPages = 1,
            nativePrefix = NativeMangaDotInventoryPrefix(generation, 42L, listOf("mangadot:uploads:1")),
        )
        val suffix = ChapterEvidence(
            id = "native-2",
            canonicalTitleId = titleId,
            producerKind = ProducerKind.PROVIDER,
            producerId = ref.evidenceProducerId(),
            externalChapterKey = "mangadot:uploads:2",
            rawLabel = "Chapter 2",
            rawNumber = 2.0,
            volume = null,
            title = null,
            observedAt = 42L,
            confidence = 0.95,
            authority = ChapterEvidenceAuthority.PROVIDER_PROVISIONAL,
            providerMetadata = ProviderEvidenceMetadata(language = "en"),
        )
        val progress = ProviderProvisionalCursorProgress(
            canonicalTitleId = titleId,
            ref = ref,
            providerVersionCode = 11L,
            configurationFingerprint = "active",
            expectedCursor = checkpoint.nextCursor,
            nextCursor = null,
            completedPages = 2,
            recordedAt = 80L,
        )
        for (authorized in listOf(true, false)) {
            val collector = mockk<CollectProviderReadingEvidence>(relaxed = true)
            stubProgressiveCollection(
                collector,
                titleId,
                ProviderReadingEvidenceCollection(
                    snapshots = listOf(
                        ProviderReadingEvidenceSnapshot(
                            producerId = ref.evidenceProducerId(),
                            observedAt = 42L,
                            evidence = listOf(suffix),
                            resumedFrom = checkpoint,
                        ),
                    ),
                    cursorProgress = listOf(progress),
                ),
            )
            coEvery { collector.canPublishResumedSnapshot(checkpoint) } returns authorized
            coEvery { collector.commitProvisionalCursors(listOf(progress)) } returns emptySet()
            val reconcile = mockk<ReconcileChapterEvidence>(relaxed = true)
            coEvery { reconcile.executeResumedProviderSnapshotAndReport(checkpoint, listOf(suffix)) } returns null
            val registry = mockk<IntegrationRegistry>(relaxed = true)
            coEvery { registry.awaitReady() } returns Unit
            every { registry.chapterEvidenceProviders() } returns emptyList()

            RefreshChapterEvidence(registry, reconcile, collector).execute(titleId).isSuccess shouldBe true

            coVerify(exactly = if (authorized) 1 else 0) {
                reconcile.executeResumedProviderSnapshotAndReport(checkpoint, listOf(suffix))
            }
            coVerify(exactly = if (authorized) 1 else 0) { reconcile.execute(titleId, listOf(suffix)) }
            coVerify(exactly = if (authorized) 1 else 0) { collector.commitProvisionalCursors(listOf(progress)) }
            coVerify(exactly = 0) { reconcile.executeProviderSnapshotAndReport(any(), any(), any(), any()) }
        }
    }

    @Test
    fun `empty complete Provider snapshot is still published so stale support can detach`() = runTest {
        val canonicalTitleId = "title-1"
        val producerId = "provider-binding:fixture"
        val collector = mockk<CollectProviderReadingEvidence>()
        stubProgressiveCollection(
            collector,
            canonicalTitleId,
            ProviderReadingEvidenceCollection(
                snapshots = listOf(
                    ProviderReadingEvidenceSnapshot(
                        producerId = producerId,
                        observedAt = 99L,
                        evidence = emptyList(),
                    ),
                ),
                bindingCount = 1,
                complete = true,
            ),
        )
        val registry = mockk<IntegrationRegistry>(relaxed = true)
        coEvery { registry.awaitReady() } returns Unit
        every { registry.chapterEvidenceProviders() } returns emptyList()
        val reconcile = mockk<ReconcileChapterEvidence>(relaxed = true)
        coEvery {
            reconcile.executeProviderSnapshotAndReport(canonicalTitleId, producerId, 99L, emptyList())
        } returns ProviderInventoryReconciliation(emptyList(), emptyList(), emptyList())
        val refresh = RefreshChapterEvidence(
            registry = registry,
            reconcileChapterEvidence = reconcile,
            providerReadingEvidence = collector,
        )

        refresh.execute(canonicalTitleId).isSuccess shouldBe true

        coVerify(exactly = 1) {
            reconcile.executeProviderSnapshotAndReport(
                canonicalTitleId = canonicalTitleId,
                producerId = producerId,
                snapshotObservedAt = 99L,
                evidence = emptyList(),
            )
        }
    }

    @Test
    fun `skipped complete generation does not publish chapters or commit its cursor even without detailed capture`() =
        runTest {
            val titleId = "title-1"
            val ref = ProviderBindingRef(ProviderId("app.tsuzuki.mangaall"), "en", "mangadot:317")
            val producerId = ref.evidenceProducerId()
            val progress = ProviderProvisionalCursorProgress(
                canonicalTitleId = titleId,
                ref = ref,
                providerVersionCode = 11L,
                configurationFingerprint = "active",
                expectedCursor = ProviderCursor("old"),
                nextCursor = null,
                completedPages = 2,
                recordedAt = 42L,
            )
            val collector = mockk<CollectProviderReadingEvidence>(relaxed = true)
            val inventory = ProviderReadingEvidenceCollection(
                snapshots = listOf(
                    ProviderReadingEvidenceSnapshot(producerId, 42L, emptyList(), bindingRef = ref),
                ),
                cursorProgress = listOf(progress),
            )
            var published: ProviderReadingEvidenceCollection? = null
            coEvery { collector.executeProgressively(titleId, any()) } coAnswers {
                val publish = secondArg<
                    suspend (ProviderReadingEvidenceCollection) -> ProviderReadingEvidenceCollection,
                    >()
                publish(inventory).also { published = it }
            }
            val registry = mockk<IntegrationRegistry>(relaxed = true)
            every { registry.chapterEvidenceProviders() } returns emptyList()
            val reconcile = mockk<ReconcileChapterEvidence>(relaxed = true)
            coEvery {
                reconcile.executeProviderSnapshotAndReport(titleId, producerId, 42L, emptyList())
            } returns null

            RefreshChapterEvidence(registry, reconcile, collector).execute(titleId).isSuccess shouldBe true

            val result = requireNotNull(published)
            result.complete shouldBe false
            result.snapshots shouldBe emptyList()
            result.cursorProgress shouldBe emptyList()
            coVerify(exactly = 0) { collector.commitProvisionalCursors(any()) }
        }

    @Test
    fun `detailed capture reports complete snapshot writes separately from skipped generations`() = runTest {
        val titleId = "title-1"
        val ref = ProviderBindingRef(ProviderId("app.tsuzuki.mangaall"), "en", "mangadot:317")
        val producerId = ref.evidenceProducerId()
        val evidence = ChapterEvidence(
            id = "evidence-1",
            canonicalTitleId = titleId,
            producerKind = ProducerKind.PROVIDER,
            producerId = producerId,
            externalChapterKey = "mangadot:uploads:1",
            rawLabel = "Chapter 1",
            rawNumber = 1.0,
            volume = null,
            title = null,
            observedAt = 42L,
            confidence = 0.95,
            authority = ChapterEvidenceAuthority.PROVIDER_PROVISIONAL,
            providerMetadata = ProviderEvidenceMetadata(language = "en"),
        )
        val snapshots = listOf(
            ProviderReadingEvidenceSnapshot(producerId, 42L, listOf(evidence), bindingRef = ref),
            ProviderReadingEvidenceSnapshot(producerId, 43L, emptyList(), bindingRef = ref),
            ProviderReadingEvidenceSnapshot(producerId, 41L, emptyList(), bindingRef = ref),
        )
        val collector = mockk<CollectProviderReadingEvidence>()
        stubProgressiveCollection(collector, titleId, ProviderReadingEvidenceCollection(snapshots = snapshots))
        val registry = mockk<IntegrationRegistry>(relaxed = true)
        every { registry.chapterEvidenceProviders() } returns emptyList()
        val reconcile = mockk<ReconcileChapterEvidence>(relaxed = true)
        coEvery {
            reconcile.executeProviderSnapshotAndReport(titleId, producerId, 42L, listOf(evidence))
        } returns ProviderInventoryReconciliation(
            listOf(evidence),
            listOf(PersistedChapterEvidence(evidence, "chapter-1")),
            emptyList(),
        )
        coEvery {
            reconcile.executeProviderSnapshotAndReport(titleId, producerId, 43L, emptyList())
        } returns ProviderInventoryReconciliation(
            emptyList(),
            emptyList(),
            listOf(PersistedChapterEvidence(evidence, null)),
        )
        coEvery {
            reconcile.executeProviderSnapshotAndReport(titleId, producerId, 41L, emptyList())
        } returns null
        val events = mutableListOf<StructuredDiagnosticEvent>()
        val recorder = object : StructuredDiagnosticRecorder {
            override val sessionId = "00000000-0000-0000-0000-000000000001"
            override val detailedCaptureActive = true
            override fun canonicalTitleReference(canonicalTitleId: String): String = "title-ref"
            override fun mihonMangaReference(mihonMangaId: Long): String = "manga-ref"
            override fun record(event: StructuredDiagnosticEvent) {
                events += event
            }
        }

        RefreshChapterEvidence(registry, reconcile, collector, recorder).execute(titleId).isSuccess shouldBe true

        val completed = events.single { it.name == DiagnosticEventName.CHAPTER_REFRESH_COMPLETED }
        completed.outcome shouldBe DiagnosticOutcome.PARTIAL
        completed.attributes["completed"] shouldBe DiagnosticAttributeValue.Flag(false)

        val results = events.filter { it.name == DiagnosticEventName.PROVIDER_READING_SNAPSHOT_RESULT }
        results.map { it.outcome } shouldBe listOf(
            DiagnosticOutcome.SUCCEEDED,
            DiagnosticOutcome.SUCCEEDED,
            DiagnosticOutcome.SKIPPED,
        )
        results.map { it.attributes["persisted_mapped_count"] } shouldBe listOf(
            DiagnosticAttributeValue.Number(1L),
            DiagnosticAttributeValue.Number(0L),
            DiagnosticAttributeValue.Number(0L),
        )
        results.map { it.attributes["persisted_detached_count"] } shouldBe listOf(
            DiagnosticAttributeValue.Number(0L),
            DiagnosticAttributeValue.Number(1L),
            DiagnosticAttributeValue.Number(0L),
        )
        results.forEach {
            it.attributes["mangaall_network_source"] shouldBe
                DiagnosticAttributeValue.Code(DiagnosticMangaAllNetworkSource.MANGADOT)
            it.attributes["language"] shouldBe DiagnosticAttributeValue.Text("en")
            (StructuredDiagnosticSanitizer.sanitize(it) != null) shouldBe true
        }
    }

    private fun stubProgressiveCollection(
        collector: CollectProviderReadingEvidence,
        titleId: String,
        collection: ProviderReadingEvidenceCollection,
    ) {
        coEvery { collector.executeProgressively(titleId, any()) } coAnswers {
            val publish = secondArg<
                suspend (ProviderReadingEvidenceCollection) -> ProviderReadingEvidenceCollection,
                >()
            publish(collection)
        }
    }
}
