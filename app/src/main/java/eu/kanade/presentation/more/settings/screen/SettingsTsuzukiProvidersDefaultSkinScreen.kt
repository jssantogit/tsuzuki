package eu.kanade.presentation.more.settings.screen

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.more.settings.components.SettingsCanvas
import eu.kanade.presentation.more.settings.components.SettingsGroup
import eu.kanade.presentation.more.settings.components.SettingsGroupDivider
import eu.kanade.presentation.more.settings.components.SettingsPageHeader
import eu.kanade.presentation.more.settings.widget.SettingsPreferenceSwitchIndicator
import eu.kanade.presentation.tsuzuki.components.DefaultSkinCard
import eu.kanade.presentation.tsuzuki.components.DefaultSkinPrimaryButton
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSecondaryButton
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSectionLabel
import eu.kanade.presentation.tsuzuki.components.DefaultSkinShape
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSpacing
import eu.kanade.presentation.tsuzuki.components.DefaultSkinTag
import eu.kanade.presentation.tsuzuki.components.DefaultSkinTextField
import eu.kanade.presentation.tsuzuki.components.DefaultSkinToolbarAction
import eu.kanade.presentation.tsuzuki.components.defaultSkinColors
import eu.kanade.presentation.util.Screen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import mihon.app.di.appGraph
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.rounded.Add
import mihon.icons.materialsymbols.rounded.Close
import mihon.icons.materialsymbols.rounded.Delete
import mihon.icons.materialsymbols.rounded.ExpandLess
import mihon.icons.materialsymbols.rounded.ExpandMore
import mihon.icons.materialsymbols.rounded.Folder
import mihon.icons.materialsymbols.rounded.Refresh
import tachiyomi.core.provider.supplychain.EnrolledProviderRepository
import tachiyomi.core.provider.supplychain.ProviderRepositoryCatalogEntry
import tachiyomi.core.provider.supplychain.ProviderRepositoryEntryStatus
import tachiyomi.core.provider.supplychain.ProviderRepositorySnapshot
import tachiyomi.core.provider.supplychain.availableInstalledProviderUpdates
import tachiyomi.core.provider.supplychain.visibleProviderRepositoryEntries
import tachiyomi.domain.tsuzuki.provider.ProviderLifecycleStatus
import tachiyomi.domain.tsuzuki.provider.ProviderOrigin
import tachiyomi.domain.tsuzuki.provider.ProviderRegistration
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource

/**
 * Default Skin public Provider platform surface.
 *
 * Metadata integrations are intentionally excluded here. They are configured through
 * [SettingsTsuzukiIntegrationsScreen]; this screen owns repository-delivered content Providers.
 */
class SettingsTsuzukiProvidersDefaultSkinScreen : Screen() {

    @Composable
    override fun Content() {
        val context = androidx.compose.ui.platform.LocalContext.current
        val navigator = LocalNavigator.currentOrThrow
        val scope = rememberCoroutineScope()
        val manager = remember { context.appGraph.providerRepositoryManager }
        val providerRegistry = remember { context.appGraph.providerRegistry }
        val scriptRegistry = remember { context.appGraph.installedScriptProviderRegistry }
        val colors = defaultSkinColors()

        var selectedTab by rememberSaveable { mutableIntStateOf(0) }
        var repositories by remember { mutableStateOf<List<EnrolledProviderRepository>>(emptyList()) }
        var snapshots by remember { mutableStateOf<Map<String, ProviderRepositorySnapshot>>(emptyMap()) }
        var installed by remember { mutableStateOf<List<ProviderRegistration>>(emptyList()) }
        var rollbackProviderIds by remember { mutableStateOf(emptySet<String>()) }
        var refreshing by remember { mutableStateOf(false) }
        var operations by remember { mutableStateOf(emptySet<String>()) }
        var errorMessage by remember { mutableStateOf<String?>(null) }
        var showRepositories by remember { mutableStateOf(false) }
        var showAddRepository by remember { mutableStateOf(false) }
        var repositoryToRemove by remember { mutableStateOf<EnrolledProviderRepository?>(null) }
        var providerToUninstall by remember { mutableStateOf<ProviderRegistration?>(null) }

        suspend fun reloadInstalled() {
            val state = withContext(Dispatchers.IO) {
                providerRegistry.awaitReady()
                val registrations = providerRegistry.providers()
                    .filter { it.descriptor.origin is ProviderOrigin.Repository }
                val rollbackIds = registrations
                    .asSequence()
                    .map { it.descriptor.id.value }
                    .filter(manager::canRollback)
                    .toSet()
                registrations to rollbackIds
            }
            installed = state.first
            rollbackProviderIds = state.second
        }

        suspend fun reloadRepositories(refreshRemote: Boolean) {
            repositories = withContext(Dispatchers.IO) { manager.repositories() }
            if (!refreshRemote) return

            refreshing = true
            val next = snapshots.toMutableMap()
            var lastError: String? = null
            repositories.forEach { repository ->
                val repositoryId = repository.enrollment.repositoryId
                runProviderUiCatching {
                    withContext(Dispatchers.IO) { manager.refresh(repositoryId) }
                }.onSuccess { snapshot ->
                    next[repositoryId] = snapshot
                }.onFailure { error ->
                    lastError = error.message
                }
            }
            snapshots = next.filterKeys { id -> repositories.any { it.enrollment.repositoryId == id } }
            errorMessage = lastError
            refreshing = false
            scriptRegistry.invalidate()
            reloadInstalled()
        }

        fun runProviderOperation(key: String, action: suspend () -> Unit) {
            scope.launch {
                operations += key
                errorMessage = null
                try {
                    withContext(Dispatchers.IO) { action() }
                    scriptRegistry.invalidate()
                    reloadInstalled()
                    snapshots = withContext(Dispatchers.IO) {
                        repositories.mapNotNull { repository ->
                            val id = repository.enrollment.repositoryId
                            manager.snapshot(id)?.let { id to it }
                        }.toMap()
                    }
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    errorMessage = error.message
                } finally {
                    operations -= key
                }
            }
        }

        LaunchedEffect(Unit) {
            reloadInstalled()
            reloadRepositories(refreshRemote = true)
        }
        LaunchedEffect(providerRegistry) {
            providerRegistry.observeChanges().collect { reloadInstalled() }
        }

        SettingsCanvas {
            Column(modifier = Modifier.fillMaxSize()) {
                SettingsPageHeader(
                    title = stringResource(MR.strings.tsuzuki_providers_title),
                    navigateUp = navigator::pop,
                    actions = {
                        DefaultSkinToolbarAction(onClick = { showRepositories = true }) {
                            Icon(
                                MaterialSymbols.Rounded.Folder,
                                stringResource(MR.strings.tsuzuki_providers_repositories),
                                tint = colors.foreground,
                            )
                        }
                    },
                )

                ProviderTabs(
                    selectedTab = selectedTab,
                    onSelectedTab = { selectedTab = it },
                )

                if (refreshing) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        horizontalArrangement = Arrangement.Center,
                    ) {
                        CircularProgressIndicator(color = colors.foreground)
                    }
                }

                errorMessage?.let { message ->
                    SettingsGroup {
                        Text(
                            text = message,
                            modifier = Modifier.padding(16.dp),
                            color = MaterialTheme.colorScheme.error,
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }
                }

                if (selectedTab == 0) {
                    InstalledProviderCards(
                        registrations = installed,
                        snapshots = snapshots.values.toList(),
                        rollbackProviderIds = rollbackProviderIds,
                        operationKeys = operations,
                        onOpen = { registration ->
                            navigator.push(
                                SettingsTsuzukiProviderDetailDefaultSkinScreen(
                                    registration.descriptor.id.value,
                                ),
                            )
                        },
                        onEnabledChange = { registration, enabled ->
                            scope.launch {
                                runProviderUiCatching {
                                    withContext(Dispatchers.IO) {
                                        scriptRegistry.setEnabled(registration.descriptor.id, enabled)
                                    }
                                }.onSuccess { reloadInstalled() }
                                    .onFailure { error -> errorMessage = error.message }
                            }
                        },
                        onRollback = { providerId ->
                            runProviderOperation("rollback:$providerId") { manager.rollback(providerId) }
                        },
                        onUpdate = { entry ->
                            runProviderOperation("install:${entry.repositoryId}:${entry.descriptor.providerId}") {
                                manager.install(entry.repositoryId, entry.descriptor.providerId)
                            }
                        },
                        onUninstall = { registration -> providerToUninstall = registration },
                        modifier = Modifier.weight(1f),
                    )
                } else {
                    DiscoverProviderCards(
                        snapshots = snapshots.values.toList(),
                        installedProviderIds = installed.map { it.descriptor.id.value }.toSet(),
                        operationKeys = operations,
                        onInstall = { entry ->
                            runProviderOperation(
                                "install:${entry.repositoryId}:${entry.descriptor.providerId}",
                            ) {
                                manager.install(
                                    repositoryId = entry.repositoryId,
                                    providerId = entry.descriptor.providerId,
                                )
                            }
                        },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }

        if (showRepositories) {
            DefaultSkinRepositoriesDialog(
                repositories = repositories,
                snapshots = snapshots,
                refreshing = refreshing,
                onDismiss = { showRepositories = false },
                onAdd = {
                    showRepositories = false
                    showAddRepository = true
                },
                onRefresh = { repositoryId ->
                    scope.launch {
                        refreshing = true
                        errorMessage = null
                        runProviderUiCatching {
                            withContext(Dispatchers.IO) { manager.refresh(repositoryId) }
                        }.onSuccess { snapshot ->
                            snapshots = snapshots + (repositoryId to snapshot)
                            scriptRegistry.invalidate()
                            reloadInstalled()
                        }.onFailure { error -> errorMessage = error.message }
                        refreshing = false
                    }
                },
                onRemove = { repository ->
                    showRepositories = false
                    repositoryToRemove = repository
                },
            )
        }

        if (showAddRepository) {
            DefaultSkinAddRepositoryDialog(
                onDismiss = { showAddRepository = false },
                onResolve = { url ->
                    withContext(Dispatchers.IO) { manager.resolveEnrollment(url) }
                },
                onConfirm = { repository ->
                    scope.launch {
                        runProviderUiCatching {
                            withContext(Dispatchers.IO) { manager.enroll(repository) }
                        }.onSuccess {
                            repositories = withContext(Dispatchers.IO) { manager.repositories() }
                            showAddRepository = false
                            runProviderUiCatching {
                                withContext(Dispatchers.IO) {
                                    manager.refresh(repository.enrollment.repositoryId)
                                }
                            }.onSuccess { snapshot ->
                                snapshots = snapshots + (repository.enrollment.repositoryId to snapshot)
                                scriptRegistry.invalidate()
                                reloadInstalled()
                            }.onFailure { error -> errorMessage = error.message }
                        }.onFailure { error -> errorMessage = error.message }
                    }
                },
            )
        }

        providerToUninstall?.let { registration ->
            val providerId = registration.descriptor.id.value
            AlertDialog(
                onDismissRequest = { providerToUninstall = null },
                title = { Text(stringResource(MR.strings.tsuzuki_providers_uninstall)) },
                text = {
                    Text(
                        "${registration.descriptor.name}\n\n" +
                            stringResource(MR.strings.tsuzuki_providers_uninstall_confirm),
                    )
                },
                confirmButton = {
                    DefaultSkinPrimaryButton(
                        text = stringResource(MR.strings.tsuzuki_providers_uninstall),
                        enabled = "uninstall:$providerId" !in operations,
                        onClick = {
                            providerToUninstall = null
                            runProviderOperation("uninstall:$providerId") {
                                manager.uninstall(providerId)
                            }
                        },
                    )
                },
                dismissButton = {
                    DefaultSkinSecondaryButton(
                        text = stringResource(MR.strings.action_cancel),
                        onClick = { providerToUninstall = null },
                    )
                },
                shape = DefaultSkinShape.Card,
                tonalElevation = 0.dp,
                containerColor = colors.surface,
                titleContentColor = colors.foreground,
                textContentColor = colors.secondary,
            )
        }

        repositoryToRemove?.let { repository ->
            AlertDialog(
                onDismissRequest = { repositoryToRemove = null },
                title = { Text(stringResource(MR.strings.tsuzuki_providers_repository_remove)) },
                text = { Text(stringResource(MR.strings.tsuzuki_providers_repository_remove_confirm)) },
                confirmButton = {
                    DefaultSkinPrimaryButton(
                        text = stringResource(MR.strings.action_remove),
                        onClick = {
                            val repositoryId = repository.enrollment.repositoryId
                            scope.launch {
                                runProviderUiCatching {
                                    withContext(Dispatchers.IO) { manager.removeRepository(repositoryId) }
                                }.onSuccess {
                                    repositories = withContext(Dispatchers.IO) { manager.repositories() }
                                    snapshots = snapshots - repositoryId
                                    repositoryToRemove = null
                                }.onFailure { error -> errorMessage = error.message }
                            }
                        },
                    )
                },
                dismissButton = {
                    DefaultSkinSecondaryButton(
                        text = stringResource(MR.strings.action_cancel),
                        onClick = { repositoryToRemove = null },
                    )
                },
                shape = DefaultSkinShape.Card,
                tonalElevation = 0.dp,
                containerColor = colors.surface,
                titleContentColor = colors.foreground,
                textContentColor = colors.secondary,
            )
        }
    }
}

@Composable
private fun ProviderTabs(
    selectedTab: Int,
    onSelectedTab: (Int) -> Unit,
) {
    val colors = defaultSkinColors()
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = DefaultSkinSpacing.PageHorizontal)
            .selectableGroup(),
    ) {
        listOf(
            stringResource(MR.strings.tsuzuki_providers_installed),
            stringResource(MR.strings.tsuzuki_providers_discover),
        ).forEachIndexed { index, label ->
            Column(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .selectable(
                        selected = selectedTab == index,
                        role = Role.Tab,
                        onClick = { onSelectedTab(index) },
                    ),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Bottom,
            ) {
                Text(
                    text = label,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 12.dp),
                    color = colors.foreground,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (selectedTab == index) FontWeight.SemiBold else FontWeight.Medium,
                )
                if (selectedTab == index) {
                    HorizontalDivider(color = colors.foreground, thickness = 2.dp)
                } else {
                    Spacer(Modifier.height(2.dp))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InstalledProviderCards(
    registrations: List<ProviderRegistration>,
    snapshots: List<ProviderRepositorySnapshot>,
    rollbackProviderIds: Set<String>,
    operationKeys: Set<String>,
    onOpen: (ProviderRegistration) -> Unit,
    onEnabledChange: (ProviderRegistration, Boolean) -> Unit,
    onRollback: (String) -> Unit,
    onUpdate: (ProviderRepositoryCatalogEntry) -> Unit,
    onUninstall: (ProviderRegistration) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = defaultSkinColors()
    val updates = availableInstalledProviderUpdates(
        snapshots.flatMap { it.entries },
        registrations.map { it.descriptor.id.value }.toSet(),
    ).associateBy { it.descriptor.providerId }
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(top = 18.dp, bottom = 32.dp),
    ) {
        if (registrations.isEmpty()) {
            item(key = "empty") {
                Text(
                    text = stringResource(MR.strings.tsuzuki_providers_no_installed),
                    color = colors.secondary,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(horizontal = DefaultSkinSpacing.PageHorizontal, vertical = 24.dp),
                )
            }
        }
        if (registrations.isNotEmpty()) {
            item(key = "installed_group") {
                SettingsGroup {
                    registrations.forEachIndexed { index, registration ->
                        val providerId = registration.descriptor.id.value
                        InstalledProviderRow(
                            registration = registration,
                            update = updates[providerId],
                            operationKeys = operationKeys,
                            rollbackAvailable = providerId in rollbackProviderIds,
                            rollbackEnabled = "rollback:$providerId" !in operationKeys,
                            uninstallEnabled = "uninstall:$providerId" !in operationKeys,
                            onOpen = { onOpen(registration) },
                            onEnabledChange = { onEnabledChange(registration, it) },
                            onRollback = { onRollback(providerId) },
                            onUpdate = { update -> onUpdate(update) },
                            onUninstall = { onUninstall(registration) },
                        )
                        if (index < registrations.lastIndex) SettingsGroupDivider()
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InstalledProviderRow(
    registration: ProviderRegistration,
    update: ProviderRepositoryCatalogEntry?,
    operationKeys: Set<String>,
    rollbackAvailable: Boolean,
    rollbackEnabled: Boolean,
    uninstallEnabled: Boolean,
    onOpen: () -> Unit,
    onEnabledChange: (Boolean) -> Unit,
    onRollback: () -> Unit,
    onUpdate: (ProviderRepositoryCatalogEntry) -> Unit,
    onUninstall: () -> Unit,
) {
    val colors = defaultSkinColors()
    val descriptor = registration.descriptor
    val checked = registration.lifecycleStatus == ProviderLifecycleStatus.ENABLED
    val enabled = registration.lifecycleStatus != ProviderLifecycleStatus.BLOCKED &&
        registration.lifecycleStatus != ProviderLifecycleStatus.INVALID
    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .clip(DefaultSkinShape.Control)
                    .clickable(role = Role.Button, onClick = onOpen)
                    .padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.Center,
                ) {
                    Text(
                        text = descriptor.name,
                        color = colors.foreground,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = if (checked) {
                            descriptor.version.name
                        } else {
                            val statusLabel = providerLifecycleLabelDefaultSkin(registration.lifecycleStatus)
                            "${descriptor.version.name} · $statusLabel"
                        },
                        color = colors.secondary,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .semantics { contentDescription = descriptor.name }
                    .toggleable(
                        value = checked,
                        enabled = enabled,
                        role = Role.Switch,
                        onValueChange = onEnabledChange,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                SettingsPreferenceSwitchIndicator(checked = checked, enabled = enabled)
            }
            DefaultSkinToolbarAction(onClick = onUninstall, enabled = uninstallEnabled) {
                Icon(
                    imageVector = MaterialSymbols.Rounded.Delete,
                    contentDescription = stringResource(MR.strings.tsuzuki_providers_uninstall),
                    tint = if (uninstallEnabled) colors.foreground else colors.secondary,
                )
            }
        }
        if (descriptor.capabilities.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                descriptor.capabilities.take(4).forEach { capability ->
                    DefaultSkinTag(text = providerCapabilityDisplayName(capability.id))
                }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (update != null) {
                DefaultSkinSecondaryButton(
                    text = stringResource(MR.strings.tsuzuki_providers_update),
                    enabled = "install:${update.repositoryId}:${update.descriptor.providerId}" !in operationKeys,
                    onClick = { onUpdate(update) },
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
            if (rollbackAvailable) {
                DefaultSkinSecondaryButton(
                    text = stringResource(MR.strings.tsuzuki_providers_rollback),
                    enabled = rollbackEnabled,
                    onClick = onRollback,
                    modifier = Modifier.heightIn(min = 48.dp),
                )
            }
        }
    }
}

@Composable
private fun DiscoverProviderCards(
    snapshots: List<ProviderRepositorySnapshot>,
    installedProviderIds: Set<String>,
    operationKeys: Set<String>,
    onInstall: (ProviderRepositoryCatalogEntry) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = defaultSkinColors()
    val entries = visibleProviderRepositoryEntries(snapshots.flatMap { it.entries }, installedProviderIds)
        .sortedWith(compareBy({ it.descriptor.providerId }, { it.repositoryId }))

    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(top = 18.dp, bottom = 32.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (entries.isEmpty()) {
            item(key = "empty") {
                Text(
                    text = stringResource(MR.strings.tsuzuki_providers_no_discover),
                    color = colors.secondary,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier.padding(horizontal = DefaultSkinSpacing.PageHorizontal, vertical = 24.dp),
                )
            }
        }
        if (entries.isNotEmpty()) {
            items(
                items = entries,
                key = { "${it.repositoryId}:${it.descriptor.providerId}" },
            ) { entry ->
                val operationKey = "install:${entry.repositoryId}:${entry.descriptor.providerId}"
                DefaultSkinCard(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = DefaultSkinSpacing.PageHorizontal),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Text(
                            text = entry.descriptor.providerId,
                            color = colors.foreground,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "${entry.descriptor.versionName} · ${providerRepositoryStatusLabelDefaultSkin(
                                entry.status,
                            )}",
                            color = colors.secondary,
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            text = entry.repositoryId,
                            color = colors.secondary,
                            style = MaterialTheme.typography.labelSmall,
                        )
                        if (
                            entry.status == ProviderRepositoryEntryStatus.AVAILABLE ||
                            entry.status == ProviderRepositoryEntryStatus.UPDATE_AVAILABLE
                        ) {
                            DefaultSkinPrimaryButton(
                                text = stringResource(
                                    if (entry.status == ProviderRepositoryEntryStatus.UPDATE_AVAILABLE) {
                                        MR.strings.tsuzuki_providers_update
                                    } else {
                                        MR.strings.tsuzuki_providers_install
                                    },
                                ),
                                enabled = operationKey !in operationKeys,
                                modifier = Modifier.padding(top = 4.dp).heightIn(min = 40.dp),
                                minimumHeight = 40.dp,
                                contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
                                onClick = { onInstall(entry) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DefaultSkinRepositoriesDialog(
    repositories: List<EnrolledProviderRepository>,
    snapshots: Map<String, ProviderRepositorySnapshot>,
    refreshing: Boolean,
    onDismiss: () -> Unit,
    onAdd: () -> Unit,
    onRefresh: (String) -> Unit,
    onRemove: (EnrolledProviderRepository) -> Unit,
) {
    val colors = defaultSkinColors()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(MR.strings.tsuzuki_providers_repositories),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                )
                DefaultSkinToolbarAction(onClick = onAdd) {
                    Icon(
                        MaterialSymbols.Rounded.Add,
                        stringResource(MR.strings.tsuzuki_providers_add_repository),
                        tint = colors.foreground,
                    )
                }
                DefaultSkinToolbarAction(onClick = onDismiss) {
                    Icon(
                        MaterialSymbols.Rounded.Close,
                        stringResource(MR.strings.action_close),
                        tint = colors.foreground,
                    )
                }
            }
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (repositories.isEmpty()) {
                    Text(
                        stringResource(MR.strings.tsuzuki_providers_no_repositories),
                        color = colors.secondary,
                    )
                }
                repositories.forEach { repository ->
                    val id = repository.enrollment.repositoryId
                    DefaultSkinCard(modifier = Modifier.fillMaxWidth()) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(5.dp),
                        ) {
                            var detailsExpanded by remember(id) { mutableStateOf(false) }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    repository.displayName,
                                    modifier = Modifier.weight(1f),
                                    fontWeight = FontWeight.SemiBold,
                                )
                                DefaultSkinToolbarAction(onClick = { detailsExpanded = !detailsExpanded }) {
                                    Icon(
                                        if (detailsExpanded) {
                                            MaterialSymbols.Rounded.ExpandLess
                                        } else {
                                            MaterialSymbols.Rounded.ExpandMore
                                        },
                                        stringResource(MR.strings.tsuzuki_providers_repository_fingerprint),
                                        tint = colors.foreground,
                                    )
                                }
                            }
                            if (detailsExpanded) {
                                Text(
                                    repository.enrollment.indexUrl,
                                    color = colors.secondary,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                Text(
                                    stringResource(MR.strings.tsuzuki_providers_repository_fingerprint),
                                    color = colors.secondary,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                Text(
                                    repository.keyFingerprintSha256,
                                    color = colors.foreground,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            snapshots[id]?.let { snapshot ->
                                Text(
                                    "${snapshot.entries.size} Providers",
                                    color = colors.secondary,
                                    style = MaterialTheme.typography.labelSmall,
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                DefaultSkinToolbarAction(
                                    onClick = { onRefresh(id) },
                                    enabled = !refreshing,
                                ) {
                                    Icon(
                                        MaterialSymbols.Rounded.Refresh,
                                        stringResource(MR.strings.tsuzuki_providers_refresh),
                                        tint = if (refreshing) colors.secondary else colors.foreground,
                                    )
                                }
                                DefaultSkinToolbarAction(onClick = { onRemove(repository) }) {
                                    Icon(
                                        MaterialSymbols.Rounded.Delete,
                                        stringResource(MR.strings.action_remove),
                                        tint = colors.foreground,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {},
        shape = DefaultSkinShape.Card,
        tonalElevation = 0.dp,
        containerColor = colors.surface,
        titleContentColor = colors.foreground,
        textContentColor = colors.foreground,
    )
}

@Composable
private fun DefaultSkinAddRepositoryDialog(
    onDismiss: () -> Unit,
    onResolve: suspend (String) -> EnrolledProviderRepository,
    onConfirm: (EnrolledProviderRepository) -> Unit,
) {
    val colors = defaultSkinColors()
    val scope = rememberCoroutineScope()
    var link by remember { mutableStateOf("") }
    var resolved by remember { mutableStateOf<EnrolledProviderRepository?>(null) }
    var isResolving by remember { mutableStateOf(false) }
    var resolutionError by remember { mutableStateOf<String?>(null) }
    var confirmedTrustToken by remember { mutableStateOf<String?>(null) }

    val candidate = resolved
    val fingerprint = candidate?.keyFingerprintSha256
    val trustToken = if (candidate != null && fingerprint != null) {
        providerRepositoryTrustConfirmationToken(
            displayName = candidate.displayName,
            repositoryId = candidate.enrollment.repositoryId,
            indexUrl = candidate.enrollment.indexUrl,
            keyId = candidate.enrollment.signingKey.keyId,
            keyFingerprint = fingerprint,
        )
    } else {
        null
    }
    val trustConfirmed = trustToken != null && trustToken == confirmedTrustToken
    val canConfirm = candidate != null && trustConfirmed && !isResolving

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(MR.strings.tsuzuki_providers_add_repository)) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                DefaultSkinTextField(
                    value = link,
                    onValueChange = {
                        link = it
                        resolved = null
                        confirmedTrustToken = null
                        resolutionError = null
                    },
                    label = stringResource(MR.strings.tsuzuki_providers_repository_link),
                )
                DefaultSkinSecondaryButton(
                    modifier = Modifier.fillMaxWidth(),
                    text = stringResource(
                        if (isResolving) {
                            MR.strings.tsuzuki_providers_repository_resolving
                        } else {
                            MR.strings.tsuzuki_providers_repository_resolve
                        },
                    ),
                    enabled = !isResolving && link.isNotBlank(),
                    onClick = {
                        val requestedLink = link.trim()
                        scope.launch {
                            isResolving = true
                            resolved = null
                            confirmedTrustToken = null
                            resolutionError = null
                            try {
                                val preview = onResolve(requestedLink)
                                if (link.trim() == requestedLink) resolved = preview
                            } catch (error: CancellationException) {
                                throw error
                            } catch (error: Throwable) {
                                if (link.trim() == requestedLink) {
                                    resolutionError = error.message
                                        ?: "Could not verify repository link"
                                }
                            } finally {
                                isResolving = false
                            }
                        }
                    },
                )
                resolutionError?.let { message ->
                    Text(message, color = colors.secondary, style = MaterialTheme.typography.bodySmall)
                }
                candidate?.let { repository ->
                    DefaultSkinSectionLabel(
                        stringResource(MR.strings.tsuzuki_providers_repository_preview),
                    )
                    Text(repository.displayName, color = colors.foreground)
                    Text(
                        repository.enrollment.repositoryId,
                        color = colors.secondary,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Text(
                        repository.enrollment.indexUrl,
                        color = colors.secondary,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    DefaultSkinSectionLabel(
                        stringResource(MR.strings.tsuzuki_providers_repository_fingerprint),
                    )
                    Text(
                        fingerprint.orEmpty(),
                        color = colors.foreground,
                        style = MaterialTheme.typography.bodySmall,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .toggleable(
                                value = trustConfirmed,
                                enabled = trustToken != null,
                                role = Role.Checkbox,
                                onValueChange = { checked ->
                                    confirmedTrustToken = if (checked) trustToken else null
                                },
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        Checkbox(
                            checked = trustConfirmed,
                            enabled = trustToken != null,
                            onCheckedChange = null,
                            colors = CheckboxDefaults.colors(
                                checkedColor = colors.accent,
                                uncheckedColor = colors.outline,
                                checkmarkColor = colors.onAccent,
                            ),
                        )
                        Text(
                            text = stringResource(MR.strings.tsuzuki_providers_repository_trust_confirm),
                            style = MaterialTheme.typography.bodyMedium,
                            color = colors.foreground,
                        )
                    }
                }
            }
        },
        confirmButton = {
            DefaultSkinPrimaryButton(
                text = stringResource(MR.strings.action_add),
                enabled = canConfirm,
                onClick = {
                    if (candidate != null && trustConfirmed && !isResolving) onConfirm(candidate)
                },
            )
        },
        dismissButton = {
            DefaultSkinSecondaryButton(
                text = stringResource(MR.strings.action_cancel),
                onClick = onDismiss,
            )
        },
        shape = DefaultSkinShape.Card,
        tonalElevation = 0.dp,
        containerColor = colors.surface,
        titleContentColor = colors.foreground,
        textContentColor = colors.foreground,
    )
}

@Composable
internal fun providerCapabilityDisplayName(id: String): String = when (id) {
    "acquisition.p2p" -> stringResource(MR.strings.tsuzuki_provider_capability_p2p)
    "reading.lookup" -> stringResource(MR.strings.tsuzuki_provider_capability_lookup)
    "reading.chapters" -> stringResource(MR.strings.tsuzuki_provider_capability_chapters)
    "reading.pages" -> stringResource(MR.strings.tsuzuki_provider_capability_pages)
    "torrent.search" -> stringResource(MR.strings.tsuzuki_provider_capability_torrent)
    else -> id
}

@Composable
private fun providerLifecycleLabelDefaultSkin(status: ProviderLifecycleStatus): String = stringResource(
    when (status) {
        ProviderLifecycleStatus.ENABLED -> MR.strings.tsuzuki_providers_enabled
        ProviderLifecycleStatus.DISABLED -> MR.strings.tsuzuki_providers_disabled
        ProviderLifecycleStatus.BLOCKED -> MR.strings.tsuzuki_providers_blocked
        ProviderLifecycleStatus.INVALID -> MR.strings.tsuzuki_providers_invalid
    },
)

@Composable
private fun providerRepositoryStatusLabelDefaultSkin(status: ProviderRepositoryEntryStatus): String = stringResource(
    when (status) {
        ProviderRepositoryEntryStatus.AVAILABLE -> MR.strings.tsuzuki_providers_available
        ProviderRepositoryEntryStatus.INSTALLED -> MR.strings.tsuzuki_providers_installed
        ProviderRepositoryEntryStatus.UPDATE_AVAILABLE -> MR.strings.tsuzuki_providers_update_available
        ProviderRepositoryEntryStatus.INSTALLED_NEWER -> MR.strings.tsuzuki_providers_installed_newer
        ProviderRepositoryEntryStatus.REVOKED -> MR.strings.tsuzuki_providers_revoked
        ProviderRepositoryEntryStatus.INCOMPATIBLE -> MR.strings.tsuzuki_providers_incompatible
        ProviderRepositoryEntryStatus.ORIGIN_CONFLICT -> MR.strings.tsuzuki_providers_origin_conflict
    },
)
