package eu.kanade.presentation.reader

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.RadioButtonDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.tsuzuki.components.DefaultSkinPrimaryButton
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSecondaryButton
import eu.kanade.presentation.tsuzuki.components.defaultSkinColors
import eu.kanade.tachiyomi.ui.reader.ReaderRecovery
import eu.kanade.tachiyomi.ui.reader.readerLanguageLabel
import eu.kanade.tachiyomi.ui.reader.readerProviderSourceName
import eu.kanade.tachiyomi.ui.reader.shouldOfferReaderEditionPicker
import eu.kanade.tachiyomi.ui.tsuzuki.content.ContentBindingLinkState
import eu.kanade.tachiyomi.ui.tsuzuki.content.ContentOptionPresentation
import eu.kanade.tachiyomi.ui.tsuzuki.content.ContentSelectorScreenState
import tachiyomi.domain.tsuzuki.addon.AddonId
import tachiyomi.domain.tsuzuki.provider.reading.ProviderChapterReadingOption
import tachiyomi.domain.tsuzuki.source.model.ScoredSourceCandidate
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import java.util.Locale

/**
 * An available chapter-scoped source makes the editorial-confirmation hint
 * redundant in this modal. Preserve the real source failure states.
 */
internal fun shouldShowReaderSourceRecovery(
    failure: ReaderRecovery?,
    hasProviderSourceOptions: Boolean,
): Boolean = failure != null &&
    (!hasProviderSourceOptions || failure != ReaderRecovery.EDITION_CONFIRMATION_REQUIRED)

/** Group releases for presentation only. The original scoped option is always passed to selection. */
internal fun readerReleaseGroups(
    options: List<ProviderChapterReadingOption>,
): List<List<ProviderChapterReadingOption>> =
    options.filter { readerProviderSourceName(it.contentSourceId) != null }
        .distinctBy(ProviderChapterReadingOption::readerSourceKey)
        // A release belongs to one exact source work. Two HIDs from the same
        // provider/facet are separate candidates, never releases of one another.
        .groupBy { Triple(it.contentSourceId, it.facetId, it.externalWorkId) }
        .values.toList()

internal fun readerHasSelectableProviderOptions(groups: List<List<ProviderChapterReadingOption>>): Boolean =
    groups.any { releases -> releases.any { it.accessBlockReason == null } }

internal fun readerReleaseGroupIsAccessBlocked(releases: List<ProviderChapterReadingOption>): Boolean =
    releases.isNotEmpty() && releases.all { it.accessBlockReason != null }

/** Suppress only a retry of a known local blocker, never a generic failure or another viable source. */
internal fun shouldSuppressAccessBlockedRetry(
    groups: List<List<ProviderChapterReadingOption>>,
    selectorCompleteWithoutOtherOptions: Boolean,
    hasFailure: Boolean,
): Boolean =
    selectorCompleteWithoutOtherOptions && !hasFailure &&
        groups.isNotEmpty() && groups.all(::readerReleaseGroupIsAccessBlocked)

@Composable
fun ColumnScope.ReaderSourceCard(
    state: ContentSelectorScreenState,
    activeOptionKey: String?,
    activeContentLabel: String?,
    failure: ReaderRecovery?,
    onSelect: (ContentOptionPresentation) -> Unit,
    providerOptions: List<ProviderChapterReadingOption> = emptyList(),
    activeProviderSourceKey: String? = null,
    onSelectProvider: (ProviderChapterReadingOption) -> Unit,
    onRetry: () -> Unit,
    onFindSource: (String) -> Unit,
    onChooseEdition: (String) -> Unit,
    onCancelDiscovery: () -> Unit,
    selectionInProgress: Boolean = false,
) {
    Column(
        modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // A committed choice is preparing its exact pages. Keep one modal with
        // progress, not a second-looking copy of the source radio list.
        if (selectionInProgress) {
            LoadingState()
            return@Column
        }
        val colors = defaultSkinColors()
        val displayLocale = LocalConfiguration.current.locales[0] ?: Locale.getDefault()
        val groups = remember(providerOptions) { readerReleaseGroups(providerOptions) }
        val hasVisibleProviderOptions = readerHasSelectableProviderOptions(groups)
        val suppressBlockedRetry = shouldSuppressAccessBlockedRetry(
            groups = groups,
            selectorCompleteWithoutOtherOptions = when (state) {
                is ContentSelectorScreenState.Ready -> state.options.isEmpty()
                is ContentSelectorScreenState.Empty -> true
                else -> false
            },
            hasFailure = failure != null,
        )
        val activeProvider = providerOptions.firstOrNull {
            it.readerSourceKey == activeProviderSourceKey && it.accessBlockReason == null
        }
        val verifiedSourceLabel = activeProvider?.let { option ->
            readerProviderSourceName(option.contentSourceId)?.let { name ->
                listOfNotNull(
                    name,
                    readerLanguageLabel(option.facetId, displayLocale),
                    option.scanlationGroup?.trim()?.takeIf(String::isNotBlank),
                ).joinToString(" · ")
            }
        } ?: state.let { current ->
            (current as? ContentSelectorScreenState.Ready)?.options
                ?.firstOrNull { it.option.key == activeOptionKey }
                ?.let { option ->
                    listOfNotNull(
                        option.addonDisplayName,
                        readerLanguageLabel(option.language, displayLocale),
                        option.scanlationGroup?.trim()?.takeIf(String::isNotBlank),
                    )
                        .joinToString(" · ")
                }
        } ?: activeContentLabel
        val activeSourceListed = activeProvider?.let { readerProviderSourceName(it.contentSourceId) != null } == true ||
            (state as? ContentSelectorScreenState.Ready)?.options?.any { it.option.key == activeOptionKey } == true
        verifiedSourceLabel?.takeIf { it.isNotBlank() && !activeSourceListed }?.let { label ->
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = stringResource(MR.strings.tsuzuki_reader_current_source),
                    style = MaterialTheme.typography.labelMedium,
                    color = colors.secondary,
                )
                Text(text = label, style = MaterialTheme.typography.bodyLarge)
            }
        }

        failure?.takeIf {
            shouldShowReaderSourceRecovery(it, hasVisibleProviderOptions)
        }?.let {
            Text(
                text = stringResource(
                    when (it) {
                        ReaderRecovery.SOURCE_UNAVAILABLE -> MR.strings.tsuzuki_reader_source_failed
                        ReaderRecovery.P2P_REQUIRED -> MR.strings.tsuzuki_reader_p2p_required
                        ReaderRecovery.EDITION_CONFIRMATION_REQUIRED -> MR.strings.tsuzuki_edition_description
                    },
                ),
                color = if (shouldOfferReaderEditionPicker(it)) {
                    colors.secondary
                } else {
                    MaterialTheme.colorScheme.error
                },
                style = MaterialTheme.typography.bodyMedium,
            )
        }

        if (groups.isNotEmpty()) {
            Text(
                text = "MangaAll",
                style = MaterialTheme.typography.labelMedium,
                color = colors.secondary,
            )
            val workGroupCounts = groups.groupingBy { releases ->
                releases.first().contentSourceId to releases.first().facetId
            }.eachCount()
            val workGroupIndexes = mutableMapOf<Pair<String?, String?>, Int>()
            var expansion by remember(providerOptions.firstOrNull()?.canonicalChapterId) {
                mutableStateOf(emptyMap<Triple<String?, String?, String>, Boolean>())
            }
            // Resolve localized labels in composition, not in the LazyListScope DSL.
            val displaySourceNames = groups.map { releases ->
                val first = releases.first()
                val sourceName = checkNotNull(readerProviderSourceName(first.contentSourceId))
                val sourceFacet = first.contentSourceId to first.facetId
                val workCandidateIndex = (workGroupIndexes[sourceFacet] ?: 0) + 1
                workGroupIndexes[sourceFacet] = workCandidateIndex
                if ((workGroupCounts[sourceFacet] ?: 0) > 1) {
                    "$sourceName · ${stringResource(MR.strings.tsuzuki_reader_work_candidate, workCandidateIndex)}"
                } else {
                    sourceName
                }
            }
            LazyColumn(modifier = Modifier.fillMaxWidth().heightIn(max = 280.dp)) {
                groups.forEachIndexed { index, releases ->
                    val first = releases.first()
                    val displaySourceName = displaySourceNames[index]
                    val language = readerLanguageLabel(first.facetId, displayLocale)
                    if (readerReleaseGroupIsAccessBlocked(releases)) {
                        item(key = "blocked:${first.readerSourceKey}") {
                            ReaderSourceOptionRow(
                                name = displaySourceName,
                                language = language,
                                group = null,
                                active = false,
                                enabled = false,
                                unavailability = stringResource(MR.strings.tsuzuki_reader_access_integration_required),
                                onClick = {},
                            )
                        }
                    } else if (releases.size == 1) {
                        item(key = first.readerSourceKey) {
                            ReaderSourceOptionRow(
                                name = displaySourceName,
                                language = language,
                                group = first.scanlationGroup,
                                active = activeProviderSourceKey == first.readerSourceKey,
                                enabled = !selectionInProgress && first.accessBlockReason == null,
                                onClick = { onSelectProvider(first) },
                            )
                        }
                    } else {
                        val groupKey = Triple(first.contentSourceId, first.facetId, first.externalWorkId)
                        val expanded = expansion[groupKey]
                            ?: releases.any { it.readerSourceKey == activeProviderSourceKey }
                        item(key = "group:${groupKey.first}:${groupKey.second}:${groupKey.third}") {
                            Column(
                                modifier = Modifier.fillMaxWidth()
                                    .clickable(role = Role.Button) {
                                        expansion = expansion + (groupKey to !expanded)
                                    }
                                    .padding(horizontal = 8.dp, vertical = 10.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    displaySourceName,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = colors.foreground,
                                )
                                Text(
                                    listOfNotNull(
                                        language,
                                        stringResource(
                                            if (expanded) {
                                                MR.strings.tsuzuki_reader_hide_release_options
                                            } else {
                                                MR.strings.tsuzuki_reader_show_release_options
                                            },
                                            releases.size,
                                        ),
                                    ).joinToString(" · "),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.secondary,
                                )
                            }
                        }
                        if (expanded) {
                            itemsIndexed(releases, key = { _, option ->
                                option.readerSourceKey
                            }) { releaseIndex, option ->
                                ReaderSourceOptionRow(
                                    name = stringResource(MR.strings.tsuzuki_reader_release_option, releaseIndex + 1),
                                    language = language,
                                    group = option.scanlationGroup,
                                    active = activeProviderSourceKey == option.readerSourceKey &&
                                        option.accessBlockReason == null,
                                    enabled = !selectionInProgress && option.accessBlockReason == null,
                                    unavailability = option.accessBlockReason?.let {
                                        stringResource(MR.strings.tsuzuki_reader_access_integration_required)
                                    },
                                    onClick = { onSelectProvider(option) },
                                )
                            }
                        }
                    }
                }
            }
        }

        when (state) {
            ContentSelectorScreenState.Loading -> LoadingState()
            is ContentSelectorScreenState.Discovering -> {
                LoadingState()
                DefaultSkinSecondaryButton(
                    text = stringResource(MR.strings.action_cancel),
                    modifier = Modifier.fillMaxWidth(),
                    onClick = onCancelDiscovery,
                    legacyOutlined = true,
                )
            }
            is ContentSelectorScreenState.Ready -> {
                if (state.options.isEmpty() && !hasVisibleProviderOptions) {
                    UnavailableActions(
                        onRetry = onRetry,
                        onFindSource = { onFindSource(state.canonicalTitleId) },
                        onChooseEdition = if (shouldOfferReaderEditionPicker(failure)) {
                            { onChooseEdition(state.canonicalTitleId) }
                        } else {
                            null
                        },
                        enabled = !selectionInProgress,
                        showRetry = !suppressBlockedRetry,
                    )
                } else {
                    if (state.options.isNotEmpty()) {
                        LazyColumn(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f, fill = false)
                                .heightIn(max = 280.dp),
                        ) {
                            items(state.options, key = { it.option.key }) { option ->
                                val active = activeOptionKey == option.option.key
                                ReaderSourceOptionRow(
                                    name = option.addonDisplayName,
                                    language = option.language?.let { readerLanguageLabel(it, displayLocale) },
                                    group = option.scanlationGroup,
                                    active = active,
                                    enabled = !selectionInProgress,
                                    onClick = { onSelect(option) },
                                )
                            }
                        }
                    }
                    if (failure != null) {
                        DefaultSkinPrimaryButton(
                            text = stringResource(MR.strings.tsuzuki_reader_retry),
                            onClick = onRetry,
                            enabled = !selectionInProgress,
                            legacyNative = true,
                        )
                    }
                    if (shouldOfferReaderEditionPicker(failure)) {
                        DefaultSkinSecondaryButton(
                            text = stringResource(MR.strings.tsuzuki_edition_choose),
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !selectionInProgress,
                            onClick = { onChooseEdition(state.canonicalTitleId) },
                            legacyOutlined = true,
                        )
                    }
                    DefaultSkinSecondaryButton(
                        text = stringResource(MR.strings.tsuzuki_reader_find_source),
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !selectionInProgress,
                        onClick = { onFindSource(state.canonicalTitleId) },
                        legacyOutlined = true,
                    )
                }
            }
            is ContentSelectorScreenState.Empty,
            is ContentSelectorScreenState.Error,
            -> {
                val canonicalTitleId = when (state) {
                    is ContentSelectorScreenState.Empty -> state.canonicalTitleId
                    is ContentSelectorScreenState.Error -> state.canonicalTitleId
                    else -> null
                }
                if (canonicalTitleId != null && !hasVisibleProviderOptions) {
                    UnavailableActions(
                        onRetry = onRetry,
                        onFindSource = { onFindSource(canonicalTitleId) },
                        onChooseEdition = if (shouldOfferReaderEditionPicker(failure)) {
                            { onChooseEdition(canonicalTitleId) }
                        } else {
                            null
                        },
                        enabled = !selectionInProgress,
                        showRetry = !suppressBlockedRetry,
                    )
                }
            }
        }
    }
}

@Composable
private fun ReaderSourceOptionRow(
    name: String,
    language: String?,
    group: String?,
    active: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    unavailability: String? = null,
) {
    val colors = defaultSkinColors()
    val details = listOfNotNull(
        language?.takeIf(String::isNotBlank),
        group?.trim()?.takeIf(String::isNotBlank)?.let {
            stringResource(MR.strings.tsuzuki_reader_scanlation_group, it)
        },
        unavailability,
    ).joinToString(" · ")
    Row(
        modifier = Modifier.fillMaxWidth()
            .selectable(selected = active, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 48.dp)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = name,
                style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) colors.foreground else colors.secondary,
            )
            if (details.isNotBlank()) {
                Text(
                    details,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.secondary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        RadioButton(
            colors = RadioButtonDefaults.colors(
                selectedColor = colors.accent,
                unselectedColor = colors.secondary,
            ),
            selected = active,
            enabled = enabled,
            onClick = null,
        )
    }
}

@Composable
fun ColumnScope.ReaderBindingCard(
    state: ContentBindingLinkState,
    onSelectProvider: (AddonId) -> Unit,
    onConfirm: (ScoredSourceCandidate) -> Unit,
    onSearchMore: () -> Unit,
    onBack: () -> Unit,
) {
    val colors = defaultSkinColors()
    val displayLocale = LocalConfiguration.current.locales[0] ?: Locale.getDefault()
    Column(
        modifier = Modifier.fillMaxWidth().weight(1f, fill = false),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        when (state) {
            ContentBindingLinkState.Idle,
            ContentBindingLinkState.Loading,
            -> LoadingState()

            is ContentBindingLinkState.Addons -> {
                if (state.enabled.isEmpty()) {
                    Text(
                        text = stringResource(MR.strings.tsuzuki_reader_source_unavailable),
                        color = colors.secondary,
                    )
                    DefaultSkinSecondaryButton(
                        text = stringResource(MR.strings.tsuzuki_reader_retry),
                        modifier = Modifier.fillMaxWidth(),
                        onClick = onBack,
                        legacyOutlined = true,
                    )
                } else {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .heightIn(max = 280.dp),
                    ) {
                        items(state.enabled, key = { it.id.value }) { addon ->
                            ListItem(
                                colors = ListItemDefaults.colors(
                                    containerColor = colors.surface,
                                    headlineColor = colors.foreground,
                                    supportingColor = colors.secondary,
                                ),
                                headlineContent = { Text(addon.displayName) },
                                modifier = Modifier.selectable(
                                    selected = false,
                                    role = Role.Button,
                                    onClick = { onSelectProvider(addon.id) },
                                ),
                            )
                        }
                    }
                }
            }

            is ContentBindingLinkState.SearchResults -> {
                if (state.isSearching || state.isConfirming) LoadingState()
                if (state.confirmationCandidates.isNotEmpty()) {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .heightIn(max = 280.dp),
                    ) {
                        items(
                            items = state.confirmationCandidates,
                            key = { "${it.candidate.sourceId}:${it.candidate.sourceUrl}" },
                        ) { scored ->
                            val candidate = scored.candidate
                            ListItem(
                                colors = ListItemDefaults.colors(
                                    containerColor = colors.surface,
                                    headlineColor = colors.foreground,
                                    supportingColor = colors.secondary,
                                ),
                                modifier = Modifier.selectable(
                                    selected = false,
                                    enabled = !state.isConfirming,
                                    role = Role.Button,
                                    onClick = { onConfirm(scored) },
                                ),
                                headlineContent = { Text(candidate.title) },
                                supportingContent = {
                                    candidate.language.takeIf(String::isNotBlank)?.let { language ->
                                        Text(readerLanguageLabel(language, displayLocale).orEmpty())
                                    }
                                },
                            )
                        }
                    }
                } else if (!state.isSearching && !state.isConfirming) {
                    Text(
                        text = stringResource(
                            if (state.boundCount > 0) {
                                MR.strings.tsuzuki_reader_sources_linked
                            } else {
                                MR.strings.tsuzuki_reader_source_unavailable
                            },
                        ),
                        color = colors.secondary,
                    )
                }
                if (!state.isSearching && !state.isConfirming && state.remainingSourceCount > 0) {
                    DefaultSkinSecondaryButton(
                        text = stringResource(MR.strings.tsuzuki_reader_find_source),
                        modifier = Modifier.fillMaxWidth(),
                        onClick = onSearchMore,
                        legacyOutlined = true,
                    )
                }
                DefaultSkinSecondaryButton(
                    text = stringResource(MR.strings.tsuzuki_reader_find_source),
                    modifier = Modifier.fillMaxWidth(),
                    onClick = onBack,
                    legacyOutlined = true,
                )
            }

            is ContentBindingLinkState.Error -> {
                Text(
                    text = stringResource(MR.strings.tsuzuki_reader_source_unavailable),
                    color = colors.secondary,
                )
                DefaultSkinSecondaryButton(
                    text = stringResource(MR.strings.tsuzuki_reader_retry),
                    modifier = Modifier.fillMaxWidth(),
                    onClick = onBack,
                    legacyOutlined = true,
                )
            }
        }
    }
}

@Composable
private fun LoadingState() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 12.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CircularProgressIndicator(color = defaultSkinColors().accent)
        Text(
            text = stringResource(MR.strings.tsuzuki_reader_loading),
            modifier = Modifier.padding(start = 12.dp),
        )
    }
}

@Composable
private fun UnavailableActions(
    onRetry: () -> Unit,
    onFindSource: () -> Unit,
    onChooseEdition: (() -> Unit)?,
    enabled: Boolean,
    showRetry: Boolean = true,
) {
    val colors = defaultSkinColors()
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (onChooseEdition == null) {
            Text(
                text = stringResource(MR.strings.tsuzuki_reader_source_unavailable),
                color = colors.secondary,
            )
        }
        onChooseEdition?.let { choose ->
            DefaultSkinSecondaryButton(
                text = stringResource(MR.strings.tsuzuki_edition_choose),
                modifier = Modifier.fillMaxWidth(),
                onClick = choose,
                enabled = enabled,
            )
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (showRetry) {
                DefaultSkinPrimaryButton(
                    text = stringResource(MR.strings.tsuzuki_reader_retry),
                    onClick = onRetry,
                    enabled = enabled,
                    modifier = Modifier.weight(1f),
                )
            }
            DefaultSkinSecondaryButton(
                text = stringResource(MR.strings.tsuzuki_reader_find_source),
                onClick = onFindSource,
                enabled = enabled,
                modifier = Modifier.weight(1f),
            )
        }
    }
}
