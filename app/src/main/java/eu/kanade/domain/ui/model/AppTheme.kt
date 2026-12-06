package eu.kanade.domain.ui.model

import dev.icerock.moko.resources.StringResource
import tachiyomi.i18n.MR

enum class AppTheme(val titleRes: StringResource?) {
    DEFAULT(MR.strings.tsuzuki_visual_preset_name),
    PROGRESSIVE_BLUR(MR.strings.tsuzuki_preset_progressive_blur_name),

    // Retired identifiers remain readable for preference/backup migration; never expose them in the UI.
    MONET(null),
    CATPPUCCIN(null),
    GREEN_APPLE(null),
    LAVENDER(null),
    MIDNIGHT_DUSK(null),
    NORD(null),
    STRAWBERRY_DAIQUIRI(null),
    TAKO(null),
    TEALTURQUOISE(null),
    TIDAL_WAVE(null),
    YINYANG(null),
    YOTSUBA(null),
    TOKYONIGHT(null),
    MONOCHROME(null),

    // Deprecated
    DARK_BLUE(null),
    HOT_PINK(null),
    BLUE(null),
    ;

    fun supported(): AppTheme = if (titleRes != null) this else DEFAULT

    companion object {
        fun fromStored(value: String): AppTheme = entries.firstOrNull { it.name == value }?.supported() ?: DEFAULT
    }
}
