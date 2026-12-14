package eu.kanade.presentation.tsuzuki.catalog

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.manga.components.MangaCover
import eu.kanade.presentation.tsuzuki.components.DefaultSkinAdaptiveSheet
import eu.kanade.presentation.tsuzuki.components.DefaultSkinPrimaryButton
import eu.kanade.presentation.tsuzuki.components.DefaultSkinTag
import eu.kanade.presentation.tsuzuki.components.defaultSkinColors
import eu.kanade.presentation.tsuzuki.integration.IntegrationAttribution
import eu.kanade.presentation.tsuzuki.integration.TsuzukiRatingSummary
import eu.kanade.presentation.tsuzuki.integration.ratingSummaryEntries
import eu.kanade.tachiyomi.ui.tsuzuki.catalog.LibraryActionState
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.BookmarkAdd
import mihon.icons.materialsymbols.rounded.Check
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemFormat
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItemStatus
import tachiyomi.domain.tsuzuki.catalog.model.preferredDisplayTitle
import tachiyomi.domain.tsuzuki.catalog.model.safeExternalIdsOrNull
import tachiyomi.domain.tsuzuki.catalog.model.safeTagEvidence
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CatalogItemDetailSheet(
    item: CatalogItem,
    libraryActionState: LibraryActionState = LibraryActionState.Idle,
    onAddToLibrary: () -> Unit = {},
    readOnly: Boolean = false,
    onDismissRequest: () -> Unit,
) {
    DefaultSkinAdaptiveSheet(
        onDismissRequest = onDismissRequest,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
        ) {
            IntegrationAttribution(providerId = item.provider, size = 16.dp)
            Spacer(modifier = Modifier.height(12.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
            ) {
                MangaCover.Book(
                    data = item.coverUrl,
                    contentDescription = item.preferredDisplayTitle(),
                    modifier = Modifier.width(100.dp),
                )

                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 16.dp),
                ) {
                    Text(
                        text = item.preferredDisplayTitle(),
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                    )

                    Spacer(modifier = Modifier.height(4.dp))

                    if (item.format != CatalogItemFormat.UNKNOWN) {
                        Text(
                            text = "Format: ${item.format.name.lowercase().replaceFirstChar { it.uppercase() }}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    if (item.status != CatalogItemStatus.UNKNOWN) {
                        Text(
                            text = "Status: ${item.status.name.lowercase().replaceFirstChar { it.uppercase() }}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    TsuzukiRatingSummary(
                        tsuzukiRating = item.tsuzukiRating,
                        providerRatings = item.ratingSummaryEntries(),
                        modifier = Modifier.padding(top = 6.dp),
                        stateKey = "catalog-sheet:${item.provider}:${item.providerId}",
                    )

                    if (item.chapterCount != null) {
                        Text(
                            text = "Chapters: ${item.chapterCount}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    if (item.volumeCount != null) {
                        Text(
                            text = "Volumes: ${item.volumeCount}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(16.dp))

            val colors = defaultSkinColors()
            if (readOnly) {
                Text(
                    text = stringResource(MR.strings.tsuzuki_anilist_preview_read_only),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                DefaultSkinPrimaryButton(
                    text = when (libraryActionState) {
                        is LibraryActionState.Saving -> "Adding to Library…"
                        is LibraryActionState.Saved -> "In Library"
                        is LibraryActionState.Error -> "Retry Add to Library"
                        is LibraryActionState.Idle -> "Add to Library"
                    },
                    onClick = onAddToLibrary,
                    enabled = libraryActionState !is LibraryActionState.Saving &&
                        libraryActionState !is LibraryActionState.Saved,
                    modifier = Modifier.fillMaxWidth(),
                    legacyNative = true,
                    leadingContent = {
                        if (libraryActionState is LibraryActionState.Saving) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = if (colors.isProgressive) {
                                    LocalContentColor.current
                                } else {
                                    MaterialTheme.colorScheme.onPrimary
                                },
                            )
                        } else {
                            Icon(
                                imageVector = if (libraryActionState is LibraryActionState.Saved) {
                                    MaterialSymbols.Rounded.Check
                                } else {
                                    MaterialSymbols.Rounded.BookmarkAdd
                                },
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                        if (!colors.isProgressive) Spacer(modifier = Modifier.width(8.dp))
                    },
                )

                if (libraryActionState is LibraryActionState.Error) {
                    Spacer(modifier = Modifier.height(4.dp))
                    Text(
                        text = libraryActionState.error.message ?: "Failed to add to library",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }

            if (item.authors.isNotEmpty() || item.artists.isNotEmpty()) {
                Spacer(modifier = Modifier.height(12.dp))
                listOf("Authors" to item.authors, "Artists" to item.artists).forEach { (label, names) ->
                    if (names.isNotEmpty()) {
                        Text(
                            text = label,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = names.joinToString(", "),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                    }
                }
            }

            if (item.genres.isNotEmpty()) {
                Spacer(modifier = Modifier.height(12.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    item.genres.forEach { genre ->
                        if (colors.isProgressive) {
                            DefaultSkinTag(text = genre)
                        } else {
                            SuggestionChip(
                                onClick = {},
                                label = { Text(text = genre, style = MaterialTheme.typography.labelSmall) },
                            )
                        }
                    }
                }
            }

            val visibleTags = if (item.tagEvidence.isNotEmpty()) {
                item.safeTagEvidence()
                    .filter { tag ->
                        tag.isSpoiler != true && tag.isGeneralSpoiler != true && tag.isAdult != true &&
                            (!tag.provider.equals("anilist", ignoreCase = true) || tag.isSpoiler == false)
                    }
                    .map { it.label }
                    .distinct()
            } else if (item.safeExternalIdsOrNull() != null && !item.provider.equals("anilist", ignoreCase = true)) {
                item.tags.distinct()
            } else {
                emptyList()
            }
            if (visibleTags.isNotEmpty()) {
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = "Tags",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    visibleTags.take(12).forEach { tag ->
                        if (colors.isProgressive) {
                            DefaultSkinTag(text = tag)
                        } else {
                            SuggestionChip(
                                onClick = {},
                                label = { Text(text = tag, style = MaterialTheme.typography.labelSmall) },
                            )
                        }
                    }
                }
            }

            item.synopsis?.takeIf { it.isNotBlank() }?.let { synopsis ->
                Spacer(modifier = Modifier.height(16.dp))
                Text(
                    text = "Synopsis",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = synopsis,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}
