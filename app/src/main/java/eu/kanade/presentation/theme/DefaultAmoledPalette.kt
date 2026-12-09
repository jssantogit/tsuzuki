package eu.kanade.presentation.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color

/** Shared dark AMOLED roles for the Default Skin across its owned visual presets. */
internal object DefaultAmoledPalette {
    val Canvas = Color.Black
    val Surface = Color(0xFF101112)
    val SurfaceMuted = Color(0xFF1C1D1F)
    val SurfaceElevated = Color(0xFF242527)
    val Outline = Color(0xFF252628)
    val Foreground = Color(0xFFF5F5F5)
    val Secondary = Color(0xFFADB2B6)
    val SurfaceGradientStart = Color(0xFF191A1C)

    fun applyTo(scheme: ColorScheme): ColorScheme = scheme.copy(
        background = Canvas,
        onBackground = Foreground,
        surface = Canvas,
        onSurface = Foreground,
        surfaceDim = Canvas,
        surfaceBright = SurfaceElevated,
        surfaceVariant = Surface,
        onSurfaceVariant = Secondary,
        surfaceContainerLowest = Canvas,
        surfaceContainerLow = Surface,
        surfaceContainer = Surface,
        surfaceContainerHigh = SurfaceMuted,
        surfaceContainerHighest = SurfaceElevated,
        outlineVariant = Outline,
    )
}
