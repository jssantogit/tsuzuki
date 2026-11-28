package eu.kanade.presentation.tsuzuki.components

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class DefaultSkinNavigationGeometryTest {

    @Test
    fun `title reserves equal space for asymmetric controls`() {
        centeredHeaderTitleWidth(width = 360, sideWidth = 104) shouldBe 152
        centeredHeaderTitleWidth(width = 360, sideWidth = 48) shouldBe 264
        centeredHeaderTitleWidth(width = 100, sideWidth = 80) shouldBe 0
    }
}
