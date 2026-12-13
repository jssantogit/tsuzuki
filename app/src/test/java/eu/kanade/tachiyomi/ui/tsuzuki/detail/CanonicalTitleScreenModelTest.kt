package eu.kanade.tachiyomi.ui.tsuzuki.detail

import eu.kanade.presentation.tsuzuki.detail.contextualChapters
import eu.kanade.tachiyomi.data.tsuzuki.diagnostics.RecordingChapterInventoryDiagnostics
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.tsuzuki.addon.AddonId
import tachiyomi.domain.tsuzuki.addon.model.InstalledAddon
import tachiyomi.domain.tsuzuki.addon.repository.AddonRepository
import tachiyomi.domain.tsuzuki.artwork.ResolveCanonicalArtwork
import tachiyomi.domain.tsuzuki.artwork.model.ResolvedCanonicalArtwork
import tachiyomi.domain.tsuzuki.chapter.diagnostics.ChapterInventoryDiagnosticStage
import tachiyomi.domain.tsuzuki.chapter.evidence.CanonicalChapterConfirmation
import tachiyomi.domain.tsuzuki.chapter.evidence.ChapterEvidence
import tachiyomi.domain.tsuzuki.chapter.evidence.ChapterEvidenceAuthority
import tachiyomi.domain.tsuzuki.chapter.evidence.ChapterEvidenceRepository
import tachiyomi.domain.tsuzuki.chapter.evidence.PersistedChapterEvidence
import tachiyomi.domain.tsuzuki.chapter.evidence.ProducerKind
import tachiyomi.domain.tsuzuki.chapter.evidence.ReconcileChapterEvidence
import tachiyomi.domain.tsuzuki.chapter.evidence.RefreshChapterEvidence
import tachiyomi.domain.tsuzuki.chapter.interactor.ChapterMutationGate
import tachiyomi.domain.tsuzuki.chapter.interactor.MaterializeInferredChapter
import tachiyomi.domain.tsuzuki.chapter.interactor.ParseCanonicalChapterLabel
import tachiyomi.domain.tsuzuki.chapter.inventory.GetIndependentInventorySnapshot
import tachiyomi.domain.tsuzuki.chapter.inventory.IndependentInventorySnapshot
import tachiyomi.domain.tsuzuki.chapter.inventory.IndependentInventorySourceSnapshot
import tachiyomi.domain.tsuzuki.chapter.inventory.InventoryFetchOutcome
import tachiyomi.domain.tsuzuki.chapter.inventory.InventoryKnowledge
import tachiyomi.domain.tsuzuki.chapter.inventory.InventoryScope
import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapter
import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapterType
import tachiyomi.domain.tsuzuki.chapter.model.ChapterVariant
import tachiyomi.domain.tsuzuki.chapter.repository.CanonicalChapterRepository
import tachiyomi.domain.tsuzuki.download.interactor.DownloadCanonicalChapter
import tachiyomi.domain.tsuzuki.download.interactor.GetCanonicalChapterDownloadState
import tachiyomi.domain.tsuzuki.download.model.CanonicalDownloadArtifact
import tachiyomi.domain.tsuzuki.download.model.CanonicalDownloadPreparation
import tachiyomi.domain.tsuzuki.download.repository.CanonicalDownloadRepository
import tachiyomi.domain.tsuzuki.download.service.CanonicalDownloadGateway
import tachiyomi.domain.tsuzuki.integration.ChapterEvidenceProvider
import tachiyomi.domain.tsuzuki.integration.DiscoveryProvider
import tachiyomi.domain.tsuzuki.integration.IntegrationId
import tachiyomi.domain.tsuzuki.integration.IntegrationRegistry
import tachiyomi.domain.tsuzuki.integration.MetadataProvider
import tachiyomi.domain.tsuzuki.integration.RatingsProvider
import tachiyomi.domain.tsuzuki.integration.SearchProvider
import tachiyomi.domain.tsuzuki.integration.TrackingProvider
import tachiyomi.domain.tsuzuki.integration.interactor.ResolveCanonicalMetadata
import tachiyomi.domain.tsuzuki.integration.model.ProvenancedMetadata
import tachiyomi.domain.tsuzuki.integration.model.ResolvedMetadata
import tachiyomi.domain.tsuzuki.integration.model.ResolvedRating
import tachiyomi.domain.tsuzuki.integration.model.TsuzukiRating
import tachiyomi.domain.tsuzuki.integration.model.TsuzukiRatingSource
import tachiyomi.domain.tsuzuki.library.model.LibraryTitle
import tachiyomi.domain.tsuzuki.metadata.ReportedChapterCount
import tachiyomi.domain.tsuzuki.metadata.interactor.RefreshReportedChapterCounts
import tachiyomi.domain.tsuzuki.metadata.repository.ReportedChapterCountRepository
import tachiyomi.domain.tsuzuki.model.CanonicalIdentityState
import tachiyomi.domain.tsuzuki.model.CanonicalLibraryEntry
import tachiyomi.domain.tsuzuki.model.CanonicalTitle
import tachiyomi.domain.tsuzuki.model.ExternalIdentity
import tachiyomi.domain.tsuzuki.reader.model.CanonicalChapterHistory
import tachiyomi.domain.tsuzuki.reader.model.CanonicalChapterHistoryUpdate
import tachiyomi.domain.tsuzuki.reader.model.CanonicalChapterProgress
import tachiyomi.domain.tsuzuki.reader.model.CanonicalReadingStart
import tachiyomi.domain.tsuzuki.reader.repository.CanonicalReadingRepository
import tachiyomi.domain.tsuzuki.reader.service.CanonicalReadingStartResolver
import tachiyomi.domain.tsuzuki.repository.CanonicalLibraryRepository
import tachiyomi.domain.tsuzuki.repository.CanonicalTitleRepository
import tachiyomi.domain.tsuzuki.source.interactor.ResolveCanonicalSourceManga

@OptIn(ExperimentalCoroutinesApi::class)
class CanonicalTitleScreenModelTest {

    private val dispatcher = StandardTestDispatcher()

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `cached detail exposes partial release evidence offline without fabricating readable chapters`() = runTest(
        dispatcher,
    ) {
        val snapshot = IndependentInventorySnapshot(
            knowledge = InventoryKnowledge.PARTIAL,
            sources = listOf(
                IndependentInventorySourceSnapshot(
                    scope = InventoryScope(
                        "title",
                        "mangadex",
                        "verified-work",
                        null,
                        "pt-br",
                        true,
                        false,
                    ),
                    knownIndividualClaims = 0,
                    releaseObservations = 80,
                    declaredTotals = setOf(120),
                    outcomes = setOf(InventoryFetchOutcome.EXHAUSTED),
                    latestObservedAt = 100L,
                ),
            ),
        )
        val inventory = mockk<GetIndependentInventorySnapshot>()
        coEvery { inventory.execute("title") } returns snapshot
        val model = readingModel(
            chapters = FakeChapterRepository(emptyList()),
            inventorySnapshot = inventory,
        )

        model.start("title")
        advanceUntilIdle()

        val state = model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>()
        state.independentInventory shouldBe snapshot
        state.chapters shouldBe emptyList()
        state.hasReadableChapters shouldBe false
    }

    @Test
    fun `smoke diagnostics refuse to overwrite an active manual capture`() = runTest(dispatcher) {
        val diagnostics = mockk<tachiyomi.domain.tsuzuki.chapter.diagnostics.ChapterInventoryDiagnostics>()
        every { diagnostics.tryStart("title") } returns null
        every { diagnostics.isRecordingAny() } returns true
        val model = readingModel(diagnostics = diagnostics)

        model.tryStartChapterDiagnostics("title") shouldBe ChapterDiagnosticsStartOutcome.ALREADY_RECORDING

        verify(exactly = 0) { diagnostics.start(any()) }
    }

    @Test
    fun `smoke diagnostics can start before the title refresh begins`() = runTest(dispatcher) {
        val diagnostics = RecordingChapterInventoryDiagnostics()
        val model = readingModel(diagnostics = diagnostics)

        model.tryStartChapterDiagnostics("title") shouldBe ChapterDiagnosticsStartOutcome.STARTED
        diagnostics.isRecording("title") shouldBe true

        model.stopChapterDiagnostics()
        diagnostics.isRecording("title") shouldBe false
    }

    @Test
    fun `failed optional inventory read cannot block existing canonical chapters`() = runTest(dispatcher) {
        val inventory = mockk<GetIndependentInventorySnapshot>()
        coEvery { inventory.execute("title") } throws IllegalStateException("corrupt optional ledger")
        val model = readingModel(inventorySnapshot = inventory)

        model.start("title")
        advanceUntilIdle()

        val state = model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>()
        state.independentInventory.knowledge shouldBe InventoryKnowledge.UNKNOWN
        state.chapters.map { it.chapter.id } shouldBe listOf("first")
    }

    @Test
    fun `reading state uses actual progress and canonical active identity`() = runTest(dispatcher) {
        val chapter = readingChapter("fraction", "10.5")
        val model = readingModel(
            chapters = FakeChapterRepository(listOf(chapter)),
            progress = listOf(CanonicalChapterProgress(chapter.id, lastPageRead = 4, updatedAt = 9)),
        )
        model.start("title")
        advanceUntilIdle()
        val loaded = model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>()
        loaded.hasReadingProgress shouldBe true
        loaded.activeChapterId shouldBe "fraction"
    }

    @Test
    fun `timestamp only and orphaned progress do not turn Start into Continue`() = runTest(dispatcher) {
        val model = readingModel(
            chapters = FakeChapterRepository(listOf(readingChapter("real", "Special"))),
            progress = listOf(
                CanonicalChapterProgress("real", updatedAt = 999),
                CanonicalChapterProgress("missing", read = true, updatedAt = 1000),
            ),
        )
        model.start("title")
        advanceUntilIdle()
        model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>().hasReadingProgress shouldBe false
    }

    @Test
    fun `timestamp-only late chapter does not move the never-started contextual rail`() = runTest(dispatcher) {
        val chapters = (1..9).map { index ->
            readingChapter("chapter-$index", index.toString()).copy(
                type = CanonicalChapterType.REGULAR,
                baseNumber = index,
            )
        }
        val model = readingModel(
            chapters = FakeChapterRepository(chapters),
            progress = listOf(CanonicalChapterProgress("chapter-8", updatedAt = 999)),
        )
        model.start("title")
        advanceUntilIdle()
        val loaded = model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>()
        loaded.hasReadingProgress shouldBe false
        loaded.activeChapterId shouldBe null
        contextualChapters(loaded.chapters, loaded.activeChapterId).map { it.chapter.id } shouldBe
            listOf("chapter-1", "chapter-2", "chapter-3", "chapter-4", "chapter-5")
    }

    @Test
    fun `completed real progress is Continue even without a partial chapter`() = runTest(dispatcher) {
        val model = readingModel(
            chapters = FakeChapterRepository(listOf(readingChapter("complete", "7"))),
            progress = listOf(CanonicalChapterProgress("complete", read = true)),
        )
        model.start("title")
        advanceUntilIdle()
        model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>().hasReadingProgress shouldBe true
    }

    @Test
    fun `first page checkpoint with a real variant is valid resume progress`() = runTest(dispatcher) {
        val model = readingModel(
            chapters = FakeChapterRepository(listOf(readingChapter("real", "0.5"))),
            progress = listOf(CanonicalChapterProgress("real", lastVariantId = "variant-real")),
        )
        model.start("title")
        advanceUntilIdle()
        model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>().hasReadingProgress shouldBe true
    }

    @Test
    fun `read CTA delegates to canonical resolver and opens its exact chapter identity`() = runTest(dispatcher) {
        val resolver = mockk<CanonicalReadingStartResolver>()
        coEvery { resolver.execute("title") } returns CanonicalReadingStart.Ready("special")
        val model = readingModel(
            chapters = FakeChapterRepository(
                listOf(readingChapter("first", "10"), readingChapter("special", "Special")),
            ),
            resolver = resolver,
        )
        model.start("title")
        advanceUntilIdle()
        val opened = mutableListOf<String>()
        model.startReading(opened::add)
        advanceUntilIdle()
        coVerify(exactly = 1) { resolver.execute("title") }
        opened shouldBe listOf("special")
        model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>().readingStartInProgress shouldBe false
    }

    @Test
    fun `Unavailable read start keeps Details usable and never opens Reader`() = runTest(dispatcher) {
        val resolver = mockk<CanonicalReadingStartResolver>()
        coEvery { resolver.execute("title") } returns CanonicalReadingStart.Unavailable("title")
        val model = readingModel(resolver = resolver)
        model.start("title")
        advanceUntilIdle()
        val opened = mutableListOf<String>()
        model.startReading(opened::add)
        advanceUntilIdle()
        opened shouldBe emptyList()
        model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>().readingStartInProgress shouldBe false
    }

    @Test
    fun `read resolver may materialize inventory after Details loaded empty`() = runTest(dispatcher) {
        val chapters = FakeChapterRepository(emptyList())
        val resolver = mockk<CanonicalReadingStartResolver>()
        coEvery { resolver.execute("title") } coAnswers {
            chapters.upsert(readingChapter("new-real", "3.5"))
            CanonicalReadingStart.Ready("new-real")
        }
        val model = readingModel(chapters = chapters, resolver = resolver)
        model.start("title")
        advanceUntilIdle()
        val opened = mutableListOf<String>()
        model.startReading(opened::add)
        advanceUntilIdle()
        opened shouldBe listOf("new-real")
    }

    @Test
    fun `read start rejects a resolver chapter belonging to another canonical title`() = runTest(dispatcher) {
        val foreign = readingChapter("foreign", "1").copy(canonicalTitleId = "other-title")
        val resolver = mockk<CanonicalReadingStartResolver>()
        coEvery { resolver.execute("title") } returns CanonicalReadingStart.Ready(foreign.id)
        val model = readingModel(chapters = FakeChapterRepository(listOf(foreign)), resolver = resolver)
        model.start("title")
        advanceUntilIdle()
        val opened = mutableListOf<String>()
        model.startReading(opened::add)
        advanceUntilIdle()
        opened shouldBe emptyList()
        model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>().title.id shouldBe "title"
    }

    @Test
    fun `no artwork and no chapters retain canonical textual title and Library actions`() = runTest(dispatcher) {
        val model = readingModel(chapters = FakeChapterRepository(emptyList()))
        model.start("title")
        advanceUntilIdle()
        val loaded = model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>()
        loaded.title.displayTitle shouldBe "Title"
        loaded.coverUrl shouldBe null
        loaded.sourceCover shouldBe null
        loaded.chapters shouldBe emptyList()
        loaded.hasReadingProgress shouldBe false
        model.addToLibrary()
        advanceUntilIdle()
        model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>()
            .libraryEntry?.canonicalTitleId shouldBe "title"
    }

    @Test
    fun `all seven native ratings retain their own brands values and scales`() = runTest(dispatcher) {
        val nativeRatings = listOf(
            ProvenancedMetadata(ResolvedRating(4.5, 5.0), IntegrationId("kitsu")),
            ProvenancedMetadata(ResolvedRating(86.0, 100.0), IntegrationId("anilist")),
            ProvenancedMetadata(ResolvedRating(8.2, 10.0), IntegrationId("mal")),
            ProvenancedMetadata(ResolvedRating(8.9, 10.0), IntegrationId("mangaupdates")),
            ProvenancedMetadata(ResolvedRating(3.5, 5.0), IntegrationId("provider-five")),
            ProvenancedMetadata(ResolvedRating(92.0, 100.0), IntegrationId("provider-six")),
            ProvenancedMetadata(ResolvedRating(7.5, 10.0), IntegrationId("provider-seven")),
        )
        val metadata = mockk<ResolveCanonicalMetadata>()
        every { metadata.observeTransferredRatings(any()) } returns emptyFlow()
        coEvery { metadata.cached("title") } returns null
        coEvery { metadata.execute("title", any()) } returns Result.success(ResolvedMetadata(ratings = nativeRatings))
        val model = readingModel(metadata = metadata)
        model.start("title")
        advanceUntilIdle()
        model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>().ratings shouldBe
            nativeRatings.map { CanonicalProviderRating(it.providerId.value, it.value.value, it.value.maxValue) }
    }

    @Test
    fun `successful rating refresh clears obsolete aggregate and vote count before chapters complete`() = runTest(
        dispatcher,
    ) {
        val previous = ResolvedMetadata(
            ratings = listOf(
                ProvenancedMetadata(ResolvedRating(8.7, 10.0, 100), IntegrationId("mal")),
                ProvenancedMetadata(ResolvedRating(80.0, 100.0, 200), IntegrationId("kitsu")),
            ),
            tsuzukiRating = TsuzukiRating(
                value = 8.35,
                sources = listOf(
                    TsuzukiRatingSource("mal", 8.7, 10.0, 100),
                    TsuzukiRatingSource("kitsu", 80.0, 100.0, 200),
                ),
            ),
        )
        val current = ResolvedMetadata(
            ratings = listOf(ProvenancedMetadata(ResolvedRating(8.4, 10.0), IntegrationId("mal"))),
        )
        val metadataGate = CompletableDeferred<Unit>()
        val chapterGate = CompletableDeferred<Unit>()
        val metadata = mockk<ResolveCanonicalMetadata>()
        every { metadata.observeTransferredRatings(any()) } returns emptyFlow()
        coEvery { metadata.cached("title") } returns previous
        coEvery { metadata.execute("title", any()) } coAnswers {
            metadataGate.await()
            Result.success(current)
        }
        val chapterRefresh = mockk<RefreshChapterEvidence>()
        coEvery { chapterRefresh.executeProgressively("title", any(), any()) } coAnswers {
            chapterGate.await()
            Result.failure(IllegalStateException("Chapter refresh failed"))
        }
        val model = readingModel(metadata = metadata, chapterRefresh = chapterRefresh)

        model.start("title")
        runCurrent()
        val cached = model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>()
        cached.ratings.size shouldBe 2
        cached.ratingVoteCount shouldBe 100
        cached.tsuzukiRating shouldBe previous.tsuzukiRating

        metadataGate.complete(Unit)
        runCurrent()
        val updated = model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>()
        updated.ratings.map { it.providerId } shouldBe listOf("mal")
        updated.ratingValue shouldBe 8.4
        updated.ratingVoteCount shouldBe null
        updated.tsuzukiRating shouldBe null

        chapterGate.complete(Unit)
        advanceUntilIdle()
        val final = model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>()
        final.ratings shouldBe updated.ratings
        final.ratingVoteCount shouldBe null
        final.tsuzukiRating shouldBe null
    }

    @Test
    fun `successful empty ratings snapshot removes cached ratings`() = runTest(dispatcher) {
        val metadata = mockk<ResolveCanonicalMetadata>()
        every { metadata.observeTransferredRatings(any()) } returns emptyFlow()
        coEvery { metadata.cached("title") } returns ResolvedMetadata(
            ratings = listOf(ProvenancedMetadata(ResolvedRating(8.7, 10.0), IntegrationId("mal"))),
        )
        val chapterGate = CompletableDeferred<Unit>()
        val chapterRefresh = mockk<RefreshChapterEvidence>()
        coEvery { chapterRefresh.executeProgressively("title", any(), any()) } coAnswers {
            chapterGate.await()
            Result.success(Unit)
        }
        coEvery { metadata.execute("title", any()) } returns Result.success(ResolvedMetadata())
        val model = readingModel(metadata = metadata, chapterRefresh = chapterRefresh)

        model.start("title")
        runCurrent()
        val updated = model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>()
        updated.ratings shouldBe emptyList()
        updated.ratingValue shouldBe null
        updated.ratingMaxValue shouldBe null

        chapterGate.complete(Unit)
        advanceUntilIdle()
        model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>().ratings shouldBe emptyList()
    }

    @Test
    fun `post-reconcile chapter reload keeps resolved synopsis and ratings`() = runTest(dispatcher) {
        val resolved = ResolvedMetadata(
            synopsis = ProvenancedMetadata("Cached synopsis for the work", IntegrationId("kitsu")),
            genres = ProvenancedMetadata(listOf("Sports", "Drama"), IntegrationId("kitsu")),
            ratings = listOf(ProvenancedMetadata(ResolvedRating(8.7, 10.0), IntegrationId("mal"))),
        )
        val metadata = mockk<ResolveCanonicalMetadata>()
        every { metadata.observeTransferredRatings(any()) } returns emptyFlow()
        coEvery { metadata.cached("title") } returns resolved
        coEvery { metadata.execute("title", any()) } returns Result.success(resolved)
        val chapters = FakeChapterRepository(listOf(readingChapter("first", "1")))
        val model = readingModel(chapters = chapters, metadata = metadata)

        model.start("title")
        advanceUntilIdle()
        val before = model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>()
        before.description shouldBe "Cached synopsis for the work"
        before.ratings.map { it.providerId } shouldBe listOf("mal")

        chapters.upsert(readingChapter("second", "2"))
        model.reloadReconciledChapters()
        advanceUntilIdle()

        val after = model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>()
        after.chapters.map { it.chapter.id }.toSet() shouldBe setOf("first", "second")
        after.description shouldBe before.description
        after.genres shouldBe before.genres
        after.ratings shouldBe before.ratings
        after.metadataSources shouldBe before.metadataSources
    }

    @Test
    fun `chapter reconciliation cannot cancel an in-flight metadata refresh`() = runTest(dispatcher) {
        val metadataGate = CompletableDeferred<Unit>()
        val resolved = ResolvedMetadata(
            synopsis = ProvenancedMetadata("Arrived after chapter reconciliation", IntegrationId("kitsu")),
        )
        val metadata = mockk<ResolveCanonicalMetadata>()
        every { metadata.observeTransferredRatings(any()) } returns emptyFlow()
        coEvery { metadata.cached("title") } returns null
        coEvery { metadata.execute("title", any()) } coAnswers {
            metadataGate.await()
            Result.success(resolved)
        }
        val model = readingModel(metadata = metadata)

        val originalRefresh = model.start("title")
        runCurrent()
        model.reloadReconciledChapters()
        runCurrent()

        originalRefresh.isCancelled shouldBe false
        metadataGate.complete(Unit)
        advanceUntilIdle()
        model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>()
            .description shouldBe "Arrived after chapter reconciliation"
    }

    @Test
    fun `chapter reload does not retain revoked integration metadata without an authorized cache`() = runTest(
        dispatcher,
    ) {
        val resolved = ResolvedMetadata(
            synopsis = ProvenancedMetadata("Previously enabled synopsis", IntegrationId("kitsu")),
            ratings = listOf(ProvenancedMetadata(ResolvedRating(8.7, 10.0), IntegrationId("mal"))),
        )
        var cachedConfigurationActive = true
        val metadata = mockk<ResolveCanonicalMetadata>()
        every { metadata.observeTransferredRatings(any()) } returns emptyFlow()
        coEvery { metadata.cached("title") } coAnswers {
            if (cachedConfigurationActive) resolved else null
        }
        coEvery { metadata.execute("title", any()) } returns Result.success(resolved)
        val model = readingModel(metadata = metadata)

        model.start("title")
        advanceUntilIdle()
        model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>()
            .description shouldBe "Previously enabled synopsis"

        // cached() rejects snapshots when the integration configuration fingerprint changed.
        cachedConfigurationActive = false
        model.reloadReconciledChapters()
        advanceUntilIdle()

        val after = model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>()
        after.description shouldBe null
        after.ratings shouldBe emptyList()
    }

    @Test
    fun `metadata network stall cannot keep details progress active beyond refresh budget`() = runTest(dispatcher) {
        val neverReturns = CompletableDeferred<Unit>()
        val cachedMetadata = ResolvedMetadata(
            synopsis = ProvenancedMetadata("Stored description", IntegrationId("kitsu")),
        )
        val metadata = mockk<ResolveCanonicalMetadata>()
        every { metadata.observeTransferredRatings(any()) } returns emptyFlow()
        coEvery { metadata.cached("title") } returns cachedMetadata
        coEvery { metadata.execute("title", any()) } coAnswers {
            neverReturns.await()
            Result.success(cachedMetadata)
        }
        val model = readingModel(metadata = metadata)

        val operation = model.start("title")
        runCurrent()
        val waiting = model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>()
        waiting.description shouldBe "Stored description"
        waiting.isRefreshing shouldBe true

        advanceTimeBy(30_000)
        runCurrent()

        val final = model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>()
        final.isRefreshing shouldBe false
        final.description shouldBe "Stored description"
        (final.refreshError != null) shouldBe true
        operation.isCompleted shouldBe true
    }

    @Test
    fun `resolved metadata appears before a slow chapter refresh completes`() = runTest(dispatcher) {
        val chapterGate = CompletableDeferred<Unit>()
        val chapterRefresh = mockk<RefreshChapterEvidence>()
        coEvery { chapterRefresh.executeProgressively("title", any(), any()) } coAnswers {
            chapterGate.await()
            Result.success(Unit)
        }
        val resolved = ResolvedMetadata(
            synopsis = ProvenancedMetadata("Live synopsis", IntegrationId("kitsu")),
            ratings = listOf(ProvenancedMetadata(ResolvedRating(8.7, 10.0), IntegrationId("mal"))),
        )
        val metadata = mockk<ResolveCanonicalMetadata>()
        every { metadata.observeTransferredRatings(any()) } returns emptyFlow()
        coEvery { metadata.cached("title") } returns null
        coEvery { metadata.execute("title", any()) } returns Result.success(resolved)
        val model = readingModel(metadata = metadata, chapterRefresh = chapterRefresh)

        val operation = model.start("title")
        runCurrent()

        val pending = model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>()
        pending.description shouldBe "Live synopsis"
        pending.ratings.map { it.providerId } shouldBe listOf("mal")
        operation.isCompleted shouldBe false

        chapterGate.complete(Unit)
        advanceUntilIdle()
        model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>()
            .description shouldBe "Live synopsis"
    }

    @Test
    fun `degraded empty inventory preserves resume context when reusing previous real chapters`() = runTest(
        dispatcher,
    ) {
        val chapters = FakeChapterRepository(listOf(readingChapter("active-real", "10.5")))
        val metadata = emptyMetadataResolver()
        val model = readingModel(
            chapters = chapters,
            progress = listOf(CanonicalChapterProgress("active-real", lastPageRead = 4, lastVariantId = "variant")),
            metadata = metadata,
        )
        model.start("title")
        advanceUntilIdle()
        val previous = model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>()
        previous.hasReadingProgress shouldBe true
        previous.activeChapterId shouldBe "active-real"

        chapters.inventoryTemporarilyUnavailable = true
        coEvery { metadata.execute("title", any()) } returns Result.failure(IllegalStateException("offline"))
        model.refresh()
        advanceUntilIdle()
        val degraded = model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>()
        degraded.chapters shouldBe previous.chapters
        degraded.hasReadingProgress shouldBe true
        degraded.activeChapterId shouldBe "active-real"
        (degraded.refreshError != null) shouldBe true
    }

    @Test
    fun `empty progressive chapter refresh stage does not unload valid reading context`() = runTest(dispatcher) {
        val chapters = FakeChapterRepository(listOf(readingChapter("active-real", "10.5")))
        val refresh = mockk<RefreshChapterEvidence>()
        coEvery { refresh.executeProgressively("title", any(), any()) } returns Result.success(Unit)
        val model = readingModel(
            chapters = chapters,
            progress = listOf(CanonicalChapterProgress("active-real", lastPageRead = 4, lastVariantId = "variant")),
            chapterRefresh = refresh,
        )
        model.start("title")
        advanceUntilIdle()
        val previous = model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>()
        chapters.inventoryTemporarilyUnavailable = true
        var stage: CanonicalTitleScreenState.Loaded? = null
        coEvery { refresh.executeProgressively("title", true, any()) } coAnswers {
            thirdArg<suspend () -> Unit>().invoke()
            stage = model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>()
            Result.failure(IllegalStateException("chapter inventory unavailable"))
        }
        model.refresh()
        advanceUntilIdle()
        stage?.chapters shouldBe previous.chapters
        val degraded = model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>()
        degraded.chapters shouldBe previous.chapters
        degraded.hasReadingProgress shouldBe true
        degraded.activeChapterId shouldBe "active-real"
    }

    @Test
    fun `progressive chapter publications do not requery source metadata`() = runTest(dispatcher) {
        val source = mockk<ResolveCanonicalSourceManga>()
        val refresh = mockk<RefreshChapterEvidence>()
        coEvery { refresh.executeProgressively("title", any(), any()) } coAnswers {
            thirdArg<suspend () -> Unit>().invoke()
            thirdArg<suspend () -> Unit>().invoke()
            Result.success(Unit)
        }
        val model = readingModel(chapterRefresh = refresh, sourceManga = source)
        model.start("title")
        advanceUntilIdle()
        model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>()
        coVerify(exactly = 2) { source.execute("title", false) }
    }

    @Test
    fun `initial unavailable title is recoverable by refreshing the same canonical work`() = runTest(dispatcher) {
        val titles = mockk<CanonicalTitleRepository>()
        coEvery { titles.getById("title") } returnsMany listOf(
            null,
            CanonicalTitle(
                id = "title",
                displayTitle = "Title",
                identityState = CanonicalIdentityState.RESOLVED,
                createdAt = 1,
                updatedAt = 1,
            ),
        )
        val model = readingModel(titles = titles)
        model.start("title")
        advanceUntilIdle()
        model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Error>()
        model.refresh()
        advanceUntilIdle()
        model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>().title.id shouldBe "title"
    }

    private fun readingChapter(id: String, label: String) = CanonicalChapter(
        id = id,
        canonicalTitleId = "title",
        displayNumber = label,
        confidence = 1.0,
        createdAt = 1,
        updatedAt = 1,
        confirmation = CanonicalChapterConfirmation.CONFIRMED,
    )

    private fun emptyInventorySnapshot(): GetIndependentInventorySnapshot =
        mockk<GetIndependentInventorySnapshot>().also {
            coEvery { it.execute(any()) } returns IndependentInventorySnapshot(InventoryKnowledge.UNKNOWN, emptyList())
        }

    private fun readingModel(
        chapters: FakeChapterRepository = FakeChapterRepository(listOf(readingChapter("first", "1"))),
        progress: List<CanonicalChapterProgress> = emptyList(),
        resolver: CanonicalReadingStartResolver = mockk(relaxed = true),
        metadata: ResolveCanonicalMetadata = emptyMetadataResolver(),
        titles: CanonicalTitleRepository = FakeTitleRepository(),
        chapterRefresh: RefreshChapterEvidence? = null,
        inventorySnapshot: GetIndependentInventorySnapshot = emptyInventorySnapshot(),
        sourceManga: ResolveCanonicalSourceManga? = null,
        diagnostics: tachiyomi.domain.tsuzuki.chapter.diagnostics.ChapterInventoryDiagnostics =
            tachiyomi.domain.tsuzuki.chapter.diagnostics.NoOpChapterInventoryDiagnostics,
    ): CanonicalTitleScreenModel {
        val downloads = mockk<CanonicalDownloadRepository>()
        coEvery { downloads.getChapterIdsByCanonicalTitle(any()) } returns emptySet()
        val refresh = mockk<RefreshChapterEvidence>()
        coEvery { refresh.executeProgressively(any(), any(), any()) } returns Result.success(Unit)
        val reading = mockk<CanonicalReadingRepository>()
        coEvery { reading.getProgressByCanonicalTitleId(any()) } returns progress
        val artwork = mockk<ResolveCanonicalArtwork>()
        coEvery { artwork.execute(any()) } returns null
        val source = sourceManga ?: mockk<ResolveCanonicalSourceManga>()
        coEvery { source.execute(any(), any()) } returns null
        return CanonicalTitleScreenModel(
            computationDispatcher = dispatcher,
            canonicalTitleRepository = titles,
            canonicalLibraryRepository = FakeLibraryRepository(),
            canonicalChapterRepository = chapters,
            materializeInferredChapter = mockk(relaxed = true),
            chapterEvidenceRepository = FakeEvidenceRepository(),
            getIndependentInventorySnapshot = inventorySnapshot,
            canonicalReadingRepository = reading,
            getCanonicalChapterDownloadState = mockk(relaxed = true),
            downloadCanonicalChapter = mockk(relaxed = true),
            canonicalDownloadRepository = downloads,
            reportedChapterCountRepository = FakeReportedChapterCountRepository(),
            addonRepository = FakeAddonRepository(),
            refreshReportedChapterCounts = metadataRefresh(),
            refreshChapterEvidence = chapterRefresh ?: refresh,
            diagnostics = diagnostics,
            resolveCanonicalMetadata = metadata,
            resolveCanonicalSourceManga = source,
            resolveCanonicalArtwork = artwork,
            resolveCanonicalReadingStart = resolver,
        )
    }

    @Test
    fun `post-binding local reload exposes reconciled chapters without probing providers again`() = runTest(
        dispatcher,
    ) {
        val chapters = FakeChapterRepository(emptyList())
        val evidence = FakeEvidenceRepository()
        val downloads = mockk<CanonicalDownloadRepository>()
        coEvery { downloads.getChapterIdsByCanonicalTitle("title") } returns emptySet()
        val refresh = mockk<RefreshChapterEvidence>()
        coEvery { refresh.executeProgressively("title", false, any()) } returns Result.success(Unit)
        val model = CanonicalTitleScreenModel(
            computationDispatcher = dispatcher,
            canonicalTitleRepository = FakeTitleRepository(),
            canonicalLibraryRepository = FakeLibraryRepository(),
            canonicalChapterRepository = chapters,
            materializeInferredChapter = mockk(relaxed = true),
            chapterEvidenceRepository = evidence,
            getIndependentInventorySnapshot = emptyInventorySnapshot(),
            canonicalReadingRepository = FakeReadingRepository(),
            resolveCanonicalReadingStart = mockk(relaxed = true),
            getCanonicalChapterDownloadState = GetCanonicalChapterDownloadState(
                canonicalChapterRepository = chapters,
                canonicalDownloadGateway = object : CanonicalDownloadGateway {
                    override suspend fun isDownloaded(variant: ChapterVariant): Boolean = false
                },
            ),
            downloadCanonicalChapter = mockk(relaxed = true),
            canonicalDownloadRepository = downloads,
            reportedChapterCountRepository = FakeReportedChapterCountRepository(),
            addonRepository = FakeAddonRepository(),
            refreshReportedChapterCounts = metadataRefresh(),
            refreshChapterEvidence = refresh,
            resolveCanonicalMetadata = emptyMetadataResolver(),
            resolveCanonicalSourceManga = mockk(relaxed = true),
            resolveCanonicalArtwork = mockk(relaxed = true),
        )
        model.start("title")
        advanceUntilIdle()
        model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>().chapters shouldBe emptyList()

        chapters.upsert(
            CanonicalChapter(
                id = "chapter-after-binding",
                canonicalTitleId = "title",
                displayNumber = "1",
                baseNumber = 1,
                confidence = 1.0,
                createdAt = 1L,
                updatedAt = 1L,
                confirmation = CanonicalChapterConfirmation.CONFIRMED,
            ),
        )
        model.reloadReconciledChapters()
        advanceUntilIdle()

        model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>()
            .chapters.single().chapter.id shouldBe "chapter-after-binding"
        coVerify(exactly = 1) { refresh.executeProgressively("title", false, any()) }
    }

    @Test
    fun `explicit Detail refresh forces chapter revalidation while normal open does not`() = runTest(dispatcher) {
        val chapters = FakeChapterRepository(emptyList())
        val refresh = mockk<RefreshChapterEvidence>()
        coEvery { refresh.executeProgressively("title", any(), any()) } returns Result.success(Unit)
        val downloads = mockk<CanonicalDownloadRepository>()
        coEvery { downloads.getChapterIdsByCanonicalTitle("title") } returns emptySet()
        val model = CanonicalTitleScreenModel(
            computationDispatcher = dispatcher,
            canonicalTitleRepository = FakeTitleRepository(),
            canonicalLibraryRepository = FakeLibraryRepository(),
            canonicalChapterRepository = chapters,
            materializeInferredChapter = mockk(relaxed = true),
            chapterEvidenceRepository = FakeEvidenceRepository(),
            getIndependentInventorySnapshot = emptyInventorySnapshot(),
            canonicalReadingRepository = FakeReadingRepository(),
            resolveCanonicalReadingStart = mockk(relaxed = true),
            getCanonicalChapterDownloadState = GetCanonicalChapterDownloadState(
                canonicalChapterRepository = chapters,
                canonicalDownloadGateway = object : CanonicalDownloadGateway {
                    override suspend fun isDownloaded(variant: ChapterVariant): Boolean = false
                },
            ),
            downloadCanonicalChapter = mockk(relaxed = true),
            canonicalDownloadRepository = downloads,
            reportedChapterCountRepository = FakeReportedChapterCountRepository(),
            addonRepository = FakeAddonRepository(),
            refreshReportedChapterCounts = metadataRefresh(),
            refreshChapterEvidence = refresh,
            resolveCanonicalMetadata = emptyMetadataResolver(),
            resolveCanonicalSourceManga = mockk(relaxed = true),
            resolveCanonicalArtwork = mockk(relaxed = true),
        )

        model.start("title")
        advanceUntilIdle()
        coVerify(exactly = 1) { refresh.executeProgressively("title", false, any()) }
        coVerify(exactly = 0) { refresh.executeProgressively("title", true, any()) }

        model.refresh()
        advanceUntilIdle()

        coVerify(exactly = 1) { refresh.executeProgressively("title", true, any()) }
    }

    @Test
    fun `detail publishes cached provider metadata before live revalidation completes`() = runTest(dispatcher) {
        val refreshGate = CompletableDeferred<Unit>()
        val cachedMetadata = ResolvedMetadata(
            synopsis = ProvenancedMetadata(
                value = "Cached synopsis",
                providerId = IntegrationId("kitsu"),
                attribution = "Kitsu",
            ),
        )
        val resolver = mockk<ResolveCanonicalMetadata>()
        every { resolver.observeTransferredRatings(any()) } returns emptyFlow()
        coEvery { resolver.cached("title") } returns cachedMetadata
        coEvery { resolver.execute("title", false) } coAnswers {
            refreshGate.await()
            Result.success(cachedMetadata)
        }
        val chapters = FakeChapterRepository(emptyList())
        val downloads = mockk<CanonicalDownloadRepository>()
        coEvery { downloads.getChapterIdsByCanonicalTitle("title") } returns emptySet()
        val sourceResolver = mockk<ResolveCanonicalSourceManga>()
        coEvery {
            sourceResolver.execute(canonicalTitleId = "title", allowNetwork = false)
        } returns null
        val artworkResolver = mockk<ResolveCanonicalArtwork>()
        coEvery { artworkResolver.execute("title") } returns null
        val model = CanonicalTitleScreenModel(
            computationDispatcher = dispatcher,
            canonicalTitleRepository = FakeTitleRepository(),
            canonicalLibraryRepository = FakeLibraryRepository(),
            canonicalChapterRepository = chapters,
            materializeInferredChapter = mockk(relaxed = true),
            chapterEvidenceRepository = FakeEvidenceRepository(),
            getIndependentInventorySnapshot = emptyInventorySnapshot(),
            canonicalReadingRepository = FakeReadingRepository(),
            resolveCanonicalReadingStart = mockk(relaxed = true),
            getCanonicalChapterDownloadState = GetCanonicalChapterDownloadState(
                canonicalChapterRepository = chapters,
                canonicalDownloadGateway = object : CanonicalDownloadGateway {
                    override suspend fun isDownloaded(variant: ChapterVariant): Boolean = false
                },
            ),
            downloadCanonicalChapter = mockk(relaxed = true),
            canonicalDownloadRepository = downloads,
            reportedChapterCountRepository = FakeReportedChapterCountRepository(),
            addonRepository = FakeAddonRepository(),
            refreshReportedChapterCounts = metadataRefresh(),
            refreshChapterEvidence = RefreshChapterEvidence(
                registry = emptyRegistry(),
                reconcileChapterEvidence = ReconcileChapterEvidence(
                    parser = ParseCanonicalChapterLabel(),
                    canonicalChapterRepository = chapters,
                    evidenceRepository = FakeEvidenceRepository(),
                ),
            ),
            resolveCanonicalMetadata = resolver,
            resolveCanonicalSourceManga = sourceResolver,
            resolveCanonicalArtwork = artworkResolver,
        )

        val operation = model.start("title")
        runCurrent()

        val cachedState = model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>()
        cachedState.description shouldBe "Cached synopsis"
        cachedState.isRefreshing shouldBe true
        operation.isCompleted shouldBe false
        coVerify(exactly = 1) {
            sourceResolver.execute(canonicalTitleId = "title", allowNetwork = false)
        }
        coVerify(exactly = 1) { artworkResolver.execute("title") }

        refreshGate.complete(Unit)
        advanceUntilIdle()
        operation.isCompleted shouldBe true
    }

    // Physical regression guard: production DI must deliver canonical artwork to Detail.
    @Test
    fun `detail exposes enriched provider metadata after background refresh`() = runTest(dispatcher) {
        val sourceResolver = mockk<ResolveCanonicalSourceManga>()
        coEvery {
            sourceResolver.execute(canonicalTitleId = "title", allowNetwork = false)
        } returns Manga.create().copy(
            id = 77L,
            source = 10L,
            url = "/dandadan",
            title = "Dandadan",
            thumbnailUrl = "https://cdn.example/dandadan.jpg",
        )
        val artworkResolver = mockk<ResolveCanonicalArtwork>()
        coEvery { artworkResolver.execute("title") } returns ResolvedCanonicalArtwork(
            coverUrl = "https://kitsu.example/dandadan.jpg",
            coverProvider = "kitsu",
            bannerUrl = null,
            bannerProvider = null,
        )
        val resolver = mockk<ResolveCanonicalMetadata>()
        every { resolver.observeTransferredRatings(any()) } returns emptyFlow()
        coEvery { resolver.execute("title") } returns Result.success(
            ResolvedMetadata(
                tags = ProvenancedMetadata(
                    value = listOf("Psychological", "Crime"),
                    providerId = IntegrationId("mangaupdates"),
                    attribution = "MangaUpdates",
                ),
                status = ProvenancedMetadata(
                    value = "COMPLETED",
                    providerId = IntegrationId("mangaupdates"),
                    attribution = "MangaUpdates",
                ),
                format = ProvenancedMetadata(
                    value = "MANGA",
                    providerId = IntegrationId("mangaupdates"),
                    attribution = "MangaUpdates",
                ),
                ratingDetails = ProvenancedMetadata(
                    value = ResolvedRating(
                        value = 8.72,
                        maxValue = 10.0,
                        voteCount = 143215,
                    ),
                    providerId = IntegrationId("mal"),
                    attribution = "MyAnimeList",
                ),
                ratings = listOf(
                    ProvenancedMetadata(
                        value = ResolvedRating(
                            value = 8.72,
                            maxValue = 10.0,
                            voteCount = 143215,
                        ),
                        providerId = IntegrationId("mal"),
                        attribution = "MyAnimeList",
                    ),
                    ProvenancedMetadata(
                        value = ResolvedRating(
                            value = 9.12,
                            maxValue = 10.0,
                            voteCount = 12345,
                        ),
                        providerId = IntegrationId("mangaupdates"),
                        attribution = "MangaUpdates",
                    ),
                ),
                startDate = ProvenancedMetadata(
                    value = "1994",
                    providerId = IntegrationId("mangaupdates"),
                    attribution = "MangaUpdates",
                ),
                endDate = ProvenancedMetadata(
                    value = "2001",
                    providerId = IntegrationId("mangaupdates"),
                    attribution = "MangaUpdates",
                ),
                editorialVolumeCount = ProvenancedMetadata(
                    value = 18,
                    providerId = IntegrationId("mangaupdates"),
                    attribution = "MangaUpdates",
                ),
            ),
        )
        val model = CanonicalTitleScreenModel(
            computationDispatcher = dispatcher,
            canonicalTitleRepository = FakeTitleRepository(),
            canonicalLibraryRepository = FakeLibraryRepository(),
            canonicalChapterRepository = FakeChapterRepository(emptyList()),
            materializeInferredChapter = mockk(relaxed = true),
            chapterEvidenceRepository = FakeEvidenceRepository(),
            getIndependentInventorySnapshot = emptyInventorySnapshot(),
            canonicalReadingRepository = FakeReadingRepository(),
            resolveCanonicalReadingStart = mockk(relaxed = true),
            getCanonicalChapterDownloadState = GetCanonicalChapterDownloadState(
                canonicalChapterRepository = FakeChapterRepository(emptyList()),
                canonicalDownloadGateway = object : CanonicalDownloadGateway {
                    override suspend fun isDownloaded(variant: ChapterVariant): Boolean = false
                },
            ),
            downloadCanonicalChapter = mockk(relaxed = true),
            canonicalDownloadRepository = mockk(relaxed = true),
            reportedChapterCountRepository = FakeReportedChapterCountRepository(),
            addonRepository = FakeAddonRepository(),
            refreshReportedChapterCounts = metadataRefresh(),
            refreshChapterEvidence = RefreshChapterEvidence(
                registry = emptyRegistry(),
                reconcileChapterEvidence = ReconcileChapterEvidence(
                    parser = ParseCanonicalChapterLabel(),
                    canonicalChapterRepository = FakeChapterRepository(emptyList()),
                    evidenceRepository = FakeEvidenceRepository(),
                ),
            ),
            resolveCanonicalMetadata = resolver,
            resolveCanonicalSourceManga = sourceResolver,
            resolveCanonicalArtwork = artworkResolver,
        )

        model.start("title")
        advanceUntilIdle()

        val state = model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>()
        state.coverUrl shouldBe "https://kitsu.example/dandadan.jpg"
        state.sourceCover?.sourceId shouldBe 10L
        state.sourceCover?.url shouldBe "https://cdn.example/dandadan.jpg"
        state.tags shouldBe listOf("Psychological", "Crime")
        state.editorialStatus shouldBe "COMPLETED"
        state.editorialFormat shouldBe "MANGA"
        state.ratingValue shouldBe 8.72
        state.ratingMaxValue shouldBe 10.0
        state.ratingVoteCount shouldBe 143215
        state.ratings.map { it.providerId } shouldBe listOf("mal", "mangaupdates")
        state.ratings.map { it.value } shouldBe listOf(8.72, 9.12)
        state.ratings.map { it.voteCount } shouldBe listOf(143215, 12345)
        state.startDate shouldBe "1994"
        state.endDate shouldBe "2001"
        state.editorialVolumeCount shouldBe 18
        state.metadataSources shouldBe listOf("MangaUpdates", "MyAnimeList")
        coVerify(exactly = 0) {
            sourceResolver.execute(canonicalTitleId = "title", allowNetwork = true)
        }
    }

    @Test
    fun `detail can add and remove canonical title from Library without replacing title`() = runTest(dispatcher) {
        val library = FakeLibraryRepository()
        val model = CanonicalTitleScreenModel(
            computationDispatcher = dispatcher,
            canonicalTitleRepository = FakeTitleRepository(),
            canonicalLibraryRepository = library,
            canonicalChapterRepository = FakeChapterRepository(emptyList()),
            materializeInferredChapter = mockk(relaxed = true),
            chapterEvidenceRepository = FakeEvidenceRepository(),
            getIndependentInventorySnapshot = emptyInventorySnapshot(),
            canonicalReadingRepository = FakeReadingRepository(),
            resolveCanonicalReadingStart = mockk(relaxed = true),
            getCanonicalChapterDownloadState = GetCanonicalChapterDownloadState(
                canonicalChapterRepository = FakeChapterRepository(emptyList()),
                canonicalDownloadGateway = object : CanonicalDownloadGateway {
                    override suspend fun isDownloaded(variant: ChapterVariant): Boolean = false
                },
            ),
            downloadCanonicalChapter = mockk<DownloadCanonicalChapter>(relaxed = true),
            canonicalDownloadRepository = mockk<CanonicalDownloadRepository>(relaxed = true),
            reportedChapterCountRepository = FakeReportedChapterCountRepository(),
            addonRepository = FakeAddonRepository(),
            refreshReportedChapterCounts = metadataRefresh(),
            refreshChapterEvidence = RefreshChapterEvidence(
                registry = emptyRegistry(),
                reconcileChapterEvidence = ReconcileChapterEvidence(
                    parser = ParseCanonicalChapterLabel(),
                    canonicalChapterRepository = FakeChapterRepository(emptyList()),
                    evidenceRepository = FakeEvidenceRepository(),
                ),
            ),
            resolveCanonicalMetadata = emptyMetadataResolver(),
            resolveCanonicalSourceManga = mockk(relaxed = true),
            resolveCanonicalArtwork = mockk(relaxed = true),
        )

        model.start("title")
        advanceUntilIdle()
        model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>().libraryEntry shouldBe null

        model.addToLibrary()
        advanceUntilIdle()

        val added = model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>()
        added.libraryEntry?.canonicalTitleId shouldBe "title"
        library.get("title")?.canonicalTitleId shouldBe "title"

        model.removeFromLibrary()
        advanceUntilIdle()

        model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>().libraryEntry shouldBe null
        library.get("title") shouldBe null
    }

    @Test
    fun `detail exposes provisional state without hiding chapter`() = runTest(dispatcher) {
        val chapters = FakeChapterRepository(
            listOf(
                CanonicalChapter(
                    id = "chapter-37",
                    canonicalTitleId = "title",
                    displayNumber = "37",
                    baseNumber = 37,
                    confidence = 1.0,
                    createdAt = 1L,
                    updatedAt = 1L,
                    confirmation = CanonicalChapterConfirmation.PROVISIONAL,
                ),
            ),
        )
        val evidenceRepository = FakeEvidenceRepository(
            listOf(
                PersistedChapterEvidence(
                    evidence = ChapterEvidence(
                        id = "evidence-37",
                        canonicalTitleId = "title",
                        producerKind = ProducerKind.ADDON,
                        producerId = "mangafire",
                        externalChapterKey = "7:/chapter-37",
                        rawLabel = "Chapter 37",
                        rawNumber = 37.0,
                        volume = null,
                        title = null,
                        observedAt = 1L,
                        confidence = 1.0,
                        authority = ChapterEvidenceAuthority.ADDON_PROVISIONAL,
                    ),
                    mappedCanonicalChapterId = "chapter-37",
                ),
            ),
        )
        val refresh = RefreshChapterEvidence(
            registry = emptyRegistry(),
            reconcileChapterEvidence = ReconcileChapterEvidence(
                parser = ParseCanonicalChapterLabel(),
                canonicalChapterRepository = chapters,
                evidenceRepository = evidenceRepository,
            ),
        )
        val diagnostics = RecordingChapterInventoryDiagnostics().apply { start("title") }
        val model = CanonicalTitleScreenModel(
            computationDispatcher = dispatcher,
            canonicalTitleRepository = FakeTitleRepository(),
            canonicalLibraryRepository = FakeLibraryRepository(),
            canonicalChapterRepository = chapters,
            materializeInferredChapter = mockk(relaxed = true),
            chapterEvidenceRepository = evidenceRepository,
            getIndependentInventorySnapshot = emptyInventorySnapshot(),
            canonicalReadingRepository = FakeReadingRepository(),
            resolveCanonicalReadingStart = mockk(relaxed = true),
            getCanonicalChapterDownloadState = GetCanonicalChapterDownloadState(
                canonicalChapterRepository = chapters,
                canonicalDownloadGateway = object : CanonicalDownloadGateway {
                    override suspend fun isDownloaded(variant: ChapterVariant): Boolean = false
                },
            ),
            downloadCanonicalChapter = mockk<DownloadCanonicalChapter>(relaxed = true),
            canonicalDownloadRepository = mockk<CanonicalDownloadRepository>(relaxed = true),
            reportedChapterCountRepository = FakeReportedChapterCountRepository(),
            addonRepository = FakeAddonRepository(),
            refreshReportedChapterCounts = metadataRefresh(),
            refreshChapterEvidence = refresh,
            diagnostics = diagnostics,
            resolveCanonicalMetadata = emptyMetadataResolver(),
            resolveCanonicalSourceManga = mockk(relaxed = true),
            resolveCanonicalArtwork = mockk(relaxed = true),
        )

        model.start("title")
        advanceUntilIdle()

        val state = model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>()
        state.chapters.single().confirmation shouldBe CanonicalChapterConfirmation.PROVISIONAL
        state.chapters.single().chapter.id shouldBe "chapter-37"
        state.addonCoverage.single().displayName shouldBe "MangaFire"
        state.addonCoverage.single().firstKnownNumber shouldBe 37
        val uiEvents = diagnostics.events.filter { it.stage == ChapterInventoryDiagnosticStage.UI }
        uiEvents.first().received shouldBe 1
        val uiEvent = uiEvents.last()
        uiEvent.accepted shouldBe 1
        uiEvent.provisional shouldBe 1
        uiEvent.inferred shouldBe 0
    }

    @Test
    fun `canonical artifact keeps offline download visible without source variants`() = runTest(dispatcher) {
        val chapters = FakeChapterRepository(
            listOf(
                CanonicalChapter(
                    id = "chapter-37",
                    canonicalTitleId = "title",
                    displayNumber = "37",
                    baseNumber = 37,
                    confidence = 1.0,
                    createdAt = 1L,
                    updatedAt = 1L,
                ),
            ),
        )
        val downloads = mockk<CanonicalDownloadRepository>()
        coEvery {
            downloads.getChapterIdsByCanonicalTitle("title")
        } returns setOf("chapter-37")
        val model = CanonicalTitleScreenModel(
            computationDispatcher = dispatcher,
            canonicalTitleRepository = FakeTitleRepository(),
            canonicalLibraryRepository = FakeLibraryRepository(),
            canonicalChapterRepository = chapters,
            materializeInferredChapter = mockk(relaxed = true),
            chapterEvidenceRepository = FakeEvidenceRepository(),
            getIndependentInventorySnapshot = emptyInventorySnapshot(),
            canonicalReadingRepository = FakeReadingRepository(),
            resolveCanonicalReadingStart = mockk(relaxed = true),
            getCanonicalChapterDownloadState = GetCanonicalChapterDownloadState(
                canonicalChapterRepository = chapters,
                canonicalDownloadGateway = object : CanonicalDownloadGateway {
                    override suspend fun isDownloaded(variant: ChapterVariant): Boolean = false
                },
            ),
            downloadCanonicalChapter = mockk(relaxed = true),
            canonicalDownloadRepository = downloads,
            reportedChapterCountRepository = FakeReportedChapterCountRepository(),
            addonRepository = FakeAddonRepository(),
            refreshReportedChapterCounts = metadataRefresh(),
            refreshChapterEvidence = RefreshChapterEvidence(
                registry = emptyRegistry(),
                reconcileChapterEvidence = ReconcileChapterEvidence(
                    parser = ParseCanonicalChapterLabel(),
                    canonicalChapterRepository = chapters,
                    evidenceRepository = FakeEvidenceRepository(),
                ),
            ),
            resolveCanonicalMetadata = emptyMetadataResolver(),
            resolveCanonicalSourceManga = mockk(relaxed = true),
            resolveCanonicalArtwork = mockk(relaxed = true),
        )

        model.start("title")
        advanceUntilIdle()

        model.state.value
            .shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>()
            .chapters
            .single()
            .downloaded shouldBe true
    }

    @Test
    fun `download without preference exposes content selection to detail UI`() = runTest(dispatcher) {
        val chapters = FakeChapterRepository(
            listOf(
                CanonicalChapter(
                    id = "chapter-37",
                    canonicalTitleId = "title",
                    displayNumber = "37",
                    baseNumber = 37,
                    confidence = 1.0,
                    createdAt = 1L,
                    updatedAt = 1L,
                    confirmation = CanonicalChapterConfirmation.CONFIRMED,
                ),
            ),
        )
        val downloader = mockk<DownloadCanonicalChapter>()
        coEvery {
            downloader.execute(
                canonicalChapterId = "chapter-37",
                selectedOption = null,
            )
        } returns CanonicalDownloadPreparation.SelectionRequired(
            canonicalTitleId = "title",
            canonicalChapterId = "chapter-37",
            options = emptyList(),
            preferredAddonId = null,
        )
        val downloads = mockk<CanonicalDownloadRepository>()
        coEvery { downloads.getChapterIdsByCanonicalTitle("title") } returns emptySet()
        val model = CanonicalTitleScreenModel(
            computationDispatcher = dispatcher,
            canonicalTitleRepository = FakeTitleRepository(),
            canonicalLibraryRepository = FakeLibraryRepository(),
            canonicalChapterRepository = chapters,
            materializeInferredChapter = mockk(relaxed = true),
            chapterEvidenceRepository = FakeEvidenceRepository(),
            getIndependentInventorySnapshot = emptyInventorySnapshot(),
            canonicalReadingRepository = FakeReadingRepository(),
            resolveCanonicalReadingStart = mockk(relaxed = true),
            getCanonicalChapterDownloadState = GetCanonicalChapterDownloadState(
                canonicalChapterRepository = chapters,
                canonicalDownloadGateway = object : CanonicalDownloadGateway {
                    override suspend fun isDownloaded(variant: ChapterVariant): Boolean = false
                },
            ),
            downloadCanonicalChapter = downloader,
            canonicalDownloadRepository = downloads,
            reportedChapterCountRepository = FakeReportedChapterCountRepository(),
            addonRepository = FakeAddonRepository(),
            refreshReportedChapterCounts = metadataRefresh(),
            refreshChapterEvidence = RefreshChapterEvidence(
                registry = emptyRegistry(),
                reconcileChapterEvidence = ReconcileChapterEvidence(
                    parser = ParseCanonicalChapterLabel(),
                    canonicalChapterRepository = chapters,
                    evidenceRepository = FakeEvidenceRepository(),
                ),
            ),
            resolveCanonicalMetadata = emptyMetadataResolver(),
            resolveCanonicalSourceManga = mockk(relaxed = true),
            resolveCanonicalArtwork = mockk(relaxed = true),
        )

        model.start("title")
        advanceUntilIdle()
        model.requestDownload("chapter-37")
        advanceUntilIdle()

        val state = model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>()
        state.downloadSelectionChapterId shouldBe "chapter-37"
        state.downloadInProgressChapterId shouldBe null
    }

    @Test
    fun `detail does not probe every legacy download while rendering canonical chapters`() = runTest(dispatcher) {
        val chapterList = (1..24).map { index ->
            CanonicalChapter(
                id = "chapter-$index",
                canonicalTitleId = "title",
                displayNumber = index.toString(),
                baseNumber = index,
                confidence = 1.0,
                createdAt = 1L,
                updatedAt = 1L,
                confirmation = CanonicalChapterConfirmation.CONFIRMED,
            )
        }
        val chapterRepo = FakeChapterRepository(
            chapterList,
            variants = chapterList.associate { chapter ->
                chapter.id to listOf(
                    ChapterVariant(
                        id = "variant-${chapter.id}",
                        canonicalChapterId = chapter.id,
                        sourceId = 7L,
                        sourceChapterId = chapter.id,
                    ),
                )
            },
        )
        var legacyChecks = 0
        val downloads = mockk<CanonicalDownloadRepository>()
        coEvery { downloads.getChapterIdsByCanonicalTitle("title") } returns emptySet()
        val model = CanonicalTitleScreenModel(
            computationDispatcher = dispatcher,
            canonicalTitleRepository = FakeTitleRepository(),
            canonicalLibraryRepository = FakeLibraryRepository(),
            canonicalChapterRepository = chapterRepo,
            materializeInferredChapter = mockk(relaxed = true),
            chapterEvidenceRepository = FakeEvidenceRepository(),
            getIndependentInventorySnapshot = emptyInventorySnapshot(),
            canonicalReadingRepository = FakeReadingRepository(),
            resolveCanonicalReadingStart = mockk(relaxed = true),
            getCanonicalChapterDownloadState = GetCanonicalChapterDownloadState(
                canonicalChapterRepository = chapterRepo,
                canonicalDownloadGateway = object : CanonicalDownloadGateway {
                    override suspend fun isDownloaded(variant: ChapterVariant): Boolean {
                        legacyChecks++
                        return false
                    }
                },
            ),
            downloadCanonicalChapter = mockk(relaxed = true),
            canonicalDownloadRepository = downloads,
            reportedChapterCountRepository = FakeReportedChapterCountRepository(),
            addonRepository = FakeAddonRepository(),
            refreshReportedChapterCounts = metadataRefresh(),
            refreshChapterEvidence = RefreshChapterEvidence(
                registry = emptyRegistry(),
                reconcileChapterEvidence = ReconcileChapterEvidence(
                    parser = ParseCanonicalChapterLabel(),
                    canonicalChapterRepository = chapterRepo,
                    evidenceRepository = FakeEvidenceRepository(),
                ),
            ),
            resolveCanonicalMetadata = emptyMetadataResolver(),
            resolveCanonicalSourceManga = mockk(relaxed = true),
            resolveCanonicalArtwork = mockk(relaxed = true),
        )

        model.start("title")
        advanceUntilIdle()

        model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>()
            .chapters.size shouldBe 24
        legacyChecks shouldBe 0
    }

    @Test
    fun `unsupported provisional artifact is hidden without progress or download`() = runTest(dispatcher) {
        val chapters = FakeChapterRepository(
            listOf(
                CanonicalChapter(
                    id = "stale-9-46",
                    canonicalTitleId = "title",
                    displayNumber = "9.46",
                    baseNumber = 9,
                    part = 46,
                    confidence = 0.8,
                    createdAt = 1L,
                    updatedAt = 1L,
                    confirmation = CanonicalChapterConfirmation.PROVISIONAL,
                ),
            ),
        )
        val downloads = mockk<CanonicalDownloadRepository>()
        coEvery { downloads.getChapterIdsByCanonicalTitle("title") } returns emptySet()
        val model = CanonicalTitleScreenModel(
            computationDispatcher = dispatcher,
            canonicalTitleRepository = FakeTitleRepository(),
            canonicalLibraryRepository = FakeLibraryRepository(),
            canonicalChapterRepository = chapters,
            materializeInferredChapter = mockk(relaxed = true),
            chapterEvidenceRepository = FakeEvidenceRepository(),
            getIndependentInventorySnapshot = emptyInventorySnapshot(),
            canonicalReadingRepository = FakeReadingRepository(),
            resolveCanonicalReadingStart = mockk(relaxed = true),
            getCanonicalChapterDownloadState = GetCanonicalChapterDownloadState(
                canonicalChapterRepository = chapters,
                canonicalDownloadGateway = object : CanonicalDownloadGateway {
                    override suspend fun isDownloaded(variant: ChapterVariant): Boolean = false
                },
            ),
            downloadCanonicalChapter = mockk(relaxed = true),
            canonicalDownloadRepository = downloads,
            reportedChapterCountRepository = FakeReportedChapterCountRepository(),
            addonRepository = FakeAddonRepository(),
            refreshReportedChapterCounts = metadataRefresh(),
            refreshChapterEvidence = RefreshChapterEvidence(
                registry = emptyRegistry(),
                reconcileChapterEvidence = ReconcileChapterEvidence(
                    parser = ParseCanonicalChapterLabel(),
                    canonicalChapterRepository = chapters,
                    evidenceRepository = FakeEvidenceRepository(),
                ),
            ),
            resolveCanonicalMetadata = emptyMetadataResolver(),
            resolveCanonicalSourceManga = mockk(relaxed = true),
            resolveCanonicalArtwork = mockk(relaxed = true),
        )

        model.start("title")
        advanceUntilIdle()

        model.state.value
            .shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>()
            .chapters shouldBe emptyList()
    }

    @Test
    fun `Kitsu count without enumerated evidence cannot create reader targets`() =
        runTest(dispatcher) {
            val chapters = FakeChapterRepository(emptyList())
            val reported = FakeReportedChapterCountRepository(
                listOf(ReportedChapterCount("title", "kitsu", 108, 1L)),
            )
            val downloads = mockk<CanonicalDownloadRepository>()
            coEvery { downloads.getChapterIdsByCanonicalTitle("title") } returns emptySet()
            val diagnostics = RecordingChapterInventoryDiagnostics().apply { start("title") }
            val materializer = MaterializeInferredChapter(chapters, ChapterMutationGate())
            val model = CanonicalTitleScreenModel(
                computationDispatcher = dispatcher,
                canonicalTitleRepository = FakeTitleRepository(),
                canonicalLibraryRepository = FakeLibraryRepository(),
                canonicalChapterRepository = chapters,
                materializeInferredChapter = materializer,
                chapterEvidenceRepository = FakeEvidenceRepository(),
                getIndependentInventorySnapshot = emptyInventorySnapshot(),
                canonicalReadingRepository = FakeReadingRepository(),
                resolveCanonicalReadingStart = mockk(relaxed = true),
                getCanonicalChapterDownloadState = GetCanonicalChapterDownloadState(
                    canonicalChapterRepository = chapters,
                    canonicalDownloadGateway = object : CanonicalDownloadGateway {
                        override suspend fun isDownloaded(variant: ChapterVariant): Boolean = false
                    },
                ),
                downloadCanonicalChapter = mockk(relaxed = true),
                canonicalDownloadRepository = downloads,
                reportedChapterCountRepository = reported,
                addonRepository = FakeAddonRepository(),
                refreshReportedChapterCounts = metadataRefresh(reported),
                refreshChapterEvidence = RefreshChapterEvidence(
                    registry = emptyRegistry(),
                    reconcileChapterEvidence = ReconcileChapterEvidence(
                        parser = ParseCanonicalChapterLabel(),
                        canonicalChapterRepository = chapters,
                        evidenceRepository = FakeEvidenceRepository(),
                    ),
                ),
                diagnostics = diagnostics,
                resolveCanonicalMetadata = emptyMetadataResolver(),
                resolveCanonicalSourceManga = mockk(relaxed = true),
                resolveCanonicalArtwork = mockk(relaxed = true),
            )
            model.start("title")
            advanceUntilIdle()

            val current = model.state.value.shouldBeInstanceOf<CanonicalTitleScreenState.Loaded>()
            current.chapters shouldBe emptyList()
            chapters.getByCanonicalTitleId("title") shouldBe emptyList()
            val uiEvents = diagnostics.events.filter { it.stage == ChapterInventoryDiagnosticStage.UI }
            uiEvents.first().received shouldBe 0
            val uiEvent = uiEvents.last()
            uiEvent.accepted shouldBe 0
            uiEvent.inferred shouldBe 0
            uiEvent.discarded shouldBe 0

            val opened = mutableListOf<String>()
            model.openChapter("tsuzuki:count:title:37", opened::add) shouldBe null
            advanceUntilIdle()
            opened shouldBe emptyList()
            chapters.getByCanonicalTitleId("title") shouldBe emptyList()
        }

    private class FakeAddonRepository : AddonRepository {
        private val addons = listOf(
            InstalledAddon(
                id = AddonId("mangafire"),
                displayName = "MangaFire",
                enabled = true,
                versionName = "1.0",
                mihonSourceIds = emptyList(),
                hasSettings = false,
            ),
        )

        override fun observeInstalled(): Flow<List<InstalledAddon>> = MutableStateFlow(addons)
        override suspend fun snapshot(): List<InstalledAddon> = addons
        override suspend fun setEnabled(id: AddonId, enabled: Boolean) = Unit
    }

    private fun metadataRefresh(
        repository: ReportedChapterCountRepository = FakeReportedChapterCountRepository(),
    ) = RefreshReportedChapterCounts(
        canonicalTitleRepository = FakeTitleRepository(),
        registry = emptyRegistry(),
        repository = repository,
    )

    private class FakeReportedChapterCountRepository(
        initial: List<ReportedChapterCount> = emptyList(),
    ) : ReportedChapterCountRepository {
        private val values = initial.associateByTo(linkedMapOf()) { it.provider }

        override suspend fun getByTitle(canonicalTitleId: String): List<ReportedChapterCount> =
            values.values.filter { it.canonicalTitleId == canonicalTitleId }

        override suspend fun upsert(value: ReportedChapterCount) {
            values[value.provider] = value
        }
    }

    private fun emptyRegistry() = object : IntegrationRegistry {
        override fun searchProviders(): List<SearchProvider> = emptyList()
        override fun discoveryProviders(): List<DiscoveryProvider> = emptyList()
        override fun metadataProviders(): List<MetadataProvider> = emptyList()
        override fun chapterEvidenceProviders(): List<ChapterEvidenceProvider> = emptyList()
        override fun ratingsProviders(): List<RatingsProvider> = emptyList()
        override fun trackingProviders(): List<TrackingProvider> = emptyList()
    }

    private class FakeTitleRepository : CanonicalTitleRepository {
        private val title = CanonicalTitle(
            id = "title",
            displayTitle = "Title",
            identityState = CanonicalIdentityState.RESOLVED,
            createdAt = 1L,
            updatedAt = 1L,
        )

        override suspend fun getById(id: String): CanonicalTitle? = title.takeIf { it.id == id }
        override fun getByIdAsFlow(id: String): Flow<CanonicalTitle?> =
            MutableStateFlow(title.takeIf { it.id == id })
        override suspend fun getByExternalIdentity(provider: String, externalId: String): CanonicalTitle? = null
        override suspend fun getOrCreateByExternalIdentity(
            title: CanonicalTitle,
            identity: ExternalIdentity,
        ): CanonicalTitle = title
        override suspend fun insert(title: CanonicalTitle) = Unit
        override suspend fun addExternalIdentity(identity: ExternalIdentity) = Unit
    }

    private class FakeLibraryRepository : CanonicalLibraryRepository {
        private val entries = linkedMapOf<String, CanonicalLibraryEntry>()

        override suspend fun get(canonicalTitleId: String): CanonicalLibraryEntry? = entries[canonicalTitleId]
        override fun getAllAsFlow(): Flow<List<CanonicalLibraryEntry>> =
            MutableStateFlow(entries.values.toList())
        override fun getAllItemsAsFlow(): Flow<List<LibraryTitle>> = MutableStateFlow(emptyList())
        override suspend fun upsert(entry: CanonicalLibraryEntry) {
            entries[entry.canonicalTitleId] = entry
        }
        override suspend fun remove(canonicalTitleId: String) {
            entries.remove(canonicalTitleId)
        }
    }

    private class FakeReadingRepository : CanonicalReadingRepository {
        override suspend fun getProgress(canonicalChapterId: String): CanonicalChapterProgress? = null
        override fun observeProgress(
            canonicalChapterId: String,
        ): Flow<CanonicalChapterProgress?> = MutableStateFlow(null)
        override suspend fun getProgressByCanonicalTitleId(canonicalTitleId: String): List<CanonicalChapterProgress> =
            emptyList()
        override suspend fun upsertProgress(progress: CanonicalChapterProgress) = Unit
        override suspend fun getHistory(canonicalChapterId: String): CanonicalChapterHistory? = null
        override suspend fun recordHistory(update: CanonicalChapterHistoryUpdate) = Unit
        override suspend fun recordCheckpoint(
            progress: CanonicalChapterProgress,
            history: CanonicalChapterHistoryUpdate?,
        ) = Unit
    }

    private fun emptyMetadataResolver(): ResolveCanonicalMetadata = mockk {
        every { observeTransferredRatings(any()) } returns emptyFlow()
        coEvery { cached(any<String>()) } returns null
        coEvery { execute(any(), any()) } returns Result.success(ResolvedMetadata())
    }

    private class FakeEvidenceRepository(
        initial: List<PersistedChapterEvidence> = emptyList(),
    ) : ChapterEvidenceRepository {
        private val records = initial.toMutableList()

        override suspend fun getByCanonicalTitleId(canonicalTitleId: String): List<PersistedChapterEvidence> =
            records.filter { it.evidence.canonicalTitleId == canonicalTitleId }

        override suspend fun getByProducerExternalKey(
            producerKind: ProducerKind,
            producerId: String,
            externalChapterKey: String,
        ): PersistedChapterEvidence? = records.firstOrNull {
            it.evidence.producerKind == producerKind &&
                it.evidence.producerId == producerId &&
                it.evidence.externalChapterKey == externalChapterKey
        }

        override suspend fun upsert(
            evidence: ChapterEvidence,
            mappedCanonicalChapterId: String?,
        ): PersistedChapterEvidence {
            val persisted = PersistedChapterEvidence(evidence, mappedCanonicalChapterId)
            val index = records.indexOfFirst { it.evidence.id == evidence.id }
            if (index >= 0) {
                records[index] = persisted
            } else {
                records += persisted
            }
            return persisted
        }
    }

    private class FakeChapterRepository(
        initial: List<CanonicalChapter>,
        private val variants: Map<String, List<ChapterVariant>> = emptyMap(),
    ) : CanonicalChapterRepository {
        private val chapters = initial.associateByTo(linkedMapOf()) { it.id }
        var inventoryTemporarilyUnavailable: Boolean = false

        override suspend fun getByCanonicalTitleId(canonicalTitleId: String): List<CanonicalChapter> =
            if (inventoryTemporarilyUnavailable) {
                emptyList()
            } else {
                chapters.values.filter {
                    it.canonicalTitleId ==
                        canonicalTitleId
                }
            }
        override fun observeByCanonicalTitleId(canonicalTitleId: String): Flow<List<CanonicalChapter>> =
            MutableStateFlow(chapters.values.filter { it.canonicalTitleId == canonicalTitleId })
        override suspend fun getById(id: String): CanonicalChapter? = chapters[id]
        override suspend fun getVariantBySourceIdentity(sourceId: Long, sourceChapterId: String): ChapterVariant? = null
        override suspend fun getVariantsByCanonicalChapterId(canonicalChapterId: String): List<ChapterVariant> =
            variants[canonicalChapterId].orEmpty()
        override suspend fun getVariantsBySourceMappingId(sourceMappingId: String): List<ChapterVariant> = emptyList()
        override suspend fun upsert(chapter: CanonicalChapter) {
            chapters[chapter.id] = chapter
        }
        override suspend fun upsertVariant(variant: ChapterVariant) = Unit
        override suspend fun upsertBatch(chapters: List<CanonicalChapter>, variants: List<ChapterVariant>) {
            chapters.forEach { upsert(it) }
        }
    }
}
