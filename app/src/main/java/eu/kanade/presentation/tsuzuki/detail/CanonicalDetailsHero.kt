package eu.kanade.presentation.tsuzuki.detail

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.manga.components.MangaCoverFrame
import eu.kanade.presentation.manga.components.MangaCoverLoadEvent
import eu.kanade.presentation.tsuzuki.components.DefaultSkinCard
import eu.kanade.presentation.tsuzuki.components.DefaultSkinPrimaryButton
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSecondaryButton
import eu.kanade.presentation.tsuzuki.components.DefaultSkinShape
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSpacing
import eu.kanade.presentation.tsuzuki.components.defaultSkinColors
import eu.kanade.presentation.tsuzuki.components.defaultSkinValuePill
import eu.kanade.presentation.tsuzuki.components.localizedGenreLabel
import eu.kanade.presentation.tsuzuki.integration.IntegrationBrandIcon
import eu.kanade.presentation.tsuzuki.integration.integrationDisplayName
import eu.kanade.presentation.tsuzuki.integration.ratingScaleLabel
import eu.kanade.presentation.tsuzuki.recordArtworkLoad
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.ui.tsuzuki.detail.CanonicalTitleScreenState
import mihon.app.di.appGraph
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.BookmarkAdd
import mihon.icons.materialsymbols.rounded.Check
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSubsystem
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticTrace
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticWorkflow
import tachiyomi.domain.tsuzuki.integration.model.metadataStartYear
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CanonicalDetailsHero(
    state: CanonicalTitleScreenState.Loaded,
    background: Color,
    onReadTitle: () -> Unit,
    onAddToLibrary: () -> Unit,
    onRemoveFromLibrary: () -> Unit,
    onRefresh: () -> Unit,
    onVisualHeightChanged: (Int) -> Unit = {},
    onArtworkLoadEvent: ((MangaCoverLoadEvent) -> Unit)? = null,
) {
    val recorder = LocalContext.current.appGraph.structuredDiagnosticRecorder
    val trace = remember(state.title.id, recorder.sessionId) {
        DiagnosticTrace.start(
            recorder = recorder,
            workflow = DiagnosticWorkflow.OPEN_TITLE,
            canonicalTitleId = state.title.id,
            subsystem = DiagnosticSubsystem.IMAGE,
        )
    }
    var artworkFailed by remember(state.coverUrl, state.sourceCover) { mutableStateOf(false) }
    val hasArtwork = !artworkFailed && (!state.coverUrl.isNullOrBlank() || state.sourceCover != null)
    val skinColors = defaultSkinColors()
    val density = LocalDensity.current
    val configuration = LocalConfiguration.current
    val toolbarLeadHeight = with(density) { WindowInsets.statusBars.getTop(this).toDp() } + 56.dp
    val usefulViewportHeight = configuration.screenHeightDp.dp - with(density) {
        (WindowInsets.statusBars.getTop(this) + WindowInsets.navigationBars.getBottom(this)).toDp()
    }
    BoxWithConstraints(Modifier.fillMaxWidth().testTag("canonical_details_hero_content")) {
        val artworkLead = canonicalDetailsArtworkLead(usefulViewportHeight, configuration.fontScale)
        Column(Modifier.fillMaxWidth().background(background).padding(bottom = 12.dp)) {
            Box(
                Modifier.fillMaxWidth().background(background)
                    .onSizeChanged { onVisualHeightChanged(it.height) }
                    .testTag("canonical_details_hero_visual")
                    .then(if (hasArtwork) Modifier.heightIn(min = artworkLead) else Modifier),
            ) {
                if (hasArtwork) {
                    Box(
                        Modifier
                            .matchParentSize()
                            .clipToBounds()
                            .testTag("canonical_details_hero_frame")
                            .clearAndSetSemantics {},
                    ) {
                        MangaCoverFrame(
                            data = state.coverUrl ?: state.sourceCover,
                            fallbackData = listOf(state.sourceCover, state.sourceCover?.url),
                            modifier = Modifier.fillMaxSize().testTag("canonical_details_hero_artwork"),
                            shape = RectangleShape,
                            contentScale = ContentScale.Crop,
                            onLoadEvent = { event ->
                                trace.recordArtworkLoad(event)
                                if (event is MangaCoverLoadEvent.Failed && !event.willFallback) artworkFailed = true
                                onArtworkLoadEvent?.invoke(event)
                            },
                        )
                        Box(
                            Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.verticalGradient(
                                        *canonicalDetailsHeroFadeStops(background).toTypedArray(),
                                    ),
                                )
                                .testTag("canonical_details_hero_fade"),
                        )
                    }
                }
                Column(
                    Modifier.fillMaxWidth().align(Alignment.BottomCenter)
                        .padding(start = 16.dp, end = 16.dp, top = toolbarLeadHeight, bottom = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        state.title.displayTitle,
                        Modifier.fillMaxWidth().semantics { heading() }.testTag("canonical_details_hero_title"),
                        color = skinColors.foreground,
                        style = MaterialTheme.typography.headlineLarge,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                    )
                    val genres = detailsHeroGenres(state.genres)
                    if (genres.isNotEmpty()) {
                        Text(
                            genres.map { localizedGenreLabel(it) }.joinToString(" · "),
                            Modifier.fillMaxWidth().testTag("canonical_details_hero_genres"),
                            color = skinColors.secondary,
                            style = MaterialTheme.typography.bodyMedium,
                            textAlign = TextAlign.Center,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
            val year = metadataStartYear(state.startDate)
            val format = editorialFormatLabel(state.editorialFormat)
            if (year != null || format != null) {
                FlowRow(
                    Modifier.fillMaxWidth().testTag("canonical_details_editorial_metadata"),
                    horizontalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterHorizontally),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    year?.let {
                        Text(it, color = skinColors.foreground, style = MaterialTheme.typography.bodyLarge)
                    }
                    format?.let {
                        Text(it, color = skinColors.foreground, style = MaterialTheme.typography.bodyLarge)
                    }
                }
            }
            if (state.tsuzukiRating != null || state.ratings.isNotEmpty()) {
                CompactDetailsRatings(state)
            }
            editorialStatusLabel(state.editorialStatus)?.let {
                Text(
                    it,
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
                    color = skinColors.secondary,
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                )
            }
            Column(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp).padding(top = 8.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                InlineSynopsis(state.title.id, state.description)
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DefaultSkinSpacing.Row),
                ) {
                    if (state.hasReadableChapters) {
                        DefaultSkinPrimaryButton(
                            text = stringResource(
                                if (state.hasReadingProgress) {
                                    MR.strings.tsuzuki_details_continue_reading
                                } else {
                                    MR.strings.tsuzuki_details_start_reading
                                },
                            ),
                            onClick = onReadTitle,
                            enabled = !state.readingStartInProgress,
                            modifier = Modifier.weight(1f),
                            minimumHeight = 52.dp,
                        )
                    }
                    IconButton(
                        onClick = if (state.libraryEntry == null) onAddToLibrary else onRemoveFromLibrary,
                        enabled = !state.libraryMutationInProgress,
                        modifier = Modifier.size(48.dp).background(
                            if (state.libraryEntry ==
                                null
                            ) {
                                skinColors.surface
                            } else {
                                skinColors.surfaceMuted
                            },
                            DefaultSkinShape.Action,
                        ).semantics { selected = state.libraryEntry != null },
                    ) {
                        Icon(
                            if (state.libraryEntry ==
                                null
                            ) {
                                MaterialSymbols.Rounded.BookmarkAdd
                            } else {
                                MaterialSymbols.Rounded.Check
                            },
                            stringResource(
                                if (state.libraryEntry ==
                                    null
                                ) {
                                    MR.strings.tsuzuki_details_add_library
                                } else {
                                    MR.strings.tsuzuki_details_remove_library
                                },
                            ),
                            tint = skinColors.foreground,
                        )
                    }
                }
                if (state.isRefreshing) {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp).height(2.dp),
                        color = skinColors.accent,
                        trackColor = skinColors.surfaceMuted,
                    )
                }
                if (state.refreshError != null) {
                    HorizontalDivider(color = skinColors.outline)
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            stringResource(MR.strings.tsuzuki_details_refresh_error),
                            Modifier.weight(1f),
                            color = skinColors.secondary,
                        )
                        DefaultSkinSecondaryButton(
                            text = stringResource(MR.strings.action_retry),
                            onClick = onRefresh,
                            modifier = Modifier.heightIn(min = 48.dp),
                            compact = false,
                        )
                    }
                }
                if (state.libraryMutationError !=
                    null
                ) {
                    Text(
                        stringResource(MR.strings.tsuzuki_details_library_error),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (state.downloadError !=
                    null
                ) {
                    Text(
                        stringResource(MR.strings.tsuzuki_details_download_error),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (state.chapterActionError !=
                    null
                ) {
                    Text(
                        stringResource(MR.strings.tsuzuki_details_chapter_error),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}

internal fun canonicalDetailsArtworkLead(usefulViewportHeight: Dp, fontScale: Float): Dp =
    (usefulViewportHeight * (0.64f / fontScale.coerceAtLeast(1f))).coerceIn(320.dp, 560.dp)

internal fun canonicalDetailsHeroFadeStops(background: Color): List<Pair<Float, Color>> = listOf(
    0f to background.copy(alpha = 0f),
    0.44f to background.copy(alpha = 0f),
    0.58f to background.copy(alpha = 0.12f),
    0.72f to background.copy(alpha = 0.60f),
    0.88f to background.copy(alpha = 0.94f),
    1f to background,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CompactDetailsRatings(state: CanonicalTitleScreenState.Loaded) {
    val colors = defaultSkinColors()
    val entries = buildList {
        state.tsuzukiRating?.let { rating ->
            if (rating.value.isFinite() && rating.maxValue.isFinite() && rating.maxValue > 0 &&
                rating.value in 0.0..rating.maxValue
            ) {
                add("tsuzuki" to ratingScaleLabel("tsuzuki", rating.value, rating.maxValue))
            }
        }
        state.ratings.forEach { rating ->
            if (rating.value.isFinite() && rating.maxValue.isFinite() && rating.maxValue > 0 &&
                rating.value in 0.0..rating.maxValue
            ) {
                add(rating.providerId to ratingScaleLabel(rating.providerId, rating.value, rating.maxValue))
            }
        }
    }
    if (entries.isEmpty()) return
    val primary = entries.first()
    val additional = entries.drop(1)
    var expanded by rememberSaveable(state.title.id) { mutableStateOf(false) }
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier
                .clip(DefaultSkinShape.Pill)
                .then(
                    if (additional.isNotEmpty()) {
                        Modifier.clickable(role = Role.Button) { expanded = !expanded }
                    } else {
                        Modifier
                    },
                )
                .heightIn(min = 48.dp)
                .padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DetailsRatingBrand(primary.first)
            Text(primary.second, color = colors.foreground, fontWeight = FontWeight.Bold)
            if (additional.isNotEmpty()) {
                Text(
                    text = "+${additional.size}",
                    modifier = Modifier.defaultSkinValuePill(colors.surfaceMuted),
                    color = colors.foreground,
                    style = MaterialTheme.typography.labelMedium,
                )
            }
        }
        if (expanded && additional.isNotEmpty()) {
            DefaultSkinCard(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(horizontal = 12.dp)) {
                    additional.forEachIndexed { index, (provider, score) ->
                        if (index > 0) HorizontalDivider(color = colors.outline.copy(alpha = 0.5f))
                        Row(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            DetailsRatingBrand(provider)
                            Text(
                                integrationDisplayName(provider),
                                modifier = Modifier.weight(1f),
                                color = colors.secondary,
                            )
                            Text(score, color = colors.foreground, fontWeight = FontWeight.Medium)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailsRatingBrand(provider: String) {
    if (provider == "tsuzuki") {
        Image(
            painterResource(R.drawable.tsuzuki_rating),
            stringResource(MR.strings.tsuzuki_details_tsuzuki_rating),
            Modifier.size(20.dp),
        )
    } else {
        IntegrationBrandIcon(providerId = provider, size = 20.dp)
    }
}

@Composable
internal fun DetailsEditorial(state: CanonicalTitleScreenState.Loaded) {
    val colors = defaultSkinColors()
    val locale = LocalConfiguration.current.locales[0] ?: Locale.getDefault()
    val genres = editorialGenres(state.genres)
    val artists = state.artists.filter(String::isNotBlank).distinct()
        .filterNot { name -> state.author?.split(",")?.any { it.trim() == name } == true }
    val publication = listOfNotNull(
        editorialFormatLabel(state.editorialFormat)?.let {
            stringResource(MR.strings.tsuzuki_editorial_skin_format) to it
        },
        state.startDate?.takeIf(String::isNotBlank)?.let {
            stringResource(MR.strings.tsuzuki_editorial_skin_start) to localizedPublicationDate(it, locale)
        },
        state.endDate?.takeIf(String::isNotBlank)?.let {
            stringResource(MR.strings.tsuzuki_editorial_skin_end) to localizedPublicationDate(it, locale)
        },
        state.editorialVolumeCount?.let {
            stringResource(MR.strings.tsuzuki_editorial_skin_volumes) to it.toString()
        },
    )
    val tags = state.tags.map(String::trim).filter(String::isNotBlank).distinct()
    var tagsExpanded by rememberSaveable(state.title.id) { mutableStateOf(false) }
    val hasEditorialFacts = !state.author.isNullOrBlank() ||
        artists.isNotEmpty() || genres.isNotEmpty() || publication.isNotEmpty() ||
        state.tags.any(String::isNotBlank)

    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        state.author?.takeIf(String::isNotBlank)?.let {
            EditorialSection(stringResource(MR.strings.tsuzuki_details_creation), it)
        }
        if (artists.isNotEmpty()) {
            EditorialSection(stringResource(MR.strings.tsuzuki_details_artists), artists.joinToString(" · "))
        }
        if (genres.isNotEmpty()) {
            EditorialTags(stringResource(MR.strings.tsuzuki_details_genres), genres.map { localizedGenreLabel(it) })
        }
        if (publication.isNotEmpty()) {
            DefaultSkinCard {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        stringResource(MR.strings.tsuzuki_details_publication),
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.secondary,
                    )
                    publication.forEachIndexed { index, (label, value) ->
                        if (index > 0) HorizontalDivider(color = colors.outline)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                label,
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.secondary,
                            )
                            Text(
                                value,
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.foreground,
                                textAlign = TextAlign.End,
                            )
                        }
                    }
                }
            }
        }
        if (tags.isNotEmpty()) {
            EditorialTags(
                title = stringResource(MR.strings.tsuzuki_details_tags),
                values = if (tagsExpanded) tags else tags.take(EDITORIAL_TAG_PREVIEW_LIMIT),
            )
            if (tags.size > EDITORIAL_TAG_PREVIEW_LIMIT) {
                DefaultSkinSecondaryButton(
                    text = if (tagsExpanded) {
                        stringResource(MR.strings.tsuzuki_editorial_skin_less)
                    } else {
                        stringResource(MR.strings.tsuzuki_editorial_skin_all, tags.size)
                    },
                    modifier = Modifier.fillMaxWidth(),
                    onClick = { tagsExpanded = !tagsExpanded },
                )
            }
        }
        if (!hasEditorialFacts) {
            Text(
                stringResource(MR.strings.tsuzuki_details_editorial_empty),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.secondary,
            )
        }
    }
}

/** Editorial facts keep all available genres; only the Hero is limited to three. */
internal fun editorialGenres(genres: List<String>): List<String> =
    genres.map(String::trim).filter(String::isNotBlank).distinct()

private const val EDITORIAL_TAG_PREVIEW_LIMIT = 8

@Composable
private fun EditorialSection(title: String, text: String) {
    val colors = defaultSkinColors()
    DefaultSkinCard {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(title, style = MaterialTheme.typography.labelLarge, color = colors.secondary)
            Text(text, style = MaterialTheme.typography.bodyMedium, color = colors.foreground)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EditorialTags(title: String, values: List<String>) {
    val colors = defaultSkinColors()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(title, style = MaterialTheme.typography.labelLarge, color = colors.secondary)
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            values.forEach { value ->
                Text(
                    text = value,
                    modifier = Modifier.defaultSkinValuePill(colors.surfaceMuted),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.foreground,
                )
            }
        }
    }
}

@Composable
private fun editorialFormatLabel(value: String?): String? = when (value) {
    "MANGA" -> stringResource(MR.strings.tsuzuki_details_format_manga)
    "WEBTOON" -> stringResource(MR.strings.tsuzuki_details_format_webtoon)
    "ONE_SHOT" -> stringResource(MR.strings.tsuzuki_details_format_one_shot)
    "MANHWA" -> stringResource(MR.strings.tsuzuki_details_format_manhwa)
    "MANHUA" -> stringResource(MR.strings.tsuzuki_details_format_manhua)
    "DOUJIN" -> stringResource(MR.strings.tsuzuki_details_format_doujin)
    "NOVEL" -> stringResource(MR.strings.tsuzuki_details_format_novel)
    else -> null
}

@Composable
private fun editorialStatusLabel(value: String?): String? = when (value) {
    "ONGOING" -> stringResource(MR.strings.tsuzuki_details_status_ongoing)
    "COMPLETED", "FINISHED" -> stringResource(MR.strings.tsuzuki_details_status_finished)
    "ON_HIATUS", "HIATUS" -> stringResource(MR.strings.tsuzuki_details_status_hiatus)
    "CANCELLED" -> stringResource(MR.strings.tsuzuki_details_status_cancelled)
    "UPCOMING", "NOT_YET_RELEASED" -> stringResource(MR.strings.tsuzuki_details_status_upcoming)
    else -> null
}

/** Keep real genres in their editorial order without empty labels or excessive wrapping. */
internal fun detailsHeroGenres(genres: List<String>): List<String> = genres.filter(String::isNotBlank).take(3)

/** Partial dates and unknown provider formats retain their original precision. */
internal fun localizedPublicationDate(raw: String, locale: Locale): String =
    if (raw.matches(Regex("\\d{4}-\\d{2}-\\d{2}"))) {
        runCatching {
            LocalDate.parse(raw).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale))
        }.getOrDefault(raw)
    } else {
        raw
    }
