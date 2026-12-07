package eu.kanade.presentation.tsuzuki.detail

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.rememberHazeState
import eu.kanade.presentation.theme.ambient.AmbientArtworkScope
import eu.kanade.presentation.theme.ambient.AmbientColorPolicy
import eu.kanade.presentation.theme.ambient.AmbientPalette
import eu.kanade.presentation.theme.ambient.LocalAmbientPalette
import eu.kanade.presentation.theme.ambient.LocalProgressiveBackdrop
import eu.kanade.presentation.theme.ambient.ProgressiveBackdropRole
import eu.kanade.presentation.theme.ambient.fadeChromeEdge
import eu.kanade.presentation.theme.ambient.progressiveBackdrop
import eu.kanade.presentation.theme.ambient.progressiveBackdropSource
import eu.kanade.presentation.theme.ambient.progressiveDetailsCanvas
import eu.kanade.presentation.theme.ambient.progressiveHeroActionTint
import eu.kanade.presentation.tsuzuki.components.DefaultSkinCard
import eu.kanade.presentation.tsuzuki.components.DefaultSkinContextMenu
import eu.kanade.presentation.tsuzuki.components.DefaultSkinContextMenuItem
import eu.kanade.presentation.tsuzuki.components.DefaultSkinListSurface
import eu.kanade.presentation.tsuzuki.components.DefaultSkinPanelTabs
import eu.kanade.presentation.tsuzuki.components.DefaultSkinPrimaryButton
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSecondaryButton
import eu.kanade.presentation.tsuzuki.components.DefaultSkinShape
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSheet
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSheetHeader
import eu.kanade.presentation.tsuzuki.components.DefaultSkinTextField
import eu.kanade.presentation.tsuzuki.components.DefaultSkinToolbarAction
import eu.kanade.presentation.tsuzuki.components.defaultSkinCanvas
import eu.kanade.presentation.tsuzuki.components.defaultSkinColors
import eu.kanade.presentation.tsuzuki.components.defaultSkinValuePill
import eu.kanade.presentation.util.relativeTimeSpanString
import eu.kanade.tachiyomi.ui.tsuzuki.detail.CanonicalChapterDetailItem
import eu.kanade.tachiyomi.ui.tsuzuki.detail.CanonicalTitleScreenState
import eu.kanade.tachiyomi.ui.tsuzuki.detail.InventoryWorkDiscoveryStatus
import eu.kanade.tachiyomi.ui.tsuzuki.detail.NativeInventoryRefreshState
import eu.kanade.tachiyomi.ui.tsuzuki.detail.ProviderEditionPickerState
import kotlinx.coroutines.launch
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.automirroredrounded.ArrowBack
import mihon.icons.materialsymbols.automirroredrounded.Sort
import mihon.icons.materialsymbols.rounded.Check
import mihon.icons.materialsymbols.rounded.Download
import mihon.icons.materialsymbols.rounded.Folder
import mihon.icons.materialsymbols.rounded.Info
import mihon.icons.materialsymbols.rounded.MoreVert
import mihon.icons.materialsymbols.rounded.Refresh
import mihon.icons.materialsymbols.rounded.Search
import tachiyomi.domain.tsuzuki.chapter.inventory.IndependentInventorySnapshot
import tachiyomi.domain.tsuzuki.chapter.inventory.IndependentInventorySourceSnapshot
import tachiyomi.domain.tsuzuki.chapter.inventory.InventoryFetchFailureReason
import tachiyomi.domain.tsuzuki.chapter.inventory.InventoryFetchOutcome
import tachiyomi.domain.tsuzuki.chapter.inventory.InventoryRefreshStop
import tachiyomi.domain.tsuzuki.provider.reading.MangaAllSourceSelectionResult
import tachiyomi.domain.tsuzuki.provider.reading.ProviderEditionCandidate
import tachiyomi.domain.tsuzuki.provider.reading.ProviderEditionConfirmation
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

private enum class DetailsSheet { SORT, JUMP, SOURCES, INVENTORY, EDITION }
private const val FULL_CHAPTER_FIRST_ITEM = 1

@Composable
fun CanonicalTitleDetailScreen(
    state: CanonicalTitleScreenState,
    navigateUp: () -> Unit,
    onAtualizar: () -> Unit,
    onAddToLibrary: () -> Unit,
    onRemoveFromLibrary: () -> Unit,
    onReadTitle: () -> Unit,
    onOpenChapter: (String) -> Unit,
    onBaixarChapter: (String) -> Unit,
    onOpenProvidersSettings: () -> Unit,
    onImportEpub: () -> Unit = {},
    onReviewCandidates: (IndependentInventorySourceSnapshot) -> Unit = {},
    inventoryRefresh: NativeInventoryRefreshState,
    editionPicker: ProviderEditionPickerState = ProviderEditionPickerState(),
    onChooseEdition: () -> Unit = {},
    onEditionSearch: (String) -> Unit = {},
    onEditionConfirm: (ProviderEditionCandidate) -> Unit = {},
    onEditionInspect: (ProviderEditionCandidate) -> Unit = {},
    onEditionSourceSelect: (ProviderEditionCandidate) -> Unit = {},
    onEditionDismiss: () -> Unit = {},
    onChapterSortMeasured: (Long, Int) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
) {
    val artworkKey = (state as? CanonicalTitleScreenState.Loaded)?.title?.id
    AmbientArtworkScope(artworkKey ?: "details-empty", isolated = true, onlyArtworkKey = artworkKey) {
        val colors = defaultSkinColors()
        val background = colors.canvas
        val backdrop = if (colors.isProgressive) rememberHazeState() else null
        CompositionLocalProvider(LocalProgressiveBackdrop provides backdrop) {
            Box(
                modifier
                    .fillMaxSize()
                    .then(
                        if (colors.isProgressive && state is CanonicalTitleScreenState.Loaded) {
                            Modifier
                        } else {
                            Modifier.defaultSkinCanvas(colors)
                        },
                    )
                    .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                    .navigationBarsPadding(),
            ) {
                when (state) {
                    CanonicalTitleScreenState.Loading -> {
                        CircularProgressIndicator(modifier = Modifier.align(Alignment.Center), color = colors.accent)
                        DetailsToolbar(navigateUp, onAtualizar, onOpenProvidersSettings)
                    }
                    is CanonicalTitleScreenState.Error -> {
                        Column(
                            Modifier.fillMaxSize().padding(24.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.Center,
                        ) {
                            Text(
                                stringResource(MR.strings.tsuzuki_details_load_error),
                                style = MaterialTheme.typography.titleLarge,
                                color = colors.foreground,
                            )
                            DefaultSkinSecondaryButton(
                                text = stringResource(MR.strings.action_retry),
                                onClick = onAtualizar,
                            )
                        }
                        DetailsToolbar(navigateUp, onAtualizar, onOpenProvidersSettings)
                    }
                    is CanonicalTitleScreenState.Loaded -> LoadedDetails(
                        state, background, navigateUp, onAtualizar, onAddToLibrary, onRemoveFromLibrary,
                        onReadTitle, onOpenChapter, onBaixarChapter, onOpenProvidersSettings,
                        onImportEpub, onReviewCandidates, inventoryRefresh,
                        editionPicker, onChooseEdition, onEditionSearch, onEditionConfirm,
                        onEditionInspect, onEditionSourceSelect,
                        onEditionDismiss,
                        onChapterSortMeasured,
                    )
                }
            }
        }
    }
}

@Composable
private fun LoadedDetails(
    state: CanonicalTitleScreenState.Loaded,
    background: Color,
    navigateUp: () -> Unit,
    onRefresh: () -> Unit,
    onAddToLibrary: () -> Unit,
    onRemoveFromLibrary: () -> Unit,
    onReadTitle: () -> Unit,
    onOpenChapter: (String) -> Unit,
    onDownload: (String) -> Unit,
    onProviders: () -> Unit,
    onImportEpub: () -> Unit,
    onReviewCandidates: (IndependentInventorySourceSnapshot) -> Unit,
    inventoryRefresh: NativeInventoryRefreshState,
    editionPicker: ProviderEditionPickerState,
    onChooseEdition: () -> Unit,
    onEditionSearch: (String) -> Unit,
    onEditionConfirm: (ProviderEditionCandidate) -> Unit,
    onEditionInspect: (ProviderEditionCandidate) -> Unit,
    onEditionSourceSelect: (ProviderEditionCandidate) -> Unit,
    onEditionDismiss: () -> Unit,
    onChapterSortMeasured: (Long, Int) -> Unit,
) {
    val colors = defaultSkinColors()
    var requestedMode by rememberSaveable(state.title.id) { mutableStateOf(CanonicalDetailsLowerMode.COMPACT) }
    val hasChapters = state.hasReadableChapters
    val hasEditorial = state.hasRenderableEditorialDetails()
    val mode = availableDetailsMode(requestedMode, hasChapters, hasEditorial)
    LaunchedEffect(mode, state.isRefreshing) {
        // Do not persist a temporary fallback while progressive results are still arriving.
        if (!state.isRefreshing && mode != null) requestedMode = mode
    }
    var sort by rememberSaveable(state.title.id) { mutableStateOf(CanonicalChapterSort.ORIGINAL) }
    var sheet by remember { mutableStateOf<DetailsSheet?>(null) }
    var editionQuery by remember(state.title.id) { mutableStateOf(state.title.displayTitle) }
    var selectedEdition by remember(state.title.id) { mutableStateOf<ProviderEditionCandidate?>(null) }
    LaunchedEffect(editionPicker.open) {
        if (editionPicker.open) {
            editionQuery = editionPicker.query
            sheet = DetailsSheet.EDITION
        } else if (sheet == DetailsSheet.EDITION) {
            sheet = null
            selectedEdition = null
        }
    }
    val (chapters, sortDurationMs) = remember(state.chapters, sort) {
        val started = System.nanoTime()
        val sorted = sortDetailChapters(state.chapters, sort)
        sorted to ((System.nanoTime() - started) / 1_000_000L).coerceAtLeast(0)
    }
    LaunchedEffect(chapters, sort) {
        if (sortDurationMs >= 16L) onChapterSortMeasured(sortDurationMs, chapters.size)
    }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    var heroVisualHeight by remember(state.title.id) { mutableIntStateOf(0) }
    val toolbarOffset = WindowInsets.statusBars.getTop(density) + with(density) { 56.dp.roundToPx() }
    val atmosphereFraction = if (colors.isProgressive && colors.isAmoledDark) {
        AmbientColorPolicy.detailsAtmosphereFraction(
            listState.firstVisibleItemIndex,
            listState.firstVisibleItemScrollOffset,
            listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "hero" }?.size ?: heroVisualHeight,
            mode == CanonicalDetailsLowerMode.FULL,
        )
    } else {
        0f
    }
    val moveMode: (CanonicalDetailsLowerAction) -> Unit = { action ->
        val target = when (action) {
            CanonicalDetailsLowerAction.BACK -> {
                if (detailsBackRestoresPanel(mode, hasChapters)) CanonicalDetailsLowerMode.COMPACT else null
            }
            CanonicalDetailsLowerAction.VIEW_ALL -> if (hasChapters) CanonicalDetailsLowerMode.FULL else mode
            CanonicalDetailsLowerAction.CHAPTERS -> if (hasChapters) CanonicalDetailsLowerMode.COMPACT else mode
            CanonicalDetailsLowerAction.EDITORIAL -> if (hasEditorial) CanonicalDetailsLowerMode.EDITORIAL else mode
        }
        if (target == null) {
            if (action == CanonicalDetailsLowerAction.BACK) navigateUp()
        } else if (target != mode) {
            requestedMode = target
            scope.launch {
                listState.scrollToItem(
                    if (target == CanonicalDetailsLowerMode.FULL) 0 else 1,
                    if (target == CanonicalDetailsLowerMode.FULL) 0 else -toolbarOffset,
                )
            }
        }
    }
    BackHandler(enabled = detailsBackRestoresPanel(mode, hasChapters)) {
        moveMode(CanonicalDetailsLowerAction.BACK)
    }
    Box(Modifier.fillMaxSize()) {
        LazyColumn(
            modifier = Modifier.then(if (colors.isProgressive) Modifier.fillMaxSize() else Modifier)
                .progressiveBackdropSource(colors, LocalProgressiveBackdrop.current)
                .then(if (colors.isProgressive) Modifier.progressiveDetailsCanvas(colors) else Modifier),
            state = listState,
            contentPadding = if (mode == CanonicalDetailsLowerMode.FULL) {
                PaddingValues(top = with(density) { toolbarOffset.toDp() }, bottom = 24.dp)
            } else {
                PaddingValues(bottom = if (mode == null) 0.dp else 24.dp)
            },
        ) {
            if (mode != CanonicalDetailsLowerMode.FULL) {
                item(key = "hero") {
                    CanonicalDetailsHero(
                        state,
                        background,
                        onReadTitle,
                        onAddToLibrary,
                        onRemoveFromLibrary,
                        onRefresh,
                        onVisualHeightChanged = { heroVisualHeight = it },
                    )
                }
                item(key = "modes") {
                    DetailsModes(
                        mode = mode,
                        onAction = moveMode,
                        refreshing = state.isRefreshing,
                        hasChapters = hasChapters,
                        hasEditorial = hasEditorial,
                    )
                }
            }
            when (mode) {
                null -> Unit
                CanonicalDetailsLowerMode.COMPACT -> {
                    item(key = "context") {
                        ContextualChapterRail(
                            state,
                            onOpenChapter,
                            onAll = { moveMode(CanonicalDetailsLowerAction.VIEW_ALL) },
                        )
                    }
                }
                CanonicalDetailsLowerMode.EDITORIAL -> item(key = "editorial") { DetailsEditorial(state) }
                CanonicalDetailsLowerMode.FULL -> {
                    item(key = "full-header") {
                        Row(
                            Modifier.fillMaxWidth().padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                stringResource(MR.strings.tsuzuki_details_all_chapters),
                                Modifier.weight(1f),
                                style = MaterialTheme.typography.titleLarge,
                            )
                            DefaultSkinToolbarAction(onClick = { sheet = DetailsSheet.SORT }) {
                                Icon(
                                    MaterialSymbols.AutoMirroredRounded.Sort,
                                    stringResource(MR.strings.tsuzuki_details_sort),
                                )
                            }
                            DefaultSkinToolbarAction(onClick = { sheet = DetailsSheet.JUMP }) {
                                Icon(MaterialSymbols.Rounded.Search, stringResource(MR.strings.tsuzuki_details_jump))
                            }
                        }
                    }
                    itemsIndexed(chapters, key = { _, item -> item.chapter.id }) { index, item ->
                        DetailsChapterRow(
                            item,
                            state.activeChapterId == item.chapter.id,
                            state.downloadInProgressChapterId == item.chapter.id,
                            onOpenChapter,
                            onDownload,
                            modifier = Modifier.padding(horizontal = 16.dp),
                            first = index == 0,
                            last = index == chapters.lastIndex,
                        )
                    }
                }
            }
        }
        DetailsToolbar(
            onBack = { moveMode(CanonicalDetailsLowerAction.BACK) },
            onRefresh = onRefresh,
            onProviders = onProviders,
            onImportEpub = onImportEpub,
            atmosphereFraction = atmosphereFraction,
            background = if (mode == CanonicalDetailsLowerMode.FULL) {
                if (colors.isProgressive) colors.surfaceOverlay else background
            } else {
                (if (colors.isProgressive) colors.surfaceOverlay else background).copy(
                    alpha = detailsToolbarFraction(
                        heroVisualHeight,
                        toolbarOffset,
                        listState.firstVisibleItemIndex,
                        listState.firstVisibleItemScrollOffset,
                    ),
                )
            },
            onSources = if (state.metadataSources.isNotEmpty()) ({ sheet = DetailsSheet.SOURCES }) else null,
            onInventory = { sheet = DetailsSheet.INVENTORY },
            onChooseEdition = onChooseEdition,
        )
    }
    sheet?.let { current ->
        DefaultSkinSheet(
            onDismissRequest = {
                if (current == DetailsSheet.EDITION) onEditionDismiss()
                sheet = null
            },
        ) {
            when (current) {
                DetailsSheet.SORT -> Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    DefaultSkinSheetHeader(stringResource(MR.strings.tsuzuki_details_sort))
                    CanonicalChapterSort.entries.forEach { value ->
                        val isSelected = sort == value
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(
                                    if (isSelected) colors.surfaceMuted else Color.Transparent,
                                    DefaultSkinShape.Control,
                                )
                                .selectable(
                                    selected = isSelected,
                                    role = Role.RadioButton,
                                    onClick = {
                                        sort = value
                                        sheet = null
                                    },
                                )
                                .heightIn(min = 48.dp)
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                stringResource(
                                    if (value == CanonicalChapterSort.ORIGINAL) {
                                        MR.strings.tsuzuki_details_order_original
                                    } else {
                                        MR.strings.tsuzuki_details_order_reversed
                                    },
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.foreground,
                            )
                            if (isSelected) {
                                Text("✓", color = colors.accent, style = MaterialTheme.typography.titleMedium)
                            }
                        }
                    }
                }
                DetailsSheet.JUMP -> ChapterJumpSheet(chapters) { target ->
                    sheet = null
                    val index = chapters.indexOfFirst { it.chapter.id == target.chapter.id }
                    scope.launch { listState.animateScrollToItem(FULL_CHAPTER_FIRST_ITEM + index, -toolbarOffset) }
                }
                DetailsSheet.EDITION -> Column(
                    modifier = Modifier.fillMaxWidth().heightIn(max = 560.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .verticalScroll(rememberScrollState())
                            .padding(horizontal = 20.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        DefaultSkinSheetHeader(stringResource(MR.strings.tsuzuki_edition_title))
                        Text(
                            stringResource(MR.strings.tsuzuki_edition_description),
                            color = colors.secondary,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        DefaultSkinTextField(
                            value = editionQuery,
                            onValueChange = { editionQuery = it },
                            label = stringResource(MR.strings.tsuzuki_edition_search),
                            modifier = Modifier.fillMaxWidth(),
                        )
                        DefaultSkinSecondaryButton(
                            text = stringResource(MR.strings.tsuzuki_edition_find),
                            onClick = {
                                selectedEdition = null
                                onEditionSearch(editionQuery)
                            },
                            enabled = !editionPicker.searching &&
                                !editionPicker.confirming && editionQuery.isNotBlank(),
                        )
                        if (editionPicker.searching || editionPicker.confirming) {
                            CircularProgressIndicator(color = colors.accent)
                        }
                        if (editionPicker.failed) {
                            Text(stringResource(MR.strings.tsuzuki_edition_error), color = colors.secondary)
                        }
                        if (!editionPicker.searching && editionPicker.candidates.isEmpty()) {
                            Text(stringResource(MR.strings.tsuzuki_edition_none), color = colors.secondary)
                        }
                        editionPicker.candidates.forEach { candidate ->
                            val selected = candidate == selectedEdition
                            Row(
                                Modifier
                                    .fillMaxWidth()
                                    .clip(DefaultSkinShape.Card)
                                    .background(
                                        if (selected) colors.surfaceMuted else colors.surface,
                                        DefaultSkinShape.Card,
                                    )
                                    .border(
                                        1.dp,
                                        if (selected) colors.accent else colors.outline,
                                        DefaultSkinShape.Card,
                                    )
                                    .selectable(
                                        selected = selected,
                                        enabled = !editionPicker.confirming,
                                        role = Role.RadioButton,
                                        onClick = {
                                            selectedEdition = candidate
                                            onEditionInspect(candidate)
                                        },
                                    )
                                    .heightIn(min = 56.dp)
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(
                                    modifier = Modifier.weight(1f),
                                    verticalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Text(
                                        candidate.title,
                                        style = MaterialTheme.typography.bodyLarge,
                                        fontWeight = FontWeight.Medium,
                                        color = colors.foreground,
                                    )
                                    Text(
                                        candidate.providerName,
                                        modifier = Modifier.defaultSkinValuePill(
                                            if (selected) colors.surface else colors.surfaceMuted,
                                        ),
                                        style = MaterialTheme.typography.labelMedium,
                                        color = colors.foreground,
                                    )
                                    editionCandidateMetadata(candidate).forEach { description ->
                                        Text(
                                            description,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = colors.secondary,
                                        )
                                    }
                                    if (selected) {
                                        if (editionPicker.inspectedRef == candidate.ref) {
                                            if (editionPicker.inspecting) {
                                                Text(
                                                    stringResource(MR.strings.tsuzuki_editorial_skin_inspecting),
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = colors.secondary,
                                                )
                                            } else {
                                                editionPicker.inspection?.let { inspection ->
                                                    editionChapterInspectionMetadata(inspection).forEach { detail ->
                                                        Text(
                                                            detail,
                                                            style = MaterialTheme.typography.bodySmall,
                                                            color = colors.secondary,
                                                        )
                                                    }
                                                }
                                            }
                                        }
                                        candidate.url?.let { url ->
                                            Text(
                                                url,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = colors.secondary,
                                                maxLines = 2,
                                            )
                                        }
                                    }
                                }
                                if (selected) {
                                    Icon(
                                        MaterialSymbols.Rounded.Check,
                                        contentDescription = null,
                                        modifier = Modifier.defaultSkinValuePill(colors.surface),
                                        tint = colors.foreground,
                                    )
                                }
                            }
                        }
                        // A MangaAll work can have multiple content sources
                        // and translations while retaining one confirmed edition.
                        // This action persists only an explicit source preference.
                        selectedEdition?.takeIf {
                            it.ref.providerId.value == "app.tsuzuki.mangaall" &&
                                it in editionPicker.candidates
                        }?.let { candidate ->
                            DefaultSkinSecondaryButton(
                                text = stringResource(MR.strings.tsuzuki_mangaall_source_prefer),
                                onClick = { onEditionSourceSelect(candidate) },
                                enabled = !editionPicker.searching && !editionPicker.confirming,
                            )
                        }
                        editionPicker.sourceSelection?.let { result ->
                            Text(
                                text = stringResource(
                                    when (result) {
                                        MangaAllSourceSelectionResult.SELECTED,
                                        MangaAllSourceSelectionResult.ALREADY_SELECTED,
                                        -> MR.strings.tsuzuki_mangaall_source_selected
                                        MangaAllSourceSelectionResult.NOT_ASSOCIATED ->
                                            MR.strings.tsuzuki_mangaall_source_not_associated
                                        MangaAllSourceSelectionResult.BLOCKED ->
                                            MR.strings.tsuzuki_mangaall_source_blocked
                                        MangaAllSourceSelectionResult.UNSUPPORTED ->
                                            MR.strings.tsuzuki_mangaall_source_unsupported
                                        MangaAllSourceSelectionResult.UNAVAILABLE ->
                                            MR.strings.tsuzuki_mangaall_source_unavailable
                                    },
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.secondary,
                            )
                        }
                        editionPicker.confirmation?.let { result ->
                            val message = when (result) {
                                ProviderEditionConfirmation.BLOCKED -> MR.strings.tsuzuki_edition_conflict
                                ProviderEditionConfirmation.STALE -> MR.strings.tsuzuki_edition_stale
                                ProviderEditionConfirmation.UNAVAILABLE -> MR.strings.tsuzuki_edition_unavailable
                                else -> MR.strings.tsuzuki_edition_unavailable
                            }
                            Text(stringResource(message), color = colors.secondary)
                        }
                    }
                    HorizontalDivider(color = colors.outline)
                    DefaultSkinPrimaryButton(
                        text = stringResource(MR.strings.tsuzuki_edition_confirm),
                        onClick = { selectedEdition?.let(onEditionConfirm) },
                        modifier = Modifier.fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp),
                        enabled = selectedEdition in editionPicker.candidates &&
                            !editionPicker.searching && !editionPicker.confirming,
                    )
                }
                DetailsSheet.INVENTORY -> Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 560.dp)
                        .verticalScroll(rememberScrollState())
                        .padding(bottom = 16.dp),
                ) {
                    // Detailed evidence is available on demand, never in the chapter feed.
                    IndependentInventoryInfo(
                        state.independentInventory,
                        inventoryRefresh,
                        onReviewCandidates = { candidate ->
                            sheet = null
                            onReviewCandidates(candidate)
                        },
                    )
                }
                DetailsSheet.SOURCES -> Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    DefaultSkinSheetHeader(stringResource(MR.strings.tsuzuki_details_metadata_sources))
                    DefaultSkinListSurface {
                        state.metadataSources.forEachIndexed { index, source ->
                            if (index > 0) HorizontalDivider(color = colors.outline)
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(14.dp),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(MaterialSymbols.Rounded.Info, null, tint = colors.secondary)
                                Text(
                                    source,
                                    color = colors.foreground,
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun IndependentInventoryInfo(
    snapshot: IndependentInventorySnapshot,
    refresh: NativeInventoryRefreshState,
    onReviewCandidates: (IndependentInventorySourceSnapshot) -> Unit,
) {
    val colors = defaultSkinColors()
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        DefaultSkinSheetHeader(stringResource(MR.strings.tsuzuki_inventory_title))
        Text(
            stringResource(MR.strings.tsuzuki_inventory_offline_note),
            style = MaterialTheme.typography.bodySmall,
            color = colors.secondary,
        )
        Text(
            stringResource(MR.strings.tsuzuki_inventory_auto_note),
            style = MaterialTheme.typography.bodySmall,
            color = colors.secondary,
        )
        if (refresh.refreshing) {
            Text(
                stringResource(MR.strings.tsuzuki_inventory_fetching),
                style = MaterialTheme.typography.bodySmall,
                color = colors.secondary,
            )
        }
        refresh.discoveryStatus.forEach { (producerId, status) ->
            val source = when (producerId) {
                "mangadex" -> "MangaDex"
                "mangaupdates" -> "MangaUpdates"
                else -> producerId
            }
            val label = when (status) {
                InventoryWorkDiscoveryStatus.SEARCHING -> MR.strings.tsuzuki_inventory_discovery_searching
                InventoryWorkDiscoveryStatus.LINKED -> MR.strings.tsuzuki_inventory_discovery_linked
                InventoryWorkDiscoveryStatus.NO_VERIFIED_MATCH -> MR.strings.tsuzuki_inventory_discovery_no_match
                InventoryWorkDiscoveryStatus.FAILED -> MR.strings.tsuzuki_inventory_discovery_failed
                InventoryWorkDiscoveryStatus.REQUIRES_MANGADEX -> MR.strings.tsuzuki_inventory_discovery_requires_md
                InventoryWorkDiscoveryStatus.INTERRUPTED -> MR.strings.tsuzuki_inventory_discovery_interrupted
            }
            Text(
                "$source · ${stringResource(label)}",
                style = MaterialTheme.typography.bodySmall,
                color = colors.secondary,
            )
        }
        refresh.refreshStops.forEach { (producerId, stop) ->
            val source = when (producerId) {
                "mangadex" -> "MangaDex"
                "mangaupdates" -> "MangaUpdates"
                else -> producerId
            }
            val label = when (stop) {
                InventoryRefreshStop.EXHAUSTED -> MR.strings.tsuzuki_inventory_refresh_exhausted
                InventoryRefreshStop.PARTIAL -> MR.strings.tsuzuki_inventory_refresh_partial
                InventoryRefreshStop.FAILED -> MR.strings.tsuzuki_inventory_refresh_failed
                InventoryRefreshStop.NO_VERIFIED_WORK -> MR.strings.tsuzuki_inventory_refresh_unlinked
                InventoryRefreshStop.DISABLED -> MR.strings.tsuzuki_inventory_refresh_disabled
            }
            Text(
                "$source · ${stringResource(MR.strings.tsuzuki_inventory_release_status, stringResource(label))}",
                style = MaterialTheme.typography.bodySmall,
                color = colors.secondary,
            )
            if (stop == InventoryRefreshStop.FAILED) {
                refresh.refreshFailureReasons[producerId]?.let { InventoryFailureReasonText(it) }
            }
        }
        refresh.lastStop?.takeIf { refresh.refreshStops.isEmpty() }?.let { stop ->
            Text(
                stringResource(
                    when (stop) {
                        InventoryRefreshStop.EXHAUSTED -> MR.strings.tsuzuki_inventory_refresh_exhausted
                        InventoryRefreshStop.PARTIAL -> MR.strings.tsuzuki_inventory_refresh_partial
                        InventoryRefreshStop.FAILED -> MR.strings.tsuzuki_inventory_refresh_failed
                        InventoryRefreshStop.NO_VERIFIED_WORK -> MR.strings.tsuzuki_inventory_refresh_unlinked
                        InventoryRefreshStop.DISABLED -> MR.strings.tsuzuki_inventory_refresh_disabled
                    },
                ),
                style = MaterialTheme.typography.bodySmall,
                color = colors.secondary,
            )
        }
        if (refresh.lastStop == InventoryRefreshStop.FAILED && refresh.refreshStops.isEmpty()) {
            refresh.producerId?.let { producerId ->
                refresh.refreshFailureReasons[producerId]?.let { InventoryFailureReasonText(it) }
            }
        }
        if (snapshot.sources.isEmpty()) {
            Text(
                stringResource(MR.strings.tsuzuki_inventory_unknown),
                style = MaterialTheme.typography.bodySmall,
                color = colors.secondary,
            )
            return@Column
        }
        Text(
            stringResource(MR.strings.tsuzuki_inventory_partial),
            style = MaterialTheme.typography.bodySmall,
            color = colors.secondary,
        )
        snapshot.sources.forEach { source ->
            InventorySourceCard(source, onReviewCandidates)
        }
    }
}

@Composable
private fun InventorySourceCard(
    source: IndependentInventorySourceSnapshot,
    onReviewCandidates: (IndependentInventorySourceSnapshot) -> Unit,
) {
    val colors = defaultSkinColors()
    DefaultSkinCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val providerName = when (source.scope.producerId) {
                "mangadex" -> "MangaDex"
                "mangaupdates" -> "MangaUpdates"
                else -> source.scope.producerId
            }
            Text(providerName, style = MaterialTheme.typography.titleMedium, color = colors.foreground)
            val editionKey = source.scope.editionKey?.takeIf(String::isNotBlank)
            Text(
                stringResource(
                    MR.strings.tsuzuki_inventory_scope,
                    source.scope.externalWorkId,
                    editionKey?.let {
                        stringResource(
                            MR.strings.tsuzuki_inventory_edition_scope_value,
                            it,
                            stringResource(
                                if (source.scope.editionIdentityVerified) {
                                    MR.strings.tsuzuki_inventory_edition_verified
                                } else {
                                    MR.strings.tsuzuki_inventory_edition_unverified
                                },
                            ),
                        )
                    } ?: stringResource(MR.strings.tsuzuki_inventory_edition_unrecorded),
                    source.scope.language?.takeIf(String::isNotBlank)
                        ?: stringResource(MR.strings.tsuzuki_inventory_language_unrecorded),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = colors.secondary,
            )
            val latestAttempt = source.latestAttemptOutcomes
                .sortedBy { it.name }
                .map { outcome ->
                    stringResource(
                        when (outcome) {
                            InventoryFetchOutcome.PARTIAL -> MR.strings.tsuzuki_inventory_outcome_partial
                            InventoryFetchOutcome.EXHAUSTED -> MR.strings.tsuzuki_inventory_outcome_exhausted
                            InventoryFetchOutcome.FAILED -> MR.strings.tsuzuki_inventory_outcome_failed
                            InventoryFetchOutcome.NOT_ATTEMPTED -> MR.strings.tsuzuki_inventory_outcome_not_attempted
                        },
                    )
                }
                .ifEmpty {
                    listOf(
                        stringResource(
                            if (source.latestAttemptAt == null) {
                                MR.strings.tsuzuki_inventory_no_attempt
                            } else {
                                MR.strings.tsuzuki_inventory_outcome_unrecorded
                            },
                        ),
                    )
                }
                .joinToString("; ")
            if (source.latestAttemptAt == null && source.latestAttemptOutcomes.isEmpty()) {
                Text(latestAttempt, style = MaterialTheme.typography.bodySmall, color = colors.secondary)
            } else {
                val attemptTime = source.latestAttemptAt?.let { relativeTimeSpanString(it) }
                    ?: stringResource(MR.strings.tsuzuki_inventory_time_unrecorded)
                Text(
                    stringResource(MR.strings.tsuzuki_inventory_latest_attempt, latestAttempt, attemptTime),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.secondary,
                )
            }
            val successfulFetchTime = source.latestSuccessfulFetchAt?.let { relativeTimeSpanString(it) }
            val claimObservationTime = source.latestClaimObservedAt?.let { relativeTimeSpanString(it) }
            Text(
                stringResource(
                    MR.strings.tsuzuki_inventory_success_and_claim_times,
                    successfulFetchTime ?: stringResource(MR.strings.tsuzuki_inventory_no_successful_fetch),
                    claimObservationTime ?: stringResource(MR.strings.tsuzuki_inventory_no_claim_observation),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = colors.secondary,
            )
            if (source.knownIndividualClaims > 0) {
                Text(
                    "${source.knownIndividualClaims} " + stringResource(MR.strings.tsuzuki_inventory_individual),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.secondary,
                )
            }
            if (source.candidateObservations > 0) {
                Text(
                    "${source.candidateObservations} " + stringResource(MR.strings.tsuzuki_inventory_candidates),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.secondary,
                )
            }
            if (source.releaseObservations > 0) {
                Text(
                    "${source.releaseObservations} " + stringResource(MR.strings.tsuzuki_inventory_releases),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.secondary,
                )
            }
            if (source.numberedReleaseCandidateCount > 0) {
                Text(
                    "${source.numberedReleaseCandidateCount} " +
                        stringResource(MR.strings.tsuzuki_inventory_numbered_release_candidates),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.secondary,
                )
                source.numberedReleaseCandidates.forEach { candidate ->
                    Text(
                        stringResource(
                            MR.strings.tsuzuki_inventory_numbered_release_example,
                            candidate.label,
                            candidate.language ?: stringResource(MR.strings.tsuzuki_inventory_language_unrecorded),
                            candidate.releaseCount,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.secondary,
                    )
                }
            } else if (source.releaseObservations == 0 && source.latestSuccessfulFetchAt != null) {
                Text(
                    stringResource(MR.strings.tsuzuki_inventory_empty_release_feed),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.secondary,
                )
            } else if (source.releaseObservations > 0) {
                Text(
                    stringResource(MR.strings.tsuzuki_inventory_no_numbered_release_candidates),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.secondary,
                )
            }
            if (source.knownEditorialLabels.isNotEmpty()) {
                Text(
                    stringResource(MR.strings.tsuzuki_inventory_editorial_examples) + ": " +
                        source.knownEditorialLabels.joinToString(", "),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.secondary,
                )
            }
            if (source.candidateExampleLabels.isNotEmpty()) {
                Text(
                    stringResource(MR.strings.tsuzuki_inventory_candidate_examples) + ": " +
                        source.candidateExampleLabels.joinToString(", "),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.secondary,
                )
            }
            if (
                source.candidateObservations > 0 &&
                !source.scope.editionKey.isNullOrBlank() &&
                !source.scope.language.isNullOrBlank()
            ) {
                DefaultSkinSecondaryButton(
                    text = stringResource(MR.strings.tsuzuki_editorial_skin_review_edition),
                    onClick = { onReviewCandidates(source) },
                )
            }
            if (source.releaseExampleLabels.isNotEmpty()) {
                Text(
                    stringResource(MR.strings.tsuzuki_inventory_release_examples) + ": " +
                        source.releaseExampleLabels.joinToString(", "),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.secondary,
                )
            }
            if (source.declaredTotals.isNotEmpty()) {
                Text(
                    stringResource(MR.strings.tsuzuki_inventory_totals) + ": " +
                        source.declaredTotals.sorted().joinToString(", "),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.secondary,
                )
            }
        }
    }
}

@Composable
private fun InventoryFailureReasonText(reason: InventoryFetchFailureReason) {
    val label = when (reason) {
        InventoryFetchFailureReason.ACCESS_DENIED -> MR.strings.tsuzuki_inventory_error_access
        InventoryFetchFailureReason.RATE_LIMITED -> MR.strings.tsuzuki_inventory_error_rate_limit
        InventoryFetchFailureReason.HTTP_ERROR -> MR.strings.tsuzuki_inventory_error_http
        InventoryFetchFailureReason.RESPONSE_TOO_LARGE -> MR.strings.tsuzuki_inventory_error_size
        InventoryFetchFailureReason.NETWORK_ERROR -> MR.strings.tsuzuki_inventory_error_network
        InventoryFetchFailureReason.INVALID_RESPONSE -> MR.strings.tsuzuki_inventory_error_response
        InventoryFetchFailureReason.UNKNOWN -> MR.strings.tsuzuki_inventory_error_unknown
    }
    Text(
        stringResource(label),
        style = MaterialTheme.typography.bodySmall,
        color = defaultSkinColors().secondary,
    )
}

@Composable
private fun DetailsModes(
    mode: CanonicalDetailsLowerMode?,
    onAction: (CanonicalDetailsLowerAction) -> Unit,
    refreshing: Boolean,
    hasChapters: Boolean,
    hasEditorial: Boolean,
) {
    DefaultSkinPanelTabs(
        labels = listOf(
            stringResource(MR.strings.tsuzuki_details_chapters),
            stringResource(MR.strings.tsuzuki_details_editorial),
        ),
        selectedIndex = when (mode) {
            null -> -1
            CanonicalDetailsLowerMode.EDITORIAL -> 1
            else -> 0
        },
        enabled = hasChapters || hasEditorial,
        disabledIndices = buildSet {
            if (!hasChapters) add(0)
            if (!hasEditorial) add(1)
        },
        refreshing = refreshing,
        onSelect = { index ->
            onAction(if (index == 1) CanonicalDetailsLowerAction.EDITORIAL else CanonicalDetailsLowerAction.CHAPTERS)
        },
    )
}

@Composable
private fun DetailsToolbar(
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onProviders: () -> Unit,
    background: Color = Color.Transparent,
    atmosphereFraction: Float = 0f,
    onSources: (() -> Unit)? = null,
    onInventory: (() -> Unit)? = null,
    onChooseEdition: (() -> Unit)? = null,
    onImportEpub: (() -> Unit)? = null,
) {
    val colors = defaultSkinColors()
    var expanded by remember { mutableStateOf(false) }
    val backdrop = LocalProgressiveBackdrop.current
    val toolbarStrength = if (colors.isProgressive) background.alpha else 0f
    val artworkPalette = LocalAmbientPalette.current
    val atmosphereStops = remember(colors, artworkPalette) {
        AmbientColorPolicy.detailsCanvasStops(colors, artworkPalette)
    }
    val toolbarTint = AmbientColorPolicy.detailsAtmosphereColor(colors.canvas, atmosphereStops, atmosphereFraction)
        .copy(alpha = 0.88f)
    val actionPalette = if (colors.isAmoledDark && atmosphereFraction >= 1f) AmbientPalette() else artworkPalette
    val actionTint = remember(colors, actionPalette) { progressiveHeroActionTint(colors, actionPalette) }
    val actionModifier = if (colors.isProgressive) {
        Modifier.clip(DefaultSkinShape.Action)
            .progressiveBackdrop(
                colors,
                backdrop,
                ProgressiveBackdropRole.ACTION,
                strength = (1f - toolbarStrength).coerceAtLeast(0.42f),
                tintOverride = actionTint,
                paintStrength = 1f,
            )
    } else {
        Modifier.background(colors.surface.copy(alpha = 0.94f), DefaultSkinShape.Action)
    }
    Box(Modifier.fillMaxWidth()) {
        if (colors.isProgressive && toolbarStrength > 0f) {
            Box(
                Modifier.matchParentSize()
                    .fadeChromeEdge()
                    .progressiveBackdrop(
                        colors,
                        backdrop,
                        ProgressiveBackdropRole.TOOLBAR,
                        toolbarStrength,
                        tintOverride = toolbarTint,
                        fadeBottom = true,
                    ),
            )
        }
        Row(
            Modifier.fillMaxWidth()
                .then(if (colors.isProgressive) Modifier else Modifier.background(background))
                .statusBarsPadding().heightIn(min = 56.dp).padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onBack,
                modifier = actionModifier,
            ) {
                Icon(MaterialSymbols.AutoMirroredRounded.ArrowBack, stringResource(MR.strings.tsuzuki_details_back))
            }
            Box {
                IconButton(
                    onClick = {
                        expanded = true
                    },
                    modifier = actionModifier,
                ) {
                    Icon(MaterialSymbols.Rounded.MoreVert, stringResource(MR.strings.tsuzuki_details_actions))
                }
                DefaultSkinContextMenu(
                    expanded = expanded,
                    onDismissRequest = { expanded = false },
                    backdropCanvas = toolbarTint.copy(alpha = 1f),
                ) {
                    DefaultSkinContextMenuItem(
                        title = stringResource(MR.strings.tsuzuki_details_refresh),
                        icon = MaterialSymbols.Rounded.Refresh,
                        onClick = {
                            expanded = false
                            onRefresh()
                        },
                    )
                    DefaultSkinContextMenuItem(
                        title = stringResource(MR.strings.tsuzuki_details_providers),
                        icon = MaterialSymbols.Rounded.Folder,
                        onClick = {
                            expanded = false
                            onProviders()
                        },
                    )
                    onChooseEdition?.let { action ->
                        DefaultSkinContextMenuItem(
                            title = stringResource(MR.strings.tsuzuki_edition_choose),
                            icon = MaterialSymbols.Rounded.Search,
                            onClick = {
                                expanded = false
                                action()
                            },
                        )
                    }
                    onImportEpub?.let { action ->
                        DefaultSkinContextMenuItem(
                            title = stringResource(MR.strings.tsuzuki_epub_import_action),
                            icon = MaterialSymbols.Rounded.Download,
                            onClick = {
                                expanded = false
                                action()
                            },
                        )
                    }
                    if (onSources != null || onInventory != null) {
                        HorizontalDivider(color = colors.outline)
                        Text(
                            stringResource(MR.strings.tsuzuki_editorial_skin_advanced),
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                            style = MaterialTheme.typography.labelMedium,
                            color = colors.secondary,
                        )
                    }
                    onSources?.let { action ->
                        DefaultSkinContextMenuItem(
                            title = stringResource(MR.strings.tsuzuki_details_metadata_sources),
                            icon = MaterialSymbols.Rounded.Info,
                            onClick = {
                                expanded = false
                                action()
                            },
                        )
                    }
                    onInventory?.let { action ->
                        DefaultSkinContextMenuItem(
                            title = stringResource(MR.strings.tsuzuki_inventory_title),
                            icon = MaterialSymbols.Rounded.Folder,
                            onClick = {
                                expanded = false
                                action()
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ChapterJumpSheet(chapters: List<CanonicalChapterDetailItem>, onJump: (CanonicalChapterDetailItem) -> Unit) {
    var input by rememberSaveable { mutableStateOf("") }
    var notFound by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }
    LaunchedEffect(Unit) { focusRequester.requestFocus() }
    Column(Modifier.fillMaxWidth().imePadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        DefaultSkinSheetHeader(stringResource(MR.strings.tsuzuki_details_jump))
        DefaultSkinTextField(
            value = input,
            onValueChange = {
                input = it
                notFound = false
            },
            modifier = Modifier.fillMaxWidth(),
            inputModifier = Modifier.focusRequester(focusRequester),
            label = stringResource(MR.strings.tsuzuki_details_jump_label),
            errorMessage = if (notFound) stringResource(MR.strings.tsuzuki_details_jump_not_found) else null,
        )
        eu.kanade.presentation.tsuzuki.components.DefaultSkinPrimaryButton(
            text = stringResource(MR.strings.tsuzuki_details_jump_go),
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                val chapter = resolveChapterJump(chapters, input)
                if (chapter == null) notFound = true else onJump(chapter)
            },
        )
    }
}

/** Fade only as the visual hero's bottom crosses the toolbar; no pixel-threshold color switch. */
internal fun detailsToolbarFraction(heroHeight: Int, toolbarHeight: Int, itemIndex: Int, scrollOffset: Int): Float {
    if (itemIndex > 0) return 1f
    if (heroHeight <= 0) return 0f
    val transition = toolbarHeight.coerceAtLeast(1)
    return ((scrollOffset - heroHeight + transition * 2).toFloat() / transition).coerceIn(0f, 1f)
}
