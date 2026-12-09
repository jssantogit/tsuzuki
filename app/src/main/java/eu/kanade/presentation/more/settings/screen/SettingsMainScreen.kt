package eu.kanade.presentation.more.settings.screen

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.icerock.moko.resources.StringResource
import eu.kanade.presentation.more.settings.components.SettingsCanvas
import eu.kanade.presentation.more.settings.components.SettingsGroup
import eu.kanade.presentation.more.settings.components.SettingsGroupDivider
import eu.kanade.presentation.more.settings.components.SettingsNavigationRow
import eu.kanade.presentation.more.settings.components.SettingsPageHeader
import eu.kanade.presentation.more.settings.screen.about.AboutScreen
import eu.kanade.presentation.tsuzuki.components.DefaultSkinToolbarAction
import eu.kanade.presentation.util.LocalBackPress
import eu.kanade.presentation.util.Screen
import mihon.icons.materialsymbols.MaterialSymbols
import mihon.icons.materialsymbols.automirroredrounded.ChromeReaderMode
import mihon.icons.materialsymbols.rounded.Code
import mihon.icons.materialsymbols.rounded.Download
import mihon.icons.materialsymbols.rounded.Explore
import mihon.icons.materialsymbols.rounded.Info
import mihon.icons.materialsymbols.rounded.Palette
import mihon.icons.materialsymbols.rounded.Search
import mihon.icons.materialsymbols.rounded.Security
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import cafe.adriel.voyager.core.screen.Screen as VoyagerScreen

object SettingsMainScreen : Screen() {

    @Composable
    override fun Content() {
        val backPress = LocalBackPress.currentOrThrow
        Content(twoPane = false, navigateUp = backPress)
    }

    @Composable
    fun Content(twoPane: Boolean) {
        val backPress = LocalBackPress.currentOrThrow
        Content(twoPane = twoPane, navigateUp = backPress)
    }

    @Composable
    fun Content(
        twoPane: Boolean,
        navigateUp: (() -> Unit)?,
    ) {
        val navigator = LocalNavigator.currentOrThrow
        val selectedClass = if (twoPane) navigator.items.firstOrNull()?.let { it::class } else null
        val state = rememberLazyListState()

        LaunchedEffect(selectedClass) {
            if (selectedClass == null) return@LaunchedEffect
            val selectedGroup = settingsGroups.indexOfFirst { group ->
                group.items.any { it.screen::class == selectedClass }
            }
            if (selectedGroup >= 0) state.animateScrollToItem(1 + selectedGroup)
        }

        SettingsCanvas {
            LazyColumn(
                state = state,
                modifier = Modifier.fillMaxSize(),
            ) {
                item(key = "settings_header") {
                    SettingsPageHeader(
                        title = stringResource(MR.strings.label_settings),
                        navigateUp = navigateUp,
                        actions = {
                            DefaultSkinToolbarAction(
                                onClick = { navigator.navigate(SettingsSearchScreen(), twoPane) },
                                filled = false,
                            ) {
                                Icon(
                                    imageVector = MaterialSymbols.Rounded.Search,
                                    contentDescription = stringResource(MR.strings.action_search),
                                )
                            }
                        },
                    )
                }

                settingsGroups.forEach { group ->
                    item(key = "section_${group.key}") {
                        SettingsMainGroupCard(
                            group = group,
                            selectedScreen = if (twoPane) navigator.items.firstOrNull() else null,
                            onNavigate = { navigator.navigate(it, twoPane) },
                        )
                    }
                }
            }
        }
    }

    private fun Navigator.navigate(screen: VoyagerScreen, twoPane: Boolean) {
        if (twoPane) replaceAll(screen) else push(screen)
    }

    internal data class Item(
        val visualKey: String,
        val titleRes: StringResource,
        val subtitleRes: StringResource? = null,
        val formatSubtitle: @Composable () -> String? = { subtitleRes?.let { stringResource(it) } },
        val icon: ImageVector,
        val screen: VoyagerScreen,
    )

    internal data class SettingsMacroGroup(
        val key: String,
        val titleRes: StringResource,
        val items: List<Item>,
    )

    internal val settingsGroups = listOf(
        SettingsMacroGroup(
            key = "account",
            titleRes = MR.strings.tsuzuki_settings_group_account,
            items = listOf(
                Item(
                    visualKey = "account",
                    titleRes = MR.strings.tsuzuki_account_title,
                    icon = MaterialSymbols.Rounded.Security,
                    screen = SettingsTsuzukiAccountScreen,
                ),
                Item(
                    visualKey = "tracking",
                    titleRes = MR.strings.pref_category_tracking,
                    icon = MaterialSymbols.Rounded.Security,
                    screen = SettingsTsuzukiMonitoringScreen,
                ),
            ),
        ),
        SettingsMacroGroup(
            key = "experience",
            titleRes = MR.strings.tsuzuki_settings_group_experience,
            items = listOf(
                Item(
                    visualKey = "personalization",
                    titleRes = MR.strings.tsuzuki_personalizations_title,
                    icon = MaterialSymbols.Rounded.Palette,
                    screen = SettingsTsuzukiPersonalizationsScreen,
                ),
                Item(
                    visualKey = "reading",
                    titleRes = MR.strings.tsuzuki_reading_settings_title,
                    icon = MaterialSymbols.AutoMirroredRounded.ChromeReaderMode,
                    screen = SettingsTsuzukiReadingHubScreen,
                ),
                Item(
                    visualKey = "library",
                    titleRes = MR.strings.pref_category_library,
                    subtitleRes = MR.strings.pref_library_summary,
                    icon = MaterialSymbols.AutoMirroredRounded.ChromeReaderMode,
                    screen = SettingsLibraryScreen,
                ),
            ),
        ),
        SettingsMacroGroup(
            key = "content",
            titleRes = MR.strings.tsuzuki_settings_group_content,
            items = listOf(
                Item(
                    visualKey = "integrations",
                    titleRes = MR.strings.tsuzuki_integrations_title,
                    icon = MaterialSymbols.Rounded.Explore,
                    screen = SettingsTsuzukiIntegrationsScreen(),
                ),
                Item(
                    visualKey = "providers",
                    titleRes = MR.strings.tsuzuki_providers_title,
                    icon = MaterialSymbols.Rounded.Explore,
                    screen = SettingsTsuzukiProvidersDefaultSkinScreen(),
                ),
            ),
        ),
        SettingsMacroGroup(
            key = "data",
            titleRes = MR.strings.tsuzuki_settings_group_data,
            items = listOf(
                Item(
                    visualKey = "downloads",
                    titleRes = MR.strings.pref_category_downloads,
                    subtitleRes = MR.strings.pref_downloads_summary,
                    icon = MaterialSymbols.Rounded.Download,
                    screen = SettingsDownloadScreen,
                ),
                Item(
                    visualKey = "data_storage",
                    titleRes = MR.strings.label_data_storage,
                    icon = MaterialSymbols.Rounded.Info,
                    screen = SettingsDataScreen,
                ),
            ),
        ),
        SettingsMacroGroup(
            key = "system",
            titleRes = MR.strings.tsuzuki_settings_group_system,
            items = listOf(
                Item(
                    visualKey = "security",
                    titleRes = MR.strings.pref_category_security,
                    icon = MaterialSymbols.Rounded.Security,
                    screen = SettingsSecurityScreen,
                ),
                Item(
                    visualKey = "diagnostics",
                    titleRes = MR.strings.pref_debug_info,
                    icon = MaterialSymbols.Rounded.Code,
                    screen = SettingsTsuzukiDiagnosticsScreen,
                ),
                Item(
                    visualKey = "advanced",
                    titleRes = MR.strings.pref_category_advanced,
                    subtitleRes = MR.strings.pref_advanced_summary,
                    icon = MaterialSymbols.Rounded.Code,
                    screen = SettingsAdvancedScreen,
                ),
            ),
        ),
        SettingsMacroGroup(
            key = "about",
            titleRes = MR.strings.tsuzuki_settings_group_about,
            items = listOf(
                Item(
                    visualKey = "about",
                    titleRes = MR.strings.pref_category_about,
                    formatSubtitle = {
                        "${stringResource(MR.strings.app_name)} ${AboutScreen.getVersionName(withBuildDate = false)}"
                    },
                    icon = MaterialSymbols.Rounded.Info,
                    screen = AboutScreen,
                ),
            ),
        ),
    )
}

@Composable
internal fun SettingsMainGroupCard(
    group: SettingsMainScreen.SettingsMacroGroup,
    selectedScreen: VoyagerScreen? = null,
    onNavigate: (VoyagerScreen) -> Unit,
) {
    SettingsGroup(
        title = stringResource(group.titleRes),
        surfaceTestTag = "settings_surface_${group.key}",
        headingTestTag = "settings_heading_${group.key}",
    ) {
        group.items.forEachIndexed { index, item ->
            SettingsNavigationRow(
                title = stringResource(item.titleRes),
                subtitle = item.formatSubtitle(),
                icon = item.icon,
                selected = selectedScreen != null && item.screen::class == selectedScreen::class,
                modifier = Modifier.testTag("settings_destination_${item.visualKey}"),
                onClick = { onNavigate(item.screen) },
            )
            if (index < group.items.lastIndex) {
                SettingsGroupDivider(
                    modifier = Modifier.testTag("settings_divider_${group.key}_after_${item.visualKey}"),
                )
            }
        }
    }
}
