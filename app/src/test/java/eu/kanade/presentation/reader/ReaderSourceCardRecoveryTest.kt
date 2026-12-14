package eu.kanade.presentation.reader

import eu.kanade.tachiyomi.ui.reader.ReaderRecovery
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.provider.ProviderId
import tachiyomi.domain.tsuzuki.provider.reading.ProviderChapterReadingOption

class ReaderSourceCardRecoveryTest {
    @Test
    fun `edition explanation is not shown when a readable source is listed`() {
        shouldShowReaderSourceRecovery(ReaderRecovery.EDITION_CONFIRMATION_REQUIRED, true) shouldBe false
        shouldShowReaderSourceRecovery(ReaderRecovery.EDITION_CONFIRMATION_REQUIRED, false) shouldBe true
    }

    @Test
    fun `release groups preserve separate languages and distinct chapter identities`() {
        val english = ProviderChapterReadingOption(
            canonicalChapterId = "chapter",
            bindingId = "binding",
            providerId = ProviderId("app.tsuzuki.mangaall"),
            facetId = "en",
            externalWorkId = "atsumaru:work",
            providerChapterId = "atsumaru:work:release-one",
        )
        val second = english.copy(providerChapterId = "atsumaru:work:release-two")
        val portuguese = english.copy(
            facetId = "pt-br",
            externalWorkId = "mangafire:work",
            providerChapterId = "mangafire:release",
        )
        val separateWork = english.copy(
            externalWorkId = "atsumaru:other-work",
            providerChapterId = "atsumaru:other-work:release-one",
        )
        val kagane = english.copy(
            externalWorkId = "kagane:work",
            providerChapterId = "kagane:work:release-one",
        )
        val webtoon = english.copy(
            externalWorkId = "webtoon:work",
            providerChapterId = "webtoon:work:release-one",
        )
        val groups = readerReleaseGroups(
            listOf(
                english,
                portuguese,
                second,
                separateWork,
                kagane,
                webtoon,
                english.copy(scanlationGroup = "Updated"),
            ),
        )
        groups shouldBe listOf(
            listOf(english, second),
            listOf(portuguese),
            listOf(separateWork),
            listOf(kagane),
            listOf(webtoon),
        )
    }

    @Test
    fun `all Reader-ready MangaAll source families remain visible`() {
        val sourceIds = listOf(
            "mangadex",
            "mangadot",
            "mangafire",
            "mangaball",
            "atsumaru",
            "onisaga",
            "webcomics",
            "kagane",
            "webtoon",
        )
        val options = sourceIds.map { source ->
            ProviderChapterReadingOption(
                canonicalChapterId = "chapter",
                bindingId = "binding",
                providerId = ProviderId("app.tsuzuki.mangaall"),
                facetId = "en",
                externalWorkId = "$source:work",
                providerChapterId = "$source:chapter",
            )
        }

        readerReleaseGroups(options).size shouldBe sourceIds.size
    }

    @Test
    fun `unrecognized source cannot suppress edition recovery`() {
        val unknown = ProviderChapterReadingOption(
            canonicalChapterId = "chapter",
            bindingId = "binding",
            providerId = ProviderId("app.tsuzuki.mangaall"),
            facetId = "en",
            externalWorkId = "unknown:work",
            providerChapterId = "unknown:chapter",
        )
        val visibleGroups = readerReleaseGroups(listOf(unknown))
        visibleGroups shouldBe emptyList()
        shouldShowReaderSourceRecovery(
            ReaderRecovery.EDITION_CONFIRMATION_REQUIRED,
            visibleGroups.isNotEmpty(),
        ) shouldBe true
    }

    @Test
    fun `real source failures stay visible`() {
        shouldShowReaderSourceRecovery(ReaderRecovery.SOURCE_UNAVAILABLE, true) shouldBe true
        shouldShowReaderSourceRecovery(null, true) shouldBe false
    }
}
