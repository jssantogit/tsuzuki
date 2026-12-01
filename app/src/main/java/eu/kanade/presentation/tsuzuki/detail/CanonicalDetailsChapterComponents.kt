package eu.kanade.presentation.tsuzuki.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.tsuzuki.components.DefaultSkinListSurface
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSecondaryButton
import eu.kanade.presentation.tsuzuki.components.DefaultSkinShape
import eu.kanade.presentation.tsuzuki.components.DefaultSkinToolbarAction
import eu.kanade.presentation.tsuzuki.components.defaultSkinColors
import eu.kanade.presentation.tsuzuki.components.defaultSkinValuePill
import eu.kanade.tachiyomi.ui.tsuzuki.detail.CanonicalChapterDetailItem
import eu.kanade.tachiyomi.ui.tsuzuki.detail.CanonicalTitleScreenState
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Check
import mihon.icons.materialsymbols.rounded.Download
import tachiyomi.domain.tsuzuki.chapter.evidence.CanonicalChapterConfirmation
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

@Composable
internal fun ContextualChapterRail(
    state: CanonicalTitleScreenState.Loaded,
    onOpen: (String) -> Unit,
    onProviders: () -> Unit,
    onAll: () -> Unit,
) {
    val colors = defaultSkinColors()
    val chapters = contextualChapters(state.chapters, state.activeChapterId)
    Column(Modifier.fillMaxWidth().padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                stringResource(MR.strings.tsuzuki_details_chapters),
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleLarge,
            )
            if (chapters.isNotEmpty()) {
                DefaultSkinSecondaryButton(
                    text = stringResource(MR.strings.tsuzuki_details_view_all),
                    onClick = onAll,
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }
        if (chapters.isEmpty()) {
            Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    stringResource(MR.strings.tsuzuki_details_no_chapters),
                    color = defaultSkinColors().secondary,
                )
                DefaultSkinSecondaryButton(
                    text = stringResource(MR.strings.tsuzuki_details_providers),
                    onClick = onProviders,
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        } else {
            DefaultSkinListSurface(modifier = Modifier.padding(horizontal = 16.dp)) {
                chapters.forEachIndexed { index, item ->
                    val progress = chapterProgressState(item)
                    val current =
                        state.activeChapterId == item.chapter.id && progress != CanonicalChapterProgressState.READ
                    val description = chapterStateDescription(item, current)
                    Row(
                        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
                            .background(if (current) colors.surfaceMuted else colors.surface)
                            .clickable(role = Role.Button, onClick = { onOpen(item.chapter.id) })
                            .semantics { stateDescription = description }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            detailsChapterLabel(item),
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.bodyMedium,
                            color = if (progress == CanonicalChapterProgressState.READ) {
                                colors.secondary
                            } else {
                                colors.foreground
                            },
                            fontWeight = if (current) FontWeight.SemiBold else FontWeight.Medium,
                        )
                        if (current || progress != CanonicalChapterProgressState.UNREAD) {
                            val label = when {
                                current -> MR.strings.tsuzuki_details_current
                                progress == CanonicalChapterProgressState.READ -> MR.strings.tsuzuki_details_read
                                else -> MR.strings.tsuzuki_details_partial
                            }
                            Text(
                                stringResource(label),
                                modifier = Modifier.defaultSkinValuePill(
                                    if (current) colors.surface else colors.surfaceMuted,
                                ),
                                color = colors.foreground,
                                style = MaterialTheme.typography.labelSmall,
                            )
                        }
                        if (item.downloaded) Icon(MaterialSymbols.Rounded.Check, null, Modifier.size(16.dp))
                    }
                    if (index < chapters.lastIndex) HorizontalDivider(color = colors.outline.copy(alpha = 0.5f))
                }
            }
        }
    }
}

@Composable
internal fun DetailsChapterRow(
    item: CanonicalChapterDetailItem,
    activeChapter: Boolean,
    downloading: Boolean,
    onOpen: (String) -> Unit,
    onDownload: (String) -> Unit,
    modifier: Modifier = Modifier,
    first: Boolean = false,
    last: Boolean = false,
) {
    val progress = chapterProgressState(item)
    val current = activeChapter && progress != CanonicalChapterProgressState.READ
    val description = chapterStateDescription(item, current)
    val downloadingLabel = stringResource(MR.strings.tsuzuki_details_downloading)
    val colors = defaultSkinColors()
    val groupShape = RoundedCornerShape(
        topStart = if (first) 18.dp else 0.dp,
        topEnd = if (first) 18.dp else 0.dp,
        bottomStart = if (last) 18.dp else 0.dp,
        bottomEnd = if (last) 18.dp else 0.dp,
    )
    Column(modifier.clip(groupShape).background(colors.surface)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp)
                .background(if (current) colors.surfaceMuted else colors.surface),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                Modifier.weight(1f).heightIn(min = 56.dp)
                    .clickable(role = Role.Button, onClick = { onOpen(item.chapter.id) })
                    .semantics { stateDescription = description }.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    detailsChapterLabel(item),
                    style = MaterialTheme.typography.bodyMedium,
                    color = if (progress ==
                        CanonicalChapterProgressState.READ
                    ) {
                        defaultSkinColors().secondary
                    } else {
                        defaultSkinColors().foreground
                    },
                    fontWeight = if (current) FontWeight.SemiBold else FontWeight.Medium,
                )
                item.chapter.title?.takeIf { it.isNotBlank() && it != item.chapter.displayNumber }?.let {
                    Text(
                        it,
                        style = MaterialTheme.typography.bodySmall,
                        color = defaultSkinColors().secondary,
                    )
                }
                if (current) {
                    Text(
                        stringResource(MR.strings.tsuzuki_details_current),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                if (item.confirmation == CanonicalChapterConfirmation.CONFLICTED) {
                    Text(
                        stringResource(MR.strings.tsuzuki_details_conflict),
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
                if (progress == CanonicalChapterProgressState.PARTIAL) PartialChapterMarker()
            }
            DefaultSkinToolbarAction(
                onClick = { onDownload(item.chapter.id) },
                enabled = !item.downloaded && !downloading,
                filled = false,
                modifier = Modifier.semantics {
                    if (downloading) {
                        contentDescription = downloadingLabel
                        stateDescription = downloadingLabel
                    }
                },
            ) {
                if (downloading) {
                    CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
                } else {
                    Icon(
                        if (item.downloaded) MaterialSymbols.Rounded.Check else MaterialSymbols.Rounded.Download,
                        stringResource(
                            if (item.downloaded) {
                                MR.strings.tsuzuki_details_downloaded
                            } else {
                                MR.strings.tsuzuki_details_download
                            },
                        ),
                    )
                }
            }
        }
        if (!last) HorizontalDivider(color = colors.outline.copy(alpha = 0.5f))
    }
}

@Composable
internal fun detailsChapterLabel(item: CanonicalChapterDetailItem): String = when {
    item.chapter.displayNumber.isNotBlank() -> stringResource(
        MR.strings.tsuzuki_details_chapter_label,
        item.chapter.displayNumber,
    )
    !item.chapter.title.isNullOrBlank() -> item.chapter.title.orEmpty()
    else -> stringResource(MR.strings.tsuzuki_details_chapter_unnumbered)
}

@Composable
private fun PartialChapterMarker() {
    // Canonical progress provides no total page count: this marks a partial state, not a percentage.
    Box(Modifier.fillMaxWidth().height(2.dp).background(defaultSkinColors().secondary))
}

@Composable
private fun chapterStateDescription(item: CanonicalChapterDetailItem, current: Boolean): String = buildList {
    add(
        stringResource(
            when (chapterProgressState(item)) {
                CanonicalChapterProgressState.READ -> MR.strings.tsuzuki_details_read
                CanonicalChapterProgressState.PARTIAL -> MR.strings.tsuzuki_details_partial
                CanonicalChapterProgressState.UNREAD -> MR.strings.tsuzuki_details_unread
            },
        ),
    )
    if (current) add(stringResource(MR.strings.tsuzuki_details_current))
    if (item.downloaded) add(stringResource(MR.strings.tsuzuki_details_downloaded))
}.joinToString(", ")
