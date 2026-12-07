package eu.kanade.presentation.reader

import android.view.WindowManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import eu.kanade.presentation.more.settings.widget.SettingsPreferenceSwitchIndicator
import eu.kanade.presentation.tsuzuki.components.DefaultSkinCardSurface
import eu.kanade.presentation.tsuzuki.components.DefaultSkinPrimaryButton
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSecondaryButton
import eu.kanade.presentation.tsuzuki.components.DefaultSkinShape
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSheetHeader
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSingleChoiceOptions
import eu.kanade.presentation.tsuzuki.components.DefaultSkinTextField
import eu.kanade.presentation.tsuzuki.components.DefaultSkinToolbarAction
import eu.kanade.presentation.tsuzuki.components.defaultSkinColors
import eu.kanade.tachiyomi.ui.reader.ReaderRecovery
import eu.kanade.tachiyomi.ui.reader.ReaderVisualProtection
import eu.kanade.tachiyomi.ui.reader.readerChapterPosition
import eu.kanade.tachiyomi.ui.reader.resolveReaderChapterJump
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Check
import mihon.icons.materialsymbols.rounded.Close
import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapter
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun ReaderContextCard(
    title: String,
    onDismiss: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val view = LocalView.current
        LaunchedEffect(view) {
            val window = (view.parent as? DialogWindowProvider)?.window
            window?.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window?.setDimAmount(0.32f)
        }
        BoxWithConstraints(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .imePadding()
                .padding(horizontal = 16.dp, vertical = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            DefaultSkinCardSurface(
                modifier = Modifier
                    .widthIn(max = 420.dp)
                    .fillMaxWidth()
                    .heightIn(max = maxHeight),
                outlineAlpha = 1f,
                overlay = true,
            ) {
                Column(
                    modifier = Modifier.padding(20.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    DefaultSkinSheetHeader(title) {
                        DefaultSkinToolbarAction(onClick = onDismiss) {
                            Icon(
                                MaterialSymbols.Rounded.Close,
                                contentDescription = stringResource(MR.strings.tsuzuki_reader_close),
                            )
                        }
                    }
                    content()
                }
            }
        }
    }
}

@Composable
fun ColumnScope.ReaderChaptersCard(
    chapters: List<CanonicalChapter>,
    currentChapterId: String?,
    loading: Boolean,
    onSelect: (CanonicalChapter) -> Unit,
) {
    val colors = defaultSkinColors()
    var jump by remember { mutableStateOf("") }
    var jumpNotFound by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val currentIndex = readerChapterPosition(chapters, currentChapterId)
    LaunchedEffect(chapters, currentChapterId) {
        if (chapters.isNotEmpty()) listState.scrollToItem(currentIndex)
    }

    if (loading && chapters.isEmpty()) {
        Text(stringResource(MR.strings.tsuzuki_reader_loading))
    } else if (chapters.isEmpty()) {
        Text(stringResource(MR.strings.tsuzuki_reader_no_chapters))
    } else {
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxWidth().weight(1f, fill = false).heightIn(max = 280.dp),
        ) {
            items(chapters, key = CanonicalChapter::id) { chapter ->
                val selected = chapter.id == currentChapterId
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(DefaultSkinShape.Control)
                        .background(if (selected) colors.surfaceMuted else colors.surface)
                        .selectable(selected, enabled = !loading, role = Role.RadioButton) { onSelect(chapter) }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        val number = chapter.displayNumber.takeIf(String::isNotBlank)
                        Text(
                            text = if (number != null) {
                                stringResource(MR.strings.tsuzuki_details_chapter_label, number)
                            } else {
                                stringResource(MR.strings.tsuzuki_details_chapter_unnumbered)
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color = colors.foreground,
                        )
                        chapter.title?.takeIf { it.isNotBlank() && it != number }?.let {
                            Text(it, style = MaterialTheme.typography.bodySmall, color = colors.secondary)
                        }
                    }
                    if (selected) {
                        Icon(
                            MaterialSymbols.Rounded.Check,
                            contentDescription = stringResource(MR.strings.tsuzuki_reader_current_chapter),
                            tint = colors.accent,
                        )
                    }
                }
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DefaultSkinTextField(
                value = jump,
                onValueChange = {
                    jump = it
                    jumpNotFound = false
                },
                label = stringResource(MR.strings.tsuzuki_reader_chapter_number_hint),
                placeholder = stringResource(MR.strings.tsuzuki_reader_chapter_number_hint),
                modifier = Modifier.weight(1f),
                showLabel = false,
            )
            DefaultSkinPrimaryButton(
                text = stringResource(MR.strings.tsuzuki_reader_jump),
                enabled = !loading && jump.isNotBlank(),
                onClick = {
                    val chapter = resolveReaderChapterJump(chapters, jump)
                    jumpNotFound = chapter == null
                    chapter?.let(onSelect)
                },
            )
        }
        if (jumpNotFound) {
            Text(
                text = stringResource(MR.strings.tsuzuki_reader_jump_not_found),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
fun ReaderBrightnessCard(
    custom: Boolean,
    value: Int,
    onCustomChange: (Boolean) -> Unit,
    onValueChange: (Int) -> Unit,
) {
    val colors = defaultSkinColors()
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
            value = !custom,
            role = Role.Switch,
            onValueChange = { onCustomChange(!it) },
        ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(stringResource(MR.strings.tsuzuki_reader_system_brightness))
        SettingsPreferenceSwitchIndicator(checked = !custom, enabled = true)
    }
    if (custom) {
        Slider(
            value = value.coerceIn(-75, 100).toFloat(),
            onValueChange = { onValueChange(it.toInt()) },
            valueRange = -75f..100f,
            colors = SliderDefaults.colors(
                thumbColor = colors.accent,
                activeTrackColor = colors.accent,
                inactiveTrackColor = colors.outline,
            ),
        )
    }
}

@Composable
fun ColumnScope.ReaderFitCard(options: List<Pair<Int, String>>, selected: Int, onSelect: (Int) -> Unit) {
    val colors = defaultSkinColors()
    LazyColumn(
        modifier = Modifier.weight(1f, fill = false).heightIn(max = 280.dp),
    ) {
        items(options, key = { it.first }) { (value, label) ->
            Row(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).selectable(
                    selected = value == selected,
                    role = Role.RadioButton,
                    onClick = { onSelect(value) },
                ).padding(horizontal = 12.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(label)
                if (value == selected) {
                    Icon(
                        MaterialSymbols.Rounded.Check,
                        contentDescription = null,
                        tint = colors.accent,
                    )
                }
            }
        }
    }
}

@Composable
fun ReaderCropCard(enabled: Boolean, onToggle: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(
            value = enabled,
            role = Role.Switch,
            onValueChange = { onToggle() },
        ),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(stringResource(MR.strings.tsuzuki_reader_crop))
        SettingsPreferenceSwitchIndicator(checked = enabled, enabled = true)
    }
}

@Composable
fun ColumnScope.ReaderProtectionCard(mode: ReaderVisualProtection, onSelect: (ReaderVisualProtection) -> Unit) {
    DefaultSkinSingleChoiceOptions(
        options = ReaderVisualProtection.entries,
        selected = mode,
        label = { option ->
            stringResource(
                when (option) {
                    ReaderVisualProtection.OFF -> MR.strings.tsuzuki_reader_off
                    ReaderVisualProtection.WARM -> MR.strings.tsuzuki_reader_warm
                    ReaderVisualProtection.COOL -> MR.strings.tsuzuki_reader_cool
                    ReaderVisualProtection.SOFT -> MR.strings.tsuzuki_reader_soft
                },
            )
        },
        leadingContent = null,
        compact = true,
        onSelect = onSelect,
    )
}

@Composable
fun ReaderRecoveryCard(recovery: ReaderRecovery, onRetry: () -> Unit, onSources: () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            stringResource(
                when (recovery) {
                    ReaderRecovery.SOURCE_UNAVAILABLE -> MR.strings.tsuzuki_reader_source_failed
                    ReaderRecovery.P2P_REQUIRED -> MR.strings.tsuzuki_reader_p2p_required
                    ReaderRecovery.EDITION_CONFIRMATION_REQUIRED -> MR.strings.tsuzuki_edition_description
                },
            ),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            DefaultSkinPrimaryButton(
                text = stringResource(MR.strings.tsuzuki_reader_retry),
                modifier = Modifier.weight(1f),
                onClick = onRetry,
            )
            DefaultSkinSecondaryButton(
                text = stringResource(MR.strings.tsuzuki_reader_source),
                modifier = Modifier.weight(1f),
                onClick = onSources,
            )
        }
    }
}
