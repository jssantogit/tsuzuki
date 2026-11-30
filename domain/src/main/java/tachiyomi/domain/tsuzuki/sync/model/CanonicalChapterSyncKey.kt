package tachiyomi.domain.tsuzuki.sync.model

import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapter
import tachiyomi.domain.tsuzuki.chapter.model.ChapterVariant

data class CanonicalChapterSyncKey(
    val canonicalTitleId: String,
    val chapterKey: String,
) {
    init {
        require(canonicalTitleId.isNotBlank()) { "Canonical title ID must not be blank" }
        require(chapterKey.isNotBlank()) { "Canonical chapter sync key must not be blank" }
    }

    val recordId: String
        get() = lengthPrefixed(canonicalTitleId) + lengthPrefixed(chapterKey)

    companion object {
        fun from(
            chapter: CanonicalChapter,
            stableEvidenceKey: String? = null,
        ): CanonicalChapterSyncKey? {
            // v1 sync cannot interpret exact fractional scales or ordinal kinds.
            // Keep new v2 rows local until both export and import are versioned.
            if (chapter.numberingKind != null || chapter.supplementalIdentity != null) return null
            val identity = chapter.identity
            val chapterKey = when {
                // A semantic type without a chapter number (Extra, One-shot,
                // etc.) does not identify a unique release across providers.
                identity.isNumbered -> {
                    "identity:${identity.sortKey}"
                }
                !stableEvidenceKey.isNullOrBlank() -> {
                    "evidence:${stableEvidenceKey.trim()}"
                }
                else -> return null
            }

            return CanonicalChapterSyncKey(
                canonicalTitleId = chapter.canonicalTitleId,
                chapterKey = chapterKey,
            )
        }

        /**
         * Opt-in portable v2 key encoder. This is NOT yet used by the live sync
         * adapter: mixed v1/v2 clients require a negotiated document rollout.
         * Every field is length-delimited and no local chapter UUID is encoded.
         */
        fun fromVersion2(
            chapter: CanonicalChapter,
            stableEvidenceKey: String? = null,
        ): CanonicalChapterSyncKey? {
            if (chapter.supplementalIdentity != null) return null
            val identity = chapter.identity
            fun nullableSegment(value: String?): String = value?.let { "+$it" } ?: "-"

            val chapterKey = when {
                identity.isNumbered -> {
                    val pieces = listOf(
                        identity.type.name,
                        nullableSegment(identity.baseNumber?.toString()),
                        nullableSegment(identity.part?.toString()),
                        nullableSegment(identity.alphaSuffix),
                        nullableSegment(identity.numberingKind?.name),
                        nullableSegment(identity.decimalFraction?.numerator?.toString()),
                        nullableSegment(identity.decimalFraction?.scale?.toString()),
                        nullableSegment(chapter.volume?.toString()),
                    )
                    "identity-v2:" + pieces.joinToString(separator = "") { lengthPrefixed(it) }
                }
                !stableEvidenceKey.isNullOrBlank() -> {
                    "evidence-v2:" + lengthPrefixed(stableEvidenceKey.trim())
                }
                else -> return null
            }
            return CanonicalChapterSyncKey(
                canonicalTitleId = chapter.canonicalTitleId,
                chapterKey = chapterKey,
            )
        }

        private fun lengthPrefixed(value: String): String =
            "${value.length}:$value"
    }
}

object CanonicalVariantSyncKey {
    fun from(variant: ChapterVariant): String? {
        if (variant.sourceId == 0L || variant.sourceChapterId.isBlank()) return null
        return buildString {
            append("source:")
            append(variant.sourceId)
            append(':')
            append(variant.sourceChapterId.length)
            append(':')
            append(variant.sourceChapterId)
        }
    }
}

object ChapterEvidenceSyncKey {
    fun from(
        producerKind: String,
        producerId: String,
        externalChapterKey: String,
    ): String {
        require(producerKind.isNotBlank()) { "Evidence producer kind must not be blank" }
        require(producerId.isNotBlank()) { "Evidence producer ID must not be blank" }
        require(externalChapterKey.isNotBlank()) { "External chapter key must not be blank" }

        return buildString {
            append(producerKind)
            append(':')
            append(producerId.length)
            append(':')
            append(producerId)
            append(':')
            append(externalChapterKey.length)
            append(':')
            append(externalChapterKey)
        }
    }
}
