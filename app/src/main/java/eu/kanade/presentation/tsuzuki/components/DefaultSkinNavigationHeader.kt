package eu.kanade.presentation.tsuzuki.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.kanade.presentation.theme.ambient.LocalAmbientPalette
import eu.kanade.presentation.theme.ambient.ProgressiveBackdropRole
import eu.kanade.presentation.theme.ambient.progressiveHeroActionTint
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.automirroredrounded.ArrowBack
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

@Composable
internal fun DefaultSkinToolbarAction(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    filled: Boolean = true,
    emphasized: Boolean = false,
    compact: Boolean = true,
    floating: Boolean = false,
    floatingTint: Color? = null,
    blurStrength: Float = 1f,
    legacyBackground: Color? = null,
    content: @Composable () -> Unit,
) {
    val colors = defaultSkinColors()
    val background by animateColorAsState(
        targetValue = when {
            !filled -> Color.Transparent
            emphasized && enabled -> colors.accent
            colors.isProgressive -> colors.surfaceMuted
            else -> legacyBackground ?: colors.surfaceMuted
        },
        label = "toolbarActionBackground",
    )
    val palette = LocalAmbientPalette.current
    val useFloatingMaterial = colors.isProgressive && floating && filled && !emphasized
    val tint = if (useFloatingMaterial) {
        floatingTint ?: remember(colors, palette) { progressiveHeroActionTint(colors, palette) }
    } else {
        null
    }
    IconButton(
        onClick = onClick,
        modifier = modifier.size(48.dp).clip(DefaultSkinShape.Action).then(
            if (useFloatingMaterial) {
                Modifier.defaultSkinFloatingMaterial(
                    colors,
                    DefaultSkinShape.Action,
                    ProgressiveBackdropRole.ACTION,
                    tintOverride = tint,
                    blurStrength = blurStrength,
                )
            } else {
                Modifier.drawBehind {
                    drawCircle(color = background, radius = (if (compact) 20.dp else 24.dp).toPx())
                }
            },
        ),
        enabled = enabled,
        content = content,
    )
}

/** Describe applied filters independently of the action's color or shape. */
@Composable
internal fun Modifier.defaultSkinFilterState(active: Boolean): Modifier {
    val description = stringResource(
        if (active) MR.strings.tsuzuki_filter_state_active else MR.strings.tsuzuki_filter_state_inactive,
    )
    return semantics { stateDescription = description }
}

/** Shared geometry for root headers and their contextual modes.
 * The consumer owns focus, back handling and all navigation state.
 */
@Composable
internal fun DefaultSkinContextHeader(
    modifier: Modifier = Modifier,
    content: @Composable RowScope.() -> Unit,
) {
    Row(
        modifier = modifier.fillMaxWidth().heightIn(min = 48.dp),
        horizontalArrangement = Arrangement.spacedBy(DefaultSkinSpacing.ActionGap),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

/** Center relative to the whole toolbar, not the leftover space between unequal action groups. */
@Composable
internal fun DefaultSkinSecondaryHeader(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable RowScope.() -> Unit = {},
) {
    val colors = defaultSkinColors()
    Layout(
        modifier = modifier.fillMaxWidth().heightIn(min = 48.dp),
        content = {
            Box(contentAlignment = Alignment.CenterStart) {
                DefaultSkinToolbarAction(onClick = onBack) {
                    Icon(
                        MaterialSymbols.AutoMirroredRounded.ArrowBack,
                        stringResource(MR.strings.action_bar_up_description),
                        tint = colors.foreground,
                    )
                }
            }
            Box(contentAlignment = Alignment.Center) {
                Text(
                    text = title,
                    color = colors.foreground,
                    style = MaterialTheme.typography.titleLarge.copy(fontSize = 22.sp, lineHeight = 28.sp),
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Start,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically,
                content = actions,
            )
        },
    ) { measurables, constraints ->
        val width = constraints.maxWidth
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val back = measurables[0].measure(loose)
        val actionsPlaceable = measurables[2].measure(loose.copy(maxWidth = (width - back.width).coerceAtLeast(0)))
        val side = maxOf(back.width, actionsPlaceable.width)
        val titleWidth = centeredHeaderTitleWidth(width, side)
        val stacked = secondaryHeaderNeedsTitleRow(
            availableCenteredWidth = titleWidth,
            naturalTitleWidth = measurables[1].maxIntrinsicWidth(loose.maxHeight),
        )
        val heading = measurables[1].measure(loose.copy(maxWidth = if (stacked) width else titleWidth))
        val controlsHeight = maxOf(back.height, actionsPlaceable.height, 48.dp.roundToPx())
        val titleGap = 4.dp.roundToPx()
        val height = if (stacked) {
            controlsHeight + titleGap + heading.height
        } else {
            maxOf(controlsHeight, heading.height, constraints.minHeight)
        }
        layout(width, height) {
            val rowHeight = if (stacked) controlsHeight else height
            back.placeRelative(0, (rowHeight - back.height) / 2)
            actionsPlaceable.placeRelative(width - actionsPlaceable.width, (rowHeight - actionsPlaceable.height) / 2)
            if (stacked) {
                heading.placeRelative(0, controlsHeight + titleGap)
            } else {
                heading.placeRelative((width - heading.width) / 2, (height - heading.height) / 2)
            }
        }
    }
}

internal fun secondaryHeaderNeedsTitleRow(availableCenteredWidth: Int, naturalTitleWidth: Int): Boolean =
    naturalTitleWidth > availableCenteredWidth

internal fun centeredHeaderTitleWidth(width: Int, sideWidth: Int): Int =
    (width - sideWidth * 2).coerceAtLeast(0)

/** Decorative navigation affordance; the parent owns click and accessibility semantics. */
@Composable
internal fun DefaultSkinChevron(modifier: Modifier = Modifier) {
    val tint = defaultSkinColors().secondary
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Canvas(modifier = modifier.size(20.dp)) {
        val startX = size.width * if (rtl) 0.65f else 0.35f
        val endX = size.width * if (rtl) 0.35f else 0.65f
        val stroke = 2.dp.toPx()
        drawLine(tint, Offset(startX, size.height * 0.25f), Offset(endX, center.y), stroke, StrokeCap.Round)
        drawLine(tint, Offset(endX, center.y), Offset(startX, size.height * 0.75f), stroke, StrokeCap.Round)
    }
}

/** A selector opens choices rather than navigating to another destination. */
@Composable
internal fun DefaultSkinSelectorChevron(modifier: Modifier = Modifier) {
    val tint = defaultSkinColors().secondary
    Canvas(modifier = modifier.size(20.dp)) {
        val stroke = 2.dp.toPx()
        val tip = Offset(center.x, size.height * 0.65f)
        drawLine(tint, Offset(size.width * 0.25f, size.height * 0.35f), tip, stroke, StrokeCap.Round)
        drawLine(tint, tip, Offset(size.width * 0.75f, size.height * 0.35f), stroke, StrokeCap.Round)
    }
}

@Composable
internal fun DefaultSkinSortDirectionAction(
    label: String,
    ascending: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val colors = defaultSkinColors()
    val tint = if (selected) colors.foreground else colors.secondary
    val background by animateColorAsState(
        targetValue = if (selected) colors.surface else Color.Transparent,
        label = "sortDirectionBackground",
    )
    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(DefaultSkinShape.Pill)
            .drawBehind { drawCircle(color = background, radius = 20.dp.toPx()) }
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.size(22.dp)) {
            val tipY = size.height * if (ascending) 0.2f else 0.8f
            val tailY = size.height * if (ascending) 0.8f else 0.2f
            val wingY = size.height * if (ascending) 0.45f else 0.55f
            val stroke = 2.dp.toPx()
            val tip = Offset(center.x, tipY)
            drawLine(tint, Offset(center.x, tailY), tip, stroke, StrokeCap.Round)
            drawLine(tint, tip, Offset(size.width * 0.25f, wingY), stroke, StrokeCap.Round)
            drawLine(tint, tip, Offset(size.width * 0.75f, wingY), stroke, StrokeCap.Round)
        }
    }
}
