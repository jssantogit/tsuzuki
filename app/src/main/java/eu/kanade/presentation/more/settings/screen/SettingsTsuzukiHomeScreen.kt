package eu.kanade.presentation.more.settings.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.tsuzuki.collections.CollectionsScreen
import eu.kanade.presentation.tsuzuki.components.DefaultSkinDialog
import eu.kanade.presentation.tsuzuki.components.DefaultSkinPrimaryButton
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSecondaryButton
import eu.kanade.presentation.tsuzuki.components.DefaultSkinTextField
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.ui.tsuzuki.collections.CollectionBrowseScreen
import eu.kanade.tachiyomi.ui.tsuzuki.collections.CollectionsScreenModel
import eu.kanade.tachiyomi.ui.tsuzuki.collections.CollectionsScreenState
import eu.kanade.tachiyomi.ui.tsuzuki.collections.CollectionsTransferState
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

object SettingsTsuzukiHomeScreen : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val screenModel = metroViewModel<CollectionsScreenModel>()
        val state by screenModel.state.collectAsStateWithLifecycle()
        var importing by remember { mutableStateOf(false) }
        var importJson by remember { mutableStateOf("") }

        CollectionsScreen(
            state = state,
            navigateUp = { navigator.pop() },
            onAction = screenModel::dispatch,
            onImportRequest = {
                importJson = ""
                importing = true
            },
            onExportRequest = screenModel::prepareExport,
            onDismissTransferState = screenModel::clearTransferState,
            onOpenCollection = { navigator.push(CollectionBrowseScreen(it)) },
        )

        if (importing) {
            DefaultSkinDialog(
                onDismissRequest = { importing = false },
                title = stringResource(MR.strings.tsuzuki_collections_import_title),
                confirmButton = {
                    DefaultSkinPrimaryButton(
                        text = stringResource(MR.strings.tsuzuki_collections_import),
                        enabled = importJson.isNotBlank(),
                        onClick = {
                            screenModel.importJson(importJson)
                            importing = false
                        },
                    )
                },
                dismissButton = {
                    DefaultSkinSecondaryButton(
                        text = stringResource(MR.strings.action_cancel),
                        onClick = { importing = false },
                    )
                },
                text = {
                    Column(
                        modifier = Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                    ) {
                        DefaultSkinTextField(
                            modifier = Modifier.fillMaxWidth(),
                            value = importJson,
                            onValueChange = { importJson = it },
                            label = stringResource(MR.strings.tsuzuki_collections_json),
                            singleLine = false,
                            minLines = 8,
                        )
                    }
                },
            )
        }

        val ready = state as? CollectionsScreenState.Ready
        val export = ready?.transferState as? CollectionsTransferState.ExportReady
        if (export != null) {
            DefaultSkinDialog(
                onDismissRequest = screenModel::clearTransferState,
                confirmButton = {
                    DefaultSkinPrimaryButton(
                        text = stringResource(MR.strings.action_close),
                        onClick = screenModel::clearTransferState,
                    )
                },
                title = stringResource(MR.strings.tsuzuki_collections_export_title),
                text = {
                    Column(
                        modifier = Modifier.heightIn(max = 320.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(stringResource(MR.strings.tsuzuki_collections_export_description))
                        SelectionContainer {
                            Text(export.json)
                        }
                    }
                },
            )
        }
    }
}
