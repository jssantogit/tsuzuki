package eu.kanade.presentation.theme.ambient

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazePerformanceMode
import dev.chrisbanes.haze.HazeProgressive
import dev.chrisbanes.haze.HazeSourceRetention
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.hazeSource
import eu.kanade.presentation.tsuzuki.components.DefaultSkinColors

internal val LocalProgressiveBackdrop = staticCompositionLocalOf<HazeState?> { null }
internal val LocalProgressiveNavigationInset = compositionLocalOf { 0.dp }
internal val ProgressiveNavigationFadeHeight = 40.dp
private const val NAVIGATION_FIELD_ALPHA = 0.40f

internal enum class ProgressiveBackdropRole {
    NAVIGATION,
    TOOLBAR,
    ACTION,
    MENU,
    MODAL,
}

/** Elevated chrome is made from the same neutral pigments as cards and controls. */
internal fun progressiveBackdropTint(colors: DefaultSkinColors, role: ProgressiveBackdropRole): Color {
    val roles = AmbientColorPolicy.applyTo(colors, AmbientPalette(), colors.canvas.luminance() > 0.5f)
    val alpha = when (role) {
        ProgressiveBackdropRole.NAVIGATION -> 0.82f
        ProgressiveBackdropRole.TOOLBAR -> 0.90f
        ProgressiveBackdropRole.ACTION -> 0.91f
        ProgressiveBackdropRole.MENU -> 0.92f
        ProgressiveBackdropRole.MODAL -> 0.94f
    }
    val base = when (role) {
        ProgressiveBackdropRole.NAVIGATION -> roles.canvas
        ProgressiveBackdropRole.TOOLBAR -> roles.surface.compositeOver(roles.canvas)
        ProgressiveBackdropRole.ACTION, ProgressiveBackdropRole.MENU ->
            roles.surfaceMuted.compositeOver(roles.canvas)
        ProgressiveBackdropRole.MODAL -> roles.surfaceOverlay
    }
    return base.copy(alpha = alpha)
}

/** Popup paint remains visibly translucent wherever contrast permits, including AMOLED. */
internal fun progressiveMenuMaterialTint(
    colors: DefaultSkinColors,
    role: ProgressiveBackdropRole,
    palette: AmbientPalette,
    canvasOverride: Color? = null,
): Color {
    val canvas = canvasOverride ?: if (colors.isAmoledDark) {
        colors.canvas
    } else {
        AmbientColorPolicy.applyTo(colors, palette, colors.canvas.luminance() > 0.5f)
            .canvasGradient.firstOrNull() ?: colors.canvas
    }
    val pigment = if (role == ProgressiveBackdropRole.MODAL) colors.surfaceElevated else colors.surfaceMuted
    val base = pigment.compositeOver(canvas)
    val minimumAlpha = if (role == ProgressiveBackdropRole.MODAL) 0.76f else 0.70f
    // If a bright pigment cannot satisfy contrast, reduce its contribution before
    // abandoning the work hue. Keep room for the actual blurred backdrop.
    for (weight in listOf(1f, 0.75f, 0.5f, 0.25f, 0.125f, 0f)) {
        val tone = base.copy(alpha = weight).compositeOver(colors.canvas)
        for (step in 0..10) {
            // Prefer a lighter translucent layer, adapting the pigment before
            // approaching an opaque plate. Keep the cap representable in sRGB.
            val alpha = (minimumAlpha + step * 0.025f).coerceAtMost(229f / 255f)
            val tint = tone.copy(alpha = alpha)
            val readable = listOf(Color.Black, Color.White).all { source ->
                val background = tint.compositeOver(source)
                val control = colors.surfaceMuted.compositeOver(background)
                listOf(background, control).all {
                    AmbientColorPolicy.contrast(it, colors.foreground) >= 4.5f &&
                        AmbientColorPolicy.contrast(it, colors.secondary) >= 4.5f
                }
            }
            if (readable) return tint
        }
    }
    return colors.canvas
}

/** Mask only the separate header effect layer, never the controls or their hit targets. */
internal fun Modifier.fadeChromeEdge(): Modifier = graphicsLayer {
    compositingStrategy = CompositingStrategy.Offscreen
}.drawWithCache {
    val mask = Brush.verticalGradient(0f to Color.White, 0.70f to Color.White, 1f to Color.Transparent)
    onDrawWithContent {
        drawContent()
        drawRect(mask, blendMode = BlendMode.DstIn)
    }
}

/** The full-width transition stays light; only the floating dock receives full contrast protection. */
internal fun progressiveNavigationDockTint(colors: DefaultSkinColors): Color {
    val tint = progressiveBackdropTint(colors, ProgressiveBackdropRole.NAVIGATION)
    val dockAlpha = (tint.alpha - NAVIGATION_FIELD_ALPHA) / (1f - NAVIGATION_FIELD_ALPHA)
    return tint.copy(alpha = dockAlpha.coerceIn(0f, 1f))
}

/** Artwork controls reveal the hero hue while keeping their foreground readable. */
internal fun progressiveHeroActionTint(colors: DefaultSkinColors, palette: AmbientPalette): Color {
    val accent = palette.primary
    val base = colors.surface.compositeOver(
        lerp(colors.canvas, accent.copy(alpha = 1f), 0.12f * accent.alpha),
    )
    var alpha = 0.55f
    repeat(9) {
        val tint = base.copy(alpha = alpha)
        val readable = listOf(Color.Black, Color.White).all {
            AmbientColorPolicy.contrast(tint.compositeOver(it), colors.foreground) >= 4.5f
        }
        if (readable) {
            return tint
        }
        alpha += 0.05f
    }
    return base.copy(alpha = 0.99f)
}

/** Slow start and finish avoid a visible straight band at the edge of the scroll field. */
internal fun navigationScrimFraction(position: Float): Float {
    val x = ((position - 0.15f) / 0.85f).coerceIn(0f, 1f)
    return x * x * (3f - 2f * x)
}

/** Independent paint above the blur: artwork cannot dominate the card-like navigation material. */
@Composable
internal fun Modifier.progressiveNavigationScrim(colors: DefaultSkinColors): Modifier {
    val fadeEnd = with(LocalDensity.current) { ProgressiveNavigationFadeHeight.toPx() }
    val tint = progressiveBackdropTint(colors, ProgressiveBackdropRole.NAVIGATION)
    return background(
        Brush.verticalGradient(
            *List(9) { index ->
                val position = index / 8f
                position to tint.copy(alpha = NAVIGATION_FIELD_ALPHA * navigationScrimFraction(position))
            }.toTypedArray(),
            endY = fadeEnd,
        ),
    )
}

/** Source and consumers must be separate draw subtrees. No captures in the Padrão preset. */
internal fun Modifier.progressiveBackdropSource(colors: DefaultSkinColors, state: HazeState?): Modifier =
    if (colors.isProgressive && state != null && Build.VERSION.SDK_INT >= 31) hazeSource(state) else this

/** Blur only the backdrop. Text, gestures and semantics stay in the original component. */
@Composable
internal fun Modifier.progressiveBackdrop(
    colors: DefaultSkinColors,
    state: HazeState?,
    role: ProgressiveBackdropRole,
    strength: Float = 1f,
    tintOverride: Color? = null,
    paintStrength: Float = strength,
    fadeBottom: Boolean = false,
): Modifier {
    if (!colors.isProgressive || strength <= 0f) return this
    val palette = LocalAmbientPalette.current
    val tint = tintOverride ?: if (role == ProgressiveBackdropRole.MENU || role == ProgressiveBackdropRole.MODAL) {
        remember(colors, role, palette) { progressiveMenuMaterialTint(colors, role, palette) }
    } else {
        progressiveBackdropTint(colors, role)
    }
    val intensity = strength.coerceIn(0f, 1f)
    val paintIntensity = paintStrength.coerceIn(0f, 1f)
    val navigationFadeEnd = with(LocalDensity.current) { ProgressiveNavigationFadeHeight.toPx() }
    val paint = tint.copy(alpha = tint.alpha * paintIntensity)
    val paintModifier = if (fadeBottom) {
        Modifier.background(
            Brush.verticalGradient(
                0f to paint,
                0.65f to paint,
                1f to paint.copy(alpha = 0f),
            ),
        )
    } else {
        Modifier.background(paint)
    }
    if (state == null || Build.VERSION.SDK_INT < 31) {
        // Navigation always paints its independent scrim in the root, including without Haze.
        return if (role ==
            ProgressiveBackdropRole.NAVIGATION
        ) {
            this
        } else {
            then(paintModifier)
        }
    }
    val intensityState = rememberUpdatedState(intensity)
    val hazeBackground = when {
        fadeBottom || role == ProgressiveBackdropRole.MENU || role == ProgressiveBackdropRole.MODAL ->
            tint.copy(alpha = 1f)
        else -> colors.canvas
    }
    val style = remember(hazeBackground, role, navigationFadeEnd, fadeBottom) {
        HazeBlurStyle {
            backgroundColor(hazeBackground)
            noiseFactor(0f)
            alpha(intensityState.value)
            blurRadius(
                when (role) {
                    ProgressiveBackdropRole.NAVIGATION -> 8.dp
                    ProgressiveBackdropRole.ACTION -> 10.dp
                    ProgressiveBackdropRole.TOOLBAR -> 12.dp
                    ProgressiveBackdropRole.MENU, ProgressiveBackdropRole.MODAL -> 18.dp
                },
            )
            // The same contrast paint is drawn outside the effect on every surface.
            colorEffects(listOf(HazeColorEffect.tint(Color.Transparent)))
            fallbackColorEffect(HazeColorEffect.tint(Color.Transparent))
            if (role == ProgressiveBackdropRole.NAVIGATION) {
                progressive(
                    HazeProgressive.verticalGradient(
                        startIntensity = 0f,
                        endY = navigationFadeEnd,
                        endIntensity = 1f,
                    ),
                )
            } else if (fadeBottom) {
                progressive(HazeProgressive.verticalGradient(startIntensity = 1f, endIntensity = 0f))
            }
        }
    }
    return hazeBlur(
        input = HazeInput.Sources(state = state, retention = HazeSourceRetention.ClearWhenUnavailable),
        style = style,
        performanceMode = HazePerformanceMode.Balanced,
    ).then(
        if (role == ProgressiveBackdropRole.NAVIGATION) {
            Modifier
        } else {
            paintModifier
        },
    )
}
