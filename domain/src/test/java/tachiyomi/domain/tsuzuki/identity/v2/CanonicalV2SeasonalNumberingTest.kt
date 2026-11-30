package tachiyomi.domain.tsuzuki.identity.v2

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class CanonicalV2SeasonalNumberingTest {
    private val observer = ObserveSeasonalChapterNumbering()

    private fun row(label: String, title: String? = null, number: Double? = null) =
        UnboundSourceRelease("source:release", label, null, title, "en", number)

    @Test
    fun `raw collection number and season number are independently retained`() {
        observer.execute(row("S7-44", "S7-44", 510.0)) shouldBe
            SeasonalChapterObservation("source:release", 510, 7, 44)
    }

    @Test
    fun `composite label retains both observed namespaces`() {
        observer.execute(row("Ch. 181 - S3-67", "S3-67", 181.0)) shouldBe
            SeasonalChapterObservation("source:release", 181, 3, 67)
        observer.execute(row("Season 2: Episode 1")) shouldBe
            SeasonalChapterObservation("source:release", null, 2, 1)
        val volumeRow = row("Vol. 2 Ch. 181 - S3-67", "S3-67", 181.0)
        observer.execute(volumeRow.copy(volume = 2)) shouldBe
            SeasonalChapterObservation("source:release", 181, 3, 67, 2)
        observer.execute(volumeRow) shouldBe
            SeasonalChapterObservation("source:release", 181, 3, 67, 2)
        observer.execute(row("S3-67", number = 181.0).copy(volume = 2)) shouldBe
            SeasonalChapterObservation("source:release", 181, 3, 67, 2)
    }

    @Test
    fun `contradictions and unsupported fractional global numbers reject observation`() {
        observer.execute(row("Ch. 181 - S3-67", "S3-67", 180.0)) shouldBe null
        observer.execute(row("Ch. 181 - S3-67", "S3-68")) shouldBe null
        observer.execute(row("S3-67", number = 181.5)) shouldBe null
        observer.execute(row("Ch. 181 - S3-67", "Episode 1")) shouldBe null
        observer.execute(row("Vol. 2 Ch. 181 - S3-67", "S3-67", 181.0).copy(volume = 3)) shouldBe null
        observer.execute(row("Vol. 0 Ch. 181 - S3-67", "S3-67", 181.0)) shouldBe null
        observer.execute(row("S3-67").copy(volume = 0)) shouldBe null
    }

    @Test
    fun `plain chapter ambiguous and out of bounds labels never infer a season`() {
        listOf("Chapter 1", "3-67", "S0-1", "S3-0", "S3-1000001", "S3-67 Part 2").forEach {
            observer.execute(row(it)) shouldBe null
        }
    }

    @Test
    fun `local chapter one in a later season is not global chapter one`() {
        observer.execute(row("S2-1", number = 89.0)) shouldBe
            SeasonalChapterObservation("source:release", 89, 2, 1)
    }
}
