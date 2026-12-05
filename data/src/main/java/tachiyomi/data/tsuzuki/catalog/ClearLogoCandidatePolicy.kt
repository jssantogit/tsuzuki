package tachiyomi.data.tsuzuki.catalog

import java.text.Normalizer
import java.util.Locale

internal object ClearLogoCandidatePolicy {

    private val logoMarker = Regex("\\blogo\\b", RegexOption.IGNORE_CASE)
    private val adaptationMarker = Regex(
        "\\b(anime|television series|tv series|movie|film|season [0-9])\\b",
        RegexOption.IGNORE_CASE,
    )
    private val englishVariant = Regex(
        "\\b(english|international|international anglophone|anglophone|romanized|romanised|latin)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val portugueseVariant = Regex(
        "\\b(portuguese|português|brazilian|brasileiro)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val nativeVariant = Regex(
        "\\b(japanese|jpn|katakana|kanji|chinese|korean|native language|original language)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val datedTitleSuffix = Regex("[\\s_-]+(?:19|20)\\d{2}(?:\\d{2}(?:\\d{2})?)?$")
    private val trailingLocationSuffix = Regex("[\\s_-]+in[\\s_-]+japan$", RegexOption.IGNORE_CASE)
    private val trailingParenthesizedVariantSuffix = Regex(
        "\\s*\\((manga|manhwa|manhua|webtoon|english|latin|portuguese|português|brazilian|brasileiro|japanese|international|international anglophone|anglophone|romanized|romanised|white|black|jpn)\\)$",
        RegexOption.IGNORE_CASE,
    )
    private val trailingVariantSuffix = Regex(
        "[\\s_-]+(manga|manhwa|manhua|webtoon|english|latin|portuguese|português|brazilian|brasileiro|japanese|international|international anglophone|anglophone|romanized|romanised|white|black|jpn)$",
        RegexOption.IGNORE_CASE,
    )
    private val trailingLogoSuffix = Regex("[\\s_-]+logo$", RegexOption.IGNORE_CASE)
    private val leadingLogoPrefix = Regex("^logo(?:\\s+of)?[\\s_-]+", RegexOption.IGNORE_CASE)

    private val nativeLogoDescription = Regex(
        """(?i)\b(?:japanese|chinese|korean|kanji|katakana|hiragana)\s+(?:language\s+)?(?:logo|version|variant)\b""" +
            """|\blogo\s+in\s+(?:japanese|chinese|korean)\b""",
    )
    private val nativeLogoCategory = Regex(
        """(?i)\b(?:japanese|chinese|korean)[ -]language\b|\b(?:japanese|chinese|korean) logos with\b""" +
            """|\b(?:kanji|katakana|hiragana)\b""",
    )

    fun isReadableVariant(
        fileTitle: String,
        description: String = "",
        categories: List<String> = emptyList(),
    ): Boolean {
        val title = fileTitle.substringBeforeLast('.')
        val hasLatinLetters = title.any { character ->
            character.isLetter() &&
                Character.UnicodeScript.of(character.code) == Character.UnicodeScript.LATIN
        }
        val hasNativeScript = title.any { character ->
            when (Character.UnicodeScript.of(character.code)) {
                Character.UnicodeScript.HAN,
                Character.UnicodeScript.HIRAGANA,
                Character.UnicodeScript.KATAKANA,
                Character.UnicodeScript.HANGUL,
                -> true
                else -> false
            }
        }
        return hasLatinLetters && !nativeVariant.containsMatchIn(title) && !hasNativeScript &&
            !nativeLogoDescription.containsMatchIn(description) && categories.none(nativeLogoCategory::containsMatchIn)
    }

    fun <T> preferReadableVariants(
        candidates: List<T>,
        fileTitle: (T) -> String,
    ): List<T> {
        val readable = candidates.filter { isReadableVariant(fileTitle(it)) }
        return readable
    }

    fun score(
        fileTitle: String,
        description: String,
        categories: List<String>,
        workLabels: List<String>,
    ): Int? {
        val cleanDescription = ClearLogoMetadataPolicy.plainText(description)
        val titleAndDescription = "$fileTitle $cleanDescription"
        if (!logoMarker.containsMatchIn(fileTitle) && !logoMarker.containsMatchIn(cleanDescription)) return null

        val explicitMangaEvidence = ClearLogoMetadataPolicy.hasMangaEvidence(cleanDescription, categories)
        val normalizedLabels = workLabels.map(::normalize).filter(String::isNotBlank).toSet()
        val exactWorkCategory = categories.any { category ->
            val name = category.removePrefix("Category:").trim()
            normalize(name) in normalizedLabels ||
                normalize(name.replace(Regex("(?i)^logos? of | logos?$"), "")) in normalizedLabels
        }
        val exactWorkTitle = normalizedFileTitleCandidates(fileTitle).any(normalizedLabels::contains)
        if (!exactWorkTitle) return null
        if (!explicitMangaEvidence && !exactWorkCategory) return null
        if (adaptationMarker.containsMatchIn(titleAndDescription)) return null

        var score = 0
        if (explicitMangaEvidence) score += 100
        if (exactWorkCategory) score += 80
        if (logoMarker.containsMatchIn(fileTitle)) score += 20

        val hasLatinLetters = titleAndDescription.any { character ->
            character.isLetter() &&
                Character.UnicodeScript.of(character.code) == Character.UnicodeScript.LATIN
        }
        val hasNativeScript = titleAndDescription.any { character ->
            when (Character.UnicodeScript.of(character.code)) {
                Character.UnicodeScript.HAN,
                Character.UnicodeScript.HIRAGANA,
                Character.UnicodeScript.KATAKANA,
                Character.UnicodeScript.HANGUL,
                -> true
                else -> false
            }
        }
        if (englishVariant.containsMatchIn(titleAndDescription)) score += 80
        if (portugueseVariant.containsMatchIn(titleAndDescription)) score += 75
        if (hasLatinLetters) score += 35
        if (nativeVariant.containsMatchIn(titleAndDescription) || hasNativeScript) score -= 80
        return score
    }

    private fun normalizedFileTitleCandidates(fileTitle: String): Set<String> {
        var title = fileTitle.substringBeforeLast('.').replace('_', ' ').trim()
        val candidates = linkedSetOf<String>()
        while (title.isNotBlank()) {
            normalize(title).takeIf(String::isNotBlank)?.let(candidates::add)

            val withoutDate = datedTitleSuffix.replace(title, "").trim()
            if (withoutDate != title) {
                title = withoutDate
                continue
            }

            val withoutLocation = trailingLocationSuffix.replace(title, "").trim()
            if (withoutLocation != title) {
                title = withoutLocation
                continue
            }

            val withoutParenthesizedVariant = trailingParenthesizedVariantSuffix.replace(title, "").trim()
            if (withoutParenthesizedVariant != title) {
                title = withoutParenthesizedVariant
                continue
            }

            val withoutVariant = trailingVariantSuffix.replace(title, "").trim()
            if (withoutVariant != title) {
                title = withoutVariant
                continue
            }

            val withoutLogo = trailingLogoSuffix.replace(title, "").trim()
            if (withoutLogo != title) {
                title = withoutLogo
                continue
            }

            val withoutLeadingLogo = leadingLogoPrefix.replace(title, "").trim()
            if (withoutLeadingLogo != title) {
                title = withoutLeadingLogo
                continue
            }

            break
        }
        return candidates
    }

    private fun normalize(value: String): String = Normalizer.normalize(
        value.trim(),
        Normalizer.Form.NFKC,
    ).lowercase(Locale.ROOT).replace('×', 'x').replace(Regex("[^\\p{L}\\p{N}]"), "")
}
