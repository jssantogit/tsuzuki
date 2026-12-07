package eu.kanade.presentation.tsuzuki.components

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.dismiss
import androidx.compose.ui.semantics.expand
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.kanade.presentation.components.AdaptiveSheet
import eu.kanade.presentation.theme.ambient.LocalProgressiveBackdrop
import eu.kanade.presentation.theme.ambient.ProgressiveBackdropRole
import eu.kanade.presentation.util.isTabletUi
import kotlinx.coroutines.launch
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Check

/** Preserve adaptive desktop/tablet placement and the original preset; share phone chrome in Progressive. */
@Composable
internal fun DefaultSkinAdaptiveSheet(
    onDismissRequest: () -> Unit,
    content: @Composable () -> Unit,
) {
    if (defaultSkinColors().isProgressive && !isTabletUi()) {
        DefaultSkinSheet(onDismissRequest = onDismissRequest) { content() }
    } else {
        AdaptiveSheet(onDismissRequest = onDismissRequest, content = content)
    }
}

/** Shared presentation shell; callers retain their own transactions, scrolling and sheet state. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DefaultSkinSheet(
    onDismissRequest: () -> Unit,
    sheetState: SheetState = rememberModalBottomSheetState(),
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = defaultSkinColors()
    val backdrop = LocalProgressiveBackdrop.current
    val useBlur = colors.isProgressive && backdrop != null && Build.VERSION.SDK_INT >= 31
    val material = rememberDefaultSkinOverlayTint(colors, ProgressiveBackdropRole.MODAL, colors.surface)
    val scope = rememberCoroutineScope()
    val handle: @Composable () -> Unit = {
        Box(
            modifier = Modifier
                .padding(top = 10.dp, bottom = 8.dp)
                .size(width = 34.dp, height = 4.dp)
                .background(colors.secondary.copy(alpha = 0.65f), DefaultSkinShape.Pill),
        )
    }
    fun closeSheet() {
        scope.launch {
            sheetState.hide()
            if (!sheetState.isVisible) onDismissRequest()
        }
    }
    // Material owns window placement, dragging, dismissal and the scrim. The blur
    // belongs to the inner column, whose coordinates already include the sheet offset.
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        shape = DefaultSkinShape.Sheet,
        containerColor = if (useBlur) {
            Color.Transparent
        } else {
            material
        },
        contentColor = colors.foreground,
        scrimColor = Color.Black.copy(alpha = 0.48f),
        tonalElevation = 0.dp,
        dragHandle = if (useBlur) null else handle,
        contentWindowInsets = {
            if (useBlur) WindowInsets(0, 0, 0, 0) else BottomSheetDefaults.modalWindowInsets
        },
    ) {
        if (useBlur) {
            Column(
                modifier = Modifier.fillMaxWidth()
                    .defaultSkinFloatingMaterial(
                        colors,
                        DefaultSkinShape.Sheet,
                        ProgressiveBackdropRole.MODAL,
                        tintOverride = material,
                    )
                    .windowInsetsPadding(BottomSheetDefaults.modalWindowInsets),
            ) {
                Box(
                    modifier = Modifier.align(Alignment.CenterHorizontally)
                        .clickable {
                            if (sheetState.currentValue == SheetValue.PartiallyExpanded) {
                                scope.launch { sheetState.expand() }
                            } else {
                                closeSheet()
                            }
                        }
                        .semantics {
                            dismiss {
                                closeSheet()
                                true
                            }
                            if (sheetState.currentValue == SheetValue.PartiallyExpanded) {
                                expand {
                                    scope.launch { sheetState.expand() }
                                    true
                                }
                            } else if (sheetState.hasPartiallyExpandedState) {
                                collapse {
                                    scope.launch { sheetState.partialExpand() }
                                    true
                                }
                            }
                        },
                ) {
                    handle()
                }
                content()
            }
        } else {
            content()
        }
    }
}

@Composable
internal fun DefaultSkinSheetHeader(
    title: String,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val colors = defaultSkinColors()
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(DefaultSkinSpacing.ActionGap),
    ) {
        Text(
            text = title,
            modifier = Modifier.weight(1f),
            color = colors.foreground,
            style = MaterialTheme.typography.titleLarge.copy(fontSize = 22.sp, lineHeight = 28.sp),
            fontWeight = FontWeight.SemiBold,
        )
        actions()
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun <T> DefaultSkinSingleChoiceOptions(
    options: List<T>,
    selected: T,
    label: @Composable (T) -> String,
    leadingContent: (@Composable (T) -> Unit)?,
    compact: Boolean,
    onSelect: (T) -> Unit,
) {
    val colors = defaultSkinColors()
    if (compact) {
        FlowRow(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(DefaultSkinSpacing.ActionGap),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            options.forEach { option ->
                DefaultSkinChoiceChip(
                    text = label(option),
                    selected = option == selected,
                    onClick = { onSelect(option) },
                )
            }
        }
    } else {
        Column(modifier = Modifier.fillMaxWidth().selectableGroup()) {
            options.forEachIndexed { index, option ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .selectable(
                            selected = option == selected,
                            role = Role.RadioButton,
                            onClick = { onSelect(option) },
                        )
                        .padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(DefaultSkinSpacing.ActionGap),
                ) {
                    leadingContent?.invoke(option)
                    Text(
                        text = label(option),
                        modifier = Modifier.weight(1f),
                        color = colors.foreground,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Box(modifier = Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                        if (option == selected) {
                            Icon(
                                MaterialSymbols.Rounded.Check,
                                contentDescription = null,
                                tint = colors.foreground,
                            )
                        }
                    }
                }
                if (index < options.lastIndex) {
                    HorizontalDivider(color = colors.outline)
                }
            }
        }
    }
}
