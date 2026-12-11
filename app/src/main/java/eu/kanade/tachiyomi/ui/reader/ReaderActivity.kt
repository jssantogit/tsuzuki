package eu.kanade.tachiyomi.ui.reader

import android.annotation.SuppressLint
import android.app.assist.AssistContent
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.View.LAYER_TYPE_HARDWARE
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.getSystemService
import androidx.core.graphics.Insets
import androidx.core.net.toUri
import androidx.core.transition.doOnEnd
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.transition.platform.MaterialContainerTransform
import dev.zacsweers.metro.Inject
import eu.kanade.domain.base.BasePreferences
import eu.kanade.presentation.reader.DisplayRefreshHost
import eu.kanade.presentation.reader.OrientationSelectDialog
import eu.kanade.presentation.reader.ReaderBindingCard
import eu.kanade.presentation.reader.ReaderBrightnessCard
import eu.kanade.presentation.reader.ReaderChaptersCard
import eu.kanade.presentation.reader.ReaderContentOverlay
import eu.kanade.presentation.reader.ReaderContextCard
import eu.kanade.presentation.reader.ReaderCropCard
import eu.kanade.presentation.reader.ReaderDefaultSkinChrome
import eu.kanade.presentation.reader.ReaderFitCard
import eu.kanade.presentation.reader.ReaderPageActionsDialog
import eu.kanade.presentation.reader.ReaderPageIndicator
import eu.kanade.presentation.reader.ReaderProtectionCard
import eu.kanade.presentation.reader.ReaderRecoveryCard
import eu.kanade.presentation.reader.ReaderSourceCard
import eu.kanade.presentation.reader.ReadingModeSelectDialog
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.notification.NotificationReceiver
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.databinding.ReaderActivityBinding
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.base.activity.BaseActivity
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.ui.reader.ReaderViewModel.SetAsCoverResult.AddToLibraryFirst
import eu.kanade.tachiyomi.ui.reader.ReaderViewModel.SetAsCoverResult.Error
import eu.kanade.tachiyomi.ui.reader.ReaderViewModel.SetAsCoverResult.Success
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.model.ViewerChapters
import eu.kanade.tachiyomi.ui.reader.setting.ReaderOrientation
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReaderSettingsViewModel
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import eu.kanade.tachiyomi.ui.reader.viewer.ReaderProgressIndicator
import eu.kanade.tachiyomi.ui.reader.viewer.pager.PagerViewer
import eu.kanade.tachiyomi.ui.reader.viewer.webgpu.WebGpuViewer
import eu.kanade.tachiyomi.ui.tsuzuki.content.ContentBindingLinkScreenModel
import eu.kanade.tachiyomi.ui.tsuzuki.content.ContentSelectorScreenModel
import eu.kanade.tachiyomi.ui.tsuzuki.detail.CanonicalTitleActivity
import eu.kanade.tachiyomi.ui.main.MainThreadFrameStallMonitor
import eu.kanade.tachiyomi.ui.webview.WebViewActivity
import eu.kanade.tachiyomi.util.system.openInBrowser
import eu.kanade.tachiyomi.util.system.readerBackgroundColor
import eu.kanade.tachiyomi.util.system.toShareIntent
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.util.view.setComposeContent
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.sample
import kotlinx.coroutines.launch
import logcat.LogPriority
import mihon.app.di.AppGraph
import mihon.core.metro.metroGraph
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.launchNonCancellable
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSubsystem
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticRecorder
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.util.collectAsState
import kotlin.time.Duration.Companion.seconds

class ReaderActivity : BaseActivity() {

    private val graph: AppGraph by lazy { metroGraph() }

    companion object {
        fun newIntent(context: Context, mangaId: Long?, chapterId: Long?): Intent {
            return Intent(context, ReaderActivity::class.java).apply {
                putExtra("manga", mangaId)
                putExtra("chapter", chapterId)
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
        }

        fun newCanonicalIntent(
            context: Context,
            canonicalChapterId: String,
            preferredLanguage: String? = null,
        ): Intent {
            return Intent(context, ReaderActivity::class.java).apply {
                putExtra("canonical_chapter", canonicalChapterId)
                preferredLanguage?.let { putExtra("canonical_language", it) }
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
        }
    }

    @Inject private lateinit var readerPreferences: ReaderPreferences

    @Inject private lateinit var preferences: BasePreferences

    @Inject private lateinit var structuredDiagnostics: StructuredDiagnosticRecorder

    private val frameStallMonitor by lazy {
        MainThreadFrameStallMonitor(structuredDiagnostics, subsystem = DiagnosticSubsystem.READER)
    }

    lateinit var binding: ReaderActivityBinding

    val viewModel by viewModels<ReaderViewModel> { graph.viewModelFactory }
    private val contentSelectorViewModel by viewModels<ContentSelectorScreenModel> { graph.viewModelFactory }
    private val contentBindingLinkViewModel by viewModels<ContentBindingLinkScreenModel> { graph.viewModelFactory }
    private var assistUrl: String? = null

    /**
     * Configuration at reader level, like background color or forced orientation.
     */
    private var config: ReaderConfig? = null

    private var menuToggleToast: Toast? = null
    private var readingModeToast: Toast? = null
    private val displayRefreshHost = DisplayRefreshHost()

    private val windowInsetsController by lazy { WindowInsetsControllerCompat(window, window.decorView) }

    private var loadingIndicator: ReaderProgressIndicator? = null

    var isScrollingThroughPages = false
        private set

    /**
     * Called when the activity is created. Initializes the presenter and configuration.
     */
    override fun onCreate(savedInstanceState: Bundle?) {
        graph.inject(this)
        registerSecureActivity(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(
                OVERRIDE_TRANSITION_OPEN,
                R.anim.shared_axis_x_push_enter,
                R.anim.shared_axis_x_push_exit,
            )
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(R.anim.shared_axis_x_push_enter, R.anim.shared_axis_x_push_exit)
        }

        enableEdgeToEdge()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
        }
        windowInsetsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE

        super.onCreate(savedInstanceState)

        binding = ReaderActivityBinding.inflate(layoutInflater)
        setContentView(binding.root)
        binding.setComposeOverlay()

        if (!viewModel.hasValidArgs) {
            finish()
            return
        }

        if (viewModel.mangaId != -1L) {
            NotificationReceiver.dismissNotification(
                this,
                viewModel.mangaId.hashCode(),
                Notifications.ID_NEW_CHAPTERS,
            )
        }

        config = ReaderConfig()
        setMenuVisibility(viewModel.state.value.menuVisible)

        // Finish when incognito mode is disabled
        preferences.incognitoMode.changes()
            .drop(1)
            .onEach { if (!it) finish() }
            .launchIn(lifecycleScope)

        viewModel.state
            .map { it.initError }
            .distinctUntilChanged()
            .filterNotNull()
            .onEach(::setInitialChapterError)
            .launchIn(lifecycleScope)

        viewModel.state
            .map { it.isLoadingAdjacentChapter }
            .distinctUntilChanged()
            .onEach(::setProgressDialog)
            .launchIn(lifecycleScope)

        viewModel.state
            .map(ReaderViewModel.State::needsViewerInitialization)
            .distinctUntilChanged()
            .onEach { needsInitialization ->
                if (needsInitialization) updateViewer()
            }
            .launchIn(lifecycleScope)

        viewModel.state
            .map { it.viewerChapters }
            .distinctUntilChanged()
            .filterNotNull()
            .onEach(::setChapters)
            .launchIn(lifecycleScope)

        viewModel.eventFlow
            .onEach { event ->
                when (event) {
                    ReaderViewModel.Event.ReloadViewerChapters -> {
                        viewModel.state.value.viewerChapters?.let(::setChapters)
                    }
                    ReaderViewModel.Event.PageChanged -> {
                        displayRefreshHost.flash()
                    }
                    ReaderViewModel.Event.CloseReader -> {
                        finish()
                    }
                    is ReaderViewModel.Event.ContentSelectionReady -> {
                        if (event.selection.rememberFirstPreference) {
                            contentSelectorViewModel.confirmInitialPreferred(event.selection)
                        }
                    }
                    is ReaderViewModel.Event.ContentSwitchFailed -> Unit
                    is ReaderViewModel.Event.SetOrientation -> {
                        setOrientation(event.orientation)
                    }
                    is ReaderViewModel.Event.SavedImage -> {
                        onSaveImageResult(event.result)
                    }
                    is ReaderViewModel.Event.ShareImage -> {
                        onShareImageResult(event.uri, event.page)
                    }
                    is ReaderViewModel.Event.CopyImage -> {
                        onCopyImageResult(event.uri)
                    }
                    is ReaderViewModel.Event.SetCoverResult -> {
                        onSetAsCoverResult(event.result)
                    }
                }
            }
            .launchIn(lifecycleScope)
    }

    private fun ReaderActivityBinding.setComposeOverlay(): Unit = composeOverlay.setComposeContent {
        val state by viewModel.state.collectAsState()
        val selectorState by contentSelectorViewModel.state.collectAsState()
        val bindingLinkState by contentBindingLinkViewModel.state.collectAsState()
        var bindingLinkTitleId by rememberSaveable { mutableStateOf<String?>(null) }
        val showPageNumber by readerPreferences.showPageNumber.collectAsState()
        LaunchedEffect(bindingLinkTitleId) {
            bindingLinkTitleId?.let(contentBindingLinkViewModel::start)
        }
        LaunchedEffect(contentBindingLinkViewModel) {
            contentBindingLinkViewModel.bindingUpdates.collect { request ->
                // Keep the Reader and current page alive; reconcile only the
                // newly persisted editions before retrying the current chapter.
                val refreshed = contentSelectorViewModel.refreshAfterBindings(request)
                val selector = viewModel.state.value.dialog as? ReaderViewModel.Dialog.ContentSelector
                if (refreshed.isSuccess && selector?.canonicalTitleId == request.canonicalTitleId) {
                    viewModel.refreshProviderSourceOptions(selector.canonicalChapterId)
                }
            }
        }
        val settingsviewModel = remember {
            ReaderSettingsViewModel(
                readerState = viewModel.state,
                onChangeReadingMode = viewModel::setMangaReadingMode,
                onChangeOrientation = viewModel::setMangaOrientationType,
                preferences = readerPreferences,
            )
        }

        Box(modifier = Modifier.fillMaxSize()) {
            if (!state.menuVisible && showPageNumber) {
                ReaderPageIndicator(
                    currentPage = state.currentPage,
                    totalPages = state.totalPages,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding(),
                )
            }

            ContentOverlay(state = state)

            DefaultSkinChrome(state = state)
        }

        SessionCard(state)

        val onDismissRequest = viewModel::closeDialog
        when (state.dialog) {
            is ReaderViewModel.Dialog.Loading -> {
                AlertDialog(
                    onDismissRequest = {},
                    confirmButton = {},
                    text = {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            CircularProgressIndicator()
                            Text(stringResource(MR.strings.loading))
                        }
                    },
                )
            }
            is ReaderViewModel.Dialog.ReadingModeSelect -> {
                ReadingModeSelectDialog(
                    onDismissRequest = onDismissRequest,
                    viewModel = settingsviewModel,
                    onChange = { stringRes ->
                        menuToggleToast?.cancel()
                        if (!readerPreferences.showReadingMode.get()) {
                            menuToggleToast = toast(stringRes)
                        }
                    },
                )
            }
            is ReaderViewModel.Dialog.OrientationModeSelect -> {
                OrientationSelectDialog(
                    onDismissRequest = onDismissRequest,
                    viewModel = settingsviewModel,
                    onChange = { stringRes ->
                        menuToggleToast?.cancel()
                        menuToggleToast = toast(stringRes)
                    },
                )
            }
            is ReaderViewModel.Dialog.PageActions -> {
                ReaderPageActionsDialog(
                    onDismissRequest = onDismissRequest,
                    onSetAsCover = viewModel::setAsCover,
                    onShare = viewModel::shareImage,
                    onSave = viewModel::saveImage,
                )
            }
            is ReaderViewModel.Dialog.ContentSelector -> {
                val selector = state.dialog as ReaderViewModel.Dialog.ContentSelector
                LaunchedEffect(
                    selector.canonicalTitleId,
                    selector.canonicalChapterId,
                ) {
                    contentSelectorViewModel.start(
                        canonicalTitleId = selector.canonicalTitleId,
                        canonicalChapterId = selector.canonicalChapterId,
                    )
                }
                ReaderContextCard(
                    title = stringResource(MR.strings.tsuzuki_reader_source),
                    onDismiss = {
                        if (bindingLinkTitleId != null) {
                            contentBindingLinkViewModel.close()
                            bindingLinkTitleId = null
                        } else {
                            contentSelectorViewModel.cancelDiscovery()
                            viewModel.dismissContentSelector()
                        }
                    },
                ) {
                    if (bindingLinkTitleId == selector.canonicalTitleId) {
                        ReaderBindingCard(
                            state = bindingLinkState,
                            onSelectProvider = contentBindingLinkViewModel::selectAddon,
                            onConfirm = contentBindingLinkViewModel::confirm,
                            onSearchMore = contentBindingLinkViewModel::searchMore,
                            onBack = contentBindingLinkViewModel::backToAddons,
                        )
                    } else {
                        ReaderSourceCard(
                            state = selectorState,
                            providerOptions = state.providerSourceOptions,
                            activeProviderSourceKey = state.activeProviderSourceKey,
                            onSelectProvider = viewModel::selectProviderReadingOption,
                            activeOptionKey = state.activeContentOptionKey,
                            activeContentLabel = state.activeContentLabel,
                            failure = state.recovery,
                            selectionInProgress = state.sourceSelectionInProgress,
                            onSelect = { item ->
                                viewModel.selectCanonicalContent(contentSelectorViewModel.select(item))
                            },
                            onRetry = {
                                if (state.recovery != null) {
                                    viewModel.retryReaderRecovery()
                                } else {
                                    contentSelectorViewModel.retry()
                                }
                            },
                            onFindSource = { canonicalTitleId ->
                                contentSelectorViewModel.cancelDiscovery()
                                bindingLinkTitleId = canonicalTitleId
                            },
                            onChooseEdition = { canonicalTitleId ->
                                CanonicalTitleActivity.newIntent(
                                    this@ReaderActivity,
                                    canonicalTitleId,
                                    openEditionPicker = true,
                                )?.let(::startActivity)
                            },
                            onCancelDiscovery = contentSelectorViewModel::cancelDiscovery,
                        )
                    }
                }
            }
            is ReaderViewModel.Dialog.SetPreferredAddon -> {
                val preference = state.dialog as ReaderViewModel.Dialog.SetPreferredAddon
                AlertDialog(
                    onDismissRequest = { viewModel.finishAddonPreferencePrompt(preference.selection) },
                    title = {
                        Text(stringResource(MR.strings.tsuzuki_reader_source))
                    },
                    text = {
                        Text(stringResource(MR.strings.tsuzuki_reader_preferred_provider))
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                contentSelectorViewModel.confirmPreferred(preference.selection)
                                viewModel.finishAddonPreferencePrompt(preference.selection)
                            },
                        ) {
                            Text(stringResource(MR.strings.action_ok))
                        }
                    },
                    dismissButton = {
                        TextButton(
                            onClick = { viewModel.finishAddonPreferencePrompt(preference.selection) },
                        ) {
                            Text(stringResource(MR.strings.action_cancel))
                        }
                    },
                )
            }
            is ReaderViewModel.Dialog.SetPreferredLanguage -> {
                val preference = state.dialog as ReaderViewModel.Dialog.SetPreferredLanguage
                AlertDialog(
                    onDismissRequest = viewModel::closeDialog,
                    title = { Text(stringResource(MR.strings.tsuzuki_reader_preferred_language)) },
                    text = {
                        Text(
                            stringResource(
                                MR.strings.tsuzuki_reader_preferred_language_message,
                                preference.selection.option.language.orEmpty(),
                            ),
                        )
                    },
                    confirmButton = {
                        TextButton(
                            onClick = {
                                contentSelectorViewModel.confirmPreferredLanguage(preference.selection)
                                viewModel.closeDialog()
                            },
                        ) {
                            Text(stringResource(MR.strings.action_ok))
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = viewModel::closeDialog) {
                            Text(stringResource(MR.strings.action_cancel))
                        }
                    },
                )
            }
            null -> {}
        }
    }

    /**
     * Called when the activity is destroyed. Cleans up the viewer, configuration and any view.
     */
    override fun onDestroy() {
        // A configuration change retains ReaderViewModel but destroys this Activity's view tree.
        // Do not leave its old, detached Viewer in the retained state: the replacement Activity
        // needs a fresh Viewer bound to its own container to display the restored page.
        val ownedViewer = viewModel.state.value.viewer
            ?.takeIf { ::binding.isInitialized && it.getView().parent === binding.viewerContainer }
        super.onDestroy()
        ownedViewer?.destroy()
        if (ownedViewer != null && viewModel.state.value.viewer === ownedViewer) {
            viewModel.onViewerLoaded(null)
        }
        config = null
        menuToggleToast?.cancel()
        readingModeToast?.cancel()
    }

    override fun onPause() {
        frameStallMonitor.stop()
        lifecycleScope.launchNonCancellable {
            viewModel.updateHistory()
        }
        super.onPause()
    }

    /**
     * Set menu visibility again on activity resume to apply immersive mode again if needed.
     * Helps with rotations.
     */
    override fun onResume() {
        super.onResume()
        frameStallMonitor.start()
        viewModel.restartReadTimer()
        setMenuVisibility(viewModel.state.value.menuVisible)
    }

    /**
     * Called when the window focus changes. It sets the menu visibility to the last known state
     * to apply immersive mode again if needed.
     */
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            setMenuVisibility(viewModel.state.value.menuVisible)
        }
    }

    override fun onProvideAssistContent(outContent: AssistContent) {
        super.onProvideAssistContent(outContent)
        assistUrl?.let { outContent.webUri = it.toUri() }
    }

    /**
     * Called when the user clicks the back key or the button on the toolbar. The call is
     * delegated to the presenter.
     */
    override fun finish() {
        viewModel.onActivityFinish()
        super.finish()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(
                OVERRIDE_TRANSITION_CLOSE,
                R.anim.shared_axis_x_pop_enter,
                R.anim.shared_axis_x_pop_exit,
            )
        } else {
            @Suppress("DEPRECATION")
            overridePendingTransition(R.anim.shared_axis_x_pop_enter, R.anim.shared_axis_x_pop_exit)
        }
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_N) {
            loadNextChapter()
            return true
        } else if (keyCode == KeyEvent.KEYCODE_P) {
            loadPreviousChapter()
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    /**
     * Dispatches a key event. If the viewer doesn't handle it, call the default implementation.
     */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val handled = viewModel.state.value.viewer?.handleKeyEvent(event) ?: false
        return handled || super.dispatchKeyEvent(event)
    }

    /**
     * Dispatches a generic motion event. If the viewer doesn't handle it, call the default
     * implementation.
     */
    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        val handled = viewModel.state.value.viewer?.handleGenericMotionEvent(event) ?: false
        return handled || super.dispatchGenericMotionEvent(event)
    }

    @Composable
    private fun ContentOverlay(state: ReaderViewModel.State) {
        val flashOnPageChange by readerPreferences.flashOnPageChange.collectAsState()

        val colorOverlayEnabled by readerPreferences.colorFilter.collectAsState()
        val colorOverlay by readerPreferences.colorFilterValue.collectAsState()
        val colorOverlayMode by readerPreferences.colorFilterMode.collectAsState()
        val colorOverlayBlendMode = remember(colorOverlayMode) {
            ReaderPreferences.ColorFilterMode.getOrNull(colorOverlayMode)?.second
        }

        ReaderContentOverlay(
            brightness = state.brightnessOverlayValue,
            color = colorOverlay.takeIf { colorOverlayEnabled },
            colorBlendMode = colorOverlayBlendMode,
            protectionTint = state.sessionPresentation.protection.tintArgb,
        )

        if (flashOnPageChange) {
            DisplayRefreshHost(hostState = displayRefreshHost)
        }
    }

    @Composable
    private fun DefaultSkinChrome(state: ReaderViewModel.State) {
        val cropPaged by readerPreferences.cropBorders.collectAsState()
        val cropWebtoon by readerPreferences.cropBordersWebtoon.collectAsState()
        val keepScreenOn by readerPreferences.keepScreenOn.collectAsState()
        val isPager = ReadingMode.isPagerType(viewModel.getMangaReadingMode())
        val fitAvailable = state.viewer is PagerViewer || state.viewer is WebGpuViewer
        val canonical = state.activeCanonicalChapterId != null
        val activeChapter = state.canonicalChapters.firstOrNull { it.id == state.activeCanonicalChapterId }
        val chapterNumber = readerHeaderChapterNumber(
            canonical = canonical,
            canonicalChapter = activeChapter,
            legacyNumber = state.currentChapter?.chapter?.chapter_number,
        )
        val chapterLabel = when {
            chapterNumber != null -> stringResource(MR.strings.tsuzuki_details_chapter_label, chapterNumber)
            activeChapter != null || (!canonical && state.currentChapter != null) ->
                stringResource(MR.strings.tsuzuki_details_chapter_unnumbered)
            else -> null
        }
        ReaderDefaultSkinChrome(
            visible = state.menuVisible,
            workTitle = if (state.canonicalTitleId != null) {
                state.canonicalTitle?.takeIf { it.id == state.canonicalTitleId }?.displayTitle
            } else {
                state.manga?.title
            },
            chapterLabel = chapterLabel,
            currentPage = state.currentPage,
            totalPages = state.totalPages,
            enabledPrevious = !state.isLoadingAdjacentChapter && if (canonical) {
                state.canonicalCanNavigatePrevious
            } else {
                state.viewerChapters?.prevChapter != null
            },
            enabledNext = !state.isLoadingAdjacentChapter && if (canonical) {
                state.canonicalCanNavigateNext
            } else {
                state.viewerChapters?.nextChapter != null
            },
            chaptersAvailable = canonical,
            sourceAvailable = viewModel.canChangeCanonicalSource(),
            fitAvailable = fitAvailable,
            cropEnabled = if (isPager) cropPaged else cropWebtoon,
            keepScreenOn = keepScreenOn,
            protectionActive = state.sessionPresentation.protection != ReaderVisualProtection.OFF,
            onBack = onBackPressedDispatcher::onBackPressed,
            onTitle = ::openTitleDetails,
            onTool = { tool ->
                when (tool) {
                    ReaderSessionTool.PREVIOUS -> loadPreviousChapter()
                    ReaderSessionTool.NEXT -> loadNextChapter()
                    ReaderSessionTool.KEEP_SCREEN_ON -> readerPreferences.keepScreenOn.set(!keepScreenOn)
                    ReaderSessionTool.SOURCE -> viewModel.openContentSelector()
                    else -> viewModel.openSessionTool(tool)
                }
            },
            onPageIndexChange = {
                isScrollingThroughPages = true
                moveToPageIndex(it)
            },
            onPageIndexChangeFinished = { isScrollingThroughPages = false },
        )
    }

    @Composable
    private fun SessionCard(state: ReaderViewModel.State) {
        if (state.dialog != null) return
        val recovery = state.recovery
        if (recovery != null) {
            ReaderContextCard(
                title = stringResource(MR.strings.tsuzuki_reader_source),
                onDismiss = {
                    if (state.currentChapter == null) finish() else viewModel.dismissSessionCard()
                },
            ) {
                ReaderRecoveryCard(recovery, viewModel::retryReaderRecovery, viewModel::openRecoverySources)
            }
            return
        }
        val tool = state.sessionPresentation.card ?: return
        val cropPaged by readerPreferences.cropBorders.collectAsState()
        val cropWebtoon by readerPreferences.cropBordersWebtoon.collectAsState()
        val customBrightness by readerPreferences.customBrightness.collectAsState()
        val brightness by readerPreferences.customBrightnessValue.collectAsState()
        val imageScale by readerPreferences.imageScaleType.collectAsState()
        val title = stringResource(
            when (tool) {
                ReaderSessionTool.CHAPTERS -> MR.strings.tsuzuki_reader_chapters
                ReaderSessionTool.BRIGHTNESS -> MR.strings.tsuzuki_reader_brightness
                ReaderSessionTool.FIT -> MR.strings.tsuzuki_reader_fit
                ReaderSessionTool.CROP -> MR.strings.tsuzuki_reader_crop
                ReaderSessionTool.VISUAL_PROTECTION -> MR.strings.tsuzuki_reader_visual_protection
                else -> MR.strings.tsuzuki_reader_source
            },
        )
        ReaderContextCard(title = title, onDismiss = viewModel::dismissSessionCard) {
            when (tool) {
                ReaderSessionTool.CHAPTERS -> ReaderChaptersCard(
                    chapters = state.canonicalChapters,
                    currentChapterId = state.activeCanonicalChapterId,
                    loading = state.isLoadingAdjacentChapter,
                    onSelect = { chapter ->
                        viewModel.dismissSessionCard()
                        lifecycleScope.launch { viewModel.openCanonicalChapter(chapter.id) }
                    },
                )
                ReaderSessionTool.BRIGHTNESS -> ReaderBrightnessCard(
                    customBrightness,
                    brightness,
                    readerPreferences.customBrightness::set,
                    readerPreferences.customBrightnessValue::set,
                )
                ReaderSessionTool.FIT -> {
                    val supported = if (state.viewer is WebGpuViewer) {
                        ReaderPreferences.ImageScaleTypeWebGpuViewer
                    } else {
                        ReaderPreferences.ImageScaleType
                    }
                    ReaderFitCard(
                        options = ReaderPreferences.ImageScaleType.mapIndexedNotNull { index, resource ->
                            (index + 1 to stringResource(resource)).takeIf { resource in supported }
                        },
                        selected = imageScale,
                        onSelect = readerPreferences.imageScaleType::set,
                    )
                }
                ReaderSessionTool.CROP -> ReaderCropCard(
                    enabled = if (ReadingMode.isPagerType(viewModel.getMangaReadingMode())) cropPaged else cropWebtoon,
                    onToggle = { viewModel.toggleCropBorders() },
                )
                ReaderSessionTool.VISUAL_PROTECTION -> ReaderProtectionCard(
                    state.sessionPresentation.protection,
                    viewModel::setVisualProtection,
                )
                else -> Unit
            }
        }
    }

    /**
     * Sets the visibility of the menu according to [visible].
     */
    private fun setMenuVisibility(visible: Boolean) {
        viewModel.showMenus(visible)
        if (visible) {
            windowInsetsController.show(WindowInsetsCompat.Type.systemBars())
        } else if (readerPreferences.fullscreen.get()) {
            windowInsetsController.hide(WindowInsetsCompat.Type.systemBars())
        }
    }

    /**
     * Called from the presenter when a manga is ready. Used to instantiate the appropriate viewer.
     */
    private fun updateViewer() {
        val prevViewer = viewModel.state.value.viewer
        val newViewer = ReadingMode.toViewer(viewModel.getMangaReadingMode(), this)

        if (window.sharedElementEnterTransition is MaterialContainerTransform) {
            // Wait until transition is complete to avoid crash on API 26
            window.sharedElementEnterTransition.doOnEnd {
                setOrientation(viewModel.getMangaOrientation())
            }
        } else {
            setOrientation(viewModel.getMangaOrientation())
        }

        // Destroy previous viewer if there was one
        if (prevViewer != null) {
            prevViewer.destroy()
            binding.viewerContainer.removeAllViews()
        }
        viewModel.onViewerLoaded(newViewer)
        updateViewerInset(readerPreferences.fullscreen.get(), readerPreferences.drawUnderCutout.get())
        binding.viewerContainer.addView(newViewer.getView())

        if (readerPreferences.showReadingMode.get()) {
            showReadingModeToast(viewModel.getMangaReadingMode())
        }

        loadingIndicator = ReaderProgressIndicator(this)
        binding.readerContainer.addView(loadingIndicator)

        startPostponedEnterTransition()
    }

    private fun openTitleDetails() {
        when (
            val route = resolveReaderTitleDetailsRoute(
                canonicalTitleId = viewModel.state.value.canonicalTitleId,
                mangaId = viewModel.manga?.id,
            )
        ) {
            is ReaderTitleDetailsRoute.Canonical -> {
                CanonicalTitleActivity.newIntent(this, route.canonicalTitleId)
                    ?.let(::startActivity)
            }
            is ReaderTitleDetailsRoute.Legacy -> {
                startActivity(
                    Intent(this, MainActivity::class.java).apply {
                        action = tachiyomi.core.common.Constants.SHORTCUT_MANGA
                        putExtra(tachiyomi.core.common.Constants.MANGA_EXTRA, route.mangaId)
                        addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                    },
                )
            }
            ReaderTitleDetailsRoute.Unavailable -> Unit
        }
    }

    private fun openChapterInWebView() {
        val manga = viewModel.manga ?: return
        val source = viewModel.getSource() ?: return
        assistUrl?.let {
            val intent = WebViewActivity.newIntent(this@ReaderActivity, it, source.id, manga.title)
            startActivity(intent)
        }
    }

    private fun openChapterInBrowser() {
        assistUrl?.let {
            openInBrowser(it.toUri(), forceDefaultBrowser = false)
        }
    }

    private fun shareChapter() {
        assistUrl?.let {
            val intent = it.toUri().toShareIntent(this, type = "text/plain")
            startActivity(intent)
        }
    }

    private fun showReadingModeToast(mode: Int) {
        try {
            readingModeToast?.cancel()
            readingModeToast = toast(ReadingMode.fromPreference(mode).stringRes)
        } catch (_: ArrayIndexOutOfBoundsException) {
            logcat(LogPriority.ERROR) { "Unknown reading mode: $mode" }
        }
    }

    /**
     * Called from the presenter whenever a new [viewerChapters] have been set. It delegates the
     * method to the current viewer, but also set the subtitle on the toolbar, and
     * hides or disables the reader prev/next buttons if there's a prev or next chapter
     */
    @SuppressLint("RestrictedApi")
    private fun setChapters(viewerChapters: ViewerChapters) {
        binding.readerContainer.removeView(loadingIndicator)
        viewModel.state.value.viewer?.setChapters(viewerChapters)

        lifecycleScope.launchIO {
            viewModel.getChapterUrl()?.let { url ->
                assistUrl = url
            }
        }
    }

    /**
     * Called from the presenter if the initial load couldn't load the pages of the chapter. In
     * this case the activity is closed and a toast is shown to the user.
     */
    private fun setInitialChapterError(error: Throwable) {
        logcat(LogPriority.ERROR, error)
        finish()
        toast(error.message)
    }

    /**
     * Called from the presenter whenever it's loading the next or previous chapter. It shows or
     * dismisses a non-cancellable dialog to prevent user interaction according to the value of
     * [show]. This is only used when the next/previous buttons on the toolbar are clicked; the
     * other cases are handled with chapter transitions on the viewers and chapter preloading.
     */
    private fun setProgressDialog(show: Boolean) {
        if (show) {
            viewModel.showLoadingDialog()
        } else {
            if (viewModel.state.value.dialog is ReaderViewModel.Dialog.Loading) viewModel.closeDialog()
        }
    }

    /**
     * Moves the viewer to the given page [index]. It does nothing if the viewer is null or the
     * page is not found.
     */
    private fun moveToPageIndex(index: Int) {
        val viewer = viewModel.state.value.viewer ?: return
        val currentChapter = viewModel.state.value.currentChapter ?: return
        val page = currentChapter.pages?.getOrNull(index) ?: return
        viewer.moveToPage(page)
    }

    /**
     * Tells the presenter to load the next chapter and mark it as active. The progress dialog
     * should be automatically shown.
     */
    private fun loadNextChapter() {
        lifecycleScope.launch {
            if (viewModel.loadNextChapter()) moveToPageIndex(0)
        }
    }

    /**
     * Tells the presenter to load the previous chapter and mark it as active. The progress dialog
     * should be automatically shown.
     */
    private fun loadPreviousChapter() {
        lifecycleScope.launch {
            if (viewModel.loadPreviousChapter()) moveToPageIndex(0)
        }
    }

    /**
     * Called from the viewer whenever a [page] is marked as active. It updates the values of the
     * bottom menu and delegates the change to the presenter.
     */
    fun onPageSelected(page: ReaderPage) {
        viewModel.onPageSelected(page)
    }

    /**
     * Called from the viewer whenever a [page] is long clicked. A bottom sheet with a list of
     * actions to perform is shown.
     */
    fun onPageLongTap(page: ReaderPage) {
        viewModel.openPageDialog(page)
    }

    /**
     * Called from the viewer when the given [chapter] should be preloaded. It should be called when
     * the viewer is reaching the beginning or end of a chapter or the transition page is active.
     */
    fun requestPreloadChapter(chapter: ReaderChapter) {
        lifecycleScope.launchIO { viewModel.preload(chapter) }
    }

    /**
     * Called from the viewer to toggle the visibility of the menu. It's implemented on the
     * viewer because each one implements its own touch and key events.
     */
    fun toggleMenu() {
        setMenuVisibility(!viewModel.state.value.menuVisible)
    }

    /**
     * Called from the viewer to show the menu.
     */
    fun showMenu() {
        if (!viewModel.state.value.menuVisible) {
            setMenuVisibility(true)
        }
    }

    /**
     * Called from the viewer to hide the menu.
     */
    fun hideMenu() {
        if (viewModel.state.value.menuVisible) {
            setMenuVisibility(false)
        }
    }

    /**
     * Called from the presenter when a page is ready to be shared. It shows Android's default
     * sharing tool.
     */
    private fun onShareImageResult(uri: Uri, page: ReaderPage) {
        val manga = viewModel.manga ?: return
        val chapter = page.chapter.chapter

        val intent = uri.toShareIntent(
            context = applicationContext,
            message = stringResource(MR.strings.share_page_info, manga.title, chapter.name, page.number),
        )
        startActivity(intent)
    }

    private fun onCopyImageResult(uri: Uri) {
        val clipboardManager = applicationContext.getSystemService<ClipboardManager>() ?: return
        val clipData = ClipData.newUri(applicationContext.contentResolver, "", uri)
        clipboardManager.setPrimaryClip(clipData)
    }

    /**
     * Called from the presenter when a page is saved or fails. It shows a message or logs the
     * event depending on the [result].
     */
    private fun onSaveImageResult(result: ReaderViewModel.SaveImageResult) {
        when (result) {
            is ReaderViewModel.SaveImageResult.Success -> {
                toast(MR.strings.picture_saved)
            }
            is ReaderViewModel.SaveImageResult.Error -> {
                logcat(LogPriority.ERROR, result.error)
            }
        }
    }

    /**
     * Called from the presenter when a page is set as cover or fails. It shows a different message
     * depending on the [result].
     */
    private fun onSetAsCoverResult(result: ReaderViewModel.SetAsCoverResult) {
        toast(
            when (result) {
                Success -> MR.strings.cover_updated
                AddToLibraryFirst -> MR.strings.notification_first_add_to_library
                Error -> MR.strings.notification_cover_update_failed
            },
        )
    }

    /**
     * Forces the user preferred [orientation] on the activity.
     */
    private fun setOrientation(orientation: Int) {
        val newOrientation = ReaderOrientation.fromPreference(orientation)
        if (newOrientation.flag != requestedOrientation) {
            requestedOrientation = newOrientation.flag
        }
    }

    /**
     * Updates viewer inset depending on fullscreen reader preferences.
     */
    private fun updateViewerInset(fullscreen: Boolean, drawUnderCutout: Boolean) {
        if (!::binding.isInitialized) return
        val view = binding.viewerContainer

        view.applyInsetsPadding(ViewCompat.getRootWindowInsets(view), fullscreen, drawUnderCutout)
        ViewCompat.setOnApplyWindowInsetsListener(view) { view, windowInsets ->
            view.applyInsetsPadding(windowInsets, fullscreen, drawUnderCutout)
            windowInsets
        }
    }

    private fun View.applyInsetsPadding(
        windowInsets: WindowInsetsCompat?,
        fullscreen: Boolean,
        drawUnderCutout: Boolean,
    ) {
        val insets = when {
            !fullscreen -> windowInsets?.getInsets(WindowInsetsCompat.Type.systemBars())
            !drawUnderCutout -> windowInsets?.getInsets(WindowInsetsCompat.Type.displayCutout())
            else -> null
        }
            ?: Insets.NONE

        setPadding(insets.left, insets.top, insets.right, insets.bottom)
    }

    /**
     * Class that handles the user preferences of the reader.
     */
    private inner class ReaderConfig {

        private fun getCombinedPaint(grayscale: Boolean, invertedColors: Boolean): Paint {
            return Paint().apply {
                colorFilter = ColorMatrixColorFilter(
                    ColorMatrix().apply {
                        if (grayscale) {
                            setSaturation(0f)
                        }
                        if (invertedColors) {
                            postConcat(
                                ColorMatrix(
                                    floatArrayOf(
                                        -1f, 0f, 0f, 0f, 255f,
                                        0f, -1f, 0f, 0f, 255f,
                                        0f, 0f, -1f, 0f, 255f,
                                        0f, 0f, 0f, 1f, 0f,
                                    ),
                                ),
                            )
                        }
                    },
                )
            }
        }

        /*
         * Initializes the reader subscriptions.
         */
        init {
            readerPreferences.readerTheme.changes()
                .onEach { theme ->
                    binding.readerContainer.setBackgroundColor(baseContext.readerBackgroundColor(theme))
                }
                .launchIn(lifecycleScope)

            readerPreferences.keepScreenOn.changes()
                .onEach(::setKeepScreenOn)
                .launchIn(lifecycleScope)

            readerPreferences.customBrightness.changes()
                .onEach(::setCustomBrightness)
                .launchIn(lifecycleScope)

            combine(
                readerPreferences.grayscale.changes(),
                readerPreferences.invertedColors.changes(),
            ) { grayscale, invertedColors -> grayscale to invertedColors }
                .onEach { (grayscale, invertedColors) ->
                    setLayerPaint(grayscale, invertedColors)
                }
                .launchIn(lifecycleScope)

            combine(
                readerPreferences.fullscreen.changes(),
                readerPreferences.drawUnderCutout.changes(),
            ) { fullscreen, drawUnderCutout -> fullscreen to drawUnderCutout }
                .onEach { (fullscreen, drawUnderCutout) ->
                    updateViewerInset(fullscreen, drawUnderCutout)
                }
                .launchIn(lifecycleScope)
        }

        /**
         * Sets the keep screen on mode according to [enabled].
         */
        private fun setKeepScreenOn(enabled: Boolean) {
            if (enabled) {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            } else {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }

        /**
         * Sets the custom brightness overlay according to [enabled].
         */
        private fun setCustomBrightness(enabled: Boolean) {
            if (enabled) {
                readerPreferences.customBrightnessValue.changes()
                    .sample(0.1.seconds)
                    .onEach(::setCustomBrightnessValue)
                    .launchIn(lifecycleScope)
            } else {
                setCustomBrightnessValue(0)
            }
        }

        /**
         * Sets the brightness of the screen. Range is [-75, 100].
         * From -75 to -1 a semi-transparent black view is overlaid with the minimum brightness.
         * From 1 to 100 it sets that value as brightness.
         * 0 sets system brightness and hides the overlay.
         */
        private fun setCustomBrightnessValue(value: Int) {
            // Calculate and set reader brightness.
            val readerBrightness = when {
                value > 0 -> {
                    value / 100f
                }
                value < 0 -> {
                    0.01f
                }
                else -> WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            }
            window.attributes = window.attributes.apply { screenBrightness = readerBrightness }

            viewModel.setBrightnessOverlayValue(value)
        }
        private fun setLayerPaint(grayscale: Boolean, invertedColors: Boolean) {
            val paint = if (grayscale || invertedColors) getCombinedPaint(grayscale, invertedColors) else null
            binding.viewerContainer.setLayerType(LAYER_TYPE_HARDWARE, paint)
        }
    }
}

internal sealed interface ReaderTitleDetailsRoute {
    data class Canonical(val canonicalTitleId: String) : ReaderTitleDetailsRoute

    data class Legacy(val mangaId: Long) : ReaderTitleDetailsRoute

    data object Unavailable : ReaderTitleDetailsRoute
}

internal fun resolveReaderTitleDetailsRoute(
    canonicalTitleId: String?,
    mangaId: Long?,
): ReaderTitleDetailsRoute =
    canonicalTitleId
        ?.takeIf(String::isNotBlank)
        ?.let { ReaderTitleDetailsRoute.Canonical(it) }
        ?: mangaId
            ?.takeIf { it >= 0L }
            ?.let { ReaderTitleDetailsRoute.Legacy(it) }
        ?: ReaderTitleDetailsRoute.Unavailable
