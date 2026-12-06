package eu.kanade.presentation.theme.ambient

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.graphics.blur.BlurRadiusSpec
import androidx.compose.ui.graphics.blur.BlurStop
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
