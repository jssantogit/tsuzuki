package tachiyomi.domain.tsuzuki.chapter.evidence

/**
 * Interpret legacy MangaDot Host labels which combined two independently
 * retained fields. Never rewrite the raw label, title, number or observation
 * time. Unknown upload tags, inconsistent ordinals and semantic variants keep
 * their original conservative parsing.
 */
internal fun ChapterEvidence.canonicalParsingLabel(): String {
    if (producerKind != ProducerKind.PROVIDER ||
        authority != ChapterEvidenceAuthority.PROVIDER_PROVISIONAL ||
        !LEGACY_MANGADOT_KEY.matches(externalChapterKey.orEmpty())
    ) {
        return rawLabel
    }
    val number = rawNumber ?: return rawLabel
    if (!number.isFinite() || number < 0 || number > 1_000_000 || number != number.toLong().toDouble()) {
        return rawLabel
    }
    val originalTitle = title ?: return rawLabel
    val integer = number.toLong()
    // All three fields must corroborate the exact old serialization.
    if (rawLabel != "Ch. $integer $originalTitle") return rawLabel
    if (integer > 0 && originalTitle.equals("(1r0n)", ignoreCase = true)) return "Ch. $integer"
    val repeated = LEGACY_REPEATED_ORDINAL.matchEntire(originalTitle) ?: return rawLabel
    if (repeated.groupValues[1].toLongOrNull() != integer) return rawLabel
    val name = repeated.groupValues[2].trim()
    if (integer == 0L && name.equals("Prologue", ignoreCase = true)) return "Ch. 0 - Prologue"
    if (integer <= 0 || name.firstOrNull()?.isLetter() != true ||
        LEGACY_AMBIGUOUS_TITLE.containsMatchIn(name) || LEGACY_EMBEDDED_NUMBER.containsMatchIn(name) ||
        name.contains("[deleted]", ignoreCase = true)
    ) {
        return rawLabel
    }
    return "Ch. $integer - $name"
}

private val LEGACY_MANGADOT_KEY = Regex("mangadot:(?:uploads|chapters):[1-9][0-9]{0,15}")
private val LEGACY_REPEATED_ORDINAL = Regex("^(\\d{1,6})\\.\\s+(.+)$")
private val LEGACY_AMBIGUOUS_TITLE = Regex(
    "^(?:part|pt|volume|vol|season|extra|special|prologue|epilogue|one.?shot|bonus|omake|" +
        "interlude|side\\s+story|notice|announcement|preview)\\b",
    RegexOption.IGNORE_CASE,
)
private val LEGACY_EMBEDDED_NUMBER = Regex(
    "\\b(?:chapter|ch|episode|ep|part|pt|volume|vol|season)\\.?\\s*#?\\d",
    RegexOption.IGNORE_CASE,
)
