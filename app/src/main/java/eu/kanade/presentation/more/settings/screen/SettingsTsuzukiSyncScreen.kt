package eu.kanade.presentation.more.settings.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.zacsweers.metrox.viewmodel.metroViewModel
import eu.kanade.presentation.more.settings.components.SettingsPageHeader
import eu.kanade.presentation.tsuzuki.components.DefaultSkinCardSurface
import eu.kanade.presentation.tsuzuki.components.DefaultSkinPrimaryButton
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSecondaryButton
import eu.kanade.presentation.tsuzuki.components.defaultSkinColors
import eu.kanade.presentation.tsuzuki.sync.SyncConflictResolutionScreen
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.ui.tsuzuki.sync.TsuzukiSyncScreenError
import eu.kanade.tachiyomi.ui.tsuzuki.sync.TsuzukiSyncScreenModel
import tachiyomi.domain.tsuzuki.account.model.AccountState
import tachiyomi.domain.tsuzuki.sync.service.SyncRuntimeState
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import java.text.DateFormat
import java.util.Date

object SettingsTsuzukiSyncScreen : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val screenModel = metroViewModel<TsuzukiSyncScreenModel>()
        val state by screenModel.state.collectAsStateWithLifecycle()
        val running = state.runtimeState is SyncRuntimeState.Running

        Scaffold(
            topBar = {
                SettingsPageHeader(
                    title = stringResource(MR.strings.tsuzuki_sync_skin_title),
                    navigateUp = { navigator.pop() },
                )
            },
        ) { padding ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = if (state.cloudEnabled) {
                                stringResource(MR.strings.tsuzuki_sync_skin_enabled)
                            } else {
                                stringResource(MR.strings.tsuzuki_sync_skin_disabled)
                            },
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = when (val account = state.accountState) {
                                AccountState.LoggedOut ->
                                    stringResource(MR.strings.tsuzuki_sync_skin_login)
                                is AccountState.Authenticated ->
                                    account.account.email
                                is AccountState.EmailConfirmationRequired ->
                                    stringResource(MR.strings.tsuzuki_sync_skin_confirm_email, account.email)
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = defaultSkinColors().secondary,
                        )
                    }
                }

                item {
                    DefaultSkinCardSurface(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = stringResource(MR.strings.tsuzuki_sync_skin_pending, state.pendingMutationCount),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                text = stringResource(
                                    MR.strings.tsuzuki_sync_skin_conflicts,
                                    state.unresolvedConflictCount,
                                ),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            val lastSync = state.lastSuccessfulSyncAtEpochMillis?.let {
                                DateFormat.getDateTimeInstance().format(Date(it))
                            } ?: stringResource(MR.strings.tsuzuki_sync_skin_never)
                            Text(
                                text = stringResource(MR.strings.tsuzuki_sync_skin_last, lastSync),
                                style = MaterialTheme.typography.bodyMedium,
                                color = defaultSkinColors().secondary,
                            )
                        }
                    }
                }

                item {
                    DefaultSkinPrimaryButton(
                        text = stringResource(
                            if (running) {
                                MR.strings.tsuzuki_sync_skin_syncing
                            } else {
                                MR.strings.tsuzuki_sync_skin_sync_now
                            },
                        ),
                        modifier = Modifier.fillMaxWidth(),
                        enabled = state.cloudEnabled && !running && !state.isLoadingDiagnostics,
                        onClick = screenModel::syncNow,
                    )
                }

                item {
                    DefaultSkinSecondaryButton(
                        text = stringResource(MR.strings.tsuzuki_sync_skin_refresh),
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !state.isLoadingDiagnostics && !running,
                        onClick = screenModel::refreshDiagnostics,
                    )
                }

                state.error?.let { error ->
                    item {
                        Text(
                            text = error.messageText(),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }

                if (state.conflicts.isNotEmpty()) {
                    item {
                        Text(
                            text = stringResource(MR.strings.tsuzuki_sync_skin_resolve),
                            style = MaterialTheme.typography.titleMedium,
                        )
                    }
                    item {
                        SyncConflictResolutionScreen(
                            conflicts = state.conflicts,
                            resolvingConflictKey = state.resolvingConflictKey,
                            onResolve = screenModel::resolveConflict,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun TsuzukiSyncScreenError.messageText(): String = when (this) {
    TsuzukiSyncScreenError.AUTHORIZATION_REQUIRED -> stringResource(MR.strings.tsuzuki_sync_skin_authorization)
    TsuzukiSyncScreenError.ACCOUNT_SCOPE_MISMATCH -> stringResource(MR.strings.tsuzuki_sync_skin_account_scope)
    TsuzukiSyncScreenError.NETWORK_UNAVAILABLE -> stringResource(MR.strings.tsuzuki_sync_skin_network)
    TsuzukiSyncScreenError.REMOTE_UNAVAILABLE -> stringResource(MR.strings.tsuzuki_sync_skin_remote)
    TsuzukiSyncScreenError.CONFLICT_REMAINS -> stringResource(MR.strings.tsuzuki_sync_skin_conflict_remains)
    TsuzukiSyncScreenError.UNKNOWN -> stringResource(MR.strings.tsuzuki_sync_skin_unknown)
}
