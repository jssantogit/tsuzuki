package tachiyomi.domain.tsuzuki.provider.reading

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.provider.ProviderId

class MangaAllNativeChapterCoverageTest {

    private val binding = ProviderBindingRef(ProviderId("app.tsuzuki.mangaall"), "en", "mangadot:42")
    private val candidate = ProviderWorkCandidate(
        externalWorkId = binding.externalWorkId,
        title = "Work",
        url = "https://mangadot.net/manga/42",
        authors = listOf("Writer"),
        detailOutcome = ProviderWorkDetailOutcome.VERIFIED_NO_ALIASES,
    )
    private val row = ProviderChapterObservation(
        providerChapterId = "mangadot:uploads:7",
        rawLabel = "Chapter 1",
        rawNumber = 1.0,
        language = "en",
    )

    @Test
    fun `page structure distinguishes unknown labels low confidence numeric conflicts and unsafe zero shapes`() {
        val rows = listOf(
            row,
            row.copy(rawLabel = "Unnumbered title", rawNumber = null),
            row.copy(rawLabel = "Chapter 12.34", rawNumber = 12.34),
            row.copy(rawLabel = "Chapter 2", rawNumber = 1.0),
            row.copy(rawLabel = "Chapter 0: Tombstone", rawNumber = 0.0),
            row.copy(rawLabel = "Chapter 0", rawNumber = 0.0),
            row.copy(rawLabel = "Chapter 5", rawNumber = null, volume = 2),
        )
        MangaAllNativeChapterCoverage.diagnosePage(rows) shouldBe NativeChapterPageStructure(
            missingNumber = 2,
            unknownIdentity = 1,
            lowConfidence = 1,
            hintConflict = 1,
            unsafeShape = 1,
            reliableIdentity = 3,
            volumePresent = 1,
        )
        MangaAllNativeChapterCoverage.diagnosePage(emptyList()) shouldBe
            NativeChapterPageStructure(0, 0, 0, 0, 0, 0, 0)
    }

    @Test
    fun `native title suffix diagnostics separate recognized numbered titles from unsafe or ambiguous rows`() {
        val rows = listOf(
            row.copy(rawLabel = "Ch. 42 42", rawNumber = 42.0, title = "42"),
            row.copy(rawLabel = "Ch. 42 (Opening)", rawNumber = 42.0, title = "(Opening)"),
            row.copy(rawLabel = "Ch. 42 43", rawNumber = 43.0, title = "43"),
            row.copy(rawLabel = "Ch. 42 [DELETED]", rawNumber = 42.0, title = "[DELETED]"),
            row.copy(rawLabel = "Ch. 42 First", rawNumber = 42.0, title = "First"),
            row.copy(rawLabel = "Ch. 12.05 12.05", rawNumber = 12.05, title = "12.05"),
            row.copy(rawLabel = "Ch. 0 0", rawNumber = 0.0, title = "0"),
        )
        val structure = MangaAllNativeChapterCoverage.diagnosePage(rows)
        structure.nativeTitleBlocksNumber shouldBe 0
        structure.unknownIdentity shouldBe 3
        structure.unsafeShape shouldBe 1
        structure.reliableIdentity shouldBe 3
    }

    @Test
    fun `bounded native previews rotate only corroborated identities without selecting an edition`() {
        val assessments = (1..5).map { index ->
            ProviderWorkSourceAssessment(
                ref = binding.copy(externalWorkId = "mangadot:$index"),
                workVerification = ProviderWorkVerification.AUTHOR_CORROBORATED,
                sourceChapterPageAttested = false,
                editionQualification = ProviderSourceEditionQualification.UNRESOLVED,
            )
        }
        val selected = (0L..4L).map { epoch ->
            MangaAllNativeChapterCoverage.selectPreviewSources(assessments, "title", epoch, 3)
        }
        selected.all { it.size == 3 && it.distinct().size == 3 } shouldBe true
        selected.flatten().toSet() shouldBe assessments.toSet()
        selected.first() shouldBe MangaAllNativeChapterCoverage.selectPreviewSources(
            assessments.reversed(),
            "title",
            0L,
            3,
        )
        MangaAllNativeChapterCoverage.selectPreviewSources(assessments.take(2), "title", 0L, 3) shouldBe
            assessments.take(2)
    }

    @Test
    fun `native preview records observed rows without inventing numbers or editorial authority`() {
        val numberless = row.copy(providerChapterId = "mangadot:chapters:8", rawNumber = null)
        val projected = MangaAllNativeChapterCoverage.project(
            11L,
            binding,
            candidate,
            ProviderPage(listOf(row, numberless), null),
        )!!
        projected.coverageObservedCount shouldBe 2
        projected.coverageMinMilli shouldBe 1000
        projected.coverageMaxMilli shouldBe 1000
        val unnumbered = MangaAllNativeChapterCoverage.project(
            11L,
            binding,
            candidate,
            ProviderPage(listOf(numberless), null),
        )!!
        unnumbered.coverageObservedCount shouldBe 1
        unnumbered.coverageMinMilli shouldBe null
        unnumbered.coverageMaxMilli shouldBe null
        val assessment = ProviderWorkSourcePortfolio.assess(
            binding.providerId,
            binding.facetId,
            candidate.title,
            setOf("Writer"),
            listOf(projected),
        ).single()
        assessment.canCollectProvisionalChapters shouldBe true
        assessment.canPromoteChapters shouldBe false
        assessment.canOpenReader shouldBe false
    }

    @Test
    fun `code12 through code21 native previews permit four exact facets while code11 remains restricted`() {
        for (language in listOf("en", "pt-br", "pt", "es")) {
            val ref = binding.copy(facetId = language)
            val page = ProviderPage(listOf(row.copy(language = language)), null)
            MangaAllNativeChapterCoverage.project(12L, ref, candidate, page)?.coverageObservedCount shouldBe 1
            MangaAllNativeChapterCoverage.project(13L, ref, candidate, page)?.coverageObservedCount shouldBe 1
            MangaAllNativeChapterCoverage.project(14L, ref, candidate, page)?.coverageObservedCount shouldBe 1
            MangaAllNativeChapterCoverage.project(15L, ref, candidate, page)?.coverageObservedCount shouldBe 1
            MangaAllNativeChapterCoverage.project(16L, ref, candidate, page)?.coverageObservedCount shouldBe 1
            MangaAllNativeChapterCoverage.project(17L, ref, candidate, page)?.coverageObservedCount shouldBe 1
            MangaAllNativeChapterCoverage.project(18L, ref, candidate, page)?.coverageObservedCount shouldBe 1
            MangaAllNativeChapterCoverage.project(19L, ref, candidate, page)?.coverageObservedCount shouldBe 1
            MangaAllNativeChapterCoverage.project(20L, ref, candidate, page)?.coverageObservedCount shouldBe 1
            MangaAllNativeChapterCoverage.project(21L, ref, candidate, page)?.coverageObservedCount shouldBe 1
            MangaAllNativeChapterCoverage.project(22L, ref, candidate, page) shouldBe null
            MangaAllNativeChapterCoverage.project(11L, ref, candidate, page)
                ?.coverageObservedCount shouldBe if (language in setOf("en", "pt-br")) 1 else null
        }
    }

    @Test
    fun `native preview rejects wrong version work source language origin and malformed rows`() {
        val page = ProviderPage(listOf(row), null)
        MangaAllNativeChapterCoverage.project(10L, binding, candidate, page) shouldBe null
        MangaAllNativeChapterCoverage.project(22L, binding, candidate, page) shouldBe null
        MangaAllNativeChapterCoverage.project(11L, binding.copy(facetId = "es"), candidate, page) shouldBe null
        MangaAllNativeChapterCoverage.project(
            11L,
            binding,
            candidate.copy(externalWorkId = "mangadot:43"),
            page,
        ) shouldBe null
        MangaAllNativeChapterCoverage.project(
            11L,
            binding,
            candidate.copy(url = "https://other.example/manga/42"),
            page,
        ) shouldBe null
        MangaAllNativeChapterCoverage.project(
            11L,
            binding,
            candidate.copy(authors = emptyList()),
            page,
        ) shouldBe null
        MangaAllNativeChapterCoverage.project(
            11L,
            binding,
            candidate.copy(detailOutcome = ProviderWorkDetailOutcome.DETAIL_FAILED),
            page,
        ) shouldBe null
        for (invalid in listOf(
            row.copy(providerChapterId = "mangadex:7"),
            row.copy(providerChapterId = "mangadot:7"),
            row.copy(language = "pt-br"),
            row.copy(language = null),
            row.copy(rawNumber = -1.0),
            row.copy(rawNumber = 1.0001),
        )) {
            MangaAllNativeChapterCoverage.project(
                11L,
                binding,
                candidate,
                ProviderPage(listOf(invalid), null),
            ) shouldBe null
        }
        MangaAllNativeChapterCoverage.project(
            11L,
            binding,
            candidate,
            ProviderPage(listOf(row, row), null),
        ) shouldBe null
    }
}
