package eu.kanade.presentation.tsuzuki.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Check
import mihon.icons.materialsymbols.rounded.Refresh
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemStatus
import tachiyomi.i18n.MR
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

private fun <T> Set<T>.toggled(value: T): Set<T> = if (value in this) this - value else this + value

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CatalogViewFilterSheet(
    items: List<CatalogItem>,
    filters: CatalogViewFilters,
    onChange: (CatalogViewFilters) -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = defaultSkinColors()
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        containerColor = colors.surface,
        contentColor = colors.foreground,
        tonalElevation = 0.dp,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = DefaultSkinSpacing.PageHorizontal).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DefaultSkinPageTitle(stringResource(MR.strings.tsuzuki_library_filters), Modifier.weight(1f))
                DefaultSkinToolbarAction(onClick = { onChange(CatalogViewFilters()) }) {
                    Icon(MaterialSymbols.Rounded.Refresh, stringResource(MR.strings.tsuzuki_library_clear_filters))
                }
                DefaultSkinToolbarAction(onClick = onDismiss) {
                    Icon(MaterialSymbols.Rounded.Check, stringResource(MR.strings.tsuzuki_library_done))
                }
            }
            DefaultSkinSectionLabel(stringResource(MR.strings.tsuzuki_library_format))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                (items.map { it.format }.toSet() + filters.formats)
                    .filter { it != CatalogItemFormat.UNKNOWN }.sortedBy { it.ordinal }.forEach { format ->
                        DefaultSkinChoiceChip(
                            text = catalogViewFormatLabel(format),
                            selected = format in filters.formats,
                            onClick = { onChange(filters.copy(formats = filters.formats.toggled(format))) },
                        )
                    }
            }
            DefaultSkinSectionLabel(stringResource(MR.strings.tsuzuki_details_publication))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                (items.map { it.status }.toSet() + filters.statuses)
                    .filter { it != CatalogItemStatus.UNKNOWN }.sortedBy { it.ordinal }.forEach { status ->
                        DefaultSkinChoiceChip(
                            text = catalogViewStatusLabel(status),
                            selected = status in filters.statuses,
                            onClick = { onChange(filters.copy(statuses = filters.statuses.toggled(status))) },
                        )
                    }
            }
            val genres = (
                items.flatMap { it.genres }.map(String::trim).filter(String::isNotBlank).toSet() +
                    filters.genres
                ).sorted()
            if (genres.isNotEmpty()) {
                DefaultSkinSectionLabel(stringResource(MR.strings.tsuzuki_details_genres))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    genres.forEach { genre ->
                        DefaultSkinChoiceChip(
                            text = genre,
                            selected = genre in filters.genres,
                            onClick = { onChange(filters.copy(genres = filters.genres.toggled(genre))) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun catalogViewFormatLabel(format: CatalogItemFormat): String = when (format) {
    CatalogItemFormat.MANGA -> stringResource(MR.strings.tsuzuki_details_format_manga)
    CatalogItemFormat.WEBTOON -> stringResource(MR.strings.tsuzuki_details_format_webtoon)
    CatalogItemFormat.ONE_SHOT -> stringResource(MR.strings.tsuzuki_details_format_one_shot)
    CatalogItemFormat.MANHWA -> stringResource(MR.strings.tsuzuki_details_format_manhwa)
    CatalogItemFormat.MANHUA -> stringResource(MR.strings.tsuzuki_details_format_manhua)
    CatalogItemFormat.DOUJIN -> stringResource(MR.strings.tsuzuki_details_format_doujin)
    CatalogItemFormat.NOVEL -> stringResource(MR.strings.tsuzuki_details_format_novel)
    CatalogItemFormat.UNKNOWN -> format.name
}

@Composable
private fun catalogViewStatusLabel(status: CatalogItemStatus): String = when (status) {
    CatalogItemStatus.ONGOING -> stringResource(MR.strings.tsuzuki_details_status_ongoing)
    CatalogItemStatus.COMPLETED -> stringResource(MR.strings.tsuzuki_details_status_finished)
    CatalogItemStatus.ON_HIATUS -> stringResource(MR.strings.tsuzuki_details_status_hiatus)
    CatalogItemStatus.CANCELLED -> stringResource(MR.strings.tsuzuki_details_status_cancelled)
    CatalogItemStatus.UNKNOWN -> status.name
}
