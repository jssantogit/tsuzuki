package eu.kanade.presentation.theme.ambient

import androidx.compose.foundation.background
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import eu.kanade.domain.ui.model.AppTheme
import eu.kanade.presentation.theme.DefaultAmoledPalette
import eu.kanade.presentation.theme.LocalVisualPreset
import eu.kanade.presentation.tsuzuki.components.DefaultSkinColors

internal data class AmbientPalette(
    val primary: Color = Color.Transparent,
    val secondary: Color = Color.Transparent,
)

/** Only paint roles may vary. Text, accents, geometry, and interaction remain shared. */
internal object AmbientColorPolicy {
    /**
     * Mirrors the Default Skin's toned surface roles in Material 3.
     * Called only for Progressive Blur + dark AMOLED; semantic and action colors stay inherited.
     * Floating menus use the same elevated role while the Padrão preset keeps its muted surface.
     */
    fun applyToAmoledMaterial(base: ColorScheme, palette: AmbientPalette): ColorScheme {
        if (palette.primary.alpha == 0f && palette.secondary.alpha == 0f) return base
        val surface = tone(base.surfaceContainerLow, palette.primary, 0.06f, base.onSurfaceVariant)
        val muted = tone(base.surfaceContainerHigh, palette.secondary, 0.045f, base.onSurfaceVariant)
        val elevated = tone(base.surfaceContainerHighest, palette.primary, 0.035f, base.onSurfaceVariant)
        return base.copy(
            surfaceBright = elevated,
            surfaceVariant = surface,
            surfaceContainerLow = surface,
            surfaceContainer = surface,
            surfaceContainerHigh = muted,
            surfaceContainerHighest = elevated,
        )
    }

    fun applyTo(base: DefaultSkinColors, palette: AmbientPalette, light: Boolean): DefaultSkinColors {
        val isAmoledDark = base.isAmoledDark
        val neutralTop = if (isAmoledDark) base.canvas else lerp(base.canvas, base.surface, 0.35f)
        val top = tone(neutralTop, palette.primary, if (light) 0.18f else 0.32f, base.secondary)
        val middle = tone(base.canvas, palette.secondary, if (light) 0.12f else 0.23f, base.secondary)
        val bottom = if (isAmoledDark) Color.Black else middle
        val surfaceWeight = if (isAmoledDark) {
            0.06f
        } else if (light) {
            0.08f
        } else {
            0.18f
        }
        val mutedWeight = if (isAmoledDark) {
            0.045f
        } else if (light) {
            0.08f
        } else {
            0.14f
        }
        val surface = tone(base.surface, palette.primary, surfaceWeight, base.secondary)
        val muted = tone(base.surfaceMuted, palette.secondary, mutedWeight, base.secondary)
        val elevated = if (isAmoledDark) {
            tone(base.surfaceElevated, palette.primary, 0.035f, base.secondary)
        } else {
            muted
        }
        val groupedSurfaceGradient = if (isAmoledDark) {
            val groupedStart = tone(DefaultAmoledPalette.SurfaceGradientStart, palette.primary, 0.045f, base.secondary)
            listOf(groupedStart, surface)
        } else {
            emptyList()
        }
        return base.copy(
            canvas = if (isAmoledDark) base.canvas else middle,
            surface = surface,
            surfaceMuted = muted,
            surfaceElevated = elevated,
            surfaceOverlay = if (isAmoledDark) elevated else muted,
            canvasGradient = listOf(top, middle, bottom),
            groupedSurfaceGradient = groupedSurfaceGradient,
        )
    }

    private fun tone(base: Color, accent: Color, fraction: Float, text: Color): Color {
        var weight = fraction * accent.alpha
        if (weight == 0f) return base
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
