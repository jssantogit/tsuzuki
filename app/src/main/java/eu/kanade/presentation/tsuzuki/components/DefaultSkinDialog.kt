package eu.kanade.presentation.tsuzuki.components

import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** Shared modal surface; callers own validation, actions and dismissal policy. */
@Composable
internal fun DefaultSkinDialog(
    title: String,
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    text: (@Composable () -> Unit)? = null,
) {
    val colors = defaultSkinColors()
    AlertDialog(
        onDismissRequest = onDismissRequest,
        confirmButton = confirmButton,
        modifier = modifier,
        dismissButton = dismissButton,
        title = { DefaultSkinSheetHeader(title) },
        text = text,
        shape = DefaultSkinShape.Card,
        containerColor = colors.surface,
        titleContentColor = colors.foreground,
        textContentColor = colors.secondary,
    )
}
