package eu.kanade.presentation.tsuzuki.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** Indeterminate refresh indication, confined to the outline of the existing pill. */
@Composable
internal fun Modifier.defaultSkinLoadingOutline(color: Color): Modifier {
    val transition = rememberInfiniteTransition(label = "panelRefreshOutline")
    val fraction by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1600, easing = LinearEasing), RepeatMode.Restart),
        label = "panelRefreshFraction",
    )
    return semantics { progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate }.drawWithContent {
        drawContent()
        val stroke = 1.5.dp.toPx()
        if (size.width <= stroke || size.height <= stroke) return@drawWithContent
        val inset = stroke / 2f
        val radius = (size.height / 2f - inset).coerceAtLeast(0f)
        val outline = Path().apply {
            addRoundRect(
                RoundRect(
                    rect = Rect(inset, inset, size.width - inset, size.height - inset),
                    cornerRadius = CornerRadius(radius),
                ),
            )
        }
        drawRoundRect(
            color = color.copy(alpha = 0.14f),
            topLeft = Offset(inset, inset),
            size = Size(size.width - stroke, size.height - stroke),
            cornerRadius = CornerRadius(radius),
            style = Stroke(stroke),
        )
        val measure = PathMeasure().apply { setPath(outline, true) }
        val length = measure.length
        val start = fraction * length
        val end = start + length * 0.22f
        val segment = Path()
        measure.getSegment(start, end.coerceAtMost(length), segment, true)
        if (end > length) measure.getSegment(0f, end - length, segment, true)
        drawPath(segment, color, style = Stroke(stroke, cap = StrokeCap.Round))
    }
}
