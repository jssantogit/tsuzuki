package eu.kanade.presentation.tsuzuki

import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

class DefaultSkinF6HContractTest {

    @Test
    fun `Search titles only occupy their actual line count before ratings`() {
        val compact = source("presentation/tsuzuki/search/TsuzukiSearchScreen.kt")
            .substringAfter("internal fun SearchCompactCard(").substringBefore("internal fun SearchCompactArtwork(")
        compact shouldContain "minLines = 1"
        compact shouldContain "maxLines = 2"
        compact shouldNotContain "minLines = 2"
    }

    @Test
    fun `collections avoid a duplicated heading and are translated in Brazilian Portuguese`() {
        val collections = source("presentation/tsuzuki/collections/CollectionsScreen.kt")
            .substringAfter("private fun CollectionsOverview(").substringBefore("private fun CollectionCard(")
        collections shouldNotContain "tsuzuki_collections_overview"
        val admin = resource("pt-rBR/strings_default_skin_collections.xml")
        val settings = resource("pt-rBR/strings_default_skin_settings.xml")
        admin shouldContain "<string name=\"tsuzuki_collections_admin_title\">Coleções</string>"
        settings shouldContain "<string name=\"tsuzuki_collections_settings_title\">Coleções</string>"
        admin shouldNotContain "dados das Collections"
        admin shouldNotContain "Erro em Collections"
    }

    @Test
    fun `discover providers have individual breathing-room cards and compact installation action`() {
        val discover = source("presentation/more/settings/screen/SettingsTsuzukiProvidersDefaultSkinScreen.kt")
            .substringAfter(
                "private fun DiscoverProviderCards(",
            ).substringBefore("private fun DefaultSkinRepositoriesDialog(")
        discover shouldContain "DefaultSkinCard("
        discover shouldContain "verticalArrangement = Arrangement.spacedBy(12.dp)"
        discover shouldContain "minimumHeight = 48.dp"
        discover shouldNotContain "SettingsGroupDivider()"
    }

    @Test
    fun `chapter sort sheet uses selected Default Skin rows instead of stock text buttons`() {
        val details = source("presentation/tsuzuki/detail/CanonicalTitleDetailScreen.kt")
        val loaded = details.substringAfter("private fun LoadedDetails(")
        val sheet = loaded.substringAfter("sheet?.let { current ->").substringBefore("DetailsSheet.JUMP ->")
        loaded.substringBefore("sheet?.let { current ->") shouldContain "val colors = defaultSkinColors()"
        sheet shouldContain "DefaultSkinSheet("
        sheet shouldContain "if (isSelected) colors.surfaceMuted else Color.Transparent"
        sheet shouldContain "selected = isSelected"
        sheet shouldContain "role = Role.RadioButton"
        sheet shouldContain "sort = value"
        sheet shouldContain "sheet = null"
        sheet shouldContain "selectable("
        sheet shouldNotContain "TextButton("
    }

    @Test
    fun `chapter actions overflow adopts the Default Skin palette instead of Material defaults`() {
        val details = source("presentation/tsuzuki/detail/CanonicalTitleDetailScreen.kt")
        val toolbar = details.substringAfter("private fun DetailsToolbar(")
            .substringBefore("private fun ChapterJumpSheet(")
        toolbar shouldContain "val colors = defaultSkinColors()"
        toolbar shouldContain "DefaultSkinContextMenu("
        val menu = source("presentation/tsuzuki/components/DefaultSkinSurfaces.kt")
        menu shouldContain "shape = DefaultSkinShape.Card"
        menu shouldContain "rememberDefaultSkinOverlayTint(colors, ProgressiveBackdropRole.MENU, colors.surfaceMuted)"
        menu shouldContain "colors.surfaceMuted"
        toolbar shouldContain "colors.surface.copy(alpha = 0.94f)"
        toolbar shouldNotContain "MaterialTheme.colorScheme.surface.copy(alpha = 0.94f)"
    }

    @Test
    fun `backup and export use branded surfaces without altering SAF and export operations`() {
        val backup = source("presentation/more/settings/screen/data/CreateBackupScreen.kt")
        backup shouldContain "SettingsCanvas"
        backup shouldContain "SettingsPageHeader"
        backup shouldContain "DefaultSkinPrimaryButton"
        backup shouldContain "BackupCreateJob.isManualJobRunning(context)"
        backup shouldContain "BackupCreator.getFilename()"
        val export = source("presentation/more/settings/screen/SettingsDataScreen.kt")
        val dialog = export.substringAfter("private fun ColumnSelectionDialog(")
        dialog shouldContain "DefaultSkinDialog("
        dialog shouldContain "PreferenceOptionRow("
        dialog shouldContain "enabled = titleSelected"
        dialog shouldContain "DefaultSkinPrimaryButton("
        dialog shouldContain "DefaultSkinSecondaryButton("
        backup shouldContain "PreferenceOptionRow("
        val restore = source("presentation/more/settings/screen/data/RestoreBackupScreen.kt")
        restore shouldContain "SettingsCanvas"
        restore shouldContain "SettingsPageHeader("
        restore shouldContain "PreferenceOptionRow("
        restore shouldContain "enabled = state.canRestore && state.options.canRestore()"
        restore shouldContain "backupFileValidator.validate(uri)"
        restore shouldContain "BackupRestoreJob.start("
        restore shouldContain "SelectionContainer"
        restore shouldNotContain "LazyColumnWithAction("
    }

    @Test
    fun `collection and folder browsing use Default Skin surfaces and semantic navigation`() {
        val browse = source("presentation/tsuzuki/collections/CollectionBrowseScreens.kt")
        browse shouldContain "val colors = defaultSkinColors()"
        browse shouldContain "DefaultSkinSecondaryHeader("
        browse shouldContain "DefaultSkinSecondaryButton("
        browse shouldContain "colors.canvas"
        browse shouldContain "colors.secondary"
        browse shouldContain "colors.foreground"
        browse shouldContain "onBack = navigateUp"
        browse shouldNotContain "MaterialTheme.colorScheme"
        browse shouldNotContain "AppBar("
        browse shouldNotContain "TextButton("
    }

    @Test
    fun `catalog collection shortcut respects the selected locale`() {
        val catalog = source("presentation/tsuzuki/catalog/CatalogScreen.kt")
        catalog shouldContain "stringResource(MR.strings.tsuzuki_collections_admin_title)"
        catalog shouldNotContain "Text(\"Collections\")"
    }

    @Test
    fun `library filters sheet renders a Default Skin surface and drag handle`() {
        val library = source("presentation/tsuzuki/library/CanonicalLibraryScreen.kt")
        val sheet = library.substringAfter("private fun CanonicalLibraryFilterSheet(")
            .substringBefore("private fun FilterSection(")
        sheet shouldContain "DefaultSkinSheet("
        sheet shouldContain "DefaultSkinSheetHeader("
        val shared = source("presentation/tsuzuki/components/DefaultSkinSheet.kt")
        shared shouldContain "shape = DefaultSkinShape.Sheet"
        shared shouldContain "rememberDefaultSkinOverlayTint(colors, ProgressiveBackdropRole.MODAL, colors.surface)"
        shared shouldContain "containerColor = if (useBlur)"
        shared shouldContain "val backdrop = LocalProgressiveBackdrop.current"
        val placedContent = shared.substringAfter("dragHandle = if (useBlur) null else handle,")
        placedContent shouldContain ".defaultSkinFloatingMaterial("
        placedContent shouldContain "DefaultSkinShape.Sheet,"
        placedContent shouldContain "ProgressiveBackdropRole.MODAL,"
        placedContent shouldContain "tintOverride = material"
        placedContent shouldContain ".windowInsetsPadding(BottomSheetDefaults.modalWindowInsets)"
        placedContent shouldContain "content()"
        shared.substringBefore("dragHandle = if (useBlur) null else handle,") shouldNotContain
            ".defaultSkinFloatingMaterial("
        shared shouldContain "scrimColor = Color.Black.copy(alpha = 0.48f)"
        shared shouldContain "tonalElevation = 0.dp"
        shared shouldContain "dragHandle = if (useBlur) null else handle"
        placedContent shouldContain "dismiss {"
        placedContent shouldContain "expand {"
        placedContent shouldContain "collapse {"
        shared shouldContain "DefaultSkinShape.Pill"
    }

    @Test
    fun `detail tabs and failure state resolve Default Skin tokens`() {
        val detail = source("presentation/tsuzuki/detail/CanonicalTitleDetailScreen.kt")
        val modes = detail.substringAfter("private fun DetailsModes(")
            .substringBefore("private fun DetailsToolbar(")
        modes shouldContain "DefaultSkinPanelTabs("
        modes shouldNotContain "MaterialTheme.colorScheme"
        val tabs = source("presentation/tsuzuki/components/DefaultSkinPanelControls.kt")
            .substringAfter("internal fun DefaultSkinPanelTabs(")
            .substringBefore("internal fun DefaultSkinIllustratedChoice(")
        tabs shouldContain "val colors = defaultSkinColors()"
        tabs shouldContain "colors.surfaceMuted"
        tabs shouldContain "colors.surface"
        tabs shouldContain "colors.foreground"
        tabs shouldContain "colors.secondary.copy(alpha = 0.45f)"
        tabs shouldContain "disabledIndices"
        val states = detail.substringAfter("fun CanonicalTitleDetailScreen(")
            .substringBefore("private fun LoadedDetails(")
        states shouldContain "DefaultSkinSecondaryButton("
        states shouldContain "color = colors.accent"
        states shouldNotContain "TextButton("
    }

    @Test
    fun `editorial facts follow Default Skin foreground and secondary roles`() {
        val hero = source("presentation/tsuzuki/detail/CanonicalDetailsHero.kt")
        val editorial = hero.substringAfter("internal fun DetailsEditorial(")
            .substringBefore("private fun editorialFormatLabel(")
        editorial shouldContain "val colors = defaultSkinColors()"
        editorial shouldContain "colors.secondary"
        editorial shouldContain "colors.foreground"
        editorial shouldNotContain "MaterialTheme.colorScheme"
    }

    @Test
    fun `provider repository dialogs use branded surfaces and clearly disabled confirmation`() {
        val providers = source("presentation/more/settings/screen/SettingsTsuzukiProvidersDefaultSkinScreen.kt")
        val remove = providers.substringAfter("repositoryToRemove?.let { repository ->")
            .substringBefore("private fun ProviderTabs(")
        val repositories = providers.substringAfter("private fun DefaultSkinRepositoriesDialog(")
            .substringBefore("private fun DefaultSkinAddRepositoryDialog(")
        val add = providers.substringAfter("private fun DefaultSkinAddRepositoryDialog(")
            .substringBefore("private fun providerLifecycleLabelDefaultSkin(")
        listOf(remove, repositories, add).forEach { dialog ->
            dialog shouldContain "DefaultSkinDialog("
        }
        val shared = source("presentation/tsuzuki/components/DefaultSkinDialog.kt")
        shared shouldContain "shape = DefaultSkinShape.Card"
        shared shouldContain "tonalElevation = 0.dp"
        repositories shouldContain "titleActions = {"
        add shouldContain "trustToken == confirmedTrustToken"
        add shouldContain "if (candidate != null && trustConfirmed && !isResolving) onConfirm(candidate)"
        repositories shouldContain ".verticalScroll(rememberScrollState())"
        add shouldContain ".verticalScroll(rememberScrollState())"
        add shouldContain "enabled = canConfirm"
        add shouldContain "role = Role.Checkbox"
        add shouldContain "onCheckedChange = null"
        add shouldContain "CheckboxDefaults.colors("
    }

    @Test
    fun `collection browse scaffold never falls back to Material background or foreground`() {
        val browse = source("presentation/tsuzuki/collections/CollectionBrowseScreens.kt")
        val scaffold = browse.substringAfter("private fun BrowseScaffold(")
            .substringBefore("private fun CatalogGridItem(")
        scaffold shouldContain "containerColor = colors.canvasContainer"
        scaffold shouldContain "contentColor = colors.foreground"
        val gridCard = browse.substringAfter("private fun CatalogGridItem(")
            .substringBefore("private fun BrowseLoading(")
        gridCard shouldContain "color = colors.foreground"
    }

    private fun source(relative: String): String = Files.readString(
        listOf(
            Path.of("src/main/java/eu/kanade/$relative"),
            Path.of("app/src/main/java/eu/kanade/$relative"),
        ).first(Files::exists),
    )

    private fun resource(relative: String): String = Files.readString(
        listOf(
            Path.of("../i18n/src/commonMain/moko-resources/$relative"),
            Path.of("i18n/src/commonMain/moko-resources/$relative"),
        ).first(Files::exists),
    )
}
