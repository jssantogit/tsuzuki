package eu.kanade.presentation.theme.ambient

import androidx.compose.foundation.background
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import eu.kanade.domain.ui.model.AppTheme
import eu.kanade.presentation.theme.LocalVisualPreset
import eu.kanade.presentation.tsuzuki.components.DefaultSkinColors
import eu.kanade.presentation.tsuzuki.components.defaultSkinCanvas
import eu.kanade.presentation.tsuzuki.components.defaultSkinColors

internal data class AmbientPalette(
    val primary: Color = Color.Transparent,
    val secondary: Color = Color.Transparent,
)

/** Only paint roles may vary. Text, accents, geometry, and interaction remain shared. */
internal object AmbientColorPolicy {
    /** Material pigments never inherit the artwork hue. They are painted over the shared backdrop. */
    fun applyTo(base: DefaultSkinColors, palette: AmbientPalette, light: Boolean): DefaultSkinColors {
        val pigment = if (light) Color.Black else Color.White
        val isAmoledDark = base.isAmoledDark
        val surface = pigment.copy(alpha = if (light) 0.045f else 0.06f)
        val muted = pigment.copy(alpha = if (light) 0.08f else 0.10f)
        val elevated = pigment.copy(alpha = if (light) 0.12f else 0.14f)
        val nestedMaterial = muted.compositeOver(surface)
        val hasArtwork = palette.primary.alpha > 0f || palette.secondary.alpha > 0f
        val harmonized = lerp(palette.secondary, palette.primary, 0.28f)
        val topWeight = when {
            light -> 0.13f
            isAmoledDark -> 0.18f
            else -> 0.22f
        }
        val middleWeight = when {
            light -> 0.09f
            isAmoledDark -> 0.12f
            else -> 0.16f
        }
        val fields = if (hasArtwork) {
            listOf(
                tone(base.canvas, palette.primary, topWeight, base.secondary, nestedMaterial),
                tone(base.canvas, harmonized, middleWeight, base.secondary, nestedMaterial),
                base.canvas,
            )
        } else {
            emptyList()
        }
        return base.copy(
            surface = surface,
            surfaceMuted = muted,
            surfaceElevated = elevated,
            // A separate-window popup cannot rely on the in-window backdrop.
            surfaceOverlay = elevated.compositeOver(base.canvas),
            canvasGradient = fields,
            groupedSurfaceGradient = emptyList(),
            isProgressive = true,
        )
    }

    /** Opaque reference colors for Material components that require an opaque container. */
    fun applyToMaterial(base: ColorScheme, roles: DefaultSkinColors): ColorScheme {
        val surface = roles.surface.compositeOver(roles.canvas)
        val muted = roles.surfaceMuted.compositeOver(roles.canvas)
        val elevated = roles.surfaceElevated.compositeOver(roles.canvas)
        return base.copy(
            background = roles.canvas,
            surface = roles.canvas,
            surfaceBright = elevated,
            surfaceDim = roles.canvas,
            surfaceVariant = surface,
            surfaceContainerLowest = roles.canvas,
            surfaceContainerLow = surface,
            surfaceContainer = surface,
            surfaceContainerHigh = muted,
            surfaceContainerHighest = elevated,
        )
    }

    private fun tone(base: Color, accent: Color, fraction: Float, text: Color, material: Color): Color {
        var weight = fraction * accent.alpha
        if (weight == 0f) return base
        repeat(8) {
            val candidate = lerp(base, accent.copy(alpha = 1f), weight)
            if (contrast(material.compositeOver(candidate), text) >= 4.5f) return candidate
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

/** Preview uses the same renderer, with a fixed illustrative palette instead of artwork. */
@Composable
internal fun Modifier.ambientPresetPreview(base: Color): Modifier =
    if (LocalVisualPreset.current == AppTheme.PROGRESSIVE_BLUR) {
        val neutral = defaultSkinColors()
        val palette = AmbientPalette(Color(0xFF6C429E), Color(0xFF296D94))
        defaultSkinCanvas(
            AmbientColorPolicy.applyTo(neutral, palette, light = neutral.canvas.luminance() > 0.5f)
                .copy(atmosphereHosted = false),
        )
    } else {
        background(base)
    }
