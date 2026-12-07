package eu.kanade.presentation.tsuzuki.components

import android.provider.Settings
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import eu.kanade.presentation.theme.ambient.LocalAmbientPalette
import eu.kanade.presentation.theme.ambient.LocalProgressiveBackdrop
import eu.kanade.presentation.theme.ambient.ProgressiveBackdropRole
import eu.kanade.presentation.theme.ambient.progressiveBackdrop
import eu.kanade.presentation.theme.ambient.progressiveMenuMaterialTint
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Check

// Ported from Aria NativeCompactOverflowMenu at 35e7a07e.
// Padrão retains its solid plate; Progressive samples the owning viewport.
internal fun compactOverflowPopupPosition(
    anchorBounds: IntRect,
    popupSize: IntSize,
    windowSize: IntSize,
    layoutDirection: LayoutDirection,
    gapPx: Int,
): IntOffset {
    val gap = gapPx.coerceAtLeast(0)
    val x = when (layoutDirection) {
        LayoutDirection.Ltr -> anchorBounds.right - popupSize.width
        LayoutDirection.Rtl -> anchorBounds.left
    }.coerceIn(0, (windowSize.width - popupSize.width).coerceAtLeast(0))
    val below = anchorBounds.bottom + gap
    val above = anchorBounds.top - popupSize.height - gap
    val y = when {
        below + popupSize.height <= windowSize.height -> below
        above >= 0 -> above
        else -> 0
    }.coerceIn(0, (windowSize.height - popupSize.height).coerceAtLeast(0))
    return IntOffset(x, y)
}

private val LocalNativeCompactMenuActionsEnabled = compositionLocalOf { true }

private class NativeCompactMenuActionGate {
    var consumed by mutableStateOf(false)
        private set

    fun consumeOnce(): Boolean {
        if (consumed) return false
        consumed = true
        return true
    }

    fun close() {
        consumed = true
    }
    fun reset() {
        consumed = false
    }
}

private val LocalNativeCompactMenuActionGate =
    compositionLocalOf<NativeCompactMenuActionGate?> { null }

@Composable
internal fun DefaultSkinContextMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    compact: Boolean = true,
    backdropCanvas: Color? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val visible = remember { MutableTransitionState(false) }
    val actionGate = remember { NativeCompactMenuActionGate() }
    LaunchedEffect(expanded) {
        if (expanded) actionGate.reset() else actionGate.close()
        visible.targetState = expanded
    }
    val context = LocalContext.current
    val reduceMotion = remember(context) {
        runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        }.getOrDefault(false)
    }
    val colors = defaultSkinColors()
    val dark = colors.canvas.luminance() < 0.5f
    val backdrop = LocalProgressiveBackdrop.current
    val palette = LocalAmbientPalette.current
    val menuTint = remember(colors, palette, backdropCanvas) {
        if (colors.isProgressive) {
            progressiveMenuMaterialTint(colors, ProgressiveBackdropRole.MENU, palette, backdropCanvas)
        } else {
            colors.surfaceOverlay
        }
    }
    val duration = if (reduceMotion) 0 else 170
    val exitDuration = if (reduceMotion) 0 else 130
    val gap = with(LocalDensity.current) { 12.dp.roundToPx() }
    val popupPositionProvider = remember(gap) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize,
            ): IntOffset = compactOverflowPopupPosition(
                anchorBounds,
                popupContentSize,
                windowSize,
                layoutDirection,
                gap,
            )
        }
    }
    if (expanded || visible.currentState || visible.targetState) {
        Popup(
            popupPositionProvider = popupPositionProvider,
            onDismissRequest = {
                actionGate.close()
                onDismissRequest()
            },
            properties = PopupProperties(
                focusable = true,
                dismissOnBackPress = true,
                dismissOnClickOutside = true,
                clippingEnabled = true,
            ),
        ) {
            AnimatedVisibility(
                visibleState = visible,
                enter = fadeIn(tween(duration)) + scaleIn(
                    initialScale = 0.95f,
                    transformOrigin = TransformOrigin(1f, 0f),
                    animationSpec = tween(duration, easing = FastOutSlowInEasing),
                ),
                exit = fadeOut(tween(exitDuration)) + scaleOut(
                    targetScale = 0.97f,
                    transformOrigin = TransformOrigin(1f, 0f),
                    animationSpec = tween(exitDuration, easing = FastOutSlowInEasing),
                ),
            ) {
                val shape = RoundedCornerShape(if (colors.isProgressive) 22.dp else 16.dp)
                Surface(
                    modifier = Modifier.widthIn(min = 144.dp, max = if (compact) 280.dp else 320.dp)
                        .width(IntrinsicSize.Max)
                        .shadow(
                            elevation = when {
                                colors.isProgressive -> 8.dp
                                colors.isAmoledDark -> 12.dp
                                else -> 24.dp
                            },
                            shape = shape,
                            clip = false,
                            ambientColor = when {
                                colors.isProgressive || colors.isAmoledDark -> Color.Transparent
                                dark -> Color(0xFF51505B).copy(alpha = 0.27f)
                                else -> Color.Black.copy(alpha = 0.15f)
                            },
                            spotColor = Color.Black.copy(
                                alpha = when {
                                    colors.isProgressive -> 0.22f
                                    dark -> 0.75f
                                    else -> 0.25f
                                },
                            ),
                        )
                        .then(
                            if (colors.isProgressive) {
                                Modifier.clip(shape).progressiveBackdrop(
                                    colors,
                                    backdrop,
                                    ProgressiveBackdropRole.MENU,
                                    tintOverride = menuTint,
                                )
                            } else {
                                Modifier
                            },
                        )
                        .testTag("default-skin-compact-overflow"),
                    shape = shape,
                    color = if (colors.isProgressive) Color.Transparent else colors.surfaceOverlay.copy(alpha = 1f),
                    contentColor = colors.foreground,
                    tonalElevation = 0.dp,
                    shadowElevation = 0.dp,
                    border = if (colors.isAmoledDark && !colors.isProgressive) {
                        BorderStroke(1.dp, colors.outline)
                    } else {
                        null
                    },
                ) {
                    CompositionLocalProvider(
                        LocalNativeCompactMenuActionsEnabled provides expanded,
                        LocalNativeCompactMenuActionGate provides actionGate,
                    ) {
                        Column(
                            modifier = Modifier.verticalScroll(rememberScrollState()).padding(vertical = 5.dp),
                            content = content,
                        )
                    }
                }
            }
        }
    }
}

internal fun nativeMenuPressInkAlpha(enabled: Boolean, pressed: Boolean): Float = when {
    !enabled -> 0.4f
    pressed -> 0.72f
    else -> 1f
}

@Composable
internal fun DefaultSkinContextMenuItem(
    title: String,
    icon: ImageVector?,
    onClick: () -> Unit,
) {
    DefaultSkinContextMenuRow(title = title, icon = icon, onClick = onClick)
}

/** Shared row also accepts Reader's Canvas glyphs and preserves its selected/disabled state. */
@Composable
internal fun DefaultSkinContextMenuRow(
    title: String,
    icon: ImageVector? = null,
    customIcon: (@Composable () -> Unit)? = null,
    enabled: Boolean = true,
    selected: Boolean? = null,
    onClick: () -> Unit,
) {
    val gate = LocalNativeCompactMenuActionGate.current
    val actionEnabled = enabled && LocalNativeCompactMenuActionsEnabled.current && gate?.consumed != true
    val colors = defaultSkinColors()
    val pressSource = remember { MutableInteractionSource() }
    val pressed by pressSource.collectIsPressedAsState()
    val ink = colors.foreground.copy(alpha = nativeMenuPressInkAlpha(enabled, pressed))
    Row(
        modifier = Modifier.fillMaxWidth()
            .clickable(
                enabled = actionEnabled,
                interactionSource = pressSource,
                indication = null,
                role = Role.Button,
                onClick = { if (actionEnabled && gate?.consumeOnce() != false) onClick() },
            )
            .semantics {
                if (!actionEnabled || gate?.consumed == true) disabled()
                if (selected != null) this.selected = selected
            }
            .heightIn(min = 48.dp)
            .padding(horizontal = 16.dp, vertical = 9.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            title,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyLarge,
            color = ink,
        )
        if (customIcon != null) {
            CompositionLocalProvider(LocalContentColor provides ink, content = customIcon)
        } else if (icon != null) {
            Icon(
                icon,
                contentDescription = null,
                tint = ink,
                modifier = Modifier.size(20.dp).testTag("default-skin-menu-trailing-icon"),
            )
        }
        if (selected == true) {
            Icon(
                MaterialSymbols.Rounded.Check,
                contentDescription = null,
                tint = ink,
                modifier = Modifier.size(18.dp).testTag("default-skin-menu-selected-check"),
            )
        }
    }
}
