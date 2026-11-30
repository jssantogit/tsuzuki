package eu.kanade.presentation.more.settings.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.presentation.tsuzuki.components.DefaultSkinDialog
import eu.kanade.presentation.tsuzuki.components.DefaultSkinPrimaryButton
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSecondaryButton
import eu.kanade.presentation.tsuzuki.components.defaultSkinColors
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import mihon.app.di.appGraph
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

object SettingsTsuzukiLogsScreen : SearchableSettings {

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = MR.strings.tsuzuki_logs_title

    @Composable
    override fun getPreferences(): List<Preference> {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val graph = remember { context.appGraph }
        val captureSession = remember { graph.diagnosticCaptureSession }
        val crashLogUtil = remember { graph.crashLogUtil }

        var captureActive by remember {
            mutableStateOf(captureSession.current() != null)
        }
        var showClearConfirmation by remember { mutableStateOf(false) }

        LaunchedEffect(captureActive) {
            if (captureActive) {
                while (captureSession.current() != null) {
                    delay(1_000)
                }
                captureActive = false
            }
        }

        if (showClearConfirmation) {
            DefaultSkinDialog(
                onDismissRequest = { showClearConfirmation = false },
                title = stringResource(MR.strings.tsuzuki_logs_clear_confirm_title),
                text = { Text(stringResource(MR.strings.tsuzuki_logs_clear_confirm_message)) },
                dismissButton = {
                    DefaultSkinSecondaryButton(
                        text = stringResource(MR.strings.action_cancel),
                        onClick = { showClearConfirmation = false },
                    )
                },
                confirmButton = {
                    DefaultSkinPrimaryButton(
                        text = stringResource(MR.strings.tsuzuki_action_clear),
                        onClick = {
                            showClearConfirmation = false
                            scope.launch {
                                val cleared = crashLogUtil.clearLogs()
                                captureActive = false
                                context.toast(
                                    if (cleared) {
                                        MR.strings.tsuzuki_logs_cleared
                                    } else {
                                        MR.strings.tsuzuki_logs_clear_failed
                                    },
                                )
                            }
                        },
                    )
                },
            )
        }

        return listOf(
            Preference.PreferenceItem.CustomPreference(
                title = stringResource(MR.strings.tsuzuki_logs_title),
                content = {
                    val colors = defaultSkinColors()
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = stringResource(
                                if (captureActive) {
                                    MR.strings.tsuzuki_logs_status_recording
                                } else {
                                    MR.strings.tsuzuki_logs_status_stopped
                                },
                            ),
                            color = colors.secondary,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        DefaultSkinPrimaryButton(
                            text = stringResource(
                                if (captureActive) MR.strings.tsuzuki_logs_stop else MR.strings.tsuzuki_logs_start,
                            ),
                            modifier = Modifier.fillMaxWidth(),
                            onClick = {
                                if (captureActive) {
                                    captureSession.stop()
                                    captureActive = false
                                    context.toast(MR.strings.tsuzuki_logs_stopped)
                                } else {
                                    captureSession.start()
                                    captureActive = true
                                    context.toast(MR.strings.tsuzuki_logs_started)
                                }
                            },
                        )
                        Text(
                            text = stringResource(MR.strings.tsuzuki_logs_start_summary),
                            color = colors.secondary,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        DefaultSkinSecondaryButton(
                            text = stringResource(MR.strings.tsuzuki_logs_clear),
                            modifier = Modifier.fillMaxWidth(),
                            onClick = { showClearConfirmation = true },
                        )
                        DefaultSkinSecondaryButton(
                            text = stringResource(MR.strings.tsuzuki_logs_share),
                            modifier = Modifier.fillMaxWidth(),
                            onClick = { scope.launch { crashLogUtil.dumpLogs() } },
                        )
                        Text(
                            text = stringResource(MR.strings.tsuzuki_logs_share_privacy),
                            color = colors.secondary,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                },
            ),
        )
    }
}
