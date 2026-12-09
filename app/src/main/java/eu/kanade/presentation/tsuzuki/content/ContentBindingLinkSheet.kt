package eu.kanade.presentation.tsuzuki.content

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.manga.components.MangaCover
import eu.kanade.presentation.tsuzuki.components.DefaultSkinAdaptiveSheet
import eu.kanade.presentation.tsuzuki.components.DefaultSkinListActionRow
import eu.kanade.presentation.tsuzuki.components.DefaultSkinListSurface
import eu.kanade.presentation.tsuzuki.components.DefaultSkinPrimaryButton
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSecondaryButton
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSheetHeader
import eu.kanade.presentation.tsuzuki.components.defaultSkinColors
import eu.kanade.tachiyomi.ui.tsuzuki.content.ContentBindingLinkState
import tachiyomi.domain.tsuzuki.addon.AddonId
import tachiyomi.domain.tsuzuki.source.model.ScoredSourceCandidate
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/**
 * Add-on search results are discovery evidence, not chapter options. Only confirmed candidates
 * are linked, and the user may continue to another bounded batch without closing the sheet.
 */
@Composable
fun ContentBindingLinkSheet(
    state: ContentBindingLinkState,
    onSelectAddon: (AddonId) -> Unit,
    onConfirmCandidate: (ScoredSourceCandidate) -> Unit,
    onSearchMore: () -> Unit,
    onBack: () -> Unit,
    onDismiss: () -> Unit,
    providerLabels: ContentProviderLabels? = null,
) {
    DefaultSkinAdaptiveSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            DefaultSkinSheetHeader(
                title = providerLabels?.bindingTitle ?: stringResource(MR.strings.tsuzuki_content_panel_link_title),
            )
            when (state) {
                ContentBindingLinkState.Idle, ContentBindingLinkState.Loading -> {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(20.dp),
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        CircularProgressIndicator()
                    }
                }
                is ContentBindingLinkState.Addons -> {
                    if (state.enabled.isEmpty()) {
                        Text(
                            providerLabels?.bindingEmpty
                                ?: stringResource(MR.strings.tsuzuki_content_panel_link_empty),
                        )
                    } else {
                        Text(
                            providerLabels?.bindingChoice
                                ?: stringResource(MR.strings.tsuzuki_content_panel_link_choice),
                        )
                        DefaultSkinListSurface {
                            LazyColumn(modifier = Modifier.heightIn(max = 440.dp)) {
                                itemsIndexed(state.enabled, key = { _, addon -> addon.id.value }) { index, addon ->
                                    DefaultSkinListActionRow(
                                        onClick = { onSelectAddon(addon.id) },
                                        showDivider = index < state.enabled.lastIndex,
                                    ) {
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(addon.displayName, style = MaterialTheme.typography.bodyLarge)
                                            Text(
                                                addon.versionName,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = defaultSkinColors().secondary,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
                is ContentBindingLinkState.SearchResults -> {
                    Text(stringResource(MR.strings.tsuzuki_content_panel_link_search, state.addon.displayName))
                    if (state.isSearching) CircularProgressIndicator()

                    Text(stringResource(MR.strings.tsuzuki_content_panel_link_resolved, state.boundCount))
                    if (state.existingBindingCount > 0) {
                        Text(
                            stringResource(MR.strings.tsuzuki_content_panel_link_existing, state.existingBindingCount),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    if (state.emptySourceCount > 0) {
                        Text(
                            stringResource(MR.strings.tsuzuki_content_panel_link_empty_sources, state.emptySourceCount),
                        )
                    }
                    if (state.noMatchSourceCount > 0) {
                        Text(stringResource(MR.strings.tsuzuki_content_panel_link_no_match, state.noMatchSourceCount))
                    }
                    if (state.failureCount > 0) {
                        Text(
                            stringResource(MR.strings.tsuzuki_content_panel_link_failed, state.failureCount),
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                    state.error?.let { Text(providerLabels?.error ?: it, color = MaterialTheme.colorScheme.error) }

                    if (state.confirmationCandidates.isNotEmpty()) {
                        Text(
                            stringResource(MR.strings.tsuzuki_content_panel_link_confirm),
                            style = MaterialTheme.typography.bodySmall,
                        )
                        DefaultSkinListSurface {
                            LazyColumn(modifier = Modifier.heightIn(max = 360.dp)) {
                                itemsIndexed(
                                    state.confirmationCandidates,
                                    key = { _, item ->
                                        item.candidate.sourceId.toString() + ":" + item.candidate.sourceUrl
                                    },
                                ) { index, item ->
                                    val candidate = item.candidate
                                    DefaultSkinListActionRow(
                                        onClick = { onConfirmCandidate(item) },
                                        enabled = !state.isConfirming,
                                        showDivider = index < state.confirmationCandidates.lastIndex,
                                    ) {
                                        MangaCover.Book(
                                            data = candidate.thumbnailUrl,
                                            contentDescription = candidate.title,
                                            modifier = Modifier.width(56.dp),
                                        )
                                        Column(
                                            modifier = Modifier.weight(1f),
                                            verticalArrangement = Arrangement.spacedBy(3.dp),
                                        ) {
                                            Text(candidate.title, style = MaterialTheme.typography.titleMedium)
                                            Text(
                                                candidate.sourceName + " · " + candidate.language,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = defaultSkinColors().secondary,
                                            )
                                            candidate.author?.takeIf(String::isNotBlank)?.let { Text(it) }
                                            Text(
                                                candidate.sourceUrl,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = defaultSkinColors().secondary,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    if (state.isConfirming) {
                        Text(stringResource(MR.strings.tsuzuki_content_panel_link_saving))
                        CircularProgressIndicator()
                    }
                    if (!state.isSearching && !state.isConfirming && state.remainingSourceCount > 0) {
                        DefaultSkinPrimaryButton(
                            text = stringResource(
                                MR.strings.tsuzuki_content_panel_link_more,
                                state.remainingSourceCount,
                            ),
                            onClick = onSearchMore,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    DefaultSkinSecondaryButton(
                        text = providerLabels?.choose ?: stringResource(MR.strings.tsuzuki_content_panel_link_another),
                        onClick = onBack,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                is ContentBindingLinkState.Error -> {
                    Text(providerLabels?.error ?: state.message, color = MaterialTheme.colorScheme.error)
                    DefaultSkinSecondaryButton(
                        text = providerLabels?.choose ?: stringResource(MR.strings.tsuzuki_content_panel_link_another),
                        onClick = onBack,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            DefaultSkinSecondaryButton(
                text = stringResource(MR.strings.tsuzuki_library_done),
                onClick = onDismiss,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
