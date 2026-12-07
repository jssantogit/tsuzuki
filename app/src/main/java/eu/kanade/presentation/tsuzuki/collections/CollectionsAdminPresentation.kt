package eu.kanade.presentation.tsuzuki.collections

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.tsuzuki.components.DefaultSkinCardSurface
import eu.kanade.presentation.tsuzuki.components.DefaultSkinContextMenu
import eu.kanade.presentation.tsuzuki.components.DefaultSkinContextMenuItem
import eu.kanade.presentation.tsuzuki.components.DefaultSkinHeldAction
import eu.kanade.presentation.tsuzuki.components.DefaultSkinHeldMenuHost
import eu.kanade.presentation.tsuzuki.components.DefaultSkinPrimaryButton
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSecondaryButton
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSecondaryHeader
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSectionLabel
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSheet
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSheetHeader
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSpacing
import eu.kanade.presentation.tsuzuki.components.DefaultSkinTextField
import eu.kanade.presentation.tsuzuki.components.DefaultSkinToolbarAction
import eu.kanade.presentation.tsuzuki.components.defaultSkinCanvas
import eu.kanade.presentation.tsuzuki.components.defaultSkinColors
import eu.kanade.presentation.tsuzuki.components.defaultSkinHeldMenuClickable
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Add
import mihon.icons.materialsymbols.rounded.DragHandle
import mihon.icons.materialsymbols.rounded.MoreVert
import mihon.icons.materialsymbols.rounded.Refresh
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

internal val CollectionImportIcon = collectionTransferIcon(importing = true)
internal val CollectionExportIcon = collectionTransferIcon(importing = false)

internal val CollectionStackIcon = ImageVector.Builder(
    name = "CollectionStack",
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f,
).apply {
    path(fill = SolidColor(Color.Black)) {
        moveTo(4f, 3f)
        lineTo(20f, 3f)
        lineTo(20f, 5f)
        lineTo(4f, 5f)
        close()
        moveTo(3f, 7f)
        lineTo(21f, 7f)
        lineTo(21f, 9f)
        lineTo(3f, 9f)
        close()
        moveTo(2f, 11f)
        lineTo(22f, 11f)
        lineTo(22f, 21f)
        lineTo(2f, 21f)
        close()
    }
}.build()

internal val CollectionGridIcon = collectionLayoutIcon(grid = true)
internal val CollectionListIcon = collectionLayoutIcon(grid = false)

private fun collectionLayoutIcon(grid: Boolean): ImageVector = ImageVector.Builder(
    name = if (grid) "CollectionGrid" else "CollectionList",
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f,
).apply {
    path(fill = SolidColor(Color.Black)) {
        if (grid) {
            for (x in listOf(3f, 13f)) {
                for (y in listOf(3f, 13f)) {
                    moveTo(x, y)
                    lineTo(x + 8f, y)
                    lineTo(x + 8f, y + 8f)
                    lineTo(x, y + 8f)
                    close()
                }
            }
        } else {
            for (y in listOf(5f, 11f, 17f)) {
                moveTo(3f, y)
                lineTo(5f, y)
                lineTo(5f, y + 2f)
                lineTo(3f, y + 2f)
                close()
                moveTo(8f, y)
                lineTo(21f, y)
                lineTo(21f, y + 2f)
                lineTo(8f, y + 2f)
                close()
            }
        }
    }
}.build()

private fun collectionTransferIcon(importing: Boolean): ImageVector = ImageVector.Builder(
    name = if (importing) "CollectionImport" else "CollectionExport",
    defaultWidth = 24.dp,
    defaultHeight = 24.dp,
    viewportWidth = 24f,
    viewportHeight = 24f,
).apply {
    path(fill = SolidColor(Color.Black)) {
        if (importing) {
            moveTo(11f, 3f)
            lineTo(13f, 3f)
            lineTo(13f, 12f)
            lineTo(16f, 9f)
            lineTo(17.4f, 10.4f)
            lineTo(12f, 16f)
            lineTo(6.6f, 10.4f)
            lineTo(8f, 9f)
            lineTo(11f, 12f)
        } else {
            moveTo(11f, 16f)
            lineTo(13f, 16f)
            lineTo(13f, 7f)
            lineTo(16f, 10f)
            lineTo(17.4f, 8.6f)
            lineTo(12f, 3f)
            lineTo(6.6f, 8.6f)
            lineTo(8f, 10f)
            lineTo(11f, 7f)
        }
        close()
        moveTo(4f, 16f)
        lineTo(6f, 16f)
        lineTo(6f, 19f)
        lineTo(18f, 19f)
        lineTo(18f, 16f)
        lineTo(20f, 16f)
        lineTo(20f, 21f)
        lineTo(4f, 21f)
        close()
    }
}.build()

internal data class CollectionsAdminMenuAction(
    val title: String,
    val onClick: () -> Unit,
    val icon: ImageVector? = null,
)

@Composable
internal fun CollectionsAdminRootPage(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    actions: List<CollectionsAdminMenuAction>,
    onCreate: (() -> Unit)? = null,
    showGrid: Boolean = true,
    onLayoutChange: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = defaultSkinColors()
    DefaultSkinHeldMenuHost {
        Column(
            modifier = modifier
                .fillMaxSize()
                .defaultSkinCanvas(colors)
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            CollectionsAdminRootHeader(
                title = title,
                onBack = onBack,
                actions = actions,
                onCreate = onCreate,
                showGrid = showGrid,
                onLayoutChange = onLayoutChange,
            )
            content()
        }
    }
}

@Composable
internal fun CollectionsAdminRootHeader(
    title: String,
    onBack: () -> Unit,
    actions: List<CollectionsAdminMenuAction>,
    onCreate: (() -> Unit)? = null,
    showGrid: Boolean = true,
    onLayoutChange: (() -> Unit)? = null,
) {
    val colors = defaultSkinColors()
    DefaultSkinSecondaryHeader(
        title = title,
        onBack = onBack,
        modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
    ) {
        if (onLayoutChange != null) {
            DefaultSkinToolbarAction(onClick = onLayoutChange) {
                Icon(
                    imageVector = if (showGrid) CollectionListIcon else CollectionGridIcon,
                    contentDescription = stringResource(
                        if (showGrid) MR.strings.action_display_list else MR.strings.action_display_grid,
                    ),
                )
            }
        }
        if (onCreate != null) {
            DefaultSkinToolbarAction(onClick = onCreate) {
                Icon(
                    MaterialSymbols.Rounded.Add,
                    stringResource(MR.strings.tsuzuki_collections_new),
                    tint = colors.foreground,
                )
            }
        }
        var menuExpanded by remember { mutableStateOf(false) }
        Box {
            DefaultSkinToolbarAction(onClick = { menuExpanded = true }) {
                Icon(
                    imageVector = MaterialSymbols.Rounded.MoreVert,
                    contentDescription = stringResource(MR.strings.tsuzuki_collections_actions),
                    tint = colors.foreground,
                )
            }
            CollectionsAdminOverflowMenu(
                expanded = menuExpanded,
                onDismiss = { menuExpanded = false },
                actions = actions.map { action ->
                    action.copy(
                        onClick = {
                            menuExpanded = false
                            action.onClick()
                        },
                    )
                },
            )
        }
    }
}

@Composable
internal fun CollectionsAdminEditorPage(
    title: String,
    onBack: () -> Unit,
    footerLabel: String,
    footerEnabled: Boolean,
    onFooterClick: () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = defaultSkinColors()
    DefaultSkinHeldMenuHost {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .defaultSkinCanvas(colors)
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding(),
        ) {
            DefaultSkinSecondaryHeader(
                title = title,
                onBack = onBack,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            content()
            CollectionsAdminEditorFooter(
                label = footerLabel,
                enabled = footerEnabled,
                onClick = onFooterClick,
            )
        }
    }
}

@Composable
internal fun CollectionsAdminEditorFooter(
    label: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = defaultSkinColors()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.canvasContainer),
    ) {
        androidx.compose.material3.HorizontalDivider(color = colors.outline)
        DefaultSkinPrimaryButton(
            text = label,
            onClick = onClick,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp),
            enabled = enabled,
        )
    }
}

@Composable
internal fun CollectionsAdminNameField(
    value: String,
    label: String,
    onValueChange: (String) -> Unit,
) {
    DefaultSkinTextField(
        value = value,
        onValueChange = onValueChange,
        label = label,
        singleLine = true,
    )
}

@Composable
internal fun CollectionsAdminSectionHeader(
    title: String,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    addAction: Boolean = false,
    resetAction: Boolean = false,
) {
    val colors = defaultSkinColors()
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        DefaultSkinSectionLabel(text = title)
        Spacer(modifier = Modifier.weight(1f))
        if (actionLabel != null && onAction != null && addAction) {
            DefaultSkinToolbarAction(onClick = onAction) {
                Icon(MaterialSymbols.Rounded.Add, contentDescription = actionLabel, tint = colors.foreground)
            }
        } else if (actionLabel != null && onAction != null && resetAction) {
            DefaultSkinToolbarAction(onClick = onAction) {
                Icon(MaterialSymbols.Rounded.Refresh, contentDescription = actionLabel, tint = colors.foreground)
            }
        } else if (actionLabel != null && onAction != null) {
            Row(
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .clickable(role = Role.Button, onClick = onAction)
                    .padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = MaterialSymbols.Rounded.Add,
                    contentDescription = null,
                    tint = colors.accent,
                )
                Text(
                    text = actionLabel,
                    color = colors.foreground,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
internal fun CollectionsAdminSurface(
    modifier: Modifier = Modifier,
    isDragging: Boolean = false,
    onClick: (() -> Unit)? = null,
    menuLabel: String? = null,
    actions: List<CollectionsAdminMenuAction> = emptyList(),
    content: @Composable ColumnScope.() -> Unit,
) {
    val clickableModifier = if (onClick == null) {
        modifier
    } else {
        modifier.collectionsHeldMenuClickable(onClick, menuLabel, actions)
    }
    DefaultSkinCardSurface(
        modifier = clickableModifier.fillMaxWidth(),
        outlineAlpha = if (isDragging) 1f else null,
        shadowElevation = if (isDragging) 5.dp else 0.dp,
    ) {
        Column(content = content)
    }
}

@Composable
internal fun Modifier.collectionsHeldMenuClickable(
    onClick: () -> Unit,
    menuLabel: String?,
    actions: List<CollectionsAdminMenuAction>,
): Modifier = defaultSkinHeldMenuClickable(
    onClick = onClick,
    longClickLabel = menuLabel,
    actions = actions.map { DefaultSkinHeldAction(it.title, it.icon, it.onClick) },
)

@Composable
internal fun CollectionsAdminReorderHandle(modifier: Modifier) {
    if (modifier == Modifier) return
    Box(
        modifier = modifier.size(40.dp),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            MaterialSymbols.Rounded.DragHandle,
            contentDescription = stringResource(MR.strings.tsuzuki_collections_reorder),
            tint = defaultSkinColors().secondary,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
internal fun CollectionsAdminOverflowMenu(
    expanded: Boolean,
    onDismiss: () -> Unit,
    actions: List<CollectionsAdminMenuAction>,
) {
    DefaultSkinContextMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
    ) {
        actions.forEach { action ->
            DefaultSkinContextMenuItem(
                title = action.title,
                icon = action.icon,
                onClick = {
                    onDismiss()
                    action.onClick()
                },
            )
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun CollectionsAdminSheet(
    title: String,
    message: String,
    confirmLabel: String? = null,
    dismissLabel: String? = null,
    busy: Boolean = false,
    onConfirm: (() -> Unit)? = null,
    onDismiss: () -> Unit,
) {
    val colors = defaultSkinColors()
    val allowDismiss = !busy
    val sheetState = rememberModalBottomSheetState(
        skipPartiallyExpanded = true,
        confirmValueChange = { destination ->
            allowDismiss || destination != SheetValue.Hidden
        },
    )
    DefaultSkinSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = DefaultSkinSpacing.PageHorizontal)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(DefaultSkinSpacing.SheetGap),
        ) {
            DefaultSkinSheetHeader(title)
            if (busy) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    CircularProgressIndicator(color = colors.accent, strokeWidth = 2.dp)
                    Text(
                        text = message,
                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        color = colors.secondary,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            } else {
                Text(
                    text = message,
                    color = colors.secondary,
                    style = MaterialTheme.typography.bodyLarge,
                )
            }
            if (confirmLabel != null && onConfirm != null) {
                if (dismissLabel != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        DefaultSkinSecondaryButton(
                            text = dismissLabel,
                            onClick = onDismiss,
                            modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                        )
                        DefaultSkinPrimaryButton(
                            text = confirmLabel,
                            onClick = onConfirm,
                            modifier = Modifier.weight(1f),
                        )
                    }
                } else {
                    DefaultSkinPrimaryButton(
                        text = confirmLabel,
                        onClick = onConfirm,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}
