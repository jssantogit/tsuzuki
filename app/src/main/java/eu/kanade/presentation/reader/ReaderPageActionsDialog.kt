package eu.kanade.presentation.reader

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.tsuzuki.components.DefaultSkinAdaptiveSheet
import eu.kanade.presentation.tsuzuki.components.DefaultSkinDialog
import eu.kanade.presentation.tsuzuki.components.DefaultSkinListIconAction
import eu.kanade.presentation.tsuzuki.components.DefaultSkinListSurface
import eu.kanade.presentation.tsuzuki.components.DefaultSkinPrimaryButton
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSecondaryButton
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.ContentCopy
import mihon.icons.materialsymbols.rounded.Photo
import mihon.icons.materialsymbols.rounded.Save
import mihon.icons.materialsymbols.rounded.Share
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun ReaderPageActionsDialog(
    onDismissRequest: () -> Unit,
    onSetAsCover: () -> Unit,
    onShare: (Boolean) -> Unit,
    onSave: () -> Unit,
) {
    var showSetCoverDialog by remember { mutableStateOf(false) }

    DefaultSkinAdaptiveSheet(onDismissRequest = onDismissRequest) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 16.dp),
        ) {
            DefaultSkinListSurface {
                DefaultSkinListIconAction(
                    title = stringResource(MR.strings.set_as_cover),
                    icon = MaterialSymbols.Rounded.Photo,
                    showDivider = true,
                    onClick = { showSetCoverDialog = true },
                )
                DefaultSkinListIconAction(
                    title = stringResource(MR.strings.action_copy_to_clipboard),
                    icon = MaterialSymbols.Rounded.ContentCopy,
                    showDivider = true,
                    onClick = {
                        onShare(true)
                        onDismissRequest()
                    },
                )
                DefaultSkinListIconAction(
                    title = stringResource(MR.strings.action_share),
                    icon = MaterialSymbols.Rounded.Share,
                    showDivider = true,
                    onClick = {
                        onShare(false)
                        onDismissRequest()
                    },
                )
                DefaultSkinListIconAction(
                    title = stringResource(MR.strings.action_save),
                    icon = MaterialSymbols.Rounded.Save,
                    onClick = {
                        onSave()
                        onDismissRequest()
                    },
                )
            }
        }
    }

    if (showSetCoverDialog) {
        SetCoverDialog(
            onConfirm = {
                onSetAsCover()
                showSetCoverDialog = false
            },
            onDismiss = { showSetCoverDialog = false },
        )
    }
}

@Composable
private fun SetCoverDialog(
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    DefaultSkinDialog(
        title = stringResource(MR.strings.confirm_set_image_as_cover),
        confirmButton = {
            DefaultSkinPrimaryButton(
                text = stringResource(MR.strings.action_ok),
                onClick = onConfirm,
            )
        },
        dismissButton = {
            DefaultSkinSecondaryButton(
                text = stringResource(MR.strings.action_cancel),
                onClick = onDismiss,
            )
        },
        onDismissRequest = onDismiss,
    )
}
