package eu.kanade.presentation.tsuzuki.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class DefaultSkinNavigationGeometryTest {

    @Test
    fun `navigation gesture tracks crossed tabs and cancels outside hit targets`() {
        val bounds = mapOf(
            "home" to Rect(36f, 0f, 108f, 60f),
            "search" to Rect(108f, 0f, 180f, 60f),
            "library" to Rect(180f, 0f, 252f, 60f),
            "profile" to Rect(252f, 0f, 324f, 60f),
        )
        rootNavigationHitTarget(Offset(72f, 30f), bounds) shouldBe "home"
        rootNavigationHitTarget(Offset(144f, 30f), bounds) shouldBe "search"
        rootNavigationHitTarget(Offset(288f, 30f), bounds) shouldBe "profile"
        rootNavigationHitTarget(Offset(288f, -1f), bounds) shouldBe null
        rootNavigationHitTarget(Offset(35f, 30f), bounds) shouldBe null
        rootNavigationHitTarget(Offset(324f, 30f), bounds) shouldBe null
    }

    @Test
    fun `title reserves equal space for asymmetric controls`() {
        centeredHeaderTitleWidth(width = 360, sideWidth = 104) shouldBe 152
        centeredHeaderTitleWidth(width = 360, sideWidth = 48) shouldBe 264
        centeredHeaderTitleWidth(width = 100, sideWidth = 80) shouldBe 0
        secondaryHeaderNeedsTitleRow(152, 190) shouldBe true
        secondaryHeaderNeedsTitleRow(264, 190) shouldBe false
        secondaryHeaderNeedsTitleRow(190, 190) shouldBe false
        secondaryHeaderNeedsTitleRow(0, 1) shouldBe true
    }
}
