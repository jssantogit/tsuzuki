package eu.kanade.presentation.reader

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberSliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.kanade.presentation.tsuzuki.components.DefaultSkinContextMenu
import eu.kanade.presentation.tsuzuki.components.DefaultSkinShape
import eu.kanade.presentation.tsuzuki.components.DefaultSkinToolbarAction
import eu.kanade.presentation.tsuzuki.components.defaultSkinColors
import eu.kanade.presentation.tsuzuki.components.defaultSkinValuePill
import eu.kanade.tachiyomi.ui.reader.ReaderSessionTool
import eu.kanade.tachiyomi.ui.reader.readerPageProgress
import eu.kanade.tachiyomi.ui.reader.readerToolbarTools
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.automirroredrounded.ArrowBack
import mihon.icons.materialsymbols.rounded.Check
import mihon.icons.materialsymbols.rounded.Newspaper
import mihon.icons.materialsymbols.rounded.Public
import mihon.icons.materialsymbols.rounded.SkipNext
import mihon.icons.materialsymbols.rounded.SkipPrevious
import mihon.icons.materialsymbols.rounded.StayCurrentPortrait
import mihon.icons.materialsymbols.rounded.Visibility
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ReaderDefaultSkinChrome(
    visible: Boolean,
    workTitle: String?,
    chapterLabel: String?,
    currentPage: Int,
    totalPages: Int,
    enabledPrevious: Boolean,
    enabledNext: Boolean,
    chaptersAvailable: Boolean,
    sourceAvailable: Boolean,
    fitAvailable: Boolean,
    cropEnabled: Boolean,
    keepScreenOn: Boolean,
    protectionActive: Boolean,
    onBack: () -> Unit,
    onTitle: () -> Unit,
    onTool: (ReaderSessionTool) -> Unit,
    onPageIndexChange: (Int) -> Unit,
    onPageIndexChangeFinished: () -> Unit,
) {
    if (!visible) return

    val colors = defaultSkinColors()
    val surface = colors.surface
    val outline = colors.outline
    val pageProgress = readerPageProgress(currentPage, totalPages)
    val pillShape = DefaultSkinShape.Pill
    val layoutDirection = LocalLayoutDirection.current
    var moreExpanded by remember { mutableStateOf(false) }
    val workDetailsLabel = stringResource(MR.strings.tsuzuki_reader_work_details)

    Box(Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 8.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ChromeIconButton(
                icon = MaterialSymbols.AutoMirroredRounded.ArrowBack,
                label = stringResource(MR.strings.action_webview_back),
                onClick = onBack,
            )
            Surface(
                modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                onClick = onTitle,
                shape = pillShape,
                color = surface,
                contentColor = colors.foreground,
                tonalElevation = 0.dp,
                shadowElevation = 0.dp,
                border = BorderStroke(1.dp, outline),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 6.dp)
                        .semantics {
                            heading()
                            contentDescription = listOfNotNull(workDetailsLabel, workTitle, chapterLabel)
                                .joinToString(", ")
                        },
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    val title = workTitle?.takeIf(String::isNotBlank)
                    title?.let {
                        Text(
                            text = it,
                            modifier = Modifier.weight(1f, fill = false),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.titleSmall,
                        )
                    }
                    chapterLabel?.takeIf(String::isNotBlank)?.let {
                        Text(
                            text = if (title != null) ": $it" else it,
                            maxLines = 1,
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
            ChromeIconButton(
                icon = MaterialSymbols.Rounded.Visibility,
                label = stringResource(MR.strings.tsuzuki_reader_visual_protection),
                selected = protectionActive,
                onClick = { onTool(ReaderSessionTool.VISUAL_PROTECTION) },
            )
        }

        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.safeDrawing)
                .padding(horizontal = 8.dp, vertical = 8.dp),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
            color = surface,
            contentColor = colors.foreground,
            tonalElevation = 0.dp,
            shadowElevation = 0.dp,
        ) {
            Column(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                if (pageProgress != null) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (pageProgress.total > 1) {
                            val state = key(pageProgress.total) {
                                rememberSliderState(
                                    value = pageProgress.current.toFloat(),
                                    steps = pageProgress.total - 2,
                                    trackRange = 1f..pageProgress.total.toFloat(),
                                )
                            }.also {
                                it.value = pageProgress.current.toFloat()
                            }
                            Slider(
                                state = state,
                                modifier = Modifier.weight(1f),
                                onValueChange = { onPageIndexChange(it.roundToInt() - 1) },
                                onValueChangeFinished = onPageIndexChangeFinished,
                                colors = SliderDefaults.colors(
                                    thumbColor = colors.accent,
                                    activeTrackColor = colors.accent,
                                    inactiveTrackColor = colors.outline,
                                ),
                                thumb = {
                                    Box(
                                        Modifier
                                            .size(14.dp)
                                            .background(colors.accent, CircleShape),
                                    )
                                },
                                track = { sliderState ->
                                    Canvas(Modifier.fillMaxWidth().height(6.dp)) {
                                        val fraction = ((sliderState.value - 1f) / (pageProgress.total - 1))
                                            .coerceIn(0f, 1f)
                                        val rtl = layoutDirection == LayoutDirection.Rtl
                                        val left = size.height / 2f
                                        val right = (size.width - left).coerceAtLeast(left)
                                        val start = if (rtl) right else left
                                        val end = if (rtl) left else right
                                        val y = size.height / 2f
                                        drawLine(
                                            colors.outline,
                                            Offset(left, y),
                                            Offset(right, y),
                                            strokeWidth = size.height,
                                            cap = StrokeCap.Round,
                                        )
                                        if (fraction > 0f) {
                                            drawLine(
                                                colors.accent,
                                                Offset(start, y),
                                                Offset(start + (end - start) * fraction, y),
                                                strokeWidth = size.height,
                                                cap = StrokeCap.Round,
                                            )
                                        }
                                    }
                                },
                            )
                            Spacer(Modifier.width(12.dp))
                        }
                        Text(
                            "${pageProgress.current}/${pageProgress.total}",
                            modifier = Modifier.defaultSkinValuePill(colors.surfaceMuted),
                            color = colors.foreground,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            softWrap = false,
                        )
                    }
                }
                val tools = readerToolbarTools(canonical = chaptersAvailable, fit = fitAvailable)
                val isEnabled: (ReaderSessionTool) -> Boolean = { tool ->
                    when (tool) {
                        ReaderSessionTool.CHAPTERS -> chaptersAvailable
                        ReaderSessionTool.PREVIOUS -> enabledPrevious
                        ReaderSessionTool.NEXT -> enabledNext
                        ReaderSessionTool.FIT -> fitAvailable
                        ReaderSessionTool.SOURCE -> sourceAvailable
                        else -> true
                    }
                }
                val isSelected: (ReaderSessionTool) -> Boolean = { tool ->
                    when (tool) {
                        ReaderSessionTool.CROP -> cropEnabled
                        ReaderSessionTool.KEEP_SCREEN_ON -> keepScreenOn
                        ReaderSessionTool.VISUAL_PROTECTION -> protectionActive
                        else -> false
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    if (ReaderSessionTool.CHAPTERS in tools.primary) {
                        ReaderToolButton(
                            tool = ReaderSessionTool.CHAPTERS,
                            enabled = chaptersAvailable,
                            selected = false,
                            onClick = { onTool(ReaderSessionTool.CHAPTERS) },
                        )
                    } else {
                        Spacer(Modifier.size(48.dp))
                    }
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        val previous = ReaderSessionTool.PREVIOUS
                        val next = ReaderSessionTool.NEXT
                        ReaderToolButton(
                            tool = previous,
                            enabled = isEnabled(previous),
                            selected = false,
                            onClick = { onTool(previous) },
                        )
                        chapterLabel?.takeIf(String::isNotBlank)?.let {
                            Text(
                                text = it,
                                modifier = Modifier.weight(1f, fill = false),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Medium,
                            )
                        }
                        ReaderToolButton(
                            tool = next,
                            enabled = isEnabled(next),
                            selected = false,
                            onClick = { onTool(next) },
                        )
                    }
                    Box {
                        DefaultSkinToolbarAction(onClick = { moreExpanded = true }, filled = false, compact = false) {
                            val label = stringResource(MR.strings.label_more)
                            Canvas(
                                Modifier.size(20.dp).semantics { contentDescription = label },
                            ) {
                                for (fraction in listOf(0.2f, 0.5f, 0.8f)) {
                                    drawCircle(
                                        colors.foreground,
                                        radius = 1.8.dp.toPx(),
                                        center = Offset(size.width * fraction, size.height / 2),
                                    )
                                }
                            }
                        }
                        DefaultSkinContextMenu(
                            expanded = moreExpanded,
                            onDismissRequest = { moreExpanded = false },
                            compact = false,
                        ) {
                            tools.secondary.forEach { tool ->
                                DropdownMenuItem(
                                    text = { Text(readerToolLabel(tool), color = colors.foreground) },
                                    leadingIcon = { ReaderToolIcon(tool) },
                                    trailingIcon = if (isSelected(tool)) {
                                        { Icon(MaterialSymbols.Rounded.Check, contentDescription = null) }
                                    } else {
                                        null
                                    },
                                    enabled = isEnabled(tool),
                                    modifier = Modifier.semantics { selected = isSelected(tool) },
                                    onClick = {
                                        moreExpanded = false
                                        onTool(tool)
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ChromeIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    selected: Boolean = false,
    onClick: () -> Unit,
) {
    val colors = defaultSkinColors()
    Surface(
        shape = DefaultSkinShape.Action,
        color = if (selected) colors.accent else colors.surfaceMuted,
        contentColor = if (selected) colors.onAccent else colors.foreground,
        tonalElevation = 0.dp,
        shadowElevation = 0.dp,
        border = BorderStroke(1.dp, colors.outline),
    ) {
        IconButton(
            onClick = onClick,
            modifier = Modifier.size(48.dp).semantics {
                contentDescription = label
                this.selected = selected
            },
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
        }
    }
}

@Composable
private fun readerToolLabel(tool: ReaderSessionTool): String = when (tool) {
    ReaderSessionTool.CHAPTERS -> stringResource(MR.strings.tsuzuki_reader_chapters)
    ReaderSessionTool.PREVIOUS -> stringResource(MR.strings.tsuzuki_reader_previous)
    ReaderSessionTool.NEXT -> stringResource(MR.strings.tsuzuki_reader_next)
    ReaderSessionTool.BRIGHTNESS -> stringResource(MR.strings.tsuzuki_reader_brightness)
    ReaderSessionTool.FIT -> stringResource(MR.strings.tsuzuki_reader_fit)
    ReaderSessionTool.CROP -> stringResource(MR.strings.tsuzuki_reader_crop)
    ReaderSessionTool.SOURCE -> stringResource(MR.strings.tsuzuki_reader_source)
    ReaderSessionTool.KEEP_SCREEN_ON -> stringResource(MR.strings.tsuzuki_reader_keep_screen_on)
    ReaderSessionTool.VISUAL_PROTECTION -> stringResource(MR.strings.tsuzuki_reader_visual_protection)
}

@Composable
private fun ReaderToolIcon(tool: ReaderSessionTool) {
    val icon = when (tool) {
        ReaderSessionTool.CHAPTERS -> MaterialSymbols.Rounded.Newspaper
        ReaderSessionTool.PREVIOUS -> MaterialSymbols.Rounded.SkipPrevious
        ReaderSessionTool.NEXT -> MaterialSymbols.Rounded.SkipNext
        ReaderSessionTool.BRIGHTNESS, ReaderSessionTool.FIT, ReaderSessionTool.CROP -> null
        ReaderSessionTool.SOURCE -> MaterialSymbols.Rounded.Public
        ReaderSessionTool.KEEP_SCREEN_ON -> MaterialSymbols.Rounded.StayCurrentPortrait
        ReaderSessionTool.VISUAL_PROTECTION -> MaterialSymbols.Rounded.Visibility
    }
    if (icon == null) {
        ReaderToolGlyph(tool)
    } else {
        Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
    }
}

@Composable
private fun ReaderToolButton(tool: ReaderSessionTool, enabled: Boolean, selected: Boolean, onClick: () -> Unit) {
    val label = readerToolLabel(tool)
    val colors = defaultSkinColors()
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier.size(48.dp).semantics {
            contentDescription = label
            this.selected = selected
        },
        shape = DefaultSkinShape.Action,
        color = if (selected) colors.accent else androidx.compose.ui.graphics.Color.Transparent,
        contentColor = (if (selected) colors.onAccent else colors.foreground).copy(alpha = if (enabled) 1f else 0.38f),
    ) {
        Box(contentAlignment = Alignment.Center) {
            ReaderToolIcon(tool)
        }
    }
}

@Composable
private fun ReaderToolGlyph(tool: ReaderSessionTool) {
    val color = LocalContentColor.current
    Canvas(Modifier.size(20.dp)) {
        val w = size.width
        val h = size.height
        val stroke = 1.5.dp.toPx()
        when (tool) {
            ReaderSessionTool.BRIGHTNESS -> {
                drawCircle(color, radius = w * 0.19f)
                val rays = listOf(
                    Offset(0.5f, 0.04f) to Offset(0.5f, 0.19f),
                    Offset(0.5f, 0.81f) to Offset(0.5f, 0.96f),
                    Offset(0.04f, 0.5f) to Offset(0.19f, 0.5f),
                    Offset(0.81f, 0.5f) to Offset(0.96f, 0.5f),
                    Offset(0.18f, 0.18f) to Offset(0.29f, 0.29f),
                    Offset(0.71f, 0.71f) to Offset(0.82f, 0.82f),
                    Offset(0.18f, 0.82f) to Offset(0.29f, 0.71f),
                    Offset(0.71f, 0.29f) to Offset(0.82f, 0.18f),
                )
                rays.forEach { (start, end) ->
                    drawLine(
                        color,
                        Offset(start.x * w, start.y * h),
                        Offset(end.x * w, end.y * h),
                        strokeWidth = stroke,
                        cap = StrokeCap.Round,
                    )
                }
            }
            ReaderSessionTool.CROP -> {
                drawLine(color, Offset(w * 0.18f, h * 0.55f), Offset(w * 0.18f, h * 0.18f), stroke)
                drawLine(color, Offset(w * 0.18f, h * 0.18f), Offset(w * 0.55f, h * 0.18f), stroke)
                drawLine(color, Offset(w * 0.82f, h * 0.45f), Offset(w * 0.82f, h * 0.82f), stroke)
                drawLine(color, Offset(w * 0.82f, h * 0.82f), Offset(w * 0.45f, h * 0.82f), stroke)
            }
            ReaderSessionTool.FIT -> {
                val corners = listOf(
                    Offset(w * 0.18f, h * 0.38f) to Offset(w * 0.18f, h * 0.18f),
                    Offset(w * 0.18f, h * 0.18f) to Offset(w * 0.38f, h * 0.18f),
                    Offset(w * 0.62f, h * 0.18f) to Offset(w * 0.82f, h * 0.18f),
                    Offset(w * 0.82f, h * 0.18f) to Offset(w * 0.82f, h * 0.38f),
                    Offset(w * 0.18f, h * 0.62f) to Offset(w * 0.18f, h * 0.82f),
                    Offset(w * 0.18f, h * 0.82f) to Offset(w * 0.38f, h * 0.82f),
                    Offset(w * 0.62f, h * 0.82f) to Offset(w * 0.82f, h * 0.82f),
                    Offset(w * 0.82f, h * 0.62f) to Offset(w * 0.82f, h * 0.82f),
                )
                corners.forEach { (start, end) -> drawLine(color, start, end, strokeWidth = stroke) }
                drawLine(color, Offset(w * 0.28f, h * 0.5f), Offset(w * 0.43f, h * 0.5f), stroke)
                drawLine(color, Offset(w * 0.37f, h * 0.43f), Offset(w * 0.44f, h * 0.5f), stroke)
                drawLine(color, Offset(w * 0.37f, h * 0.57f), Offset(w * 0.44f, h * 0.5f), stroke)
                drawLine(color, Offset(w * 0.72f, h * 0.5f), Offset(w * 0.57f, h * 0.5f), stroke)
                drawLine(color, Offset(w * 0.63f, h * 0.43f), Offset(w * 0.56f, h * 0.5f), stroke)
                drawLine(color, Offset(w * 0.63f, h * 0.57f), Offset(w * 0.56f, h * 0.5f), stroke)
            }
            else -> Unit
        }
    }
}
