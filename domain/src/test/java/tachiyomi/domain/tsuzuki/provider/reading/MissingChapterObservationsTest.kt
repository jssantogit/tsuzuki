package tachiyomi.domain.tsuzuki.provider.reading

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class MissingChapterObservationsTest {
    @Test
    fun `only the failed observation is hidden until refresh or expiry`() {
        var now = 0L
        val missing = MissingChapterObservations { now }
        missing.record("a", 1L)
        missing.contains("a", 1L) shouldBe true
        missing.contains("b", 1L) shouldBe false
        missing.contains("a", 2L) shouldBe false
        now = 900_000_000_000L
        missing.contains("a", 1L) shouldBe false
    }
}
