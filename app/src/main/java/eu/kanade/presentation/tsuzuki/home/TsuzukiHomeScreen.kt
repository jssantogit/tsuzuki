package eu.kanade.presentation.tsuzuki.home

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.manga.components.MangaCoverFrame
import eu.kanade.presentation.manga.components.MangaCoverLoadEvent
import eu.kanade.presentation.theme.ambient.AmbientArtworkScope
import eu.kanade.presentation.theme.ambient.LocalAmbientArtworkState
import eu.kanade.presentation.theme.ambient.LocalProgressiveNavigationInset
import eu.kanade.presentation.theme.ambient.progressiveArtworkMask
import eu.kanade.presentation.tsuzuki.catalog.CatalogClearLogoTitle
import eu.kanade.presentation.tsuzuki.collections.CollectionArtworkImage
import eu.kanade.presentation.tsuzuki.collections.rememberCollectionArtworkFile
import eu.kanade.presentation.tsuzuki.components.DefaultSkinContinueReadingCard
import eu.kanade.presentation.tsuzuki.components.DefaultSkinPrimaryButton
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSecondaryButton
import eu.kanade.presentation.tsuzuki.components.DefaultSkinShape
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSpacing
import eu.kanade.presentation.tsuzuki.components.defaultSkinCanvas
import eu.kanade.presentation.tsuzuki.components.defaultSkinColors
import eu.kanade.presentation.tsuzuki.recordArtworkLoad
import eu.kanade.tachiyomi.ui.tsuzuki.home.TsuzukiHomeScreenState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import mihon.app.di.appGraph
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.toCatalogTitleIdentity
import tachiyomi.domain.tsuzuki.collections.model.CollectionTileFormat
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSubsystem
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticTrace
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticWorkflow
import tachiyomi.domain.tsuzuki.home.model.HomeContinueReadingItem
import tachiyomi.domain.tsuzuki.home.model.HomeSection
import tachiyomi.domain.tsuzuki.integration.model.metadataStartYear
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState

@Composable
fun TsuzukiHomeScreen(
    state: TsuzukiHomeScreenState,
    onHeroDetails: (CatalogItem) -> Unit,
    onContinueReading: (HomeContinueReadingItem) -> Unit,
    onFolder: (collectionId: String, folderId: String) -> Unit,
    modifier: Modifier = Modifier,
    onDiscover: (() -> Unit)? = null,
    onCreateCollection: (() -> Unit)? = null,
) {
    val context = LocalContext.current
    val customTitlesEnabled by context.appGraph.uiPreferences.customCatalogTitles.collectAsState()
    val heroArtworkKeys = state.heroes.take(MAX_HERO_ITEMS).mapNotNull { it.coverUrl ?: it.bannerUrl }.toSet()
    AmbientArtworkScope(
        listOf(
            "home",
            state.heroes.take(MAX_HERO_ITEMS).map { it.providerId },
            state.continueReading.take(6).map { it.canonicalTitleId },
            heroArtworkKeys,
        ),
        priorityArtworkKeys = heroArtworkKeys,
    ) {
        val colors = defaultSkinColors()
        Scaffold(
            modifier = modifier,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            containerColor = colors.canvasContainer,
        ) { paddingValues ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .defaultSkinCanvas(colors)
                    .padding(paddingValues),
                contentPadding = PaddingValues(bottom = 24.dp + LocalProgressiveNavigationInset.current),
                verticalArrangement = Arrangement.Top,
            ) {
                val heroes = state.heroes.take(MAX_HERO_ITEMS)
                if (heroes.isNotEmpty()) {
                    item(key = "home_hero") {
                        HomeHeroCarousel(
                            items = heroes,
                            customTitlesEnabled = customTitlesEnabled,
                            onDetails = onHeroDetails,
                        )
                    }
                }

                var previousModuleExists = false
                if (state.continueReading.isNotEmpty()) {
                    val firstModule = !previousModuleExists
                    val moduleTopSpacing = homeModuleTopSpacing(
                        previousModuleExists = previousModuleExists,
                        heroPrecedesModule = heroes.isNotEmpty() && firstModule,
                    )
                    val addStatusBarInset = heroes.isEmpty() && firstModule
                    item(key = "continue_reading") {
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .then(if (addStatusBarInset) Modifier.statusBarsPadding() else Modifier)
                                .padding(top = moduleTopSpacing),
                        ) {
                            ContinueReadingSection(items = state.continueReading, onContinueReading = onContinueReading)
                        }
                    }
                    previousModuleExists = true
                }

                state.sections.forEach { section ->
                    when (section) {
                        is HomeSection.CollectionSection -> {
                            if (section.folders.isNotEmpty()) {
                                val firstModule = !previousModuleExists
                                val moduleTopSpacing = homeModuleTopSpacing(
                                    previousModuleExists = previousModuleExists,
                                    heroPrecedesModule = heroes.isNotEmpty() && firstModule,
                                )
                                val addStatusBarInset = heroes.isEmpty() && firstModule
                                item(key = "collection_${section.collectionId}") {
                                    Box(
                                        Modifier
                                            .fillMaxWidth()
                                            .then(if (addStatusBarInset) Modifier.statusBarsPadding() else Modifier)
                                            .padding(top = moduleTopSpacing),
                                    ) {
                                        CollectionHomeSection(
                                            section = section,
                                            onFolder = { folderId -> onFolder(section.collectionId, folderId) },
                                        )
                                    }
                                }
                                previousModuleExists = true
                            }
                        }
                    }
                }

                if (!state.isLoading && heroes.isEmpty() && !previousModuleExists) {
                    item(key = "home_empty") {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .statusBarsPadding()
                                .padding(horizontal = DefaultSkinSpacing.PageHorizontal, vertical = 40.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = stringResource(MR.strings.tsuzuki_home_empty_title),
                                style = MaterialTheme.typography.titleLarge,
                                color = colors.foreground,
                                textAlign = TextAlign.Center,
                            )
                            Text(
                                text = stringResource(MR.strings.tsuzuki_home_empty_description),
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.secondary,
                                textAlign = TextAlign.Center,
                            )
                            onDiscover?.let { discover ->
                                DefaultSkinPrimaryButton(
                                    text = stringResource(MR.strings.tsuzuki_home_action_discover),
                                    onClick = discover,
                                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                                )
                            }
                            onCreateCollection?.let { create ->
                                DefaultSkinSecondaryButton(
                                    text = stringResource(MR.strings.tsuzuki_home_action_create_collection),
                                    onClick = create,
                                    modifier = Modifier.fillMaxWidth(),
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
private fun HomeHeroCarousel(
    items: List<CatalogItem>,
    customTitlesEnabled: Boolean,
    onDetails: (CatalogItem) -> Unit,
) {
    val context = LocalContext.current
    LaunchedEffect(items, customTitlesEnabled) {
        if (!customTitlesEnabled) return@LaunchedEffect
        items.forEach { item ->
            val identity = item.toCatalogTitleIdentity()
            if (identity.clearLogoLookupKey() != null) {
                try {
                    context.appGraph.resolveClearLogo.execute(identity)
                } catch (error: CancellationException) {
                    throw error
                } catch (_: Exception) {
                    // A title without a verified logo keeps its textual title.
                }
            }
        }
    }
    var activeIndex by remember(items) { mutableIntStateOf(0) }

    LaunchedEffect(items) {
        activeIndex = 0
        if (items.size <= 1) return@LaunchedEffect
        while (true) {
            delay(HERO_ROTATION_INTERVAL_MILLIS)
            activeIndex = (activeIndex + 1) % items.size
        }
    }

    val activeItem = items[activeIndex.coerceIn(items.indices)]
    val ambientArtwork = LocalAmbientArtworkState.current
    SideEffect { ambientArtwork?.preferArtwork(activeItem.coverUrl ?: activeItem.bannerUrl) }
    val configuration = LocalConfiguration.current
    val density = LocalDensity.current
    val statusBarInset = with(density) { WindowInsets.statusBars.getTop(this).toDp() }
    val navigationBarInset = with(density) { WindowInsets.navigationBars.getBottom(this).toDp() }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(
                homeHeroHeight(
                    screenHeightDp = configuration.screenHeightDp,
                    statusBarInset = statusBarInset,
                    navigationBarInset = navigationBarInset,
                    fontScale = configuration.fontScale,
                ),
            ),
    ) {
        Crossfade(
            targetState = activeItem,
            animationSpec = tween(durationMillis = HERO_CROSSFADE_MILLIS),
            modifier = Modifier.fillMaxSize(),
        ) { item ->
            HomeHero(
                item = item,
                customTitlesEnabled = customTitlesEnabled,
                activeIndex = activeIndex,
                itemCount = items.size,
                onDetails = { onDetails(item) },
            )
        }
    }
}

@Composable
private fun HomeHero(
    item: CatalogItem,
    customTitlesEnabled: Boolean,
    activeIndex: Int,
    itemCount: Int,
    onDetails: () -> Unit,
) {
    val colors = defaultSkinColors()
    val metadata = buildList {
        catalogFormatLabel(item.format)?.let(::add)
        metadataStartYear(item.startDate)?.let(::add)
    }.take(3).joinToString(" · ")

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.canvasContainer),
    ) {
        val recorder = LocalContext.current.appGraph.structuredDiagnosticRecorder
        val trace = remember(item.provider, item.providerId, recorder.sessionId) {
            DiagnosticTrace.start(
                recorder = recorder,
                workflow = DiagnosticWorkflow.ARTWORK_RESOLUTION,
                subsystem = DiagnosticSubsystem.IMAGE,
            )
        }
        MangaCoverFrame(
            data = item.bannerUrl?.takeIf { it.isNotBlank() },
            ambientArtworkKey = item.coverUrl ?: item.bannerUrl,
            progressiveBlur = true,
            fallbackData = listOf(item.coverUrl?.takeIf { it.isNotBlank() }),
            contentDescription = item.title,
            contentScale = ContentScale.Crop,
            shape = RectangleShape,
            modifier = Modifier.fillMaxSize()
                .progressiveArtworkMask(colors.isProgressive, colors.isAmoledDark),
            onLoadEvent = { trace.recordArtworkLoad(it) },
        )
        Box(
            modifier = Modifier
                .fillMaxSize()
                .then(
                    if (colors.isProgressive) {
                        Modifier
                    } else {
                        Modifier.background(
                            Brush.verticalGradient(
                                0.0f to Color.Transparent,
                                (if (colors.isAmoledDark) 0.36f else 0.42f) to Color.Transparent,
                                (if (colors.isAmoledDark) 0.45f else 0.48f) to colors.canvas.copy(alpha = 0.12f),
                                (if (colors.isAmoledDark) 0.58f else 0.62f) to colors.canvas.copy(alpha = 0.32f),
                                (if (colors.isAmoledDark) 0.74f else 0.78f) to colors.canvas.copy(alpha = 0.76f),
                                (if (colors.isAmoledDark) 0.91f else 0.94f) to colors.canvas.copy(alpha = 0.96f),
                                1.0f to colors.canvas,
                            ),
                        )
                    },
                ),
        )
        Column(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .padding(horizontal = DefaultSkinSpacing.PageHorizontal, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            HomeHeroTitle(item, customTitlesEnabled)
            if (metadata.isNotBlank()) {
                Text(
                    text = metadata,
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.secondary,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            DefaultSkinPrimaryButton(
                text = stringResource(MR.strings.tsuzuki_home_view_work),
                modifier = Modifier.widthIn(max = 208.dp),
                minimumHeight = 48.dp,
                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                onClick = onDetails,
            )
            if (itemCount > 1) {
                val carouselPosition = stringResource(
                    MR.strings.tsuzuki_home_hero_position,
                    activeIndex + 1,
                    itemCount,
                )
                Row(
                    modifier = Modifier
                        .align(Alignment.CenterHorizontally)
                        .semantics { stateDescription = carouselPosition },
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    repeat(itemCount) { index ->
                        Box(
                            modifier = Modifier
                                .size(if (index == activeIndex) 16.dp else 6.dp, 6.dp)
                                .background(
                                    colors.foreground.copy(alpha = if (index == activeIndex) 0.94f else 0.42f),
                                    CircleShape,
                                ),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeHeroTitle(
    item: CatalogItem,
    customTitlesEnabled: Boolean,
) {
    CatalogClearLogoTitle(
        title = item.title,
        identity = item.toCatalogTitleIdentity(),
        enabled = customTitlesEnabled,
        imageHeight = 96.dp,
        textStyle = MaterialTheme.typography.headlineSmall,
        testTag = "home_hero_title",
    )
}

@Composable
private fun catalogFormatLabel(format: CatalogItemFormat): String? = when (format) {
    CatalogItemFormat.MANGA -> stringResource(MR.strings.tsuzuki_details_format_manga)
    CatalogItemFormat.NOVEL -> stringResource(MR.strings.tsuzuki_details_format_novel)
    CatalogItemFormat.ONE_SHOT -> stringResource(MR.strings.tsuzuki_details_format_one_shot)
    CatalogItemFormat.MANHWA -> stringResource(MR.strings.tsuzuki_details_format_manhwa)
    CatalogItemFormat.MANHUA -> stringResource(MR.strings.tsuzuki_details_format_manhua)
    CatalogItemFormat.DOUJIN -> stringResource(MR.strings.tsuzuki_details_format_doujin)
    CatalogItemFormat.WEBTOON -> stringResource(MR.strings.tsuzuki_details_format_webtoon)
    CatalogItemFormat.UNKNOWN -> null
}

internal fun homeHeroHeight(
    screenHeightDp: Int,
    statusBarInset: Dp,
    navigationBarInset: Dp,
    fontScale: Float,
): Dp {
    val usefulViewport = (screenHeightDp.dp - statusBarInset - navigationBarInset).coerceAtLeast(1.dp)
    val fontScaleMinimum = (360.dp + ((fontScale - 1f).coerceAtLeast(0f) * 180f).dp)
        .coerceAtMost(HOME_HERO_MAX_HEIGHT)
    return (usefulViewport * 0.65f).coerceIn(fontScaleMinimum, HOME_HERO_MAX_HEIGHT)
}

@Composable
private fun ContinueReadingSection(
    items: List<HomeContinueReadingItem>,
    onContinueReading: (HomeContinueReadingItem) -> Unit,
) {
    val colors = defaultSkinColors()
    val posterWidth by LocalContext.current.appGraph.uiPreferences.collectionPosterWidth.collectAsState()
    val cardWidth = homeFolderTileWidth(CollectionTileFormat.WIDE, posterWidth)
    Column(verticalArrangement = Arrangement.spacedBy(DefaultSkinSpacing.Group)) {
        Text(
            text = stringResource(MR.strings.tsuzuki_home_continue_reading),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            color = colors.foreground,
            modifier = Modifier.padding(horizontal = DefaultSkinSpacing.PageHorizontal),
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = DefaultSkinSpacing.PageHorizontal),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(items, key = HomeContinueReadingItem::canonicalTitleId) { item ->
                ContinueReadingCard(item, cardWidth) { onContinueReading(item) }
            }
        }
    }
}

@Composable
private fun ContinueReadingCard(
    item: HomeContinueReadingItem,
    cardWidth: Dp,
    onClick: () -> Unit,
) {
    val recorder = LocalContext.current.appGraph.structuredDiagnosticRecorder
    val trace = remember(item.canonicalTitleId, recorder.sessionId) {
        DiagnosticTrace.start(
            recorder = recorder,
            workflow = DiagnosticWorkflow.CONTINUE_READING,
            canonicalTitleId = item.canonicalTitleId,
            subsystem = DiagnosticSubsystem.IMAGE,
        )
    }
    DefaultSkinContinueReadingCard(
        item = item,
        chapterLabel = stringResource(MR.strings.tsuzuki_details_chapter_label, item.chapterDisplayNumber),
        modifier = Modifier
            .width(cardWidth)
            .aspectRatio(homeFolderTileAspectRatio(CollectionTileFormat.WIDE)),
        onClick = onClick,
        compact = false,
        onLoadEvent = { trace.recordArtworkLoad(it) },
    )
}

@Composable
private fun CollectionHomeSection(
    section: HomeSection.CollectionSection,
    onFolder: (folderId: String) -> Unit,
) {
    val colors = defaultSkinColors()
    val context = LocalContext.current
    val posterWidth by context.appGraph.uiPreferences.collectionPosterWidth.collectAsState()
    val landscapeMode = section.landscapeMode
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = DefaultSkinSpacing.PageHorizontal),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = section.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = colors.foreground,
            )
        }
        LazyRow(
            contentPadding = PaddingValues(horizontal = DefaultSkinSpacing.PageHorizontal),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(
                items = section.folders,
                key = { folder -> folder.folderId },
            ) { folder ->
                val displayFormat = effectiveHomeFolderTileFormat(folder.tileFormat, landscapeMode)
                val coverFile = rememberCollectionArtworkFile(folder.coverAssetId)
                var coverLoaded by remember(coverFile) { mutableStateOf(false) }
                val showTitle = !folder.hideTitle || !coverLoaded
                val onCoverLoad: (MangaCoverLoadEvent) -> Unit = remember(coverFile) {
                    { event ->
                        when (event) {
                            is MangaCoverLoadEvent.Succeeded -> coverLoaded = true
                            is MangaCoverLoadEvent.Failed -> coverLoaded = false
                            else -> Unit
                        }
                    }
                }
                Column(
                    modifier = Modifier
                        .width(homeFolderTileWidth(displayFormat, posterWidth))
                        .clickable(role = Role.Button, onClick = { onFolder(folder.folderId) })
                        .semantics { if (!showTitle) contentDescription = folder.title },
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(homeFolderTileAspectRatio(displayFormat))
                            .clip(DefaultSkinShape.Card)
                            .background(
                                Brush.linearGradient(
                                    listOf(colors.surfaceMuted, colors.surface),
                                ),
                            ),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (!coverLoaded) {
                            Text(
                                text = folder.title.take(2).uppercase(),
                                style = MaterialTheme.typography.headlineSmall,
                                color = colors.secondary,
                            )
                        }
                        if (coverFile != null) {
                            CollectionArtworkImage(coverFile, Modifier.fillMaxSize(), onLoadEvent = onCoverLoad)
                        }
                    }
                    if (showTitle) {
                        Text(
                            text = folder.title,
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.foreground,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

internal fun effectiveHomeFolderTileFormat(
    folderFormat: CollectionTileFormat,
    landscapeModeEnabled: Boolean,
): CollectionTileFormat = if (landscapeModeEnabled) CollectionTileFormat.WIDE else folderFormat

internal fun homeFolderTileWidth(format: CollectionTileFormat, posterWidth: Int): Dp {
    val width = posterWidth.coerceIn(126, 168)
    return when (format) {
        CollectionTileFormat.WIDE -> (width * 180f / 110f).dp
        CollectionTileFormat.SQUARE, CollectionTileFormat.POSTER -> width.dp
    }
}

internal fun homeFolderTileAspectRatio(format: CollectionTileFormat): Float = when (format) {
    CollectionTileFormat.WIDE -> 1.77f
    CollectionTileFormat.SQUARE -> 1f
    CollectionTileFormat.POSTER -> 0.675f
}

internal fun homeModuleTopSpacing(previousModuleExists: Boolean, heroPrecedesModule: Boolean): Dp = when {
    previousModuleExists -> DefaultSkinSpacing.Section
    heroPrecedesModule -> homeHeroFirstModuleSpacing
    else -> 0.dp
}

private val homeHeroFirstModuleSpacing = 8.dp
internal val HOME_HERO_MAX_HEIGHT = 640.dp
private const val HERO_ROTATION_INTERVAL_MILLIS = 8_000L
private const val HERO_CROSSFADE_MILLIS = 650
private const val MAX_HERO_ITEMS = 4
