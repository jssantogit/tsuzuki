package eu.kanade.presentation.theme.ambient

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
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
                position to tint.copy(alpha = tint.alpha * navigationScrimFraction(position))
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
): Modifier {
    if (!colors.isProgressive || strength <= 0f) return this
    val tint = progressiveBackdropTint(colors, role)
    val intensity = strength.coerceIn(0f, 1f)
    val navigationFadeEnd = with(LocalDensity.current) { ProgressiveNavigationFadeHeight.toPx() }
    if (state == null || Build.VERSION.SDK_INT < 31) {
        // Navigation always paints its independent scrim in the root, including without Haze.
        return if (role ==
            ProgressiveBackdropRole.NAVIGATION
        ) {
            this
        } else {
            background(tint.copy(alpha = tint.alpha * intensity))
        }
    }
    val intensityState = rememberUpdatedState(intensity)
    val style = remember(colors.canvas, tint, role, navigationFadeEnd) {
        HazeBlurStyle {
            backgroundColor(colors.canvas)
            noiseFactor(0f)
            alpha(intensityState.value)
            blurRadius(
                when (role) {
                    ProgressiveBackdropRole.NAVIGATION -> 8.dp
                    ProgressiveBackdropRole.ACTION -> 10.dp
                    ProgressiveBackdropRole.TOOLBAR -> 12.dp
                    ProgressiveBackdropRole.MENU, ProgressiveBackdropRole.MODAL -> 12.dp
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
            Modifier.background(tint.copy(alpha = tint.alpha * intensity))
        },
    )
}
