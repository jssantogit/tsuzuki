package tachiyomi.data.tsuzuki.catalog

import java.text.Normalizer
import java.util.Locale

internal object ClearLogoCandidatePolicy {

    private val logoMarker = Regex("\\blogos?\\b", RegexOption.IGNORE_CASE)
    private val adaptationMarker = Regex(
        "\\b(anime|television series|tv series|movie|film|season [0-9])\\b",
        RegexOption.IGNORE_CASE,
    )
    private val englishVariant = Regex(
        "\\b(english|international|international anglophone|anglophone|romanized|romanised|romaji|latin)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val portugueseVariant = Regex(
        "\\b(portuguese|português|brazilian|brasileiro)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val forbiddenJapaneseScriptMarker = Regex(
        "\\b(kanji|katakana|hiragana|furigana)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val datedTitleSuffix = Regex("[\\s_-]+(?:19|20)\\d{2}(?:\\d{2}(?:\\d{2})?)?$")
    private val trailingLocationSuffix = Regex("[\\s_-]+in[\\s_-]+japan$", RegexOption.IGNORE_CASE)
    private val trailingParenthesizedVariantSuffix = Regex(
        "\\s*\\((manga|manhwa|manhua|webtoon|english|latin|portuguese|português|brazilian|brasileiro|japanese|international|international anglophone|anglophone|romanized|romanised|romaji|white|black|jpn)\\)$",
        RegexOption.IGNORE_CASE,
    )
    private val trailingVariantSuffix = Regex(
        "[\\s_-]+(manga|manhwa|manhua|webtoon|english|latin|portuguese|português|brazilian|brasileiro|japanese|international|international anglophone|anglophone|romanized|romanised|romaji|white|black|jpn)$",
        RegexOption.IGNORE_CASE,
    )
    private val trailingLogoVersionSuffix = Regex(
        "([\\s_-]+logo)[\\s_-]+v(?:ersion)?\\s*[0-9]{1,2}$",
        RegexOption.IGNORE_CASE,
    )
    private val trailingLogoSuffix = Regex("[\\s_-]+logo$", RegexOption.IGNORE_CASE)
    private val leadingLogoPrefix = Regex("^logo(?:\\s+of)?[\\s_-]+", RegexOption.IGNORE_CASE)

    // These files have romanized filenames, but their artwork visibly contains Japanese scripts.
    private val knownJapaneseScriptArtworkSha1 = setOf(
        "8e3a06eb08ce6da4dbefed6335ec9260cbafa9ce", // Hunter x hunter.png
        "bdd144b107bdf078373c51f61806895c5f34044e", // Chainsaw Man (Japanese) logo.svg
        "5d030878e1a19fbc0a46bb02ab112f64a796e3ab", // Chainsaw Man Japanese logo with red outline.png
        "4c8bad0a9a7f8e387b12bad04ee1f28e122c017a", // Death Note logo.svg (katakana revision)
        "eba506aca58ee700ac9cb43ba1cbc606bd8dd785", // Jujutsu Kaisen (Japanese) logo.svg
        "63f4a434d9f137bbfdc0c530b541ab16c096ac6b", // Demon Slayer logo.svg
        "6d2830c9c1cd624b1a9052534dae9970ca799c88", // Dragon Ball manga 1st Japanese edition logo.svg
    )

    fun isReadableVariant(
        fileTitle: String,
        description: String = "",
        categories: List<String> = emptyList(),
        imageSha1: String? = null,
    ): Boolean {
        if (imageSha1?.lowercase(Locale.ROOT) in knownJapaneseScriptArtworkSha1) return false
        val searchableMetadata = "$fileTitle $description ${categories.joinToString(" ")}"
        // Latin variants receive a ranking bonus in score(); only Japanese scripts are disqualifying.
        return !containsForbiddenJapaneseScript(searchableMetadata)
    }

    private fun containsForbiddenJapaneseScript(value: String): Boolean =
        forbiddenJapaneseScriptMarker.containsMatchIn(value) ||
            value.any { character ->
                when (Character.UnicodeScript.of(character.code)) {
                    Character.UnicodeScript.HAN,
                    Character.UnicodeScript.HIRAGANA,
                    Character.UnicodeScript.KATAKANA,
                    -> true
                    else -> false
                }
            }

    fun <T> preferReadableVariants(
        candidates: List<T>,
        fileTitle: (T) -> String,
    ): List<T> {
        return candidates.filter { isReadableVariant(fileTitle(it)) }
    }

    fun score(
        fileTitle: String,
        description: String,
        categories: List<String>,
        workLabels: List<String>,
    ): Int? {
        val cleanDescription = ClearLogoMetadataPolicy.plainText(description)
        val titleAndDescription = "$fileTitle $cleanDescription"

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

        val hasLogoEvidence = logoMarker.containsMatchIn(fileTitle) ||
            logoMarker.containsMatchIn(cleanDescription) ||
            (exactWorkCategory && categories.any { category -> logoMarker.containsMatchIn(category) })
        if (!hasLogoEvidence) return null
        if (adaptationMarker.containsMatchIn(titleAndDescription)) return null

        var score = 0
        if (explicitMangaEvidence) score += 100
        if (exactWorkCategory) score += 80
        if (logoMarker.containsMatchIn(fileTitle)) score += 20

        val hasLatinLetters = titleAndDescription.any { character ->
            character.isLetter() &&
                Character.UnicodeScript.of(character.code) == Character.UnicodeScript.LATIN
        }
        val hasForbiddenJapaneseScript = containsForbiddenJapaneseScript(titleAndDescription)
        if (englishVariant.containsMatchIn(titleAndDescription)) score += 80
        if (portugueseVariant.containsMatchIn(titleAndDescription)) score += 75
        if (hasLatinLetters) score += 35
        if (hasForbiddenJapaneseScript) score -= 80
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

            val withoutLogoVersion = trailingLogoVersionSuffix.replace(title) { it.groupValues[1] }.trim()
            if (withoutLogoVersion != title) {
                title = withoutLogoVersion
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
