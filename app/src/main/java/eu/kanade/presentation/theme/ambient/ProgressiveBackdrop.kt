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
internal val ProgressiveNavigationFadeHeight = 64.dp

internal enum class ProgressiveBackdropRole {
    NAVIGATION,
    TOOLBAR,
    ACTION,
    MENU,
    MODAL,
}

/** A neutral scrim protects foreground contrast even over bright artwork. */
internal fun progressiveBackdropTint(colors: DefaultSkinColors, role: ProgressiveBackdropRole): Color {
    val light = colors.canvas.luminance() > 0.5f
    val alpha = when (role) {
        ProgressiveBackdropRole.NAVIGATION -> 0.82f
        ProgressiveBackdropRole.TOOLBAR -> if (light) 0.86f else 0.82f
        ProgressiveBackdropRole.ACTION -> if (light) 0.86f else 0.82f
        ProgressiveBackdropRole.MENU -> if (light) 0.88f else 0.84f
        ProgressiveBackdropRole.MODAL -> if (light) 0.90f else 0.88f
    }
    val base = if (role == ProgressiveBackdropRole.NAVIGATION) {
        colors.canvas
    } else if (light) {
        Color.White
    } else {
        Color(0xFF141618)
    }
    return base.copy(alpha = alpha)
}

/** Independent paint above the blur: artwork cannot dominate the card-like navigation material. */
@Composable
internal fun Modifier.progressiveNavigationScrim(colors: DefaultSkinColors): Modifier {
    val fadeEnd = with(LocalDensity.current) { ProgressiveNavigationFadeHeight.toPx() }
    val tint = progressiveBackdropTint(colors, ProgressiveBackdropRole.NAVIGATION)
    return background(Brush.verticalGradient(0f to tint.copy(alpha = 0f), 1f to tint, endY = fadeEnd))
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
                    ProgressiveBackdropRole.ACTION -> 16.dp
                    ProgressiveBackdropRole.NAVIGATION -> 8.dp
                    ProgressiveBackdropRole.MENU, ProgressiveBackdropRole.MODAL -> 12.dp
                    else -> 24.dp
                },
            )
            val effectTint = if (role == ProgressiveBackdropRole.NAVIGATION) Color.Transparent else tint
            colorEffects(listOf(HazeColorEffect.tint(effectTint)))
            fallbackColorEffect(HazeColorEffect.tint(effectTint))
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
    )
}
