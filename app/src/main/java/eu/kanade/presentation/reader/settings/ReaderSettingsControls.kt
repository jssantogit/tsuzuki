package eu.kanade.presentation.reader.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import eu.kanade.presentation.more.settings.widget.SliderPreferenceWidget
import eu.kanade.presentation.more.settings.widget.SwitchPreferenceWidget
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.toggle
import tachiyomi.presentation.core.util.collectAsState

/** Reader settings share the app's canonical widgets while retaining preference ownership. */
@Composable
internal fun ReaderSettingsSwitch(label: String, pref: Preference<Boolean>) {
    val checked by pref.collectAsState()
    SwitchPreferenceWidget(
        title = label,
        checked = checked,
        onCheckedChanged = { pref.toggle() },
    )
}

@Composable
internal fun ReaderSettingsSlider(
    value: Int,
    valueRange: IntProgression,
    label: String,
    onChange: (Int) -> Unit,
    steps: Int = with(valueRange) { (last - first) - 1 },
    valueString: String = value.toString(),
) {
    SliderPreferenceWidget(
        value = value,
        valueRange = valueRange,
        steps = steps,
        title = label,
        subtitle = null,
        valueString = valueString,
        onValueChange = onChange,
    )
}
