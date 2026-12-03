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
        "\\b(english|international|romanized|romanised|latin)\\b",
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
    private val removableTitleMarkers = Regex(
        "\\b(logo|manga|manhwa|manhua|webtoon|english|portuguese|português|brazilian|brasileiro|japanese|international|romanized|romanised|white|black|in japan|jpn)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val datedTitleSuffix = Regex("[\\s_-]+(?:19|20)\\d{2}(?:\\d{2}(?:\\d{2})?)?$")

    fun isReadableVariant(fileTitle: String): Boolean {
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
        return hasLatinLetters && !nativeVariant.containsMatchIn(title) && !hasNativeScript
    }

    fun <T> preferReadableVariants(
        candidates: List<T>,
        fileTitle: (T) -> String,
    ): List<T> {
        val readable = candidates.filter { isReadableVariant(fileTitle(it)) }
        return readable.ifEmpty { candidates }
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
            normalize(category.removePrefix("Category:")) in normalizedLabels
        }
        val titleWithoutDate = datedTitleSuffix.replace(fileTitle.substringBeforeLast('.'), "")
        val normalizedFileTitle = normalize(
            removableTitleMarkers.replace(titleWithoutDate, " "),
        )
        val exactWorkTitle = normalizedFileTitle in normalizedLabels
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

    private fun normalize(value: String): String = Normalizer.normalize(
        value.trim(),
        Normalizer.Form.NFKC,
    ).lowercase(Locale.ROOT).replace(Regex("[^\\p{L}\\p{N}]"), "")
}
