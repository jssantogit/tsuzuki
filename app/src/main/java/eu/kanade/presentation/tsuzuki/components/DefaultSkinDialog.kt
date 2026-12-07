package eu.kanade.presentation.tsuzuki.components

import android.os.Build
import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.theme.ambient.LocalAmbientPalette
import eu.kanade.presentation.theme.ambient.LocalProgressiveBackdrop
import eu.kanade.presentation.theme.ambient.ProgressiveBackdropRole
import eu.kanade.presentation.theme.ambient.progressiveMenuMaterialTint

/** Shared modal surface; callers own validation, actions and dismissal policy. */
@Composable
internal fun DefaultSkinDialog(
    title: String,
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
    titleActions: @Composable RowScope.() -> Unit = {},
    bodyForeground: Boolean = false,
) {
    val colors = defaultSkinColors()
    val backdrop = LocalProgressiveBackdrop.current
    val palette = LocalAmbientPalette.current
    val useBlur = colors.isProgressive && backdrop != null && Build.VERSION.SDK_INT >= 31
    val material = remember(colors, palette) {
        if (colors.isProgressive) {
            progressiveMenuMaterialTint(colors, ProgressiveBackdropRole.MODAL, palette)
        } else {
            colors.surface
        }
    }
    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = confirmButton,
        modifier = if (useBlur) {
            modifier.defaultSkinFloatingMaterial(
                colors,
                DefaultSkinShape.Card,
                ProgressiveBackdropRole.MODAL,
                tintOverride = material,
            )
        } else {
            modifier
        },
        dismissButton = dismissButton,
        title = { DefaultSkinSheetHeader(title, actions = titleActions) },
        text = text,
        shape = DefaultSkinShape.Card,
        containerColor = if (useBlur) {
            Color.Transparent
        } else {
            material
        },
        titleContentColor = colors.foreground,
        textContentColor = if (bodyForeground) colors.foreground else colors.secondary,
        tonalElevation = 0.dp,
    )
}
