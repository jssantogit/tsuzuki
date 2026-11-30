package eu.kanade.presentation.tsuzuki.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class DefaultSkinNavigationGeometryTest {

    @Test
    fun `navigation gesture tracks crossed tabs and cancels outside hit targets`() {
        val bounds = mapOf(
            "home" to Rect(0f, 0f, 90f, 60f),
            "search" to Rect(90f, 0f, 180f, 60f),
            "library" to Rect(180f, 0f, 270f, 60f),
            "profile" to Rect(270f, 0f, 360f, 60f),
        )
        rootNavigationHitTarget(Offset(45f, 30f), bounds) shouldBe "home"
        rootNavigationHitTarget(Offset(135f, 30f), bounds) shouldBe "search"
        rootNavigationHitTarget(Offset(315f, 30f), bounds) shouldBe "profile"
        rootNavigationHitTarget(Offset(315f, -1f), bounds) shouldBe null
        rootNavigationHitTarget(Offset(360f, 30f), bounds) shouldBe null
    }

    @Test
    fun `title reserves equal space for asymmetric controls`() {
        centeredHeaderTitleWidth(width = 360, sideWidth = 104) shouldBe 152
        centeredHeaderTitleWidth(width = 360, sideWidth = 48) shouldBe 264
        centeredHeaderTitleWidth(width = 100, sideWidth = 80) shouldBe 0
    }
}
