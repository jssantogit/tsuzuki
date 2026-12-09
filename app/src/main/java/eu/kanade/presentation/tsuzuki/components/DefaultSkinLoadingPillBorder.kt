package eu.kanade.presentation.tsuzuki.components

import android.provider.Settings
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** A traveling highlight around the real pill perimeter; no layout or click changes. */
@Composable
internal fun Modifier.defaultSkinLoadingPillBorder(ink: Color): Modifier {
    val context = LocalContext.current
    val reduceMotion = remember(context) {
        runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
        }.getOrDefault(false)
    }
    val phase = if (reduceMotion) {
        0f
    } else {
        val transition = rememberInfiniteTransition(label = "detailsRefresh")
        val progress by transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(tween(1500, easing = LinearEasing)),
            label = "pillPerimeter",
        )
        progress
    }
    return semantics { progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate }.drawWithContent {
        drawContent()
        val stroke = 1.5.dp.toPx()
        val inset = stroke / 2f
        if (size.width <= stroke || size.height <= stroke) return@drawWithContent
        val radius = ((size.height - stroke) / 2f).coerceAtMost((size.width - stroke) / 2f)
        val perimeter = Path().apply {
            addRoundRect(RoundRect(Rect(inset, inset, size.width - inset, size.height - inset), CornerRadius(radius)))
        }
        drawPath(perimeter, ink.copy(alpha = if (reduceMotion) 0.65f else 0.18f), style = Stroke(stroke))
        if (!reduceMotion) {
            val measure = PathMeasure().apply { setPath(perimeter, false) }
            val length = measure.length
            val start = length * phase
            val end = start + length * 0.24f
            val highlight = Path()
            measure.getSegment(start, end.coerceAtMost(length), highlight, true)
            if (end > length) measure.getSegment(0f, end - length, highlight, true)
            drawPath(highlight, ink, style = Stroke(width = stroke, cap = StrokeCap.Round))
        }
    }
}
