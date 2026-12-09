package eu.kanade.presentation.tsuzuki.detail

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class CanonicalDetailsArtworkLeadTest {

    @Test
    fun `artwork lead follows useful viewport height and respects bounds and font scaling`() {
        canonicalDetailsArtworkLead(600.dp, 1f) shouldBe 384.dp
        canonicalDetailsArtworkLead(800.dp, 1f) shouldBe 512.dp
        canonicalDetailsArtworkLead(1_200.dp, 1f) shouldBe 560.dp
        canonicalDetailsArtworkLead(800.dp, 2f) shouldBe 320.dp
    }

    @Test
    fun `hero fade leaves the upper artwork clear and reaches the frame background at its edge`() {
        val stops = canonicalDetailsHeroFadeStops(Color.White)

        stops.zipWithNext().all { (start, end) -> start.first < end.first } shouldBe true
        stops.first().second.alpha shouldBe 0f
        (stops.first { it.second.alpha > 0f }.first >= 0.44f) shouldBe true
        (stops.first { it.second.alpha >= 0.7f }.first >= 0.6f) shouldBe true
        stops.last().first shouldBe 1f
        stops.last().second shouldBe Color.White
    }

    @Test
    fun `AMOLED fade reaches pure black without changing the ordinary dark curve`() {
        val conventional = canonicalDetailsHeroFadeStops(Color.Black)
        val amoled = canonicalDetailsHeroFadeStops(Color.Black, amoled = true)
        conventional.map { it.first } shouldBe listOf(0f, 0.44f, 0.58f, 0.72f, 0.88f, 1f)
        amoled.map { it.first } shouldBe listOf(0f, 0.38f, 0.54f, 0.70f, 0.86f, 1f)
        amoled.first().second.alpha shouldBe 0f
        amoled.last().second shouldBe Color.Black
        amoled.zipWithNext().all { (first, second) ->
            first.first < second.first && first.second.alpha <= second.second.alpha
        } shouldBe true
    }
}
