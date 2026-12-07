package eu.kanade.presentation.tsuzuki.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.theme.ambient.LocalAmbientPalette
import eu.kanade.presentation.theme.ambient.LocalProgressiveBackdrop
import eu.kanade.presentation.theme.ambient.ProgressiveBackdropRole
import eu.kanade.presentation.theme.ambient.progressiveBackdrop
import eu.kanade.presentation.theme.ambient.progressiveMenuMaterialTint
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.ExpandLess
import mihon.icons.materialsymbols.rounded.ExpandMore

/** Resolve overlay pigment once, whether the host can capture a backdrop or not. */
@Composable
internal fun rememberDefaultSkinOverlayTint(
    colors: DefaultSkinColors,
    role: ProgressiveBackdropRole,
    legacyColor: Color,
    canvasOverride: Color? = null,
): Color {
    val palette = LocalAmbientPalette.current
    return remember(colors, role, legacyColor, palette, canvasOverride) {
        if (colors.isProgressive) {
            progressiveMenuMaterialTint(colors, role, palette, canvasOverride)
        } else {
            legacyColor
        }
    }
}

/** Shared material for floating controls, including overlays with no Compose artwork source. */
@Composable
internal fun Modifier.defaultSkinFloatingMaterial(
    colors: DefaultSkinColors,
    shape: Shape,
    role: ProgressiveBackdropRole = ProgressiveBackdropRole.MENU,
    tintOverride: Color? = null,
    blurStrength: Float = 1f,
): Modifier {
    if (!colors.isProgressive) return this
    return clip(shape).progressiveBackdrop(
        colors,
        LocalProgressiveBackdrop.current,
        role,
        strength = blurStrength,
        tintOverride = tintOverride,
        paintStrength = 1f,
    )
}

/** Shared card geometry with explicit outline and elevation variants. */
@Composable
internal fun DefaultSkinCardSurface(
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    outlineAlpha: Float? = if (selected) 1f else null,
    shadowElevation: Dp = 0.dp,
    shape: Shape = DefaultSkinShape.Card,
    overlay: Boolean = false,
    legacyContainerColor: Color? = null,
    legacyContentColor: Color? = null,
    content: @Composable () -> Unit,
) {
    val colors = defaultSkinColors()
    val overlayTint = if (overlay) {
        rememberDefaultSkinOverlayTint(colors, ProgressiveBackdropRole.MODAL, colors.surface)
    } else {
        null
    }
    Surface(
        modifier = if (overlay) {
            modifier.defaultSkinFloatingMaterial(
                colors,
                shape,
                ProgressiveBackdropRole.MODAL,
                tintOverride = overlayTint,
            )
        } else {
            modifier
        },
        shape = shape,
        color = when {
            overlay && colors.isProgressive -> Color.Transparent
            !colors.isProgressive && legacyContainerColor != null -> legacyContainerColor
            selected -> colors.surfaceMuted
            else -> colors.surface
        },
        contentColor = if (colors.isProgressive) colors.foreground else legacyContentColor ?: colors.foreground,
        border = outlineAlpha?.takeUnless { overlay && colors.isProgressive }
            ?.let { BorderStroke(1.dp, colors.outline.copy(alpha = it)) },
        shadowElevation = shadowElevation,
        tonalElevation = 0.dp,
        content = content,
    )
}

/** Search callers own text, focus and IME behavior; this surface owns only appearance. */
@Composable
internal fun DefaultSkinSearchSurface(
    focused: Boolean,
    modifier: Modifier = Modifier,
    legacyOutline: Color? = null,
    content: @Composable () -> Unit,
) {
    val colors = defaultSkinColors()
    val outline by animateColorAsState(
        targetValue = when {
            !colors.isProgressive && legacyOutline != null -> legacyOutline
            focused -> colors.foreground.copy(alpha = 0.5f)
            else -> colors.outline
        },
        label = "searchFieldOutline",
    )
    Surface(
        modifier = modifier,
        shape = DefaultSkinShape.Field,
        color = colors.surface,
        contentColor = colors.foreground,
        shadowElevation = 0.dp,
        tonalElevation = 0.dp,
        border = if (colors.isProgressive && !focused) null else BorderStroke(1.dp, outline),
        content = content,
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
    val section: @Composable () -> Unit = {
        Column(
            modifier = Modifier.fillMaxWidth()
                .then(if (colors.isProgressive) Modifier.padding(12.dp) else Modifier),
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
    if (colors.isProgressive) {
        DefaultSkinCardSurface(shape = DefaultSkinShape.Control, content = section)
    } else {
        section()
    }
}

/** Only large grouped content receives an atmospheric tonal transition; controls remain flat. */
internal fun Modifier.defaultSkinGroupedTone(colors: DefaultSkinColors): Modifier =
    if (colors.groupedSurfaceGradient.size > 1) {
        background(Brush.verticalGradient(colors.groupedSurfaceGradient))
    } else {
        this
    }

/** One surface for a related list; rows retain individual actions and accessibility. */
@Composable
internal fun DefaultSkinListSurface(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = defaultSkinColors()
    DefaultSkinCardSurface(modifier = modifier.fillMaxWidth(), shape = DefaultSkinShape.Card) {
        Column(
            modifier = Modifier.defaultSkinGroupedTone(colors),
            content = content,
        )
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
    val material = rememberDefaultSkinOverlayTint(colors, ProgressiveBackdropRole.MENU, colors.surfaceMuted)
    SnackbarHost(
        hostState = hostState,
        modifier = modifier,
    ) { data ->
        Snackbar(
            snackbarData = data,
            modifier = Modifier.padding(horizontal = DefaultSkinSpacing.PageHorizontal, vertical = 8.dp)
                .defaultSkinFloatingMaterial(
                    colors,
                    DefaultSkinShape.Card,
                    ProgressiveBackdropRole.MENU,
                    tintOverride = material,
                ),
            shape = DefaultSkinShape.Card,
            containerColor = if (colors.isProgressive) Color.Transparent else material,
            contentColor = colors.foreground,
            actionColor = colors.foreground,
            actionContentColor = colors.foreground,
            dismissActionContentColor = colors.secondary,
        )
    }
}
