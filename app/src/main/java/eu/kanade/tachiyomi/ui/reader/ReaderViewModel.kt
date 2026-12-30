package eu.kanade.tachiyomi.ui.reader

import android.content.Context
import android.net.Uri
import androidx.annotation.IntRange
import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.createSavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.CreationExtras
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.Assisted
import dev.zacsweers.metro.AssistedFactory
import dev.zacsweers.metro.AssistedInject
import dev.zacsweers.metro.ContributesIntoMap
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactory
import dev.zacsweers.metrox.viewmodel.ViewModelAssistedFactoryKey
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.chapter.model.toDbChapter
import eu.kanade.domain.manga.interactor.SetMangaViewerFlags
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.manga.model.readerOrientation
import eu.kanade.domain.manga.model.readingMode
import eu.kanade.domain.source.interactor.GetIncognitoState
import eu.kanade.domain.track.interactor.TrackCanonicalChapter
import eu.kanade.domain.track.interactor.TrackChapter
import eu.kanade.domain.track.service.TrackPreferences
import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.data.cache.CoverCache
import eu.kanade.tachiyomi.data.database.models.ChapterImpl
import eu.kanade.tachiyomi.data.database.models.toDomainChapter
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.data.download.model.Download
import eu.kanade.tachiyomi.data.saver.Image
import eu.kanade.tachiyomi.data.saver.ImageSaver
import eu.kanade.tachiyomi.data.saver.Location
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.reader.loader.ChapterLoader
import eu.kanade.tachiyomi.ui.reader.loader.DownloadPageLoader
import eu.kanade.tachiyomi.ui.reader.loader.LocalChapterLoader
import eu.kanade.tachiyomi.ui.reader.loader.ProviderHttpChapterLoader
import eu.kanade.tachiyomi.ui.reader.loader.ReaderChapterLoader
import eu.kanade.tachiyomi.ui.reader.model.InsertPage
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.model.ViewerChapters
import eu.kanade.tachiyomi.ui.reader.setting.ReaderOrientation
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import eu.kanade.tachiyomi.ui.reader.viewer.Viewer
import eu.kanade.tachiyomi.ui.tsuzuki.content.SelectionResult
import eu.kanade.tachiyomi.ui.tsuzuki.detail.TitleRefreshes
import eu.kanade.tachiyomi.util.chapter.filterDownloaded
import eu.kanade.tachiyomi.util.chapter.removeDuplicates
import eu.kanade.tachiyomi.util.editCover
import eu.kanade.tachiyomi.util.lang.byteSize
import eu.kanade.tachiyomi.util.storage.DiskUtil
import eu.kanade.tachiyomi.util.storage.cacheImageDir
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import logcat.LogPriority
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.preference.toggle
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.launchNonCancellable
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.interactor.UpdateChapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.service.getChapterSort
import tachiyomi.domain.download.service.DownloadPreferences
import tachiyomi.domain.history.interactor.GetNextChapters
import tachiyomi.domain.history.interactor.UpsertHistory
import tachiyomi.domain.history.model.HistoryUpdate
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.StubSource
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.tsuzuki.chapter.evidence.RefreshChapterEvidence
import tachiyomi.domain.tsuzuki.chapter.interactor.RefreshCanonicalChapters
import tachiyomi.domain.tsuzuki.chapter.interactor.RepairZeroPlaceholderChapterSemantics
import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapter
import tachiyomi.domain.tsuzuki.chapter.repository.CanonicalChapterRepository
import tachiyomi.domain.tsuzuki.content.ContentOption
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttribute
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttributeValue
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticEventName
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticOutcome
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticProviderPageFailureStage
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticProviderReaderIdentityRejectionReason
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticProviderReaderOptionRejectionReason
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticReaderAuthorizationReason
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSeverity
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticStage
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSubsystem
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticTrace
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticWorkflow
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticRecorder
import tachiyomi.domain.tsuzuki.model.CanonicalTitle
import tachiyomi.domain.tsuzuki.model.SourceMappingAvailability
import tachiyomi.domain.tsuzuki.provider.reading.ProviderCallResult
import tachiyomi.domain.tsuzuki.provider.reading.ProviderChapterReadingOption
import tachiyomi.domain.tsuzuki.provider.reading.ReaderCandidateEvaluation
import tachiyomi.domain.tsuzuki.provider.reading.ReaderCandidateFacet
import tachiyomi.domain.tsuzuki.provider.reading.ResolveProviderChapterReading
import tachiyomi.domain.tsuzuki.reader.interactor.GetAdjacentCanonicalChapter
import tachiyomi.domain.tsuzuki.reader.interactor.PrepareCanonicalChapterForReader
import tachiyomi.domain.tsuzuki.reader.interactor.RecordCanonicalReaderProgress
import tachiyomi.domain.tsuzuki.reader.model.CanonicalChapterDirection
import tachiyomi.domain.tsuzuki.reader.model.CanonicalReaderPreparation
import tachiyomi.domain.tsuzuki.reader.model.PreparedChapterContent
import tachiyomi.domain.tsuzuki.reader.repository.CanonicalReadingRepository
import tachiyomi.domain.tsuzuki.repository.CanonicalTitleRepository
import tachiyomi.domain.tsuzuki.repository.SourceTitleMappingRepository
import tachiyomi.i18n.MR
import tachiyomi.source.local.image.LocalCoverManager
import tachiyomi.source.local.isLocal
import java.util.Date
import java.util.concurrent.atomic.AtomicLong
import kotlin.time.Clock
import kotlin.time.TimeSource

private const val CANONICAL_READER_HISTORY_WRITE_TIMEOUT_MILLIS = 5_000L
private const val PROVIDER_SOURCE_REFRESH_COALESCE_MILLIS = 150L

/**
 * Presenter used by the activity to perform background operations.
 */
@AssistedInject
class ReaderViewModel(
    @Assisted private val savedState: SavedStateHandle,
    private val context: Context,
    private val sourceManager: SourceManager,
    private val downloadManager: DownloadManager,
    private val downloadProvider: DownloadProvider,
    private val imageSaver: ImageSaver,
    val readerPreferences: ReaderPreferences,
    private val basePreferences: BasePreferences,
    private val downloadPreferences: DownloadPreferences,
    private val trackPreferences: TrackPreferences,
    private val trackChapter: TrackChapter,
    private val trackCanonicalChapter: TrackCanonicalChapter,
    private val getManga: GetManga,
    private val getChaptersByMangaId: GetChaptersByMangaId,
    private val getNextChapters: GetNextChapters,
    private val upsertHistory: UpsertHistory,
    private val updateChapter: UpdateChapter,
    private val canonicalChapterRepository: CanonicalChapterRepository,
    private val canonicalTitleRepository: CanonicalTitleRepository,
    private val sourceTitleMappingRepository: SourceTitleMappingRepository,
    private val refreshCanonicalChapters: RefreshCanonicalChapters,
    private val refreshChapterEvidence: RefreshChapterEvidence,
    private val repairZeroPlaceholderChapterSemantics: RepairZeroPlaceholderChapterSemantics,
    private val prepareCanonicalChapterForReader: PrepareCanonicalChapterForReader,
    private val resolveProviderChapterReading: ResolveProviderChapterReading,
    private val recordCanonicalReaderProgress: RecordCanonicalReaderProgress,
    private val canonicalReadingRepository: CanonicalReadingRepository,
    private val getAdjacentCanonicalChapter: GetAdjacentCanonicalChapter,
    private val setMangaViewerFlags: SetMangaViewerFlags,
    private val getIncognitoState: GetIncognitoState,
    private val libraryPreferences: LibraryPreferences,
    private val coverManager: LocalCoverManager,
    private val updateManga: UpdateManga,
    private val coverCache: CoverCache,
    private val chapterCache: ChapterCache,
    private val downloadCache: DownloadCache,
    private val structuredDiagnostics: StructuredDiagnosticRecorder,
) : ViewModel() {

    @AssistedFactory
    @ViewModelAssistedFactoryKey(ReaderViewModel::class)
    @ContributesIntoMap(AppScope::class)
    fun interface Factory : ViewModelAssistedFactory {
        override fun create(extras: CreationExtras): ReaderViewModel {
            return create(extras.createSavedStateHandle())
        }

        fun create(@Assisted savedState: SavedStateHandle): ReaderViewModel
    }

    private val providerSourceRefreshGeneration = AtomicLong()
    private val providerSourceRefreshRequests = MutableSharedFlow<String>(
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )
    private val mutableState = MutableStateFlow(State())
    val state = mutableState.asStateFlow()

    /**
     * Legacy Reader coordinates remain supported. Canonical launches instead
     * resolve these coordinates lazily through the Tsuzuki compatibility bridge.
     */
    private val canonicalChapterId = savedState.get<String>("canonical_chapter")
    private var canonicalPreferredLanguage = savedState.get<String>("canonical_language")

    init {
        viewModelScope.launchIO {
            state.map { it.dialog as? Dialog.ContentSelector }.distinctUntilChanged().collectLatest { selector ->
                if (selector != null) {
                    var initialLookup = true
                    merge(
                        resolveProviderChapterReading.observeOptionInvalidations(
                            selector.canonicalTitleId,
                            selector.canonicalChapterId,
                        ),
                        providerSourceRefreshRequests.filter { it == selector.canonicalChapterId }.map { Unit },
                    ).conflate().collect {
                        if (!initialLookup) delay(PROVIDER_SOURCE_REFRESH_COALESCE_MILLIS)
                        initialLookup = false
                        refreshProviderSourceOptionsNow(selector.canonicalChapterId)
                    }
                }
            }
        }
        viewModelScope.launchIO {
            state.map { it.canonicalTitleId }.distinctUntilChanged().collectLatest { titleId ->
                if (titleId == null) {
                    mutableState.update { it.copy(canonicalTitle = null) }
                } else {
                    canonicalTitleRepository.getByIdAsFlow(titleId).collect { title ->
                        mutableState.update { current ->
                            if (current.canonicalTitleId == titleId) current.copy(canonicalTitle = title) else current
                        }
                    }
                }
            }
        }
        viewModelScope.launchIO {
            state.map { it.canonicalTitleId }.distinctUntilChanged().collectLatest { titleId ->
                if (titleId != null) {
                    canonicalChapterRepository.observeByCanonicalTitleId(titleId).collect { chapters ->
                        mutableState.update {
                            it.copy(canonicalChapters = readerCanonicalChapters(chapters))
                        }
                    }
                }
            }
        }
    }

    var mangaId = savedState.get<Long>("manga") ?: -1L
        private set(value) {
            savedState["manga"] = value
            field = value
        }

    private var initialChapterId = savedState.get<Long>("chapter") ?: -1L
        set(value) {
            savedState["chapter"] = value
            field = value
        }

    val hasValidArgs: Boolean
        get() = canonicalChapterId != null || (mangaId != -1L && initialChapterId != -1L)

    private val eventChannel = Channel<Event>()
    val eventFlow = eventChannel.receiveAsFlow()

    /**
     * The manga loaded in the reader. It can be null when instantiated for a short time.
     */
    val manga: Manga?
        get() = state.value.manga

    /**
     * The source of the manga loaded in the reader. Null until it has been resolved.
     */
    val source: Source?
        get() = state.value.source

    /**
     * The chapter id of the currently loaded chapter. Used to restore from process kill.
     */
    private var chapterId = savedState.get<Long>("chapter_id") ?: -1L
        set(value) {
            savedState["chapter_id"] = value
            field = value
        }

    /**
     * The visible page index of the currently loaded chapter. Used to restore from process kill.
     */
    private var chapterPageIndex = savedState.get<Int>("page_index") ?: -1
        set(value) {
            savedState["page_index"] = value
            field = value
        }

    /**
     * The chapter loader for the loaded manga. It'll be null until [manga] is set.
     */
    private var loader: ReaderChapterLoader? = null

    // Private injection seam for disposable Android tests that must render the
    // ORIGINAL Provider CDN URL without reaching the network. Production always
    // creates the regular policy-enforcing Provider HTTP loader.
    private var providerHttpLoaderFactory: (CanonicalReaderTargetPlan.HttpPages) -> ReaderChapterLoader =
        { plan ->
            ProviderHttpChapterLoader.from(
                context = context,
                plan = plan,
                diagnostics = structuredDiagnostics,
                canonicalTitleId = state.value.canonicalTitleId,
                refreshPages = plan.selectedProviderOption
                    ?.takeIf { it.contentSourceId == "onisaga" || it.contentSourceId == "kagane" }
                    ?.let { option ->
                        suspend {
                            val result = resolveProviderChapterReading.preparedContent(option)
                            val prepared =
                                (result as? ProviderCallResult.Success)?.value as? PreparedChapterContent.HttpPages
                            prepared?.pages ?: throw java.io.IOException("Provider page manifest refresh failed")
                        }
                    },
                refreshOnAuthorizationFailure = plan.selectedProviderOption?.contentSourceId == "kagane",
            )
        }

    private data class CanonicalReaderSession(
        val canonicalChapterId: String,
        val variantId: String?,
        val readerChapterId: Long,
        val mihonChapterId: Long?,
    )

    private data class CanonicalReaderHistorySnapshot(
        val canonicalChapterId: String,
        val variantId: String?,
        val sessionReadDuration: Long,
        val mihonChapterId: Long?,
    )

    /** Canonical identity attached to the active Reader chapter for this session. */
    private var canonicalSession: CanonicalReaderSession? = null

    /**
     * The time the chapter was started reading
     */
    private var chapterReadStartTime: Long? = null

    private val canonicalReaderInitialProgressGuard = CanonicalReaderInitialProgressGuard()

    private var chapterToDownload: Download? = null

    private val unfilteredChapterList by lazy {
        val manga = manga!!
        runBlocking { getChaptersByMangaId.await(manga.id, applyScanlatorFilter = false) }
    }

    /**
     * Chapter list for the active manga. It's retrieved lazily and should be accessed for the first
     * time in a background thread to avoid blocking the UI.
     */
    private val chapterList by lazy {
        val manga = manga!!
        val chapters = runBlocking { getChaptersByMangaId.await(manga.id, applyScanlatorFilter = true) }

        val selectedChapter = chapters.find { it.id == chapterId }
            ?: error("Requested chapter of id $chapterId not found in chapter list")

        val chaptersForReader = when {
            (readerPreferences.skipRead.get() || readerPreferences.skipFiltered.get()) -> {
                val filteredChapters = chapters.filterNot {
                    when {
                        readerPreferences.skipRead.get() && it.read -> true
                        readerPreferences.skipFiltered.get() -> {
                            (manga.unreadFilterRaw == Manga.CHAPTER_SHOW_READ && !it.read) ||
                                (manga.unreadFilterRaw == Manga.CHAPTER_SHOW_UNREAD && it.read) ||
                                (
                                    manga.downloadedFilterRaw == Manga.CHAPTER_SHOW_DOWNLOADED &&
                                        !downloadManager.isChapterDownloaded(
                                            it.name,
                                            it.scanlator,
                                            it.url,
                                            manga.title,
                                            manga.source,
                                        )
                                    ) ||
                                (
                                    manga.downloadedFilterRaw == Manga.CHAPTER_SHOW_NOT_DOWNLOADED &&
                                        downloadManager.isChapterDownloaded(
                                            it.name,
                                            it.scanlator,
                                            it.url,
                                            manga.title,
                                            manga.source,
                                        )
                                    ) ||
                                (manga.bookmarkedFilterRaw == Manga.CHAPTER_SHOW_BOOKMARKED && !it.bookmark) ||
                                (manga.bookmarkedFilterRaw == Manga.CHAPTER_SHOW_NOT_BOOKMARKED && it.bookmark)
                        }
                        else -> false
                    }
                }

                if (filteredChapters.any { it.id == chapterId }) {
                    filteredChapters
                } else {
                    filteredChapters + listOf(selectedChapter)
                }
            }
            else -> chapters
        }

        chaptersForReader
            .sortedWith(getChapterSort(manga, sortDescending = false))
            .run {
                if (readerPreferences.skipDupe.get()) {
                    removeDuplicates(selectedChapter)
                } else {
                    this
                }
            }
            .run {
                if (basePreferences.downloadedOnly.get()) {
                    filterDownloaded(manga, downloadCache)
                } else {
                    this
                }
            }
            .map { it.toDbChapter() }
            .map(::ReaderChapter)
    }

    private var incognitoMode: Boolean = false
    private val downloadAheadAmount = downloadPreferences.autoDownloadWhileReading.get()

    init {
        // To save state
        state.map { it.viewerChapters?.currChapter }
            .distinctUntilChanged()
            .filterNotNull()
            .onEach { currentChapter ->
                if (chapterPageIndex >= 0) {
                    // Restore from SavedState
                    currentChapter.requestedPage = chapterPageIndex
                } else if (!currentChapter.chapter.read) {
                    currentChapter.requestedPage = currentChapter.chapter.last_page_read
                }
                chapterId = currentChapter.chapter.id!!
            }
            .launchIn(viewModelScope)

        if (hasValidArgs) {
            viewModelScope.launch { init() }
        }
    }

    override fun onCleared() {
        val currentChapters = state.value.viewerChapters
        if (currentChapters != null) {
            currentChapters.unref()
            chapterToDownload?.let {
                downloadManager.addDownloadsToStartOfQueue(listOf(it))
            }
        }
    }

    /**
     * Called when the user pressed the back button and is going to leave the reader. Used to
     * trigger deletion of the downloaded chapters.
     */
    fun onActivityFinish() {
        deletePendingChapters()
    }

    /**
     * Initializes this presenter with the [mangaId] and [initialChapterId] the reader was launched
     * with. This method will fetch the manga from the database and initialize the initial chapter.
     * Failures are reported through [State.initError].
     */
    private suspend fun init() {
        withIOContext {
            try {
                val canonicalId = canonicalChapterId
                if (canonicalId != null) {
                    when (
                        val preparation = prepareCanonicalChapterForReader.execute(
                            canonicalChapterId = canonicalId,
                            requestedMangaAllLanguage = canonicalPreferredLanguage,
                        )
                    ) {
                        is CanonicalReaderPreparation.Ready -> {
                            loadCanonicalTarget(
                                canonicalChapterId = preparation.canonicalChapterId,
                                target = preparation.target,
                                resetPage = false,
                                selectedOption = preparation.selectedOption,
                                selectedProviderOption = preparation.selectedProviderOption,
                            )
                        }
                        is CanonicalReaderPreparation.SelectionRequired -> {
                            showContentSelector(
                                canonicalTitleId = preparation.canonicalTitleId,
                                canonicalChapterId = preparation.canonicalChapterId,
                                closeReaderOnDismiss = true,
                            )
                        }
                        is CanonicalReaderPreparation.ProviderEditionConfirmationRequired -> {
                            showContentSelector(
                                canonicalTitleId = preparation.canonicalTitleId,
                                canonicalChapterId = preparation.canonicalChapterId,
                                closeReaderOnDismiss = true,
                                recovery = ReaderRecovery.EDITION_CONFIRMATION_REQUIRED,
                            )
                        }
                        is CanonicalReaderPreparation.Unavailable -> {
                            val chapter = canonicalChapterRepository.getById(canonicalId)
                                ?: error("Canonical chapter $canonicalId not found")
                            showContentSelector(
                                canonicalTitleId = chapter.canonicalTitleId,
                                canonicalChapterId = canonicalId,
                                closeReaderOnDismiss = true,
                            )
                        }
                        is CanonicalReaderPreparation.Failed -> throw preparation.error
                    }
                } else {
                    loadLegacyInitialChapter()
                }
            } catch (e: Throwable) {
                if (e is CancellationException) {
                    throw e
                }
                val recovery = if (canonicalChapterId != null) classifyReaderRecovery(e) else null
                mutableState.update {
                    if (recovery != null) it.copy(recovery = recovery) else it.copy(initError = e)
                }
            }
        }
    }

    private suspend fun loadLegacyInitialChapter() {
        val manga = getManga.await(mangaId) ?: error("Requested manga of id $mangaId not found")
        val source = sourceManager.getOrStub(manga.source)
        incognitoMode = getIncognitoState.await(manga.source)
        mutableState.update { it.copy(manga = manga, source = source) }
        if (chapterId == -1L) chapterId = initialChapterId

        val initial = chapterList.first { chapterId == it.chapter.id }
        attachCanonicalSessionForLegacy(manga, source, initial)

        loader = ChapterLoader(context, downloadManager, downloadProvider, chapterCache, manga, source)
        loadChapter(loader!!, initial)
    }

    private suspend fun attachCanonicalSessionForLegacy(
        manga: Manga,
        source: Source,
        readerChapter: ReaderChapter,
    ) {
        try {
            var mapping = sourceTitleMappingRepository.getBySource(
                sourceId = manga.source,
                sourceUrl = manga.url,
            ) ?: return

            mutableState.update { state ->
                state.copy(canonicalTitleId = mapping.canonicalTitleId)
            }

            val sourceAvailable = source !is StubSource
            if (
                mapping.mihonMangaId != manga.id ||
                (sourceAvailable && mapping.availability == SourceMappingAvailability.UNAVAILABLE)
            ) {
                mapping = mapping.copy(
                    mihonMangaId = manga.id,
                    availability = if (sourceAvailable) {
                        SourceMappingAvailability.AVAILABLE
                    } else {
                        mapping.availability
                    },
                    updatedAt = Clock.System.now().toEpochMilliseconds(),
                )
                sourceTitleMappingRepository.upsert(mapping)
            }

            try {
                repairZeroPlaceholderChapterSemantics.execute(mapping.canonicalTitleId)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                logcat(LogPriority.WARN, error) {
                    "Failed to repair persisted canonical chapter semantics"
                }
            }

            var variant = canonicalChapterRepository
                .getVariantBySourceIdentity(
                    sourceId = manga.source,
                    sourceChapterId = readerChapter.chapter.url,
                )
                ?.takeIf { it.sourceMappingId == mapping.id }

            if (variant == null && sourceAvailable) {
                refreshCanonicalChapters.execute(
                    canonicalTitleId = mapping.canonicalTitleId,
                    mappingId = mapping.id,
                ).getOrThrow()
                variant = canonicalChapterRepository
                    .getVariantBySourceIdentity(
                        sourceId = manga.source,
                        sourceChapterId = readerChapter.chapter.url,
                    )
                    ?.takeIf { it.sourceMappingId == mapping.id }
            }

            if (variant != null) {
                canonicalSession = CanonicalReaderSession(
                    canonicalChapterId = variant.canonicalChapterId,
                    variantId = variant.id,
                    readerChapterId = readerChapter.chapter.id!!,
                    mihonChapterId = readerChapter.chapter.id,
                )
                mutableState.update { it.copy(activeCanonicalChapterId = variant.canonicalChapterId) }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            logcat(LogPriority.WARN, error) {
                "Failed to attach legacy Reader session to canonical progress"
            }
        }
    }

    /**
     * Fully prepare the replacement before changing any active Reader coordinates. In
     * particular, a provider failure or an empty page inventory must not evict the
     * already-loaded viewer pages or corrupt the canonical progress session.
     */
    private suspend fun loadCanonicalTarget(
        canonicalChapterId: String,
        target: PreparedChapterContent,
        resetPage: Boolean,
        selectedOption: ContentOption? = null,
        selectedProviderOption: ProviderChapterReadingOption? = null,
        recordPreviousHistory: Boolean = false,
    ) {
        canonicalChapterRepository.getById(canonicalChapterId)
            ?.canonicalTitleId
            ?.takeIf(String::isNotBlank)
            ?.let { canonicalTitleId ->
                mutableState.update { state ->
                    state.copy(canonicalTitleId = canonicalTitleId)
                }
            }

        when (val plan = planCanonicalReaderTarget(canonicalChapterId, target, selectedProviderOption)) {
            is CanonicalReaderTargetPlan.Mihon -> {
                val manga = getManga.await(plan.mangaId)
                    ?: error("Requested manga of id ${plan.mangaId} not found")
                val source = sourceManager.getOrStub(manga.source)
                val nextIncognitoMode = getIncognitoState.await(manga.source)
                val nextLoader = ChapterLoader(
                    context,
                    downloadManager,
                    downloadProvider,
                    chapterCache,
                    manga,
                    source,
                )
                val chapter = getChaptersByMangaId.await(manga.id, applyScanlatorFilter = false)
                    .firstOrNull { it.id == plan.chapterId }
                    ?: error("Operational chapter ${plan.chapterId} not found")
                val readerChapter = ReaderChapter(chapter.toDbChapter())
                if (!resetPage && chapterPageIndex >= 0) {
                    // An Add-on switch stays on the selected canonical chapter. Reuse
                    // its current page when possible; staging clamps it to the new
                    // source's page count before publication.
                    readerChapter.requestedPage = chapterPageIndex
                    readerChapter.chapter.last_page_read = chapterPageIndex
                }
                prepareAndPublishCanonicalReaderChapter(
                    loader = nextLoader,
                    chapter = readerChapter,
                    preflight = {
                        val previous = getAdjacentCanonicalChapter.execute(
                            canonicalChapterId = plan.canonicalChapterId,
                            direction = CanonicalChapterDirection.PREVIOUS,
                        )
                        val next = getAdjacentCanonicalChapter.execute(
                            canonicalChapterId = plan.canonicalChapterId,
                            direction = CanonicalChapterDirection.NEXT,
                        )
                        previous to next
                    },
                    publish = { nextChapter, navigation ->
                        publishCanonicalReaderChapter(
                            session = CanonicalReaderSession(
                                canonicalChapterId = plan.canonicalChapterId,
                                variantId = null,
                                readerChapterId = plan.chapterId,
                                mihonChapterId = plan.chapterId,
                            ),
                            nextLoader = nextLoader,
                            nextChapter = nextChapter,
                            nextManga = manga,
                            nextSource = source,
                            nextMangaId = plan.mangaId,
                            nextInitialChapterId = plan.chapterId,
                            nextIncognitoMode = nextIncognitoMode,
                            selectedOption = selectedOption,
                            selectedProviderOption = selectedProviderOption,
                            previous = navigation.first,
                            next = navigation.second,
                            recordPreviousHistory = recordPreviousHistory,
                        )
                    },
                )
            }

            is CanonicalReaderTargetPlan.HttpPages -> {
                val canonicalChapter = canonicalChapterRepository.getById(plan.canonicalChapterId)
                    ?: error("Canonical chapter ${plan.canonicalChapterId} not found")
                val progress = canonicalReadingRepository.getProgress(plan.canonicalChapterId)
                val readerChapterId = localReaderChapterId(plan.canonicalChapterId)
                val nextIncognitoMode = getIncognitoState.await(null)
                val requestedPage = resolveCanonicalLocalRequestedPage(
                    resetPage = resetPage,
                    savedPageIndex = chapterPageIndex,
                    progress = progress,
                )
                val nextChapter = ReaderChapter(
                    ChapterImpl().apply {
                        id = readerChapterId
                        manga_id = null
                        url = "provider-pages:${plan.canonicalChapterId}"
                        name = canonicalChapter.title
                            ?.takeIf(String::isNotBlank)
                            ?: "Chapter ${canonicalChapter.displayNumber}"
                        read = progress?.read == true
                        last_page_read = requestedPage
                        chapter_number = canonicalChapter.baseNumber?.toFloat() ?: -1f
                        date_upload = canonicalChapter.updatedAt
                    },
                )
                val nextLoader = providerHttpLoaderFactory(plan)
                prepareAndPublishCanonicalReaderChapter(
                    loader = nextLoader,
                    chapter = nextChapter,
                    preflight = {
                        val previous = getAdjacentCanonicalChapter.execute(
                            canonicalChapterId = plan.canonicalChapterId,
                            direction = CanonicalChapterDirection.PREVIOUS,
                        )
                        val next = getAdjacentCanonicalChapter.execute(
                            canonicalChapterId = plan.canonicalChapterId,
                            direction = CanonicalChapterDirection.NEXT,
                        )
                        previous to next
                    },
                    publish = { stagedChapter, navigation ->
                        publishCanonicalReaderChapter(
                            session = CanonicalReaderSession(
                                canonicalChapterId = plan.canonicalChapterId,
                                variantId = null,
                                readerChapterId = readerChapterId,
                                mihonChapterId = null,
                            ),
                            nextLoader = nextLoader,
                            nextChapter = stagedChapter,
                            nextManga = null,
                            nextSource = null,
                            nextMangaId = -1L,
                            nextInitialChapterId = -1L,
                            nextIncognitoMode = nextIncognitoMode,
                            selectedOption = selectedOption,
                            selectedProviderOption = selectedProviderOption,
                            previous = navigation.first,
                            next = navigation.second,
                            recordPreviousHistory = recordPreviousHistory,
                        )
                    },
                )
            }

            is CanonicalReaderTargetPlan.Local -> {
                val canonicalChapter = canonicalChapterRepository.getById(plan.canonicalChapterId)
                    ?: error("Canonical chapter ${plan.canonicalChapterId} not found")
                val progress = canonicalReadingRepository.getProgress(plan.canonicalChapterId)
                val readerChapterId = localReaderChapterId(plan.canonicalChapterId)
                val nextIncognitoMode = getIncognitoState.await(null)
                val requestedPage = resolveCanonicalLocalRequestedPage(
                    resetPage = resetPage,
                    savedPageIndex = chapterPageIndex,
                    progress = progress,
                )
                val nextChapter = ReaderChapter(
                    ChapterImpl().apply {
                        id = readerChapterId
                        manga_id = null
                        url = plan.uri
                        name = canonicalChapter.title
                            ?.takeIf(String::isNotBlank)
                            ?: "Chapter ${canonicalChapter.displayNumber}"
                        read = progress?.read == true
                        last_page_read = requestedPage
                        chapter_number = canonicalChapter.baseNumber?.toFloat() ?: -1f
                        date_upload = canonicalChapter.updatedAt
                    },
                )
                val nextLoader = LocalChapterLoader.from(context, plan)
                prepareAndPublishCanonicalReaderChapter(
                    loader = nextLoader,
                    chapter = nextChapter,
                    preflight = {
                        val previous = getAdjacentCanonicalChapter.execute(
                            canonicalChapterId = plan.canonicalChapterId,
                            direction = CanonicalChapterDirection.PREVIOUS,
                        )
                        val next = getAdjacentCanonicalChapter.execute(
                            canonicalChapterId = plan.canonicalChapterId,
                            direction = CanonicalChapterDirection.NEXT,
                        )
                        previous to next
                    },
                    publish = { stagedChapter, navigation ->
                        publishCanonicalReaderChapter(
                            session = CanonicalReaderSession(
                                canonicalChapterId = plan.canonicalChapterId,
                                variantId = null,
                                readerChapterId = readerChapterId,
                                mihonChapterId = null,
                            ),
                            nextLoader = nextLoader,
                            nextChapter = stagedChapter,
                            nextManga = null,
                            nextSource = null,
                            nextMangaId = -1L,
                            nextInitialChapterId = -1L,
                            nextIncognitoMode = nextIncognitoMode,
                            selectedOption = selectedOption,
                            selectedProviderOption = selectedProviderOption,
                            previous = navigation.first,
                            next = navigation.second,
                            recordPreviousHistory = recordPreviousHistory,
                        )
                    },
                )
            }
        }
    }

    private suspend fun publishCanonicalReaderChapter(
        session: CanonicalReaderSession,
        nextLoader: ReaderChapterLoader,
        nextChapter: ReaderChapter,
        nextManga: Manga?,
        nextSource: Source?,
        nextMangaId: Long,
        nextInitialChapterId: Long,
        nextIncognitoMode: Boolean,
        selectedOption: ContentOption?,
        selectedProviderOption: ProviderChapterReadingOption?,
        previous: CanonicalChapter?,
        next: CanonicalChapter?,
        recordPreviousHistory: Boolean,
    ) {
        val previousHistory = if (recordPreviousHistory) canonicalReaderHistorySnapshot() else null
        val nextViewerChapters = ViewerChapters(nextChapter, null, null)
        nextViewerChapters.ref()
        val nextChapterToDownload = try {
            cancelQueuedDownloads(nextChapter)
        } catch (error: Throwable) {
            discardStagedCanonicalReaderSession(nextViewerChapters, queuedDownload = null)
            throw error
        }
        val previousCanonicalSession = canonicalSession
        val previousLoader = loader
        val previousMangaId = mangaId
        val previousInitialChapterId = initialChapterId
        val previousChapterId = chapterId
        val previousChapterPageIndex = chapterPageIndex
        val previousIncognitoMode = incognitoMode
        val previousChapterToDownload = chapterToDownload
        val previousProgressGuard = canonicalReaderInitialProgressGuard.snapshot()
        var statePublished = false
        var oldViewerChapters: ViewerChapters? = null
        try {
            withUIContext {
                val nextReadStartTime = Clock.System.now().toEpochMilliseconds()
                publishCanonicalReaderSession(
                    prepare = { nextChapterToDownload },
                    publish = { preparedDownload ->
                        oldViewerChapters = mutableState.value.viewerChapters
                        canonicalSession = session
                        loader = nextLoader
                        mangaId = nextMangaId
                        initialChapterId = nextInitialChapterId
                        incognitoMode = nextIncognitoMode
                        chapterToDownload = preparedDownload
                        chapterPageIndex = nextChapter.requestedPage
                        chapterId = session.readerChapterId
                        canonicalReaderInitialProgressGuard.arm(nextChapter, nextChapter.requestedPage)
                        mutableState.update {
                            it.copy(
                                manga = nextManga,
                                source = nextSource,
                                activeContentLabel = selectedProviderOption?.let {
                                    readerProviderOptionLabel(it, context.resources.configuration.locales[0])
                                } ?: canonicalContentLabel(
                                    nextSource?.name,
                                    selectedOption,
                                    fallbackLabel = context.stringResource(
                                        MR.strings.tsuzuki_reader_unidentified_source,
                                    ),
                                ),
                                activeContentOptionKey = selectedOption?.key,
                                activeProviderSourceKey = selectedProviderOption?.readerSourceKey,
                                activeCanonicalChapterId = session.canonicalChapterId,
                                recovery = null,
                                sessionPresentation = it.sessionPresentation.dismiss(),
                                viewerChapters = nextViewerChapters,
                                currentPage = nextChapter.requestedPage + 1,
                                bookmarked = nextChapter.chapter.bookmark,
                                canonicalCanNavigatePrevious = previous != null,
                                canonicalCanNavigateNext = next != null,
                                dialog = null,
                            )
                        }
                        statePublished = true
                    },
                    rollback = { _, error ->
                        canonicalSession = previousCanonicalSession
                        loader = previousLoader
                        incognitoMode = previousIncognitoMode
                        chapterToDownload = previousChapterToDownload
                        canonicalReaderInitialProgressGuard.restore(previousProgressGuard)
                        runCatching { mangaId = previousMangaId }
                            .onFailure(error::addSuppressed)
                        runCatching { initialChapterId = previousInitialChapterId }
                            .onFailure(error::addSuppressed)
                        runCatching { chapterPageIndex = previousChapterPageIndex }
                            .onFailure(error::addSuppressed)
                        runCatching { chapterId = previousChapterId }
                            .onFailure(error::addSuppressed)
                    },
                    startReadTimer = { chapterReadStartTime = nextReadStartTime },
                )

                // Start the replacement timer before releasing its old page loaders.
                runCatching { oldViewerChapters?.unref() }
                    .onFailure { error ->
                        logcat(LogPriority.ERROR, error) { "Failed to release previous Reader chapter" }
                    }

                if (previousHistory != null) {
                    // This is best-effort compatibility history after publication.
                    // A 5-second timeout or ViewModel teardown can leave the old row
                    // unsaved; canonical chapter progress remains independently stored.
                    viewModelScope.launchIO {
                        withTimeout(CANONICAL_READER_HISTORY_WRITE_TIMEOUT_MILLIS) {
                            recordCanonicalReaderHistory(
                                previousHistory,
                                resetTimerAfterWrite = false,
                            )
                        }
                    }
                }
            }
        } catch (error: CancellationException) {
            if (!statePublished) discardStagedCanonicalReaderSession(nextViewerChapters, nextChapterToDownload)
            throw error
        } catch (error: Throwable) {
            if (!statePublished) {
                discardStagedCanonicalReaderSession(nextViewerChapters, nextChapterToDownload)
                throw error
            }
            logcat(LogPriority.ERROR, error) { "Failed to finish Reader session publication" }
        }
    }

    private fun discardStagedCanonicalReaderSession(
        viewerChapters: ViewerChapters,
        queuedDownload: Download?,
    ) {
        runCatching { viewerChapters.unref() }
            .onFailure { error ->
                logcat(LogPriority.ERROR, error) { "Failed to release staged Reader chapter" }
            }
        if (queuedDownload != null) {
            runCatching { downloadManager.addDownloadsToStartOfQueue(listOf(queuedDownload)) }
                .onFailure { error ->
                    logcat(LogPriority.ERROR, error) { "Failed to restore queued download after Reader switch failure" }
                }
        }
    }

    private fun canonicalReaderHistorySnapshot(): CanonicalReaderHistorySnapshot? {
        val readerChapter = getCurrentChapter() ?: return null
        if (incognitoMode) return null
        val session = canonicalSessionFor(readerChapter) ?: return null
        val endTime = Date()
        val sessionReadDuration = chapterReadStartTime?.let { endTime.time - it } ?: 0L
        return CanonicalReaderHistorySnapshot(
            canonicalChapterId = session.canonicalChapterId,
            variantId = session.variantId?.takeIf(String::isNotBlank),
            sessionReadDuration = sessionReadDuration,
            mihonChapterId = session.mihonChapterId,
        )
    }

    private suspend fun recordCanonicalReaderHistory(
        snapshot: CanonicalReaderHistorySnapshot,
        resetTimerAfterWrite: Boolean = true,
    ) {
        persistCanonicalReaderHistory(
            resetTimerAfterWrite = resetTimerAfterWrite,
            resetTimer = { chapterReadStartTime = null },
            onFailure = { error ->
                logcat(LogPriority.ERROR, error) { "Failed to persist canonical reader history" }
            },
        ) {
            recordCanonicalReaderProgress.recordHistory(
                canonicalChapterId = snapshot.canonicalChapterId,
                variantId = snapshot.variantId,
                sessionReadDuration = snapshot.sessionReadDuration,
                mihonChapterId = snapshot.mihonChapterId,
            )
        }
    }

    private fun localReaderChapterId(canonicalChapterId: String): Long {
        return Long.MIN_VALUE + (canonicalChapterId.hashCode().toLong() and 0x7FFFFFFFL)
    }

    private suspend fun showContentSelector(
        canonicalTitleId: String,
        canonicalChapterId: String,
        closeReaderOnDismiss: Boolean,
        recovery: ReaderRecovery? = null,
    ) {
        withUIContext {
            // A reopened selector is a new publication target, even for the same chapter.
            providerSourceRefreshGeneration.incrementAndGet()
            mutableState.update {
                it.copy(
                    canonicalTitleId = canonicalTitleId,
                    recovery = recovery,
                    sessionPresentation = it.sessionPresentation.dismiss(),
                    providerSourceOptions = emptyList(),
                    dialog = Dialog.ContentSelector(
                        canonicalTitleId = canonicalTitleId,
                        canonicalChapterId = canonicalChapterId,
                        closeReaderOnDismiss = closeReaderOnDismiss,
                    ),
                )
            }
        }
    }

    /** Explicit invalidation after manual binding; the active selector owns the actual lookup. */
    fun refreshProviderSourceOptions(canonicalChapterId: String) {
        providerSourceRefreshRequests.tryEmit(canonicalChapterId)
    }

    private suspend fun refreshProviderSourceOptionsNow(canonicalChapterId: String) {
        val generation = providerSourceRefreshGeneration.get()
        val started = System.nanoTime()
        val trace = if (structuredDiagnostics.detailedCaptureActive) {
            runCatching {
                DiagnosticTrace.start(
                    recorder = structuredDiagnostics,
                    workflow = DiagnosticWorkflow.READER_OPEN,
                    canonicalTitleId = state.value.canonicalTitleId,
                    subsystem = DiagnosticSubsystem.READER,
                )
            }.getOrNull()
        } else {
            null
        }
        var evaluation: ReaderCandidateEvaluation? = null
        var outcome = DiagnosticOutcome.SUCCEEDED
        val options = try {
            val resolved = if (trace != null) {
                resolveProviderChapterReading.optionsWithFunnel(canonicalChapterId)
                    .also { evaluation = it }.selectorOptions
            } else {
                resolveProviderChapterReading.selectorOptions(canonicalChapterId)
            }
            resolved.filter { it.providerId.value == "app.tsuzuki.mangaall" }
        } catch (error: CancellationException) {
            recordReaderCandidatePublication(
                trace,
                canonicalChapterId,
                started,
                DiagnosticOutcome.CANCELLED,
                emptyList(),
                null,
            )
            throw error
        } catch (error: Throwable) {
            outcome = DiagnosticOutcome.FAILED
            logcat(LogPriority.ERROR, error) { "Failed to query MangaAll Reader source alternatives" }
            emptyList()
        }
        val selectableOptions = options.filter { it.accessBlockReason == null }
        var retainedCount = 0
        val published = try {
            withUIContext {
                val current = mutableState.value
                val selector = current.dialog as? Dialog.ContentSelector
                if (selector?.canonicalChapterId == canonicalChapterId &&
                    providerSourceRefreshGeneration.get() == generation
                ) {
                    if (outcome == DiagnosticOutcome.FAILED) {
                        retainedCount = current.providerSourceOptions.count { it.accessBlockReason == null }
                        false
                    } else {
                        mutableState.update { it.copy(providerSourceOptions = options) }
                        true
                    }
                } else {
                    false
                }
            }
        } catch (error: CancellationException) {
            recordReaderCandidatePublication(
                trace,
                canonicalChapterId,
                started,
                DiagnosticOutcome.CANCELLED,
                selectableOptions,
                evaluation,
            )
            throw error
        }
        val publication = when {
            outcome == DiagnosticOutcome.FAILED -> outcome
            !published -> DiagnosticOutcome.SKIPPED
            selectableOptions.isEmpty() -> DiagnosticOutcome.EMPTY
            else -> DiagnosticOutcome.SUCCEEDED
        }
        recordReaderCandidatePublication(
            trace,
            canonicalChapterId,
            started,
            publication,
            selectableOptions,
            evaluation,
            retainedCount,
        )
    }

    /** Count the exact list published to the selector and the entries its label gate can render. */
    private fun recordReaderCandidatePublication(
        trace: DiagnosticTrace?,
        chapterId: String,
        started: Long,
        outcome: DiagnosticOutcome,
        options: List<ProviderChapterReadingOption>,
        evaluation: ReaderCandidateEvaluation?,
        retainedCount: Int = 0,
    ) {
        if (trace == null) return
        runCatching {
            val chapterRef = structuredDiagnostics.canonicalTitleReference("reader-chapter:$chapterId")
            val common = chapterRef?.let {
                mapOf(DiagnosticAttribute.CANONICAL_CHAPTER_REF to DiagnosticAttributeValue.Text(it))
            }.orEmpty()
            val published = outcome == DiagnosticOutcome.SUCCEEDED || outcome == DiagnosticOutcome.EMPTY
            val visible = if (published) {
                options.filter { readerProviderSourceName(it.contentSourceId) != null }
            } else {
                emptyList()
            }
            val visibleCounts = visible.groupingBy { ReaderCandidateFacet.from(it.bindingRef()) }.eachCount()
            evaluation?.funnel?.let { funnel ->
                funnel.reportingFacets().forEach { (facet, counts) ->
                    val facetAttributes = buildMap {
                        putAll(common)
                        put(DiagnosticAttribute.MANGAALL_NETWORK_SOURCE, DiagnosticAttributeValue.Code(facet.source))
                        put(
                            DiagnosticAttribute.READER_FACET_OBSERVED,
                            DiagnosticAttributeValue.Flag(facet in funnel.facets),
                        )
                        facet.language?.let { put(DiagnosticAttribute.LANGUAGE, DiagnosticAttributeValue.Text(it)) }
                    }
                    trace.child().event(
                        subsystem = DiagnosticSubsystem.READER,
                        name = DiagnosticEventName.READER_CANDIDATE_FUNNEL,
                        stage = DiagnosticStage.BINDING,
                        outcome = if (counts.finalOptions > 0) {
                            DiagnosticOutcome.CANDIDATES
                        } else {
                            DiagnosticOutcome.EMPTY
                        },
                        attributes = facetAttributes + mapOf(
                            DiagnosticAttribute.READER_KNOWN_WORK_COUNT to
                                DiagnosticAttributeValue.Number(counts.knownWorks.toLong()),
                            DiagnosticAttribute.READER_ELIGIBLE_WORK_COUNT to
                                DiagnosticAttributeValue.Number(counts.eligibleWorks.toLong()),
                            DiagnosticAttribute.OBSERVATION_COUNT to
                                DiagnosticAttributeValue.Number(counts.observedRows.toLong()),
                            DiagnosticAttribute.READER_MATCHING_UNMAPPED_COUNT to
                                DiagnosticAttributeValue.Number(counts.matchingUnmapped.toLong()),
                            DiagnosticAttribute.READER_MATCHING_OTHER_CHAPTER_COUNT to
                                DiagnosticAttributeValue.Number(counts.matchingOtherChapter.toLong()),
                            DiagnosticAttribute.PROVIDER_READER_MAPPED_EVIDENCE_COUNT to
                                DiagnosticAttributeValue.Number(counts.mappedRows.toLong()),
                            DiagnosticAttribute.READER_PRE_DEDUP_COUNT to
                                DiagnosticAttributeValue.Number(counts.preDedup.toLong()),
                            DiagnosticAttribute.CANDIDATE_COUNT to
                                DiagnosticAttributeValue.Number(counts.finalOptions.toLong()),
                            DiagnosticAttribute.READER_VISIBLE_COUNT to
                                DiagnosticAttributeValue.Number((visibleCounts[facet] ?: 0).toLong()),
                        ),
                    )
                    counts.rejections.forEach { (rejection, count) ->
                        trace.child().event(
                            subsystem = DiagnosticSubsystem.READER,
                            name = DiagnosticEventName.READER_CANDIDATE_FUNNEL,
                            stage = DiagnosticStage.BINDING,
                            outcome = DiagnosticOutcome.REJECTED,
                            attributes = facetAttributes + buildMap {
                                put(DiagnosticAttribute.REJECTED_COUNT, DiagnosticAttributeValue.Number(count.toLong()))
                                put(
                                    DiagnosticAttribute.PROVIDER_READER_OPTION_REJECTION_REASON,
                                    DiagnosticAttributeValue.Code(
                                        DiagnosticProviderReaderOptionRejectionReason.valueOf(rejection.reason.name),
                                    ),
                                )
                                rejection.authorizationReason?.let {
                                    put(
                                        DiagnosticAttribute.READER_AUTHORIZATION_REASON,
                                        DiagnosticAttributeValue.Code(
                                            DiagnosticReaderAuthorizationReason.valueOf(it.name),
                                        ),
                                    )
                                }
                                rejection.identityReason?.let {
                                    put(
                                        DiagnosticAttribute.PROVIDER_READER_IDENTITY_REJECTION_REASON,
                                        DiagnosticAttributeValue.Code(
                                            DiagnosticProviderReaderIdentityRejectionReason.valueOf(it.name),
                                        ),
                                    )
                                }
                            },
                        )
                    }
                }
            }
            trace.event(
                subsystem = DiagnosticSubsystem.READER,
                name = DiagnosticEventName.READER_CANDIDATE_PUBLICATION,
                stage = DiagnosticStage.RENDER,
                outcome = outcome,
                durationMillis = ((System.nanoTime() - started) / 1_000_000L).coerceIn(0L, 86_400_000L),
                attributes = common + mapOf(
                    DiagnosticAttribute.CANDIDATE_COUNT to DiagnosticAttributeValue.Number(options.size.toLong()),
                    DiagnosticAttribute.ACCEPTED_COUNT to
                        DiagnosticAttributeValue.Number(if (published) options.size.toLong() else 0L),
                    DiagnosticAttribute.READER_VISIBLE_COUNT to DiagnosticAttributeValue.Number(visible.size.toLong()),
                    DiagnosticAttribute.READER_LABEL_REJECTED_COUNT to
                        DiagnosticAttributeValue.Number(if (published) (options.size - visible.size).toLong() else 0L),
                    DiagnosticAttribute.READER_RETAINED_COUNT to
                        DiagnosticAttributeValue.Number(retainedCount.toLong()),
                    DiagnosticAttribute.PROVIDER_READER_MAPPED_EVIDENCE_COUNT to DiagnosticAttributeValue.Number(
                        (evaluation?.funnel?.unattributedMapped ?: 0).toLong(),
                    ),
                ),
            )
        }
    }

    fun canChangeCanonicalSource(): Boolean = canonicalSession != null

    fun openContentSelector() {
        val session = canonicalSession ?: return
        viewModelScope.launchIO {
            val chapter = canonicalChapterRepository.getById(session.canonicalChapterId)
                ?: return@launchIO
            showContentSelector(
                canonicalTitleId = chapter.canonicalTitleId,
                canonicalChapterId = session.canonicalChapterId,
                closeReaderOnDismiss = false,
            )
        }
    }

    private var contentSelectionInProgress = false
    private var failedContentSelection: SelectionResult? = null

    /** An explicit Reader source tap never falls back to another language or provider. */
    fun selectProviderReadingOption(option: ProviderChapterReadingOption) {
        val selector = mutableState.value.dialog as? Dialog.ContentSelector ?: return
        if (
            option.canonicalChapterId != selector.canonicalChapterId ||
            option.providerId.value != "app.tsuzuki.mangaall" ||
            option.accessBlockReason != null ||
            mutableState.value.providerSourceOptions.none {
                it.readerSourceKey == option.readerSourceKey && it.accessBlockReason == null
            } ||
            contentSelectionInProgress
        ) {
            return
        }
        contentSelectionInProgress = true
        mutableState.update { it.copy(sourceSelectionInProgress = true, recovery = null) }
        val hadActiveSession = canonicalSession != null
        viewModelScope.launchIO {
            // The Reader source tap is an independent operation: record the
            // *typed* provider failure before the user-facing recovery masks it.
            // No raw URLs, scripts, headers, exception text or response bodies.
            val source = ReaderCandidateFacet.from(option.bindingRef()).source
            val trace = DiagnosticTrace.start(
                recorder = structuredDiagnostics,
                workflow = DiagnosticWorkflow.READER_SOURCE_SWITCH,
                canonicalTitleId = selector.canonicalTitleId,
                subsystem = DiagnosticSubsystem.READER,
            )
            val common = buildMap {
                put(DiagnosticAttribute.PROVIDER_ID, DiagnosticAttributeValue.Text(option.providerId.value))
                put(DiagnosticAttribute.LANGUAGE, DiagnosticAttributeValue.Text(option.facetId.orEmpty()))
                put(DiagnosticAttribute.MANGAALL_NETWORK_SOURCE, DiagnosticAttributeValue.Code(source))
            }
            trace.event(
                subsystem = DiagnosticSubsystem.READER,
                name = DiagnosticEventName.READER_SOURCE_SELECTED,
                stage = DiagnosticStage.RESOLVE,
                outcome = DiagnosticOutcome.STARTED,
                attributes = common,
            )
            var typedProviderFailure = false
            try {
                val prepared = when (val result = resolveProviderChapterReading.preparedContent(option)) {
                    is ProviderCallResult.Success -> result.value
                    is ProviderCallResult.Failure -> {
                        typedProviderFailure = true
                        trace.event(
                            subsystem = DiagnosticSubsystem.READER,
                            name = DiagnosticEventName.READER_SOURCE_SELECTED,
                            stage = DiagnosticStage.READER,
                            outcome = DiagnosticOutcome.TYPED_FAILURE,
                            severity = DiagnosticSeverity.WARN,
                            attributes = common + buildMap {
                                put(
                                    DiagnosticAttribute.PROVIDER_ERROR_CODE,
                                    DiagnosticAttributeValue.Text(result.error.code.name),
                                )
                                put(
                                    DiagnosticAttribute.PROVIDER_RETRYABLE,
                                    DiagnosticAttributeValue.Flag(result.error.retryable),
                                )
                                result.error.pageFailureStage?.let {
                                    put(
                                        DiagnosticAttribute.PROVIDER_PAGE_FAILURE_STAGE,
                                        DiagnosticAttributeValue.Code(it),
                                    )
                                }
                            },
                        )
                        if (result.error.pageFailureStage ==
                            DiagnosticProviderPageFailureStage.READER_404_ID_NOT_LISTED &&
                            option.contentSourceId == "mangafire"
                        ) {
                            mutableState.update { current ->
                                current.copy(
                                    providerSourceOptions = current.providerSourceOptions.filterNot {
                                        it.readerSourceKey == option.readerSourceKey
                                    },
                                )
                            }
                            TitleRefreshes.start(refreshChapterEvidence, selector.canonicalTitleId, force = true)
                            refreshProviderSourceOptions(option.canonicalChapterId)
                        }
                        error("Selected MangaAll chapter source is unavailable")
                    }
                }
                loadCanonicalTarget(
                    canonicalChapterId = option.canonicalChapterId,
                    target = prepared,
                    resetPage = false,
                    selectedProviderOption = option,
                    recordPreviousHistory = hadActiveSession,
                )
                // A release tap must not change the title-wide work preference.
                val remembered = try {
                    prepareCanonicalChapterForReader.rememberMangaAllRelease(option, System.currentTimeMillis())
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Exception) {
                    logcat(LogPriority.WARN, error) { "Failed to persist explicit MangaAll release" }
                    false
                }
                canonicalPreferredLanguage = option.facetId.takeIf { remembered }
                if (canonicalPreferredLanguage == null) {
                    savedState.remove<String>("canonical_language")
                } else {
                    savedState["canonical_language"] = canonicalPreferredLanguage
                }
                trace.event(
                    subsystem = DiagnosticSubsystem.READER,
                    name = DiagnosticEventName.READER_SOURCE_SELECTED,
                    stage = DiagnosticStage.READER,
                    // The session has staged a valid page set; this does NOT
                    // imply that an Android bitmap has rendered successfully.
                    outcome = DiagnosticOutcome.READY,
                    attributes = common + buildMap {
                        (prepared as? PreparedChapterContent.HttpPages)?.pages?.size?.let {
                            put(DiagnosticAttribute.PAGE_COUNT, DiagnosticAttributeValue.Number(it.toLong()))
                        }
                    },
                )
                failedContentSelection = null
            } catch (error: CancellationException) {
                trace.event(
                    subsystem = DiagnosticSubsystem.READER,
                    name = DiagnosticEventName.READER_SOURCE_SELECTED,
                    stage = DiagnosticStage.READER,
                    outcome = DiagnosticOutcome.CANCELLED,
                    attributes = common,
                )
                throw error
            } catch (error: Throwable) {
                if (!typedProviderFailure) {
                    trace.event(
                        subsystem = DiagnosticSubsystem.READER,
                        name = DiagnosticEventName.READER_SOURCE_SELECTED,
                        stage = DiagnosticStage.READER,
                        outcome = DiagnosticOutcome.FAILED,
                        severity = DiagnosticSeverity.ERROR,
                        attributes = common,
                    )
                }
                logcat(LogPriority.ERROR, error) { "Failed to prepare selected MangaAll chapter source" }
                mutableState.update { it.copy(recovery = ReaderRecovery.SOURCE_UNAVAILABLE) }
            } finally {
                contentSelectionInProgress = false
                mutableState.update { it.copy(sourceSelectionInProgress = false) }
            }
        }
    }

    fun selectCanonicalContent(selection: SelectionResult) {
        val selector = mutableState.value.dialog as? Dialog.ContentSelector ?: return
        require(selection.option.canonicalChapterId == selector.canonicalChapterId) {
            "Selected content does not belong to the active canonical chapter"
        }
        // Serialize rapid taps. A second selection cannot supersede a prepared
        // chapter halfway through the atomic viewer publication.
        if (contentSelectionInProgress) return
        contentSelectionInProgress = true
        mutableState.update { it.copy(sourceSelectionInProgress = true, recovery = null) }
        val hadActiveSession = canonicalSession != null
        viewModelScope.launchIO {
            try {
                when (
                    val preparation = prepareCanonicalChapterForReader.execute(
                        canonicalChapterId = selector.canonicalChapterId,
                        selectedOption = selection.option,
                    )
                ) {
                    is CanonicalReaderPreparation.Ready -> {
                        loadCanonicalTarget(
                            canonicalChapterId = preparation.canonicalChapterId,
                            target = preparation.target,
                            resetPage = false,
                            selectedOption = selection.option,
                            selectedProviderOption = preparation.selectedProviderOption,
                            recordPreviousHistory = hadActiveSession,
                        )
                        // A user-selected different content option supersedes the
                        // MangaAll language previously requested at launch.
                        // Adjacent chapters must not silently jump back to it.
                        canonicalPreferredLanguage = null
                        savedState.remove<String>("canonical_language")
                        withUIContext {
                            mutableState.update {
                                it.copy(
                                    activeContentLabel = listOfNotNull(
                                        selection.addonDisplayName,
                                        selection.option.language,
                                        selection.option.scanlationGroup,
                                    ).joinToString(" · "),
                                    activeContentOptionKey = selection.option.key,
                                    activeProviderSourceKey = null,
                                )
                            }
                        }
                        eventChannel.trySend(Event.ContentSelectionReady(selection))
                        failedContentSelection = null
                        if (selection.offerSetAsPreferred) {
                            withUIContext {
                                mutableState.update {
                                    it.copy(dialog = Dialog.SetPreferredAddon(selection))
                                }
                            }
                        } else if (selection.offerSetLanguagePreferred) {
                            withUIContext {
                                mutableState.update {
                                    it.copy(dialog = Dialog.SetPreferredLanguage(selection))
                                }
                            }
                        }
                    }
                    is CanonicalReaderPreparation.SelectionRequired -> {
                        showContentSelector(
                            canonicalTitleId = preparation.canonicalTitleId,
                            canonicalChapterId = preparation.canonicalChapterId,
                            closeReaderOnDismiss = !hadActiveSession,
                        )
                    }
                    is CanonicalReaderPreparation.ProviderEditionConfirmationRequired -> {
                        showContentSelector(
                            canonicalTitleId = preparation.canonicalTitleId,
                            canonicalChapterId = preparation.canonicalChapterId,
                            closeReaderOnDismiss = !hadActiveSession,
                            recovery = ReaderRecovery.EDITION_CONFIRMATION_REQUIRED,
                        )
                    }
                    is CanonicalReaderPreparation.Unavailable -> {
                        error("Selected canonical content is no longer available")
                    }
                    is CanonicalReaderPreparation.Failed -> throw preparation.error
                }
            } catch (error: Throwable) {
                if (error is CancellationException) throw error
                logcat(LogPriority.ERROR, error) { "Failed to prepare selected canonical content" }
                failedContentSelection = selection
                mutableState.update {
                    it.copy(recovery = classifyReaderRecovery(error) ?: ReaderRecovery.SOURCE_UNAVAILABLE)
                }
                // The selector remains open on failure, including an initial
                // selection: initError would finish the ReaderActivity instead.
            } finally {
                contentSelectionInProgress = false
                mutableState.update { it.copy(sourceSelectionInProgress = false) }
            }
        }
    }

    fun finishAddonPreferencePrompt(selection: SelectionResult) {
        mutableState.update {
            it.copy(
                dialog = if (selection.offerSetLanguagePreferred) {
                    Dialog.SetPreferredLanguage(selection)
                } else {
                    null
                },
            )
        }
    }

    fun dismissContentSelector() {
        val selector = mutableState.value.dialog as? Dialog.ContentSelector ?: return
        providerSourceRefreshGeneration.incrementAndGet()
        mutableState.update { it.copy(dialog = null, recovery = null) }
        if (selector.closeReaderOnDismiss && canonicalSession == null) {
            eventChannel.trySend(Event.CloseReader)
        }
    }

    /**
     * Loads the given [chapter] with this [loader] and updates the currently active chapters.
     * Callers must handle errors.
     */
    private suspend fun loadChapter(
        loader: ReaderChapterLoader,
        chapter: ReaderChapter,
    ): ViewerChapters {
        val trace = DiagnosticTrace.start(
            recorder = structuredDiagnostics,
            workflow = DiagnosticWorkflow.READER_OPEN,
            subsystem = DiagnosticSubsystem.READER,
        )
        val started = TimeSource.Monotonic.markNow()
        try {
            loader.loadChapter(chapter)
        } catch (error: CancellationException) {
            trace.event(
                subsystem = DiagnosticSubsystem.READER,
                name = DiagnosticEventName.READER_PAGES_READY,
                stage = DiagnosticStage.READER,
                outcome = DiagnosticOutcome.CANCELLED,
                severity = DiagnosticSeverity.INFO,
                durationMillis = started.elapsedNow().inWholeMilliseconds.coerceAtLeast(0),
            )
            throw error
        } catch (error: Throwable) {
            trace.event(
                subsystem = DiagnosticSubsystem.READER,
                name = DiagnosticEventName.READER_PAGES_READY,
                stage = DiagnosticStage.READER,
                outcome = DiagnosticOutcome.FAILED,
                severity = DiagnosticSeverity.ERROR,
                durationMillis = started.elapsedNow().inWholeMilliseconds.coerceAtLeast(0),
            )
            throw error
        }
        trace.event(
            subsystem = DiagnosticSubsystem.READER,
            name = DiagnosticEventName.READER_PAGES_READY,
            stage = DiagnosticStage.READER,
            outcome = DiagnosticOutcome.READY,
            durationMillis = started.elapsedNow().inWholeMilliseconds.coerceAtLeast(0),
            attributes = mapOf(
                DiagnosticAttribute.PAGE_COUNT to
                    DiagnosticAttributeValue.Number(chapter.pages.orEmpty().size.toLong()),
            ),
        )

        val session = canonicalSession
        val canonicalPrevious = session?.let {
            getAdjacentCanonicalChapter.execute(
                canonicalChapterId = it.canonicalChapterId,
                direction = CanonicalChapterDirection.PREVIOUS,
            )
        }
        val canonicalNext = session?.let {
            getAdjacentCanonicalChapter.execute(
                canonicalChapterId = it.canonicalChapterId,
                direction = CanonicalChapterDirection.NEXT,
            )
        }
        val newChapters = if (session != null) {
            // Source-specific adjacent rows are not canonical navigation.
            ViewerChapters(chapter, null, null)
        } else {
            val chapterPos = chapterList.indexOf(chapter)
            ViewerChapters(
                chapter,
                chapterList.getOrNull(chapterPos - 1),
                chapterList.getOrNull(chapterPos + 1),
            )
        }

        withUIContext {
            mutableState.update {
                // Add new references first to avoid unnecessary recycling
                newChapters.ref()
                it.viewerChapters?.unref()

                chapterToDownload = cancelQueuedDownloads(newChapters.currChapter)
                it.copy(
                    viewerChapters = newChapters,
                    bookmarked = newChapters.currChapter.chapter.bookmark,
                    canonicalCanNavigatePrevious = canonicalPrevious != null,
                    canonicalCanNavigateNext = canonicalNext != null,
                )
            }
        }
        return newChapters
    }

    /**
     * Called when the user changed to the given [chapter] when changing pages from the viewer.
     * It's used only to set this chapter as active.
     */
    private fun loadNewChapter(chapter: ReaderChapter) {
        val loader = loader ?: return

        viewModelScope.launchIO {
            logcat { "Loading ${chapter.chapter.url}" }

            updateHistory()
            restartReadTimer()

            try {
                loadChapter(loader, chapter)
            } catch (e: Throwable) {
                if (e is CancellationException) {
                    throw e
                }
                logcat(LogPriority.ERROR, e)
            }
        }
    }

    /**
     * Called when the user is going to load the prev/next chapter through the toolbar buttons.
     */
    private suspend fun loadAdjacent(chapter: ReaderChapter): Boolean {
        val loader = loader ?: return false

        logcat { "Loading adjacent ${chapter.chapter.url}" }

        mutableState.update { it.copy(isLoadingAdjacentChapter = true) }
        return try {
            withIOContext {
                loadChapter(loader, chapter)
            }
            true
        } catch (e: Throwable) {
            if (e is CancellationException) {
                throw e
            }
            logcat(LogPriority.ERROR, e)
            false
        } finally {
            mutableState.update { it.copy(isLoadingAdjacentChapter = false) }
        }
    }

    /**
     * Called when the viewers decide it's a good time to preload a [chapter] and improve the UX so
     * that the user doesn't have to wait too long to continue reading.
     */
    suspend fun preload(chapter: ReaderChapter) {
        if (chapter.state is ReaderChapter.State.Loaded || chapter.state == ReaderChapter.State.Loading) {
            return
        }

        if (chapter.pageLoader?.isLocal == false) {
            val manga = manga ?: return
            val dbChapter = chapter.chapter
            val source = state.value.source ?: return
            val isDownloaded = downloadManager.isChapterDownloadedOnDisk(
                dbChapter.name,
                dbChapter.scanlator,
                dbChapter.url,
                manga.title,
                source,
            )
            if (isDownloaded) {
                chapter.state = ReaderChapter.State.Wait
            }
        }

        if (chapter.state != ReaderChapter.State.Wait && chapter.state !is ReaderChapter.State.Error) {
            return
        }

        val loader = loader ?: return
        try {
            logcat { "Preloading ${chapter.chapter.url}" }
            loader.loadChapter(chapter)
        } catch (e: Throwable) {
            if (e is CancellationException) {
                throw e
            }
            return
        }
        eventChannel.trySend(Event.ReloadViewerChapters)
    }

    fun onViewerLoaded(viewer: Viewer?) {
        mutableState.update {
            it.copy(viewer = viewer)
        }
    }

    /**
     * Called every time a page changes on the reader. Used to mark the flag of chapters being
     * read, update tracking services, enqueue downloaded chapter deletion, and updating the active chapter if this
     * [page]'s chapter is different from the currently active.
     */
    fun onPageSelected(page: ReaderPage) {
        // InsertPage doesn't change page progress
        if (page is InsertPage) {
            return
        }

        val selectedChapter = page.chapter
        val activeViewerChapters = state.value.viewerChapters ?: return
        if (!isReaderChapterInActiveViewer(selectedChapter, activeViewerChapters)) {
            // A retired viewer can deliver a delayed page callback after a source
            // switch. Never let it overwrite progress or reactivate its old chapter.
            return
        }
        val pages = selectedChapter.pages ?: return

        // Save last page read and mark as read if needed
        val suppressInitialCanonicalProgress = canonicalReaderInitialProgressGuard.consume(
            selectedChapter,
            page.index,
        )
        viewModelScope.launchNonCancellable {
            updateChapterProgress(
                selectedChapter,
                page,
                suppressCanonicalProgress = suppressInitialCanonicalProgress,
            )
        }

        if (selectedChapter != getCurrentChapter()) {
            logcat { "Setting ${selectedChapter.chapter.url} as active" }
            loadNewChapter(selectedChapter)
        }

        val inDownloadRange = page.number.toDouble() / pages.size > 0.25
        if (inDownloadRange) {
            downloadNextChapters()
        }

        eventChannel.trySend(Event.PageChanged)
    }

    private fun downloadNextChapters() {
        if (downloadAheadAmount == 0) return
        val manga = manga ?: return

        // Only download ahead if current + next chapter is already downloaded too to avoid jank
        if (getCurrentChapter()?.pageLoader !is DownloadPageLoader) return
        val nextChapter = state.value.viewerChapters?.nextChapter?.chapter ?: return

        viewModelScope.launchIO {
            val isNextChapterDownloaded = downloadManager.isChapterDownloaded(
                nextChapter.name,
                nextChapter.scanlator,
                nextChapter.url,
                manga.title,
                manga.source,
            )
            if (!isNextChapterDownloaded) return@launchIO

            val chaptersToDownload = getNextChapters.await(manga.id, nextChapter.id!!).run {
                if (readerPreferences.skipDupe.get()) {
                    removeDuplicates(nextChapter.toDomainChapter()!!)
                } else {
                    this
                }
            }.take(downloadAheadAmount)

            downloadManager.downloadChapters(
                manga,
                chaptersToDownload,
            )
        }
    }

    /**
     * Removes [currentChapter] from download queue
     * if setting is enabled and [currentChapter] is queued for download
     */
    private fun cancelQueuedDownloads(currentChapter: ReaderChapter): Download? {
        if (canonicalSessionFor(currentChapter) != null) return null
        val chapterId = currentChapter.chapter.id ?: return null
        return downloadManager.getQueuedDownloadOrNull(chapterId)?.also {
            downloadManager.cancelQueuedDownloads(listOf(it))
        }
    }

    /**
     * Determines if deleting option is enabled and nth to last chapter actually exists.
     * If both conditions are satisfied enqueues chapter for delete
     * @param currentChapter current chapter, which is going to be marked as read.
     */
    private fun deleteChapterIfNeeded(currentChapter: ReaderChapter) {
        if (canonicalSessionFor(currentChapter) != null) {
            chapterToDownload = null
            return
        }
        val removeAfterReadSlots = downloadPreferences.removeAfterReadSlots.get()
        if (removeAfterReadSlots == -1) return

        // Determine which chapter should be deleted and enqueue
        val currentChapterPosition = chapterList.indexOf(currentChapter)
        val chapterToDelete = chapterList.getOrNull(currentChapterPosition - removeAfterReadSlots)

        // If chapter is completely read, no need to download it
        chapterToDownload = null

        if (chapterToDelete != null) {
            enqueueDeleteReadChapters(chapterToDelete)
        }
    }

    /**
     * Saves the chapter progress (last read page and whether it's read)
     * if incognito mode isn't on.
     */
    private suspend fun updateChapterProgress(
        readerChapter: ReaderChapter,
        page: Page,
        suppressCanonicalProgress: Boolean = false,
    ) {
        val pageIndex = page.index

        mutableState.update {
            it.copy(currentPage = pageIndex + 1)
        }
        readerChapter.requestedPage = pageIndex
        chapterPageIndex = pageIndex

        if (!incognitoMode && page.status !is Page.State.Error && !suppressCanonicalProgress) {
            readerChapter.chapter.last_page_read = pageIndex

            val canonicalSession = canonicalSessionFor(readerChapter)
            val lastPageSelected = readerChapter.pages?.lastIndex == pageIndex
            val canonicalLocalPage = canonicalSession != null &&
                canonicalSession.mihonChapterId == null &&
                readerChapter.pageLoader?.isLocal == true
            val chapterCompleted = when {
                !lastPageSelected -> false
                canonicalLocalPage -> page is ReaderPage && isCanonicalLocalPageReadable(page)
                else -> true
            }
            // A local page list can expose a corrupt image as Ready before it
            // decodes. Keep the user's last-page checkpoint, but do not mark
            // the canonical chapter read until the last image header is valid.
            if (chapterCompleted) {
                updateChapterProgressOnComplete(readerChapter)
            }

            if (canonicalSession != null) {
                try {
                    if (canonicalSession.variantId.isNullOrBlank()) {
                        recordCanonicalReaderProgress.recordPage(
                            canonicalChapterId = canonicalSession.canonicalChapterId,
                            pageIndex = pageIndex,
                            completed = chapterCompleted,
                            mihonChapterId = canonicalSession.mihonChapterId,
                        )
                    } else {
                        recordCanonicalReaderProgress.recordPage(
                            canonicalChapterId = canonicalSession.canonicalChapterId,
                            variantId = canonicalSession.variantId,
                            pageIndex = pageIndex,
                            completed = chapterCompleted,
                            mihonChapterId = canonicalSession.mihonChapterId,
                        )
                    }
                } catch (error: Throwable) {
                    logcat(LogPriority.ERROR, error) { "Failed to persist canonical reader progress" }
                }
            } else {
                updateChapter.await(
                    ChapterUpdate(
                        id = readerChapter.chapter.id!!,
                        read = readerChapter.chapter.read,
                        lastPageRead = readerChapter.chapter.last_page_read.toLong(),
                    ),
                )
            }
        }
    }

    private suspend fun updateChapterProgressOnComplete(readerChapter: ReaderChapter) {
        readerChapter.chapter.read = true
        val canonical = canonicalSessionFor(readerChapter)
        if (canonical == null) {
            updateTrackChapterRead(readerChapter)
        } else {
            updateCanonicalTrackChapterRead(canonical)
        }
        deleteChapterIfNeeded(readerChapter)

        // Canonical progress owns cross-variant read state. Legacy duplicate
        // marking would incorrectly make one source's numbering authoritative.
        if (canonical != null) return

        val markDuplicateAsRead = libraryPreferences.markDuplicateReadChapterAsRead.get()
            .contains(LibraryPreferences.MARK_DUPLICATE_CHAPTER_READ_EXISTING)
        if (!markDuplicateAsRead) return

        val duplicateUnreadChapters = unfilteredChapterList
            .mapNotNull { chapter ->
                if (
                    !chapter.read &&
                    chapter.isRecognizedNumber &&
                    chapter.chapterNumber.toFloat() == readerChapter.chapter.chapter_number
                ) {
                    ChapterUpdate(id = chapter.id, read = true)
                } else {
                    null
                }
            }
        updateChapter.awaitAll(duplicateUnreadChapters)
    }

    fun restartReadTimer() {
        chapterReadStartTime = Clock.System.now().toEpochMilliseconds()
    }

    /**
     * Saves the chapter last read history if incognito mode isn't on.
     */
    suspend fun updateHistory() {
        getCurrentChapter()?.let { readerChapter ->
            if (incognitoMode) return@let

            val endTime = Date()
            val sessionReadDuration = chapterReadStartTime?.let { endTime.time - it } ?: 0

            val canonicalSession = canonicalSessionFor(readerChapter)
            if (canonicalSession != null) {
                recordCanonicalReaderHistory(
                    CanonicalReaderHistorySnapshot(
                        canonicalChapterId = canonicalSession.canonicalChapterId,
                        variantId = canonicalSession.variantId?.takeIf(String::isNotBlank),
                        sessionReadDuration = sessionReadDuration,
                        mihonChapterId = canonicalSession.mihonChapterId,
                    ),
                )
            } else {
                val chapterId = requireNotNull(readerChapter.chapter.id)
                upsertHistory.await(HistoryUpdate(chapterId, endTime, sessionReadDuration))
            }
            if (canonicalSession == null) chapterReadStartTime = null
        }
    }

    /**
     * Called from the activity to load and set the next chapter as active.
     */
    suspend fun loadNextChapter(): Boolean {
        if (canonicalSession != null) {
            return loadAdjacentCanonical(CanonicalChapterDirection.NEXT)
        }
        val nextChapter = state.value.viewerChapters?.nextChapter ?: return false
        return loadAdjacent(nextChapter)
    }

    /**
     * Called from the activity to load and set the previous chapter as active.
     */
    suspend fun loadPreviousChapter(): Boolean {
        if (canonicalSession != null) {
            return loadAdjacentCanonical(CanonicalChapterDirection.PREVIOUS)
        }
        val prevChapter = state.value.viewerChapters?.prevChapter ?: return false
        return loadAdjacent(prevChapter)
    }

    private suspend fun loadAdjacentCanonical(direction: CanonicalChapterDirection): Boolean {
        val session = canonicalSession ?: return false
        val adjacent = getAdjacentCanonicalChapter.execute(
            canonicalChapterId = session.canonicalChapterId,
            direction = direction,
        ) ?: return false

        return openCanonicalChapterInternal(adjacent.id)
    }

    private var failedCanonicalChapterId: String? = null

    /** Keep the public chapter-card command while sharing preparation with adjacency navigation. */
    suspend fun openCanonicalChapter(chapterId: String) {
        openCanonicalChapterInternal(chapterId)
    }

    /** Returns true only when a new canonical chapter was actually opened. */
    private suspend fun openCanonicalChapterInternal(chapterId: String): Boolean {
        if (state.value.isLoadingAdjacentChapter || chapterId == canonicalSession?.canonicalChapterId) return false
        val adjacent = canonicalChapterRepository.getById(chapterId) ?: return false
        if (adjacent.canonicalTitleId != state.value.canonicalTitleId) return false

        mutableState.update { it.copy(isLoadingAdjacentChapter = true) }
        return try {
            when (
                val preparation = prepareCanonicalChapterForReader.execute(
                    canonicalChapterId = adjacent.id,
                    requestedMangaAllLanguage = canonicalPreferredLanguage,
                )
            ) {
                is CanonicalReaderPreparation.Ready -> {
                    loadCanonicalTarget(
                        canonicalChapterId = preparation.canonicalChapterId,
                        target = preparation.target,
                        resetPage = true,
                        selectedOption = preparation.selectedOption,
                        selectedProviderOption = preparation.selectedProviderOption,
                        recordPreviousHistory = true,
                    )
                    true
                }
                is CanonicalReaderPreparation.SelectionRequired -> {
                    showContentSelector(
                        canonicalTitleId = preparation.canonicalTitleId,
                        canonicalChapterId = preparation.canonicalChapterId,
                        closeReaderOnDismiss = false,
                    )
                    false
                }
                is CanonicalReaderPreparation.ProviderEditionConfirmationRequired -> {
                    showContentSelector(
                        canonicalTitleId = preparation.canonicalTitleId,
                        canonicalChapterId = preparation.canonicalChapterId,
                        closeReaderOnDismiss = false,
                        recovery = ReaderRecovery.EDITION_CONFIRMATION_REQUIRED,
                    )
                    false
                }
                is CanonicalReaderPreparation.Unavailable -> {
                    val chapter = canonicalChapterRepository.getById(adjacent.id)
                    if (chapter != null) {
                        showContentSelector(
                            canonicalTitleId = chapter.canonicalTitleId,
                            canonicalChapterId = adjacent.id,
                            closeReaderOnDismiss = false,
                        )
                    } else {
                        logcat(LogPriority.WARN) {
                            "Canonical adjacent chapter ${adjacent.id} has no readable content"
                        }
                    }
                    false
                }
                is CanonicalReaderPreparation.Failed -> throw preparation.error
            }
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            logcat(LogPriority.ERROR, error) { "Failed to load canonical adjacent chapter" }
            failedCanonicalChapterId = chapterId
            mutableState.update {
                it.copy(recovery = classifyReaderRecovery(error) ?: ReaderRecovery.SOURCE_UNAVAILABLE)
            }
            false
        } finally {
            mutableState.update { it.copy(isLoadingAdjacentChapter = false) }
        }
    }

    /**
     * Returns the currently active chapter.
     */
    private fun getCurrentChapter(): ReaderChapter? {
        return state.value.currentChapter
    }

    private fun canonicalSessionFor(readerChapter: ReaderChapter): CanonicalReaderSession? {
        val session = canonicalSession ?: return null
        return session.takeIf { it.readerChapterId == readerChapter.chapter.id }
    }

    fun getSource() = state.value.source as? HttpSource

    fun getChapterUrl(): String? {
        val sChapter = getCurrentChapter()?.chapter ?: return null
        val source = getSource() ?: return null

        return try {
            source.getChapterUrl(sChapter)
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            null
        }
    }

    /**
     * Bookmarks the currently active chapter.
     */
    fun toggleChapterBookmark() {
        val readerChapter = getCurrentChapter() ?: return
        if (canonicalSessionFor(readerChapter) != null) return
        val chapter = readerChapter.chapter
        val bookmarked = !chapter.bookmark
        chapter.bookmark = bookmarked

        viewModelScope.launchNonCancellable {
            updateChapter.await(
                ChapterUpdate(
                    id = chapter.id!!,
                    bookmark = bookmarked,
                ),
            )
        }

        mutableState.update {
            it.copy(
                bookmarked = bookmarked,
            )
        }
    }

    /**
     * Returns the viewer position used by this manga or the default one.
     */
    fun getMangaReadingMode(resolveDefault: Boolean = true): Int {
        val default = readerPreferences.defaultReadingMode.get()
        if (canonicalSession != null) return default
        val readingMode = ReadingMode.fromPreference(manga?.readingMode?.toInt())
        return when {
            resolveDefault && readingMode == ReadingMode.DEFAULT -> default
            else -> manga?.readingMode?.toInt() ?: default
        }
    }

    /**
     * Updates the viewer position for the open manga.
     */
    fun setMangaReadingMode(readingMode: ReadingMode) {
        if (canonicalSession != null) {
            readerPreferences.defaultReadingMode.set(readingMode.flagValue)
            runBlocking {
                state.value.viewerChapters?.currChapter?.let { current ->
                    current.requestedPage = current.chapter.last_page_read
                }
                eventChannel.send(Event.ReloadViewerChapters)
            }
            return
        }
        val manga = manga ?: return
        runBlocking(Dispatchers.IO) {
            setMangaViewerFlags.awaitSetReadingMode(manga.id, readingMode.flagValue.toLong())
            val currChapters = state.value.viewerChapters
            if (currChapters != null) {
                // Save current page
                val currChapter = currChapters.currChapter
                currChapter.requestedPage = currChapter.chapter.last_page_read

                mutableState.update {
                    it.copy(
                        manga = getManga.await(manga.id),
                        viewerChapters = currChapters,
                    )
                }
                eventChannel.send(Event.ReloadViewerChapters)
            }
        }
    }

    /**
     * Returns the orientation type used by this manga or the default one.
     */
    fun getMangaOrientation(resolveDefault: Boolean = true): Int {
        val default = readerPreferences.defaultOrientationType.get()
        if (canonicalSession != null) return default
        val orientation = ReaderOrientation.fromPreference(manga?.readerOrientation?.toInt())
        return when {
            resolveDefault && orientation == ReaderOrientation.DEFAULT -> default
            else -> manga?.readerOrientation?.toInt() ?: default
        }
    }

    /**
     * Updates the orientation type for the open manga.
     */
    fun setMangaOrientationType(orientation: ReaderOrientation) {
        if (canonicalSession != null) {
            readerPreferences.defaultOrientationType.set(orientation.flagValue)
            viewModelScope.launch {
                state.value.viewerChapters?.currChapter?.let { current ->
                    current.requestedPage = current.chapter.last_page_read
                }
                eventChannel.send(Event.SetOrientation(getMangaOrientation()))
                eventChannel.send(Event.ReloadViewerChapters)
            }
            return
        }
        val manga = manga ?: return
        viewModelScope.launchIO {
            setMangaViewerFlags.awaitSetOrientation(manga.id, orientation.flagValue.toLong())
            val currChapters = state.value.viewerChapters
            if (currChapters != null) {
                // Save current page
                val currChapter = currChapters.currChapter
                currChapter.requestedPage = currChapter.chapter.last_page_read

                mutableState.update {
                    it.copy(
                        manga = getManga.await(manga.id),
                        viewerChapters = currChapters,
                    )
                }
                eventChannel.send(Event.SetOrientation(getMangaOrientation()))
                eventChannel.send(Event.ReloadViewerChapters)
            }
        }
    }

    fun toggleCropBorders(): Boolean {
        val isPagerType = ReadingMode.isPagerType(getMangaReadingMode())
        return if (isPagerType) {
            readerPreferences.cropBorders.toggle()
        } else {
            readerPreferences.cropBordersWebtoon.toggle()
        }
    }

    /**
     * Generate a filename for the given [manga] and [page]
     */
    private fun generateFilename(
        manga: Manga,
        page: ReaderPage,
    ): String {
        val chapter = page.chapter.chapter
        val filenameSuffix = " - ${page.number}"
        return DiskUtil.buildValidFilename(
            "${manga.title} - ${chapter.name}",
            DiskUtil.MAX_FILE_NAME_BYTES - filenameSuffix.byteSize(),
        ) + filenameSuffix
    }

    fun showMenus(visible: Boolean) {
        mutableState.update { it.copy(menuVisible = visible) }
    }

    fun openSessionTool(tool: ReaderSessionTool) {
        mutableState.update { it.copy(dialog = null, sessionPresentation = it.sessionPresentation.open(tool)) }
    }

    fun dismissSessionCard() {
        mutableState.update { it.copy(sessionPresentation = it.sessionPresentation.dismiss(), recovery = null) }
    }

    fun setVisualProtection(mode: ReaderVisualProtection) {
        mutableState.update { it.copy(sessionPresentation = it.sessionPresentation.withProtection(mode)) }
    }

    fun retryReaderRecovery() {
        val selection = failedContentSelection
        if (selection != null && state.value.dialog is Dialog.ContentSelector) {
            selectCanonicalContent(selection)
            return
        }
        mutableState.update { it.copy(recovery = null, initError = null) }
        viewModelScope.launchIO {
            val failedChapterId = failedCanonicalChapterId
            if (failedChapterId != null) openCanonicalChapter(failedChapterId) else init()
        }
    }

    fun openRecoverySources() {
        val id = failedCanonicalChapterId ?: canonicalSession?.canonicalChapterId ?: canonicalChapterId ?: return
        viewModelScope.launchIO {
            val chapter = canonicalChapterRepository.getById(id) ?: return@launchIO
            showContentSelector(chapter.canonicalTitleId, id, closeReaderOnDismiss = canonicalSession == null)
        }
    }

    fun showLoadingDialog() {
        mutableState.update { it.copy(dialog = Dialog.Loading) }
    }

    fun openReadingModeSelectDialog() {
        mutableState.update { it.copy(dialog = Dialog.ReadingModeSelect) }
    }

    fun openOrientationModeSelectDialog() {
        mutableState.update { it.copy(dialog = Dialog.OrientationModeSelect) }
    }

    fun openPageDialog(page: ReaderPage) {
        mutableState.update { it.copy(dialog = Dialog.PageActions(page)) }
    }

    fun closeDialog() {
        mutableState.update { it.copy(dialog = null) }
    }

    fun setBrightnessOverlayValue(value: Int) {
        mutableState.update { it.copy(brightnessOverlayValue = value) }
    }

    /**
     * Saves the image of the selected page on the pictures directory and notifies the UI of the result.
     * There's also a notification to allow sharing the image somewhere else or deleting it.
     */
    fun saveImage() {
        val page = (state.value.dialog as? Dialog.PageActions)?.page
        if (page?.status != Page.State.Ready) return
        val manga = manga ?: return

        val notifier = SaveImageNotifier(context)
        notifier.onClear()

        val filename = generateFilename(manga, page)

        // Pictures directory.
        val relativePath = if (readerPreferences.folderPerManga.get()) {
            DiskUtil.buildValidFilename(
                manga.title,
            )
        } else {
            ""
        }

        // Copy file in background.
        viewModelScope.launchNonCancellable {
            try {
                val uri = imageSaver.save(
                    image = Image.Page(
                        inputStream = page.stream!!,
                        name = filename,
                        location = Location.Pictures.create(relativePath),
                    ),
                )
                withUIContext {
                    notifier.onComplete(uri)
                    eventChannel.send(Event.SavedImage(SaveImageResult.Success(uri)))
                }
            } catch (e: Throwable) {
                notifier.onError(e.message)
                eventChannel.send(Event.SavedImage(SaveImageResult.Error(e)))
            }
        }
    }

    /**
     * Shares the image of the selected page and notifies the UI with the path of the file to share.
     * The image must be first copied to the internal partition because there are many possible
     * formats it can come from, like a zipped chapter, in which case it's not possible to directly
     * get a path to the file and it has to be decompressed somewhere first. Only the last shared
     * image will be kept so it won't be taking lots of internal disk space.
     */
    fun shareImage(copyToClipboard: Boolean) {
        val page = (state.value.dialog as? Dialog.PageActions)?.page
        if (page?.status != Page.State.Ready) return
        val manga = manga ?: return

        val destDir = context.cacheImageDir

        val filename = generateFilename(manga, page)

        try {
            viewModelScope.launchNonCancellable {
                destDir.deleteRecursively()
                val uri = imageSaver.save(
                    image = Image.Page(
                        inputStream = page.stream!!,
                        name = filename,
                        location = Location.Cache,
                    ),
                )
                eventChannel.send(if (copyToClipboard) Event.CopyImage(uri) else Event.ShareImage(uri, page))
            }
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e)
        }
    }

    /**
     * Sets the image of the selected page as cover and notifies the UI of the result.
     */
    fun setAsCover() {
        val page = (state.value.dialog as? Dialog.PageActions)?.page
        if (page?.status != Page.State.Ready) return
        val manga = manga ?: return
        val stream = page.stream ?: return

        viewModelScope.launchNonCancellable {
            val result = try {
                manga.editCover(coverManager, stream(), updateManga, coverCache)
                if (manga.isLocal() || manga.favorite) {
                    SetAsCoverResult.Success
                } else {
                    SetAsCoverResult.AddToLibraryFirst
                }
            } catch (e: Exception) {
                SetAsCoverResult.Error
            }
            eventChannel.send(Event.SetCoverResult(result))
        }
    }

    enum class SetAsCoverResult {
        Success,
        AddToLibraryFirst,
        Error,
    }

    sealed interface SaveImageResult {
        class Success(val uri: Uri) : SaveImageResult
        class Error(val error: Throwable) : SaveImageResult
    }

    /**
     * Starts the service that updates the last chapter read in sync services. This operation
     * will run in a background thread and errors are ignored.
     */
    private fun updateTrackChapterRead(readerChapter: ReaderChapter) {
        if (incognitoMode) return
        if (!trackPreferences.autoUpdateTrack.get()) return

        val manga = manga ?: return

        viewModelScope.launchNonCancellable {
            trackChapter.await(context, manga.id, readerChapter.chapter.chapter_number.toDouble())
        }
    }

    private fun updateCanonicalTrackChapterRead(session: CanonicalReaderSession) {
        if (incognitoMode) return
        if (!trackPreferences.autoUpdateTrack.get()) return

        viewModelScope.launchNonCancellable {
            trackCanonicalChapter.await(
                context = context,
                canonicalChapterId = session.canonicalChapterId,
            )
        }
    }

    /**
     * Enqueues this [chapter] to be deleted when [deletePendingChapters] is called. The download
     * manager handles persisting it across process deaths.
     */
    private fun enqueueDeleteReadChapters(chapter: ReaderChapter) {
        if (!chapter.chapter.read) return
        val manga = manga ?: return

        viewModelScope.launchNonCancellable {
            downloadManager.enqueueChaptersToDelete(listOf(chapter.chapter.toDomainChapter()!!), manga)
        }
    }

    /**
     * Deletes all the pending chapters. This operation will run in a background thread and errors
     * are ignored.
     */
    private fun deletePendingChapters() {
        viewModelScope.launchNonCancellable {
            downloadManager.deletePendingChapters()
        }
    }

    @Immutable
    data class State(
        val manga: Manga? = null,
        val source: Source? = null,
        val canonicalTitleId: String? = null,
        val canonicalTitle: CanonicalTitle? = null,
        val activeContentLabel: String? = null,
        val activeContentOptionKey: String? = null,
        val activeProviderSourceKey: String? = null,
        val providerSourceOptions: List<ProviderChapterReadingOption> = emptyList(),
        val activeCanonicalChapterId: String? = null,
        val canonicalChapters: List<CanonicalChapter> = emptyList(),
        val sessionPresentation: ReaderSessionPresentation = ReaderSessionPresentation(),
        val recovery: ReaderRecovery? = null,
        val sourceSelectionInProgress: Boolean = false,
        val initError: Throwable? = null,
        val viewerChapters: ViewerChapters? = null,
        val bookmarked: Boolean = false,
        val isLoadingAdjacentChapter: Boolean = false,
        val canonicalCanNavigatePrevious: Boolean = false,
        val canonicalCanNavigateNext: Boolean = false,
        val currentPage: Int = -1,

        /**
         * Viewer used to display the pages (pager, webtoon, ...).
         */
        val viewer: Viewer? = null,
        val dialog: Dialog? = null,
        val menuVisible: Boolean = false,
        @IntRange(from = -100, to = 100) val brightnessOverlayValue: Int = 0,
    ) {
        val currentChapter: ReaderChapter?
            get() = viewerChapters?.currChapter

        val totalPages: Int
            get() = currentChapter?.pages?.size ?: -1
    }

    sealed interface Dialog {
        data object Loading : Dialog
        data object ReadingModeSelect : Dialog
        data object OrientationModeSelect : Dialog
        data class PageActions(val page: ReaderPage) : Dialog
        data class ContentSelector(
            val canonicalTitleId: String,
            val canonicalChapterId: String,
            val closeReaderOnDismiss: Boolean,
        ) : Dialog

        data class SetPreferredAddon(
            val selection: SelectionResult,
        ) : Dialog
        data class SetPreferredLanguage(
            val selection: SelectionResult,
        ) : Dialog
    }

    sealed interface Event {
        data object ReloadViewerChapters : Event
        data object PageChanged : Event
        data object CloseReader : Event
        data class ContentSelectionReady(val selection: SelectionResult) : Event
        data class ContentSwitchFailed(val message: String) : Event
        data class SetOrientation(val orientation: Int) : Event
        data class SetCoverResult(val result: SetAsCoverResult) : Event

        data class SavedImage(val result: SaveImageResult) : Event
        data class ShareImage(val uri: Uri, val page: ReaderPage) : Event
        data class CopyImage(val uri: Uri) : Event
    }
}
