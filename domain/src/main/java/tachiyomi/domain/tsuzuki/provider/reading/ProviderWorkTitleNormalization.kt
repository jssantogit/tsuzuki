package tachiyomi.domain.tsuzuki.provider.reading

import java.text.Normalizer

/**
 * Complete source titles use the same canonical Unicode equivalence in the
 * work portfolio and HID selector. Do not drop punctuation, accents, kana
 * voicing, edition qualifiers or words to create title matches.
 */
internal fun normalizeProviderWorkTitle(value: String): String =
    Normalizer.normalize(value, Normalizer.Form.NFC)
        .replace('’', '\'').replace('‘', '\'').replace('ʼ', '\'')
        .trim().lowercase().replace(PROVIDER_TITLE_WHITESPACE, " ")

private val PROVIDER_TITLE_WHITESPACE = Regex("\\s+")
