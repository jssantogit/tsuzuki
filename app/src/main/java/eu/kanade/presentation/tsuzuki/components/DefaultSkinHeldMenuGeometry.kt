package eu.kanade.presentation.tsuzuki.components

import kotlin.math.roundToInt

/** Keep floating app chrome outside the readable held-preview/menu region. */
internal fun heldMenuVisibleBottom(
    viewportHeight: Int,
    systemBottomInset: Int,
    chromeReserve: Int,
): Int = (viewportHeight - systemBottomInset - chromeReserve).coerceIn(0, viewportHeight)

/** Reserve enough space for a selected row while making the action list scrollable if needed. */
internal fun heldMenuMaxHeight(
    availableHeight: Int,
    minPreview: Int,
    gap: Int,
): Int = minOf(
    (availableHeight - minPreview - gap).coerceAtLeast(0),
    (availableHeight.coerceAtLeast(0) * 0.80f).roundToInt(),
)

/** Shrink large grid tiles rather than pushing the action list out of view. */
internal fun heldMenuPreviewScale(
    plateWidth: Int,
    plateHeight: Int,
    viewportWidth: Int,
    margin: Int,
    availableHeight: Int,
    menuHeight: Int,
    gap: Int,
): Float {
    val widthScale = (viewportWidth - 2 * margin).coerceAtLeast(1).toFloat() /
        plateWidth.coerceAtLeast(1)
    val heightScale = (availableHeight - menuHeight - gap).coerceAtLeast(1).toFloat() /
        plateHeight.coerceAtLeast(1)
    return minOf(1f, widthScale, heightScale).coerceAtLeast(0.02f)
}
