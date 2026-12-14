package tachiyomi.domain.tsuzuki.provider.reading

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.provider.ProviderId

class ProviderChapterEvidenceAdapterTest {

    @Test
    fun `optimized binding and evidence digests preserve persisted identity bytes`() {
        val binding = ProviderBindingRef(
            providerId = ProviderId("app.tsuzuki.mangaall"),
            facetId = "pt-br",
            externalWorkId = "mangafire:obra-ç",
        )
        val adapter = ProviderChapterEvidenceAdapter()
        val evidence = adapter.toEvidence(
            canonicalTitleId = "title-1",
            binding = binding,
            observations = listOf(
                ProviderChapterObservation("mangafire:chapter-1", "Chapter 1"),
                ProviderChapterObservation("mangafire:chapter-2", "Chapter 2"),
            ),
            observedAt = 42L,
        )
        val producerId = "provider-binding:ff284e6c36538ae82a16ada7e187001695ed2e1b1c1ea998d20e819a82404c50"
        binding.evidenceProducerId() shouldBe producerId
        evidence.map { it.producerId } shouldBe listOf(producerId, producerId)
        evidence.map { it.id } shouldBe listOf(
            "provider:1a528fa22a71b8426511a976ae69c0d565412112d2e7f0d6246208c1df36f389",
            "provider:54ec0abf209726951f0f54fb4538c0b0e141b63043e1fed22543184b319d658b",
        )
        binding.copy(facetId = null).evidenceProducerId() shouldBe
            "provider-binding:4ca898b8ad122f1beabb58ce8a0ee6f5e9a0630362ed9b72d911cbad022e02ef"
        adapter.toEvidence("title-1", binding, emptyList(), 42L) shouldBe emptyList()
    }
}
