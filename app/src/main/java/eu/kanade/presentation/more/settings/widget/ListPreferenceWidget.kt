package eu.kanade.presentation.more.settings.widget

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.more.settings.LocalPreferenceEnabled
import eu.kanade.presentation.more.settings.LocalPreferenceHighlighted
import eu.kanade.presentation.tsuzuki.components.DefaultSkinPanelTabs
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSecondaryButton
import eu.kanade.presentation.tsuzuki.components.defaultSkinColors
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.ScrollbarLazyColumn
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun <T> ListPreferenceWidget(
    value: T,
    title: String,
    subtitle: String?,
    icon: ImageVector?,
    entries: Map<out T, String>,
    onValueChange: (T) -> Unit,
    testTag: String? = null,
    segmented: Boolean = false,
) {
    val enabled = LocalPreferenceEnabled.current
    if (segmented && entries.size in 2..3 && value in entries.keys && icon == null) {
        val options = entries.entries.toList()
        val colors = defaultSkinColors()
        Column(
            modifier = (testTag?.let { Modifier.testTag(it) } ?: Modifier)
                .fillMaxWidth()
                .settingsPreferenceHighlightBackground(LocalPreferenceHighlighted.current)
                .padding(vertical = PrefsVerticalPadding),
        ) {
            Text(
                text = title,
                modifier = Modifier.padding(horizontal = PrefsHorizontalPadding),
                style = MaterialTheme.typography.bodyLarge,
                color = if (enabled) colors.foreground else colors.secondary,
            )
            DefaultSkinPanelTabs(
                labels = options.map { it.value },
                selectedIndex = options.indexOfFirst { it.key == value },
                onSelect = { index ->
                    val chosen = options[index].key
                    if (enabled && chosen != value) onValueChange(chosen)
                },
                enabled = enabled,
                selectionRole = Role.RadioButton,
            )
        }
        return
    }
    var isDialogShown by remember { mutableStateOf(false) }

    TextPreferenceWidget(
        modifier = testTag?.let { Modifier.testTag(it) } ?: Modifier,
        title = title,
        subtitle = subtitle,
        icon = icon,
        onPreferenceClick = { isDialogShown = true },
    )

    if (isDialogShown) {
        val state = rememberLazyListState()
        PreferenceControlSheet(
            title = title,
            onDismissRequest = { isDialogShown = false },
            actions = {
                DefaultSkinSecondaryButton(
                    text = stringResource(MR.strings.action_cancel),
                    onClick = { isDialogShown = false },
                )
            },
        ) {
            ScrollbarLazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .selectableGroup()
                    .height((entries.size * 72).coerceIn(56, 420).dp),
                state = state,
            ) {
                entries.entries.forEachIndexed { index, current ->
                    item {
                        PreferenceOptionRow(
                            label = current.value,
                            selected = value == current.key,
                            showDivider = index < entries.size - 1,
                            onSelectionChange = { isSelected ->
                                if (isSelected) {
                                    onValueChange(current.key!!)
                                    isDialogShown = false
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}
