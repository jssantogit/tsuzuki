package eu.kanade.presentation.tsuzuki.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.ExpandLess
import mihon.icons.materialsymbols.rounded.ExpandMore

/** Shared card geometry with explicit outline and elevation variants. */
@Composable
internal fun DefaultSkinCardSurface(
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    outlineAlpha: Float? = if (selected) 1f else null,
    shadowElevation: Dp = 0.dp,
    content: @Composable () -> Unit,
) {
    val colors = defaultSkinColors()
    Surface(
        modifier = modifier,
        shape = DefaultSkinShape.Card,
        color = if (selected) colors.surfaceMuted else colors.surface,
        contentColor = colors.foreground,
        border = outlineAlpha?.let { BorderStroke(1.dp, colors.outline.copy(alpha = it)) },
        shadowElevation = shadowElevation,
        tonalElevation = 0.dp,
        content = content,
    )
}

/** Anchored menu: Material places it above the anchor when space below is insufficient. */
@Composable
internal fun DefaultSkinContextMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    compact: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = defaultSkinColors()
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        offset = DpOffset(0.dp, if (compact) 4.dp else 16.dp),
        modifier = Modifier.widthIn(min = 176.dp, max = 280.dp),
        shape = DefaultSkinShape.Card,
        containerColor = colors.surface,
        tonalElevation = 0.dp,
        border = BorderStroke(1.dp, colors.outline.copy(alpha = if (compact) 0.6f else 1f)),
        content = content,
    )
}

@Composable
internal fun DefaultSkinContextMenuItem(
    title: String,
    icon: ImageVector?,
    onClick: () -> Unit,
) {
    val colors = defaultSkinColors()
    DropdownMenuItem(
        text = { Text(title, color = colors.foreground) },
        leadingIcon = icon?.let { image ->
            { Icon(image, contentDescription = null, tint = colors.foreground) }
        },
        onClick = onClick,
    )
}

/** Inline expansion, with state and any sensitive content controlled by the caller. */
@Composable
internal fun DefaultSkinExpandableSection(
    title: String,
    expanded: Boolean,
    actionLabel: String,
    onExpandedChange: (Boolean) -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = defaultSkinColors()
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(DefaultSkinSpacing.ActionGap),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DefaultSkinSpacing.ActionGap),
        ) {
            Text(
                text = title,
                modifier = Modifier.weight(1f),
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.SemiBold,
            )
            DefaultSkinToolbarAction(
                onClick = { onExpandedChange(!expanded) },
                modifier = Modifier.semantics { selected = expanded },
            ) {
                Icon(
                    if (expanded) MaterialSymbols.Rounded.ExpandLess else MaterialSymbols.Rounded.ExpandMore,
                    actionLabel,
                    tint = colors.foreground,
                )
            }
        }
        if (expanded) {
            content()
        }
    }
}

/** One surface for a related list; rows retain individual actions and accessibility. */
@Composable
internal fun DefaultSkinListSurface(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = defaultSkinColors()
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = DefaultSkinShape.Card,
        color = colors.surface,
        contentColor = colors.foreground,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
    ) {
        Column(content = content)
    }
}

@Composable
internal fun DefaultSkinListActionRow(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    showDivider: Boolean = false,
    enabled: Boolean = true,
    content: @Composable RowScope.() -> Unit,
) {
    val colors = defaultSkinColors()
    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(DefaultSkinSpacing.ActionGap),
            verticalAlignment = Alignment.CenterVertically,
            content = content,
        )
        if (showDivider) {
            HorizontalDivider(
                modifier = Modifier.padding(horizontal = 16.dp),
                color = colors.outline.copy(alpha = 0.45f),
            )
        }
    }
}

/** Text-only actions use the same grouped surface instead of individual cards. */
@Composable
internal fun DefaultSkinListIconAction(
    title: String,
    icon: ImageVector,
    onClick: () -> Unit,
    showDivider: Boolean = false,
) {
    val colors = defaultSkinColors()
    DefaultSkinListActionRow(onClick = onClick, showDivider = showDivider) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.foreground,
            modifier = Modifier.size(22.dp),
        )
        Text(
            text = title,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge,
            color = colors.foreground,
        )
    }
}

/** Transient feedback only; the caller decides when an operation is confirmed. */
@Composable
internal fun DefaultSkinFeedbackHost(
    hostState: SnackbarHostState,
    modifier: Modifier = Modifier,
) {
    val colors = defaultSkinColors()
    SnackbarHost(
        hostState = hostState,
        modifier = modifier,
    ) { data ->
        Snackbar(
            snackbarData = data,
            modifier = Modifier.padding(horizontal = DefaultSkinSpacing.PageHorizontal, vertical = 8.dp),
            shape = DefaultSkinShape.Card,
            containerColor = colors.surfaceMuted,
            contentColor = colors.foreground,
            actionColor = colors.foreground,
            actionContentColor = colors.foreground,
            dismissActionContentColor = colors.secondary,
        )
    }
}
