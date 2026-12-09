package eu.kanade.presentation.theme.ambient

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.blur.BlurRadiusSpec
import androidx.compose.ui.graphics.blur.BlurStop
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import eu.kanade.domain.ui.model.AppTheme

/** Native spatially varying surface blur; text and controls must remain outside this layer. */
@Composable
internal fun Modifier.progressiveArtworkBlur(enabled: Boolean): Modifier =
    if (enabled && Build.VERSION.SDK_INT >= 33 && activeVisualPreset() == AppTheme.PROGRESSIVE_BLUR) {
        blur(
            blurRadiusSpec = BlurRadiusSpec.verticalGradient(
                stops = listOf(
                    BlurStop(fraction = 0f, radius = 0.dp),
                    BlurStop(fraction = 0.35f, radius = 0.dp),
                    BlurStop(fraction = 0.72f, radius = 14.dp),
                    BlurStop(fraction = 1f, radius = 24.dp),
                ),
            ),
        )
    } else {
        this
    }

/** Fade only the artwork's painted alpha, revealing the shared atmosphere underneath. */
internal fun Modifier.progressiveArtworkMask(enabled: Boolean, amoled: Boolean): Modifier =
    if (enabled) {
        graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithCache {
                val mask = Brush.verticalGradient(
                    0f to Color.White,
                    (if (amoled) 0.36f else 0.42f) to Color.White,
                    0.58f to Color.White.copy(alpha = 0.72f),
                    0.76f to Color.White.copy(alpha = 0.24f),
                    0.90f to Color.Transparent,
                    1f to Color.Transparent,
                )
                onDrawWithContent {
                    drawContent()
                    drawRect(mask, blendMode = BlendMode.DstIn)
                }
            }
    } else {
        this
    }
