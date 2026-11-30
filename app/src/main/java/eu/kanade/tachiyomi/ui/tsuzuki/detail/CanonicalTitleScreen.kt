package eu.kanade.tachiyomi.ui.tsuzuki.detail

import android.app.Activity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.more.settings.screen.SettingsTsuzukiProvidersDefaultSkinScreen
import eu.kanade.presentation.tsuzuki.components.DefaultSkinDialog
import eu.kanade.presentation.tsuzuki.components.DefaultSkinPrimaryButton
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSecondaryButton
import eu.kanade.presentation.tsuzuki.components.DefaultSkinTextAction
import eu.kanade.presentation.tsuzuki.components.defaultSkinColors
import eu.kanade.presentation.tsuzuki.components.defaultSkinValuePill
import eu.kanade.presentation.tsuzuki.content.ContentBindingLinkSheet
import eu.kanade.presentation.tsuzuki.content.ContentOptionSelectorSheet
import eu.kanade.presentation.tsuzuki.detail.CanonicalTitleDetailScreen
import eu.kanade.presentation.tsuzuki.detail.canonicalDetailsProviderLabels
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.tsuzuki.content.ContentBindingLinkScreenModel
import eu.kanade.tachiyomi.ui.tsuzuki.content.ContentBindingLinkState
import eu.kanade.tachiyomi.ui.tsuzuki.content.ContentSelectorScreenModel
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import tachiyomi.domain.tsuzuki.chapter.inventory.PreviewUserAdoptedInventory
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

data class CanonicalTitleScreen(
    val canonicalTitleId: String,
    val openSourceBindingFlow: Boolean = false,
    val finishOnNavigateUp: Boolean = false,
    val openEditionPicker: Boolean = false,
) : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current
        val navigateUp: () -> Unit = {
            if (finishOnNavigateUp) {
                (context as? Activity)?.finish()
            } else {
                navigator.pop()
            }
        }
        BackHandler(
            enabled = finishOnNavigateUp,
            onBack = navigateUp,
        )

        val screenModel = metroViewModel<CanonicalTitleScreenModel>()
        val inventoryModel = metroViewModel<NativeInventoryRefreshScreenModel>()
        val inventoryState by inventoryModel.state.collectAsStateWithLifecycle()
        val adoptionModel = metroViewModel<UserAdoptionReviewScreenModel>()
        val editionModel = metroViewModel<ProviderEditionPickerScreenModel>()
        val editionState by editionModel.state.collectAsStateWithLifecycle()
        val readerLaunchScope = rememberCoroutineScope()
        val adoptionState by adoptionModel.state.collectAsStateWithLifecycle()
        val selectedEpubLauncher = rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument(),
        ) { selectedUri ->
            if (selectedUri != null) {
                adoptionModel.importSelectedEpub(
                    canonicalTitleId = canonicalTitleId,
                    cacheDirectory = context.cacheDir,
                    openStream = { context.contentResolver.openInputStream(selectedUri) },
                )
            }
        }
        var selectedCandidates by remember(canonicalTitleId) { mutableStateOf(setOf<String>()) }
        val contentSelectorViewModel = metroViewModel<ContentSelectorScreenModel>()
        val linkViewModel = metroViewModel<ContentBindingLinkScreenModel>()
        val linkState by linkViewModel.state.collectAsStateWithLifecycle()
        var linkSheetOpen by rememberSaveable(canonicalTitleId) { mutableStateOf(false) }
        var initialLinkFlowOpened by rememberSaveable(canonicalTitleId) { mutableStateOf(false) }
        var initialEditionPickerOpened by rememberSaveable(canonicalTitleId) { mutableStateOf(false) }
        val state by screenModel.state.collectAsStateWithLifecycle()
        val contentSelectorState by contentSelectorViewModel.state.collectAsStateWithLifecycle()
        val loaded = (state as? CanonicalTitleScreenState.Loaded)
            ?.takeIf { it.title.id == canonicalTitleId }
        val downloadSelectionChapterId = loaded?.downloadSelectionChapterId
        val openReader: (String) -> Unit = { chapterId ->
            readerLaunchScope.launch {
                val language = editionModel.requestedLanguageForReader(canonicalTitleId)
                context.startActivity(
                    ReaderActivity.newCanonicalIntent(
                        context,
                        chapterId,
                        preferredLanguage = language,
                    ),
                )
            }
        }
        val openProviders: () -> Unit = { navigator.push(canonicalDetailsProvidersDestination()) }

        LaunchedEffect(canonicalTitleId, openSourceBindingFlow) {
            screenModel.start(canonicalTitleId)
            inventoryModel.start(canonicalTitleId)
            inventoryModel.observeIntegrationChanges(canonicalTitleId)
            // Automatic only after explicit CHAPTER_INVENTORY opt-in; no
            // catalog bootstrap and no release-to-chapter promotion.
            inventoryModel.discoverAndRefreshAutomatically(canonicalTitleId)
            adoptionModel.start(canonicalTitleId)
            editionModel.start(canonicalTitleId)
            if (
                shouldAutoOpenSourceBindingFlow(
                    canonicalTitleId,
                    openSourceBindingFlow,
                    initialLinkFlowOpened,
                )
            ) {
                initialLinkFlowOpened = true
                linkViewModel.start(canonicalTitleId)
                linkSheetOpen = true
            }
        }

        DisposableEffect(canonicalTitleId) {
            onDispose {
                inventoryModel.cancel()
                adoptionModel.dismiss()
                editionModel.dismiss()
            }
        }
        LaunchedEffect(canonicalTitleId, openEditionPicker, loaded?.title?.displayTitle) {
            if (
                shouldAutoOpenProviderEditionPicker(
                    canonicalTitleId = canonicalTitleId,
                    requested = openEditionPicker,
                    alreadyOpened = initialEditionPickerOpened,
                    titleLoaded = loaded != null,
                )
            ) {
                initialEditionPickerOpened = true
                loaded?.let { editionModel.open(canonicalTitleId, it.title.displayTitle) }
            }
        }
        LaunchedEffect(canonicalTitleId, inventoryState.revision) {
            if (inventoryState.revision > 0) screenModel.reloadReconciledChapters()?.join()
        }

        LaunchedEffect(canonicalTitleId, adoptionState.revision) {
            if (adoptionState.revision > 0) screenModel.reloadReconciledChapters()?.join()
        }

        LaunchedEffect(canonicalTitleId, editionState.revision) {
            if (editionState.revision > 0) screenModel.refresh()?.join()
        }

        CanonicalTitleDetailScreen(
            state = state,
            navigateUp = navigateUp,
            onAtualizar = { screenModel.refresh() },
            onAddToLibrary = { screenModel.addToLibrary() },
            onRemoveFromLibrary = { screenModel.removeFromLibrary() },
            onOpenProvidersSettings = openProviders,
            onImportEpub = {
                selectedEpubLauncher.launch(arrayOf("application/epub+zip", "application/octet-stream"))
            },
            onReviewCandidates = { source ->
                adoptionModel.browseCandidates(source.scope)
                selectedCandidates = emptySet()
            },
            inventoryRefresh = inventoryState,
            editionPicker = editionState,
            onChooseEdition = {
                loaded?.let { editionModel.open(canonicalTitleId, it.title.displayTitle) }
            },
            onEditionSearch = editionModel::search,
            onEditionConfirm = editionModel::confirm,
            onEditionInspect = editionModel::inspect,
            onEditionSourceSelect = editionModel::selectMangaAllSource,
            onEditionDismiss = editionModel::dismiss,
            onChapterSortMeasured = screenModel::recordChapterSortDuration,
            onReadTitle = { screenModel.startReading(openReader) },
            onBaixarChapter = { canonicalChapterId ->
                screenModel.requestDownload(canonicalChapterId)
            },
            onOpenChapter = { canonicalChapterId ->
                screenModel.openChapter(canonicalChapterId, openReader)
            },
        )

        if (adoptionState.importingEpub || adoptionState.epubImportFailed || adoptionState.epubImported) {
            DefaultSkinDialog(
                onDismissRequest = { adoptionModel.clearEpubImportResult() },
                title = stringResource(MR.strings.tsuzuki_epub_import_title),
                text = {
                    Column {
                        if (adoptionState.importingEpub) {
                            CircularProgressIndicator()
                            Text(stringResource(MR.strings.tsuzuki_epub_import_in_progress))
                        } else {
                            Text(
                                stringResource(
                                    if (adoptionState.epubImported) {
                                        MR.strings.tsuzuki_epub_import_success
                                    } else {
                                        MR.strings.tsuzuki_epub_import_failed
                                    },
                                ),
                            )
                        }
                    }
                },
                confirmButton = {
                    DefaultSkinPrimaryButton(
                        text = stringResource(MR.strings.action_ok),
                        enabled = !adoptionState.importingEpub,
                        onClick = { adoptionModel.clearEpubImportResult() },
                    )
                },
            )
        }

        adoptionState.candidateScope?.takeIf { it.canonicalTitleId == canonicalTitleId }?.let { scope ->
            val page = adoptionState.candidatePage
            DefaultSkinDialog(
                onDismissRequest = { adoptionModel.dismissCandidates() },
                title = stringResource(MR.strings.tsuzuki_adoption_skin_select),
                bodyForeground = true,
                text = {
                    Column(
                        modifier = Modifier.heightIn(max = 420.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            stringResource(
                                MR.strings.tsuzuki_adoption_skin_edition,
                                scope.editionKey ?: stringResource(MR.strings.tsuzuki_adoption_skin_unspecified),
                                scope.language ?: stringResource(MR.strings.tsuzuki_adoption_skin_unspecified),
                            ),
                        )
                        Text(stringResource(MR.strings.tsuzuki_adoption_skin_candidate_notice))
                        if (adoptionState.loadingCandidates) {
                            CircularProgressIndicator()
                        }
                        if (adoptionState.candidateFailed) {
                            Text(stringResource(MR.strings.tsuzuki_adoption_skin_candidate_error))
                        }
                        if (page != null) {
                            if (page.candidates.isEmpty()) {
                                Text(stringResource(MR.strings.tsuzuki_adoption_skin_empty))
                            }
                            LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 340.dp)) {
                                items(page.candidates, key = { it.sourceRecordId }) { example ->
                                    val checked = example.sourceRecordId in selectedCandidates
                                    val canSelectMore =
                                        selectedCandidates.size < PreviewUserAdoptedInventory.MAX_SELECTION
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Checkbox(
                                            checked = checked,
                                            enabled = !adoptionState.loadingCandidates &&
                                                (checked || canSelectMore),
                                            onCheckedChange = { selected ->
                                                selectedCandidates = if (selected) {
                                                    selectedCandidates + example.sourceRecordId
                                                } else {
                                                    selectedCandidates - example.sourceRecordId
                                                }
                                            },
                                        )
                                        Text(example.label)
                                    }
                                }
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                DefaultSkinTextAction(
                                    text = stringResource(MR.strings.tsuzuki_adoption_skin_previous),
                                    onClick = { adoptionModel.previousCandidatePage() },
                                    enabled = !adoptionState.loadingCandidates && adoptionState.candidatePageIndex > 0,
                                )
                                Text(
                                    stringResource(
                                        MR.strings.tsuzuki_adoption_skin_page,
                                        adoptionState.candidatePageIndex + 1,
                                    ),
                                )
                                DefaultSkinTextAction(
                                    text = stringResource(MR.strings.tsuzuki_adoption_skin_next),
                                    onClick = { adoptionModel.nextCandidatePage() },
                                    enabled = !adoptionState.loadingCandidates && page.nextCursor != null,
                                )
                            }
                        }
                        Text(
                            stringResource(
                                MR.strings.tsuzuki_adoption_skin_count,
                                selectedCandidates.size,
                                PreviewUserAdoptedInventory.MAX_SELECTION,
                            ),
                            modifier = Modifier.defaultSkinValuePill(defaultSkinColors().surfaceMuted),
                            color = defaultSkinColors().foreground,
                        )
                    }
                },
                confirmButton = {
                    DefaultSkinPrimaryButton(
                        text = stringResource(MR.strings.tsuzuki_adoption_skin_preview),
                        onClick = {
                            adoptionModel.dismissCandidates()
                            adoptionModel.preview(scope, selectedCandidates.sorted())
                        },
                        enabled = !adoptionState.loadingCandidates && selectedCandidates.isNotEmpty(),
                    )
                },
                dismissButton = {
                    DefaultSkinSecondaryButton(
                        text = stringResource(MR.strings.tsuzuki_adoption_skin_cancel),
                        onClick = { adoptionModel.dismissCandidates() },
                    )
                },
            )
        }

        adoptionState.plan?.let { ready ->
            var acknowledged by remember(ready.fingerprint) { mutableStateOf(false) }
            DefaultSkinDialog(
                onDismissRequest = { adoptionModel.dismiss() },
                title = stringResource(MR.strings.tsuzuki_adoption_skin_confirm),
                bodyForeground = true,
                text = {
                    Column(
                        modifier = Modifier.heightIn(max = 420.dp)
                            .verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            stringResource(
                                MR.strings.tsuzuki_adoption_skin_work,
                                loaded?.title?.displayTitle ?: canonicalTitleId,
                            ),
                        )
                        Text(
                            stringResource(
                                MR.strings.tsuzuki_adoption_skin_edition,
                                ready.scope.editionKey ?: stringResource(MR.strings.tsuzuki_adoption_skin_unspecified),
                                ready.scope.language ?: stringResource(MR.strings.tsuzuki_adoption_skin_unspecified),
                            ),
                        )
                        Text(
                            stringResource(
                                MR.strings.tsuzuki_adoption_skin_origin,
                                ready.scope.producerId,
                            ),
                        )
                        ready.units.forEach { unit ->
                            Text(
                                stringResource(
                                    MR.strings.tsuzuki_adoption_skin_revision,
                                    unit.label,
                                    unit.provenance.sourceKind.name,
                                    unit.provenance.exactRevision,
                                ),
                            )
                        }
                        Text(
                            stringResource(MR.strings.tsuzuki_adoption_skin_notice),
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = acknowledged,
                                onCheckedChange = { acknowledged = it },
                            )
                            Text(stringResource(MR.strings.tsuzuki_adoption_skin_ack))
                        }
                    }
                },
                confirmButton = {
                    DefaultSkinPrimaryButton(
                        text = stringResource(
                            if (adoptionState.adopting) {
                                MR.strings.tsuzuki_adoption_skin_registering
                            } else {
                                MR.strings.tsuzuki_adoption_skin_adopt
                            },
                        ),
                        onClick = { adoptionModel.confirm(canonicalTitleId) },
                        enabled = acknowledged && !adoptionState.adopting,
                    )
                },
                dismissButton = {
                    DefaultSkinSecondaryButton(
                        text = stringResource(MR.strings.tsuzuki_adoption_skin_cancel),
                        onClick = { adoptionModel.dismiss() },
                        enabled = !adoptionState.adopting,
                    )
                },
            )
        }

        if (adoptionState.failed || adoptionState.blockedReason != null || adoptionState.completed) {
            DefaultSkinDialog(
                onDismissRequest = { adoptionModel.dismiss() },
                title = stringResource(
                    if (adoptionState.completed) {
                        MR.strings.tsuzuki_adoption_skin_success
                    } else {
                        MR.strings.tsuzuki_adoption_skin_failure
                    },
                ),
                text = {
                    Text(
                        if (adoptionState.completed) {
                            stringResource(MR.strings.tsuzuki_adoption_skin_success_body)
                        } else {
                            stringResource(MR.strings.tsuzuki_adoption_skin_failure_body)
                        },
                    )
                },
                confirmButton = {
                    DefaultSkinPrimaryButton(
                        text = stringResource(MR.strings.tsuzuki_adoption_skin_understood),
                        onClick = { adoptionModel.dismiss() },
                    )
                },
            )
        }

        LaunchedEffect(linkViewModel, canonicalTitleId) {
            linkViewModel.bindingUpdates.collect { request ->
                if (request.canonicalTitleId != canonicalTitleId) return@collect
                // A manually linked edition should not re-fetch every existing
                // source inventory before its chapter can be selected.
                if (contentSelectorViewModel.refreshAfterBindings(request).isSuccess) {
                    screenModel.reloadReconciledChapters()?.join()
                }
            }
        }
        if (linkSheetOpen) {
            ContentBindingLinkSheet(
                state = linkState,
                providerLabels = canonicalDetailsProviderLabels(),
                onSelectAddon = linkViewModel::selectAddon,
                onConfirmCandidate = linkViewModel::confirm,
                onSearchMore = linkViewModel::searchMore,
                onBack = linkViewModel::backToAddons,
                onDismiss = {
                    linkSheetOpen = false
                    linkViewModel.close()
                },
            )
        }

        if (downloadSelectionChapterId != null && !linkSheetOpen) {
            LaunchedEffect(canonicalTitleId, downloadSelectionChapterId) {
                contentSelectorViewModel.start(
                    canonicalTitleId = canonicalTitleId,
                    canonicalChapterId = downloadSelectionChapterId,
                )
            }
            ContentOptionSelectorSheet(
                state = contentSelectorState,
                providerLabels = canonicalDetailsProviderLabels(),
                onSelect = { item ->
                    val selection = contentSelectorViewModel.select(item)
                    screenModel.downloadSelectedOption(selection.option)
                },
                onRetry = { contentSelectorViewModel.retry() },
                onFindOrAddSource = { sourceCanonicalTitleId ->
                    contentSelectorViewModel.cancelDiscovery()
                    linkViewModel.start(sourceCanonicalTitleId)
                    linkSheetOpen = true
                },
                onCancelDiscovery = contentSelectorViewModel::cancelDiscovery,
                onOpenAddonsSettings = openProviders,
                onDismissRequest = {
                    contentSelectorViewModel.cancelDiscovery()
                    screenModel.dismissDownloadSelector()
                },
            )
        }
    }
}

internal fun canonicalDetailsProvidersDestination(): Screen = SettingsTsuzukiProvidersDefaultSkinScreen()

internal fun shouldAutoOpenSourceBindingFlow(
    canonicalTitleId: String,
    requested: Boolean,
    alreadyOpened: Boolean,
): Boolean = canonicalTitleId.isNotBlank() && requested && !alreadyOpened

internal fun shouldAutoOpenProviderEditionPicker(
    canonicalTitleId: String,
    requested: Boolean,
    alreadyOpened: Boolean,
    titleLoaded: Boolean,
): Boolean = canonicalTitleId.isNotBlank() && requested && titleLoaded && !alreadyOpened
