package eu.kanade.presentation.reader

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.provider.ProviderId
import tachiyomi.domain.tsuzuki.provider.reading.ProviderChapterReadingOption
import tachiyomi.domain.tsuzuki.provider.reading.ProviderReadingSourceAccessBlockReason

class ReaderSourceAccessPresentationTest {
    private val fire = ProviderChapterReadingOption(
        canonicalChapterId = "chapter",
        bindingId = "fire",
        providerId = ProviderId("app.tsuzuki.mangaall"),
        facetId = "en",
        externalWorkId = "mangafire:fixture",
        providerChapterId = "mangafire:1",
        accessBlockReason = ProviderReadingSourceAccessBlockReason.ACCESS_PREREQUISITE_MISSING,
    )
    private val ball = fire.copy(
        bindingId = "ball",
        externalWorkId = "mangaball:fixture",
        providerChapterId = "mangaball:1",
        accessBlockReason = null,
    )

    @Test
    fun `historical blocked releases still form a visible disabled group rather than a selectable option`() {
        val blockedGroups = readerReleaseGroups(listOf(fire, fire.copy(providerChapterId = "mangafire:2")))
        blockedGroups.size shouldBe 1
        blockedGroups.single().size shouldBe 2
        readerReleaseGroupIsAccessBlocked(blockedGroups.single()) shouldBe true
        readerHasSelectableProviderOptions(blockedGroups) shouldBe false

        val groups = readerReleaseGroups(listOf(fire, ball))
        groups.size shouldBe 2
        readerReleaseGroupIsAccessBlocked(groups.single { it.first().contentSourceId == "mangafire" }) shouldBe true
        readerReleaseGroupIsAccessBlocked(groups.single { it.first().contentSourceId == "mangaball" }) shouldBe false
        readerHasSelectableProviderOptions(groups) shouldBe true
    }

    @Test
    fun `retry is suppressed only for complete blocked-only selection without unrelated failure`() {
        val blocked = readerReleaseGroups(listOf(fire))
        shouldSuppressAccessBlockedRetry(
            blocked,
            selectorCompleteWithoutOtherOptions = true,
            hasFailure = false,
        ) shouldBe true
        shouldSuppressAccessBlockedRetry(
            blocked,
            selectorCompleteWithoutOtherOptions = true,
            hasFailure = true,
        ) shouldBe false
        shouldSuppressAccessBlockedRetry(
            blocked,
            selectorCompleteWithoutOtherOptions = false,
            hasFailure = false,
        ) shouldBe false
        val mixed = readerReleaseGroups(listOf(fire, ball))
        shouldSuppressAccessBlockedRetry(
            mixed,
            selectorCompleteWithoutOtherOptions = true,
            hasFailure = false,
        ) shouldBe false
        shouldSuppressAccessBlockedRetry(
            emptyList(),
            selectorCompleteWithoutOtherOptions = true,
            hasFailure = false,
        ) shouldBe false
    }
}
