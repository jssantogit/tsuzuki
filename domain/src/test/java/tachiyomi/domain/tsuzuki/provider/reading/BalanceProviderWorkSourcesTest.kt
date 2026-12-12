package tachiyomi.domain.tsuzuki.provider.reading

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.provider.ProviderId

class BalanceProviderWorkSourcesTest {
    @Test
    fun `source families get a turn before second same source edition`() {
        fun assessment(id: String) = ProviderWorkSourceAssessment(
            ref = ProviderBindingRef(ProviderId("app.tsuzuki.mangaall"), "en", id),
            workVerification = ProviderWorkVerification.AUTHOR_CORROBORATED,
            sourceChapterPageAttested = true,
            editionQualification = ProviderSourceEditionQualification.UNRESOLVED,
        )
        val dex1 = assessment("mangadex:one")
        val dex2 = assessment("mangadex:two")
        val dex3 = assessment("mangadex:three")
        val fire = assessment("mangafire:four")
        val dot = assessment("mangadot:5")
        balanceWorkSources(listOf(dex1, dex2, dex3, fire, dot, dex1)) shouldBe
            listOf(dex1, fire, dot, dex2, dex3)
    }

    @Test
    fun `source families rotate their first collection slot across refresh epochs`() {
        fun assessment(id: String) = ProviderWorkSourceAssessment(
            ref = ProviderBindingRef(ProviderId("app.tsuzuki.mangaall"), "en", id),
            workVerification = ProviderWorkVerification.AUTHOR_CORROBORATED,
            sourceChapterPageAttested = true,
            editionQualification = ProviderSourceEditionQualification.UNRESOLVED,
        )
        val sources = listOf(
            assessment("mangadex:one"),
            assessment("mangadex:two"),
            assessment("mangafire:three"),
            assessment("mangadot:four"),
        )
        val firstEpoch = sourceFamilyRotationIndex("title-1", sources, rotationEpoch = 100L)
        val nextEpoch = sourceFamilyRotationIndex("title-1", sources, rotationEpoch = 101L)

        nextEpoch shouldBe (firstEpoch + 1) % 3
        val firstOrder = balanceWorkSources(sources, startFamilyIndex = firstEpoch)
        val nextOrder = balanceWorkSources(sources, startFamilyIndex = nextEpoch)
        (firstOrder.first().ref != nextOrder.first().ref) shouldBe true
        firstOrder.map { MangaAllReadingIdentity.sourceId(it.ref) }.distinct().size shouldBe 3
        nextOrder.map { MangaAllReadingIdentity.sourceId(it.ref) }.distinct().size shouldBe 3
    }

    @Test
    fun `reserve missing source families across multiple title lookups`() {
        fun assessment(id: String) = ProviderWorkSourceAssessment(
            ref = ProviderBindingRef(ProviderId("app.tsuzuki.mangaall"), "es", id),
            workVerification = ProviderWorkVerification.AUTHOR_CORROBORATED,
            sourceChapterPageAttested = true,
            editionQualification = ProviderSourceEditionQualification.UNRESOLVED,
        )
        val families = setOf("mangadex", "mangadot", "mangafire")
        val dex1 = assessment("mangadex:one")
        val dex2 = assessment("mangadex:two")
        val dex3 = assessment("mangadex:three")
        val dot = assessment("mangadot:5")
        val fire = assessment("mangafire:four")
        val initial = reserveSourceFamilySlots(
            listOf(dex1, dex2, dex3),
            emptySet(),
            null,
            families,
            3,
        )
        initial shouldBe listOf(dex1)
        reserveSourceFamilySlots(
            listOf(dex2, dex3, dot, fire),
            initial.map { it.ref }.toSet(),
            null,
            families,
            3,
        ) shouldBe listOf(dot, fire)
        reserveSourceFamilySlots(
            listOf(dex1, dex2, dex3),
            emptySet(),
            "mangadex",
            families,
            3,
        ) shouldBe listOf(dex1)
    }

    @Test
    fun `expanded family research budget reserves all missing families before duplicate editions`() {
        fun assessment(id: String) = ProviderWorkSourceAssessment(
            ref = ProviderBindingRef(ProviderId("app.tsuzuki.mangaall"), "en", id),
            workVerification = ProviderWorkVerification.AUTHOR_CORROBORATED,
            sourceChapterPageAttested = true,
            editionQualification = ProviderSourceEditionQualification.UNRESOLVED,
        )
        val dex = assessment("mangadex:one")
        val duplicate = assessment("mangadex:two")
        val candidates = PLANNED_MANGAALL_FAMILIES.filterNot { it == "mangadex" }
            .map { assessment("$it:one") }
        val result = reserveSourceFamilySlots(
            listOf(dex, duplicate) + candidates,
            emptySet(),
            null,
            PLANNED_MANGAALL_FAMILIES,
            PLANNED_MANGAALL_FAMILIES.size,
            ::plannedMangaAllSourceFamily,
        )
        result shouldBe listOf(dex) + candidates
        MangaAllReadingIdentity.supportsRequestedLanguage(assessment("mangaball:one").ref, 12L) shouldBe false
        plannedMangaAllSourceFamily(assessment("mangaball:one").ref) shouldBe "mangaball"
    }

    @Test
    fun `expanded lanes start two sources and never starve the next healthy family`() = runTest {
        val releaseFirst = CompletableDeferred<Unit>()
        val releaseSecond = CompletableDeferred<Unit>()
        val starts = mutableListOf<Int>()
        val finishes = mutableListOf<Int>()
        val job = async {
            collectSourceLanes(listOf(1, 2, 3), parallelism = 2) { source ->
                starts += source
                when (source) {
                    1 -> releaseFirst.await()
                    2 -> releaseSecond.await()
                }
                finishes += source
            }
        }
        runCurrent()
        starts shouldBe listOf(1, 2)
        releaseSecond.complete(Unit)
        runCurrent()
        starts shouldBe listOf(1, 2, 3)
        finishes shouldBe listOf(2, 3)
        releaseFirst.complete(Unit)
        job.await()
        finishes shouldBe listOf(2, 3, 1)
    }

    @Test
    fun `deadline cancels in-flight lanes and leaves queued sources untouched`() = runTest {
        val blocker = CompletableDeferred<Unit>()
        val starts = mutableListOf<Int>()
        val cancelled = mutableListOf<Int>()
        val result = withTimeoutOrNull(100) {
            collectSourceLanes(listOf(1, 2, 3), parallelism = 2) { source ->
                starts += source
                try {
                    blocker.await()
                } finally {
                    cancelled += source
                }
            }
        }
        result shouldBe null
        starts shouldBe listOf(1, 2)
        cancelled.toSet() shouldBe setOf(1, 2)
    }

    @Test
    fun `legacy single lane preserves sequential ordering`() = runTest {
        val order = mutableListOf<Int>()
        collectSourceLanes(listOf(1, 2, 3), parallelism = 1) { source ->
            order += source
        }
        order shouldBe listOf(1, 2, 3)
    }
}
