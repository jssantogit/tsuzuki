package eu.kanade.presentation.tsuzuki

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.dp
import eu.kanade.domain.ui.model.AppTheme
import eu.kanade.presentation.theme.DefaultAmoledPalette
import eu.kanade.presentation.tsuzuki.catalog.shouldShowCatalogTitleTextFallback
import eu.kanade.presentation.tsuzuki.components.DefaultSkinColors
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSpacing
import eu.kanade.presentation.tsuzuki.components.defaultSkinPalette
import eu.kanade.presentation.tsuzuki.home.homeHeroHeight
import eu.kanade.presentation.tsuzuki.home.homeModuleTopSpacing
import eu.kanade.presentation.tsuzuki.integration.integrationBrandDrawable
import eu.kanade.presentation.tsuzuki.integration.integrationDisplayName
import eu.kanade.tachiyomi.R
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.integration.model.metadataStartYear
import java.nio.file.Files
import java.nio.file.Path

class DefaultSkinVisualContractTest {

    @Test
    fun `MangaDex uses its own brand resource and display name`() {
        integrationBrandDrawable("mangadex") shouldBe R.drawable.brand_mangadex
        integrationBrandDrawable("MangaDex") shouldBe R.drawable.brand_mangadex
        integrationDisplayName("mangadex") shouldBe "MangaDex"
        integrationBrandDrawable("unknown-provider") shouldBe null
    }

    @Test
    fun `integration details retain known branding without duplicating summary logos`() {
        val source = readSettingsSource("SettingsTsuzukiIntegrationsScreen.kt")
        val detail = source.substringAfter("class SettingsTsuzukiIntegrationDetailScreen")
            .substringBefore("@Composable\nprivate fun MalClientIdConfiguration")
        val summary = sourceBlockStartingAt(source, "private fun ProviderSummary(")

        detail shouldContain "providerDescriptionRes(item.id.value) == null"
        detail shouldContain "IntegrationBrandIcon(providerId = item.id.value, size = 32.dp)"
        detail shouldContain "providerId = item.id.value,"
        summary shouldContain "TrackLogoIcon(tracker)"
        summary shouldContain "IntegrationBrandIcon(providerId = providerId, size = 32.dp)"
    }

    @Test
    fun `EPUB import belongs to the work details overflow and not to the inventory panel`() {
        val screen = readSource("detail/CanonicalTitleDetailScreen.kt")
        val inventory = screen.substringAfter("private fun IndependentInventoryInfo(")
            .substringBefore("@Composable\nprivate fun")
        val toolbar = screen.substringAfter("private fun DetailsToolbar(")
            .substringBefore("@Composable\nprivate fun ChapterJumpSheet(")

        toolbar shouldContain "onImportEpub: (() -> Unit)? = null"
        toolbar shouldContain "DefaultSkinContextMenuItem("
        toolbar shouldContain "title = stringResource(MR.strings.tsuzuki_epub_import_action)"
        toolbar shouldContain "action()"
        inventory shouldNotContain "MR.strings.tsuzuki_epub_import_action"
        inventory shouldNotContain "onImportEpub"
        screen shouldContain "onImportEpub = onImportEpub"
    }

    @Test
    fun `shared Default Skin separates neutral interface roles from brand Paper`() {
        defaultSkinPalette(isLight = true) shouldBe DefaultSkinColors(
            canvas = Color(0xFFF7F7F8),
            surface = Color(0xFFFFFFFF),
            surfaceMuted = Color(0xFFE8EAED),
            foreground = Color(0xFF17181A),
            secondary = Color(0xFF50565C),
            outline = Color(0xFFD6D9DC),
            accent = Color(0xFF17181A),
            onAccent = Color(0xFFFFFFFF),
        )
        defaultSkinPalette(isLight = false) shouldBe DefaultSkinColors(
            canvas = Color(0xFF0B0C0D),
            surface = Color(0xFF1C1E1F),
            surfaceMuted = Color(0xFF2B2D2E),
            foreground = Color(0xFFF5F5F5),
            secondary = Color(0xFFADB2B6),
            outline = Color(0xFF303234),
            accent = Color(0xFFF5F5F5),
            onAccent = Color(0xFF0B0C0D),
        )
    }

    @Test
    fun `owned presets share neutral roles and retired presets normalize to Default`() {
        val available = AppTheme.entries.filter { it.titleRes != null }
        available shouldBe listOf(AppTheme.DEFAULT, AppTheme.PROGRESSIVE_BLUR)
        AppTheme.entries.filter { it.titleRes == null }.forEach {
            AppTheme.fromStored(it.name) shouldBe AppTheme.DEFAULT
            it.supported() shouldBe AppTheme.DEFAULT
        }
        AppTheme.fromStored("UNKNOWN_PRESET") shouldBe AppTheme.DEFAULT
        AppTheme.fromStored("") shouldBe AppTheme.DEFAULT
        available.forEach { preset ->
            AppTheme.fromStored(preset.name) shouldBe preset
            defaultSkinPalette(isLight = true, appTheme = preset, scheme = lightColorScheme()) shouldBe
                defaultSkinPalette(isLight = true)
            defaultSkinPalette(isLight = false, appTheme = preset, scheme = darkColorScheme()) shouldBe
                defaultSkinPalette(isLight = false)
        }
    }

    @Test
    fun `Default AMOLED harmonizes shared and Material roles without altering other palettes`() {
        val scheme = darkColorScheme()
        val material = DefaultAmoledPalette.applyTo(scheme)
        val amoled = defaultSkinPalette(isLight = false, appTheme = AppTheme.DEFAULT, scheme = material, amoled = true)

        amoled shouldBe defaultSkinPalette(isLight = false).copy(
            canvas = Color.Black,
            surface = Color(0xFF101112),
            surfaceMuted = Color(0xFF1C1D1F),
            surfaceElevated = Color(0xFF242527),
            surfaceOverlay = Color(0xFF1C1D1F),
            outline = Color(0xFF252628),
            isAmoledDark = true,
            groupedSurfaceGradient = listOf(DefaultAmoledPalette.SurfaceGradientStart, DefaultAmoledPalette.Surface),
        )
        material.background shouldBe amoled.canvas
        material.surface shouldBe amoled.canvas
        material.surfaceContainerLow shouldBe amoled.surface
        material.surfaceContainer shouldBe amoled.surface
        material.surfaceContainerHigh shouldBe amoled.surfaceMuted
        material.surfaceContainerHighest shouldBe amoled.surfaceElevated
        amoled.surfaceOverlay shouldBe amoled.surfaceMuted
        material.outlineVariant shouldBe amoled.outline
        material.onSurface shouldBe amoled.foreground
        material.onSurfaceVariant shouldBe amoled.secondary
        material.primary shouldBe scheme.primary
        material.error shouldBe scheme.error
        listOf(amoled.canvas, amoled.surface, amoled.surfaceMuted, DefaultAmoledPalette.SurfaceGradientStart).forEach {
            val contrast = (amoled.secondary.luminance() + 0.05f) / (it.luminance() + 0.05f)
            (contrast >= 4.5f) shouldBe true
        }
        ((amoled.accent.luminance() + 0.05f) / (amoled.onAccent.luminance() + 0.05f) >= 4.5f) shouldBe true
        defaultSkinPalette(
            isLight = true,
            appTheme = AppTheme.DEFAULT,
            scheme = lightColorScheme(),
            amoled = true,
        ) shouldBe defaultSkinPalette(isLight = true)
        defaultSkinPalette(isLight = false, appTheme = AppTheme.DEFAULT, scheme = scheme) shouldBe
            defaultSkinPalette(isLight = false)
        defaultSkinPalette(
            isLight = false,
            appTheme = AppTheme.PROGRESSIVE_BLUR,
            scheme = scheme,
            amoled = true,
        ) shouldBe amoled
        defaultSkinPalette(
            isLight = false,
            appTheme = AppTheme.CATPPUCCIN,
            scheme = scheme,
            amoled = true,
        ) shouldBe amoled
    }

    @Test
    fun `grouped surfaces consume the shared tonal gradient instead of a preset-specific hardcoded stop`() {
        val surfaces = readSource("components/DefaultSkinSurfaces.kt")
        val groupedTone = surfaces.substringAfter("internal fun Modifier.defaultSkinGroupedTone(")
            .substringBefore("/** One surface for a related list")
        groupedTone shouldContain "colors.groupedSurfaceGradient"
        groupedTone shouldNotContain "DefaultAmoledPalette.SurfaceGradientStart"
    }

    @Test
    fun `password visibility and filter chips center labels in compact touch targets`() {
        val fields = readSource("components/DefaultSkinPrimitives.kt")
        val listBuilder = readSource("collections/ListBuilderScreen.kt")
        val textAction = fields.substringAfter("fun DefaultSkinTextAction(")
            .substringBefore("fun DefaultSkinChoiceChip(")
        val chip = fields.substringAfter("fun DefaultSkinChoiceChip(")
            .substringBefore("fun DefaultSkinTag(")
        textAction shouldContain "contentAlignment = Alignment.Center"
        textAction shouldContain ".heightIn(min = 48.dp)"
        chip shouldContain ".heightIn(min = 48.dp)"
        chip shouldContain ".heightIn(min = 32.dp)"
        listBuilder shouldContain "DefaultSkinChoiceChip("
    }

    @Test
    fun `editorial metadata uses compact labels and values instead of page headings`() {
        val source = readSource("detail/CanonicalDetailsHero.kt")
        val section = source.substringAfter("private fun EditorialSection(")
            .substringBefore("private fun editorialFormatLabel(")
        section shouldContain "MaterialTheme.typography.label"
        section shouldContain "MaterialTheme.typography.bodyMedium"
        section shouldNotContain "MaterialTheme.typography.titleLarge"
        section shouldNotContain "MaterialTheme.typography.bodyLarge"
    }

    @Test
    fun `selected chips center their text in compact touch targets`() {
        val source = readSource("components/DefaultSkinPrimitives.kt")
        val chip = source.substringAfter("fun DefaultSkinChoiceChip(")
            .substringBefore("fun DefaultSkinTag(")
        chip shouldContain "contentAlignment = Alignment.Center"
        chip shouldContain ".heightIn(min = 48.dp)"
        chip shouldContain ".heightIn(min = 32.dp)"
    }

    @Test
    fun `advanced filters reuse the live provider result preview instead of showing a blind form`() {
        val screen = readSource("collections/ListBuilderScreen.kt")
        screen shouldContain "item(key = \"advanced_live_preview\")"
        screen shouldContain "ListBuilderPreviewContent(previewState)"
        screen shouldContain "ListBuilderPreviewSection(previewState)"
        screen shouldContain "item(key = \"preview\")"
        screen shouldContain "CollectionDraftPreviewState.Loading ->"
        screen shouldContain "MR.strings.tsuzuki_list_builder_preview_empty"
        screen shouldContain "is CollectionDraftPreviewState.Error ->"
        screen shouldNotContain "item(key = \"advanced_preview_error\")"
        screen shouldNotContain "item(key = \"preview_error\")"
        screen shouldContain "val quickScroll = key(initial) { rememberLazyListState() }"
        screen shouldContain "val advancedScroll = key(initial, editor.providerId) { rememberLazyListState() }"
        screen shouldContain "listState = quickScroll"
        screen shouldContain "listState = advancedScroll"
        screen shouldContain "state = listState"
        screen shouldContain "onPreviewDraft(draft)"
    }

    @Test
    fun `promoted root surfaces consume shared Default Skin primitives`() {
        readSource("entry/TsuzukiEntryScreen.kt") shouldContain "defaultSkinColors()"
        readSource("home/TsuzukiHomeScreen.kt") shouldContain "defaultSkinColors()"
        readSource("search/TsuzukiSearchScreen.kt") shouldContain "defaultSkinColors()"
        val profile = readSource("profile/TsuzukiProfileScreen.kt")
        profile shouldContain "defaultSkinColors()"
        profile shouldContain "AmbientArtworkScope("
        profile shouldContain "readingItems.map { it.canonicalTitleId }"
        readSource("library/CanonicalLibraryScreen.kt") shouldContain "defaultSkinColors()"
        readSettingsSource("SettingsMainScreen.kt") shouldContain "SettingsCanvas {"
        readSettingsSource("SettingsTsuzukiIntegrationsScreen.kt") shouldContain "defaultSkinColors()"
        providerLanding() shouldContain "defaultSkinColors()"
        providerDetail() shouldContain "defaultSkinColors()"
        trackingService() shouldContain "defaultSkinColors()"
        readSettingsComponentSource("SettingsPresentation.kt") shouldContain "defaultSkinColors()"
    }

    @Test
    fun `public text entry surfaces do not fall back to stock outlined Material fields`() {
        val files = listOf(
            readSource("entry/TsuzukiEntryScreen.kt"),
            readSource("search/TsuzukiSearchScreen.kt"),
            readSource("library/CanonicalLibraryScreen.kt"),
            readSettingsSource("SettingsTsuzukiIntegrationsScreen.kt"),
            providerLanding(),
            trackingService(),
        )

        files.forEach { source -> source shouldNotContain "OutlinedTextField(" }
        readSource("entry/TsuzukiEntryScreen.kt") shouldContain "DefaultSkinFormField("
        readSource("components/DefaultSkinPrimitives.kt") shouldContain "BasicTextField("
        readSource("search/TsuzukiSearchScreen.kt") shouldContain "BasicTextField("
    }

    @Test
    fun `Home hero is cinematic responsive and offers one compact details action`() {
        val home = readSource("home/TsuzukiHomeScreen.kt")
        val carousel = sourceBlockStartingAt(home, "private fun HomeHeroCarousel(")
        val homeHero = sourceBlockStartingAt(home, "private fun HomeHero(")
        val button = readSource("components/DefaultSkinPrimitives.kt")

        carousel shouldContain "homeHeroHeight("
        carousel shouldContain "configuration.screenHeightDp"
        carousel shouldNotContain ".aspectRatio(HERO_ASPECT_RATIO)"
        homeHero shouldContain "DefaultSkinPrimaryButton("
        (homeHero.split("DefaultSkinPrimaryButton(").size - 1) shouldBe 1
        homeHero shouldContain "Modifier.widthIn(max = 208.dp)"
        homeHero shouldNotContain "Modifier.widthIn(min = 200.dp"
        homeHero shouldContain "MR.strings.tsuzuki_home_view_work"
        homeHero shouldContain "catalogFormatLabel(item.format)"
        homeHero shouldContain "metadataStartYear(item.startDate)"
        homeHero shouldContain "HomeHeroTitle(item, customTitlesEnabled)"
        val heroTitle = sourceBlockStartingAt(home, "private fun HomeHeroTitle(")
        heroTitle shouldContain "CatalogClearLogoTitle("
        heroTitle shouldContain "identity = item.toCatalogTitleIdentity()"
        heroTitle shouldContain "enabled = customTitlesEnabled"
        val clearLogoTitle = readSource("catalog/CatalogClearLogoTitle.kt")
        clearLogoTitle shouldContain "ContentScale.Fit"
        clearLogoTitle shouldContain "shouldShowCatalogTitleTextFallback(resolvedLogo != null, loaded)"
        clearLogoTitle shouldContain "onError = { loaded = false }"
        clearLogoTitle shouldContain "ColorFilter.tint(Color.White.copy(alpha = 0.46f))"
        clearLogoTitle shouldContain "ColorFilter.tint(Color.Black.copy(alpha = 0.55f))"
        clearLogoTitle shouldContain "translationX = (x * 0.85f).dp.toPx()"
        clearLogoTitle shouldContain "contentDescription = title"
        clearLogoTitle shouldContain "imageModifier.alpha(if (loaded) 1f else 0f)"
        val originalArtwork = clearLogoTitle.substringAfter("contentDescription = title")
            .substringBefore("if (shouldShowCatalogTitleTextFallback")
        originalArtwork shouldNotContain "ColorFilter.tint"
        clearLogoTitle shouldNotContain "resolvedLogo.attribution"
        clearLogoTitle shouldNotContain "resolvedLogo.licenseName"
        clearLogoTitle shouldNotContain "LinkAnnotation.Url"
        clearLogoTitle shouldNotContain ":credits"
        shouldShowCatalogTitleTextFallback(logoAvailable = false, imageLoaded = false) shouldBe true
        shouldShowCatalogTitleTextFallback(logoAvailable = true, imageLoaded = false) shouldBe true
        shouldShowCatalogTitleTextFallback(logoAvailable = true, imageLoaded = true) shouldBe false
        homeHero shouldContain "onDetails"
        homeHero shouldContain "TextAlign.Center"
        homeHero shouldNotContain "onRead"
        homeHero shouldNotContain "item.synopsis"
        homeHero shouldNotContain "item.genres"
        homeHero shouldNotContain "item.status"
        home shouldNotContain "onHeroRead"
        home shouldNotContain "DefaultSkinHomeHeroAction"
        button shouldContain "minimumHeight: Dp = 48.dp"
        homeHero shouldContain "minimumHeight = 48.dp"
    }

    @Test
    fun `custom catalog titles are a dedicated appearance preference and gate ClearLogo requests`() {
        val appearance = readSettingsSource("SettingsAppearanceScreen.kt")
        val preferences = readFirst(
            Path.of("../app/src/main/java/eu/kanade/domain/ui/UiPreferences.kt"),
            Path.of("src/main/java/eu/kanade/domain/ui/UiPreferences.kt"),
            Path.of("app/src/main/java/eu/kanade/domain/ui/UiPreferences.kt"),
        )
        val home = readSource("home/TsuzukiHomeScreen.kt")
        val carousel = sourceBlockStartingAt(home, "private fun HomeHeroCarousel(")
        val baseSettings = readSettingsResource("base/strings_default_skin_settings.xml")
        val portugueseSettings = readSettingsResource("pt-rBR/strings_default_skin_settings.xml")

        appearance shouldContain "getCatalogGroup(uiPreferences = uiPreferences)"
        appearance shouldContain "title = stringResource(MR.strings.tsuzuki_appearance_catalog)"
        appearance shouldContain "preference = uiPreferences.customCatalogTitles"
        appearance shouldContain "MR.strings.tsuzuki_appearance_custom_titles"
        preferences shouldContain "getBoolean(\"tsuzuki_custom_catalog_titles\", true)"
        carousel shouldContain "if (!customTitlesEnabled) return@LaunchedEffect"
        carousel shouldContain "context.appGraph.resolveClearLogo.execute(identity)"
        baseSettings shouldContain "name=\"tsuzuki_appearance_catalog\""
        baseSettings shouldContain "name=\"tsuzuki_appearance_custom_titles\""
        portugueseSettings shouldContain ">Catálogo</string>"
        portugueseSettings shouldContain ">Títulos personalizados</string>"
    }

    @Test
    fun `canonical details visual lead is sparse and places real content below artwork`() {
        val hero = readSource("detail/CanonicalDetailsHero.kt")
        val screen = readSource("detail/CanonicalTitleDetailScreen.kt")
        val atmosphere = sourceBlockStartingAt(hero, "canonical_details_hero_visual")
        val editorial = sourceBlockStartingAt(hero, "internal fun DetailsEditorial(")
        val artworkIndex = atmosphere.indexOf("MangaCoverFrame(")
        val titleIndex = atmosphere.indexOf("state.title.displayTitle")

        hero shouldNotContain "MangaCover.Square("
        hero shouldNotContain "MangaCover.Book("
        hero shouldContain "MangaCoverFrame("
        hero shouldContain ".matchParentSize()"
        hero shouldContain ".clipToBounds()"
        val fadeCall = Regex("""canonicalDetailsHeroFadeStops\(\s*background,\s*skinColors\.isAmoledDark\s*,?\s*\)""")
        fadeCall.containsMatchIn(hero) shouldBe true
        hero shouldContain "if (hasArtwork)"
        hero shouldContain "Modifier.heightIn(min = artworkLead)"
        hero shouldContain "configuration.screenHeightDp"
        hero shouldContain "configuration.fontScale"
        hero shouldContain "WindowInsets.navigationBars"
        hero shouldContain "align(Alignment.BottomCenter)"
        hero shouldContain "maxLines = 2"
        hero shouldContain "overflow = TextOverflow.Ellipsis"
        hero shouldNotContain ".height(toolbarLeadHeight + artworkLead)"
        hero shouldNotContain "artworkLead * 0.68f"
        (artworkIndex >= 0 && titleIndex > artworkIndex) shouldBe true
        atmosphere shouldContain "toolbarLeadHeight"
        atmosphere shouldContain "Brush.verticalGradient("
        atmosphere shouldNotContain "MangaCover.Square("
        atmosphere shouldNotContain "if (state.tsuzukiRating"
        atmosphere shouldNotContain "editorialStatusLabel(state.editorialStatus)"
        atmosphere shouldContain "detailsHeroGenres(state.genres)"
        (hero.indexOf("if (state.tsuzukiRating") > hero.indexOf("state.title.displayTitle")) shouldBe true
        hero shouldContain "DefaultSkinPrimaryButton("
        hero shouldContain "state.refreshError"
        hero shouldContain "TsuzukiRatingSummary("
        hero shouldContain "tsuzukiRating = state.tsuzukiRating"
        hero shouldContain "providerRatings = state.ratings.map"
        atmosphere shouldNotContain "TsuzukiRatingSummary("
        atmosphere shouldContain "bottom = 4.dp"
        atmosphere shouldContain "verticalArrangement = Arrangement.spacedBy(4.dp)"
        hero shouldContain "horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally)"
        val ratingSummary = readSource("integration/TsuzukiRatingSummary.kt")
        ratingSummary shouldContain "val additional = entries.drop(1)"
        ratingSummary shouldContain "expanded = !expanded"
        ratingSummary shouldContain "if (expanded && additional.isNotEmpty())"
        (
            hero.indexOf("editorialStatusLabel(state.editorialStatus)") >
                hero.indexOf("if (state.tsuzukiRating")
            ) shouldBe
            true
        (hero.indexOf("state.genres") < hero.indexOf("if (state.tsuzukiRating")) shouldBe true
        editorial shouldNotContain "state.description"
        editorial shouldContain "editorialGenres(state.genres)"
        editorial shouldContain "state.author"
        editorial shouldContain "state.artists"
        editorial shouldContain "state.startDate"
        editorial shouldContain "localizedPublicationDate(it, locale)"
        ratingSummary shouldContain "integrationDisplayName(entry.providerId)"
        editorial shouldContain "state.tags"
        editorial shouldNotContain "stringResource(MR.strings.tsuzuki_details_synopsis)"
        screen shouldContain "val colors = defaultSkinColors()"
        screen shouldContain "val background = colors.canvas"
        screen shouldNotContain "luminance()"
        hero shouldNotContain "Spacer(Modifier.weight(1f))"
        hero shouldNotContain "Arrangement.End"
    }

    @Test
    fun `full chapter browsing uses a dedicated full width list without Material vertical slider`() {
        val screen = readSource("detail/CanonicalTitleDetailScreen.kt")
        val full = screen.substringAfter("CanonicalDetailsLowerMode.FULL -> {")
            .substringBefore("DetailsToolbar(")
        screen shouldNotContain "VerticalSlider("
        screen shouldNotContain "CHAPTER_SCRUBBER_LANE_WIDTH"
        screen shouldContain "FULL_CHAPTER_FIRST_ITEM = 1"
        full shouldContain "DetailsChapterRow("
        full shouldContain "itemsIndexed(chapters"
        full shouldContain "first = index == 0"
        full shouldContain "last = index == chapters.lastIndex"
        full shouldContain "Modifier.padding(horizontal = 16.dp)"
        screen shouldContain "if (mode != CanonicalDetailsLowerMode.FULL)"
        screen shouldContain "if (mode == CanonicalDetailsLowerMode.FULL)"
    }

    @Test
    fun `MangaCover ratio wrappers delegate to a caller bounds renderer`() {
        val source = readMangaCoverSource()
        val frameRenderer = sourceBlockStartingAt(source, "internal fun MangaCoverFrame(")
        val ratioWrapper = sourceBlockStartingAt(source, "operator fun invoke(")

        ratioWrapper shouldContain "modifier = modifier.aspectRatio(ratio)"
        frameRenderer shouldContain ".clip(shape)"
        frameRenderer shouldNotContain "aspectRatio("
    }

    @Test
    fun `canonical chapter actions and Home hero controls stay on the Default Skin`() {
        val chapters = readSource("detail/CanonicalDetailsChapterComponents.kt")
        val home = readSource("home/TsuzukiHomeScreen.kt")
        val homeHero = home.substringAfter("private fun HomeHero(")
            .substringBefore("\nprivate fun ContinueReadingSection")

        chapters shouldContain "DefaultSkinSecondaryButton("
        chapters shouldContain "DefaultSkinToolbarAction("
        chapters shouldNotContain "DefaultSkinTextAction("
        chapters shouldNotContain "TextButton("
        val details = readSource("detail/CanonicalTitleDetailScreen.kt")
        details shouldContain "DefaultSkinTextField("
        details shouldContain "inputModifier = Modifier.focusRequester(focusRequester)"
        details shouldContain "errorMessage = if (notFound)"
        details shouldNotContain "OutlinedTextField("
        val library = readSource("library/CanonicalLibraryScreen.kt")
        library shouldContain "DefaultSkinSecondaryButton("
        library shouldNotContain "DefaultSkinTextAction("
        homeHero shouldContain "DefaultSkinPrimaryButton("
        homeHero shouldContain "repeat(itemCount)"
        homeHero shouldNotContain "Modifier.weight(1f)"
        home shouldNotContain "home_safe_top"
    }

    @Test
    fun `Home year uses only a valid factual catalog start date`() {
        metadataStartYear("2020") shouldBe "2020"
        metadataStartYear("2020-06-12") shouldBe "2020"
        metadataStartYear(null) shouldBe null
        metadataStartYear("unknown") shouldBe null
        metadataStartYear("2020-13-01") shouldBe null
    }

    @Test
    fun `Home keeps its first post-hero gap compact and ordinary module gaps intact`() {
        homeModuleTopSpacing(
            previousModuleExists = false,
            heroPrecedesModule = true,
        ) shouldBe 8.dp
        homeModuleTopSpacing(
            previousModuleExists = true,
            heroPrecedesModule = false,
        ) shouldBe DefaultSkinSpacing.Section
        homeModuleTopSpacing(
            previousModuleExists = false,
            heroPrecedesModule = false,
        ) shouldBe 0.dp
        val standardViewport = homeHeroHeight(
            screenHeightDp = 800,
            statusBarInset = 24.dp,
            navigationBarInset = 24.dp,
            fontScale = 1f,
        )
        (standardViewport.value in 480f..500f) shouldBe true
        val largeFontViewport = homeHeroHeight(
            screenHeightDp = 800,
            statusBarInset = 24.dp,
            navigationBarInset = 24.dp,
            fontScale = 1.8f,
        )
        (largeFontViewport >= standardViewport) shouldBe true
        (largeFontViewport.value <= 640f) shouldBe true
    }

    @Test
    fun `settings routes keep approved destinations in their visual macrogroups`() {
        val settings = readSettingsSource("SettingsMainScreen.kt")
        settings shouldContain "DefaultSkinToolbarAction("
        settings shouldContain "navigator.navigate(SettingsSearchScreen(), twoPane)"
        settings shouldNotContain "IconButton("
        val groups = settings.substringAfter("internal val settingsGroups = listOf(")
        val account = groups.substringAfter("key = \"account\"").substringBefore("key = \"experience\"")
        val experience = groups.substringAfter("key = \"experience\"").substringBefore("key = \"content\"")
        listOf("account", "experience", "content", "data", "system", "about").forEach { key ->
            groups shouldContain "key = \"$key\""
        }
        groups.split("SettingsMacroGroup(").size shouldBe 7

        account shouldContain "SettingsTsuzukiAccountScreen"
        account shouldContain "SettingsTsuzukiMonitoringScreen"
        (account.indexOf("SettingsTsuzukiAccountScreen") < account.indexOf("SettingsTsuzukiMonitoringScreen")) shouldBe
            true

        experience shouldContain "SettingsTsuzukiPersonalizationsScreen"
        experience shouldContain "SettingsTsuzukiReadingHubScreen"
        experience shouldContain "SettingsLibraryScreen"
        listOf(
            "SettingsTsuzukiPersonalizationsScreen",
            "SettingsTsuzukiReadingHubScreen",
            "SettingsLibraryScreen",
        ).zipWithNext().forEach { (first, second) ->
            (experience.indexOf(first) < experience.indexOf(second)) shouldBe true
        }
    }

    @Test
    fun `personalizations link only to real localized destinations`() {
        val source = readSettingsSource("SettingsTsuzukiPersonalizationsScreen.kt")

        source shouldContain "MR.strings.tsuzuki_visual_preset_summary"
        source shouldContain "SettingsTsuzukiVisualPresetScreen"
        source shouldContain "SettingsAppearanceScreen"
        source shouldContain "CollectionsScreen()"
        source shouldNotContain "Tsuzuki Default Skin"
        source shouldNotContain "TsuzukiHomeScreen"
    }

    @Test
    fun `appearance theme mode remains a localized preference and theme previews keep selection chrome`() {
        val appearance = readSettingsSource("SettingsAppearanceScreen.kt")
            .substringAfter("private fun getThemeGroup(")
            .substringBefore("private fun getDisplayGroup(")
        val preview = readSettingsWidgetSource("AppThemePreferenceWidget.kt")
        val themesList = sourceBlockStartingAt(preview, "private fun AppThemesList(")
        val compactPreview = sourceBlockStartingAt(preview, "internal fun AppThemePalettePreview(")
        val previewSample = sourceBlockStartingAt(preview, "private fun AppThemePaletteSample(")
        val baseSettings = readSettingsResource("base/strings_default_skin_settings.xml")
        val portugueseSettings = readSettingsResource("pt-rBR/strings_default_skin_settings.xml")

        appearance shouldContain "Preference.PreferenceItem.ListPreference("
        appearance shouldContain "preference = themeModePref"
        appearance shouldContain "title = stringResource(MR.strings.tsuzuki_theme_mode_title)"
        appearance shouldContain "entries = linkedMapOf("
        listOf(
            "ThemeMode.SYSTEM to stringResource(MR.strings.theme_system)",
            "ThemeMode.LIGHT to stringResource(MR.strings.theme_light)",
            "ThemeMode.DARK to stringResource(MR.strings.theme_dark)",
        ).zipWithNext().forEach { (first, second) ->
            (appearance.indexOf(first) < appearance.indexOf(second)) shouldBe true
        }
        appearance shouldContain "setAppCompatDelegateThemeMode(it)"
        appearance shouldNotContain "AppThemePreferenceWidget("
        val preset = readSettingsSource("SettingsTsuzukiVisualPresetScreen.kt")
        preset shouldContain "AppTheme.entries"
        preset shouldContain "AppThemePalettePreview("
        preset shouldContain "TachiyomiTheme("
        preset shouldContain "appThemePref.set(theme)"
        preset shouldContain "presetDescription(theme)"
        preset shouldNotContain "AppThemePreferenceWidget("
        appearance shouldNotContain "AppThemeModePreferenceWidget("
        baseSettings shouldContain "<string name=\"tsuzuki_theme_mode_title\">Theme mode</string>"
        portugueseSettings shouldContain "<string name=\"tsuzuki_theme_mode_title\">Modo do tema</string>"

        val selectionColorsIndex = themesList.indexOf("val selectionColors = defaultSkinColors()")
        val previewThemeIndex = themesList.indexOf("TachiyomiTheme(")
        (selectionColorsIndex >= 0 && selectionColorsIndex < previewThemeIndex) shouldBe true
        themesList shouldContain "selectionColor = selectionColors.accent"
        themesList shouldContain "unselectedBorderColor = selectionColors.outline"
        themesList shouldContain "AppThemePalettePreview("
        compactPreview shouldContain "selectionColor"
        compactPreview shouldContain "unselectedBorderColor"
        compactPreview shouldContain "Role.RadioButton"
        compactPreview shouldContain "contentDescription = themeName"
        compactPreview shouldContain "this.selected = selected"
        compactPreview shouldContain "contentDescription = null"
        compactPreview shouldNotContain "aspectRatio(9f / 16f)"
        compactPreview shouldNotContain "MangaCover.Book"
        previewSample shouldContain "MaterialTheme.colorScheme.primary"
        previewSample shouldContain "MaterialTheme.colorScheme.surfaceVariant"
        previewSample shouldContain "MaterialTheme.colorScheme.primaryContainer"
        previewSample shouldContain "MaterialTheme.colorScheme.surfaceContainerHigh"
        previewSample shouldNotContain "AppBar"
        preview shouldNotContain "MaterialTheme.colorScheme.primary.copy(alpha"
    }

    @Test
    fun `settings search uses promoted grouped controls and preserves search behavior`() {
        val search = readSettingsSource("SettingsSearchScreen.kt")
        val searchField = search.substringAfter("Surface(").substringBefore("SearchResult(")
        val searchableResults = sourceBlockStartingAt(search, "private fun SearchResult(")

        search shouldContain "SettingsCanvas {"
        search shouldContain "SettingsPageHeader("
        search shouldContain "BasicTextField("
        search shouldContain "DefaultSkinShape.Field"
        search shouldContain "rememberTextFieldState()"
        search shouldContain "focusRequester.requestFocus()"
        search shouldContain "runOnEnterKeyPressed(action = focusManager::clearFocus)"
        search shouldContain "softKeyboardController?.hide()"
        search shouldContain "SearchableSettings.highlightKey = result.highlightKey"
        search shouldContain "navigator.replace(result.route)"
        search shouldContain "getIndex()"
        search shouldContain "settingScreens"
        search shouldContain "getLocalizedBreadcrumb("
        search shouldContain "if (isLtr)"
        search shouldContain "\"\$node < \$path\""
        search shouldNotContain "Scaffold("
        search shouldNotContain "TopAppBar("
        search shouldNotContain "EmptyScreen("
        searchField shouldContain "BasicTextField("
        searchField shouldContain "textFieldState.text.isEmpty()"
        searchField shouldContain ".heightIn(min = 48.dp)"
        searchField shouldContain "Modifier.size(20.dp)"
        searchField shouldContain "padding(horizontal = DefaultSkinSpacing.PageHorizontal)"
        searchField shouldContain "DefaultSkinToolbarAction(onClick = { textFieldState.clearText() }, filled = false)"
        searchField shouldNotContain "IconButton("
        searchableResults shouldContain "filterNot { it.second is Preference.PreferenceItem.InfoPreference }"
        searchableResults shouldContain ".take(10)"
        searchableResults shouldContain "item(key = \"settings_search_results\")"
        searchableResults shouldContain "SettingsGroup {"
        searchableResults.split("item(key = \"settings_search_results\")").size shouldBe 2
        searchableResults.split("SettingsGroup {").size shouldBe 2
        searchableResults shouldNotContain "groupBy"
        searchableResults shouldContain "SettingsNavigationRow("
    }

    @Test
    fun `library advanced filters use Default Skin controls instead of stock filter chips`() {
        val library = readSource("library/CanonicalLibraryScreen.kt")

        library shouldContain "DefaultSkinChoiceChip("
        library shouldNotContain "FilterChip("
        library shouldNotContain "SuggestionChip("
    }

    @Test
    fun `library search mode keeps its own inline field and selectable status rail`() {
        val library = readSource("library/CanonicalLibraryScreen.kt")
        val header = sourceBlockStartingAt(library, "private fun CanonicalLibraryHeader(")
        val statusRail = sourceBlockStartingAt(library, "private fun CanonicalLibraryStatusFilters(")
        val clearSearch = sourceBlockStartingAt(header, "if (query.isNotEmpty())")

        header shouldContain "BackHandler(enabled = query != null) { onQueryChange(null) }"
        header shouldContain "if (query == null)"
        header shouldContain "DefaultSkinPageTitle(title, modifier = Modifier.weight(1f))"
        header shouldContain "val focusRequester = remember { FocusRequester() }"
        header shouldContain "LaunchedEffect(Unit) { focusRequester.requestFocus() }"
        header shouldContain "BasicTextField("
        header shouldContain "singleLine = true"
        header shouldContain "value = query"
        header shouldContain "onValueChange = onQueryChange"
        header shouldContain "KeyboardOptions(imeAction = ImeAction.Search)"
        header shouldContain "cursorBrush = SolidColor(colors.accent)"
        header shouldContain "val searchLabel = stringResource(MR.strings.tsuzuki_library_search)"
        header shouldContain "contentDescription = searchLabel"
        header shouldContain "DefaultSkinSearchSurface("
        header shouldContain "legacyOutline = colors.outline"
        val sharedField = readSource("components/DefaultSkinSurfaces.kt")
        sharedField shouldContain "shape = DefaultSkinShape.Field"
        sharedField shouldContain "color = colors.surface"
        sharedField shouldContain "border = if (colors.isProgressive && !focused) null"
        header shouldContain "color = colors.foreground"
        header shouldContain "color = colors.secondary"
        header shouldContain "maxLines = 1"
        header shouldContain "overflow = TextOverflow.Ellipsis"
        header shouldContain "if (query.isNotEmpty())"
        header shouldContain "contentDescription = stringResource(MR.strings.tsuzuki_library_clear_search)"
        header shouldContain "onClick = { onQueryChange(\"\") }"
        header shouldContain "DefaultSkinToolbarAction(onClick = onShowFilters)"
        header shouldNotContain "KeyboardActions("
        header shouldNotContain "DefaultSkinTextField("
        header shouldNotContain "DefaultSkinTextAction("
        clearSearch shouldContain "DefaultSkinToolbarAction(onClick = { onQueryChange(\"\") }, filled = false)"
        clearSearch shouldNotContain "onQueryChange(null)"

        library shouldContain "val colors = defaultSkinColors()"
        library shouldContain "val advancedFilterCount = successState?.filters?.let { filters ->"
        library shouldContain "if (advancedFilterCount > 0)"
        library shouldContain "CanonicalLibraryFilterSheet("
        library shouldContain "CanonicalLibraryActiveFilters("
        library shouldNotContain "SearchToolbar("
        library shouldNotContain "TopAppBar("
        library shouldContain "onQueryChange = onSearchQueryChange"
        library shouldContain "searchMode = successState?.searchQuery != null"
        statusRail shouldContain "listOf<LibraryStatus?>(null) + LibraryStatus.entries"
        statusRail shouldContain ".horizontalScroll(rememberScrollState())"
        statusRail shouldContain "top = if (searchMode) DefaultSkinSpacing.Row else 0.dp"
        statusRail shouldContain "DefaultSkinChoiceChip("
        statusRail shouldContain "selected = selectedStatus == status"
        statusRail shouldContain "onClick = { onStatusFilterChange(status) }"
        statusRail shouldContain ".selectableGroup()"
        statusRail shouldNotContain "Role.Tab"
        statusRail shouldNotContain "HorizontalDivider("
    }

    @Test
    fun `integrations and Provider family use promoted page composition instead of stock app bars`() {
        val integrations = readSettingsSource("SettingsTsuzukiIntegrationsScreen.kt")
        val providers = providerLanding()
        val detail = providerDetail()
        val tracking = trackingService()

        integrations shouldContain "SettingsPageHeader("
        integrations shouldNotContain "DefaultSkinPageTitle("
        providers shouldContain "SettingsPageHeader("
        detail shouldContain "SettingsPageHeader("
        tracking shouldContain "SettingsPageHeader("
        integrations shouldNotContain "TopAppBar("
        providers shouldNotContain "TopAppBar("
        detail shouldNotContain "TopAppBar("
        tracking shouldNotContain "TopAppBar("
        tracking shouldNotContain "ListItem("
    }

    @Test
    fun `integration settings use grouped rows and independent skin toggles`() {
        val source = readSettingsSource("SettingsTsuzukiIntegrationsScreen.kt")
        val landing = source.substringAfter("class SettingsTsuzukiIntegrationsScreen")
            .substringBefore("class SettingsTsuzukiIntegrationDetailScreen")
        val detail = source.substringAfter("class SettingsTsuzukiIntegrationDetailScreen")
            .substringBefore("@Composable\nprivate fun MalClientIdConfiguration")
        val integrationRow = sourceBlockStartingAt(source, "internal fun IntegrationSettingRow(")
        val toggleRow = sourceBlockStartingAt(source, "internal fun IntegrationToggleRow(")
        val switchControl = sourceBlockStartingAt(source, "private fun IntegrationSwitch(")
        val actionRow = sourceBlockStartingAt(source, "private fun IntegrationActionRow(")

        landing shouldContain "SettingsCanvas {"
        landing shouldContain "SettingsPageHeader("
        landing shouldContain "IntegrationCategory.entries.forEach { category ->"
        landing shouldContain "SettingsGroup(title = stringResource(category.labelRes()))"
        landing shouldContain "categoryItems.forEachIndexed"
        landing shouldContain "SettingsGroupDivider()"
        landing.split("SettingsGroup(title = stringResource(category.labelRes()))").size shouldBe 2

        detail shouldContain "SettingsCanvas {"
        detail shouldContain "SettingsPageHeader("
        detail shouldContain "SettingsGroup("
        detail shouldNotContain "IntegrationHeader("

        integrationRow shouldContain ".weight(1f)"
        integrationRow shouldContain ".clickable(role = Role.Button, onClick = onOpen)"
        integrationRow shouldContain "integrationRootStatus("
        integrationRow shouldContain "IntegrationBrandIcon("
        integrationRow shouldNotContain "IntegrationSwitch("
        integrationRow shouldNotContain "onEnabledChange"
        integrationRow shouldNotContain "DefaultSkinCard("
        integrationRow shouldNotContain ".toggleable("
        integrationRow shouldContain "IntegrationRootStatus.NOT_CONFIGURED"
        integrationRow shouldContain "MR.strings.tsuzuki_integration_status_not_configured"
        integrationRow shouldContain "(tracker as? MyAnimeList)?.hasClientId() == true"
        integrationRow shouldContain "(tracker as? Shikimori)?.hasApplicationCredentials() == true"
        integrationRow shouldContain "(tracker as? Hikka)?.hasApplicationCredentials() == true"
        integrationRow.split(".clickable(").size shouldBe 2

        toggleRow shouldContain "IntegrationSwitch("
        toggleRow shouldNotContain "DefaultSkinCard("
        toggleRow shouldNotContain ".clickable("

        switchControl shouldContain ".toggleable("
        switchControl shouldContain "value = checked"
        switchControl shouldContain "role = Role.Switch"
        switchControl shouldContain "onValueChange = onCheckedChange"
        switchControl shouldContain "SettingsPreferenceSwitchIndicator(checked = checked, enabled = enabled)"
        switchControl.split(".toggleable(").size shouldBe 2

        actionRow shouldContain "SettingsNavigationRow("
        actionRow shouldNotContain "trailing ="

        source shouldNotContain "DefaultSkinCard("
        source shouldNotContain "androidx.compose.material3.Switch"
        source shouldContain "if (!configured && item.enabled)"
        source shouldContain "screenModel.setEnabled(item.id, false)"
        source shouldContain "screenModel.setEnabled(item.id, it)"
        source shouldContain "screenModel.setCapabilityEnabled(item.id, capability, it)"
        source shouldContain "item.id.value != \"mal\" || malClientIdConfigured || item.enabled"
        source shouldContain "item.restrictedCapabilities.isNotEmpty()"
        source shouldContain "item.supportsTracking && item.legacyTrackerId != null"
        source shouldContain "tracker as? MyAnimeList"
        source shouldContain "tracker as? Shikimori"
        source shouldContain "tracker as? Hikka"
        source shouldContain "PasswordVisualTransformation()"
        source shouldContain "DefaultSkinTextField("
        source shouldContain "item.configurableCapabilities.isNotEmpty()"
        source shouldContain "SettingsTsuzukiTrackingBehaviorScreen"
        source shouldContain "SettingsTsuzukiTrackingServiceScreen(item.legacyTrackerId)"
    }

    @Test
    fun `provider landing keeps approved selectors and hides rejected global acquisition`() {
        val providers = providerLanding()

        providers shouldNotContain "SettingsTsuzukiTorrentAcquisitionScreen()"
        providers shouldNotContain "tsuzuki_provider_acquisition_title"
        providers shouldContain "tsuzuki_providers_installed"
        providers shouldContain "tsuzuki_providers_discover"
        providers shouldContain "tsuzuki_providers_repositories"
    }

    @Test
    fun `provider landing does not surface metadata integration registrations`() {
        val providers = providerLanding()

        providers shouldContain "filter { it.descriptor.origin is ProviderOrigin.Repository }"
        providers shouldNotContain "builtinIntegrationProviderRegistry"
        providers shouldContain "SettingsTsuzukiProviderDetailDefaultSkinScreen("
        readSettingsSource("SettingsMainScreen.kt") shouldContain "SettingsTsuzukiProvidersDefaultSkinScreen()"
    }

    @Test
    fun `auth forms share one page gutter and keep accessible field owners`() {
        val source = readSource("entry/TsuzukiEntryScreen.kt")
        val auth = source.substringAfter("private fun AuthContent(")
            .substringBefore("private fun TsuzukiEntryPage.titleResource()")
        val backButton = sourceBlockStartingAt(source, "private fun AuthBackButton(")
        val footerMarker = "if (page == TsuzukiEntryPage.LOGIN || page == TsuzukiEntryPage.REGISTER)"
        val footerStart = auth.lastIndexOf(footerMarker)
        val supportingFooter = sourceBlockStartingAt(
            auth.substring(footerStart),
            footerMarker,
        )
        val formField = readSource("components/DefaultSkinPrimitives.kt")
            .substringAfter("fun DefaultSkinFormField(")
            .substringBefore("@Composable\nfun DefaultSkinCard(")

        auth shouldContain "DefaultSkinSpacing.PageHorizontal"
        auth shouldContain "DefaultSkinFormField("
        auth shouldContain "Modifier.align(Alignment.End).heightIn(min = 48.dp)"
        auth shouldContain "DefaultSkinSecondaryButton("
        auth shouldContain "DefaultSkinTextAction("
        auth shouldContain "DefaultSkinPageTitle(text = stringResource(page.titleResource()))"
        auth shouldContain "onLogin(email, password)"
        auth shouldContain "onRegister(email, password)"
        auth shouldContain "onSendRecovery(email)"
        auth shouldContain "onUpdatePassword(password, confirmation)"
        auth shouldContain "TsuzukiEntryError.PASSWORDS_DO_NOT_MATCH"
        auth shouldNotContain "OutlinedTextField("
        auth shouldNotContain "padding(horizontal = 24.dp)"
        auth shouldNotContain "padding(start = -"
        backButton shouldContain "DefaultSkinToolbarAction(onClick = onClick, filled = false)"
        backButton shouldContain "MR.strings.tsuzuki_navigation_back"
        supportingFooter shouldContain "horizontalAlignment = Alignment.CenterHorizontally"
        supportingFooter shouldContain "DefaultSkinSecondaryButton("
        supportingFooter shouldContain "modifier = Modifier.fillMaxWidth()"
        formField shouldContain "BasicTextField("
        formField shouldContain "PasswordVisualTransformation()"
        formField shouldContain "contentDescription = label"
        formField shouldContain "this.error(error)"
        formField shouldContain ".heightIn(min = 48.dp)"
        formField shouldContain "modifier = Modifier.size(48.dp)"
        formField shouldContain "onClick = onTogglePassword"
        formField shouldNotContain "OutlinedTextField("
    }

    @Test
    fun `provider surfaces use Settings shells and separate navigation from toggles`() {
        val root = providerLanding()
        val detail = providerDetail()
        val tabs = sourceBlockStartingAt(root, "private fun ProviderTabs(")
        val installedRow = root.substringAfter("private fun InstalledProviderRow(")
            .substringBefore("@Composable\nprivate fun DiscoverProviderCards(")

        root shouldContain "SettingsCanvas {"
        root shouldContain "SettingsPageHeader("
        root shouldContain "navigateUp = navigator::pop"
        root shouldContain "SettingsGroup"
        root shouldContain "SettingsGroupDivider("
        root shouldContain "SettingsPreferenceSwitchIndicator("
        root shouldContain "Role.Switch"
        root shouldContain "ProviderLifecycleStatus.BLOCKED"
        root shouldContain "ProviderLifecycleStatus.INVALID"
        root shouldContain "SettingsTsuzukiProviderDetailDefaultSkinScreen("
        root shouldContain "manager.install("
        root shouldContain "manager.rollback("
        root shouldContain "showRepositories = true"
        root shouldNotContain "androidx.compose.material3.Switch"
        root shouldNotContain "Switch("
        root shouldNotContain "DefaultSkinChoiceChip("
        root shouldNotContain "MR.strings.tsuzuki_navigation_back"
        tabs shouldContain "DefaultSkinPanelTabs("
        tabs shouldContain "selectedIndex = selectedTab"
        tabs shouldContain "onSelect = onSelectedTab"
        tabs shouldNotContain "HorizontalDivider("
        val panelTabs = readSource("components/DefaultSkinPanelControls.kt")
        panelTabs shouldContain ".selectableGroup()"
        panelTabs shouldContain "selectionRole: Role = Role.Tab"
        panelTabs shouldContain "heightIn(min = 48.dp)"
        tabs shouldNotContain "DefaultSkinChoiceChip("
        installedRow shouldContain ".clickable(role = Role.Button, onClick = onOpen)"
        installedRow shouldContain "role = Role.Switch"
        installedRow shouldContain "contentDescription = descriptor.name"
        installedRow shouldContain "descriptor.capabilities.map { providerCapabilityDisplayName(it.id) }"
        installedRow shouldContain "capabilityLabels.joinToString"
        installedRow shouldNotContain "DefaultSkinTag("
        root shouldContain "MR.plurals.tsuzuki_providers_repository_entry_count"
        installedRow shouldNotContain "DefaultSkinChoiceChip("

        detail shouldContain "SettingsCanvas {"
        detail shouldContain "SettingsPageHeader("
        detail shouldContain "navigateUp = navigator::pop"
        detail shouldContain "SettingsGroup"
        detail shouldContain "SettingsGroupDivider("
        detail shouldContain "SettingsPreferenceSwitchIndicator("
        detail shouldContain "registry.setEnabled(providerId, enabled)"
        detail shouldContain "registry.setEnabledContentLanguages("
        detail shouldContain "if (next == descriptor.contentLanguages)"
        detail shouldContain "contentDescription = descriptor.name"
        detail shouldContain "contentDescription = language"
        detail shouldContain "ProviderSettingType.SECRET"
        detail shouldContain "descriptor.permissions.network"
        detail shouldContain "descriptor.permissions.browser"
        detail shouldNotContain "androidx.compose.material3.Switch"
        detail shouldNotContain "Switch("
        detail shouldNotContain "MR.strings.tsuzuki_navigation_back"
    }

    @Test
    fun `secondary dialogs share the canonical surface and explicit actions`() {
        val dialog = readSource("components/DefaultSkinDialog.kt")
        dialog shouldContain "shape = DefaultSkinShape.Card"
        dialog shouldContain "DefaultSkinSheetHeader(title, actions = titleActions)"
        val transfer = readSettingsSource("SettingsTsuzukiHomeScreen.kt")
        transfer shouldContain "DefaultSkinDialog("
        transfer shouldContain "DefaultSkinTextField("
        transfer shouldContain "singleLine = false"
        transfer shouldContain "SelectionContainer"
        transfer shouldNotContain "OutlinedTextField("
        transfer shouldNotContain "TextButton("
        trackingService() shouldContain "DefaultSkinDialog("
        val triState = readSettingsWidgetSource("TriStateListDialog.kt")
        triState shouldContain "DefaultSkinDialog("
        triState shouldContain "State.UNCHECKED -> State.CHECKED"
        triState shouldContain "State.CHECKED -> State.INVERSED"
        triState shouldContain "State.INVERSED -> State.UNCHECKED"
        triState shouldContain "onValueChanged(included, excluded)"
        triState shouldContain "stateDescription = stateLabel"
    }

    @Test
    fun `network consent and backup selection retain explicit confirmation`() {
        val security = readSettingsSource("SettingsSecurityScreen.kt")
        security shouldContain "DefaultSkinDialog("
        security shouldContain "tsuzuki_direct_p2p_confirm_message"
        security shouldContain "scope.launch { directP2pPreference.set(true) }"
        val options = readSettingsWidgetSource("PreferenceControlSheet.kt")
        options shouldContain "enabled: Boolean = true"
        options shouldContain "enabled = enabled"
        options shouldContain "role = Role.Checkbox"
    }

    @Test
    fun `tracking Provider recovery stays on the promoted Provider surface`() {
        val tracking = trackingService()

        tracking shouldContain "SettingsTsuzukiProvidersDefaultSkinScreen()"
        tracking shouldNotContain "SettingsTsuzukiProvidersScreen()"
    }

    @Test
    fun `search empty state stays owned by metadata integrations`() {
        val search = readSource("search/TsuzukiSearchScreen.kt")

        search shouldContain "onOpenIntegrations"
        search shouldContain "tsuzuki_search_configure_integrations"
        search shouldNotContain "tsuzuki_search_configure_providers"
    }

    @Test
    fun `search compact cards use the shared cropped standard cover without an atmosphere layer`() {
        val search = readSource("search/TsuzukiSearchScreen.kt")
        val compactCard = search.substringAfter("internal fun SearchCompactCard(").substringBefore("\n@OptIn")
        val artwork = sourceBlockStartingAt(search, "internal fun SearchCompactArtwork(")
        val cover = readSource("components/TsuzukiDefaultSkinCover.kt")
        val searchRow = sourceBlockStartingAt(search, "private fun SearchResultRow(")

        compactCard shouldContain ".width(TsuzukiDefaultSkinCoverSize.Standard.width)"
        compactCard shouldContain "SearchCompactArtwork("
        artwork shouldContain "TsuzukiDefaultSkinCover("
        artwork shouldContain "contentDescription = title"
        artwork shouldNotContain "ContentScale.Fit"
        artwork shouldNotContain "DecorativeSearchArtwork("
        artwork shouldNotContain "onAtmosphereLoadEvent ="
        cover shouldContain "MangaCoverFrame("
        cover shouldContain "ContentScale.Crop"
        cover shouldContain "DefaultSkinShape.WorkCard"
        cover shouldNotContain "DefaultSkinShape.Control"
        searchRow shouldContain "shape = DefaultSkinShape.WorkCard"
        cover shouldContain "TSUZUKI_DEFAULT_SKIN_COVER_ASPECT_RATIO"
        artwork shouldNotContain "onClick ="
        artwork shouldNotContain ".clickable("
        readMangaCoverSource() shouldContain "Book(2f / 3f)"
    }

    @Test
    fun `catalog and library covers use the shared standard and compact variants`() {
        val collections = readSource("collections/CollectionBrowseScreens.kt")
        val catalogTile = sourceBlockStartingAt(collections, "internal fun CatalogGridItem(")
        val library = readSource("library/CanonicalLibraryScreen.kt")
        val libraryList = sourceBlockStartingAt(library, "private fun CanonicalLibraryList(")

        catalogTile shouldContain "TsuzukiDefaultSkinCoverSize.Grid"
        catalogTile shouldContain "contentAlignment = Alignment.TopCenter"
        catalogTile shouldContain "propagateMinConstraints = false"
        catalogTile shouldContain "Modifier.fillMaxWidth()"
        collections shouldContain "GridCells.Fixed(defaultSkinWorkGridColumnCount(maxWidth))"
        libraryList shouldContain "GridCells.Fixed(defaultSkinWorkGridColumnCount(maxWidth))"
        libraryList shouldContain "TsuzukiDefaultSkinCoverSize.Grid"
        library shouldContain "DefaultSkinHeldMenuHost {"
        libraryList shouldContain ".defaultSkinHeldMenuClickable("
        libraryList shouldContain "onRead?.let { read ->"
        libraryList shouldContain "onOpenItem(item)"
        libraryList shouldContain "item.coverUrl ?: item.sourceCover ?: item.localCoverUrl"
        libraryList shouldContain "fallbackData = listOf(item.sourceCover, item.sourceCover?.url, item.localCoverUrl)"
        libraryList shouldContain "item.startYear"
        libraryList shouldContain "maxLines = 2"
        libraryList shouldContain "Modifier.fillMaxWidth()"
        libraryList shouldNotContain "item.status"
        libraryList shouldNotContain "item.format"
        libraryList shouldNotContain "item.categories"
        libraryList shouldNotContain "ResolveCanonicalMetadata"
        libraryList shouldNotContain "MangaCover.Book("
    }

    @Test
    fun `root navigation shows icons and transient contextual labels with accessible tabs`() {
        val navigation = readSource("components/TsuzukiRootNavigation.kt")
        navigation shouldContain "animateColorAsState("
        navigation shouldContain ".widthIn(max = if (overlay) 480.dp else ROOT_NAVIGATION_GROUP_WIDTH.dp)"
        navigation shouldContain "ROOT_NAVIGATION_GROUP_WIDTH = 288"
        navigation shouldContain "horizontalAlignment = Alignment.CenterHorizontally"
        navigation shouldContain ".size(width = 58.dp, height = 36.dp)"
        navigation shouldContain ".background(indicatorColor, DefaultSkinShape.Pill)"
        navigation shouldContain "targetValue = if (selected) colors.surfaceMuted else Color.Transparent"
        navigation shouldContain ".selectable(selected = selected, role = Role.Tab, onClick = onClick)"
        navigation shouldContain ".semantics { contentDescription = label }"
        navigation shouldContain ".selectableGroup()"
        navigation shouldContain "if (visible)"
        navigation shouldContain "Popup("
        navigation shouldContain "shape = DefaultSkinShape.Pill"
        navigation shouldContain "Text(label, style = MaterialTheme.typography.labelLarge, maxLines = 1)"
        navigation shouldContain "awaitEachGesture"
        navigation shouldContain "preview.active = target"
        navigation shouldContain "preview.pointer = change.position"
        navigation shouldContain "preview.pointer = null"
        navigation shouldContain "preview.indicatorCenterX()"
        navigation shouldContain "preview?.tooltipOffsetX(key)"
        navigation shouldContain "if (movingIndicator) Modifier"
        navigation shouldContain "preview.select(target)"
        navigation shouldContain "preview.active = null"
        navigation shouldContain "NavigationRail("
        navigation shouldContain "NavigationSuiteScaffoldLayout("
        navigation shouldContain "consumeWindowInsets(consumedInsets)"
        navigation shouldContain "state.currentValue == NavigationSuiteScaffoldValue.Hidden"
        navigation shouldNotContain "labelContent()"
        navigation shouldNotContain "HorizontalDivider("
    }

    @Test
    fun `root contextual headers share geometry without owning search state`() {
        val shared = readSource("components/DefaultSkinNavigationHeader.kt")
        val search = readSource("search/TsuzukiSearchScreen.kt")
        val library = readSource("library/CanonicalLibraryScreen.kt")
        val profile = readSource("profile/TsuzukiProfileScreen.kt")
        shared shouldContain "fun DefaultSkinContextHeader("
        shared shouldContain "Arrangement.spacedBy(DefaultSkinSpacing.ActionGap)"
        shared shouldContain "heightIn(min = 48.dp)"
        search shouldContain "DefaultSkinContextHeader("
        search shouldContain "DefaultSkinSearchSurface("
        library shouldContain "DefaultSkinContextHeader("
        library shouldContain "DefaultSkinSearchSurface("
        profile shouldContain "DefaultSkinContextHeader("
        profile shouldContain "DefaultSkinToolbarAction(onClick = onSettings)"
        search shouldContain "KeyboardActions(onSearch = { onSearch(query) })"
        library shouldContain "BackHandler(enabled = query != null) { onQueryChange(null) }"
    }

    @Test
    fun `content panels use skin actions without changing exact edition selection`() {
        val selector = readSource("content/ContentOptionSelectorSheet.kt")
        val binding = readSource("content/ContentBindingLinkSheet.kt")
        selector shouldContain "DefaultSkinSheetHeader("
        selector shouldContain "DefaultSkinListSurface"
        selector shouldContain "DefaultSkinListActionRow(onClick = onClick, showDivider = showDivider)"
        selector shouldContain "key = { _, item -> item.option.key }"
        selector shouldContain "onClick = { onSelect(item) }"
        selector shouldContain "onClick = onCancel"
        selector shouldContain "additionalSourcesAction(state, onFindOrAddSource)"
        selector shouldNotContain "OutlinedButton("
        binding shouldContain "DefaultSkinSheetHeader("
        binding shouldContain "onClick = onSearchMore"
        binding shouldContain "enabled = !state.isConfirming"
        binding shouldContain "onClick = { onConfirmCandidate(item) }"
        binding shouldContain "state.remainingSourceCount > 0"
        binding shouldContain "MR.strings.tsuzuki_content_panel_link_confirm"
        binding shouldNotContain "TextButton("
        binding shouldNotContain "ListItem("
        binding shouldContain "DefaultSkinListSurface"
        binding shouldContain "onClick = { onSelectAddon(addon.id) }"
        binding shouldContain "item.candidate.sourceId.toString()"
        binding shouldContain "candidate.sourceUrl"
        binding shouldContain "candidate.sourceName + \" · \" + candidate.language"
    }

    @Test
    fun `catalog genre subpanel preserves independent scroll and immediate facet updates`() {
        val filters = readSource("components/CatalogViewFilters.kt")
        val controls = readSource("components/DefaultSkinPanelControls.kt")
        filters shouldContain "var showGenres by rememberSaveable"
        filters shouldContain "val rootScroll = rememberScrollState()"
        filters shouldContain "val genreScroll = rememberScrollState()"
        filters shouldContain "var genreQuery by rememberSaveable"
        filters shouldContain "native.contains(term, ignoreCase = true)"
        filters shouldContain "label.contains(term, ignoreCase = true)"
        filters shouldContain "DefaultSkinSelectorChevron()"
        filters shouldContain "filters.genres - genre"
        filters shouldContain "remember(showGenres) { Animatable(0.8f) }"
        filters shouldContain "panelReveal.animateTo(1f, animationSpec = tween(durationMillis = 160))"
        filters shouldContain ".graphicsLayer { alpha = panelReveal.value }"
        filters shouldNotContain "AnimatedContent("
        filters shouldContain "verticalScroll(rootScroll)"
        filters shouldContain "verticalScroll(genreScroll)"
        filters shouldContain "onClick = { showGenres = true }"
        filters shouldContain "{ showGenres = false }"
        filters shouldContain "onChange(filters.copy(genres = filters.genres.toggled(genre)))"
        filters shouldContain "onChange(CatalogViewFilters())"
        filters shouldContain "onClick = onDismiss"
        controls shouldContain "BackHandler(enabled = onBack != null)"
        controls shouldContain "DefaultSkinSecondaryHeader(title = title, onBack = onBack, actions = actions)"
    }

    @Test
    fun `catalog search expands its existing field without duplicating the filter action`() {
        val search = readSource("search/TsuzukiSearchScreen.kt")
        val field = sourceBlockStartingAt(search, "private fun SearchField(")
        search shouldContain "if (!searchFocused && filtersAvailable)"
        search shouldContain "onFocusChange = { searchFocused = it }"
        field shouldContain ".onFocusChanged { onFocusChange(it.isFocused) }"
        field shouldContain ".animateContentSize()"
        field shouldContain "if (focused)"
        field shouldContain "SearchFilterAction(active = filtersActive, onClick = onShowFilters)"
        field shouldContain "KeyboardActions(onSearch = { onSearch(query) })"
        field shouldContain "enabled = query.isNotBlank()"
        field shouldContain "filled = false"
        field shouldContain "horizontalArrangement = Arrangement.SpaceBetween"
        val collapsed = sourceBlockStartingAt(field, "if (!focused)")
        collapsed shouldContain "R.drawable.ic_search_24dp"
        val expanded = sourceBlockStartingAt(field, "if (focused)")
        expanded shouldContain "DefaultSkinToolbarAction(onClick = onClear, filled = false)"
        expanded shouldContain "SearchFilterAction(active = filtersActive, onClick = onShowFilters)"
        field shouldContain "if (!focused && query.isNotEmpty())"
        val searchAction = field.indexOf("onClick = { onSearch(query) }")
        val filterAction = field.indexOf("SearchFilterAction(active = filtersActive")
        check(searchAction >= 0 && filterAction > searchAction)
        field shouldContain "onClick = { onSearch(query) }"
        field shouldContain "onValueChange = onQueryChange"
        field shouldNotContain "IconButton(onClick = onClear)"
        val collapsedClear = sourceBlockStartingAt(field, "if (!focused && query.isNotEmpty())")
        collapsedClear shouldContain "DefaultSkinToolbarAction(onClick = onClear, filled = false)"
        val expandedClear = sourceBlockStartingAt(expanded, "if (query.isNotEmpty())")
        expandedClear shouldContain "DefaultSkinToolbarAction(onClick = onClear, filled = false)"
        val expandedFilters = sourceBlockStartingAt(expanded, "if (filtersAvailable)")
        expandedFilters shouldContain "SearchFilterAction(active = filtersActive, onClick = onShowFilters)"
    }

    @Test
    fun `recent searches share one surface and retain access to every stored query`() {
        val search = readSource("search/TsuzukiSearchScreen.kt")
        val recent = sourceBlockStartingAt(search, "private fun RecentSearches(")
        val surfaces = readSource("components/DefaultSkinSurfaces.kt")
        recent shouldContain "DefaultSkinListSurface("
        recent shouldContain "DefaultSkinListActionRow("
        recent shouldContain "if (expanded) searches else searches.take(3)"
        recent shouldContain "searches.size > 3"
        recent shouldContain "onClick = { onSearch(search) }"
        recent shouldContain "onClick = { expanded = !expanded }"
        recent shouldContain "DefaultSkinToolbarAction(onClick = onClear)"
        recent shouldNotContain "LazyRow("
        surfaces shouldContain ".heightIn(min = 48.dp)"
        surfaces shouldContain ".clickable(enabled = enabled, role = Role.Button, onClick = onClick)"
    }

    @Test
    fun `recent search feedback waits for confirmed empty history`() {
        val search = readSource("search/TsuzukiSearchScreen.kt")
        val surfaces = readSource("components/DefaultSkinSurfaces.kt")
        search shouldContain "snackbarHost = { DefaultSkinFeedbackHost(feedbackHostState) }"
        search shouldContain "is SearchState.Discover -> state.recentSearches.isEmpty()"
        search shouldContain "is SearchState.NeedsIntegration -> state.recentSearches.isEmpty()"
        search shouldContain "if (awaitingRecentClear && recentClearConfirmed)"
        search shouldContain "feedbackHostState.showSnackbar(recentClearedMessage)"
        search shouldContain "feedbackHostState.currentSnackbarData?.dismiss()"
        search shouldContain "cancelRecentClearFeedback()"
        search shouldContain "awaitingRecentClear = true"
        search shouldContain "onClearRecent()"
        surfaces shouldContain "fun DefaultSkinFeedbackHost("
        surfaces shouldContain "SnackbarHost("
        surfaces shouldContain "snackbarData = data"
    }

    @Test
    fun `canonical chapter adoption keeps explicit consent and skin dialogs`() {
        val source = readFirst(
            Path.of("src/main/java/eu/kanade/tachiyomi/ui/tsuzuki/detail/CanonicalTitleScreen.kt"),
            Path.of("app/src/main/java/eu/kanade/tachiyomi/ui/tsuzuki/detail/CanonicalTitleScreen.kt"),
        )
        source shouldContain "DefaultSkinDialog("
        source shouldNotContain "AlertDialog("
        source shouldContain "enabled = !adoptionState.importingEpub"
        source shouldContain "adoptionModel.preview(scope, selectedCandidates.sorted())"
        source shouldContain "PreviewUserAdoptedInventory.MAX_SELECTION"
        source shouldContain "remember(ready.fingerprint)"
        source shouldContain "enabled = acknowledged && !adoptionState.adopting"
        source shouldContain "adoptionModel.confirm(canonicalTitleId)"
        source shouldContain "unit.provenance.exactRevision"
        source shouldContain "loaded?.title?.displayTitle ?: canonicalTitleId"
        source shouldContain "MR.strings.tsuzuki_adoption_skin_notice"
        source shouldContain "Modifier.defaultSkinValuePill(defaultSkinColors().surfaceMuted)"
        source shouldContain "MR.strings.tsuzuki_adoption_skin_ack"
        source shouldContain "MR.strings.tsuzuki_adoption_skin_failure_body"
        source shouldContain "page.nextCursor != null"
    }

    @Test
    fun `navigation rows omit decorative arrows while retaining functional controls`() {
        val settings = readSettingsComponentSource("SettingsPresentation.kt")
        val builder = readSource("collections/ListBuilderScreen.kt")
        val filters = readSource("components/CatalogViewFilters.kt")
        val header = readSource("components/DefaultSkinNavigationHeader.kt")
        settings shouldContain "showChevron: Boolean = false"
        settings shouldContain ".clickable(role = Role.Button, onClick = onClick)"
        builder shouldNotContain "DefaultSkinChevron()"
        builder shouldContain "DefaultSkinSelectorChevron()"
        builder shouldContain "onClick = onAdvanced"
        filters shouldNotContain "DefaultSkinChevron()"
        filters shouldContain "onClick = { showGenres = true }"
        trackingService() shouldNotContain "DefaultSkinChevron()"
        readSettingsSource("SettingsTsuzukiIntegrationsScreen.kt") shouldNotContain
            "MaterialSymbols.AutoMirroredRounded.ArrowRight"
        header shouldContain "MaterialSymbols.AutoMirroredRounded.ArrowBack"
        header shouldContain "fun DefaultSkinSortDirectionAction("
    }

    @Test
    fun `sync choices remain explicit and equally weighted in the default skin`() {
        val sync = readSettingsSource("SettingsTsuzukiSyncScreen.kt")
        val conflicts = readSource("sync/SyncConflictResolutionScreen.kt")
        sync shouldContain "SettingsPageHeader("
        sync shouldContain "DateFormat.getDateTimeInstance().format(Date(it))"
        sync shouldContain "onClick = screenModel::syncNow"
        sync shouldContain "onClick = screenModel::refreshDiagnostics"
        conflicts shouldContain "SyncConflictSide("
        conflicts shouldContain "onResolve(stored, SyncConflictResolutionChoice.KEEP_LOCAL)"
        conflicts shouldContain "onResolve(stored, SyncConflictResolutionChoice.KEEP_REMOTE)"
        conflicts shouldContain "enabled = resolvingConflictKey == null"
        conflicts shouldContain "is SyncConflictValue.Present -> value.toString()"
        conflicts shouldNotContain "DefaultSkinPrimaryButton("
        conflicts shouldNotContain "OutlinedButton("
    }

    @Test
    fun `quick collection builder follows identity source sort filters and preview order`() {
        val source = readSource("collections/ListBuilderScreen.kt")
            .substringAfter("private fun QuickListBuilder(")
            .substringBefore("private fun ListBuilderPreviewSection(")
        val sections = listOf("basic", "source", "sort", "quick_filters", "advanced", "active_filters", "preview")
            .map { source.indexOf("item(key = \"$it\")") }
        sections.all { it >= 0 } shouldBe true
        sections shouldBe sections.sorted()
        source shouldContain "MR.strings.tsuzuki_list_builder_group_identity"
        source shouldContain "key(capability.id)"
        source shouldContain "onSelect = onProviderSelect"
        source shouldContain "onClick = onAdvanced"
        source shouldContain "if (!editor.filtersEditable)"
        source shouldNotContain "DefaultSkinChevron()"
    }

    @Test
    fun `Home shows an empty message only after discovery completes and all modules are absent`() {
        val home = readSource("home/TsuzukiHomeScreen.kt")
        home shouldContain "if (!state.isLoading && heroes.isEmpty() && !previousModuleExists)"
        home shouldContain "item(key = \"home_empty\")"
        home shouldContain "MR.strings.tsuzuki_home_empty_title"
        home shouldContain "MR.strings.tsuzuki_home_empty_description"
        home shouldContain "MR.strings.tsuzuki_home_action_discover"
        home shouldContain "MR.strings.tsuzuki_home_action_create_collection"
        home shouldContain "onClick = discover"
        home shouldContain "onClick = create"
        val collections = readSource("collections/CollectionsScreen.kt")
        collections shouldContain "rememberSaveable { mutableStateOf(initialCreateCollection) }"
        collections shouldContain "if (readyState != null && initialCreatePending)"
        collections shouldContain "editor = EditorDialog.CreateCollection"
        collections shouldContain "initialCreatePending = false"
    }

    @Test
    fun `folder filters distinguish loaded page misses and preserve pagination`() {
        val browse = readSource("collections/CollectionBrowseScreens.kt")
        browse shouldContain "val filtered = filters.active || query.isNotBlank()"
        browse shouldContain "MR.strings.tsuzuki_browse_filtered_page_empty"
        browse shouldContain "MR.strings.tsuzuki_browse_filtered_empty"
        browse shouldContain "onClick = onClearView"
        browse shouldContain "filters = CatalogViewFilters()"
        browse shouldContain "content.hasMore || content.pageLoadFailed || content.isLoadingMore"
        browse shouldContain "onClick = onLoadMore"
        browse shouldContain "page?.items.orEmpty().filter { filters.matches(it, query) }"
    }

    @Test
    fun `appearance catalog exposes a work-card radius without changing generic surfaces`() {
        val appearance = readSettingsSource("SettingsAppearanceScreen.kt")
        val theme = readFirst(
            Path.of("src/main/java/eu/kanade/presentation/theme/TachiyomiTheme.kt"),
            Path.of("app/src/main/java/eu/kanade/presentation/theme/TachiyomiTheme.kt"),
        )
        val primitives = readSource("components/DefaultSkinPrimitives.kt")
        val surfaces = readSource("components/DefaultSkinSurfaces.kt")
        val mangaCover = readMangaCoverSource()
        val search = readSource("search/TsuzukiSearchScreen.kt")
        val searchRow = sourceBlockStartingAt(search, "private fun SearchResultRow(")
        val searchArtwork = sourceBlockStartingAt(search, "internal fun SearchCompactArtwork(")
        val collections = readSource("collections/CollectionBrowseScreens.kt")
        val library = readSource("library/CanonicalLibraryScreen.kt")
        val collectionArtwork = readSource("collections/CollectionArtworkEditor.kt")
        val continueReading = readSource("components/DefaultSkinContinueReadingCard.kt")
        val catalog = readSource("catalog/CatalogItemCard.kt")
        val cover = readSource("components/TsuzukiDefaultSkinCover.kt")
        val home = readSource("home/TsuzukiHomeScreen.kt")

        appearance shouldContain "getCatalogGroup(uiPreferences = uiPreferences)"
        appearance shouldContain "uiPreferences.customCatalogTitles"
        appearance shouldContain "uiPreferences.workCardCornerRadius"
        appearance shouldContain "Preference.PreferenceItem.CustomPreference("
        appearance shouldContain "workCardRadiusPresets = listOf(0, 4, 8, 12, 16)"
        appearance shouldContain "DefaultSkinChoiceChip("
        appearance shouldNotContain "Preference.PreferenceItem.SliderPreference("
        appearance shouldNotContain "preference = uiPreferences.catalogLandscapeMode"
        appearance shouldContain "preference = uiPreferences.collectionPosterWidth"
        theme shouldContain "workCardCornerRadius = workCardCornerRadius"
        theme shouldContain "workCardCornerRadius: Int = 12"
        theme shouldContain "LocalWorkCardShape provides RoundedCornerShape(workCardCornerRadius.dp)"
        theme shouldNotContain "MaterialTheme.shapes"
        primitives shouldContain "val Card: Shape = RoundedCornerShape(18.dp)"
        primitives shouldContain "val Control = RoundedCornerShape(14.dp)"
        primitives shouldContain "val WorkCard: Shape"
        primitives shouldContain "@Composable get() = LocalWorkCardShape.current"
        val genericCard = sourceBlockStartingAt(primitives, "fun DefaultSkinCard(")
        primitives shouldContain "shape: Shape = DefaultSkinShape.Card"
        genericCard shouldContain "shape = shape"
        surfaces shouldContain "shape: Shape = DefaultSkinShape.Card"
        surfaces shouldNotContain "DefaultSkinShape.WorkCard"
        searchRow shouldContain "shape = DefaultSkinShape.WorkCard"
        searchArtwork shouldContain "TsuzukiDefaultSkinCover("
        collections shouldContain "TsuzukiDefaultSkinCover("
        library shouldContain "TsuzukiDefaultSkinCover("
        collectionArtwork shouldContain "shape = DefaultSkinShape.Card"
        home shouldContain ".clip(DefaultSkinShape.Card)"
        continueReading shouldContain "shape = DefaultSkinShape.WorkCard"
        catalog shouldContain "shape = DefaultSkinShape.WorkCard"
        cover shouldContain "shape = DefaultSkinShape.WorkCard"
        cover shouldNotContain "DefaultSkinShape.Control"
        mangaCover.substringBefore("internal fun MangaCoverFrame(") shouldContain
            "shape: Shape = DefaultSkinShape.WorkCard"
        mangaCover.substringAfter("internal fun MangaCoverFrame(") shouldContain
            "shape: Shape = MaterialTheme.shapes.extraSmall"
        home shouldContain "enabled = customTitlesEnabled"
        home shouldContain "effectiveHomeFolderTileFormat(folder.tileFormat, landscapeMode)"
        home shouldContain "internal fun effectiveHomeFolderTileFormat("
    }

    @Test
    fun `diagnostic and database deletion require explicit canonical confirmation`() {
        val logs = readSettingsSource("SettingsTsuzukiLogsScreen.kt")
        val database = readSettingsSource("advanced/ClearDatabaseScreen.kt")
        logs shouldContain "if (showClearConfirmation)"
        logs shouldContain "DefaultSkinDialog("
        logs shouldContain "crashLogUtil.clearLogs()"
        logs shouldContain "MR.strings.tsuzuki_logs_clear_confirm_message"
        logs shouldNotContain "AlertDialog("
        database shouldContain "if (s.showConfirmation)"
        database shouldContain "DefaultSkinDialog("
        database shouldContain "SettingsPageHeader("
        database shouldContain "DefaultSkinToolbarAction(onClick = viewModel::selectAll)"
        database shouldContain "DefaultSkinToolbarAction(onClick = viewModel::invertSelection)"
        database shouldContain "enabled = s.selection.isNotEmpty()"
        database shouldContain "onClick = viewModel::showConfirmation"
        database shouldContain "SettingsPreferenceSwitchIndicator(checked = keepReadManga, enabled = true)"
        database shouldContain "PreferenceCheckboxIndicator(selected = isSelected, enabled = true)"
        database shouldContain "role = Role.Switch"
        database shouldContain "role = Role.Checkbox"
        database shouldContain "items(s.items, key = { it.id })"
        database shouldNotContain "LazyColumnWithAction("
        database shouldNotContain "AppBar("
        database shouldContain "mutableStateOf(true)"
        database shouldContain "MR.strings.clear_database_history_warning"
        database shouldContain "viewModel.removeMangaBySourceId(keepReadManga)"
        database shouldContain "onClick = viewModel::hideConfirmation"
        database shouldNotContain "AlertDialog("
    }

    @Test
    fun `diagnostics preserve raw technical output with canonical copy controls`() {
        val worker = readSettingsSource("debug/WorkerInfoScreen.kt")
        val schema = readSettingsSource("debug/BackupSchemaScreen.kt")
        listOf(worker, schema).forEach { source ->
            source shouldContain "SettingsPageHeader("
            source shouldContain "DefaultSkinToolbarAction("
            source shouldContain "MR.strings.action_copy_to_clipboard"
            source shouldContain "FontFamily.Monospace"
            source shouldContain "softWrap = false"
            source shouldNotContain "AppBar("
        }
        worker shouldContain "context.copyToClipboard(TITLE, enqueued + finished + running)"
        worker shouldContain "WorkQuery.fromStates(WorkInfo.State.RUNNING)"
        schema shouldContain "context.copyToClipboard(TITLE, schema)"
        schema shouldContain "ProtoBufSchemaGenerator.generateSchemaText(Backup.serializer().descriptor)"
    }

    @Test
    fun `filter actions distinguish applied filters without changing their callbacks`() {
        val toolbar = readSource("components/DefaultSkinNavigationHeader.kt")
        val search = readSource("search/TsuzukiSearchScreen.kt")
        val browse = readSource("collections/CollectionBrowseScreens.kt")
        toolbar shouldContain "emphasized: Boolean = false"
        toolbar shouldContain "emphasized && enabled -> colors.accent"
        toolbar shouldContain "!filled -> Color.Transparent"
        toolbar shouldContain "modifier.size(48.dp)"
        toolbar shouldContain "semantics { stateDescription = description }"
        toolbar shouldContain "MR.strings.tsuzuki_filter_state_active"
        toolbar shouldContain "MR.strings.tsuzuki_filter_state_inactive"
        val filter = sourceBlockStartingAt(search, "private fun SearchFilterAction(")
        filter shouldContain "onClick = onClick"
        filter shouldContain "emphasized = active"
        filter shouldContain "Modifier.defaultSkinFilterState(active)"
        filter shouldContain "tint = if (active) colors.onAccent else colors.foreground"
        browse shouldContain "onClick = { showFilters = true }"
        browse shouldContain "emphasized = filters.active"
        browse shouldContain "Modifier.defaultSkinFilterState(filters.active)"
        browse shouldContain "tint = if (filters.active) colors.onAccent else colors.foreground"
    }

    @Test
    fun `profile identity never exposes email and home folders use real available data`() {
        val profile = readSource("profile/TsuzukiProfileScreen.kt")
        val home = readSource("home/TsuzukiHomeScreen.kt")
        profile shouldContain "displayName = snapshot?.displayName"
        profile shouldContain "displayName?.takeIf(String::isNotBlank)"
        profile shouldContain "MR.strings.tsuzuki_profile_skin_account"
        profile shouldNotContain "account.account.email"
        profile shouldNotContain "text = account.email"
        profile shouldContain "snapshot.reading.currentlyReading"
        profile shouldContain "snapshot.reading.pagesRead?.let"
        profile shouldContain "onClick = onAccount"
        home shouldContain "text = folder.title"
        home shouldContain "onClick = { onFolder(folder.folderId) }"
        val tile = sourceBlockStartingAt(home, "private fun CollectionHomeSection(")
        tile shouldContain "Brush.linearGradient("
        val outerTile = tile.substringAfter("Column(").substringBefore("Box(")
        outerTile shouldNotContain ".clip("
        val artwork = tile.substringAfter("Box(").substringBefore("if (showTitle)")
        artwork shouldContain ".clip(DefaultSkinShape.Card)"
        tile shouldContain ".clickable(role = Role.Button, onClick = { onFolder(folder.folderId) })"
        tile shouldNotContain "MaterialSymbols.Rounded.Folder"
        tile shouldNotContain "DefaultSkinCard("
        tile shouldContain "val showTitle = !folder.hideTitle || !coverLoaded"
        tile shouldContain "if (showTitle)"
        tile shouldNotContain "if (showTitle && coverLoaded)"
        tile shouldContain "if (!showTitle) contentDescription = folder.title"
        home shouldContain "DefaultSkinContinueReadingCard("
    }

    @Test
    fun `editorial details group facts and expand tags without discarding them`() {
        val hero = readSource("detail/CanonicalDetailsHero.kt")
        val details = readSource("detail/CanonicalTitleDetailScreen.kt")
        val editorial = hero.substringAfter("internal fun DetailsEditorial(")
        editorial shouldContain "tags.take(EDITORIAL_TAG_PREVIEW_LIMIT)"
        editorial shouldContain "if (tagsExpanded) tags else"
        editorial shouldContain "onClick = { tagsExpanded = !tagsExpanded }"
        editorial shouldContain "state.tags.map(String::trim)"
        editorial shouldContain "publication.forEachIndexed"
        editorial shouldContain "DefaultSkinCard"
        editorial shouldContain "EditorialTags("
        editorial shouldContain "FlowRow("
        val modes = details.substringAfter("private fun DetailsModes(").substringBefore("private fun DetailsToolbar(")
        modes shouldContain "DefaultSkinPanelTabs("
        modes shouldContain "refreshing = refreshing"
        modes shouldContain "null -> -1"
        modes shouldContain "disabledIndices = buildSet"
        details shouldContain "null -> Unit"
        details shouldContain "PaddingValues(bottom = if (mode == null) 0.dp else 24.dp)"
        details shouldContain "availableDetailsMode(requestedMode, hasChapters, hasEditorial)"
        hero shouldNotContain "MR.strings.tsuzuki_details_editorial_empty"
        hero shouldNotContain "LinearProgressIndicator("
        modes shouldContain "CanonicalDetailsLowerAction.EDITORIAL else CanonicalDetailsLowerAction.CHAPTERS"
        modes shouldNotContain "HorizontalDivider("
    }

    @Test
    fun `submitted search uses vertical results while discovery retains compact artwork`() {
        val search = readSource("search/TsuzukiSearchScreen.kt")
        val results = search.substringAfter("private fun LazyListScope.catalogItems(")
            .substringBefore("internal fun SearchCompactCard(")
        results shouldContain "groups.forEach"
        results shouldContain "items = groupedItems"
        results shouldContain "SearchResultRow("
        results shouldContain "item.preferredDisplayTitle()"
        results shouldContain "defaultSkinSearchHighlight(title, highlightQuery)"
        results shouldContain "TsuzukiRatingSummary("
        results shouldContain "tsuzukiRating = item.tsuzukiRating"
        results shouldContain "providerRatings = item.ratingSummaryEntries()"
        results shouldNotContain "LazyRow("
        search.replace(Regex("\\s+"), " ") shouldContain
            "resultGroups.filter { effectiveFormat == null || it.first == effectiveFormat }"
        search shouldContain "secondaryNumberedSearchResults(state.query, visibleItems)"
        search shouldContain "secondaryUnrelatedSearchResults(state.query, visibleItems)"
        search shouldContain "onClick = { selectedFormat = null }"
        search shouldContain "SearchCompactCard("
        search shouldContain "onClick = { onResultClick(item) }"
        search shouldContain ".searchWorkActions(onClick, onSave)"
        search shouldContain "filters.matches(it)"
    }

    @Test
    fun `all rating surfaces use the shared summary and preserve provider provenance`() {
        val catalog = readSource("catalog/CatalogItemCard.kt")
        val sheet = readSource("catalog/CatalogItemDetailSheet.kt")
        val search = readSource("search/TsuzukiSearchScreen.kt")
        val summary = readSource("integration/TsuzukiRatingSummary.kt")
        listOf(catalog, sheet, search).forEach { surface ->
            surface shouldContain "TsuzukiRatingSummary("
            surface shouldContain "tsuzukiRating = item.tsuzukiRating"
            surface shouldContain "providerRatings = item.ratingSummaryEntries()"
        }
        summary shouldContain "scores.ifEmpty { listOfNotNull(score) }"
        summary shouldContain "ratingScaleLabel(primary.providerId, primary.value, primary.maxValue)"
        summary shouldContain "ratingScaleLabel(entry.providerId, entry.value, entry.maxValue)"
        summary shouldContain "48.dp"
        summary shouldNotContain "defaultSkinValuePill("
        summary shouldNotContain ".background("
        summary shouldNotContain "DefaultSkinCard("
    }

    @Test
    fun `collection folders and list tabs preserve hierarchy and real list identity`() {
        val browse = readSource("collections/CollectionBrowseScreens.kt")
        browse shouldContain "onClick = { onFolder(folder.folderId) }"
        browse shouldContain "onEdit = onEditFolder?.let { edit -> { edit(folder.folderId) } }"
        browse shouldContain "BrowseFolderDirectory(state.folder.childFolders, onChildFolder)"
        browse shouldContain "BrowseFolderDirectory(state.collection.folders, onFolder, onEditFolder)"
        val admin = readSource("collections/CollectionsScreen.kt")
        admin shouldContain "it.collection.id == target.collectionId && it.collection.origin == CollectionOrigin.USER"
        admin shouldContain "it.folder.id == directEditor.folderId"
        admin shouldContain "onClose = closeEditor"
        browse shouldContain "state.collection.folders.size"
        val directory = sourceBlockStartingAt(browse, "private fun BrowseFolderDirectory(")
        directory shouldContain "HorizontalDivider("
        directory shouldContain "key(folder.folderId)"
        browse shouldContain "if (!direct && state.folder.childFolders.isNotEmpty())"
        browse shouldContain "tabs.size in 2..3"
        browse shouldContain "DefaultSkinPanelTabs("
        browse shouldContain "if (state.showAllTab && onSelectAll != null) add(null to allLabel)"
        browse shouldContain "enabledLists.forEach { add(it.id to it.title) }"
        browse shouldContain "selectTab(tabs[index].first)"
        browse shouldContain "items(tabs, key = { (id, _) ->"
        browse shouldContain "onSelectList(id)"
        browse shouldContain "GridCells.Fixed(defaultSkinWorkGridColumnCount(maxWidth))"
        browse shouldContain "content.hasMore || content.pageLoadFailed || content.isLoadingMore"
    }

    @Test
    fun `contextual chapters use compact rows and preserve canonical progress and actions`() {
        val source = readSource("detail/CanonicalDetailsChapterComponents.kt")
        val preview = source.substringAfter("internal fun ContextualChapterRail(")
            .substringBefore("internal fun DetailsChapterRow(")
        preview shouldContain "contextualChapters(state.chapters, state.activeChapterId)"
        preview shouldContain "DefaultSkinListSurface("
        preview shouldContain "onClick = { onOpen(item.chapter.id) }"
        preview shouldContain "stateDescription = description"
        preview shouldContain "CanonicalChapterProgressState.READ"
        preview shouldContain "MR.strings.tsuzuki_details_partial"
        preview shouldContain "onClick = onAll"
        preview shouldContain "if (chapters.isEmpty()) return"
        preview shouldNotContain "MR.strings.tsuzuki_details_no_chapters"
        preview shouldNotContain "LazyRow("
        val row = sourceBlockStartingAt(source, "internal fun DetailsChapterRow(")
        row shouldContain "heightIn(min = 56.dp)"
        row shouldContain "padding(horizontal = 12.dp, vertical = 8.dp)"
        row shouldContain "CanonicalChapterConfirmation.CONFLICTED"
        row shouldContain "PartialChapterMarker()"
        source shouldContain "enabled = !item.downloaded && !downloading"
        source shouldContain "onClick = { onDownload(item.chapter.id) }"
        val details = readSource("detail/CanonicalTitleDetailScreen.kt")
        details shouldContain "if (onSources != null || onInventory != null)"
        details shouldContain "MR.strings.tsuzuki_editorial_skin_advanced"
        details shouldContain "state.metadataSources.forEachIndexed"
    }

    @Test
    fun `inventory groups source evidence without changing provenance or review gating`() {
        val details = readSource("detail/CanonicalTitleDetailScreen.kt")
        details shouldContain "InventorySourceCard(source, onReviewCandidates)"
        val card = details.substringAfter("private fun InventorySourceCard(")
            .substringBefore("@Composable")
        card shouldContain "DefaultSkinCard("
        card shouldContain "source.scope.externalWorkId"
        card shouldContain "source.scope.editionIdentityVerified"
        card shouldContain "source.latestAttemptOutcomes"
        card shouldContain "source.numberedReleaseCandidates.forEach"
        card shouldContain "source.declaredTotals.sorted()"
        card shouldContain "source.candidateObservations > 0"
        card shouldContain "!source.scope.editionKey.isNullOrBlank()"
        card shouldContain "!source.scope.language.isNullOrBlank()"
        card shouldContain "onClick = { onReviewCandidates(source) }"
    }

    @Test
    fun `profile tracking summary uses only observed connected services`() {
        val profile = readSource("profile/TsuzukiProfileScreen.kt")
        val summary = profile.substringAfter("private fun TrackingSummary(")
        summary shouldContain "trackers.filter { it.isLoggedIn }"
        summary shouldContain "connectedTrackers.forEach"
        summary shouldContain "text = tracker.name"
        summary shouldContain "connectedTrackers.size"
        summary shouldContain "trackers.size"
        summary shouldContain "onClick = onClick"
        summary shouldNotContain "connectedNames"
    }

    @Test
    fun `content grids preserve display identity and do not invent publication years`() {
        val browse = readSource("collections/CollectionBrowseScreens.kt")
        val grid = browse.substringAfter("internal fun CatalogGridItem(").substringBefore("private fun BrowseLoading(")
        grid shouldContain "val title = item.preferredDisplayTitle()"
        grid shouldContain "contentDescription = title"
        grid shouldContain "metadataStartYear(item.startDate)?.let"
        grid shouldNotContain "metadataStartYear(item.startDate).orEmpty()"
        val search = readSource("search/TsuzukiSearchScreen.kt")
        search shouldContain "resultGroups.isNotEmpty() && selectedFormat != null && effectiveFormat == null"
        search shouldContain "selectedFormat = null"
    }

    @Test
    fun `home and profile share reading checkpoint visuals without losing callbacks`() {
        val home = readSource("home/TsuzukiHomeScreen.kt")
        val profile = readSource("profile/TsuzukiProfileScreen.kt")
        val card = readSource("components/DefaultSkinContinueReadingCard.kt")
        home shouldContain "DefaultSkinContinueReadingCard("
        home shouldContain "onLoadEvent = { trace.recordArtworkLoad(it) }"
        profile shouldContain "DefaultSkinContinueReadingCard("
        profile shouldContain "stateDescription = accessibilityPosition"
        profile shouldContain "onClick = { onContinueReading(item) }"
        card shouldContain "onClick = onClick"
        card shouldContain "onLoadEvent = onLoadEvent"
        card shouldContain "fallbackData = listOf(item.sourceCover, item.sourceCover?.url)"
        home shouldContain "compact = false"
        home shouldNotContain "compact = true"
        card.substringAfter("MangaCover.Book(").substringBefore("Column(") shouldContain
            "shape = DefaultSkinShape.WorkCard"
        home shouldContain "homeFolderTileWidth(CollectionTileFormat.WIDE, posterWidth)"
        home shouldContain ".aspectRatio(homeFolderTileAspectRatio(CollectionTileFormat.WIDE))"
        home shouldNotContain "editorial = true"
        card shouldContain "if (editorial && banner != null && !bannerFailed)"
        card shouldContain "bannerFailed = true"
        card shouldContain "if (item.lastPageRead > 0)"
        card shouldContain "Modifier.defaultSkinValuePill(colors.surfaceMuted)"
    }

    @Test
    fun `genre presentation shares the existing taxonomy without mutating native facets`() {
        val labels = readSource("components/DefaultSkinGenreLabels.kt")
        val builder = readSource("collections/ListBuilderScreen.kt")
        val filters = readSource("components/CatalogViewFilters.kt")
        val editorial = readSource("detail/CanonicalDetailsHero.kt")
        labels shouldContain "genreTaxonomyResources"
        labels shouldContain "MR.strings.tsuzuki_list_builder_value_action"
        labels shouldContain "return resource?.let { stringResource(it) } ?: label"
        builder shouldContain "if (field == QueryField.GENRE) return localizedGenreLabel(label)"
        builder shouldContain "native to stringResource(resource)"
        filters shouldContain "text = localizedGenreLabel(genre)"
        filters shouldContain "selected = genre in filters.genres"
        filters shouldContain "filters.genres.toggled(genre)"
        filters shouldContain "item.genres.any { it.trim() in genres }"
        editorial shouldContain "genres.map { localizedGenreLabel(it) }"
    }

    @Test
    fun `search format labels share the filter locale and segmented preferences expose the correct role`() {
        val search = readSource("search/TsuzukiSearchScreen.kt")
        val filters = readSource("components/CatalogViewFilters.kt")
        val controls = readSource("components/DefaultSkinPanelControls.kt")
        search shouldContain "catalogViewFormatLabel(format)"
        search shouldContain "catalogViewFormatLabel(item.format)"
        search shouldNotContain "private fun CatalogItemFormat.displayName()"
        filters shouldContain "internal fun catalogViewFormatLabel"
        filters shouldContain "MR.strings.tsuzuki_search_other_formats"
        controls shouldContain "selectionRole: Role = Role.Tab"
        controls shouldContain "role = selectionRole"
    }

    @Test
    fun `first access density keeps ordinary cards borderless and explicit selections outlined`() {
        val primitives = readSource("components/DefaultSkinPrimitives.kt")
        val surfaces = readSource("components/DefaultSkinSurfaces.kt")
        val title = sourceBlockStartingAt(primitives, "fun DefaultSkinPageTitle(")
        val card = sourceBlockStartingAt(primitives, "fun DefaultSkinCard(")
        val surface = surfaces.substringAfter("internal fun DefaultSkinCardSurface(")
            .substringBefore("internal fun DefaultSkinExpandableSection(")
        DefaultSkinSpacing.Section shouldBe 24.dp
        DefaultSkinSpacing.Group shouldBe 12.dp
        title shouldContain "fontSize = 28.sp"
        title shouldContain "FontWeight.SemiBold"
        title shouldNotContain "typography.displaySmall"
        card shouldContain "outlineAlpha = if (selected) 1f else null"
        surface shouldContain "outlineAlpha: Float? = if (selected) 1f else null"
        surface shouldContain "overlay && colors.isProgressive -> Color.Transparent"
        surface shouldContain "modifier.defaultSkinFloatingMaterial("
        surface shouldContain "tintOverride = overlayTint"
        surface shouldContain "selected -> colors.surfaceMuted"
        surface shouldContain "else -> colors.surface"
        surface shouldContain "border = outlineAlpha?.takeUnless { overlay && colors.isProgressive }"
        val field = sourceBlockStartingAt(primitives, "fun DefaultSkinFormField(")
        field shouldContain "if (focused || error != null) 2.dp else 1.dp"
        field shouldContain "error != null -> errorColor"
    }

    @Test
    fun `compact buttons and fields retain touch targets focus and explicit hero sizing`() {
        val primitives = readSource("components/DefaultSkinPrimitives.kt")
        val primary = sourceBlockStartingAt(primitives, "fun DefaultSkinPrimaryButton(")
        val secondary = sourceBlockStartingAt(primitives, "fun DefaultSkinSecondaryButton(")
        val textField = sourceBlockStartingAt(primitives, "fun DefaultSkinTextField(")
        val formField = sourceBlockStartingAt(primitives, "fun DefaultSkinFormField(")
        val hero = readSource("detail/CanonicalDetailsHero.kt")
        // Inspect signatures separately because the helper extracts function bodies.
        primitives shouldContain "minimumHeight: Dp = 48.dp"
        primary shouldContain "modifier.heightIn(min = minimumHeight)"
        secondary shouldContain ".heightIn(min = if (compact) 48.dp else 52.dp)"
        secondary shouldContain "border = if (compact || colors.isProgressive) null else BorderStroke"
        secondary shouldContain "clickable(enabled = enabled, role = Role.Button, onClick = onClick)"
        textField shouldContain ".heightIn(min = 48.dp)"
        textField shouldContain "errorMessage != null -> errorColor"
        formField shouldContain ".heightIn(min = 48.dp)"
        formField shouldContain "modifier = Modifier.size(48.dp)"
        formField shouldContain "onFocusChanged"
        hero shouldContain "minimumHeight = 52.dp"
        hero shouldContain "enabled = state.hasReadableChapters && !state.readingStartInProgress"
        hero shouldNotContain "if (state.hasReadableChapters) {"
        hero shouldContain "compact = false"
    }

    @Test
    fun `circular toolbar surfaces shrink independently from accessible targets`() {
        val toolbar = readSource("components/DefaultSkinNavigationHeader.kt")
        val action = sourceBlockStartingAt(toolbar, "internal fun DefaultSkinToolbarAction(")
        val sort = sourceBlockStartingAt(toolbar, "internal fun DefaultSkinSortDirectionAction(")
        toolbar shouldContain "compact: Boolean = true"
        action shouldContain "modifier.size(48.dp)"
        action shouldContain "if (compact) 20.dp else 24.dp"
        action shouldContain "onClick = onClick"
        action shouldContain "enabled = enabled"
        sort shouldContain ".size(48.dp)"
        sort shouldContain "radius = 20.dp.toPx()"
        sort shouldContain "role = Role.RadioButton"
    }

    @Test
    fun `compact panel tabs preserve accessible selection and allow legacy geometry`() {
        val controls = readSource("components/DefaultSkinPanelControls.kt")
        val tabs = sourceBlockStartingAt(controls, "internal fun DefaultSkinPanelTabs(")
        controls shouldContain "compact: Boolean = true"
        tabs shouldContain "vertical = if (compact) 4.dp else 8.dp"
        tabs shouldContain ".padding(if (compact) 2.dp else 4.dp)"
        tabs shouldContain ".heightIn(min = 48.dp)"
        tabs shouldContain ".selectableGroup()"
        tabs shouldContain "role = selectionRole"
        tabs shouldContain "enabled = tabEnabled"
        tabs shouldContain "index !in disabledIndices"
        tabs shouldContain "index == selectedIndex && index !in disabledIndices"
        tabs shouldContain "onClick = { onSelect(index) }"
        tabs shouldContain "colors.isProgressive -> colors.surfaceElevated"
        controls shouldContain "if (colors.isProgressive) colors.surface else colors.canvasContainer"
    }

    @Test
    fun `reader and floating actions share the same progressive material without changing page rendering`() {
        val reader = readSource("../reader/ReaderDefaultSkinChrome.kt")
        val surfaces = readSource("components/DefaultSkinSurfaces.kt")
        val chrome = readSource("components/DefaultSkinNavigationHeader.kt")
        reader shouldContain ".defaultSkinFloatingMaterial(colors, pillShape)"
        reader shouldContain "floating = true"
        reader shouldNotContain "colors.surfaceOverlay"
        chrome shouldContain "val useFloatingMaterial = colors.isProgressive && floating && filled && !emphasized"
        surfaces shouldContain "LocalProgressiveBackdrop.current"
        surfaces shouldContain "paintStrength = 1f"
        surfaces shouldContain "DefaultSkinCardSurface(shape = DefaultSkinShape.Control, content = section)"
    }

    @Test
    fun `secondary headers and anchored menus use compact geometry without changing actions`() {
        val navigation = readSource("components/DefaultSkinNavigationHeader.kt")
        val header = sourceBlockStartingAt(navigation, "internal fun DefaultSkinSecondaryHeader(")
        val menus = readSource("components/DefaultSkinCompactMenu.kt")
        val menu = sourceBlockStartingAt(menus, "internal fun DefaultSkinContextMenu(")
        val menuItem = sourceBlockStartingAt(menus, "internal fun DefaultSkinContextMenuRow(")
        val heldMenu = readSource("components/DefaultSkinHeldContextMenu.kt")
        header shouldContain ".heightIn(min = 48.dp)"
        header shouldContain "fontSize = 22.sp, lineHeight = 28.sp"
        header shouldContain "centeredHeaderTitleWidth(width, side)"
        header shouldContain "secondaryHeaderNeedsTitleRow("
        header shouldContain ".maxIntrinsicWidth(loose.maxHeight)"
        header shouldContain "heading.placeRelative(0, controlsHeight + titleGap)"
        header shouldContain "maxLines = 2"
        header shouldContain "DefaultSkinToolbarAction(onClick = onBack)"
        menu shouldContain "12.dp.roundToPx()"
        menu shouldContain "compactOverflowPopupPosition("
        menu shouldContain "onDismissRequest()"
        menu shouldContain "content = content"
        menu shouldContain "color = if (colors.isProgressive) Color.Transparent else menuTint"
        menu shouldContain "ProgressiveBackdropRole.MENU"
        heldMenu shouldContain "val plate = rememberDefaultSkinOverlayTint("
        heldMenu shouldContain "Modifier.defaultSkinFloatingMaterial("
        heldMenu shouldContain "tintOverride = plate"
        heldMenu shouldContain "DefaultSkinShape.menu(colors.isProgressive)"
        menu shouldContain "DefaultSkinShape.menu(colors.isProgressive)"
        heldMenu shouldContain "colors.surfaceOverlay.copy(alpha = 1f)"
        menu shouldContain "border = if (colors.isAmoledDark && !colors.isProgressive)"
        menu shouldContain "colors.isProgressive -> 8.dp"
        heldMenu shouldContain "Modifier.border(0.5.dp, hairline, menuShape)"
        menu shouldContain "AnimatedVisibility("
        menuItem shouldContain "gate?.consumeOnce()"
        menuItem shouldContain ".heightIn(min = 48.dp)"
        menuItem shouldContain ".padding(horizontal = 16.dp, vertical = 9.dp)"
        menuItem shouldContain "Modifier.size(20.dp)"
        menuItem shouldNotContain ".heightIn(min = 62.dp)"
        (menuItem.indexOf("Text(") < menuItem.indexOf("Icon(")) shouldBe true
        menus shouldNotContain "DropdownMenu("
        menus shouldNotContain "HazeState"
    }

    @Test
    fun `modal and sheet titles share explicit readable typography`() {
        val sheet = readSource("components/DefaultSkinSheet.kt")
        val heading = sourceBlockStartingAt(sheet, "internal fun DefaultSkinSheetHeader(")
        val dialog = readSource("components/DefaultSkinDialog.kt")
        heading shouldContain "fontSize = 22.sp, lineHeight = 28.sp"
        heading shouldContain "modifier = Modifier.weight(1f)"
        heading shouldContain "actions()"
        dialog shouldContain "DefaultSkinSheetHeader(title, actions = titleActions)"
        dialog shouldContain "onDismissRequest = onDismissRequest"
        dialog shouldContain "confirmButton = confirmButton"
        dialog shouldContain "dismissButton = dismissButton"
    }

    @Test
    fun `entry actions share widths and recovery retains a separate accessible target`() {
        val source = readSource("entry/TsuzukiEntryScreen.kt")
        val welcome = sourceBlockStartingAt(source, "private fun WelcomeContent(")
        val auth = sourceBlockStartingAt(source, "private fun AuthContent(")
        welcome shouldContain "DefaultSkinSpacing.PageHorizontal"
        welcome shouldContain "DefaultSkinPrimaryButton("
        welcome shouldContain "DefaultSkinSecondaryButton("
        welcome shouldContain "DefaultSkinTextAction("
        welcome shouldContain "onClick = onGuest"
        welcome shouldContain "onClick = onCreateAccount"
        welcome shouldContain "onClick = onSignIn"
        welcome.split("modifier = Modifier.fillMaxWidth(),").size shouldBe 4
        auth shouldContain "Spacer(Modifier.height(8.dp))"
        auth shouldContain "onClick = onForgotPassword"
        auth shouldContain "enabled = !state.isWorking"
    }

    @Test
    fun `catalog filters hide unavailable facets while retaining reset for active filters`() {
        val search = readSource("search/TsuzukiSearchScreen.kt")
        val filters = readSource("components/CatalogViewFilters.kt")
        search shouldContain "catalogViewFiltersAvailable(filterItems, filters)"
        search shouldContain "if (!searchFocused && filtersAvailable)"
        search shouldContain "if (showFilters && filtersAvailable)"
        search shouldContain "if (!filtersAvailable) showFilters = false"
        search shouldContain "if (filtersAvailable)"
        filters shouldContain "filters.active || items.any"
        filters shouldContain "it.format != CatalogItemFormat.UNKNOWN"
        filters shouldContain "it.status != CatalogItemStatus.UNKNOWN"
        filters shouldContain "if (formats.isNotEmpty())"
        filters shouldContain "if (statuses.isNotEmpty())"
        filters shouldContain "if (genres.isNotEmpty())"
        filters shouldContain "onChange(CatalogViewFilters())"
    }

    @Test
    fun `profile identity and metrics are compact without inventing activity`() {
        val profile = readSource("profile/TsuzukiProfileScreen.kt")
        val identity = sourceBlockStartingAt(profile, "private fun IdentityHeader(")
        val statistics = sourceBlockStartingAt(profile, "private fun ProfileStatistics(")
        val tracking = sourceBlockStartingAt(profile, "private fun TrackingSummary(")
        identity shouldContain ".size(56.dp)"
        identity shouldContain "Modifier.size(28.dp)"
        identity shouldContain "Modifier.weight(1f)"
        identity shouldContain "AccountState.EmailConfirmationRequired"
        identity shouldContain "onClick = onAccount"
        statistics shouldContain "BoxWithConstraints("
        statistics shouldContain "LocalDensity.current.fontScale"
        statistics shouldContain "metrics.size == 3"
        statistics shouldContain "metrics.chunked(columnCount)"
        statistics shouldContain "snapshot.reading.pagesRead?.let"
        statistics shouldNotContain "Box(Modifier.weight(1f))"
        statistics shouldNotContain "colors.surfaceMuted"
        tracking shouldContain "DefaultSkinSecondaryButton("
        tracking shouldContain "text = statusSummary"
        tracking shouldContain "MR.plurals.tsuzuki_profile_connected_count"
        tracking shouldContain "MR.plurals.tsuzuki_profile_registered_count"
        tracking shouldContain "trackerManager.get(tracker.id)"
        tracking shouldContain "painterResource(service.getLogo())"
        tracking shouldNotContain "defaultSkinValuePill("
    }

    @Test
    fun `integration rows are compact and preserve actual configuration and connection state`() {
        val source = readSettingsSource("SettingsTsuzukiIntegrationsScreen.kt")
        val row = sourceBlockStartingAt(source, "internal fun IntegrationSettingRow(")
        val toggle = sourceBlockStartingAt(source, "internal fun IntegrationToggleRow(")
        val credentials = sourceBlockStartingAt(source, "private fun MalClientIdConfiguration(")
        row shouldContain ".heightIn(min = 56.dp)"
        row shouldContain "Modifier.size(36.dp)"
        row shouldContain "IntegrationBrandIcon(providerId = item.id.value, size = 32.dp)"
        row shouldContain "TrackLogoIcon(tracker)"
        row shouldContain "tracker.isLoggedInFlow.collectAsState(initial = tracker.isLoggedIn)"
        row shouldNotContain ".defaultSkinValuePill("
        row shouldNotContain "MR.strings.tsuzuki_mal_client_id_required"
        credentials shouldContain "if (savedClientId.isBlank())"
        credentials shouldContain "MR.strings.tsuzuki_mal_client_id_required"
        toggle shouldContain ".heightIn(min = 56.dp)"
        toggle shouldContain "onCheckedChange = onCheckedChange"
    }

    @Test
    fun `legacy tracking dialogs share skin while preserving secure fields and all service behaviors`() {
        val tracking = readSettingsSource("SettingsTrackingScreen.kt")
        tracking.split("DefaultSkinDialog(").size shouldBe 3
        tracking shouldNotContain "AlertDialog("
        tracking shouldContain "DefaultSkinPrimaryButton("
        tracking shouldContain "DefaultSkinSecondaryButton("
        tracking shouldContain "OutlinedSecureTextField("
        tracking shouldContain "contentType = ContentType.Password"
        tracking shouldContain "tokenOnly = true"
        tracking shouldContain "trackPreferences.autoUpdateTrack"
        tracking shouldContain "trackPreferences.autoUpdateTrackOnMarkRead"
        tracking shouldContain "enhancedTrackers.first"
        tracking shouldContain "tracker.login(username, password)"
        tracking shouldContain "refreshForLegacyTracker(tracker.id)"
        tracking shouldContain "clearForLegacyTracker(tracker.id)"
        tracking shouldContain "containerColor = MaterialTheme.colorScheme.error"
    }

    @Test
    fun `collections empty state offers existing editor and cards keep real counts without default borders`() {
        val collections = readSource("collections/CollectionsScreen.kt")
        val ready = sourceBlockStartingAt(collections, "private fun CollectionsReadyContent(")
        val card = sourceBlockStartingAt(collections, "private fun CollectionCard(")
        val admin = readSource("collections/CollectionsAdminPresentation.kt")
        ready shouldContain "if (collections.isEmpty())"
        ready shouldContain "MR.strings.tsuzuki_collections_empty"
        ready shouldContain "onClick = { onEdit(EditorDialog.CreateCollection) }"
        ready shouldContain "CollectionsAction.ReorderCollections(displayedOrder)"
        card shouldContain "CollectionStackIcon"
        ready shouldContain "rememberReorderableLazyGridState(gridState)"
        ready shouldContain "rememberReorderableLazyListState(lazyListState)"
        ready shouldContain "GridCells.Adaptive(minSize = 148.dp)"
        collections shouldContain "onLayoutChange(!showGrid)"
        card shouldContain "if (grid)"
        card shouldContain "graph.folders.size"
        card shouldContain "onClick = onOpen"
        card shouldContain "actions = menuActions"
        card shouldContain "CollectionsAdminReorderHandle(reorderHandleModifier)"
        card shouldNotContain "MoreVert"
        admin shouldContain "outlineAlpha = if (isDragging) 1f else null"
        admin shouldContain "shadowElevation = if (isDragging) 5.dp else 0.dp"
    }

    @Test
    fun `list layout choices retain three modes and accessible selection in one compact rail`() {
        val builder = readSource("collections/ListBuilderScreen.kt")
        val display = sourceBlockStartingAt(builder, "private fun ListBuilderDisplayCards(")
        display shouldContain ".selectableGroup()"
        display shouldContain ".heightIn(min = 48.dp)"
        display shouldContain "role = Role.RadioButton"
        display shouldContain "selected = isSelected"
        display shouldContain "onClick = { if (!isSelected) onSelected(value) }"
        display shouldContain "Modifier.clearAndSetSemantics {}"
        display shouldNotContain "BorderStroke("
        builder shouldContain "selectedValue = editor.layoutType"
        builder shouldContain "editor.copy(layoutType = option.takeUnless"
    }

    @Test
    fun `builder lookup and selectors compact geometry preserves capability driven selection`() {
        val builder = readSource("collections/ListBuilderScreen.kt")
        val lookup = sourceBlockStartingAt(builder, "private fun RemoteLookupFilterSheet(")
        val polarity = sourceBlockStartingAt(builder, "private fun FilterPolarityButton(")
        val selector = sourceBlockStartingAt(builder, "private fun BuilderSelectorField(")
        lookup shouldContain "MaterialSymbols.Rounded.Search"
        lookup shouldContain "onStateChange(state.search(it))"
        lookup shouldContain "capability.multiValueMode == MultiValueMode.INCLUDE_EXCLUDE"
        lookup shouldContain "state.selectValue(option.value, selection, capability)"
        lookup shouldContain "onClick = onApply"
        lookup shouldContain "state.clearDraft()"
        lookup shouldContain "val resultsState = key(nativeQuery) { rememberLazyListState() }"
        lookup shouldContain ".clipToBounds()"
        lookup shouldContain "state = resultsState"
        lookup shouldContain "contentPadding = PaddingValues(vertical = 4.dp)"
        polarity shouldContain "Modifier.size(48.dp)"
        polarity shouldContain "Modifier.size(36.dp)"
        polarity shouldContain "role = Role.Checkbox"
        polarity shouldContain "contentDescription = label"
        selector shouldContain "enabled = enabled, role = Role.Button, onClick = onClick"
        selector shouldContain "DefaultSkinSelectorChevron()"
    }

    @Test
    fun `numeric filter sheet uses compact header actions without bypassing draft validation`() {
        val builder = readSource("collections/ListBuilderScreen.kt")
        val numeric = sourceBlockStartingAt(builder, "private fun NumericFilterControl(")
        numeric shouldContain "capability.validNumericDraft(minimum, maximum, decimal)"
        numeric shouldContain "if (valid)"
        numeric shouldContain "capability.rangeExpression(minimum, maximum, decimal)"
        numeric shouldContain "DefaultSkinToolbarAction(onClick = applyDraft, enabled = valid)"
        numeric shouldContain "enabled = minimum.isNotBlank() || maximum.isNotBlank()"
        numeric shouldContain "FlowRow("
        numeric shouldContain "onDismissRequest = { expanded = false }"
        numeric shouldContain "if (canMin)"
        numeric shouldContain "if (canMax)"
        numeric shouldNotContain "DefaultSkinPrimaryButton("
        val slider = sourceBlockStartingAt(builder, "private fun NumericScaleSlider(")
        slider shouldContain "startThumb = { NumericScaleThumb() }"
        slider shouldContain "endThumb = { NumericScaleThumb() }"
        slider shouldContain "state.startValue, state.endValue"
        slider shouldContain "rememberRangeSliderState(start, end, steps = scale.sliderSteps, trackRange = range)"
        slider shouldContain "rangeState.startValue = selected.start"
        slider shouldContain "rangeState.endValue = selected.endInclusive"
        slider shouldContain "state = sliderState"
        slider shouldContain "steps = scale.sliderSteps"
        slider shouldContain "scale.rangeSliderBounds("
        val track = sourceBlockStartingAt(builder, "private fun NumericScaleTrack(")
        track shouldContain "height(6.dp)"
        track shouldContain "StrokeCap.Round"
        track shouldContain "LayoutDirection.Rtl"
    }

    @Test
    fun `collection transfer actions expose distinct icons without changing transfer callbacks`() {
        val collections = readSource("collections/CollectionsScreen.kt")
        val admin = readSource("collections/CollectionsAdminPresentation.kt")
        collections shouldContain "onClick = onImportRequest"
        collections shouldContain "icon = CollectionImportIcon"
        collections shouldContain "onClick = onExportRequest"
        collections shouldContain "icon = CollectionExportIcon"
        admin shouldContain "collectionTransferIcon(importing = true)"
        admin shouldContain "collectionTransferIcon(importing = false)"
        admin shouldContain "icon = action.icon"
    }

    @Test
    fun `monitoring landing preserves unregistered trackers and behavior preferences on canonical route`() {
        val integrations = readSettingsSource("SettingsTsuzukiIntegrationsScreen.kt")
        val main = readSettingsSource("SettingsMainScreen.kt")
        val search = readSettingsSource("SettingsSearchScreen.kt")
        main shouldContain "screen = SettingsTsuzukiMonitoringScreen"
        main shouldNotContain "screen = SettingsTrackingScreen"
        search shouldContain "SettingsTsuzukiTrackingBehaviorScreen,"
        integrations shouldContain "object SettingsTsuzukiMonitoringScreen : Screen()"
        integrations shouldContain "SettingsTsuzukiIntegrationsScreen(trackingOnly = true).Content()"
        integrations shouldContain "navigator.push(SettingsTsuzukiTrackingBehaviorScreen)"
        integrations shouldContain "visibleItems.mapNotNull { it.legacyTrackerId }.toSet()"
        integrations shouldContain ".filterNot { it.id in registeredIds }"
        integrations shouldContain ".partition { it is EnhancedTracker }"
        integrations shouldContain "getAcceptedSources()"
        integrations shouldContain "SettingsTsuzukiTrackingServiceScreen(tracker.id)"
        integrations shouldContain "MR.strings.tsuzuki_tracking_source_missing"
    }

    @Test
    fun `tracking account detail follows compact gutters and preserves actual connection and recovery`() {
        val tracking = trackingService()
        val content = sourceBlockStartingAt(tracking, "private fun TrackingServiceContent(")
        content shouldContain "start = DefaultSkinSpacing.PageHorizontal"
        content shouldContain "end = DefaultSkinSpacing.PageHorizontal"
        content shouldContain "TrackLogoIcon(tracker)"
        content shouldNotContain "defaultSkinValuePill("
        content shouldContain "tracker.isLoggedInFlow.collectAsState(initial = tracker.isLoggedIn)"
        content shouldContain "enabled = isLoggedIn || canStartLogin"
        content shouldContain "tracker.loginNoop()"
        content shouldContain "onClick = onOpenProviders"
        content shouldContain "onConfigureSource(source)"
    }

    private fun providerLanding(): String = readSettingsSource("SettingsTsuzukiProvidersDefaultSkinScreen.kt")

    private fun providerDetail(): String = readSettingsSource("SettingsTsuzukiProviderDetailDefaultSkinScreen.kt")

    private fun trackingService(): String = readSettingsSource("SettingsTsuzukiTrackingServiceScreen.kt")

    @Test
    fun `source contract extraction skips default callback bodies`() {
        val source = "fun sample(action: () -> Unit = {}) { action(); val proof = 42 } fun next() { error(\"next\") }"
        val body = sourceBlockStartingAt(source, "fun sample(")
        body shouldContain "val proof = 42"
        body shouldNotContain "fun next"
    }

    private fun sourceBlockStartingAt(source: String, marker: String): String {
        val markerStart = source.indexOf(marker)
        require(markerStart >= 0) { "Source block marker was not found: $marker" }
        // Function parameters may contain default lambdas. Find the end of the
        // parameter list before looking for the body, rather than taking the
        // first brace (which could be an empty default lambda).
        val signatureEnd = if (marker.endsWith("(") && marker.contains("fun ")) {
            var parens = 1
            var index = markerStart + marker.length
            while (index < source.length && parens > 0) {
                when (source[index]) {
                    '(' -> parens++
                    ')' -> parens--
                }
                index++
            }
            require(parens == 0) { "Unclosed function parameter list: $marker" }
            index
        } else {
            markerStart + marker.length
        }
        val openingBrace = source.indexOf('{', signatureEnd)
        require(openingBrace >= 0) { "Source block opening brace was not found: $marker" }
        var depth = 0
        for (index in openingBrace until source.length) {
            when (source[index]) {
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) return source.substring(openingBrace + 1, index)
                }
            }
        }
        error("Source block closing brace was not found: $marker")
    }

    private fun readSettingsComponentSource(fileName: String): String = readFirst(
        Path.of("src/main/java/eu/kanade/presentation/more/settings/components/$fileName"),
        Path.of("app/src/main/java/eu/kanade/presentation/more/settings/components/$fileName"),
    )

    private fun readSettingsWidgetSource(fileName: String): String = readFirst(
        Path.of("src/main/java/eu/kanade/presentation/more/settings/widget/$fileName"),
        Path.of("app/src/main/java/eu/kanade/presentation/more/settings/widget/$fileName"),
    )

    private fun readSettingsResource(fileName: String): String = readFirst(
        Path.of("../i18n/src/commonMain/moko-resources/$fileName"),
        Path.of("i18n/src/commonMain/moko-resources/$fileName"),
    )

    private fun readSource(relativePath: String): String = readFirst(
        Path.of("src/main/java/eu/kanade/presentation/tsuzuki/$relativePath"),
        Path.of("app/src/main/java/eu/kanade/presentation/tsuzuki/$relativePath"),
    )

    private fun readMangaCoverSource(): String = readFirst(
        Path.of("src/main/java/eu/kanade/presentation/manga/components/MangaCover.kt"),
        Path.of("app/src/main/java/eu/kanade/presentation/manga/components/MangaCover.kt"),
    )

    private fun readSettingsSource(fileName: String): String = readFirst(
        Path.of("src/main/java/eu/kanade/presentation/more/settings/screen/$fileName"),
        Path.of("app/src/main/java/eu/kanade/presentation/more/settings/screen/$fileName"),
    )

    private fun readFirst(vararg candidates: Path): String {
        val source = candidates.firstOrNull(Files::exists)
            ?: error("Source file was not found from ${Path.of("").toAbsolutePath()}")
        return Files.readString(source)
    }

    @Test
    fun `progressive atmosphere is hosted by shared root and masks only artwork`() {
        val primitives = readSource("components/DefaultSkinPrimitives.kt")
        val navigation = readSource("components/TsuzukiRootNavigation.kt")
        val hero = readSource("detail/CanonicalDetailsHero.kt")
        val home = readSource("home/TsuzukiHomeScreen.kt")
        primitives shouldContain "if (colors.atmosphereHosted) return this"
        primitives shouldContain "Brush.radialGradient("
        val componentRoles = primitives.substringAfter("fun defaultSkinColors()")
            .substringBefore("internal fun defaultSkinPalette(")
        componentRoles shouldNotContain "LocalAmbientPalette.current"
        navigation shouldContain "LocalAmbientBackdropHosted provides colors.isProgressive"
        navigation shouldContain "Modifier.defaultSkinCanvas(colors)"
        hero shouldContain ".progressiveArtworkMask(skinColors.isProgressive, skinColors.isAmoledDark)"
        home shouldContain ".progressiveArtworkMask(colors.isProgressive, colors.isAmoledDark)"
        hero.substringAfter("CatalogClearLogoTitle(") shouldNotContain "progressiveArtworkMask("
        home.substringAfter("HomeHeroTitle(item, customTitlesEnabled)") shouldNotContain "progressiveArtworkMask("
    }

    @Test
    fun `progressive navigation overlays one source while list endings reserve its measured inset`() {
        val root = readSource("components/TsuzukiRootNavigation.kt")
        root shouldContain "val overlay = colors.isProgressive && !rail"
        root shouldContain ".progressiveBackdropSource(colors, backdrop)"
        root shouldContain "ProgressiveBackdropRole.NAVIGATION"
        root shouldContain "color = colors.surface"
        root shouldNotContain "BorderStroke("
        root shouldNotContain "border ="
        root shouldContain "CircleShape"
        root shouldContain ".clip(navigationShape)"
        val backdrop = readFirst(
            Path.of("src/main/java/eu/kanade/presentation/theme/ambient/ProgressiveBackdrop.kt"),
            Path.of("app/src/main/java/eu/kanade/presentation/theme/ambient/ProgressiveBackdrop.kt"),
        )
        backdrop shouldContain "ProgressiveBackdropRole.NAVIGATION -> 8.dp"
        backdrop shouldContain "ProgressiveBackdropRole.NAVIGATION -> 0.82f"
        backdrop shouldContain "internal val ProgressiveNavigationFadeHeight = 40.dp"
        backdrop shouldContain "navigationScrimFraction(position)"
        backdrop shouldContain "colorEffects(listOf(HazeColorEffect.tint(Color.Transparent)))"
        backdrop shouldContain "val paint = tint.copy(alpha = tint.alpha * paintIntensity)"
        backdrop shouldContain "fadeBottom: Boolean = false"
        backdrop shouldContain "fun Modifier.fadeChromeEdge()"
        backdrop shouldContain "ProgressiveBackdropRole.MENU, ProgressiveBackdropRole.MODAL -> 18.dp"
        backdrop shouldContain "fun progressiveMenuMaterialTint("
        backdrop shouldContain "HazeProgressive.verticalGradient(startIntensity = 1f, endIntensity = 0f)"
        backdrop shouldContain "paintStrength: Float = strength"
        root shouldContain ".progressiveNavigationScrim(colors)"
        root shouldContain ".background(progressiveNavigationDockTint(colors), navigationShape)"
        root shouldContain ".padding(horizontal = 16.dp)"
        root shouldContain ".padding(bottom = 8.dp)"
        backdrop shouldContain "private const val NAVIGATION_FIELD_ALPHA = 0.40f"
        backdrop shouldContain "fun progressiveHeroActionTint("
        backdrop shouldContain "endY = navigationFadeEnd"
        root shouldContain "val effectHeight = barHeight + ProgressiveNavigationFadeHeight"
        root shouldContain ".height(effectHeight)"
        root shouldContain "Modifier.heightIn(min = effectHeight)"
        root shouldNotContain ".padding(bottom = barHeight)"
        root shouldContain ".testTag(\"progressive_navigation_field\")"
        root shouldContain ".testTag(\"progressive_navigation_surface\")"
        root shouldNotContain "fadeFraction"
        val details = readSource("detail/CanonicalTitleDetailScreen.kt")
        details shouldContain
            ".then(if (colors.isProgressive) Modifier.progressiveDetailsCanvas(colors) else Modifier)"
        details shouldContain "isolated = true, onlyArtworkKey = artworkKey"
        details shouldContain "floatingTint = actionTint"
        readSource("components/DefaultSkinNavigationHeader.kt") shouldContain "Modifier.defaultSkinFloatingMaterial("
        details shouldContain ".fadeChromeEdge()"
        details shouldContain "AmbientColorPolicy.detailsAtmosphereFraction("
        readSource("detail/CanonicalDetailsHero.kt") shouldContain "heroAnchored = true"
        readSource("components/DefaultSkinSurfaces.kt") shouldContain "paintStrength = 1f"
        details shouldContain "val atmosphereStops = remember(colors, artworkPalette)"
        details shouldContain "AmbientColorPolicy.detailsCanvasStops(colors, artworkPalette)"
        details shouldContain
            "AmbientColorPolicy.detailsAtmosphereColor(colors.canvas, atmosphereStops, atmosphereFraction)"
        details shouldContain "tintOverride = toolbarTint"
        details shouldContain "fadeBottom = true"
        readSource("library/CanonicalLibraryScreen.kt") shouldContain "filled = colors.isProgressive"
        readSource("collections/CollectionBrowseScreens.kt") shouldContain "filled = colors.isProgressive"
        val modal = readSource("components/DefaultSkinDialog.kt")
        modal shouldContain "rememberDefaultSkinOverlayTint(colors, ProgressiveBackdropRole.MODAL, colors.surface)"
        modal shouldContain "val backdrop = LocalProgressiveBackdrop.current"
        modal shouldContain ".defaultSkinFloatingMaterial("
        modal shouldContain "DefaultSkinShape.Card,"
        modal shouldContain "tintOverride = material"
        modal shouldContain "containerColor = if (useBlur)"
        val browse = readSource("collections/CollectionBrowseScreens.kt")
        browse shouldContain "modifier = if (colors.isProgressive) modifier.defaultSkinCanvas(colors) else modifier"
        browse shouldContain "overlayContent()"
        browse shouldContain "overlayContent = {"
        root shouldContain "val navigationInset = with(LocalDensity.current) { reserveNavigation.toDp() }"
        root shouldContain "visibleState = visibility"
        val held = readSource("components/DefaultSkinHeldMenuHost.kt")
        held shouldContain "active != null || menuPresent"
        held shouldContain "bottomChromeClearance = LocalProgressiveNavigationInset.current"
        root shouldContain "NavigationSuiteScaffoldLayout("
        root shouldContain "LocalProgressiveNavigationInset provides navigationInset"
        listOf(
            "home/TsuzukiHomeScreen.kt",
            "search/TsuzukiSearchScreen.kt",
            "library/CanonicalLibraryScreen.kt",
            "profile/TsuzukiProfileScreen.kt",
        ).forEach { path ->
            readSource(path) shouldContain "LocalProgressiveNavigationInset.current"
        }
    }

    @Test
    fun `all owned overlays resolve material and grouped cards share the card surface`() {
        val surfaces = readSource("components/DefaultSkinSurfaces.kt")
        val shape = readSource("components/DefaultSkinPrimitives.kt")
        val list = sourceBlockStartingAt(surfaces, "internal fun DefaultSkinListSurface(")
        val feedback = sourceBlockStartingAt(surfaces, "internal fun DefaultSkinFeedbackHost(")
        list shouldContain "DefaultSkinCardSurface("
        list shouldNotContain "\n    Surface("
        feedback shouldContain "rememberDefaultSkinOverlayTint("
        feedback shouldContain ".defaultSkinFloatingMaterial("
        shape shouldContain "fun menu(progressive: Boolean): Shape"
        listOf(
            "DefaultSkinCompactMenu.kt",
            "DefaultSkinHeldContextMenu.kt",
            "DefaultSkinSheet.kt",
            "DefaultSkinDialog.kt",
        ).forEach { name ->
            val component = readSource("components/$name")
            component shouldContain "rememberDefaultSkinOverlayTint("
            component shouldNotContain "progressiveMenuMaterialTint("
        }
        val adaptive = readSource("components/DefaultSkinSheet.kt")
        adaptive shouldContain "defaultSkinColors().isProgressive && !isTabletUi()"
        adaptive shouldContain "DefaultSkinSheet(onDismissRequest = onDismissRequest)"
        adaptive shouldContain "AdaptiveSheet(onDismissRequest = onDismissRequest, content = content)"
        readSource("catalog/CatalogItemDetailSheet.kt") shouldContain "DefaultSkinAdaptiveSheet("
        readSource("content/ContentBindingLinkSheet.kt") shouldContain "DefaultSkinAdaptiveSheet("
        readSource("../reader/ReaderPageActionsDialog.kt") shouldContain "DefaultSkinAdaptiveSheet("
        val readerSources = readSource("../reader/ReaderSourceCard.kt")
        readerSources shouldContain "DefaultSkinSecondaryButton("
        readerSources shouldNotContain "OutlinedButton("
        readerSources shouldContain "legacyOutlined = true"
        readerSources shouldContain "legacyNative = true"
        val catalogSheet = readSource("catalog/CatalogItemDetailSheet.kt")
        catalogSheet shouldContain "DefaultSkinPrimaryButton("
        catalogSheet shouldContain "DefaultSkinTag(text = genre)"
    }

    @Test
    fun `chapter group paints material once and legacy catalog keeps shared progressive material`() {
        val chapter = readSource("detail/CanonicalDetailsChapterComponents.kt")
        val catalog = readSource("catalog/CatalogItemCard.kt")
        chapter shouldContain "colors.isProgressive -> Color.Transparent"
        chapter shouldContain "background(if (colors.isProgressive) Color.Transparent else colors.surface)"
        catalog shouldContain "DefaultSkinCardSurface("
        catalog shouldContain "legacyContainerColor = legacyColors.containerColor"
        catalog shouldContain "legacyContentColor = legacyColors.contentColor"
        catalog shouldContain "MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)"
    }
}
