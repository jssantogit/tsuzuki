package tachiyomi.domain.tsuzuki.provider.reading

import tachiyomi.domain.tsuzuki.chapter.evidence.ChapterEvidence
import tachiyomi.domain.tsuzuki.chapter.evidence.ChapterEvidenceAuthority
import tachiyomi.domain.tsuzuki.chapter.evidence.ProducerKind
import tachiyomi.domain.tsuzuki.chapter.evidence.ProviderEvidenceMetadata
import java.security.MessageDigest

class ProviderChapterEvidenceAdapter(
    private val clock: () -> Long = System::currentTimeMillis,
) {

    fun toEvidence(
        canonicalTitleId: String,
        binding: ProviderBindingRef,
        observations: List<ProviderChapterObservation>,
        observedAt: Long = clock(),
    ): List<ChapterEvidence> {
        require(canonicalTitleId.isNotBlank()) { "Canonical title ID must not be blank" }
        require(observedAt >= 0L) { "Provider evidence timestamp must not be negative" }

        // All rows in this page share the exact binding. Compute its opaque
        // producer ID once, rather than hashing and formatting it per chapter.
        if (observations.isEmpty()) return emptyList()
        val producerId = binding.evidenceProducerId()
        return observations.map { observation ->
            ChapterEvidence(
                id = evidenceId(
                    canonicalTitleId = canonicalTitleId,
                    binding = binding,
                    providerChapterId = observation.providerChapterId,
                ),
                canonicalTitleId = canonicalTitleId,
                producerKind = ProducerKind.PROVIDER,
                producerId = producerId,
                externalChapterKey = observation.providerChapterId,
                rawLabel = observation.rawLabel,
                rawNumber = observation.rawNumber,
                volume = observation.volume,
                title = observation.title,
                observedAt = observedAt,
                confidence = PROVIDER_OBSERVATION_CONFIDENCE,
                authority = ChapterEvidenceAuthority.PROVIDER_PROVISIONAL,
                providerMetadata = ProviderEvidenceMetadata(
                    language = observation.language,
                    scanlationGroup = observation.scanlationGroup,
                    releaseDateMillis = observation.releaseDateMillis,
                ).takeIf { it.hasValues },
            )
        }
    }

    private fun evidenceId(
        canonicalTitleId: String,
        binding: ProviderBindingRef,
        providerChapterId: String,
    ): String {
        val identity = buildString {
            append(canonicalTitleId)
            append('\u0000')
            append(binding.providerId.value)
            append('\u0000')
            append(binding.facetId.orEmpty())
            append('\u0000')
            append(binding.externalWorkId)
            append('\u0000')
            append(providerChapterId)
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(identity.encodeToByteArray())
        // Avoid allocating a Formatter and temporary string for every hash byte.
        // This must preserve the exact lowercase hexadecimal ID already persisted.
        val hex = CharArray(digest.size * 2)
        digest.forEachIndexed { index, byte ->
            val unsigned = byte.toInt() and 0xFF
            hex[index * 2] = HEX_DIGITS[unsigned ushr 4]
            hex[index * 2 + 1] = HEX_DIGITS[unsigned and 0x0F]
        }
        return "provider:${String(hex)}"
    }

    private companion object {
        const val PROVIDER_OBSERVATION_CONFIDENCE = 0.95
        val HEX_DIGITS = "0123456789abcdef".toCharArray()
    }
}
