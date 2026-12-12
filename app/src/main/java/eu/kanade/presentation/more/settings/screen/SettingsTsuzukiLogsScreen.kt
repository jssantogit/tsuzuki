package eu.kanade.presentation.more.settings.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.presentation.tsuzuki.components.DefaultSkinDialog
import eu.kanade.presentation.tsuzuki.components.DefaultSkinPrimaryButton
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSecondaryButton
import eu.kanade.presentation.tsuzuki.components.DefaultSkinTextField
import eu.kanade.presentation.tsuzuki.components.defaultSkinColors
import eu.kanade.tachiyomi.data.tsuzuki.diagnostics.SmokeArchiveStatus
import eu.kanade.tachiyomi.data.tsuzuki.diagnostics.SmokeOutcome
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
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
        val smokeRunner = remember { graph.mangaAllSmokeRunner }
        val smokeState by smokeRunner.state.collectAsState()
        var corpus by rememberSaveable { mutableStateOf("") }
        var checkPageLists by rememberSaveable { mutableStateOf(false) }
        var testJob by remember { mutableStateOf<Job?>(null) }
        var recovering by remember { mutableStateOf(true) }
        var manualOperation by remember { mutableStateOf(false) }
        val busy = smokeState.running || smokeState.exporting || recovering ||
            testJob?.isActive == true || manualOperation

        var captureActive by remember {
            mutableStateOf(captureSession.current() != null)
        }
        var showClearConfirmation by remember { mutableStateOf(false) }

        LaunchedEffect(Unit) {
            while (true) {
                captureActive = captureSession.current() != null
                delay(1_000)
            }
        }
        LaunchedEffect(Unit) {
            try {
                smokeRunner.recoverLatest()
            } finally {
                recovering = false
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
                                manualOperation = true
                                try {
                                    val cleared = crashLogUtil.clearLogs()
                                    smokeRunner.resetAfterClear()
                                    captureActive = false
                                    context.toast(
                                        if (cleared) {
                                            MR.strings.tsuzuki_logs_cleared
                                        } else {
                                            MR.strings.tsuzuki_logs_clear_failed
                                        },
                                    )
                                } finally {
                                    manualOperation = false
                                }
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
                            enabled = !busy,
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
                            enabled = !busy,
                            onClick = { showClearConfirmation = true },
                        )
                        DefaultSkinSecondaryButton(
                            text = stringResource(MR.strings.tsuzuki_logs_share),
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !busy,
                            onClick = {
                                scope.launch {
                                    manualOperation = true
                                    try {
                                        crashLogUtil.dumpLogs()
                                    } finally {
                                        manualOperation = false
                                    }
                                }
                            },
                        )
                        Text(
                            text = stringResource(MR.strings.tsuzuki_logs_share_privacy),
                            color = colors.secondary,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                },
            ),
            Preference.PreferenceItem.CustomPreference(
                title = stringResource(MR.strings.tsuzuki_smoke_title),
                content = {
                    val colors = defaultSkinColors()
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Text(
                            text = stringResource(MR.strings.tsuzuki_smoke_title),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = stringResource(MR.strings.tsuzuki_smoke_summary),
                            color = colors.secondary,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (!busy) {
                            DefaultSkinTextField(
                                value = corpus,
                                onValueChange = { corpus = it.take(8_192) },
                                label = stringResource(MR.strings.tsuzuki_smoke_corpus),
                                singleLine = false,
                                minLines = 3,
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Checkbox(
                                checked = checkPageLists,
                                onCheckedChange = { checkPageLists = it },
                                enabled = !busy,
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(stringResource(MR.strings.tsuzuki_smoke_page_lists))
                                Text(
                                    stringResource(MR.strings.tsuzuki_smoke_page_lists_summary),
                                    color = colors.secondary,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                        if (smokeState.running) {
                            DefaultSkinSecondaryButton(
                                text = stringResource(MR.strings.action_cancel),
                                modifier = Modifier.fillMaxWidth(),
                                enabled = testJob?.isActive == true,
                                onClick = { testJob?.cancel() },
                            )
                        } else {
                            DefaultSkinPrimaryButton(
                                text = stringResource(MR.strings.tsuzuki_smoke_start),
                                modifier = Modifier.fillMaxWidth(),
                                enabled = !busy && corpus.isNotBlank(),
                                onClick = {
                                    if (runCatching { smokeRunner.validate(corpus) }.isFailure) {
                                        context.toast(MR.strings.tsuzuki_smoke_invalid_corpus)
                                    } else {
                                        testJob = scope.launch {
                                            try {
                                                smokeRunner.execute(corpus, checkPageLists = checkPageLists)
                                            } catch (error: CancellationException) {
                                                throw error
                                            } catch (_: Exception) {
                                                context.toast(MR.strings.tsuzuki_smoke_failed)
                                            } finally {
                                                testJob = null
                                            }
                                        }
                                    }
                                },
                            )
                        }
                        if (recovering || smokeState.exporting) {
                            Text(stringResource(MR.strings.tsuzuki_smoke_exporting))
                        }
                        smokeState.currentTitle?.let { title ->
                            val report = smokeState.report
                            val work = report?.works?.lastOrNull()
                            val total = report?.let { it.works.size + it.remainingTitles.size }
                            Text(
                                text = if (work?.ordinal != null && total != null) {
                                    "${work.ordinal}/$total — $title"
                                } else {
                                    title
                                },
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            work?.activeStage?.let { stage ->
                                Text(
                                    text = stringResource(
                                        when (stage) {
                                            "search" -> MR.strings.tsuzuki_smoke_stage_search
                                            "search_enrichment" -> MR.strings.tsuzuki_smoke_stage_enrichment
                                            "bibliography" -> MR.strings.tsuzuki_smoke_stage_bibliography
                                            "details" -> MR.strings.tsuzuki_smoke_stage_details
                                            "reader_sample" -> MR.strings.tsuzuki_smoke_stage_reader
                                            else -> MR.strings.tsuzuki_smoke_stage_running
                                        },
                                    ),
                                    color = colors.secondary,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                        smokeState.report?.let { report ->
                            val passed = report.works.count { it.passed }
                            Text(
                                text = stringResource(
                                    MR.strings.tsuzuki_smoke_progress,
                                    report.works.count { it.finished },
                                    report.works.size + report.remainingTitles.size,
                                    passed,
                                ),
                                color = colors.secondary,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            if (report.endedAtMillis != null) {
                                Text(
                                    stringResource(
                                        if (report.outcome == SmokeOutcome.PASSED && report.captureComplete) {
                                            MR.strings.tsuzuki_smoke_completed
                                        } else {
                                            MR.strings.tsuzuki_smoke_partial
                                        },
                                    ),
                                )
                            }
                        }
                        if (smokeState.archiveStatus == SmokeArchiveStatus.PARTIAL) {
                            Text(
                                stringResource(MR.strings.tsuzuki_smoke_log_coverage_warning),
                                color = colors.secondary,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        if (smokeState.error != null) {
                            Text(
                                stringResource(MR.strings.tsuzuki_smoke_failed),
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        DefaultSkinSecondaryButton(
                            text = stringResource(MR.strings.tsuzuki_smoke_share),
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !busy && smokeState.archiveReady,
                            onClick = {
                                manualOperation = true
                                scope.launch {
                                    try {
                                        smokeRunner.shareLatest()
                                    } catch (error: CancellationException) {
                                        throw error
                                    } catch (_: Exception) {
                                        context.toast(MR.strings.tsuzuki_smoke_failed)
                                    } finally {
                                        manualOperation = false
                                    }
                                }
                            },
                        )
                        if (!busy && smokeState.report != null && !smokeState.archiveReady) {
                            DefaultSkinSecondaryButton(
                                text = stringResource(MR.strings.tsuzuki_smoke_retry_export),
                                modifier = Modifier.fillMaxWidth(),
                                onClick = {
                                    scope.launch {
                                        recovering = true
                                        try {
                                            smokeRunner.recoverLatest()
                                        } finally {
                                            recovering = false
                                        }
                                    }
                                },
                            )
                        }
                    }
                },
            ),
        )
    }
}
