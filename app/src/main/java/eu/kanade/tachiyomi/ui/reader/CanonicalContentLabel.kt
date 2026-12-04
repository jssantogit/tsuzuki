package eu.kanade.tachiyomi.ui.reader

import tachiyomi.domain.tsuzuki.content.ContentOption

/** An explicit active source label for both manually and automatically resolved chapters. */
internal fun canonicalContentLabel(
    sourceName: String?,
    option: ContentOption?,
    fallbackLabel: String,
): String = listOfNotNull(
    sourceName?.trim()?.takeIf(String::isNotBlank)
        ?: option?.addonId?.value?.takeIf(String::isNotBlank)
        ?: fallbackLabel,
    option?.language?.takeIf(String::isNotBlank),
    option?.scanlationGroup?.takeIf(String::isNotBlank),
).joinToString(" · ")
