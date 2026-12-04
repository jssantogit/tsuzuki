package eu.kanade.presentation.reader.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import eu.kanade.domain.manga.model.readerOrientation
import eu.kanade.domain.manga.model.readingMode
import eu.kanade.presentation.tsuzuki.components.DefaultSkinChoiceChip
import eu.kanade.presentation.tsuzuki.components.DefaultSkinContextualChoice
import eu.kanade.tachiyomi.ui.reader.setting.ReaderOrientation
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.setting.ReaderSettingsViewModel
import eu.kanade.tachiyomi.ui.reader.setting.ReadingMode
import eu.kanade.tachiyomi.ui.reader.viewer.webgpu.WebGpuViewer
import eu.kanade.tachiyomi.ui.reader.viewer.webtoon.WebtoonViewer
import mihon.app.di.appGraph
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.HeadingItem
import tachiyomi.presentation.core.components.SettingsChipRow
import tachiyomi.presentation.core.components.SettingsItemsPaddings
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import java.text.NumberFormat

@Composable
internal fun ColumnScope.ReadingModePage(viewModel: ReaderSettingsViewModel) {
    HeadingItem(MR.strings.pref_category_for_this_series)
    val manga by viewModel.mangaFlow.collectAsState()
    val viewer by viewModel.viewerFlow.collectAsState()

    val readingMode = remember(manga) { ReadingMode.fromPreference(manga?.readingMode?.toInt()) }
    SettingsChipRow(MR.strings.pref_category_reading_mode) {
        ReadingMode.entries.map {
            DefaultSkinChoiceChip(
                selected = it == readingMode,
                onClick = { viewModel.onChangeReadingMode(it) },
                text = stringResource(it.stringRes),
            )
        }
    }

    if (viewer is WebGpuViewer) {
        val default = LocalContext.current.appGraph.readerPreferences.defaultReadingMode.get()
        val resolved = ReadingMode.fromPreference(
            when {
                readingMode == ReadingMode.DEFAULT -> default
                else -> manga?.readingMode?.toInt() ?: default
            },
        )
        if (resolved == ReadingMode.LEFT_TO_RIGHT || resolved == ReadingMode.RIGHT_TO_LEFT) {
            val dualPageView by viewModel.preferences.dualPageView.collectAsState()
            SettingsChipRow(MR.strings.pref_dual_page_view) {
                ReaderPreferences.DualPageView.entries.map {
                    DefaultSkinChoiceChip(
                        selected = it == dualPageView,
                        onClick = { viewModel.preferences.dualPageView.set(it) },
                        text = stringResource(it.titleRes),
                    )
                }
            }
        }

        if (resolved == ReadingMode.WEBTOON || resolved == ReadingMode.CONTINUOUS_VERTICAL) {
            val numberFormat = remember { NumberFormat.getPercentInstance() }
            val continuousMinWidth by viewModel.preferences.continuousMinWidth.collectAsState()
            ReaderSettingsSlider(
                value = continuousMinWidth,
                valueRange = ReaderPreferences.let { 1..100 },
                label = stringResource(MR.strings.pref_continuous_minwidth),
                valueString = numberFormat.format(continuousMinWidth / 100f),
                onChange = {
                    viewModel.preferences.continuousMinWidth.set(it)
                },
            )

            if (resolved == ReadingMode.CONTINUOUS_VERTICAL) {
                val continuousGap by viewModel.preferences.continuousGap.collectAsState()
                ReaderSettingsSlider(
                    value = continuousGap,
                    valueRange = ReaderPreferences.let { 1..100 },
                    label = stringResource(MR.strings.pref_continuous_gap),
                    valueString = numberFormat.format(continuousGap / 100f),
                    onChange = {
                        viewModel.preferences.continuousGap.set(it)
                    },
                )
            }

            ReaderSettingsSwitch(
                label = stringResource(MR.strings.pref_webtoon_disable_zoom_out),
                pref = viewModel.preferences.webtoonDisableZoomOut,
            )
        }
    }

    val orientation = remember(manga) { ReaderOrientation.fromPreference(manga?.readerOrientation?.toInt()) }
    SettingsChipRow(MR.strings.rotation_type) {
        ReaderOrientation.entries.map {
            DefaultSkinChoiceChip(
                selected = it == orientation,
                onClick = { viewModel.onChangeOrientation(it) },
                text = stringResource(it.stringRes),
            )
        }
    }

    when (viewer) {
        is WebtoonViewer -> WebtoonViewerSettings(viewModel)
        is WebGpuViewer -> WebGpuViewerSettings(viewModel)
        else -> PagerViewerSettings(viewModel)
    }
}

@Composable
private fun ColumnScope.PagerViewerSettings(viewModel: ReaderSettingsViewModel) {
    HeadingItem(MR.strings.pager_viewer)

    val navigationModePager by viewModel.preferences.navigationModePager.collectAsState()
    val pagerNavInverted by viewModel.preferences.pagerNavInverted.collectAsState()
    TapZonesItems(
        selected = navigationModePager,
        onSelect = viewModel.preferences.navigationModePager::set,
        invertMode = pagerNavInverted,
        onSelectInvertMode = viewModel.preferences.pagerNavInverted::set,
    )

    val imageScaleType by viewModel.preferences.imageScaleType.collectAsState()
    SettingsChipRow(MR.strings.pref_image_scale_type) {
        ReaderPreferences.ImageScaleType.mapIndexed { index, it ->
            DefaultSkinChoiceChip(
                selected = imageScaleType == index + 1,
                onClick = { viewModel.preferences.imageScaleType.set(index + 1) },
                text = stringResource(it),
            )
        }
    }

    val zoomStart by viewModel.preferences.zoomStart.collectAsState()
    SettingsChipRow(MR.strings.pref_zoom_start) {
        ReaderPreferences.ZoomStart.mapIndexed { index, it ->
            DefaultSkinChoiceChip(
                selected = zoomStart == index + 1,
                onClick = { viewModel.preferences.zoomStart.set(index + 1) },
                text = stringResource(it),
            )
        }
    }

    ReaderSettingsSwitch(
        label = stringResource(MR.strings.pref_crop_borders),
        pref = viewModel.preferences.cropBorders,
    )

    ReaderSettingsSwitch(
        label = stringResource(MR.strings.pref_landscape_zoom),
        pref = viewModel.preferences.landscapeZoom,
    )

    ReaderSettingsSwitch(
        label = stringResource(MR.strings.pref_navigate_pan),
        pref = viewModel.preferences.navigateToPan,
    )

    val dualPageSplitPaged by viewModel.preferences.dualPageSplitPaged.collectAsState()
    ReaderSettingsSwitch(
        label = stringResource(MR.strings.pref_dual_page_split),
        pref = viewModel.preferences.dualPageSplitPaged,
    )

    if (dualPageSplitPaged) {
        ReaderSettingsSwitch(
            label = stringResource(MR.strings.pref_dual_page_invert),
            pref = viewModel.preferences.dualPageInvertPaged,
        )
    }

    val dualPageRotateToFit by viewModel.preferences.dualPageRotateToFit.collectAsState()
    ReaderSettingsSwitch(
        label = stringResource(MR.strings.pref_page_rotate),
        pref = viewModel.preferences.dualPageRotateToFit,
    )

    if (dualPageRotateToFit) {
        ReaderSettingsSwitch(
            label = stringResource(MR.strings.pref_page_rotate_invert),
            pref = viewModel.preferences.dualPageRotateToFitInvert,
        )
    }
}

@Composable
private fun ColumnScope.WebtoonViewerSettings(viewModel: ReaderSettingsViewModel) {
    val numberFormat = remember { NumberFormat.getPercentInstance() }

    HeadingItem(MR.strings.webtoon_viewer)

    val navigationModeWebtoon by viewModel.preferences.navigationModeWebtoon.collectAsState()
    val webtoonNavInverted by viewModel.preferences.webtoonNavInverted.collectAsState()
    TapZonesItems(
        selected = navigationModeWebtoon,
        onSelect = viewModel.preferences.navigationModeWebtoon::set,
        invertMode = webtoonNavInverted,
        onSelectInvertMode = viewModel.preferences.webtoonNavInverted::set,
    )

    val webtoonSidePadding by viewModel.preferences.webtoonSidePadding.collectAsState()
    ReaderSettingsSlider(
        value = webtoonSidePadding,
        valueRange = ReaderPreferences.let { it.WEBTOON_PADDING_MIN..it.WEBTOON_PADDING_MAX },
        label = stringResource(MR.strings.pref_webtoon_side_padding),
        valueString = numberFormat.format(webtoonSidePadding / 100f),
        onChange = {
            viewModel.preferences.webtoonSidePadding.set(it)
        },
    )

    ReaderSettingsSwitch(
        label = stringResource(MR.strings.pref_crop_borders),
        pref = viewModel.preferences.cropBordersWebtoon,
    )

    val dualPageSplitWebtoon by viewModel.preferences.dualPageSplitWebtoon.collectAsState()
    ReaderSettingsSwitch(
        label = stringResource(MR.strings.pref_dual_page_split),
        pref = viewModel.preferences.dualPageSplitWebtoon,
    )

    if (dualPageSplitWebtoon) {
        ReaderSettingsSwitch(
            label = stringResource(MR.strings.pref_dual_page_invert),
            pref = viewModel.preferences.dualPageInvertWebtoon,
        )
    }

    val dualPageRotateToFitWebtoon by viewModel.preferences.dualPageRotateToFitWebtoon.collectAsState()
    ReaderSettingsSwitch(
        label = stringResource(MR.strings.pref_page_rotate),
        pref = viewModel.preferences.dualPageRotateToFitWebtoon,
    )

    if (dualPageRotateToFitWebtoon) {
        ReaderSettingsSwitch(
            label = stringResource(MR.strings.pref_page_rotate_invert),
            pref = viewModel.preferences.dualPageRotateToFitInvertWebtoon,
        )
    }

    ReaderSettingsSwitch(
        label = stringResource(MR.strings.pref_double_tap_zoom),
        pref = viewModel.preferences.webtoonDoubleTapZoomEnabled,
    )
    ReaderSettingsSwitch(
        label = stringResource(MR.strings.pref_webtoon_disable_zoom_out),
        pref = viewModel.preferences.webtoonDisableZoomOut,
    )
}

@Composable
private fun ColumnScope.TapZonesItems(
    selected: Int,
    onSelect: (Int) -> Unit,
    invertMode: ReaderPreferences.TappingInvertMode,
    onSelectInvertMode: (ReaderPreferences.TappingInvertMode) -> Unit,
) {
    HeadingItem(MR.strings.pref_viewer_nav)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = SettingsItemsPaddings.Horizontal)
            .padding(bottom = SettingsItemsPaddings.Vertical)
            .selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        ReaderPreferences.TapZones.forEachIndexed { index, label ->
            DefaultSkinContextualChoice(
                title = stringResource(label),
                selected = selected == index,
                onClick = { onSelect(index) },
                selectedContent = if (index != 5) {
                    {
                        SettingsChipRow(MR.strings.pref_read_with_tapping_inverted) {
                            ReaderPreferences.TappingInvertMode.entries.forEach {
                                DefaultSkinChoiceChip(
                                    selected = it == invertMode,
                                    onClick = { onSelectInvertMode(it) },
                                    text = stringResource(it.titleRes),
                                )
                            }
                        }
                    }
                } else {
                    null
                },
            )
        }
    }
}

@Composable
private fun ColumnScope.WebGpuViewerSettings(viewModel: ReaderSettingsViewModel) {
    HeadingItem(MR.strings.webgpu_viewer)

    val manga by viewModel.mangaFlow.collectAsState()
    val viewer by viewModel.viewerFlow.collectAsState()

    val readingMode = remember(manga) { ReadingMode.fromPreference(manga?.readingMode?.toInt()) }
    val default = LocalContext.current.appGraph.readerPreferences.defaultReadingMode.get()
    val resolved = ReadingMode.fromPreference(
        when {
            readingMode == ReadingMode.DEFAULT -> default
            else -> manga?.readingMode?.toInt() ?: default
        },
    )
    val isDual = (viewer as? WebGpuViewer)?.isDualPageMode() == true

    val navigationModePager by viewModel.preferences.navigationModePager.collectAsState()
    val pagerNavInverted by viewModel.preferences.pagerNavInverted.collectAsState()
    TapZonesItems(
        selected = navigationModePager,
        onSelect = viewModel.preferences.navigationModePager::set,
        invertMode = pagerNavInverted,
        onSelectInvertMode = viewModel.preferences.pagerNavInverted::set,
    )

    if (isDual) {
        val transitionAnimation by viewModel.preferences.transitionAnimationDual.collectAsState()
        SettingsChipRow(MR.strings.pref_transition_animation_dual) {
            (
                ReaderPreferences.TransitionAnimation.entries - ReaderPreferences.TransitionAnimation.FLIP_LEFT -
                    ReaderPreferences.TransitionAnimation.FLIP_RIGHT
                ).forEach {
                DefaultSkinChoiceChip(
                    selected = it == transitionAnimation,
                    onClick = { viewModel.preferences.transitionAnimationDual.set(it) },
                    text = stringResource(it.titleRes),
                )
            }
        }
        val cutoutMode by viewModel.preferences.cutoutModeDual.collectAsState()
        SettingsChipRow(MR.strings.pref_cutout_mode_dual) {
            ReaderPreferences.CutoutMode.entries.forEach {
                DefaultSkinChoiceChip(
                    selected = it == cutoutMode,
                    onClick = { viewModel.preferences.cutoutModeDual.set(it) },
                    text = stringResource(it.titleRes),
                )
            }
        }
        return
    }

    if (resolved != ReadingMode.WEBTOON && resolved != ReadingMode.CONTINUOUS_VERTICAL) {
        val imageScaleType by viewModel.preferences.imageScaleType.collectAsState()
        SettingsChipRow(MR.strings.pref_image_scale_type) {
            ReaderPreferences.ImageScaleTypeWebGpuViewer.forEach {
                DefaultSkinChoiceChip(
                    selected = ReaderPreferences.ImageScaleType[imageScaleType - 1] == it,
                    onClick = {
                        viewModel.preferences.imageScaleType.set(ReaderPreferences.ImageScaleType.indexOf(it) + 1)
                    },
                    text = stringResource(it),
                )
            }
        }

        val zoomStart by viewModel.preferences.zoomStart.collectAsState()
        SettingsChipRow(MR.strings.pref_zoom_start) {
            ReaderPreferences.ZoomStart.mapIndexed { index, it ->
                DefaultSkinChoiceChip(
                    selected = zoomStart == index + 1,
                    onClick = { viewModel.preferences.zoomStart.set(index + 1) },
                    text = stringResource(it),
                )
            }
        }

        ReaderSettingsSwitch(
            label = stringResource(MR.strings.pref_crop_borders),
            pref = viewModel.preferences.cropBorders,
        )

        ReaderSettingsSwitch(
            label = stringResource(MR.strings.pref_landscape_zoom),
            pref = viewModel.preferences.landscapeZoom,
        )

        ReaderSettingsSwitch(
            label = stringResource(MR.strings.pref_navigate_pan),
            pref = viewModel.preferences.navigateToPan,
        )

        val transitionAnimation by viewModel.preferences.transitionAnimation.collectAsState()
        SettingsChipRow(MR.strings.pref_transition_animation) {
            ReaderPreferences.TransitionAnimation.entries.forEach {
                DefaultSkinChoiceChip(
                    selected = it == transitionAnimation,
                    onClick = { viewModel.preferences.transitionAnimation.set(it) },
                    text = stringResource(it.titleRes),
                )
            }
        }

        val cutoutMode by viewModel.preferences.cutoutMode.collectAsState()
        SettingsChipRow(MR.strings.pref_cutout_mode) {
            ReaderPreferences.CutoutMode.entries.forEach {
                DefaultSkinChoiceChip(
                    selected = it == cutoutMode,
                    onClick = { viewModel.preferences.cutoutMode.set(it) },
                    text = stringResource(it.titleRes),
                )
            }
        }
    }
}
