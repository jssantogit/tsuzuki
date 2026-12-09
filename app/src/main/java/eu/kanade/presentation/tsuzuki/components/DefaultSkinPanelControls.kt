package eu.kanade.presentation.tsuzuki.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Check

/** A panel-local tab strip; paging and selection state remain with the caller. */
@Composable
internal fun DefaultSkinPanelTabs(
    labels: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    selectionRole: Role = Role.Tab,
    compact: Boolean = true,
    refreshing: Boolean = false,
    disabledIndices: Set<Int> = emptySet(),
) {
    val colors = defaultSkinColors()
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = if (compact) 4.dp else 8.dp)
            .clip(DefaultSkinShape.Pill)
            .background(if (colors.isProgressive) colors.surface else colors.surfaceMuted)
            .then(if (refreshing) Modifier.defaultSkinLoadingPillBorder(colors.foreground) else Modifier)
            .selectableGroup()
            .padding(if (compact) 2.dp else 4.dp),
        horizontalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        labels.forEachIndexed { index, label ->
            val tabEnabled = enabled && index !in disabledIndices
            val selected = index == selectedIndex && index !in disabledIndices
            val background by animateColorAsState(
                targetValue = when {
                    !selected -> Color.Transparent
                    colors.isProgressive -> colors.surfaceElevated
                    else -> colors.surface
                },
                label = "panelTabBackground",
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .testTag("default-skin-panel-tab-$index")
                    .clip(DefaultSkinShape.Pill)
                    .background(background)
                    .selectable(
                        selected = selected,
                        enabled = tabEnabled,
                        role = selectionRole,
                        onClick = { onSelect(index) },
                    )
                    .padding(horizontal = 6.dp, vertical = if (compact) 6.dp else 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = label,
                    color = when {
                        index in disabledIndices -> colors.secondary.copy(alpha = 0.45f)
                        selected && enabled -> colors.foreground
                        else -> colors.secondary
                    },
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    textAlign = TextAlign.Center,
                )
            }
        }
    }
}

/** Illustrated single-choice option with no preference writes until its owner applies the choice. */
@Composable
internal fun DefaultSkinIllustratedChoice(
    selected: Boolean,
    onClick: () -> Unit,
    imageVector: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
) {
    val colors = defaultSkinColors()
    val background by animateColorAsState(
        targetValue = if (selected) colors.accent else colors.surfaceMuted,
        label = "illustratedChoiceBackground",
    )
    val foreground = if (selected) colors.onAccent else colors.foreground
    Row(
        modifier = modifier
            .heightIn(min = 56.dp)
            .clip(DefaultSkinShape.Control)
            .background(background)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = imageVector,
            contentDescription = null,
            modifier = Modifier.size(24.dp),
            tint = foreground,
        )
        Text(
            text = title,
            modifier = Modifier.weight(1f),
            color = foreground,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** The nested destination owns its state; system back returns to the parent while it is open. */
@Composable
internal fun DefaultSkinPanelHeader(
    title: String,
    onBack: (() -> Unit)?,
    actions: @Composable RowScope.() -> Unit = {},
) {
    BackHandler(enabled = onBack != null) { onBack?.invoke() }
    if (onBack != null) {
        DefaultSkinSecondaryHeader(title = title, onBack = onBack, actions = actions)
    } else {
        DefaultSkinSheetHeader(title = title, actions = actions)
    }
}

/** Only the choice row selects; its active accessory controls own their own input. */
@Composable
internal fun DefaultSkinContextualChoice(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selectedContent: (@Composable ColumnScope.() -> Unit)? = null,
) {
    val colors = defaultSkinColors()
    val background by animateColorAsState(
        targetValue = if (selected) colors.surfaceMuted else Color.Transparent,
        label = "contextualChoiceBackground",
    )
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(DefaultSkinShape.Card)
            .background(background)
            .animateContentSize(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(DefaultSkinSpacing.ActionGap),
        ) {
            Text(
                text = title,
                modifier = Modifier.weight(1f),
                color = colors.foreground,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            )
            Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                if (selected) {
                    Icon(MaterialSymbols.Rounded.Check, contentDescription = null, tint = colors.foreground)
                }
            }
        }
        if (selected && selectedContent != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 8.dp, end = 8.dp, bottom = 8.dp)
                    .clip(DefaultSkinShape.Control)
                    .background(if (colors.isProgressive) colors.surface else colors.canvasContainer),
                content = selectedContent,
            )
        }
    }
}
