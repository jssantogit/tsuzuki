package eu.kanade.presentation.tsuzuki.integration

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.integration.model.TsuzukiRating
import tachiyomi.domain.tsuzuki.integration.model.TsuzukiRatingSource

class TsuzukiRatingSummaryTest {

    @Test
    fun `shared summary uses consistent labels for aggregate and native provider scales`() {
        ratingScaleLabel("tsuzuki", 8.463000000000001, 10.0) shouldBe "8.46/10"
        ratingScaleLabel("kitsu", 84.76999999999998, 100.0) shouldBe "84.77%"
        ratingScaleLabel("mal", 8.0, 10.0) shouldBe "8/10"
    }

    @Test
    fun `aggregate is primary and duplicate provider ratings are shown only once`() {
        buildRatingSummaryEntries(
            tsuzukiRating = TsuzukiRating(
                value = 8.46,
                sources = listOf(TsuzukiRatingSource("mal", value = 8.7, maxValue = 10.0)),
            ),
            providerRatings = listOf(
                RatingSummaryEntry("mal", value = 8.7, maxValue = 10.0),
                RatingSummaryEntry("kitsu", value = 84.2, maxValue = 100.0),
            ),
        ) shouldBe listOf(
            RatingSummaryEntry("tsuzuki", value = 8.46, maxValue = 10.0),
            RatingSummaryEntry("mal", value = 8.7, maxValue = 10.0),
            RatingSummaryEntry("kitsu", value = 84.2, maxValue = 100.0),
        )
    }

    @Test
    fun `invalid rating values are excluded from every presentation surface`() {
        buildRatingSummaryEntries(
            tsuzukiRating = null,
            providerRatings = listOf(
                RatingSummaryEntry("nan", value = Double.NaN, maxValue = 10.0),
                RatingSummaryEntry("infinite", value = 8.0, maxValue = Double.POSITIVE_INFINITY),
                RatingSummaryEntry("zero-scale", value = 1.0, maxValue = 0.0),
                RatingSummaryEntry("out-of-range", value = 11.0, maxValue = 10.0),
                RatingSummaryEntry("negative", value = -1.0, maxValue = 10.0),
                RatingSummaryEntry(" ", value = 8.0, maxValue = 10.0),
                RatingSummaryEntry("mal", value = 8.4, maxValue = 10.0),
            ),
        ) shouldBe listOf(
            RatingSummaryEntry("mal", value = 8.4, maxValue = 10.0),
        )
    }

    @Test
    fun `native ratings remain the primary fallback when aggregate is unavailable`() {
        buildRatingSummaryEntries(
            tsuzukiRating = null,
            providerRatings = listOf(
                RatingSummaryEntry("kitsu", value = 84.2, maxValue = 100.0),
                RatingSummaryEntry("MAL", value = 8.7, maxValue = 10.0),
                RatingSummaryEntry("mal", value = 9.0, maxValue = 10.0),
            ),
        ) shouldBe listOf(
            RatingSummaryEntry("kitsu", value = 84.2, maxValue = 100.0),
            RatingSummaryEntry("MAL", value = 8.7, maxValue = 10.0),
        )
    }
}
