package eu.kanade.presentation.more.settings.screen.about

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.presentation.more.LogoHeader
import eu.kanade.presentation.more.settings.components.SettingsCanvas
import eu.kanade.presentation.more.settings.components.SettingsGroup
import eu.kanade.presentation.more.settings.components.SettingsNavigationRow
import eu.kanade.presentation.more.settings.components.SettingsPageHeader
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSecondaryButton
import eu.kanade.presentation.tsuzuki.components.defaultSkinColors
import eu.kanade.presentation.util.LocalBackPress
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.util.lang.toDateTimestampString
import eu.kanade.tachiyomi.util.system.copyToClipboard
import eu.kanade.tachiyomi.util.system.isFossBuildType
import eu.kanade.tachiyomi.util.system.isNightlyBuildType
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import mihon.app.di.appGraph
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.ScrollbarLazyColumn
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.time.Instant

object AboutScreen : Screen() {

    @Composable
    override fun Content() {
        val uriHandler = LocalUriHandler.current
        val handleBack = LocalBackPress.current
        val navigator = LocalNavigator.currentOrThrow

        val colors = defaultSkinColors()
        SettingsCanvas {
            ScrollbarLazyColumn {
                item {
                    SettingsPageHeader(
                        title = stringResource(MR.strings.pref_category_about),
                        navigateUp = { if (handleBack != null) handleBack.invoke() else navigator.pop() },
                    )
                }
                item {
                    LogoHeader(
                        iconPadding = PaddingValues(vertical = 24.dp),
                        showDivider = false,
                        tint = colors.foreground,
                    )
                }
                item {
                    SettingsGroup {
                        SettingsNavigationRow(
                            title = stringResource(MR.strings.version),
                            subtitle = getVersionName(withBuildDate = true),
                            showChevron = false,
                            onClick = {
                                val context = Injekt.get<Context>()
                                val deviceInfo = context.appGraph.crashLogUtil.getDebugInfo()
                                context.copyToClipboard("Debug information", deviceInfo)
                            },
                        )
                    }
                }
                item {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        DefaultSkinSecondaryButton(
                            text = stringResource(MR.strings.tsuzuki_project_source),
                            modifier = Modifier.fillMaxWidth(),
                            onClick = { uriHandler.openUri("https://github.com/jssantogit/tsuzuki") },
                        )
                        DefaultSkinSecondaryButton(
                            text = stringResource(MR.strings.tsuzuki_upstream_mihon),
                            modifier = Modifier.fillMaxWidth(),
                            onClick = { uriHandler.openUri("https://github.com/mihonapp/mihon") },
                        )
                        DefaultSkinSecondaryButton(
                            text = stringResource(MR.strings.licenses),
                            modifier = Modifier.fillMaxWidth(),
                            onClick = { navigator.push(OpenSourceLicensesScreen()) },
                        )
                    }
                }
            }
        }
    }

    fun getVersionName(withBuildDate: Boolean): String {
        return when {
            BuildConfig.DEBUG -> {
                "Debug ${BuildConfig.COMMIT_SHA}".let {
                    if (withBuildDate) {
                        "$it (${getFormattedBuildTime()})"
                    } else {
                        it
                    }
                }
            }
            isNightlyBuildType -> {
                "Nightly r${BuildConfig.COMMIT_COUNT}".let {
                    if (withBuildDate) {
                        "$it (${BuildConfig.COMMIT_SHA}, ${getFormattedBuildTime()})"
                    } else {
                        "$it (${BuildConfig.COMMIT_SHA})"
                    }
                }
            }
            else -> {
                val version = if (isFossBuildType) {
                    "FOSS v${BuildConfig.VERSION_NAME}"
                } else {
                    "v${BuildConfig.VERSION_NAME}"
                }
                version.let {
                    if (withBuildDate) {
                        "$it (${getFormattedBuildTime()})"
                    } else {
                        it
                    }
                }
            }
        }
    }

    internal fun getFormattedBuildTime(): String {
        return try {
            Instant.parse(BuildConfig.BUILD_TIME)
                .toLocalDateTime(TimeZone.currentSystemDefault())
                .toDateTimestampString(
                    UiPreferences.dateFormat(
                        Injekt.get<Context>().appGraph.uiPreferences.dateFormat.get(),
                    ),
                )
        } catch (_: Exception) {
            BuildConfig.BUILD_TIME
        }
    }
}
