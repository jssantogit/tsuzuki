package eu.kanade.presentation.tsuzuki.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Check
import mihon.icons.materialsymbols.rounded.Refresh
import mihon.icons.materialsymbols.rounded.Search
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemStatus
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource

/** Presentation-only filters: never change provider identity or mutate the configured List. */
internal data class CatalogViewFilters(
    val formats: Set<CatalogItemFormat> = emptySet(),
    val statuses: Set<CatalogItemStatus> = emptySet(),
    val genres: Set<String> = emptySet(),
) {
    val active: Boolean get() = formats.isNotEmpty() || statuses.isNotEmpty() || genres.isNotEmpty()

    fun matches(item: CatalogItem, query: String = ""): Boolean {
        val term = query.trim()
        return (
            term.isEmpty() || item.title.contains(term, ignoreCase = true) ||
                item.titles.values.any { it.contains(term, ignoreCase = true) }
            ) &&
            (formats.isEmpty() || item.format in formats) &&
            (statuses.isEmpty() || item.status in statuses) &&
            (genres.isEmpty() || item.genres.any { it.trim() in genres })
    }
}

/** A filter can be opened only when there is a real facet or an applied filter to clear. */
internal fun catalogViewFiltersAvailable(items: List<CatalogItem>, filters: CatalogViewFilters): Boolean =
    filters.active || items.any {
        it.format != CatalogItemFormat.UNKNOWN ||
            it.status != CatalogItemStatus.UNKNOWN ||
            it.genres.any(String::isNotBlank)
    }

private fun <T> Set<T>.toggled(value: T): Set<T> = if (value in this) this - value else this + value

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CatalogViewFilterSheet(
    items: List<CatalogItem>,
    filters: CatalogViewFilters,
    onChange: (CatalogViewFilters) -> Unit,
    onDismiss: () -> Unit,
) {
    var showGenres by rememberSaveable { mutableStateOf(false) }
    var genreQuery by rememberSaveable { mutableStateOf("") }
    val colors = defaultSkinColors()
    val panelReveal = remember(showGenres) { Animatable(0.8f) }
    LaunchedEffect(panelReveal) {
        panelReveal.animateTo(1f, animationSpec = tween(durationMillis = 160))
    }
    val rootScroll = rememberScrollState()
    val genreScroll = rememberScrollState()
    val genres = (
        items.flatMap { it.genres }.map(String::trim).filter(String::isNotBlank).toSet() +
            filters.genres
        ).sorted()
    val formats = (items.map { it.format }.toSet() + filters.formats)
        .filter { it != CatalogItemFormat.UNKNOWN }.sortedBy { it.ordinal }
    val statuses = (items.map { it.status }.toSet() + filters.statuses)
        .filter { it != CatalogItemStatus.UNKNOWN }.sortedBy { it.ordinal }
    DefaultSkinSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier.fillMaxWidth()
                .padding(horizontal = DefaultSkinSpacing.PageHorizontal).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            DefaultSkinPanelHeader(
                title = stringResource(
                    if (showGenres) MR.strings.tsuzuki_details_genres else MR.strings.tsuzuki_library_filters,
                ),
                onBack = if (showGenres) {
                    { showGenres = false }
                } else {
                    null
                },
            ) {
                if (!showGenres) {
                    DefaultSkinToolbarAction(onClick = { onChange(CatalogViewFilters()) }, filled = false) {
                        Icon(MaterialSymbols.Rounded.Refresh, stringResource(MR.strings.tsuzuki_library_clear_filters))
                    }
                }
                DefaultSkinToolbarAction(onClick = onDismiss) {
                    Icon(MaterialSymbols.Rounded.Check, stringResource(MR.strings.tsuzuki_library_done))
                }
            }

            if (showGenres) {
                DefaultSkinTextField(
                    value = genreQuery,
                    onValueChange = { genreQuery = it },
                    label = stringResource(MR.strings.tsuzuki_catalog_search_genres),
                    placeholder = stringResource(MR.strings.tsuzuki_catalog_search_genres),
                    showLabel = false,
                    leadingContent = {
                        Icon(
                            MaterialSymbols.Rounded.Search,
                            contentDescription = null,
                            modifier = Modifier.size(20.dp),
                            tint = colors.secondary,
                        )
                    },
                )
                if (filters.genres.isNotEmpty()) {
                    DefaultSkinSectionLabel(
                        pluralStringResource(
                            MR.plurals.tsuzuki_list_builder_selected_count,
                            filters.genres.size,
                            filters.genres.size,
                        ),
                    )
                }
                val term = genreQuery.trim()
                val visibleGenres = genres.map { it to localizedGenreLabel(it) }
                    .filter { (native, label) ->
                        term.isEmpty() || native.contains(term, ignoreCase = true) ||
                            label.contains(term, ignoreCase = true)
                    }
                    .sortedBy { it.second.lowercase() }
                    .sortedWith(compareBy({ genrePresentationPriority(it.first) }, { it.second.lowercase() }))
                Column(
                    modifier = Modifier.fillMaxWidth().weight(1f, fill = false)
                        .graphicsLayer { alpha = panelReveal.value }
                        .verticalScroll(genreScroll),
                ) {
                    if (visibleGenres.isEmpty()) {
                        Text(
                            text = stringResource(MR.strings.no_results_found),
                            color = colors.secondary,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    } else {
                        DefaultSkinCard(modifier = Modifier.fillMaxWidth()) {
                            Column {
                                visibleGenres.forEachIndexed { index, (genre, _) ->
                                    if (index > 0) {
                                        HorizontalDivider(
                                            modifier = Modifier.padding(horizontal = 12.dp),
                                            color = colors.outline.copy(alpha = 0.5f),
                                        )
                                    }
                                    val selected = genre in filters.genres
                                    Row(
                                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                            .clickable(role = Role.Checkbox) {
                                                onChange(filters.copy(genres = filters.genres.toggled(genre)))
                                            }
                                            .semantics { this.selected = selected }
                                            .padding(horizontal = 12.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    ) {
                                        Text(
                                            text = localizedGenreLabel(genre),
                                            modifier = Modifier.weight(1f),
                                            color = colors.foreground,
                                            style = MaterialTheme.typography.bodyMedium,
                                        )
                                        if (selected) {
                                            Icon(
                                                MaterialSymbols.Rounded.Check,
                                                contentDescription = null,
                                                tint = colors.accent,
                                                modifier = Modifier.size(20.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                Column(
                    modifier = Modifier.fillMaxWidth().weight(1f, fill = false)
                        .graphicsLayer { alpha = panelReveal.value }
                        .verticalScroll(rootScroll),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    if (formats.isNotEmpty()) {
                        DefaultSkinSectionLabel(stringResource(MR.strings.tsuzuki_library_format))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            formats.forEach { format ->
                                DefaultSkinChoiceChip(
                                    text = catalogViewFormatLabel(format),
                                    selected = format in filters.formats,
                                    onClick = { onChange(filters.copy(formats = filters.formats.toggled(format))) },
                                )
                            }
                        }
                    }
                    if (statuses.isNotEmpty()) {
                        DefaultSkinSectionLabel(stringResource(MR.strings.tsuzuki_details_publication))
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            statuses.forEach { status ->
                                DefaultSkinChoiceChip(
                                    text = catalogViewStatusLabel(status),
                                    selected = status in filters.statuses,
                                    onClick = { onChange(filters.copy(statuses = filters.statuses.toggled(status))) },
                                )
                            }
                        }
                    }
                    if (genres.isNotEmpty()) {
                        DefaultSkinSectionLabel(stringResource(MR.strings.tsuzuki_details_genres))
                        DefaultSkinCard(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                                        .clickable(role = Role.Button, onClick = { showGenres = true }),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = stringResource(MR.strings.tsuzuki_catalog_select_genres),
                                        modifier = Modifier.weight(1f),
                                        color = colors.foreground,
                                    )
                                    if (filters.genres.isNotEmpty()) {
                                        Text(
                                            text = filters.genres.size.toString(),
                                            color = colors.secondary,
                                            style = MaterialTheme.typography.labelMedium,
                                        )
                                    }
                                    DefaultSkinSelectorChevron()
                                }
                                if (filters.genres.isNotEmpty()) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalArrangement = Arrangement.spacedBy(2.dp),
                                    ) {
                                        filters.genres.sorted().forEach { genre ->
                                            DefaultSkinChoiceChip(
                                                text = "${localizedGenreLabel(genre)} ×",
                                                selected = true,
                                                onClick = {
                                                    onChange(filters.copy(genres = filters.genres - genre))
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun catalogViewFormatLabel(format: CatalogItemFormat): String = when (format) {
    CatalogItemFormat.MANGA -> stringResource(MR.strings.tsuzuki_details_format_manga)
    CatalogItemFormat.WEBTOON -> stringResource(MR.strings.tsuzuki_details_format_webtoon)
    CatalogItemFormat.ONE_SHOT -> stringResource(MR.strings.tsuzuki_details_format_one_shot)
    CatalogItemFormat.MANHWA -> stringResource(MR.strings.tsuzuki_details_format_manhwa)
    CatalogItemFormat.MANHUA -> stringResource(MR.strings.tsuzuki_details_format_manhua)
    CatalogItemFormat.DOUJIN -> stringResource(MR.strings.tsuzuki_details_format_doujin)
    CatalogItemFormat.NOVEL -> stringResource(MR.strings.tsuzuki_details_format_novel)
    CatalogItemFormat.UNKNOWN -> stringResource(MR.strings.tsuzuki_search_other_formats)
}

@Composable
private fun catalogViewStatusLabel(status: CatalogItemStatus): String = when (status) {
    CatalogItemStatus.ONGOING -> stringResource(MR.strings.tsuzuki_details_status_ongoing)
    CatalogItemStatus.COMPLETED -> stringResource(MR.strings.tsuzuki_details_status_finished)
    CatalogItemStatus.ON_HIATUS -> stringResource(MR.strings.tsuzuki_details_status_hiatus)
    CatalogItemStatus.CANCELLED -> stringResource(MR.strings.tsuzuki_details_status_cancelled)
    CatalogItemStatus.UNKNOWN -> status.name
}
