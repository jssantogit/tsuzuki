package eu.kanade.presentation.more.settings.screen.debug

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.more.settings.components.SettingsPageHeader
import eu.kanade.presentation.tsuzuki.components.DefaultSkinToolbarAction
import eu.kanade.presentation.tsuzuki.components.defaultSkinColors
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.data.backup.models.Backup
import eu.kanade.tachiyomi.util.system.copyToClipboard
import kotlinx.serialization.protobuf.schema.ProtoBufSchemaGenerator
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.ContentCopy
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource

class BackupSchemaScreen : Screen() {

    companion object {
        const val TITLE = "Backup file schema"
    }

    @Composable
    override fun Content() {
        val context = LocalContext.current
        val navigator = LocalNavigator.currentOrThrow

        val schema = remember { ProtoBufSchemaGenerator.generateSchemaText(Backup.serializer().descriptor) }

        val colors = defaultSkinColors()
        Scaffold(
            topBar = {
                SettingsPageHeader(
                    title = TITLE,
                    modifier = Modifier.statusBarsPadding(),
                    navigateUp = navigator::pop,
                    actions = {
                        DefaultSkinToolbarAction(
                            onClick = { context.copyToClipboard(TITLE, schema) },
                        ) {
                            Icon(
                                imageVector = MaterialSymbols.Rounded.ContentCopy,
                                contentDescription = stringResource(MR.strings.action_copy_to_clipboard),
                            )
                        }
                    },
                )
            },
            containerColor = colors.canvas,
            contentColor = colors.foreground,
        ) { contentPadding ->
            Text(
                text = schema,
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(contentPadding)
                    .padding(16.dp)
                    .horizontalScroll(rememberScrollState()),
                softWrap = false,
                fontFamily = FontFamily.Monospace,
            )
        }
    }
}
