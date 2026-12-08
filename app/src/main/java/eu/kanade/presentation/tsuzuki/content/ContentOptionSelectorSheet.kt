package eu.kanade.presentation.tsuzuki.content

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.components.AdaptiveSheet
import eu.kanade.presentation.tsuzuki.components.DefaultSkinListActionRow
import eu.kanade.presentation.tsuzuki.components.DefaultSkinListSurface
import eu.kanade.presentation.tsuzuki.components.DefaultSkinPrimaryButton
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSecondaryButton
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSheetHeader
import eu.kanade.presentation.tsuzuki.components.defaultSkinColors
import eu.kanade.tachiyomi.ui.tsuzuki.content.ContentOptionPresentation
import eu.kanade.tachiyomi.ui.tsuzuki.content.ContentSelectorScreenState
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import java.text.DateFormat
import java.util.Date

/** Search can be offered only when the selected chapter has no real reading option. */
internal fun ContentSelectorScreenState.sourceDiscoveryTitleId(): String? = when (this) {
    ContentSelectorScreenState.Loading -> null
    is ContentSelectorScreenState.Discovering -> this.canonicalTitleId
    is ContentSelectorScreenState.Ready -> this.canonicalTitleId.takeIf { options.isEmpty() }
    is ContentSelectorScreenState.Empty -> this.canonicalTitleId
    is ContentSelectorScreenState.Error -> this.canonicalTitleId
}

internal fun ContentSelectorScreenState.shouldOfferSourceDiscovery(): Boolean =
    sourceDiscoveryTitleId() != null

internal fun sourceDiscoveryAction(
    state: ContentSelectorScreenState,
    onFindOrAddSource: ((canonicalTitleId: String) -> Unit)?,
): (() -> Unit)? {
    val canonicalTitleId = state.sourceDiscoveryTitleId() ?: return null
    val action = onFindOrAddSource ?: return null
    return { action(canonicalTitleId) }
}

/** Existing readable options must not hide the ability to add other languages. */
internal fun additionalSourcesAction(
    state: ContentSelectorScreenState,
    onFindOrAddSource: ((canonicalTitleId: String) -> Unit)?,
): (() -> Unit)? {
    val ready = state as? ContentSelectorScreenState.Ready ?: return null
    if (ready.options.isEmpty()) return null
    val action = onFindOrAddSource ?: return null
    return { action(ready.canonicalTitleId) }
}

internal fun emptySelectorMessage(
    state: ContentSelectorScreenState.Empty,
    providerLabels: ContentProviderLabels? = null,
): String? = when {
    state.noEnabledAddon ->
        providerLabels?.noEnabled
            ?: (
                "No selectable reading sources are available here. Enable or install a reading Add-on, " +
                    "or add a compatible Provider."
                )
    state.confirmationRequired ->
        providerLabels?.confirmationRequired
            ?: "Possible editions were found, but you must confirm the correct one. Choose an Add-on."
    state.timedOut ->
        providerLabels?.timedOut
            ?: "The initial search has finished its time budget. Choose an Add-on to search further or retry."
    state.discoveryAttempted ->
        providerLabels?.notFound
            ?: "No verified chapter was found in the initial sources. Choose another Add-on to search more."
    else -> null
}

@Composable
fun ContentOptionSelectorSheet(
    state: ContentSelectorScreenState,
    onSelect: (ContentOptionPresentation) -> Unit,
    activeOptionKey: String? = null,
    activeContentLabel: String? = null,
    onRetry: () -> Unit,
    onOpenAddonsSettings: () -> Unit,
    onFindOrAddSource: ((canonicalTitleId: String) -> Unit)? = null,
    onCancelDiscovery: (() -> Unit)? = null,
    onDismissRequest: () -> Unit,
    providerLabels: ContentProviderLabels? = null,
) {
    AdaptiveSheet(onDismissRequest = onDismissRequest) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            DefaultSkinSheetHeader(title = stringResource(MR.strings.tsuzuki_content_selector_title))
            activeContentLabel?.takeIf(String::isNotBlank)?.let { label ->
                Text(
                    text = stringResource(MR.strings.tsuzuki_content_panel_reading_now_source, label),
                    style = MaterialTheme.typography.bodyMedium,
                    color = defaultSkinColors().secondary,
                )
            }

            when (state) {
                ContentSelectorScreenState.Loading -> {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 24.dp),
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        CircularProgressIndicator()
                    }
                }

                is ContentSelectorScreenState.Discovering -> {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            CircularProgressIndicator()
                            Text(
                                providerLabels?.searching?.invoke(state.addonCount)
                                    ?: stringResource(MR.strings.tsuzuki_content_panel_searching, state.addonCount),
                            )
                        }
                        if (state.failedAttempts > 0) {
                            Text(
                                stringResource(MR.strings.tsuzuki_content_panel_failed_attempts, state.failedAttempts),
                                style = MaterialTheme.typography.bodySmall,
                                color = defaultSkinColors().secondary,
                            )
                        }
                        if (state.confirmationRequired) {
                            Text(
                                stringResource(MR.strings.tsuzuki_content_panel_confirm_edition),
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        onCancelDiscovery?.let { onCancel ->
                            DefaultSkinSecondaryButton(
                                text = stringResource(MR.strings.tsuzuki_content_panel_stop),
                                onClick = onCancel,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        sourceDiscoveryAction(state, onFindOrAddSource)?.let { onClick ->
                            DefaultSkinPrimaryButton(
                                text = providerLabels?.choose
                                    ?: stringResource(MR.strings.tsuzuki_content_panel_choose),
                                onClick = onClick,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }

                is ContentSelectorScreenState.Ready -> {
                    if (state.shouldOfferSourceDiscovery()) {
                        SelectorUnavailableContent(
                            message = stringResource(MR.strings.tsuzuki_content_no_options),
                            onRetry = onRetry,
                            onOpenAddonsSettings = onOpenAddonsSettings,
                            onFindOrAddSource = sourceDiscoveryAction(state, onFindOrAddSource),
                            providerLabels = providerLabels,
                        )
                    } else {
                        if (state.failedProviderCount > 0) {
                            Text(
                                text = providerLabels?.failed?.invoke(state.failedProviderCount)
                                    ?: stringResource(
                                        MR.strings.tsuzuki_content_panel_failed_sources,
                                        state.failedProviderCount,
                                    ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        DefaultSkinListSurface {
                            LazyColumn(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 480.dp),
                            ) {
                                itemsIndexed(
                                    items = state.options,
                                    key = { _, item -> item.option.key },
                                ) { index, item ->
                                    ContentOptionRow(
                                        item = item,
                                        preferred = state.preferredOptionKey == item.option.key,
                                        active = activeOptionKey == item.option.key,
                                        showDivider = index < state.options.lastIndex,
                                        onClick = { onSelect(item) },
                                    )
                                }
                            }
                        }
                        additionalSourcesAction(state, onFindOrAddSource)?.let { onClick ->
                            DefaultSkinSecondaryButton(
                                text = stringResource(MR.strings.tsuzuki_content_panel_more),
                                onClick = onClick,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }

                is ContentSelectorScreenState.Empty -> {
                    SelectorUnavailableContent(
                        message = emptySelectorMessage(state, providerLabels)
                            ?: stringResource(MR.strings.tsuzuki_content_no_options),
                        onRetry = onRetry,
                        onOpenAddonsSettings = onOpenAddonsSettings,
                        onFindOrAddSource = sourceDiscoveryAction(state, onFindOrAddSource),
                        providerLabels = providerLabels,
                    )
                }

                is ContentSelectorScreenState.Error -> {
                    SelectorUnavailableContent(
                        message = providerLabels?.error ?: state.error.message
                            ?: stringResource(MR.strings.tsuzuki_content_selector_error),
                        onRetry = onRetry,
                        onOpenAddonsSettings = onOpenAddonsSettings,
                        onFindOrAddSource = sourceDiscoveryAction(state, onFindOrAddSource),
                        providerLabels = providerLabels,
                    )
                }
            }
        }
    }
}

@Composable
private fun ContentOptionRow(
    item: ContentOptionPresentation,
    preferred: Boolean,
    active: Boolean,
    showDivider: Boolean,
    onClick: () -> Unit,
) {
    val supportingText = remember(item) {
        buildList {
            item.language?.takeIf(String::isNotBlank)?.let { add(it) }
            item.scanlationGroup?.takeIf(String::isNotBlank)?.let { add(it) }
            item.releaseDate?.let { releaseDate ->
                add(DateFormat.getDateInstance(DateFormat.MEDIUM).format(Date(releaseDate)))
            }
        }.joinToString(" · ")
    }

    val colors = defaultSkinColors()
    DefaultSkinListActionRow(onClick = onClick, showDivider = showDivider) {
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = item.addonDisplayName,
                style = MaterialTheme.typography.titleMedium,
                color = colors.foreground,
            )
            if (supportingText.isNotBlank()) {
                Text(
                    text = supportingText,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.secondary,
                )
            }
            if (active) {
                Text(
                    text = stringResource(MR.strings.tsuzuki_content_panel_reading_now),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.foreground,
                )
            }
            if (preferred) {
                Text(
                    text = stringResource(MR.strings.tsuzuki_content_preferred_badge),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.secondary,
                )
            }
        }
    }
}

@Composable
private fun SelectorUnavailableContent(
    message: String,
    onRetry: () -> Unit,
    onOpenAddonsSettings: () -> Unit,
    onFindOrAddSource: (() -> Unit)?,
    providerLabels: ContentProviderLabels? = null,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyLarge,
            color = defaultSkinColors().secondary,
        )
        DefaultSkinPrimaryButton(
            text = stringResource(MR.strings.action_retry),
            onClick = onRetry,
            modifier = Modifier.fillMaxWidth(),
        )
        DefaultSkinSecondaryButton(
            text = providerLabels?.settings ?: stringResource(MR.strings.tsuzuki_content_open_addons),
            onClick = onOpenAddonsSettings,
            modifier = Modifier.fillMaxWidth(),
        )
        onFindOrAddSource?.let { onClick ->
            DefaultSkinSecondaryButton(
                text = stringResource(MR.strings.tsuzuki_content_panel_find),
                onClick = onClick,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}
