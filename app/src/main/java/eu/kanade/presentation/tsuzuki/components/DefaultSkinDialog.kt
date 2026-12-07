package eu.kanade.presentation.tsuzuki.components

import androidx.compose.foundation.layout.RowScope
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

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
    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = confirmButton,
        modifier = modifier,
        dismissButton = dismissButton,
        title = { DefaultSkinSheetHeader(title, actions = titleActions) },
        text = text,
        shape = DefaultSkinShape.Card,
        containerColor = if (colors.isProgressive) colors.surfaceOverlay else colors.surface,
        titleContentColor = colors.foreground,
        textContentColor = if (bodyForeground) colors.foreground else colors.secondary,
        tonalElevation = 0.dp,
    )
}
