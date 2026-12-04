package eu.kanade.presentation.more.settings.screen

import android.app.Activity
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.model.TabletUiMode
import eu.kanade.domain.ui.model.ThemeMode
import eu.kanade.domain.ui.model.setAppCompatDelegateThemeMode
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.presentation.more.settings.screen.appearance.AppLanguageScreen
import eu.kanade.presentation.tsuzuki.components.DefaultSkinChoiceChip
import eu.kanade.presentation.tsuzuki.components.DefaultSkinShape
import eu.kanade.presentation.tsuzuki.components.defaultSkinColors
import eu.kanade.presentation.tsuzuki.components.defaultSkinValuePill
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toJavaLocalDateTime
import kotlinx.datetime.toLocalDateTime
import mihon.app.di.appGraph
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import kotlin.time.Clock
object SettingsAppearanceScreen : SearchableSettings {

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = MR.strings.pref_category_appearance

    @Composable
    override fun getPreferences(): List<Preference> {
        val context = LocalContext.current
        val uiPreferences = remember { context.appGraph.uiPreferences }

        return listOf(
            getThemeGroup(uiPreferences = uiPreferences),
            getDisplayGroup(uiPreferences = uiPreferences),
            getCatalogGroup(uiPreferences = uiPreferences),
        )
    }

    @Composable
    private fun getThemeGroup(
        uiPreferences: UiPreferences,
    ): Preference.PreferenceGroup {
        val context = LocalContext.current

        val themeModePref = uiPreferences.themeMode
        val themeMode by themeModePref.collectAsState()

        val amoledPref = uiPreferences.themeDarkAmoled
        val amoled by amoledPref.collectAsState()

        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.pref_category_theme),
            preferenceItems = listOf(
                Preference.PreferenceItem.ListPreference(
                    preference = themeModePref,
                    entries = linkedMapOf(
                        ThemeMode.SYSTEM to stringResource(MR.strings.theme_system),
                        ThemeMode.LIGHT to stringResource(MR.strings.theme_light),
                        ThemeMode.DARK to stringResource(MR.strings.theme_dark),
                    ),
                    title = stringResource(MR.strings.tsuzuki_theme_mode_title),
                    testTag = "appearance_theme_mode",
                    segmented = true,
                    onValueChanged = {
                        setAppCompatDelegateThemeMode(it)
                        true
                    },
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = amoledPref,
                    title = stringResource(MR.strings.pref_dark_theme_pure_black),
                    enabled = themeMode != ThemeMode.LIGHT,
                    testTag = "appearance_amoled",
                    onValueChanged = {
                        (context as? Activity)?.let { ActivityCompat.recreate(it) }
                        true
                    },
                ),
            ),
        )
    }

    @Composable
    private fun getDisplayGroup(
        uiPreferences: UiPreferences,
    ): Preference.PreferenceGroup {
        val context = LocalContext.current
        val navigator = LocalNavigator.currentOrThrow

        val now = remember { Clock.System.now().toLocalDateTime(TimeZone.currentSystemDefault()).toJavaLocalDateTime() }

        val dateFormat by uiPreferences.dateFormat.collectAsState()
        val formattedNow = remember(dateFormat) {
            UiPreferences.dateFormat(dateFormat).format(now)
        }

        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.pref_category_display),
            preferenceItems = listOf(
                Preference.PreferenceItem.TextPreference(
                    title = stringResource(MR.strings.pref_app_language),
                    onClick = { navigator.push(AppLanguageScreen()) },
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = uiPreferences.tabletUiMode,
                    entries = TabletUiMode.entries
                        .associateWith { stringResource(it.titleRes) },
                    title = stringResource(MR.strings.pref_tablet_ui_mode),
                    onValueChanged = {
                        context.toast(MR.strings.requires_app_restart)
                        true
                    },
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = uiPreferences.dateFormat,
                    entries = DateFormats
                        .associateWith {
                            val formattedDate = UiPreferences.dateFormat(it).format(now)
                            "${it.ifEmpty { stringResource(MR.strings.label_default) }} ($formattedDate)"
                        },
                    title = stringResource(MR.strings.pref_date_format),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = uiPreferences.relativeTime,
                    title = stringResource(MR.strings.pref_relative_format),
                    subtitle = stringResource(
                        MR.strings.pref_relative_format_summary,
                        stringResource(MR.strings.relative_time_today),
                        formattedNow,
                    ),
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = uiPreferences.imagesInDescription,
                    title = stringResource(MR.strings.pref_display_images_description),
                ),
            ),
        )
    }

    @Composable
    private fun getCatalogGroup(
        uiPreferences: UiPreferences,
    ): Preference.PreferenceGroup {
        val workCardCornerRadius by uiPreferences.workCardCornerRadius.collectAsState()
        return Preference.PreferenceGroup(
            title = stringResource(MR.strings.tsuzuki_appearance_catalog),
            preferenceItems = listOf(
                Preference.PreferenceItem.SwitchPreference(
                    preference = uiPreferences.customCatalogTitles,
                    title = stringResource(MR.strings.tsuzuki_appearance_custom_titles),
                    subtitle = stringResource(MR.strings.tsuzuki_appearance_custom_titles_summary),
                    testTag = "appearance_custom_titles",
                ),
                Preference.PreferenceItem.ListPreference(
                    preference = uiPreferences.collectionPosterWidth,
                    entries = linkedMapOf(
                        126 to stringResource(MR.strings.tsuzuki_home_folder_card_compact),
                        144 to stringResource(MR.strings.tsuzuki_home_folder_card_medium),
                        168 to stringResource(MR.strings.tsuzuki_home_folder_card_large),
                    ),
                    title = stringResource(MR.strings.tsuzuki_home_folder_card_size),
                ),
                Preference.PreferenceItem.CustomPreference(
                    title = stringResource(MR.strings.tsuzuki_appearance_card_radius),
                    content = {
                        WorkCardRadiusPreference(
                            value = workCardCornerRadius,
                            onValueChange = { uiPreferences.workCardCornerRadius.set(it) },
                        )
                    },
                ),
                Preference.PreferenceItem.SwitchPreference(
                    preference = uiPreferences.catalogLandscapeMode,
                    title = stringResource(MR.strings.tsuzuki_appearance_catalog_landscape_mode),
                    subtitle = stringResource(MR.strings.tsuzuki_appearance_catalog_landscape_mode_summary),
                    testTag = "appearance_catalog_landscape_mode",
                ),
            ),
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WorkCardRadiusPreference(
    value: Int,
    onValueChange: (Int) -> Unit,
) {
    val colors = defaultSkinColors()
    val shape = DefaultSkinShape.WorkCard
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag("appearance_work_card_radius"),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(width = 56.dp, height = 84.dp)
                    .clip(shape)
                    .background(colors.surfaceMuted)
                    .border(1.dp, colors.outline, shape)
                    .testTag("appearance_work_card_radius_preview"),
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = stringResource(MR.strings.tsuzuki_appearance_card_radius),
                    color = colors.foreground,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = stringResource(MR.strings.tsuzuki_appearance_card_radius_value, value),
                    modifier = Modifier.defaultSkinValuePill(colors.surfaceMuted),
                    color = colors.foreground,
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
        Text(
            text = stringResource(MR.strings.tsuzuki_appearance_card_radius_summary),
            color = colors.secondary,
            style = MaterialTheme.typography.bodySmall,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            workCardRadiusPresets.forEach { radius ->
                DefaultSkinChoiceChip(
                    text = stringResource(MR.strings.tsuzuki_appearance_card_radius_value, radius),
                    selected = value == radius,
                    onClick = { onValueChange(radius) },
                    modifier = Modifier.testTag("appearance_work_card_radius_$radius"),
                )
            }
        }
    }
}

private val workCardRadiusPresets = listOf(0, 4, 8, 12, 16)

private val DateFormats = listOf(
    "", // Default
    "MM/dd/yy",
    "dd/MM/yy",
    "yyyy-MM-dd",
    "dd MMM yyyy",
    "MMM dd, yyyy",
)
