package eu.kanade.presentation.tsuzuki.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.automirroredrounded.ArrowBack
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

@Composable
internal fun DefaultSkinToolbarAction(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    content: @Composable () -> Unit,
) {
    val colors = defaultSkinColors()
    IconButton(
        onClick = onClick,
        modifier = modifier.size(48.dp).clip(DefaultSkinShape.Action).background(colors.surfaceMuted),
        enabled = enabled,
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
        modifier = modifier.fillMaxWidth().heightIn(min = 56.dp),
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
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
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
        val heading = measurables[1].measure(loose.copy(maxWidth = centeredHeaderTitleWidth(width, side)))
        val height = maxOf(back.height, heading.height, actionsPlaceable.height, constraints.minHeight)
        layout(width, height) {
            back.placeRelative(0, (height - back.height) / 2)
            heading.placeRelative((width - heading.width) / 2, (height - heading.height) / 2)
            actionsPlaceable.placeRelative(width - actionsPlaceable.width, (height - actionsPlaceable.height) / 2)
        }
    }
}

internal fun centeredHeaderTitleWidth(width: Int, sideWidth: Int): Int =
    (width - sideWidth * 2).coerceAtLeast(0)
