package eu.kanade.presentation.tsuzuki.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class DefaultSkinContextMenuGeometryTest {

    @Test
    fun `held row stays in the original position and source alpha is preserved`() {
        val source = Rect(12f, 420f, 390f, 494f)
        val frame = heldPreviewFixedFrame(source, Offset(0f, 25f))
        frame.x shouldBe 12
        frame.y shouldBe 395
        frame.width shouldBe 378
        frame.height shouldBe 74
        frame.scale shouldBe 1f
        heldSpotlightCutout(source, Offset.Zero, 430f, 900f) shouldBe source
        heldSpotlightUsesPixelMask(captureAvailable = true, recordingReady = true) shouldBe true
        heldSpotlightUsesPixelMask(captureAvailable = true, recordingReady = false) shouldBe false
        heldContextScrimAlpha(0.30f, 0f) shouldBe 0f
        heldContextScrimAlpha(0.30f, 1f) shouldBe 0.30f
    }

    @Test
    fun `clipped sources cannot create inaccurate held previews`() {
        heldOriginFullyVisible(Rect(20f, 100f, 220f, 340f), 200, 240) shouldBe true
        heldOriginFullyVisible(Rect(340f, 100f, 390f, 340f), 200, 240) shouldBe false
        heldOriginFullyVisible(Rect(20f, 100f, 220f, 170f), 200, 90) shouldBe false
        heldOriginFullyVisible(Rect.Zero, 0, 0) shouldBe false
    }

    @Test
    fun `short measured menu fits below even when the larger capacity is above`() {
        val placement = heldMenuAnchoredVerticalPlacement(420f, 180f, 40, 780, 10, 48)
        placement.menuBelow shouldBe true
        placement.menuTop shouldBe 610
    }

    @Test
    fun `pointer outside actual card and near bottom edge cannot open hold menu`() {
        heldOriginTouchInside(Offset(50f, 50f), 100, 100, 2f) shouldBe true
        heldOriginTouchInside(Offset(-1f, 50f), 100, 100, 2f) shouldBe false
        heldOriginTouchInside(Offset(50f, 99f), 100, 100, 2f) shouldBe false
        heldOriginTouchInside(Offset(100f, 50f), 100, 100, 2f) shouldBe false
        heldOriginTouchInside(Offset(1f, 50f), 100, 100, 2f) shouldBe false
    }

    @Test
    fun `lower held card stays fixed and scrollable actions open above`() {
        val placement = heldMenuAnchoredVerticalPlacement(
            sourceTop = 670f,
            sourceHeight = 90f,
            viewportTop = 40,
            viewportBottom = 780,
            gap = 10,
            requestedMenuHeight = 500,
        )
        placement.previewTop shouldBe 670f
        placement.menuBelow shouldBe false
        (placement.menuTop + placement.menuMaxHeight <= 660) shouldBe true
        heldMenuVisibleBottom(1000, 30, 200) shouldBe 770
    }

    @Test
    fun `Aria overflow placement mirrors RTL and avoids clipping`() {
        val window = IntSize(400, 800)
        val popup = IntSize(220, 200)
        compactOverflowPopupPosition(IntRect(300, 40, 340, 88), popup, window, LayoutDirection.Ltr, 12) shouldBe
            IntOffset(120, 100)
        compactOverflowPopupPosition(IntRect(300, 650, 340, 698), popup, window, LayoutDirection.Ltr, 12) shouldBe
            IntOffset(120, 438)
        compactOverflowPopupPosition(IntRect(60, 40, 100, 88), popup, window, LayoutDirection.Rtl, 12) shouldBe
            IntOffset(60, 100)
        compactOverflowPopupPosition(
            IntRect(310, 280, 350, 328),
            IntSize(470, 740),
            window,
            LayoutDirection.Ltr,
            12,
        ) shouldBe IntOffset(0, 0)
    }
}
