package tachiyomi.domain.tsuzuki.reader.model

import tachiyomi.domain.tsuzuki.addon.AddonId
import tachiyomi.domain.tsuzuki.content.ContentOption
import tachiyomi.domain.tsuzuki.provider.reading.ProviderChapterReadingOption

sealed interface CanonicalReaderPreparation {

    data class Ready(
        val canonicalChapterId: String,
        val target: PreparedChapterContent,
        val usedFallback: Boolean,
        val selectedOption: ContentOption? = null,
        val selectedProviderOption: ProviderChapterReadingOption? = null,
    ) : CanonicalReaderPreparation

    data class SelectionRequired(
        val canonicalTitleId: String,
        val canonicalChapterId: String,
        val options: List<ContentOption>,
        val preferredAddonId: AddonId?,
        val preferredUnavailable: Boolean,
    ) : CanonicalReaderPreparation

    /** Work confirmed; ambiguous or stale saved release requires explicit user intent. */
    data class ProviderEditionConfirmationRequired(
        val canonicalTitleId: String,
        val canonicalChapterId: String,
        val candidateCount: Int,
    ) : CanonicalReaderPreparation {
        init {
            require(canonicalTitleId.isNotBlank())
            require(canonicalChapterId.isNotBlank())
            require(candidateCount >= 1)
        }
    }

    data class Unavailable(
        val canonicalChapterId: String,
    ) : CanonicalReaderPreparation

    data class Failed(
        val canonicalChapterId: String,
        val error: Throwable,
    ) : CanonicalReaderPreparation
}
