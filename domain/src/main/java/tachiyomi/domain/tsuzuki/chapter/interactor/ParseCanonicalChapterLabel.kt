package tachiyomi.domain.tsuzuki.chapter.interactor

import dev.zacsweers.metro.Inject
import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapterDecimalFraction
import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapterIdentity
import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapterNumberingKind
import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapterType
import tachiyomi.domain.tsuzuki.chapter.model.ParsedChapterLabel
import java.text.Normalizer
import java.util.Locale

/**
 * Parses source labels into conservative Tsuzuki chapter semantics.
 *
 * This parser recognizes explicit chapter markers, corroborated episode
 * numbers, a number at the start of a label, or a known semantic type. It does not
 * search arbitrary title text for numbers and does not use Mihon's
 * ChapterRecognition implementation.
 */
@Inject
class ParseCanonicalChapterLabel {

    operator fun invoke(rawLabel: String?, numericHint: Number? = null): ParsedChapterLabel =
        execute(rawLabel, numericHint)

    fun execute(rawLabel: String?, numericHint: Number? = null): ParsedChapterLabel {
        val original = rawLabel.orEmpty()
        val trimmed = original.trim()
        val hint = numericHint?.let(::formatNumericHint)
        val normalized = normalize(trimmed)

        if (normalized.isEmpty()) {
            return unknown(original, hint)
        }

        parseSemanticType(normalized)?.let { semantic ->
            return semantic.toParsed(original, hint)
        }

        // WEBTOON-style inventories publish the episode label and a separate
        // number parsed from that label. Require both to agree; a native
        // episode ID, season number or an arbitrary title is not a chapter.
        parseExplicitEpisode(normalized, numericHint)?.let { parsed ->
            return parsed.toParsed(original, hint)
        }

        // Mihon Add-ons commonly prefix the chapter with a volume. Strip only a
        // well-formed volume prefix followed by an explicit chapter marker:
        // "Vol. 3 Ch. 137" is safe, while "Vol. 3 Extra" stays ambiguous.
        val chapterSourceText = LEADING_VOLUME_PREFIX.replaceFirst(normalized, "")
        val hasExplicitChapterPrefix = CHAPTER_PREFIX.find(chapterSourceText) != null
        val chapterText = removeChapterPrefix(chapterSourceText)
        if (hasExplicitChapterPrefix) {
            parseRepeatedChapterNumber(chapterText, numericHint)?.let { parsed ->
                return parsed.toParsed(original, hint)
            }
            parseParenthesizedChapterTitle(chapterText, numericHint)?.let { parsed ->
                return parsed.toParsed(original, hint)
            }
        }
        parsePlaceholderSemantic(chapterText)?.let { semantic ->
            return semantic.toParsed(original, hint)
        }
        parsePartForm(chapterText)?.let { parsed ->
            return parsed.toParsed(original, hint)
        }
        parseNumberForm(chapterText, hasExplicitChapterPrefix)?.let { parsed ->
            return disambiguateCompactVolumeChapter(
                parsed = parsed,
                hasExplicitChapterPrefix = hasExplicitChapterPrefix,
                numericHint = numericHint,
            ).toParsed(original, hint)
        }

        return unknown(original, hint)
    }

    /**
     * Read-only, opt-in preview for exact v2 numbering. This method is NOT used
     * by inventory reconciliation or reading/sync, and never mutates legacy IDs.
     *
     * The chapter marker must be explicit: a bare `9.46` may instead represent
     * volume 9, chapter 46. Numeric hints do not make that interpretation safe.
     */
    fun previewExactNumbering(rawLabel: String?): CanonicalChapterIdentity? {
        val normalized = normalize(rawLabel.orEmpty())
        if (normalized.isEmpty()) return null

        val volumeMarkers = VOLUME_MARKERS.findAll(normalized).toList()
        if (volumeMarkers.size > 1 || volumeMarkers.any { it.value.contains("none") }) return null
        val leadingVolume = LEADING_VOLUME_PREFIX.containsMatchIn(normalized)
        if (volumeMarkers.isNotEmpty() && !leadingVolume) return null

        val chapterSourceText = LEADING_VOLUME_PREFIX.replaceFirst(normalized, "")
        if (!CHAPTER_PREFIX.containsMatchIn(chapterSourceText)) return null
        val chapterText = removeChapterPrefix(chapterSourceText)

        parsePartForm(chapterText)?.let { parsed ->
            return CanonicalChapterIdentity(
                type = CanonicalChapterType.REGULAR,
                baseNumber = parsed.baseNumber,
                part = parsed.part,
                numberingKind = CanonicalChapterNumberingKind.ORDINAL_PART,
            )
        }

        val match = NUMBER_FORM.find(chapterText) ?: return null
        if (!isAllowedRemainder(chapterText.substring(match.range.last + 1).trim())) return null
        val digits = match.groupValues[2].takeIf(String::isNotEmpty) ?: return null
        val fraction = CanonicalChapterDecimalFraction.parse(digits) ?: return null
        val base = match.groupValues[1].toIntOrNull() ?: return null
        return CanonicalChapterIdentity(
            type = CanonicalChapterType.REGULAR,
            baseNumber = base,
            part = fraction.numerator,
            numberingKind = CanonicalChapterNumberingKind.DECIMAL,
            decimalFraction = fraction,
        )
    }

    /** Alias for callers that use the source model's `numberHint` wording. */
    fun parse(rawLabel: String?, numberHint: Number? = null): ParsedChapterLabel =
        execute(rawLabel, numberHint)

    /** Alias retaining the raw-number wording used by inventory adapters. */
    fun executeWithRawNumberHint(rawLabel: String?, rawNumberHint: Number? = null): ParsedChapterLabel =
        execute(rawLabel, rawNumberHint)

    private fun parseSemanticType(normalized: String): SemanticParse? {
        val extra = SPECIAL_PREFIX.find(normalized)
        if (extra != null) {
            val remainder = normalized.substring(extra.range.last + 1).trim()
            if (!isAllowedRemainder(remainder)) return null
            return SemanticParse(
                type = if (extra.groupValues[1] == "extra") {
                    CanonicalChapterType.EXTRA
                } else {
                    CanonicalChapterType.SPECIAL
                },
                baseNumber = extra.groupValues[2].toIntOrNull(),
                part = extra.groupValues[3].toIntOrNull(),
                alphaSuffix = null,
                displayNumber = normalized
                    .replace(Regex("\\s+"), " ")
                    .trim()
                    .replaceFirstChar { it.uppercase(Locale.ROOT) },
                confidence = 1.0,
            )
        }

        val numberedSemantic = NUMBERED_SEMANTIC_PREFIX.find(normalized)
        if (numberedSemantic != null) {
            val remainder = normalized.substring(numberedSemantic.range.last + 1).trim()
            if (!isAllowedRemainder(remainder)) return null
            val type = when (numberedSemantic.groupValues[1]) {
                "prologue", "prologo" -> CanonicalChapterType.PROLOGUE
                else -> CanonicalChapterType.EPILOGUE
            }
            val number = numberedSemantic.groupValues[2].toIntOrNull() ?: return null
            val label = if (type == CanonicalChapterType.PROLOGUE) "Prologue" else "Epilogue"
            return SemanticParse(
                type = type,
                baseNumber = number,
                part = null,
                alphaSuffix = null,
                displayNumber = "$label $number",
                confidence = 1.0,
            )
        }

        val numberedOneShot = NUMBERED_ONE_SHOT_PREFIX.find(normalized)
        if (numberedOneShot != null) {
            val remainder = normalized.substring(numberedOneShot.range.last + 1).trim()
            if (!isAllowedRemainder(remainder)) return null
            val number = numberedOneShot.groupValues[1].toIntOrNull() ?: return null
            return SemanticParse(
                type = CanonicalChapterType.ONESHOT,
                baseNumber = number,
                part = null,
                alphaSuffix = null,
                displayNumber = "One-shot $number",
                confidence = 1.0,
            )
        }

        val oneShot = ONE_SHOT_PREFIX.find(normalized)
        if (oneShot != null) {
            val remainder = normalized.substring(oneShot.range.last + 1).trim()
            if (!isAllowedRemainder(remainder)) return null
            return SemanticParse(
                type = CanonicalChapterType.ONESHOT,
                baseNumber = null,
                part = null,
                alphaSuffix = null,
                displayNumber = "One-shot",
                confidence = 1.0,
            )
        }

        return when {
            startsWithWord(normalized, "prologue") || startsWithWord(normalized, "prologo") ->
                SemanticParse(
                    type = CanonicalChapterType.PROLOGUE,
                    baseNumber = null,
                    part = null,
                    alphaSuffix = null,
                    displayNumber = "Prologue",
                    confidence = 1.0,
                )

            startsWithWord(normalized, "epilogue") || startsWithWord(normalized, "epilogo") ->
                SemanticParse(
                    type = CanonicalChapterType.EPILOGUE,
                    baseNumber = null,
                    part = null,
                    alphaSuffix = null,
                    displayNumber = "Epilogue",
                    confidence = 1.0,
                )

            else -> null
        }
    }

    private fun removeChapterPrefix(normalized: String): String {
        return normalized.replaceFirst(CHAPTER_PREFIX, "").trimStart()
    }

    /** The source may repeat its numeric chapter title after the explicit chapter number. */
    private fun parseRepeatedChapterNumber(normalized: String, numericHint: Number?): NumericParse? {
        val match = REPEATED_INTEGER_CHAPTER.matchEntire(normalized) ?: return null
        if (match.groupValues[1] != match.groupValues[2]) return null
        val number = match.groupValues[1].toIntOrNull()?.takeIf { it in 1..1_000_000 } ?: return null
        val hint = numericHint?.toDouble() ?: return null
        if (!hint.isFinite() || hint != number.toDouble()) return null
        return NumericParse(number, null, null, number.toString(), 1.0)
    }

    /** Treat a parenthesized title like the existing corroborated episode form, not a part or edition. */
    private fun parseParenthesizedChapterTitle(normalized: String, numericHint: Number?): NumericParse? {
        val match = PARENTHESIZED_CHAPTER_TITLE.matchEntire(normalized) ?: return null
        val number = match.groupValues[1].toIntOrNull()?.takeIf { it in 1..1_000_000 } ?: return null
        val hint = numericHint?.toDouble() ?: return null
        if (!hint.isFinite() || hint != number.toDouble()) return null
        val title = match.groupValues[2].trim()
        if (title.firstOrNull()?.isLetter() != true ||
            EPISODE_OR_CHAPTER_MARKER.containsMatchIn(title) ||
            EPISODE_VARIANT_MARKER.containsMatchIn(title) ||
            PARENTHESIZED_UNSAFE_TITLE.containsMatchIn(title) ||
            PARENTHESIZED_COMPACT_VARIANT.containsMatchIn(title)
        ) {
            return null
        }
        return NumericParse(number, null, null, number.toString(), 1.0)
    }

    /**
     * Some sources use chapter number 0 as a placeholder for semantic entries,
     * for example "Ch. 0 - Oneshot". The semantic label is the stronger
     * identity signal and must not collapse into an unrelated regular chapter 0.
     */
    private fun parsePlaceholderSemantic(normalized: String): SemanticParse? {
        val match = ZERO_PLACEHOLDER_SEMANTIC.find(normalized) ?: return null
        return parseSemanticType(match.groupValues[1])
    }

    private fun parsePartForm(normalized: String): NumericParse? {
        val match = PART_FORM.find(normalized) ?: return null
        val remainder = normalized.substring(match.range.last + 1).trim()
        if (!isAllowedRemainder(remainder)) return null
        return NumericParse(
            baseNumber = match.groupValues[1].toIntOrNull() ?: return null,
            part = match.groupValues[2].toIntOrNull() ?: return null,
            alphaSuffix = null,
            displayNumber = "${match.groupValues[1].toInt()} Part ${match.groupValues[2].toInt()}",
            confidence = 1.0,
        )
    }

    private fun parseExplicitEpisode(normalized: String, numericHint: Number?): NumericParse? {
        val match = EXPLICIT_EPISODE.find(normalized) ?: return null
        val number = match.groupValues[1].toIntOrNull() ?: return null
        val hint = numericHint?.toDouble() ?: return null
        if (!hint.isFinite() || hint != number.toDouble()) return null
        val remainder = normalized.substring(match.range.last + 1).trim()
        if (remainder.isNotEmpty()) {
            val title = when {
                remainder.startsWith('-') || remainder.startsWith(':') -> remainder.drop(1).trim()
                remainder.startsWith('(') && remainder.endsWith(')') ->
                    remainder.substring(1, remainder.lastIndex).trim()
                else -> return null
            }
            if (title.firstOrNull()?.isLetter() != true ||
                EPISODE_OR_CHAPTER_MARKER.containsMatchIn(title) ||
                EPISODE_VARIANT_MARKER.containsMatchIn(title)
            ) {
                return null
            }
        }
        return NumericParse(
            baseNumber = number,
            part = null,
            alphaSuffix = null,
            displayNumber = number.toString(),
            confidence = 1.0,
        )
    }

    private fun parseNumberForm(normalized: String, hasExplicitChapterPrefix: Boolean): NumericParse? {
        val match = NUMBER_FORM.find(normalized) ?: return null
        val remainder = normalized.substring(match.range.last + 1).trim()
        if (!isAllowedRemainder(remainder)) return null

        val baseNumber = match.groupValues[1].toIntOrNull() ?: return null
        val decimalPart = match.groupValues[2].takeIf(String::isNotEmpty)
        val suffix = match.groupValues[3].takeIf(String::isNotEmpty)
        // ChapterIdentity persists only the integer part, not its decimal scale.
        // "12.05" and "12.5" would both map to part=5. Reject scale-sensitive
        // labels until decimal precision can be stored and migrated losslessly.
        if (decimalPart != null && decimalPart.length > 1 && decimalPart.startsWith('0')) return null
        val part = decimalPart?.toIntOrNull()
        if (decimalPart != null && part == null) return null
        val display = buildString {
            append(baseNumber)
            when {
                decimalPart != null -> append('.').append(part)
                suffix != null -> append(suffix)
            }
        }
        return NumericParse(
            baseNumber = baseNumber,
            part = part,
            alphaSuffix = suffix,
            displayNumber = display,
            confidence = when {
                decimalPart != null && decimalPart.length > 1 -> 0.80
                hasExplicitChapterPrefix -> 1.0
                else -> 0.95
            },
        )
    }

    private fun disambiguateCompactVolumeChapter(
        parsed: NumericParse,
        hasExplicitChapterPrefix: Boolean,
        numericHint: Number?,
    ): NumericParse {
        val compactChapter = parsed.part ?: return parsed
        if (hasExplicitChapterPrefix || parsed.alphaSuffix != null || compactChapter < 10) {
            return parsed
        }

        val hint = numericHint?.toDouble() ?: return parsed
        if (!hint.isFinite() || hint < 0.0 || hint > Int.MAX_VALUE.toDouble() || hint % 1.0 != 0.0) {
            return parsed
        }

        val hintedChapter = hint.toInt()
        if (hintedChapter != compactChapter || hintedChapter == parsed.baseNumber) {
            return parsed
        }

        // Some Mihon sources expose compact labels such as "9.46" for
        // volume 9 / chapter 46 while their parsed chapter_number is 46.
        // The hint is used only to disambiguate this already-numbered label;
        // it never fabricates an identity for an otherwise unknown label.
        return NumericParse(
            baseNumber = hintedChapter,
            part = null,
            alphaSuffix = null,
            displayNumber = hintedChapter.toString(),
            confidence = maxOf(parsed.confidence, 0.95),
        )
    }

    private fun isAllowedRemainder(remainder: String): Boolean {
        if (remainder.isEmpty()) return true
        // A chapter title may follow a parsed number, but another bare number
        // or a malformed second part is ambiguous and must not be discarded.
        if (remainder.matches(AMBIGUOUS_PART_REMAINDER)) return false
        return remainder.matches(TRAILING_TITLE)
    }

    private fun unknown(rawLabel: String, numericHint: String?): ParsedChapterLabel {
        val identity = CanonicalChapterIdentity(type = CanonicalChapterType.UNKNOWN)
        val normalizedRaw = normalize(rawLabel)
        val sortKey = buildString {
            append(identity.sortKey)
            append('|')
            append(normalizedRaw)
        }
        return ParsedChapterLabel(
            rawLabel = rawLabel,
            displayNumber = rawLabel.trim(),
            type = CanonicalChapterType.UNKNOWN,
            baseNumber = null,
            part = null,
            alphaSuffix = null,
            confidence = 0.0,
            identity = identity,
            sortKey = sortKey,
            numericHint = numericHint,
        )
    }

    private data class SemanticParse(
        val type: CanonicalChapterType,
        val baseNumber: Int?,
        val part: Int?,
        val alphaSuffix: String?,
        val displayNumber: String,
        val confidence: Double,
    ) {
        fun toParsed(rawLabel: String, numericHint: String?): ParsedChapterLabel {
            val identity = CanonicalChapterIdentity(type, baseNumber, part, alphaSuffix)
            return ParsedChapterLabel(
                rawLabel = rawLabel,
                displayNumber = displayNumber,
                type = type,
                baseNumber = baseNumber,
                part = part,
                alphaSuffix = alphaSuffix,
                confidence = confidence,
                identity = identity,
                sortKey = identity.sortKey,
                numericHint = numericHint,
            )
        }
    }

    private data class NumericParse(
        val baseNumber: Int,
        val part: Int?,
        val alphaSuffix: String?,
        val displayNumber: String,
        val confidence: Double,
    ) {
        fun toParsed(rawLabel: String, numericHint: String?): ParsedChapterLabel {
            val identity = CanonicalChapterIdentity(
                type = CanonicalChapterType.REGULAR,
                baseNumber = baseNumber,
                part = part,
                alphaSuffix = alphaSuffix,
            )
            return ParsedChapterLabel(
                rawLabel = rawLabel,
                displayNumber = displayNumber,
                type = CanonicalChapterType.REGULAR,
                baseNumber = baseNumber,
                part = part,
                alphaSuffix = alphaSuffix,
                confidence = confidence,
                identity = identity,
                sortKey = identity.sortKey,
                numericHint = numericHint,
            )
        }
    }

    private companion object {
        // Accent-free forms are used because input is normalized before matching.
        // MangaDex builds chapter names like "Vol.1 Ch.1", while other sources
        // may insert spaces or use a nonnumeric volume marker.
        val LEADING_VOLUME_PREFIX = Regex(
            "^vol(?:ume)?\\.?\\s*(?:\\d+|none)(?:\\s*[-:|/]\\s*|\\s+)" +
                "(?=(?:ch(?:apter)?|capitulo)\\s*\\.?\\s*\\d)",
        )
        val CHAPTER_PREFIX = Regex("^(?:ch(?:apter)?|capitulo)\\s*\\.?\\s*")
        val REPEATED_INTEGER_CHAPTER = Regex("^(\\d{1,7})\\s+(\\d{1,7})$")
        val PARENTHESIZED_CHAPTER_TITLE = Regex("^(\\d{1,7})\\s+\\(([^()]*)\\)$")
        val PARENTHESIZED_UNSAFE_TITLE = Regex(
            "\\b(?:one\\s*-?\\s*shot|deleted|bonus|omake|interlude|side\\s*story|" +
                "notice|announcement|preview|volume|vol|tomo)\\b",
        )
        val PARENTHESIZED_COMPACT_VARIANT = Regex("\\b(?:s|t|pt|part|parte|vol|volume|tomo)\\.?\\s*#?\\d")
        val VOLUME_MARKERS = Regex("\\bvol(?:ume)?\\.?\\s*(?:\\d+|none)\\b")
        val ZERO_PLACEHOLDER_SEMANTIC = Regex("^0(?:[.]0+)?\\s*[-:]\\s*(.+)$")
        val SPECIAL_PREFIX =
            Regex("^(extra|special|especial)(?:\\s+|\\s*[:.-]\\s*)(\\d+)?(?:\\s+(?:part|pt)\\s+(\\d+))?")
        val NUMBERED_SEMANTIC_PREFIX =
            Regex("^(prologue|prologo|epilogue|epilogo)(?:\\s+|\\s*[:.-]\\s*)(\\d+)")
        val NUMBERED_ONE_SHOT_PREFIX = Regex("^one\\s*-?\\s*shot(?:\\s+|\\s*[:.-]\\s*)(\\d+)")
        val ONE_SHOT_PREFIX = Regex("^one\\s*-?\\s*shot")
        val EXPLICIT_EPISODE = Regex("^(?:episode|episodio|ep\\.?)\\s*#?\\s*(\\d{1,6})(?=$|\\s|[-:(])")
        val EPISODE_VARIANT_MARKER = Regex(
            "\\b(?:season|temporada|volume|vol|part|parte|extra|special|especial|prologue|prologo|epilogue|epilogo)\\b",
        )
        val EPISODE_OR_CHAPTER_MARKER = Regex("\\b(?:episode|episodio|ep|chapter|capitulo|ch|cap)\\.?\\s*#?\\s*\\d")
        val PART_FORM = Regex("^(\\d+)\\s+(?:part|pt)\\s+(\\d+)")
        val NUMBER_FORM = Regex("^(\\d+)(?:[.]((?:\\d+))|[.]?([a-z]))?(?=$|\\s|[-:–—])")
        val AMBIGUOUS_PART_REMAINDER = Regex("^(?:part|pt)\\s+\\d+.*")
        val TRAILING_TITLE = Regex("^(?:[-:–—:]\\s*[^0-9].*|[a-z].*)$")

        fun normalize(value: String): String {
            return Normalizer.normalize(value, Normalizer.Form.NFD)
                .replace("\\p{M}+".toRegex(), "")
                .lowercase(Locale.ROOT)
                .replace('–', '-')
                .replace('—', '-')
                .replace(Regex("\\s+"), " ")
                .trim()
        }

        fun startsWithWord(value: String, word: String): Boolean {
            return value == word || value.startsWith("$word ") || value.startsWith("$word:") ||
                value.startsWith("$word-")
        }

        fun formatNumericHint(number: Number): String? {
            val text = number.toString().trim()
            if (text.isEmpty()) return null
            if (!text.contains('.')) return text
            return text.trimEnd('0').trimEnd('.').ifEmpty { "0" }
        }
    }
}
