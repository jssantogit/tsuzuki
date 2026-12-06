package eu.kanade.presentation.theme.ambient

import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import eu.kanade.domain.ui.model.AppTheme
import eu.kanade.presentation.theme.LocalVisualPreset
import eu.kanade.presentation.tsuzuki.components.DefaultSkinColors

internal data class AmbientPalette(
    val primary: Color = Color.Transparent,
    val secondary: Color = Color.Transparent,
)

/** Only paint roles may vary. Text, accents, geometry, and interaction remain shared. */
internal object AmbientColorPolicy {
    fun applyTo(base: DefaultSkinColors, palette: AmbientPalette, light: Boolean): DefaultSkinColors {
        val neutralTop = if (base.isDefaultAmoled) base.canvas else lerp(base.canvas, base.surface, 0.35f)
        val top = tone(neutralTop, palette.primary, if (light) 0.18f else 0.32f, base.secondary)
        val middle = tone(base.canvas, palette.secondary, if (light) 0.12f else 0.23f, base.secondary)
        val bottom = if (base.isDefaultAmoled) Color.Black else middle
        val surface = tone(base.surface, palette.primary, if (light) 0.08f else 0.18f, base.secondary)
        val muted = tone(base.surfaceMuted, palette.secondary, if (light) 0.08f else 0.14f, base.secondary)
        return base.copy(
            canvas = if (base.isDefaultAmoled) base.canvas else middle,
            surface = surface,
            surfaceMuted = muted,
            canvasGradient = listOf(top, middle, bottom),
        )
    }

    private fun tone(base: Color, accent: Color, fraction: Float, text: Color): Color {
        var weight = fraction * accent.alpha
        repeat(8) {
            val candidate = lerp(base, accent.copy(alpha = 1f), weight)
            if (contrast(candidate, text) >= 4.5f) return candidate
            weight *= 0.5f
        }
        return base
    }

    internal fun contrast(first: Color, second: Color): Float {
        val a = first.luminance()
        val b = second.luminance()
        return (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
    }
}

/** A fixed illustrative palette is used only in previews, never in real empty screens. */
@Composable
internal fun Modifier.ambientPresetPreview(base: Color): Modifier =
    if (LocalVisualPreset.current == AppTheme.PROGRESSIVE_BLUR) {
        background(
            Brush.verticalGradient(
                listOf(
                    lerp(base, Color(0xFF6C429E), 0.42f),
                    lerp(base, Color(0xFF296D94), 0.28f),
                    base,
                ),
            ),
        )
    } else {
        background(base)
    }
