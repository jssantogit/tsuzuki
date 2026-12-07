package eu.kanade.presentation.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import eu.kanade.domain.ui.model.AppTheme
import eu.kanade.presentation.theme.ambient.AmbientColorPolicy
import eu.kanade.presentation.theme.ambient.AmbientPalette
import eu.kanade.presentation.theme.colorscheme.TachiyomiColorScheme
import eu.kanade.presentation.tsuzuki.components.defaultSkinPalette
import mihon.app.di.appGraph
import tachiyomi.presentation.core.util.collectAsState

internal val LocalVisualPreset = staticCompositionLocalOf<AppTheme?> { null }
internal val LocalVisualAmoled = staticCompositionLocalOf<Boolean?> { null }

internal val LocalWorkCardShape = staticCompositionLocalOf<Shape> {
    RoundedCornerShape(12.dp)
}

@Composable
fun TachiyomiTheme(
    appTheme: AppTheme? = null,
    amoled: Boolean? = null,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val uiPreferences = remember { context.appGraph.uiPreferences }
    val workCardCornerRadius by uiPreferences.workCardCornerRadius.collectAsState()
    BaseTachiyomiTheme(
        appTheme = appTheme ?: uiPreferences.appTheme.get(),
        isAmoled = amoled ?: uiPreferences.themeDarkAmoled.get(),
        workCardCornerRadius = workCardCornerRadius,
        content = content,
    )
}

@Composable
fun TachiyomiPreviewTheme(
    appTheme: AppTheme = AppTheme.DEFAULT,
    isAmoled: Boolean = false,
    content: @Composable () -> Unit,
) = BaseTachiyomiTheme(appTheme = appTheme, isAmoled = isAmoled, content = content)

@Composable
private fun BaseTachiyomiTheme(
    appTheme: AppTheme,
    isAmoled: Boolean,
    workCardCornerRadius: Int = 12,
    content: @Composable () -> Unit,
) {
    val isDark = isSystemInDarkTheme()
    val preset = appTheme.supported()
    CompositionLocalProvider(
        LocalWorkCardShape provides RoundedCornerShape(workCardCornerRadius.dp),
        LocalVisualPreset provides preset,
        LocalVisualAmoled provides isAmoled,
    ) {
        MaterialExpressiveTheme(
            colorScheme = remember(isDark, isAmoled, preset) {
                val scheme = getThemeColorScheme(isDark = isDark, isAmoled = isAmoled)
                if (preset == AppTheme.PROGRESSIVE_BLUR) {
                    val base = defaultSkinPalette(!isDark, preset, scheme, isAmoled)
                    val roles = AmbientColorPolicy.applyTo(base, AmbientPalette(), light = !isDark)
                    AmbientColorPolicy.applyToMaterial(scheme, roles)
                } else {
                    scheme
                }
            },
            content = content,
        )
    }
}

private fun getThemeColorScheme(
    isDark: Boolean,
    isAmoled: Boolean,
): ColorScheme {
    val scheme = TachiyomiColorScheme.getColorScheme(isDark = isDark)
    return if (isDark && isAmoled) DefaultAmoledPalette.applyTo(scheme) else scheme
}
