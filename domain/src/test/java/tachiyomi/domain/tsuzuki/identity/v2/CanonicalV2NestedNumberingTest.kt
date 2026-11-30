package tachiyomi.domain.tsuzuki.identity.v2

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.chapter.interactor.ParseCanonicalChapterVolume

class CanonicalV2NestedNumberingTest {
    private fun release(label: String, title: String?) =
        UnboundSourceRelease("source:release", label, null, title, "en")

    @Test
    fun `separate named sequence is preserved without relaxing production conflict guard`() {
        val row = release("Ch. 63 - Supplement Plus Chapter 1", "Supplement Plus Chapter 1")
        ObserveNestedChapterNumbering().execute(row) shouldBe
            NestedChapterNumbering(row.id, 63, "supplement plus", 1)
        ParseCanonicalChapterVolume().hasConflictingChapterMarkers(row.label) shouldBe true
    }

    @Test
    fun `ordinary contradictory number and repeated same number do not yield nested sequence`() {
        val observer = ObserveNestedChapterNumbering()
        observer.execute(release("Ch. 63 - Chapter 1", "Chapter 1")) shouldBe null
        observer.execute(release("Ch. 63 - Supplement Chapter 63", "Supplement Chapter 63")) shouldBe null
    }

    @Test
    fun `structured title must agree and cannot contain another numbering marker`() {
        val observer = ObserveNestedChapterNumbering()
        observer.execute(release("Ch. 63 - Supplement Chapter 1", "Other Chapter 1")) shouldBe null
        observer.execute(release("Ch. 63 - Supplement Volume 2 Chapter 1", "Supplement Volume 2 Chapter 1")) shouldBe
            null
        observer.execute(release("Ch. 63 - Supplement Chapter 1 (Final Chapter)", null)) shouldBe null
    }
}
