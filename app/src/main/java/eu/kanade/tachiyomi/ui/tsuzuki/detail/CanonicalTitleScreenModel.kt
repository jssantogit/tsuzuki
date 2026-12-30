package eu.kanade.tachiyomi.ui.tsuzuki.detail

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metro.Inject
import dev.zacsweers.metro.binding
import dev.zacsweers.metrox.viewmodel.ViewModelKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.manga.model.MangaCover
import tachiyomi.domain.manga.model.asMangaCover
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.tsuzuki.addon.repository.AddonRepository
import tachiyomi.domain.tsuzuki.artwork.ResolveCanonicalArtwork
import tachiyomi.domain.tsuzuki.catalog.model.CatalogTitleIdentity
import tachiyomi.domain.tsuzuki.catalog.model.catalogTitleIdentityFromMetadata
import tachiyomi.domain.tsuzuki.chapter.diagnostics.ChapterInventoryDiagnosticEvent
import tachiyomi.domain.tsuzuki.chapter.diagnostics.ChapterInventoryDiagnosticLabels
import tachiyomi.domain.tsuzuki.chapter.diagnostics.ChapterInventoryDiagnosticOutcome
import tachiyomi.domain.tsuzuki.chapter.diagnostics.ChapterInventoryDiagnosticReason
import tachiyomi.domain.tsuzuki.chapter.diagnostics.ChapterInventoryDiagnosticStage
import tachiyomi.domain.tsuzuki.chapter.diagnostics.ChapterInventoryDiagnostics
import tachiyomi.domain.tsuzuki.chapter.diagnostics.NoOpChapterInventoryDiagnostics
import tachiyomi.domain.tsuzuki.chapter.diagnostics.recordIfEnabled
import tachiyomi.domain.tsuzuki.chapter.evidence.CanonicalChapterConfirmation
import tachiyomi.domain.tsuzuki.chapter.evidence.ChapterEvidenceRepository
import tachiyomi.domain.tsuzuki.chapter.evidence.RefreshChapterEvidence
import tachiyomi.domain.tsuzuki.chapter.interactor.MaterializeInferredChapter
import tachiyomi.domain.tsuzuki.chapter.interactor.OpenCanonicalChapter
import tachiyomi.domain.tsuzuki.chapter.interactor.buildCanonicalChapterOutline
import tachiyomi.domain.tsuzuki.chapter.interactor.isVisibleCanonicalChapter
import tachiyomi.domain.tsuzuki.chapter.inventory.GetIndependentInventorySnapshot
import tachiyomi.domain.tsuzuki.chapter.inventory.IndependentInventorySnapshot
import tachiyomi.domain.tsuzuki.chapter.inventory.InventoryKnowledge
import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapter
import tachiyomi.domain.tsuzuki.chapter.repository.CanonicalChapterRepository
import tachiyomi.domain.tsuzuki.content.ContentOption
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttribute
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttributeValue
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticChapterUiPhase
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticEventName
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticOutcome
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSeverity
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticStage
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSubsystem
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticTrace
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticWorkflow
import tachiyomi.domain.tsuzuki.diagnostics.NoOpStructuredDiagnosticRecorder
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticEvent
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticRecorder
import tachiyomi.domain.tsuzuki.download.interactor.DownloadCanonicalChapter
import tachiyomi.domain.tsuzuki.download.interactor.GetCanonicalChapterDownloadState
import tachiyomi.domain.tsuzuki.download.model.CanonicalDownloadPreparation
import tachiyomi.domain.tsuzuki.download.repository.CanonicalDownloadRepository
import tachiyomi.domain.tsuzuki.integration.interactor.ResolveCanonicalMetadata
import tachiyomi.domain.tsuzuki.integration.model.ResolvedMetadata
import tachiyomi.domain.tsuzuki.integration.model.TsuzukiRating
import tachiyomi.domain.tsuzuki.metadata.ReportedChapterCount
import tachiyomi.domain.tsuzuki.metadata.interactor.RefreshReportedChapterCounts
import tachiyomi.domain.tsuzuki.metadata.repository.ReportedChapterCountRepository
import tachiyomi.domain.tsuzuki.model.CanonicalLibraryEntry
import tachiyomi.domain.tsuzuki.model.CanonicalTitle
import tachiyomi.domain.tsuzuki.model.LibraryStatus
import tachiyomi.domain.tsuzuki.reader.interactor.canonicalReadingStartFromSnapshot
import tachiyomi.domain.tsuzuki.reader.model.CanonicalChapterProgress
import tachiyomi.domain.tsuzuki.reader.model.CanonicalReadingStart
import tachiyomi.domain.tsuzuki.reader.repository.CanonicalReadingRepository
import tachiyomi.domain.tsuzuki.reader.service.CanonicalReadingStartResolver
import tachiyomi.domain.tsuzuki.repository.CanonicalLibraryRepository
import tachiyomi.domain.tsuzuki.repository.CanonicalTitleRepository
import tachiyomi.domain.tsuzuki.repository.SourceTitleMappingRepository
import tachiyomi.domain.tsuzuki.source.interactor.ResolveCanonicalSourceManga
import kotlin.time.Clock
import kotlin.time.TimeSource

@Immutable
sealed interface CanonicalTitleScreenState {
    data object Loading : CanonicalTitleScreenState

    data class Loaded(
        val title: CanonicalTitle,
        val libraryEntry: CanonicalLibraryEntry?,
        val chapters: List<CanonicalChapterDetailItem>,
        val reportedChapterCounts: List<ReportedChapterCount> = emptyList(),
        val independentInventory: IndependentInventorySnapshot =
            IndependentInventorySnapshot(InventoryKnowledge.UNKNOWN, emptyList()),
        val addonCoverage: List<ObservedAddonCoverage> = emptyList(),
        val coverUrl: String? = null,
        val sourceCover: MangaCover? = null,
        val author: String? = null,
        val artists: List<String> = emptyList(),
        val description: String? = null,
        val genres: List<String> = emptyList(),
        val tags: List<String> = emptyList(),
        val editorialStatus: String? = null,
        val editorialFormat: String? = null,
        val titleLogoIdentity: CatalogTitleIdentity? = null,
        val ratingValue: Double? = null,
        val ratingMaxValue: Double? = null,
        val ratingVoteCount: Int? = null,
        val ratings: List<CanonicalProviderRating> = emptyList(),
        val tsuzukiRating: TsuzukiRating? = null,
        val startDate: String? = null,
        val endDate: String? = null,
        val editorialVolumeCount: Int? = null,
        val metadataSources: List<String> = emptyList(),
        val isRefreshing: Boolean = false,
        val refreshError: Throwable? = null,
        val libraryMutationInProgress: Boolean = false,
        val libraryMutationError: Throwable? = null,
        val downloadInProgressChapterId: String? = null,
        val downloadSelectionChapterId: String? = null,
        val downloadError: Throwable? = null,
        val chapterActionError: Throwable? = null,
        val chapterDiagnosticsRecording: Boolean = false,
        val chapterDiagnosticReportAvailable: Boolean = false,
        val hasReadingProgress: Boolean = false,
        val activeChapterId: String? = null,
        val readingStartInProgress: Boolean = false,
    ) : CanonicalTitleScreenState {
        val hasReadableChapters: Boolean
            get() = chapters.any { !it.inferredFromCount }
    }

    data class Error(
        val error: Throwable,
    ) : CanonicalTitleScreenState
}

enum class ChapterDiagnosticsStartOutcome {
    STARTED,
    ALREADY_RECORDING,
    UNAVAILABLE,
}

@Immutable
data class CanonicalProviderRating(
    val providerId: String,
    val value: Double,
    val maxValue: Double,
    val voteCount: Int? = null,
)

@Immutable
data class CanonicalChapterDetailItem(
    val chapter: CanonicalChapter,
    val progress: CanonicalChapterProgress?,
    val downloaded: Boolean,
    val inferredFromCount: Boolean = false,
) {
    val confirmation: CanonicalChapterConfirmation
        get() = chapter.confirmation
}

@Inject
@ViewModelKey
@ContributesIntoMap(AppScope::class, binding = binding<ViewModel>())
class CanonicalTitleScreenModel(
    private val canonicalTitleRepository: CanonicalTitleRepository,
    private val canonicalLibraryRepository: CanonicalLibraryRepository,
    private val canonicalChapterRepository: CanonicalChapterRepository,
    private val materializeInferredChapter: MaterializeInferredChapter,
    private val chapterEvidenceRepository: ChapterEvidenceRepository,
    private val getIndependentInventorySnapshot: GetIndependentInventorySnapshot,
    private val canonicalReadingRepository: CanonicalReadingRepository,
    private val getCanonicalChapterDownloadState: GetCanonicalChapterDownloadState,
    private val downloadCanonicalChapter: DownloadCanonicalChapter,
    private val canonicalDownloadRepository: CanonicalDownloadRepository,
    private val reportedChapterCountRepository: ReportedChapterCountRepository,
    private val addonRepository: AddonRepository,
    private val refreshReportedChapterCounts: RefreshReportedChapterCounts,
    private val refreshChapterEvidence: RefreshChapterEvidence,
    private val sourceTitleMappingRepository: SourceTitleMappingRepository? = null,
    private val mangaRepository: MangaRepository? = null,
    private val resolveCanonicalMetadata: ResolveCanonicalMetadata,
    private val resolveCanonicalSourceManga: ResolveCanonicalSourceManga,
    private val resolveCanonicalArtwork: ResolveCanonicalArtwork,
    private val resolveCanonicalReadingStart: CanonicalReadingStartResolver,
    private val diagnostics: ChapterInventoryDiagnostics = NoOpChapterInventoryDiagnostics,
    private val structuredDiagnostics: StructuredDiagnosticRecorder = NoOpStructuredDiagnosticRecorder,
    private val computationDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {

    private val _state = MutableStateFlow<CanonicalTitleScreenState>(CanonicalTitleScreenState.Loading)
    val state: StateFlow<CanonicalTitleScreenState> = _state.asStateFlow()

    private var canonicalTitleId: String? = null
    private var diagnosticTitleId: String? = null
    private var operation: Job? = null
    private var reconciledReloadOperation: Job? = null
    private var downloadOperation: Job? = null
    private var readingStartOperation: Job? = null
    private var transferredRatingOperation: Job? = null

    fun start(canonicalTitleId: String): Job {
        val previousTitleId = this.canonicalTitleId
        if (previousTitleId != canonicalTitleId) readingStartOperation?.cancel()
        if (previousTitleId != null && previousTitleId != canonicalTitleId && diagnosticsRecording(previousTitleId)) {
            runCatching { diagnostics.stop() }
        }
        this.canonicalTitleId = canonicalTitleId
        reconciledReloadOperation?.cancel()
        if (previousTitleId == canonicalTitleId) operation?.takeIf { it.isActive }?.let { return it }
        operation?.cancel()
        operation = viewModelScope.launch {
            val alreadyLoaded = (_state.value as? CanonicalTitleScreenState.Loaded)
                ?.takeIf { it.title.id == canonicalTitleId }
            if (alreadyLoaded == null) {
                loadCachedFirst(canonicalTitleId)
            } else {
                refreshInBackground(canonicalTitleId, forceChapterRefresh = false)
            }
        }
        transferredRatingOperation?.cancel()
        transferredRatingOperation = viewModelScope.launch {
            resolveCanonicalMetadata.observeTransferredRatings(canonicalTitleId).collectLatest { observed ->
                // Clear revoked ratings immediately. For a positive delivery, re-read after
                // the active operation so an older chapter refresh cannot overwrite it.
                if (observed != null) operation?.join()
                if (this@CanonicalTitleScreenModel.canonicalTitleId != canonicalTitleId) return@collectLatest
                val metadata = resolveCanonicalMetadata.cached(canonicalTitleId)
                val current = (_state.value as? CanonicalTitleScreenState.Loaded)
                    ?.takeIf { it.title.id == canonicalTitleId } ?: return@collectLatest
                _state.value = current.withRatingMetadata(metadata)
            }
        }
        return operation!!
    }

    fun refresh(): Job? {
        val id = canonicalTitleId ?: return null
        reconciledReloadOperation?.cancel()
        operation?.cancel()
        operation = viewModelScope.launch {
            refreshInBackground(id, forceChapterRefresh = true)
        }
        return operation
    }

    /**
     * The binding flow has already fetched and reconciled chapter evidence.
     * Reload only persisted state here; a second provider refresh can race with
     * the just-completed evidence graph and delay the newly linked chapter list.
     */
    fun reloadReconciledChapters(): Job? {
        val id = canonicalTitleId ?: return null
        // Chapter-only updates must not cancel the metadata pipeline. Keep a
        // separate cancellable operation so later revisions cannot race each other.
        reconciledReloadOperation?.cancel()
        reconciledReloadOperation = viewModelScope.launch {
            try {
                // Only the chapter snapshot is being refreshed. Restore metadata from a
                // cache validated against the current integration configuration so a chapter
                // reconciliation cannot erase valid synopsis/ratings or revive revoked sources.
                val cachedIntegrationMetadata = resolveCanonicalMetadata.cached(id)
                val local = loadLocalState(
                    canonicalTitleId = id,
                    includeIntegrationMetadata = false,
                    allowSourceNetwork = false,
                    isRefreshing = false,
                )
                if (canonicalTitleId != id) return@launch
                val refreshed = cachedIntegrationMetadata?.let { local.withIntegrationMetadata(it) } ?: local
                val current = (_state.value as? CanonicalTitleScreenState.Loaded)
                    ?.takeIf { it.title.id == id }
                _state.value = if (current == null) {
                    refreshed
                } else {
                    refreshed.copy(
                        isRefreshing = current.isRefreshing,
                        refreshError = current.refreshError,
                        libraryEntry = current.libraryEntry,
                        libraryMutationInProgress = current.libraryMutationInProgress,
                        libraryMutationError = current.libraryMutationError,
                        downloadInProgressChapterId = current.downloadInProgressChapterId,
                        downloadSelectionChapterId = current.downloadSelectionChapterId,
                        downloadError = current.downloadError,
                        chapterActionError = current.chapterActionError,
                        readingStartInProgress = current.readingStartInProgress,
                    )
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                if (canonicalTitleId != id) return@launch
                val current = (_state.value as? CanonicalTitleScreenState.Loaded)
                    ?.takeIf { it.title.id == id }
                _state.value = current?.copy(refreshError = error)
                    ?: CanonicalTitleScreenState.Error(error)
            }
        }
        return reconciledReloadOperation
    }

    fun startChapterDiagnostics() {
        val id = canonicalTitleId ?: return
        startChapterDiagnosticsForTitle(id)
    }

    /**
     * Starts a smoke-owned capture only when the app-wide in-memory slot is idle.
     * Background smoke runs must never overwrite a user's manually started report.
     */
    fun tryStartChapterDiagnostics(canonicalTitleId: String): ChapterDiagnosticsStartOutcome {
        if (canonicalTitleId.isBlank()) return ChapterDiagnosticsStartOutcome.UNAVAILABLE
        val sessionId = try {
            diagnostics.tryStart(canonicalTitleId)
        } catch (_: Exception) {
            return ChapterDiagnosticsStartOutcome.UNAVAILABLE
        }
        if (sessionId.isNullOrBlank()) {
            val recording = try {
                diagnostics.isRecordingAny()
            } catch (_: Exception) {
                false
            }
            return if (recording) {
                ChapterDiagnosticsStartOutcome.ALREADY_RECORDING
            } else {
                ChapterDiagnosticsStartOutcome.UNAVAILABLE
            }
        }
        activateChapterDiagnostics(canonicalTitleId, sessionId)
        return ChapterDiagnosticsStartOutcome.STARTED
    }

    private fun startChapterDiagnosticsForTitle(id: String): Boolean {
        val sessionId = try {
            diagnostics.tryStart(id)
        } catch (_: Exception) {
            return false
        } ?: return false
        if (sessionId.isBlank()) return false
        activateChapterDiagnostics(id, sessionId)
        return true
    }

    private fun activateChapterDiagnostics(id: String, sessionId: String) {
        if (sessionId.isBlank()) return
        diagnosticTitleId = id
        val loaded = _state.value as? CanonicalTitleScreenState.Loaded
        if (loaded?.title?.id == id) {
            recordUiDiagnosticSnapshot(
                state = loaded,
                reason = ChapterInventoryDiagnosticReason.CACHE_SNAPSHOT,
                received = loaded.chapters.count { !it.inferredFromCount },
            )
            updateDiagnosticUiState(id)
        }
    }

    fun stopChapterDiagnostics() {
        try {
            diagnostics.stop()
        } catch (_: Exception) {
            return
        }
        canonicalTitleId?.let(::updateDiagnosticUiState)
    }

    fun clearChapterDiagnostics() {
        try {
            diagnostics.clear()
        } catch (_: Exception) {
            return
        }
        diagnosticTitleId = null
        canonicalTitleId?.let(::updateDiagnosticUiState)
    }

    fun chapterDiagnosticReport(): String = try {
        diagnostics.report()
    } catch (_: Exception) {
        ""
    }

    fun addToLibrary(): Job? {
        val id = canonicalTitleId ?: return null
        val loaded = _state.value as? CanonicalTitleScreenState.Loaded ?: return null
        if (loaded.libraryEntry != null) return null

        _state.value = loaded.copy(
            libraryMutationInProgress = true,
            libraryMutationError = null,
        )
        return viewModelScope.launch {
            try {
                val now = Clock.System.now().toEpochMilliseconds()
                val entry = CanonicalLibraryEntry(
                    canonicalTitleId = id,
                    status = LibraryStatus.PLANNING,
                    favorite = true,
                    addedAt = now,
                    updatedAt = now,
                )
                canonicalLibraryRepository.upsert(entry)
                updateLibraryState(entry)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                updateLibraryError(error)
            }
        }
    }

    fun removeFromLibrary(): Job? {
        val id = canonicalTitleId ?: return null
        val loaded = _state.value as? CanonicalTitleScreenState.Loaded ?: return null
        if (loaded.libraryEntry == null) return null

        _state.value = loaded.copy(
            libraryMutationInProgress = true,
            libraryMutationError = null,
        )
        return viewModelScope.launch {
            try {
                canonicalLibraryRepository.remove(id)
                updateLibraryState(null)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                updateLibraryError(error)
            }
        }
    }

    fun openChapter(canonicalChapterId: String, onReady: (String) -> Unit): Job? {
        val loaded = _state.value as? CanonicalTitleScreenState.Loaded ?: return null
        val row = loaded.chapters.firstOrNull { it.chapter.id == canonicalChapterId } ?: return null
        return viewModelScope.launch {
            try {
                val resolved = materializeIfRequired(row)
                val state = _state.value as? CanonicalTitleScreenState.Loaded
                if (state?.title?.id == resolved.canonicalTitleId) {
                    _state.value = state.copy(chapterActionError = null)
                }
                onReady(resolved.id)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                val state = _state.value as? CanonicalTitleScreenState.Loaded
                if (state != null) _state.value = state.copy(chapterActionError = error)
            }
        }
    }

    fun startReading(onReady: (String) -> Unit): Job? {
        val loaded = _state.value as? CanonicalTitleScreenState.Loaded ?: return null
        val titleId = loaded.title.id
        if (canonicalTitleId != titleId || loaded.readingStartInProgress) return null
        _state.value = loaded.copy(readingStartInProgress = true, chapterActionError = null)
        readingStartOperation = viewModelScope.launch {
            try {
                when (val start = resolveCanonicalReadingStart.execute(titleId)) {
                    is CanonicalReadingStart.Ready -> {
                        val chapter = canonicalChapterRepository.getById(start.canonicalChapterId)
                            ?.takeIf { it.canonicalTitleId == titleId }
                            ?: throw NoSuchElementException("Reading chapter is unavailable for this canonical title")
                        if (canonicalTitleId != titleId) return@launch
                        val row = (_state.value as? CanonicalTitleScreenState.Loaded)
                            ?.chapters?.firstOrNull { it.chapter.id == chapter.id }
                            ?: CanonicalChapterDetailItem(chapter, progress = null, downloaded = false)
                        val resolved = materializeIfRequired(row)
                        if (canonicalTitleId == titleId && resolved.canonicalTitleId == titleId) {
                            onReady(resolved.id)
                        }
                    }
                    is CanonicalReadingStart.Unavailable -> {
                        throw start.reason ?: IllegalStateException("Canonical reading start is unavailable")
                    }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                val current = (_state.value as? CanonicalTitleScreenState.Loaded)
                    ?.takeIf { it.title.id == titleId }
                if (current != null) _state.value = current.copy(chapterActionError = error)
            } finally {
                val current = (_state.value as? CanonicalTitleScreenState.Loaded)
                    ?.takeIf { it.title.id == titleId }
                if (current != null) _state.value = current.copy(readingStartInProgress = false)
            }
        }
        return readingStartOperation
    }

    private suspend fun materializeIfRequired(row: CanonicalChapterDetailItem): CanonicalChapter {
        val resolved = OpenCanonicalChapter(materializeInferredChapter).execute(row.chapter)
        if (resolved.id != row.chapter.id) {
            val state = _state.value as? CanonicalTitleScreenState.Loaded
            if (state != null) {
                _state.value = state.copy(
                    chapters = state.chapters.map {
                        if (it.chapter.id == row.chapter.id) {
                            it.copy(chapter = resolved, inferredFromCount = false)
                        } else {
                            it
                        }
                    },
                    downloadInProgressChapterId = state.downloadInProgressChapterId
                        ?.let { if (it == row.chapter.id) resolved.id else it },
                )
            }
        }
        return resolved
    }

    fun requestDownload(canonicalChapterId: String): Job? {
        val loaded = _state.value as? CanonicalTitleScreenState.Loaded ?: return null
        if (loaded.chapters.none { it.chapter.id == canonicalChapterId }) return null
        downloadOperation?.cancel()
        _state.value = loaded.copy(
            downloadInProgressChapterId = canonicalChapterId,
            downloadSelectionChapterId = null,
            downloadError = null,
        )
        downloadOperation = viewModelScope.launch {
            try {
                val resolved = materializeIfRequired(
                    loaded.chapters.first { it.chapter.id == canonicalChapterId },
                )
                applyDownloadResult(downloadCanonicalChapter.execute(resolved.id))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                val state = _state.value as? CanonicalTitleScreenState.Loaded
                if (state != null) {
                    _state.value = state.copy(
                        downloadInProgressChapterId = null,
                        downloadError = error,
                    )
                }
            }
        }
        return downloadOperation
    }

    fun downloadSelectedOption(option: ContentOption): Job? {
        val loaded = _state.value as? CanonicalTitleScreenState.Loaded ?: return null
        val chapterId = loaded.downloadSelectionChapterId ?: option.canonicalChapterId
        if (option.canonicalChapterId != chapterId) return null

        downloadOperation?.cancel()
        _state.value = loaded.copy(
            downloadInProgressChapterId = chapterId,
            downloadSelectionChapterId = null,
            downloadError = null,
        )
        downloadOperation = viewModelScope.launch {
            val result = downloadCanonicalChapter.execute(
                canonicalChapterId = chapterId,
                selectedOption = option,
            )
            applyDownloadResult(result)
        }
        return downloadOperation
    }

    fun dismissDownloadSelector() {
        val loaded = _state.value as? CanonicalTitleScreenState.Loaded ?: return
        _state.value = loaded.copy(downloadSelectionChapterId = null)
    }

    private suspend fun loadCachedFirst(canonicalTitleId: String) {
        val initialStart = TimeSource.Monotonic.markNow()
        _state.value = CanonicalTitleScreenState.Loading
        try {
            // Render only local/cached state first. Network/provider refresh must
            // never be on the critical path to opening a title.
            _state.value = loadLocalState(
                canonicalTitleId = canonicalTitleId,
                includeIntegrationMetadata = false,
                allowSourceNetwork = false,
                isRefreshing = true,
            )
            val cachedIntegrationMetadata = try {
                resolveCanonicalMetadata.cached(canonicalTitleId)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                null
            }
            if (cachedIntegrationMetadata != null && this.canonicalTitleId == canonicalTitleId) {
                val current = (_state.value as? CanonicalTitleScreenState.Loaded)
                    ?.takeIf { it.title.id == canonicalTitleId }
                if (current != null) {
                    _state.value = current.withIntegrationMetadata(cachedIntegrationMetadata)
                }
            }
            recordPublishedSnapshot(canonicalTitleId, DiagnosticChapterUiPhase.CACHED_PUBLICATION)
            logcat {
                "TsuzukiPerf detail cached chapters=" +
                    "${(_state.value as? CanonicalTitleScreenState.Loaded)?.chapters?.size ?: 0} " +
                    "metadata=${cachedIntegrationMetadata != null} " +
                    "elapsed=${initialStart.elapsedNow()}"
            }
            refreshInBackground(canonicalTitleId, forceChapterRefresh = false)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            _state.value = CanonicalTitleScreenState.Error(error)
        }
    }

    private suspend fun refreshInBackground(
        canonicalTitleId: String,
        forceChapterRefresh: Boolean,
    ) {
        val refreshStart = TimeSource.Monotonic.markNow()
        val trace = if (structuredDiagnostics.detailedCaptureActive) {
            runCatching {
                DiagnosticTrace.start(
                    recorder = structuredDiagnostics,
                    workflow = DiagnosticWorkflow.CHAPTER_REFRESH,
                    canonicalTitleId = canonicalTitleId,
                    subsystem = DiagnosticSubsystem.APP,
                )
            }.getOrNull()
        } else {
            null
        }
        val before = _state.value as? CanonicalTitleScreenState.Loaded
        if (before != null) {
            _state.value = before.copy(isRefreshing = true, refreshError = null)
        }

        recordPublishedSnapshot(canonicalTitleId, DiagnosticChapterUiPhase.REFRESH_STARTED, trace)
        try {
            val refreshResults = coroutineScope {
                val chapterRefresh = async(computationDispatcher) {
                    TitleRefreshes.start(
                        refreshChapterEvidence,
                        canonicalTitleId,
                        forceChapterRefresh,
                        computationDispatcher,
                    ).observe {
                        withContext(Dispatchers.Main.immediate) {
                            publishChapterRefreshStage(canonicalTitleId, trace)
                        }
                    }.exceptionOrNull()
                }
                val metadataRefresh = async(computationDispatcher) {
                    // A provider can take much longer than the chapter budget to answer.
                    // Keep the detail refresh finite without dropping cached metadata.
                    withTimeoutOrNull(METADATA_REFRESH_LIMIT_MS) {
                        resolveCanonicalMetadata.execute(
                            canonicalTitleId = canonicalTitleId,
                            forceRefresh = forceChapterRefresh,
                        )
                    } ?: Result.failure(IllegalStateException("Metadata refresh timed out"))
                }

                val metadataResult = metadataRefresh.await()
                val metadataElapsed = refreshStart.elapsedNow()
                val refreshedCounts = reportedChapterCountRepository.getByTitle(canonicalTitleId)
                val current = (_state.value as? CanonicalTitleScreenState.Loaded)
                    ?.takeIf {
                        it.title.id == canonicalTitleId &&
                            this@CanonicalTitleScreenModel.canonicalTitleId == canonicalTitleId
                    }
                if (current != null) {
                    // Publish completed metadata independently of chapter reconciliation.
                    // Chapter refresh can take seconds or be cancelled without invalidating
                    // already verified synopsis, ratings, genres or editorial facts.
                    val enriched = metadataResult.getOrNull()
                        ?.let { current.withIntegrationMetadata(it) } ?: current
                    val rowMergeStarted = System.nanoTime()
                    val mergedChapters = withMetadataSlots(
                        canonicalTitleId,
                        current.chapters.filterNot(CanonicalChapterDetailItem::inferredFromCount),
                        refreshedCounts,
                    )
                    traceChapterUiStage(
                        canonicalTitleId,
                        DiagnosticChapterUiPhase.METADATA_ROW_MERGE,
                        rowMergeStarted,
                        mergedChapters.size,
                    )
                    _state.value = enriched.copy(
                        reportedChapterCounts = refreshedCounts,
                        chapters = mergedChapters,
                        refreshError = metadataResult.exceptionOrNull(),
                    )
                    recordPublishedSnapshot(
                        canonicalTitleId,
                        DiagnosticChapterUiPhase.METADATA_PUBLICATION,
                        trace,
                        refreshStart.elapsedNow().inWholeMilliseconds,
                    )
                }

                val chapterError = chapterRefresh.await()
                logcat {
                    "TsuzukiPerf detail refresh metadataElapsed=$metadataElapsed " +
                        "chapterElapsed=${refreshStart.elapsedNow()} " +
                        "metadataError=${metadataResult.isFailure} chapterError=${chapterError != null}"
                }
                metadataResult to chapterError
            }

            val refreshed = loadLocalState(
                canonicalTitleId = canonicalTitleId,
                includeIntegrationMetadata = refreshResults.first.isSuccess,
                integrationMetadataOverride = refreshResults.first.getOrNull(),
                allowSourceNetwork = false,
                isRefreshing = false,
                refreshError = refreshResults.first.exceptionOrNull() ?: refreshResults.second,
            )
            logcat {
                "TsuzukiPerf detail ready chapters=${refreshed.chapters.size} " +
                    "elapsed=${refreshStart.elapsedNow()}"
            }
            val current = _state.value as? CanonicalTitleScreenState.Loaded
            _state.value = if (current == null || current.title.id != canonicalTitleId) {
                refreshed
            } else {
                val usable = if (refreshed.refreshError == null) {
                    refreshed
                } else {
                    refreshed.preserveUsableContent(current, preserveRatings = refreshResults.first.isFailure)
                }
                usable.copy(
                    libraryEntry = current.libraryEntry,
                    libraryMutationInProgress = current.libraryMutationInProgress,
                    libraryMutationError = current.libraryMutationError,
                    downloadInProgressChapterId = current.downloadInProgressChapterId,
                    downloadSelectionChapterId = current.downloadSelectionChapterId,
                    downloadError = current.downloadError,
                    chapterActionError = current.chapterActionError,
                    readingStartInProgress = current.readingStartInProgress,
                )
            }
            recordPublishedSnapshot(
                canonicalTitleId,
                DiagnosticChapterUiPhase.FINAL_PUBLICATION,
                trace,
                refreshStart.elapsedNow().inWholeMilliseconds,
            )
        } catch (error: CancellationException) {
            recordPublishedSnapshot(
                canonicalTitleId,
                DiagnosticChapterUiPhase.REFRESH_CANCELLED,
                trace,
                refreshStart.elapsedNow().inWholeMilliseconds,
            )
            throw error
        } catch (error: Throwable) {
            val current = _state.value as? CanonicalTitleScreenState.Loaded
            _state.value = current?.copy(
                isRefreshing = false,
                refreshError = error,
            ) ?: CanonicalTitleScreenState.Error(error)
            recordPublishedSnapshot(
                canonicalTitleId,
                DiagnosticChapterUiPhase.REFRESH_FAILED,
                trace,
                refreshStart.elapsedNow().inWholeMilliseconds,
            )
        }
    }

    private suspend fun publishChapterRefreshStage(
        canonicalTitleId: String,
        trace: DiagnosticTrace?,
    ) {
        if ((_state.value as? CanonicalTitleScreenState.Loaded)?.title?.id != canonicalTitleId) return
        val staged = loadChapterState(canonicalTitleId)
        val latest = (_state.value as? CanonicalTitleScreenState.Loaded)
            ?.takeIf { it.title.id == canonicalTitleId }
            ?: return
        val retainObservedChapters = staged.chapters.none { !it.inferredFromCount } &&
            latest.chapters.any { !it.inferredFromCount }
        _state.value = latest.copy(
            chapters = if (retainObservedChapters) latest.chapters else staged.chapters,
            addonCoverage = staged.addonCoverage,
            independentInventory = staged.independentInventory,
            reportedChapterCounts = staged.reportedCounts,
            hasReadingProgress = if (retainObservedChapters) latest.hasReadingProgress else staged.hasReadingProgress,
            activeChapterId = if (retainObservedChapters) latest.activeChapterId else staged.activeChapterId,
            isRefreshing = true,
            refreshError = latest.refreshError,
        )
        recordUiDiagnosticSnapshot(
            state = _state.value as CanonicalTitleScreenState.Loaded,
            reason = ChapterInventoryDiagnosticReason.CACHE_SNAPSHOT,
            received = staged.received,
        )
        recordPublishedSnapshot(canonicalTitleId, DiagnosticChapterUiPhase.PROGRESSIVE_PUBLICATION, trace)
    }

    /** Capture actual published state, not merely the database result before preservation/merge. */
    private fun recordPublishedSnapshot(
        titleId: String,
        phase: DiagnosticChapterUiPhase,
        trace: DiagnosticTrace? = null,
        durationMillis: Long? = null,
    ) {
        if (!structuredDiagnostics.detailedCaptureActive) return
        runCatching {
            val loaded = (_state.value as? CanonicalTitleScreenState.Loaded)?.takeIf { it.title.id == titleId }
            val rows = loaded?.chapters.orEmpty()
            val inferred = rows.count(CanonicalChapterDetailItem::inferredFromCount)
            val provisional = rows.count {
                !it.inferredFromCount &&
                    it.confirmation == CanonicalChapterConfirmation.PROVISIONAL
            }
            val conflicted = rows.count {
                !it.inferredFromCount &&
                    it.confirmation == CanonicalChapterConfirmation.CONFLICTED
            }
            val outcome = when {
                phase == DiagnosticChapterUiPhase.REFRESH_CANCELLED -> DiagnosticOutcome.CANCELLED
                phase == DiagnosticChapterUiPhase.REFRESH_FAILED || loaded == null -> DiagnosticOutcome.FAILED
                loaded.refreshError != null -> DiagnosticOutcome.PARTIAL
                rows.isEmpty() -> DiagnosticOutcome.EMPTY
                inferred + provisional + conflicted > 0 -> DiagnosticOutcome.PARTIAL
                else -> DiagnosticOutcome.SUCCEEDED
            }
            val publicationTrace = trace?.child() ?: DiagnosticTrace.start(
                recorder = structuredDiagnostics,
                workflow = DiagnosticWorkflow.OPEN_TITLE,
                canonicalTitleId = titleId,
                subsystem = DiagnosticSubsystem.APP,
            )
            publicationTrace.event(
                subsystem = DiagnosticSubsystem.APP,
                name = DiagnosticEventName.CHAPTER_UI_SNAPSHOT,
                stage = DiagnosticStage.RENDER,
                outcome = outcome,
                durationMillis = durationMillis,
                attributes = mapOf(
                    DiagnosticAttribute.CHAPTER_UI_PHASE to DiagnosticAttributeValue.Code(phase),
                    DiagnosticAttribute.ITEM_COUNT to DiagnosticAttributeValue.Number(rows.size.toLong()),
                    DiagnosticAttribute.CHAPTER_COUNT to
                        DiagnosticAttributeValue.Number((rows.size - inferred).toLong()),
                    DiagnosticAttribute.CHAPTER_INFERRED_COUNT to DiagnosticAttributeValue.Number(inferred.toLong()),
                    DiagnosticAttribute.CHAPTER_PROVISIONAL_COUNT to
                        DiagnosticAttributeValue.Number(provisional.toLong()),
                    DiagnosticAttribute.CHAPTER_CONFLICTED_COUNT to DiagnosticAttributeValue.Number(
                        conflicted.toLong(),
                    ),
                    DiagnosticAttribute.METADATA_SOURCE_COUNT to
                        DiagnosticAttributeValue.Number(loaded?.metadataSources.orEmpty().size.toLong()),
                    DiagnosticAttribute.GENRE_COUNT to
                        DiagnosticAttributeValue.Number(loaded?.genres.orEmpty().size.toLong()),
                    DiagnosticAttribute.AUTHOR_PRESENT to DiagnosticAttributeValue.Flag(
                        !loaded?.author.isNullOrBlank(),
                    ),
                    DiagnosticAttribute.DESCRIPTION_PRESENT to
                        DiagnosticAttributeValue.Flag(!loaded?.description.isNullOrBlank()),
                    DiagnosticAttribute.COVER_PRESENT to
                        DiagnosticAttributeValue.Flag(loaded?.coverUrl != null || loaded?.sourceCover != null),
                    DiagnosticAttribute.RATING_PRESENT to
                        DiagnosticAttributeValue.Flag(
                            loaded?.ratingValue != null || loaded?.ratings.orEmpty().isNotEmpty(),
                        ),
                    DiagnosticAttribute.TSUZUKI_RATING_PRESENT to
                        DiagnosticAttributeValue.Flag(loaded?.tsuzukiRating != null),
                    DiagnosticAttribute.COMPLETED to DiagnosticAttributeValue.Flag(loaded?.isRefreshing == false),
                ),
            )
        }
    }

    /** Separate slow local chapter loading and main-thread row building from network timing. */
    private fun traceChapterUiStage(
        titleId: String,
        phase: DiagnosticChapterUiPhase,
        startedNanos: Long,
        chapterCount: Int,
    ) {
        val duration = ((System.nanoTime() - startedNanos) / 1_000_000L).coerceAtLeast(0)
        traceChapterUiDuration(titleId, phase, duration, chapterCount)
    }

    fun recordChapterSortDuration(durationMillis: Long, chapterCount: Int) {
        canonicalTitleId?.let { titleId ->
            traceChapterUiDuration(titleId, DiagnosticChapterUiPhase.CHAPTER_SORT, durationMillis, chapterCount)
        }
    }

    private fun traceChapterUiDuration(
        titleId: String,
        phase: DiagnosticChapterUiPhase,
        duration: Long,
        chapterCount: Int,
    ) {
        if (!structuredDiagnostics.detailedCaptureActive || duration < 16L) return
        runCatching {
            structuredDiagnostics.record(
                StructuredDiagnosticEvent(
                    timestampMillis = System.currentTimeMillis(),
                    severity = DiagnosticSeverity.DEBUG,
                    subsystem = DiagnosticSubsystem.APP,
                    name = DiagnosticEventName.CHAPTER_UI_PHASE,
                    sessionId = structuredDiagnostics.sessionId,
                    operationId = null,
                    stage = DiagnosticStage.RENDER,
                    outcome = DiagnosticOutcome.SUCCEEDED,
                    durationMillis = duration.coerceAtMost(86_400_000L),
                    attributes = buildMap {
                        put(DiagnosticAttribute.CHAPTER_UI_PHASE.name.lowercase(), DiagnosticAttributeValue.Code(phase))
                        put(
                            DiagnosticAttribute.ITEM_COUNT.name.lowercase(),
                            DiagnosticAttributeValue.Number(chapterCount.toLong()),
                        )
                        structuredDiagnostics.canonicalTitleReference(titleId)?.let { ref ->
                            put(
                                DiagnosticAttribute.CANONICAL_TITLE_REF.name.lowercase(),
                                DiagnosticAttributeValue.Text(ref),
                            )
                        }
                    },
                ),
            )
        }
    }

    private data class LocalChapterState(
        val chapters: List<CanonicalChapterDetailItem>,
        val reportedCounts: List<ReportedChapterCount>,
        val independentInventory: IndependentInventorySnapshot,
        val addonCoverage: List<ObservedAddonCoverage>,
        val hasReadingProgress: Boolean,
        val activeChapterId: String?,
        val received: Int,
    )

    private suspend fun loadChapterState(canonicalTitleId: String): LocalChapterState =
        withContext(computationDispatcher) {
            val chapterQueryStarted = System.nanoTime()
            val chapters = canonicalChapterRepository.getByCanonicalTitleId(canonicalTitleId)
            traceChapterUiStage(
                canonicalTitleId,
                DiagnosticChapterUiPhase.CHAPTERS_QUERY,
                chapterQueryStarted,
                chapters.size,
            )
            val supportSnapshot = chapterEvidenceRepository.getSupportSnapshot(canonicalTitleId)
            // Optional inventory metadata must never block an already readable title.
            val independentInventory = try {
                getIndependentInventorySnapshot.execute(canonicalTitleId)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                IndependentInventorySnapshot(InventoryKnowledge.UNKNOWN, emptyList())
            }
            val supportedChapterIds = supportSnapshot.mappedCanonicalChapterIds
            val addonNames = try {
                addonRepository.snapshot().associate { it.id.value to it.displayName }
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                emptyMap()
            }
            val progressByChapter = canonicalReadingRepository
                .getProgressByCanonicalTitleId(canonicalTitleId)
                .associateBy(CanonicalChapterProgress::canonicalChapterId)
            val hasReadingProgress = chapters.any { chapter ->
                progressByChapter[chapter.id]?.let { progress ->
                    progress.read || progress.lastPageRead > 0 || !progress.lastVariantId.isNullOrBlank()
                } == true
            }
            val activeChapterId = if (hasReadingProgress) {
                val start = canonicalReadingStartFromSnapshot(canonicalTitleId, chapters, progressByChapter)
                (start as? CanonicalReadingStart.Ready)?.canonicalChapterId
            } else {
                null
            }
            val canonicalDownloadIds = canonicalDownloadRepository
                .getChapterIdsByCanonicalTitle(canonicalTitleId)
            val reportedCounts = reportedChapterCountRepository.getByTitle(canonicalTitleId)
            val rowBuildStarted = System.nanoTime()
            val details = chapters.mapNotNull { chapter ->
                val progress = progressByChapter[chapter.id]
                val downloaded = chapter.id in canonicalDownloadIds
                if (!isVisibleCanonicalChapter(
                        chapter,
                        progress != null,
                        chapter.id in supportedChapterIds,
                        downloaded,
                    )
                ) {
                    null
                } else {
                    CanonicalChapterDetailItem(
                        chapter = chapter,
                        progress = progress,
                        downloaded = downloaded,
                    )
                }
            }
            val result = LocalChapterState(
                chapters = withMetadataSlots(canonicalTitleId, details, reportedCounts),
                reportedCounts = reportedCounts,
                independentInventory = independentInventory,
                addonCoverage = observedAddonCoverage(chapters, supportSnapshot.addonMappedChapterIds, addonNames),
                hasReadingProgress = hasReadingProgress,
                activeChapterId = activeChapterId,
                received = chapters.size,
            )
            traceChapterUiStage(canonicalTitleId, DiagnosticChapterUiPhase.ROWS_BUILD, rowBuildStarted, chapters.size)
            result
        }

    private suspend fun loadLocalState(
        canonicalTitleId: String,
        includeIntegrationMetadata: Boolean,
        integrationMetadataOverride: ResolvedMetadata? = null,
        allowSourceNetwork: Boolean = includeIntegrationMetadata,
        isRefreshing: Boolean,
        refreshError: Throwable? = null,
    ): CanonicalTitleScreenState.Loaded {
        val title = canonicalTitleRepository.getById(canonicalTitleId)
            ?: throw NoSuchElementException("Canonical title not found: $canonicalTitleId")
        val libraryEntry = canonicalLibraryRepository.get(canonicalTitleId)
        val chapterState = loadChapterState(canonicalTitleId)
        val canonicalArtwork = try {
            resolveCanonicalArtwork.execute(canonicalTitleId)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            null
        }
        var metadata = try {
            resolveCanonicalSourceManga.execute(
                canonicalTitleId = canonicalTitleId,
                allowNetwork = allowSourceNetwork,
            )
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            null
        }
        if (metadata == null) {
            val metadataSources = sourceTitleMappingRepository
                ?.getByCanonicalTitleId(canonicalTitleId)
                .orEmpty()
                .sortedByDescending { it.preferredOverride }
            for (source in metadataSources) {
                val manga = try {
                    source.mihonMangaId
                        ?.let { mangaRepository?.getMangaById(it) }
                        ?: mangaRepository?.getMangaByUrlAndSourceId(source.sourceUrl, source.sourceId)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Throwable) {
                    null
                }
                if (
                    manga != null &&
                    (
                        !manga.thumbnailUrl.isNullOrBlank() ||
                            !manga.description.isNullOrBlank() ||
                            !manga.author.isNullOrBlank()
                        )
                ) {
                    metadata = manga
                    break
                }
            }
        }

        val integrationMetadata = if (includeIntegrationMetadata) {
            integrationMetadataOverride ?: try {
                resolveCanonicalMetadata
                    .execute(canonicalTitleId)
                    .getOrNull()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                null
            }
        } else {
            null
        }
        val resolvedProviderCover = integrationMetadata?.artworkUrl?.value ?: canonicalArtwork?.coverUrl
        logcat {
            "TsuzukiCover detail title=${canonicalTitleId.take(8)} " +
                "integrationRequested=$includeIntegrationMetadata " +
                "provider=${!resolvedProviderCover.isNullOrBlank()} " +
                "source=${metadata != null && !metadata.thumbnailUrl.isNullOrBlank()}"
        }

        val loaded = CanonicalTitleScreenState.Loaded(
            title = title,
            libraryEntry = libraryEntry,
            chapters = chapterState.chapters,
            reportedChapterCounts = chapterState.reportedCounts,
            independentInventory = chapterState.independentInventory,
            addonCoverage = chapterState.addonCoverage,
            coverUrl = canonicalArtwork?.coverUrl,
            sourceCover = metadata?.asMangaCover(),
            author = metadata?.author,
            description = metadata?.description,
            genres = metadata?.genre.orEmpty(),
            hasReadingProgress = chapterState.hasReadingProgress,
            activeChapterId = chapterState.activeChapterId,
            isRefreshing = isRefreshing,
            refreshError = refreshError,
        ).let { local ->
            integrationMetadata?.let { metadata -> local.withIntegrationMetadata(metadata) } ?: local
        }
        val cacheReason = if (isRefreshing) {
            ChapterInventoryDiagnosticReason.CACHE_SNAPSHOT
        } else {
            ChapterInventoryDiagnosticReason.REFRESHED_SNAPSHOT
        }
        recordUiDiagnosticSnapshot(
            state = loaded,
            reason = cacheReason,
            received = chapterState.received,
        )
        return loaded.copy(
            chapterDiagnosticsRecording = diagnosticsRecording(canonicalTitleId),
            chapterDiagnosticReportAvailable = diagnosticReportAvailable(canonicalTitleId),
        )
    }

    private fun CanonicalTitleScreenState.Loaded.withRatingMetadata(
        metadata: ResolvedMetadata?,
    ): CanonicalTitleScreenState.Loaded {
        val updated = withIntegrationMetadata(metadata ?: ResolvedMetadata())
        return copy(
            ratingValue = updated.ratingValue,
            ratingMaxValue = updated.ratingMaxValue,
            ratingVoteCount = updated.ratingVoteCount,
            ratings = updated.ratings,
            tsuzukiRating = updated.tsuzukiRating,
        )
    }

    private fun CanonicalTitleScreenState.Loaded.withIntegrationMetadata(
        metadata: ResolvedMetadata,
    ): CanonicalTitleScreenState.Loaded {
        val resolvedRatings = metadata.ratings
            .ifEmpty { listOfNotNull(metadata.ratingDetails) }
        val integrationRatings = resolvedRatings.map { rating ->
            CanonicalProviderRating(
                providerId = rating.providerId.value,
                value = rating.value.value,
                maxValue = rating.value.maxValue,
                voteCount = rating.value.voteCount,
            )
        }
        val sources = buildList {
            addAll(
                listOfNotNull(
                    metadata.title?.let { it.attribution ?: it.providerId.value },
                    metadata.synopsis?.let { it.attribution ?: it.providerId.value },
                    metadata.artworkUrl?.let { it.attribution ?: it.providerId.value },
                    metadata.authors?.let { it.attribution ?: it.providerId.value },
                    metadata.artists?.let { it.attribution ?: it.providerId.value },
                    metadata.genres?.let { it.attribution ?: it.providerId.value },
                    metadata.tags?.let { it.attribution ?: it.providerId.value },
                    metadata.status?.let { it.attribution ?: it.providerId.value },
                    metadata.format?.let { it.attribution ?: it.providerId.value },
                    metadata.startDate?.let { it.attribution ?: it.providerId.value },
                    metadata.endDate?.let { it.attribution ?: it.providerId.value },
                    metadata.editorialVolumeCount?.let { it.attribution ?: it.providerId.value },
                ),
            )
            resolvedRatings.forEach { rating ->
                add(rating.attribution ?: rating.providerId.value)
            }
        }.distinct()

        return copy(
            coverUrl = metadata.artworkUrl?.value ?: coverUrl,
            author = metadata.authors
                ?.value
                ?.filter(String::isNotBlank)
                ?.takeIf(List<String>::isNotEmpty)
                ?.joinToString()
                ?: author,
            artists = metadata.artists?.value?.filter(String::isNotBlank) ?: artists,
            description = metadata.synopsis?.value ?: description,
            genres = metadata.genres?.value ?: genres,
            tags = metadata.tags?.value ?: tags,
            editorialStatus = metadata.status?.value ?: editorialStatus,
            editorialFormat = metadata.format?.value ?: editorialFormat,
            titleLogoIdentity = catalogTitleIdentityFromMetadata(
                metadata.format?.value,
                metadata.externalIds.mapKeys { (integrationId, _) -> integrationId.value },
            )
                .takeIf { it.clearLogoLookupKey() != null } ?: titleLogoIdentity,
            // A successful metadata snapshot is authoritative, including empty or removed ratings.
            ratingValue = integrationRatings.firstOrNull()?.value,
            ratingMaxValue = integrationRatings.firstOrNull()?.maxValue,
            ratingVoteCount = integrationRatings.firstOrNull()?.voteCount,
            ratings = integrationRatings,
            tsuzukiRating = metadata.tsuzukiRating,
            startDate = metadata.startDate?.value ?: startDate,
            endDate = metadata.endDate?.value ?: endDate,
            editorialVolumeCount = metadata.editorialVolumeCount?.value ?: editorialVolumeCount,
            metadataSources = sources.ifEmpty { metadataSources },
        )
    }

    private fun CanonicalTitleScreenState.Loaded.preserveUsableContent(
        previous: CanonicalTitleScreenState.Loaded,
        preserveRatings: Boolean,
    ): CanonicalTitleScreenState.Loaded {
        val retainObservedChapters = chapters.none { !it.inferredFromCount } &&
            previous.chapters.any { !it.inferredFromCount }
        return copy(
            coverUrl = coverUrl ?: previous.coverUrl,
            sourceCover = sourceCover ?: previous.sourceCover,
            author = author ?: previous.author,
            artists = artists.ifEmpty { previous.artists },
            description = description ?: previous.description,
            genres = genres.ifEmpty { previous.genres },
            tags = tags.ifEmpty { previous.tags },
            editorialStatus = editorialStatus ?: previous.editorialStatus,
            editorialFormat = editorialFormat ?: previous.editorialFormat,
            titleLogoIdentity = titleLogoIdentity ?: previous.titleLogoIdentity,
            ratingValue = if (preserveRatings) previous.ratingValue else ratingValue,
            ratingMaxValue = if (preserveRatings) previous.ratingMaxValue else ratingMaxValue,
            ratingVoteCount = if (preserveRatings) previous.ratingVoteCount else ratingVoteCount,
            ratings = if (preserveRatings) previous.ratings else ratings,
            tsuzukiRating = if (preserveRatings) previous.tsuzukiRating else tsuzukiRating,
            startDate = startDate ?: previous.startDate,
            endDate = endDate ?: previous.endDate,
            editorialVolumeCount = editorialVolumeCount ?: previous.editorialVolumeCount,
            metadataSources = metadataSources.ifEmpty { previous.metadataSources },
            chapters = if (retainObservedChapters) previous.chapters else chapters,
            hasReadingProgress = if (retainObservedChapters) previous.hasReadingProgress else hasReadingProgress,
            activeChapterId = if (retainObservedChapters) previous.activeChapterId else activeChapterId,
        )
    }

    private fun recordUiDiagnosticSnapshot(
        state: CanonicalTitleScreenState.Loaded,
        reason: ChapterInventoryDiagnosticReason,
        received: Int,
    ) {
        if (!diagnosticsRecording(state.title.id)) return
        val realRows = state.chapters.filterNot(CanonicalChapterDetailItem::inferredFromCount)
        val provisional = realRows.count {
            it.confirmation == CanonicalChapterConfirmation.PROVISIONAL
        }
        val conflicted = realRows.count {
            it.confirmation == CanonicalChapterConfirmation.CONFLICTED
        }
        val inferred = state.chapters.count(CanonicalChapterDetailItem::inferredFromCount)
        val discarded = (received - realRows.size).coerceAtLeast(0)
        val labels = state.chapters.mapNotNull { item ->
            ChapterInventoryDiagnosticLabels.fromIdentity(item.chapter.identity)
        }
        val (boundaryLabels, gaps) = ChapterInventoryDiagnosticLabels.boundariesAndGaps(labels)
        val outcome = when {
            received == 0 && state.chapters.isEmpty() -> ChapterInventoryDiagnosticOutcome.EMPTY
            provisional > 0 || conflicted > 0 || inferred > 0 || discarded > 0 ->
                ChapterInventoryDiagnosticOutcome.PARTIAL
            else -> ChapterInventoryDiagnosticOutcome.SUCCESS
        }
        val reasons = buildMap {
            put(reason, 1)
            if (provisional > 0) put(ChapterInventoryDiagnosticReason.LOW_CONFIDENCE, provisional)
            if (conflicted > 0) put(ChapterInventoryDiagnosticReason.IDENTITY_MISMATCH, conflicted)
            if (discarded > 0) put(ChapterInventoryDiagnosticReason.FILTERED_FROM_UI, discarded)
        }
        diagnostics.recordIfEnabled(
            state.title.id,
            ChapterInventoryDiagnosticEvent(
                stage = ChapterInventoryDiagnosticStage.UI,
                outcome = outcome,
                received = received.coerceAtLeast(0),
                accepted = realRows.size,
                provisional = provisional,
                discarded = discarded,
                inferred = inferred,
                labels = boundaryLabels,
                gaps = gaps,
                reasons = reasons,
            ),
        )
    }

    private fun diagnosticsRecording(canonicalTitleId: String): Boolean = try {
        diagnostics.isRecording(canonicalTitleId)
    } catch (_: Exception) {
        false
    }

    private fun updateDiagnosticUiState(canonicalTitleId: String) {
        val loaded = _state.value as? CanonicalTitleScreenState.Loaded ?: return
        if (loaded.title.id != canonicalTitleId) return
        _state.value = loaded.copy(
            chapterDiagnosticsRecording = diagnosticsRecording(canonicalTitleId),
            chapterDiagnosticReportAvailable = diagnosticReportAvailable(canonicalTitleId),
        )
    }

    private fun diagnosticReportAvailable(canonicalTitleId: String): Boolean =
        diagnosticTitleId == canonicalTitleId && chapterDiagnosticReport().isNotBlank()

    private fun withMetadataSlots(
        titleId: String,
        realRows: List<CanonicalChapterDetailItem>,
        reportedCounts: List<ReportedChapterCount>,
    ): List<CanonicalChapterDetailItem> {
        val byId = realRows.associateBy { it.chapter.id }
        return buildCanonicalChapterOutline(titleId, realRows.map { it.chapter }, reportedCounts)
            .map { entry ->
                byId[entry.chapter.id] ?: CanonicalChapterDetailItem(
                    chapter = entry.chapter,
                    progress = null,
                    downloaded = false,
                    inferredFromCount = entry.inferredFromReportedCount,
                )
            }
    }

    private fun applyDownloadResult(result: CanonicalDownloadPreparation) {
        val loaded = _state.value as? CanonicalTitleScreenState.Loaded ?: return
        _state.value = when (result) {
            is CanonicalDownloadPreparation.Complete -> loaded.copy(
                chapters = loaded.chapters.map { item ->
                    if (item.chapter.id == result.canonicalChapterId) {
                        item.copy(downloaded = true)
                    } else {
                        item
                    }
                },
                downloadInProgressChapterId = null,
                downloadSelectionChapterId = null,
                downloadError = null,
            )
            is CanonicalDownloadPreparation.SelectionRequired -> loaded.copy(
                downloadInProgressChapterId = null,
                downloadSelectionChapterId = result.canonicalChapterId,
                downloadError = null,
            )
            is CanonicalDownloadPreparation.Unavailable -> loaded.copy(
                downloadInProgressChapterId = null,
                downloadSelectionChapterId = null,
                downloadError = IllegalStateException("No content option is available for this chapter."),
            )
            is CanonicalDownloadPreparation.Failed -> loaded.copy(
                downloadInProgressChapterId = null,
                downloadSelectionChapterId = null,
                downloadError = result.error,
            )
        }
    }

    private fun updateLibraryState(entry: CanonicalLibraryEntry?) {
        val loaded = _state.value as? CanonicalTitleScreenState.Loaded ?: return
        _state.value = loaded.copy(
            libraryEntry = entry,
            libraryMutationInProgress = false,
            libraryMutationError = null,
        )
    }

    private fun updateLibraryError(error: Throwable) {
        val loaded = _state.value as? CanonicalTitleScreenState.Loaded ?: return
        _state.value = loaded.copy(
            libraryMutationInProgress = false,
            libraryMutationError = error,
        )
    }

    private companion object {
        const val METADATA_REFRESH_LIMIT_MS = 25_000L
    }
}
