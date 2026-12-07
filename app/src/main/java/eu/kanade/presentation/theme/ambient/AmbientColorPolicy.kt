package eu.kanade.presentation.theme.ambient

import androidx.compose.foundation.background
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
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
        val hasArtwork = palette.primary.alpha > 0f || palette.secondary.alpha > 0f
        val harmonized = lerp(palette.secondary, palette.primary, 0.28f)
        val topWeight = when {
            light -> 0.17f
            isAmoledDark -> 0.18f
            else -> 0.34f
        }
        val middleWeight = when {
            light -> 0.12f
            isAmoledDark -> 0.12f
            else -> 0.26f
        }
        val fields = if (hasArtwork) {
            listOf(
                tone(base, palette.primary, topWeight, surface, muted),
                tone(base, harmonized, middleWeight, surface, muted),
                base.canvas,
            )
        } else {
            emptyList()
        }
        return base.copy(
            surface = surface,
            surfaceMuted = muted,
            surfaceElevated = elevated,
            // Elevated reference uses the same pigment family, including separate-window fallbacks.
            surfaceOverlay = elevated.compositeOver(base.canvas),
            canvasGradient = fields,
            groupedSurfaceGradient = emptyList(),
            isProgressive = true,
        )
    }

    /** Work details keep a cover-derived atmosphere throughout the viewport, not just the Hero. */
    fun detailsCanvasStops(base: DefaultSkinColors, palette: AmbientPalette): List<Color> {
        if (palette.primary.alpha == 0f && palette.secondary.alpha == 0f) return emptyList()
        val light = base.canvas.luminance() > 0.5f
        val roles = applyTo(base, AmbientPalette(), light)
        val primary = if (palette.primary.alpha > 0f) palette.primary else palette.secondary
        val secondary = if (palette.secondary.alpha > 0f) palette.secondary else primary
        val harmonized = lerp(primary, secondary, 0.25f)
        val weights = when {
            light -> listOf(0.65f, 0.52f, 0.32f)
            base.isAmoledDark -> listOf(0.62f, 0.42f, 0f)
            else -> listOf(0.80f, 0.66f, 0.40f)
        }
        return listOf(
            detailTone(roles, primary, weights[0]),
            detailTone(roles, harmonized, weights[1]),
            detailTone(roles, harmonized, weights[2]),
        )
    }

    /** AMOLED atmosphere travels with the hero rather than restarting in the viewport. */
    fun detailsAtmosphereFraction(firstIndex: Int, scrollOffset: Int, heroHeight: Int, full: Boolean): Float =
        when {
            full || firstIndex > 0 -> 1f
            heroHeight <= 0 -> 0f
            else -> (scrollOffset.toFloat() / heroHeight).coerceIn(0f, 1f)
        }

    fun detailsAtmosphereColor(base: DefaultSkinColors, palette: AmbientPalette, fraction: Float): Color =
        detailsAtmosphereColor(base.canvas, detailsCanvasStops(base, palette), fraction)

    /** Reuse contrast-checked stops during scroll; only interpolate the current position. */
    fun detailsAtmosphereColor(canvas: Color, stops: List<Color>, fraction: Float): Color {
        if (stops.isEmpty()) return canvas
        val position = fraction.coerceIn(0f, 1f)
        if (position == 0f) return stops.first()
        if (position == 1f) return stops.last()
        return if (position <= 0.52f) {
            lerp(stops[0], stops[1], position / 0.52f)
        } else {
            lerp(stops[1], stops[2], (position - 0.52f) / 0.48f)
        }
    }

    /** The scrolled header follows the same work color as the underlying atmosphere. */
    fun detailsToolbarTint(base: DefaultSkinColors, palette: AmbientPalette, fraction: Float = 0f): Color =
        detailsAtmosphereColor(base, palette, fraction).copy(alpha = 0.88f)

    private fun detailTone(roles: DefaultSkinColors, accent: Color, fraction: Float): Color {
        if (fraction <= 0f || accent.alpha <= 0f) return roles.canvas
        var lower = 0f
        var upper = fraction * accent.alpha
        val opaqueAccent = accent.copy(alpha = 1f)
        repeat(12) {
            val weight = (lower + upper) / 2f
            val candidate = lerp(roles.canvas, opaqueAccent, weight)
            val surface = roles.surface.compositeOver(candidate)
            val muted = roles.surfaceMuted.compositeOver(candidate)
            val nested = roles.surfaceMuted.compositeOver(surface)
            val safe = listOf(candidate, surface, muted, nested).all { background ->
                contrast(background, roles.foreground) >= 4.5f &&
                    contrast(background, roles.secondary) >= 4.5f
            }
            if (safe) lower = weight else upper = weight
        }
        return lerp(roles.canvas, opaqueAccent, lower)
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

    private fun tone(base: DefaultSkinColors, accent: Color, fraction: Float, surface: Color, muted: Color): Color {
        var weight = fraction * accent.alpha
        if (weight == 0f) return base.canvas
        repeat(8) {
            val candidate = lerp(base.canvas, accent.copy(alpha = 1f), weight)
            val card = surface.compositeOver(candidate)
            val backgrounds = listOf(candidate, card, muted.compositeOver(candidate), muted.compositeOver(card))
            val readable = backgrounds.all {
                contrast(it, base.foreground) >= 4.5f && contrast(it, base.secondary) >= 4.5f
            }
            if (readable) {
                return candidate
            }
            weight *= 0.5f
        }
        return base.canvas
    }

    internal fun contrast(first: Color, second: Color): Float {
        val a = first.luminance()
        val b = second.luminance()
        return (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
    }
}

/** One stable viewport field for the work, including its chapter and editorial modes. */
@Composable
internal fun Modifier.progressiveDetailsCanvas(
    colors: DefaultSkinColors,
    heroAnchored: Boolean = false,
): Modifier {
    if (colors.isAmoledDark && !heroAnchored) return background(colors.canvas)
    val palette = LocalAmbientPalette.current
    val stops = remember(colors, palette) { AmbientColorPolicy.detailsCanvasStops(colors, palette) }
    return if (stops.isEmpty()) {
        background(colors.canvas)
    } else {
        background(
            Brush.verticalGradient(
                0f to stops[0],
                0.52f to stops[1],
                1f to stops[2],
            ),
        )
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
