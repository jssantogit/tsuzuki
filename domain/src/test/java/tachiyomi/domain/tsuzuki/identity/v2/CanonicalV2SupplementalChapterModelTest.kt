package tachiyomi.domain.tsuzuki.identity.v2

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.chapter.interactor.CanonicalChapterCandidateResolution
import tachiyomi.domain.tsuzuki.chapter.interactor.CanonicalChapterCandidateResolver
import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapter
import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapterType
import tachiyomi.domain.tsuzuki.chapter.model.orderCanonicalChapters
import tachiyomi.domain.tsuzuki.sync.model.CanonicalChapterSyncKey

class CanonicalV2SupplementalChapterModelTest {
    private val work = EvidenceRef("publisher", EvidenceEntity.WORK, "work")
    private val edition = EvidenceRef("publisher", EvidenceEntity.EDITION, "edition")

    private fun chapter(section: String, ordinal: Int): CanonicalChapter {
        val identity = CanonicalSupplementalIdentity(
            "title",
            EditorialSection(work, edition, section, 17, ordinal),
        )
        return CanonicalChapter(
            id = identity.localKey,
            canonicalTitleId = "title",
            displayNumber = section,
            volume = 17,
            type = CanonicalChapterType.SUPPLEMENTAL,
            supplementalIdentity = identity,
        )
    }

    @Test
    fun `supplements have distinct identities without numeric source chapter`() {
        val first = chapter("first", 1)
        val final = chapter("final", 4)
        (first.identity == final.identity) shouldBe false
        first.identity.isNumbered shouldBe false
        (
            first.identity == CanonicalChapter(
                "extra",
                "title",
                "Extra",
                type = CanonicalChapterType.EXTRA,
            ).identity
            ) shouldBe
            false
    }

    @Test
    fun `editorial order is independent from source numbers and input order`() {
        val first = chapter("first", 1)
        val final = chapter("final", 4)
        val regular = CanonicalChapter("regular", "title", "66", type = CanonicalChapterType.REGULAR, baseNumber = 66)
        orderCanonicalChapters(listOf(final, regular, first)).map { it.id } shouldBe
            listOf(regular.id, first.id, final.id)
    }

    @Test
    fun `legacy matching and sync cannot appropriate a supplement`() {
        val supplemental = chapter("final", 4)
        CanonicalChapterCandidateResolver.resolve(listOf(supplemental), 17) shouldBe
            CanonicalChapterCandidateResolution.Ambiguous
        CanonicalChapterSyncKey.from(supplemental, "legacy-evidence") shouldBe null
        CanonicalChapterSyncKey.fromVersion2(supplemental, "legacy-evidence") shouldBe null
    }

    @Test
    fun `wrong volume owner or numeric field cannot construct supplemental chapter`() {
        val supplemental = chapter("final", 4)
        runCatching { supplemental.copy(volume = 18) }.isFailure shouldBe true
        runCatching { supplemental.copy(canonicalTitleId = "rival") }.isFailure shouldBe true
        runCatching { supplemental.copy(baseNumber = 66) }.isFailure shouldBe true
        runCatching { supplemental.copy(supplementalIdentity = null) }.isFailure shouldBe true
    }
}
