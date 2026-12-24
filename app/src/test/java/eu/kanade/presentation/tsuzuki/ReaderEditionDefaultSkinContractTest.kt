package eu.kanade.presentation.tsuzuki

import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

class ReaderEditionDefaultSkinContractTest {
    @Test
    fun `reader header reserves space for chapter identity and uses a neutral scrubber`() {
        val chrome = source("presentation/reader/ReaderDefaultSkinChrome.kt")
        chrome shouldContain "Modifier.weight(1f, fill = false)"
        chrome shouldContain "overflow = TextOverflow.Ellipsis"
        chrome shouldContain "chapterLabel"
        chrome shouldContain "Canvas(Modifier.fillMaxWidth().height(6.dp))"
        chrome shouldContain "thumbColor = colors.accent"
        chrome shouldContain "rememberSliderState("
        chrome shouldContain "key(pageProgress.total)"
        chrome shouldContain "trackRange = 1f..pageProgress.total.toFloat()"
        chrome shouldContain "it.value = pageProgress.current.toFloat()"
        chrome shouldContain "state = state"
        chrome shouldContain "onPageIndexChange(it.roundToInt() - 1)"
        chrome shouldContain "onValueChangeFinished = onPageIndexChangeFinished"
        chrome shouldNotContain "MaterialTheme.colorScheme"
        chrome shouldNotContain "horizontalScroll("
        chrome shouldContain "readerToolbarTools("
        chrome shouldContain "DefaultSkinContextMenu("
        val moreMenu = chrome.substringAfter("DefaultSkinContextMenu(").substringBefore("tools.secondary.forEach")
        moreMenu shouldContain "compact = false"
        chrome shouldContain "DefaultSkinContextMenuRow("
        chrome shouldContain "customIcon = { ReaderToolIcon(tool) }"
        chrome shouldContain "enabled = isEnabled(tool)"
        chrome shouldContain "selected = isSelected(tool)"
        chrome shouldNotContain "DropdownMenuItem("
        chrome shouldContain "onTool(tool)"
        chrome shouldContain "onTool(ReaderSessionTool.CHAPTERS)"
        chrome shouldContain "onTool(previous)"
        chrome shouldContain "onTool(next)"
        val activity = source("tachiyomi/ui/reader/ReaderActivity.kt")
        activity shouldContain "readerHeaderChapterNumber("
        activity shouldContain "?.displayTitle"
        val viewModel = source("tachiyomi/ui/reader/ReaderViewModel.kt")
        viewModel shouldContain "canonicalTitleRepository.getByIdAsFlow(titleId)"
    }

    @Test
    fun `reader page counter has a nested neutral pill without changing scrubber behavior`() {
        val chrome = source("presentation/reader/ReaderDefaultSkinChrome.kt")
        val progress = chrome.substringAfter("if (pageProgress != null && pageProgress.total > 1)")
            .substringBefore("val tools = readerToolbarTools(")
        val bottomChrome = chrome.substringAfter(".align(Alignment.BottomCenter)")
        bottomChrome shouldContain "RoundedCornerShape(24.dp)"
        bottomChrome shouldContain "color = surface"
        progress shouldNotContain "Surface("
        progress shouldContain "pageProgress.current"
        progress shouldContain "pageProgress.total"
        val counter = bottomChrome.substringAfter("onClick = { onTool(previous) }")
            .substringBefore("onClick = { onTool(next) }")
        counter shouldContain "pageProgress?.let"
        counter shouldContain "text = \"\${it.current}/\${it.total}\""
        counter shouldContain "Modifier.defaultSkinValuePill(colors.surface)"
        bottomChrome shouldContain "Modifier.background(colors.surfaceMuted, DefaultSkinShape.Pill)"
        counter shouldNotContain "chapterLabel"
        progress shouldNotContain "defaultSkinValuePill("
        bottomChrome shouldNotContain "chapterLabel"
        val shared = source("presentation/tsuzuki/components/DefaultSkinPrimitives.kt")
            .substringAfter("internal fun Modifier.defaultSkinValuePill(")
            .substringBefore("@Composable")
        shared shouldContain "background(color, DefaultSkinShape.Pill)"
        shared shouldContain ".padding(horizontal = 12.dp, vertical = 6.dp)"
        shared shouldNotContain "clickable("
        counter shouldContain "color = colors.foreground"
        bottomChrome shouldContain "if (pageProgress != null && pageProgress.total > 1)"
        progress shouldContain "onPageIndexChange(it.roundToInt() - 1)"
        progress shouldContain "onValueChangeFinished = onPageIndexChangeFinished"
    }

    @Test
    fun `reader source dialog uses the active Default Skin palette`() {
        val context = source("presentation/reader/ReaderSessionCards.kt")
            .substringAfter("fun ReaderContextCard(")
            .substringBefore("fun ColumnScope.ReaderChaptersCard(")
        context shouldContain "DefaultSkinCardSurface("
        context shouldContain "outlineAlpha = 1f"
        context shouldContain "DefaultSkinSheetHeader(title)"
        context shouldContain "DefaultSkinToolbarAction(onClick = onDismiss)"
        context shouldContain "MaterialSymbols.Rounded.Close"
        val cards = source("presentation/reader/ReaderSessionCards.kt")
        cards shouldContain "DefaultSkinTextField("
        cards shouldContain "resolveReaderChapterJump(chapters, jump)"
        cards shouldContain "MR.strings.tsuzuki_reader_chapter_number_hint"
        cards shouldContain "enabled = !loading && jump.isNotBlank()"
        val chapters = cards.substringAfter("fun ColumnScope.ReaderChaptersCard(")
            .substringBefore("fun ReaderBrightnessCard(")
        chapters shouldContain "heightIn(min = 48.dp)"
        chapters shouldContain ".selectable(selected, enabled = !loading, role = Role.RadioButton)"
        cards shouldContain "SettingsPreferenceSwitchIndicator("
        cards shouldContain "DefaultSkinSingleChoiceOptions("
        cards shouldNotContain "MaterialTheme.colorScheme.primary"
        cards shouldNotContain "OutlinedTextField("
        context shouldNotContain "MaterialTheme.colorScheme.surface"
    }

    @Test
    fun `reader unavailable actions use Default Skin components`() {
        val actions = source("presentation/reader/ReaderSourceCard.kt")
            .substringAfter("private fun UnavailableActions(")
        actions shouldContain "DefaultSkinPrimaryButton("
        actions shouldContain "DefaultSkinSecondaryButton("
        actions shouldNotContain "OutlinedButton("
    }

    @Test
    fun `reader reading source options show attested scanlation groups without inventing them`() {
        val readerSources = source("presentation/reader/ReaderSourceCard.kt")
        val options = readerSources.substringAfter("items(state.options, key = { it.option.key })")
            .substringBefore("private fun ReaderSourceOptionRow(")
        val row = readerSources.substringAfter("private fun ReaderSourceOptionRow(")
            .substringBefore("fun ColumnScope.ReaderBindingCard(")
        options shouldContain "group = option.scanlationGroup"
        options shouldContain "language = option.language?.let"
        row shouldContain "group?.trim()?.takeIf(String::isNotBlank)"
        row shouldContain "MR.strings.tsuzuki_reader_scanlation_group"
        row shouldContain ".heightIn(min = 48.dp)"
        row shouldContain "selected = active"
        readerSources shouldContain "it.isNotBlank() && !activeSourceListed"
        // This is the Reader's chapter-source list, NOT the work/edition candidate picker.
        readerSources shouldNotContain "ProviderWorkCandidate"
    }

    @Test
    fun `MangaAll chapter source choices appear in Reader Sources and use exact page preparation`() {
        val sources = source("presentation/reader/ReaderSourceCard.kt")
        sources shouldContain "items("
        sources shouldContain "readerReleaseGroups(providerOptions)"
        sources shouldContain "first.contentSourceId"
        sources.replace(Regex("\\s+"), " ") shouldContain
            "itemsIndexed(releases, key = { _, option -> option.readerSourceKey })"
        sources shouldContain "enabled = !selectionInProgress && first.accessBlockReason == null"
        sources shouldContain "onSelectProvider(first)"
        sources shouldContain "option.scanlationGroup?.trim()?.takeIf(String::isNotBlank)"
        sources shouldContain "enabled = !selectionInProgress && option.accessBlockReason == null"
        sources shouldContain "onSelectProvider(option)"
        sources shouldNotContain "ProviderWorkCandidate"

        val activity = source("tachiyomi/ui/reader/ReaderActivity.kt")
        activity shouldContain "providerOptions = state.providerSourceOptions"
        activity shouldContain "onSelectProvider = viewModel::selectProviderReadingOption"

        val viewModel = source("tachiyomi/ui/reader/ReaderViewModel.kt")
        val selection = viewModel.substringAfter("fun selectProviderReadingOption(")
            .substringBefore("fun selectCanonicalContent(")
        selection shouldContain "resolveProviderChapterReading.preparedContent(option)"
        selection shouldContain "loadCanonicalTarget("
        selection shouldContain "option.accessBlockReason != null"
        selection.replace(Regex("\\s+"), " ") shouldContain
            "mutableState.value.providerSourceOptions.none { " +
                "it.readerSourceKey == option.readerSourceKey && it.accessBlockReason == null }"
        selection shouldContain "option.canonicalChapterId != selector.canonicalChapterId"
        selection shouldNotContain "resolveChapterContent.execute("
    }

    @Test
    fun `reader source choices do not label already filtered options as available`() {
        val sourceCard = source("presentation/reader/ReaderSourceCard.kt")
        sourceCard shouldNotContain "MR.strings.tsuzuki_reader_available_source"
        sourceCard shouldContain "MR.strings.tsuzuki_reader_current_source"
        sourceCard shouldContain "it.readerSourceKey == activeProviderSourceKey"
        sourceCard shouldContain "it.option.key == activeOptionKey"
        sourceCard shouldContain "readerProviderSourceName(option.contentSourceId)"
        sourceCard shouldContain "readerLanguageLabel(option.facetId, displayLocale)"
        sourceCard shouldContain "option.scanlationGroup?.trim()?.takeIf(String::isNotBlank)"
    }

    @Test
    fun `manual edition picker uses existing skin controls and distinct cards`() {
        val picker = source("presentation/tsuzuki/detail/CanonicalTitleDetailScreen.kt")
            .substringAfter("DetailsSheet.EDITION -> Column(")
            .substringBefore("DetailsSheet.INVENTORY -> Column(")
        picker shouldContain "DefaultSkinTextField("
        picker shouldContain "DefaultSkinShape.Card"
        picker shouldContain ".clip(DefaultSkinShape.Card)"
        picker shouldContain "Modifier.defaultSkinValuePill("
        picker shouldContain "MR.strings.tsuzuki_editorial_skin_inspecting"
        picker shouldContain "MaterialSymbols.Rounded.Check"
        picker shouldContain "role = Role.RadioButton"
        picker shouldContain "onEditionInspect(candidate)"
        picker shouldContain "selectedEdition?.let(onEditionConfirm)"
        picker shouldContain "onEditionSourceSelect(candidate)"
        picker shouldContain "enabled = selectedEdition in editionPicker.candidates"
        picker shouldContain "colors.outline"
        picker shouldContain "colors.accent"
        picker shouldContain "DefaultSkinPrimaryButton("
        picker shouldNotContain "MaterialTheme.colorScheme"
        picker shouldNotContain "candidate.ref.externalWorkId"
    }

    @Test
    fun `reader page actions and mode confirmation use shared controls`() {
        val actions = source("presentation/reader/ReaderPageActionsDialog.kt")
        actions shouldContain "DefaultSkinListSurface {"
        actions shouldContain "DefaultSkinListIconAction("
        actions shouldNotContain "DefaultSkinNavigationRow("
        actions shouldContain "DefaultSkinDialog("
        actions shouldContain "onShare(true)"
        actions shouldContain "onShare(false)"
        actions shouldContain "onSave()"
        actions shouldContain "onSetAsCover()"
        actions shouldNotContain "TextButton("
        val modes = source("presentation/reader/components/ModeSelectionDialog.kt")
        modes shouldContain "DefaultSkinPrimaryButton("
        modes shouldContain "DefaultSkinSecondaryButton("
        modes shouldContain "onClick = onApply"
        modes shouldContain "onUseDefault?.let"
        modes shouldNotContain "FilledTonalButton("
    }

    @Test
    fun `reader settings share choice chips without changing preference callbacks`() {
        listOf("ReadingModePage.kt", "GeneralSettingsPage.kt", "ColorFilterPage.kt").forEach { file ->
            val settings = source("presentation/reader/settings/$file")
            settings shouldContain "DefaultSkinChoiceChip("
            settings shouldNotContain "FilterChip("
            settings shouldNotContain "MaterialTheme.colorScheme.surfaceContainerHighest"
        }
        val modes = source("presentation/reader/settings/ReadingModePage.kt")
        modes shouldContain "viewModel.onChangeReadingMode(it)"
        modes shouldContain "viewModel.onChangeOrientation(it)"
        val general = source("presentation/reader/settings/GeneralSettingsPage.kt")
        general shouldContain "verticalNavigatorModes - mode"
        general shouldContain "verticalNavigatorModes + mode"
        val filters = source("presentation/reader/settings/ColorFilterPage.kt")
        filters shouldContain "getColorValue(it, newRValue, RED_MASK, 16)"
        filters shouldContain "viewModel.preferences.colorFilterMode.set(index)"
    }

    @Test
    fun `reader settings reuse canonical switch and slider widgets`() {
        listOf("ReadingModePage.kt", "GeneralSettingsPage.kt", "ColorFilterPage.kt").forEach { file ->
            val settings = source("presentation/reader/settings/$file")
            settings shouldContain "ReaderSettingsSwitch("
            settings shouldContain "ReaderSettingsSlider("
            settings shouldNotContain "CheckboxItem("
            settings shouldNotContain "SliderItem("
        }
        val controls = source("presentation/reader/settings/ReaderSettingsControls.kt")
        controls shouldContain "SwitchPreferenceWidget("
        controls shouldContain "onCheckedChanged = { pref.toggle() }"
        controls shouldContain "SliderPreferenceWidget("
        controls shouldContain "valueRange = valueRange"
        controls shouldContain "steps = steps"
        controls shouldContain "onValueChange = onChange"
        val filters = source("presentation/reader/settings/ColorFilterPage.kt")
        filters shouldContain "valueRange = -75..100"
        filters shouldContain "valueRange = 0..255"
        filters shouldContain "steps = 0"
    }

    @Test
    fun `reader panel tabs preserve paging and live color preview`() {
        val dialog = source("presentation/reader/settings/ReaderSettingsDialog.kt")
        val controls = source("presentation/tsuzuki/components/DefaultSkinPanelControls.kt")
        dialog shouldContain "AdaptiveSheet("
        dialog shouldContain "DefaultSkinPanelTabs("
        dialog shouldContain "HorizontalPager("
        dialog shouldContain "pagerState.animateScrollToPage(index)"
        dialog shouldContain "window?.setDimAmount(0f)"
        dialog shouldContain "window?.setDimAmount(0.5f)"
        dialog shouldContain "onHideMenus()"
        dialog shouldContain "onShowMenus()"
        dialog shouldContain ".verticalScroll(rememberScrollState())"
        controls shouldContain ".selectableGroup()"
        val tabs = controls.substringAfter("internal fun DefaultSkinPanelTabs(")
            .substringBefore("internal fun DefaultSkinIllustratedChoice(")
        tabs shouldContain ".clip(DefaultSkinShape.Pill)"
        tabs shouldContain ".background(if (colors.isProgressive) colors.surface else colors.surfaceMuted)"
        tabs shouldContain "!selected -> Color.Transparent"
        tabs shouldContain "colors.isProgressive -> colors.surfaceElevated"
        tabs shouldContain "else -> colors.surface"
        tabs shouldContain ".heightIn(min = 48.dp)"
        tabs shouldContain "selectionRole: Role = Role.Tab"
        tabs shouldContain "role = selectionRole"
        tabs shouldContain "selected = selected"
        tabs shouldContain "onClick = { onSelect(index) }"
        dialog shouldNotContain "selectionRole ="
        dialog shouldContain "compact = false"
        controls shouldContain "role = Role.RadioButton"
    }

    @Test
    fun `reader illustrated choices remain staged until apply or default`() {
        listOf("OrientationSelectDialog.kt", "ReadingModeSelectDialog.kt").forEach { file ->
            val dialog = source("presentation/reader/$file")
            dialog shouldContain "DefaultSkinIllustratedChoice("
            dialog shouldContain "selected = mode"
            dialog shouldContain "onApply ="
            dialog shouldContain "onUseDefault ="
            dialog shouldNotContain "IconToggleButton("
        }
    }

    @Test
    fun `tap navigation exposes inversion only within the enabled active choice`() {
        val modes = source("presentation/reader/settings/ReadingModePage.kt")
            .substringAfter("private fun ColumnScope.TapZonesItems(")
            .substringBefore("private fun ColumnScope.WebGpuViewerSettings(")
        val controls = source("presentation/tsuzuki/components/DefaultSkinPanelControls.kt")
            .substringAfter("internal fun DefaultSkinContextualChoice(")
        modes shouldContain "ReaderPreferences.TapZones.forEachIndexed"
        modes shouldContain "selected = selected == index"
        modes shouldContain "onClick = { onSelect(index) }"
        modes shouldContain "selectedContent = if (index != 5)"
        modes shouldContain "onClick = { onSelectInvertMode(it) }"
        controls shouldContain "if (selected && selectedContent != null)"
        controls shouldContain "role = Role.RadioButton"
        controls shouldContain ".animateContentSize()"
        controls shouldContain "content = selectedContent"
    }

    private fun source(relative: String): String = Files.readString(
        listOf(
            Path.of("src/main/java/eu/kanade/$relative"),
            Path.of("app/src/main/java/eu/kanade/$relative"),
        ).first(Files::exists),
    )
}
