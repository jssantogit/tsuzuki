package eu.kanade.presentation.tsuzuki.collections

import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

class DefaultSkinCollectionsAdminContractTest {

    @Test
    fun `list builder uses explicit localized modes and transactional Default Skin controls`() {
        val builder = readAppSource("collections/ListBuilderScreen.kt")
        val advanced = builder.substringAfter("private fun AdvancedListFilters(")
            .substringBefore("private fun AdvancedSection(")
        val lookupControl = builder.substringAfter("private fun RemoteLookupFilterControl(")
            .substringBefore("@OptIn(ExperimentalMaterial3Api::class)")
        val lookupApply = lookupControl.substringAfter("onApply = {")
            .substringBefore("            },")
        val editorTests = readAppTest("CollectionListEditorTest.kt")

        builder shouldContain "internal enum class ListBuilderMode"
        builder shouldContain "ListBuilderMode.CREATE -> MR.strings.tsuzuki_list_builder_create_title"
        builder shouldContain "ListBuilderMode.EDIT -> MR.strings.tsuzuki_list_builder_edit_title"
        builder shouldContain "descriptor?.filters?.filter { it.placement == FilterPlacement.QUICK }"
        builder shouldContain "if (quickFilters.isNotEmpty() && editor.filtersEditable)"
        builder shouldContain "it.placement == FilterPlacement.ADVANCED"
        builder shouldContain "CollectionProviderSwitchPlanner.plan("
        builder shouldContain "if (plan.requiresConfirmation)"
        builder shouldContain "is CollectionProviderSwitchPlan.Blocked"
        builder shouldContain "RemoteLookupSheetState.open(editor, capability)"
        lookupApply shouldContain "val current = transaction?.takeIf(RemoteLookupSheetState::isOpen)"
        lookupApply shouldContain "current.apply(editor, capability, onEditorChange)"
        (
            lookupApply.indexOf("transaction = null") <
                lookupApply.indexOf("current.apply(editor, capability, onEditorChange)")
            ) shouldBe true
        builder shouldContain "onDismiss = { transaction = null }"
        builder shouldContain ".imePadding()"
        builder shouldContain "is QueryField.Custom -> id"
        builder shouldContain "is QueryField.Custom -> field.identifier"
        builder shouldContain "if (providerId.isNotBlank())"
        builder shouldContain ".verticalScroll(rememberScrollState())"
        builder shouldContain "previewState.items.take(PREVIEW_TITLE_LIMIT)"
        builder shouldContain "TsuzukiDefaultSkinCover("
        builder shouldContain "DefaultSkinSortDirectionAction("
        builder shouldContain "private fun BuilderSelectorField("
        builder shouldContain "DefaultSkinSelectorChevron()"
        builder.substringAfter("private fun NumericFilterControl(")
            .substringBefore("if (expanded)") shouldContain "BuilderSelectorField("
        lookupControl shouldContain "BuilderSelectorField("
        builder shouldContain "ascending = option.direction == CollectionSortDirection.ASC"
        val sort = builder.substringAfter("item(key = \"sort\")")
            .substringBefore("if (quickFilters.isNotEmpty()")
        sort shouldContain "if (directions.size > 1)"
        sort shouldContain ".clip(DefaultSkinShape.Pill)"
        sort shouldContain ".background(defaultSkinColors().surfaceMuted)"
        sort shouldContain ".selectableGroup()"
        sort shouldContain "selected = option == selectedSort"
        sort shouldContain "onClick = { onEditorChange(editor.copy(sort = option)) }"
        builder shouldContain "if (directions.size > 1)"
        builder shouldNotContain "MaterialSymbols.AutoMirroredRounded.ArrowRight"
        builder shouldContain "data = item.coverUrl"
        builder shouldNotContain "mockup"
        builder shouldNotContain "DropdownMenu("
        advanced shouldContain "text = it.toCanonicalString()"
        editorTests shouldContain "advanced any query is preserved exactly when visual editor cannot represent it"
        editorTests shouldContain "draft.query shouldBe query"
        builder shouldNotContain "New List"
        builder shouldNotContain "Edit List"
        builder shouldNotContain "Scaffold("
        builder shouldNotContain "AlertDialog("
        builder shouldNotContain "OutlinedTextField("
    }

    @Test
    fun `display cards and remote polarity controls preserve selection semantics`() {
        val builder = readAppSource("collections/ListBuilderScreen.kt")
        val basic = builder.substringAfter("item(key = \"basic\") {")
            .substringBefore("item(key = \"source\")")
        val segment = builder.substringAfter("private fun ListBuilderDisplayCards(")
            .substringBefore("internal data class RemoteLookupSelection(")
        val lookupSheet = builder.substringAfter("private fun RemoteLookupFilterSheet(")
            .substringBefore("private fun <T> BuilderDropdown(")
        val selectionTransition = builder.substringAfter("fun selectValue(")
            .substringBefore("fun clear(): RemoteLookupDraft")
        val booleanFacet = builder.substringAfter("FilterValueSource.BooleanToggle ->")
            .substringBefore("is FilterValueSource.RemoteLookup ->")

        basic shouldContain "ListBuilderDisplayCards("
        basic shouldNotContain "DefaultSkinChoiceChip("
        segment shouldContain "selectable("
        segment shouldContain "Role.RadioButton"
        segment shouldContain "DefaultSkinShape.Pill"
        segment shouldContain "heightIn(min = 48.dp)"
        segment shouldContain ".selectableGroup()"
        segment shouldContain "if (!isSelected) onSelected(value)"
        lookupSheet shouldContain "FilterPolarityButton("
        lookupSheet shouldContain "DefaultSkinChoiceChip("
        lookupSheet shouldContain "state.neutral(value)"
        lookupSheet shouldContain "state.clearDraft()"
        lookupSheet shouldContain "DefaultSkinToolbarAction(onClick = onApply)"
        lookupSheet shouldContain "DefaultSkinSheetHeader(title)"
        lookupSheet shouldContain "val canExclude = capability.multiValueMode == MultiValueMode.INCLUDE_EXCLUDE"
        lookupSheet shouldContain "if (canExclude)"
        lookupSheet shouldContain "active = included"
        lookupSheet shouldContain "active = excluded"
        lookupSheet shouldContain "RemoteLookupValueSelection.NEUTRAL"
        lookupSheet shouldContain "state.selectValue(option.value, selection, capability)"
        lookupSheet shouldNotContain "state.include(option.value, capability)"
        lookupSheet shouldNotContain "state.exclude(option.value, capability)"
        selectionTransition shouldContain "if (selection == currentSelection) return this"
        selectionTransition shouldContain "val cleared = neutral(value)"
        selectionTransition shouldContain "cleared.include(value, capability)"
        selectionTransition shouldContain "cleared.exclude(value, capability)"
        selectionTransition shouldContain "includes = cleared.includes + selected.includes.filter { it.value == value }"
        selectionTransition shouldContain "excludes = cleared.excludes + selected.excludes.filter { it.value == value }"
        builder shouldContain "DefaultSkinChoiceChip(" // Active filters and boolean facets remain chips.
        booleanFacet shouldContain "DefaultSkinChoiceChip("
        builder shouldContain "DefaultSkinTextField("
        val sharedTextField = readAppSource("components/DefaultSkinPrimitives.kt")
            .substringAfter("fun DefaultSkinTextField(")
            .substringBefore("@Composable\nfun DefaultSkinFormField(")
        sharedTextField shouldContain "color = colors.surfaceMuted"
        sharedTextField shouldNotContain "containerColor"
        builder shouldContain "onValueChange = { onStateChange(state.search(it)) }"
        builder shouldContain "current.apply(editor, capability, onEditorChange)"
    }

    @Test
    fun `root composition owns Collections chrome and keeps open edit and reorder owners`() {
        val source = readAppSource("collections/CollectionsScreen.kt")
        val rootUi = source.substringAfter("if (!fullScreenEditorRendered) {")
            .substringBefore("deleteTarget?.let { target ->")

        source shouldContain "CollectionsAdminRootPage("
        source shouldContain "tsuzuki_collections_admin_title"
        source shouldNotContain
            "DefaultSkinSectionLabel(text = stringResource(MR.strings.tsuzuki_collections_overview))"
        source shouldContain "onCreate = if (state is CollectionsScreenState.Ready)"
        source shouldNotContain "CollectionsOverview("
        source shouldContain "CollectionsAdminSurface("
        source shouldContain "CollectionCardAction.OPEN"
        source shouldContain "CollectionCardAction.EDIT"
        source shouldContain "CollectionsAction.ReorderCollections(displayedOrder)"
        source shouldContain "rememberReorderableLazyGridState(gridState)"
        source shouldContain "rememberReorderableLazyListState(lazyListState)"
        source shouldContain "GridCells.Adaptive(minSize = 148.dp)"
        source shouldContain "CollectionsAction.DuplicateCollection(graph.collection.id)"
        source shouldContain "onImportRequest"
        source shouldContain "onExportRequest"
        rootUi shouldNotContain "Scaffold("
        rootUi shouldNotContain "AlertDialog("
        rootUi shouldNotContain "AppBar("
        rootUi shouldNotContain "title = \"\""
    }

    @Test
    fun `editors use the Collections family and preserve persisted and staged action owners`() {
        val source = readAppSource("collections/CollectionEditorScreens.kt")

        val collectionEditor = source.substringAfter("internal fun CollectionEditorScreen(")
            .substringBefore("@Composable\ninternal fun FolderEditorScreen(")
        val folderEditor = source.substringAfter("internal fun FolderEditorScreen(")
            .substringBefore("@Composable\nprivate fun EditorFolderCard")
        val formatOptions = folderEditor.substringAfter(
            "EditorSectionLabel(stringResource(MR.strings.tsuzuki_collection_tile_format))",
        ).substringBefore("item(key = \"lists_header\")")

        collectionEditor shouldNotContain "CollectionArtworkEditor(artwork)"
        collectionEditor shouldNotContain "pinnedOnHome"
        collectionEditor shouldNotContain "tsuzuki_collection_home_position"
        collectionEditor shouldContain "CollectionSettingSwitchPill("
        collectionEditor shouldContain "MR.strings.tsuzuki_collection_home_landscape_mode"
        collectionEditor shouldContain "checked = landscapeMode"
        collectionEditor shouldContain "onCheckedChange = { landscapeMode = it }"
        collectionEditor shouldContain "landscapeMode = landscapeMode"
        folderEditor shouldContain "CollectionArtworkEditor(artwork)"
        folderEditor shouldContain "CollectionSettingSwitchPill("
        folderEditor shouldContain "endLabel = stringResource(MR.strings.tsuzuki_collection_tile_title_hide)"
        formatOptions shouldNotContain "Modifier.weight(1f)"

        source shouldContain "CollectionsAdminEditorPage("
        source shouldContain "CollectionsAdminNameField("
        source shouldContain "MaterialTheme.typography.titleMedium"
        source shouldNotContain "tsuzuki_collections_admin_basic"
        source shouldContain "tsuzuki_collections_admin_folders"
        source shouldContain "tsuzuki_collections_admin_lists"
        source shouldContain "CollectionsAction.CreateCollection("
        source shouldContain "folders = draftFolders.map(DraftFolderEntry::draft)"
        source shouldContain "CollectionsAction.RenameCollection("
        source shouldContain "CollectionsAction.CreateFolder("
        source shouldContain "CollectionsAction.RenameFolder("
        source shouldContain "CollectionsAction.CreateList("
        source shouldContain "CollectionsAction.ReorderFolders("
        source shouldContain "CollectionsAction.ReorderLists("
        source shouldContain "draftLists = draftLists + DraftListEntry("
        source shouldContain "onSubmitDraft?.invoke("
        source shouldContain
            "mode = if (target is FolderListEditorTarget.New) ListBuilderMode.CREATE else ListBuilderMode.EDIT"
        source shouldContain ".weight(1f)"
        val folderCard = source.substringAfter("private fun EditorFolderCard")
            .substringBefore("@Composable\nprivate fun EditorListCard")
        folderCard shouldContain "EditorCompactCard("
        folderCard shouldContain "pluralStringResource("
        folderCard shouldContain "tsuzuki_collections_admin_edit_folder"
        folderCard shouldContain "onClick = onDelete"
        val listCard = source.substringAfter("private fun EditorListCard")
            .substringBefore("@Composable\nprivate fun EditorCompactCard")
        listCard shouldContain "collectionsHeldMenuClickable("
        listCard shouldContain "heightIn(min = 48.dp)"
        listCard shouldContain "HorizontalDivider("
        listCard shouldNotContain "CollectionsAdminSurface("
        listCard shouldNotContain "EditorCompactCard("
        listCard shouldContain "tsuzuki_collections_admin_edit_list"
        listCard shouldContain "onClick = onDuplicate"
        listCard shouldContain "onClick = onDelete"
        val compact = source.substringAfter("private fun EditorCompactCard")
            .substringBefore("@Composable\nprivate fun EditorSectionHeader")
        compact shouldContain "MaterialTheme.typography.titleMedium"
        compact shouldContain "CollectionsAdminReorderHandle(reorderHandleModifier)"
        compact shouldContain "onClick = onEdit"
        compact shouldContain "actions = actions"
        compact shouldContain "leadingIcon"
        compact shouldNotContain "MoreVert"
        compact shouldNotContain "CollectionsAdminOverflowMenu("
        compact shouldNotContain "modifier = reorderHandleModifier"
        folderCard shouldContain "leadingIcon = MaterialSymbols.Rounded.Folder"
        listCard shouldContain "CollectionListIcon"
        compact shouldContain "heightIn(min = 68.dp)"
        source.countOccurrences("Modifier.longPressDraggableHandle(") shouldBe 4
        source shouldNotContain "EditorDragHandle("
        source shouldNotContain "Scaffold("
        source shouldNotContain "AppBar("
        source shouldNotContain "OutlinedTextField("
        source shouldNotContain "Define the folder identity and add catalog Lists to organize what it contains."
    }

    @Test
    fun `home collection tiles use larger editorial geometry and a content sized hero action`() {
        val home = readAppSource("home/TsuzukiHomeScreen.kt")

        home shouldContain "Modifier.widthIn(max = 208.dp)"
        home shouldContain "homeFolderTileWidth(displayFormat, posterWidth)"
        home shouldContain "homeFolderTileAspectRatio(displayFormat)"
        home shouldContain "effectiveHomeFolderTileFormat(folder.tileFormat, landscapeMode)"
        home shouldContain "CollectionTileFormat.WIDE -> 1.77f"
        home shouldContain "CollectionTileFormat.SQUARE -> 1f"
        home shouldContain "CollectionTileFormat.POSTER -> 0.675f"
        home shouldContain "collectionPosterWidth.collectAsState()"
        home shouldNotContain "HOME_FOLDER_TILE_HEIGHT"
        val editor = readAppSource("collections/CollectionEditorScreens.kt")
        editor shouldContain "MR.strings.tsuzuki_collection_show_all_tab"
        editor shouldContain "checked = showAllTab"
        home shouldNotContain "collectionCover"
    }

    @Test
    fun `folder content never repeats its cover above tabs or rows`() {
        val browse = readAppSource("collections/CollectionBrowseScreens.kt")
        val home = readAppSource("home/TsuzukiHomeScreen.kt")
        val models = browse.substringAfter("private fun FolderRowsContent(")
            .substringBefore("private fun BrowseScaffold(")
        models shouldNotContain "FolderArtworkHeader"
        models shouldNotContain "folder_artwork"
        models shouldNotContain "rememberCollectionArtworkFile"
        browse shouldContain "rememberCollectionArtworkFile(folder.coverAssetId)"
        home shouldContain "rememberCollectionArtworkFile(folder.coverAssetId)"
    }

    @Test
    fun `collection home placement is managed outside the collection editor`() {
        val root = readAppSource("collections/CollectionsScreen.kt")
        val editor = readAppSource("collections/CollectionEditorScreens.kt")

        root shouldContain "CollectionsAction.SetCollectionPinnedOnHome("
        root shouldContain "MR.strings.tsuzuki_collection_home_pin"
        root shouldContain "MR.strings.tsuzuki_collection_home_unpin"
        editor shouldNotContain "tsuzuki_collection_home_position"
    }

    @Test
    fun `destructive sheet confirms once and preserves built in hide ownership`() {
        val root = readAppSource("collections/CollectionsScreen.kt")
        val editor = readAppSource("collections/CollectionEditorScreens.kt")
        val confirmation = root.substringAfter("deleteTarget?.let { target ->")

        root shouldContain "CollectionsAction.DeleteCollection(collection.id)"
        editor shouldContain "action = CollectionsAction.DeleteFolder(model.folder.id)"
        editor shouldContain "systemOwned = model.folder.origin == CollectionOrigin.SYSTEM"
        editor shouldContain "action = CollectionsAction.DeleteList(list.id)"
        editor shouldContain "systemOwned = list.origin == CollectionOrigin.SYSTEM"
        root shouldContain "onDelete = { deleteTarget = it }"
        confirmation shouldContain "CollectionsAdminSheet("
        confirmation shouldNotContain "AlertDialog("
        confirmation shouldContain "onAction(target.action)"
        confirmation shouldContain "dismissLabel = stringResource(MR.strings.action_cancel)"
        confirmation shouldContain "onDismiss = { deleteTarget = null }"
        confirmation.countOccurrences("onAction(target.action)") shouldBe 1
    }

    @Test
    fun `root and editor no longer contain legacy hard coded admin copy`() {
        val root = readAppSource("collections/CollectionsScreen.kt")
        val editor = readAppSource("collections/CollectionEditorScreens.kt")
        val oldAdminCopy = listOf(
            "Collections",
            "New Collection",
            "Edit Collection",
            "Collection name",
            "Save changes",
            "Create collection",
            "BASIC",
            "FOLDERS",
            "New Folder",
            "New Subfolder",
            "Edit Folder",
            "Folder name",
            "Create folder",
            "LISTS",
            "Add folder",
            "Add list",
            "No folders yet",
            "Add one now or organize this Collection later.",
            "No Lists yet",
            "Add a catalog query now or configure this folder later.",
            "Define the folder identity and add catalog Lists to organize what it contains.",
            "Edit folder",
            "Folder actions",
            "Edit list",
            "List actions",
            "Drag to reorder",
            "Duplicate",
            "Delete",
            "OK",
            "Import complete",
            "Collections error",
            "Working…",
            "Imported \${transfer.result.collectionIds.size} collection(s), ",
            "Hide built-in item?",
            "Delete item?",
            "This built-in definition will stay hidden on this device.",
            "This uses a tombstone so future sync can preserve the deletion.",
        )

        oldAdminCopy.forEach { copy ->
            val kotlinLiteral = "\"$copy\""
            root shouldNotContain kotlinLiteral
            editor shouldNotContain kotlinLiteral
        }
        // Create/edit mode owns localized presentation and remains independent of display text.
        editor shouldContain
            "mode = if (target is FolderListEditorTarget.New) ListBuilderMode.CREATE else ListBuilderMode.EDIT"
    }

    @Test
    fun `Collections surfaces use Default Skin primitives and localized resources`() {
        val presentation = readAppSource("collections/CollectionsAdminPresentation.kt")
        val base = readResource("base/strings_default_skin_collections.xml")
        val ptBr = readResource("pt-rBR/strings_default_skin_collections.xml")
        val basePlurals = readResource("base/plurals.xml")
        val ptBrPlurals = readResource("pt-rBR/plurals.xml")

        presentation shouldContain "defaultSkinColors()"
        presentation shouldContain "DefaultSkinSecondaryHeader("
        presentation shouldContain "DefaultSkinSectionLabel("
        presentation shouldContain "DefaultSkinTextField("
        presentation shouldContain "DefaultSkinSheet("
        presentation shouldContain ".defaultSkinCanvas(colors)"
        presentation shouldContain ".background(colors.canvasContainer)"
        readAppSource("components/DefaultSkinCompactMenu.kt") shouldContain
            "color = if (colors.isProgressive) Color.Transparent else menuTint"
        readAppSource("components/DefaultSkinCompactMenu.kt") shouldContain "ProgressiveBackdropRole.MENU"
        readAppSource("components/DefaultSkinSheet.kt") shouldContain "scrimColor = Color.Black.copy"
        presentation shouldNotContain "AlertDialog("
        presentation shouldNotContain "MaterialTheme.colorScheme"
        val navigation = readAppSource("components/DefaultSkinNavigationHeader.kt")
        navigation shouldContain "MaterialSymbols.AutoMirroredRounded.ArrowBack"
        presentation.substringAfter("internal fun CollectionsAdminSectionHeader")
            .substringBefore("internal fun CollectionsAdminSurface") shouldContain "heightIn(min = 48.dp)"
        val sharedSurfaces = readAppSource("components/DefaultSkinSurfaces.kt")
        val menu = readAppSource("components/DefaultSkinCompactMenu.kt")
        menu shouldContain "widthIn(min = 144.dp, max = if (compact) 280.dp else 320.dp)"
        menu shouldContain ".width(IntrinsicSize.Max)"
        menu shouldContain "compactOverflowPopupPosition("
        menu shouldContain "Popup("
        menu shouldContain "val menuTint = rememberDefaultSkinOverlayTint("
        menu shouldContain "colors.surfaceOverlay.copy(alpha = 1f)"
        menu shouldContain "tintOverride = menuTint"
        sharedSurfaces shouldContain "progressiveMenuMaterialTint(colors, role, palette, canvasOverride)"
        menu shouldContain "border = if (colors.isAmoledDark && !colors.isProgressive)"
        menu shouldContain "colors.isProgressive -> 8.dp"
        menu shouldContain "colors.isAmoledDark -> 12.dp"
        menu shouldContain "colors.isAmoledDark -> Color.Transparent"
        sharedSurfaces shouldContain "shape = DefaultSkinShape.Card"
        sharedSurfaces shouldNotContain "DropdownMenu("
        presentation shouldContain "DefaultSkinContextMenu("
        presentation shouldContain "DefaultSkinContextMenuItem("
        presentation shouldNotContain "Popup("
        val sheet = presentation.substringAfter("internal fun CollectionsAdminSheet")
        val dismissableActions = sheet.substringAfter("if (dismissLabel != null) {")
            .substringBefore("} else {")
        dismissableActions shouldContain "DefaultSkinSecondaryButton("
        dismissableActions shouldContain "onClick = onDismiss"
        dismissableActions shouldContain "heightIn(min = 48.dp)"
        dismissableActions shouldContain "DefaultSkinPrimaryButton("
        dismissableActions shouldContain "onClick = onConfirm"
        val editorPage = presentation.substringAfter("internal fun CollectionsAdminEditorPage")
            .substringBefore("internal fun CollectionsAdminEditorFooter")
        editorPage shouldContain "content()"
        editorPage shouldContain "CollectionsAdminEditorFooter("
        val footer = presentation.substringAfter("internal fun CollectionsAdminEditorFooter")
            .substringBefore("internal fun CollectionsAdminNameField")
        footer shouldContain "HorizontalDivider(color = colors.outline)"
        footer shouldContain "DefaultSkinPrimaryButton("
        val surface = presentation.substringAfter("internal fun CollectionsAdminSurface")
            .substringBefore("internal fun CollectionsAdminOverflowMenu")
        surface shouldContain "DefaultSkinCardSurface("
        surface shouldContain "collectionsHeldMenuClickable(onClick, menuLabel, actions)"
        presentation shouldContain "DefaultSkinHeldMenuHost {"
        presentation shouldContain "Modifier.collectionsHeldMenuClickable("
        surface shouldContain "outlineAlpha = if (isDragging) 1f else null"
        surface shouldContain "shadowElevation = if (isDragging) 5.dp else 0.dp"
        sharedSurfaces shouldContain "contentColor = colors.foreground"

        listOf(
            "tsuzuki_collections_admin_title",
            "tsuzuki_collections_admin_basic",
            "tsuzuki_collections_admin_collection_name",
            "tsuzuki_collections_admin_folders",
            "tsuzuki_collections_admin_add_folder",
            "tsuzuki_collections_admin_create_collection",
            "tsuzuki_collections_admin_save_changes",
            "tsuzuki_collections_admin_new_subfolder",
            "tsuzuki_collections_admin_add_list",
            "tsuzuki_collections_admin_import_success_message",
            "tsuzuki_collection_home_pin",
            "tsuzuki_collection_home_unpin",
        ).forEach { key ->
            base shouldContain "name=\"$key\""
            ptBr shouldContain "name=\"$key\""
        }

        ptBr shouldContain ">Coleções</string>"
        ptBr shouldContain ">BÁSICO</string>"
        ptBr shouldContain ">Nome da coleção</string>"
        ptBr shouldContain ">PASTAS</string>"
        ptBr shouldContain ">Adicionar pasta</string>"
        ptBr shouldContain ">Criar coleção</string>"
        ptBr shouldContain ">Salvar alterações</string>"
        ptBr shouldContain ">Nova subpasta</string>"
        ptBr shouldContain ">LISTAS</string>"
        ptBr shouldContain ">Adicionar lista</string>"
        ptBr shouldContain ">Fixar na Home</string>"
        ptBr shouldContain ">Desafixar da Home</string>"
        listOf(basePlurals, ptBrPlurals).forEach { plurals ->
            plurals shouldContain "<plurals name=\"tsuzuki_collections_admin_folder_count\">"
            plurals shouldContain "<plurals name=\"tsuzuki_collections_admin_list_count\">"
        }
        basePlurals shouldContain "<item quantity=\"one\">%1\$d folder</item>"
        basePlurals shouldContain "<item quantity=\"other\">%1\$d folders</item>"
        basePlurals shouldContain "<item quantity=\"one\">%1\$d list</item>"
        basePlurals shouldContain "<item quantity=\"other\">%1\$d lists</item>"
        ptBrPlurals shouldContain "<item quantity=\"one\">%1\$d pasta</item>"
        ptBrPlurals shouldContain "<item quantity=\"other\">%1\$d pastas</item>"
        ptBrPlurals shouldContain "<item quantity=\"one\">%1\$d lista</item>"
        ptBrPlurals shouldContain "<item quantity=\"other\">%1\$d listas</item>"
    }

    @Test
    fun `Collections admin name field is single line`() {
        val presentation = readAppSource("collections/CollectionsAdminPresentation.kt")
        val nameField = presentation.substringAfter("internal fun CollectionsAdminNameField")
            .substringBefore("internal fun CollectionsAdminSectionHeader")

        nameField shouldContain "singleLine = true"
        nameField shouldNotContain "singleLine = false"
    }

    private fun readAppSource(relativePath: String): String = readFirst(
        Path.of("src/main/java/eu/kanade/presentation/tsuzuki/$relativePath"),
        Path.of("app/src/main/java/eu/kanade/presentation/tsuzuki/$relativePath"),
    )

    private fun readAppTest(relativePath: String): String = readFirst(
        Path.of("src/test/java/eu/kanade/presentation/tsuzuki/collections/$relativePath"),
        Path.of("app/src/test/java/eu/kanade/presentation/tsuzuki/collections/$relativePath"),
    )

    private fun readResource(relativePath: String): String = readFirst(
        Path.of("i18n/src/commonMain/moko-resources/$relativePath"),
        Path.of("../i18n/src/commonMain/moko-resources/$relativePath"),
    )

    private fun readFirst(vararg candidates: Path): String {
        val path = candidates.firstOrNull(Files::exists)
            ?: error("Source file was not found from ${Path.of("").toAbsolutePath()}")
        return Files.readString(path)
    }

    private fun String.countOccurrences(value: String): Int = split(value).size - 1
}
