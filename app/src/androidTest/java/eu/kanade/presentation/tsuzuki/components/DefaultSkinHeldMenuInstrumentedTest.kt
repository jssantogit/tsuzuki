package eu.kanade.presentation.tsuzuki.components

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import eu.kanade.presentation.tsuzuki.collections.CatalogGridItem
import eu.kanade.presentation.tsuzuki.library.CanonicalLibraryScreen
import eu.kanade.presentation.tsuzuki.search.SearchCompactCard
import eu.kanade.tachiyomi.DefaultSkinValidationActivity
import eu.kanade.tachiyomi.ui.tsuzuki.library.CanonicalLibraryCardModel
import eu.kanade.tachiyomi.ui.tsuzuki.library.CanonicalLibraryReadingState
import eu.kanade.tachiyomi.ui.tsuzuki.library.CanonicalLibraryScreenState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.model.LibraryStatus
import tachiyomi.i18n.MR
import java.util.concurrent.atomic.AtomicInteger

/** Exercises the production held-menu host with actual Android touch events. */
@RunWith(AndroidJUnit4::class)
class DefaultSkinHeldMenuInstrumentedTest {
    @get:Rule
    val rule = createAndroidComposeRule<DefaultSkinValidationActivity>()

    private val opened = AtomicInteger()
    private val edited = AtomicInteger()

    @Test
    fun holdingCardDoesNotOpenItAndActionRunsOnce() {
        showCard(dark = true, nearBottom = false)
        val card = rule.onNodeWithTag("held-test-source")
        val before = card.fetchSemanticsNode().boundsInRoot
        card.performTouchInput { longClick() }
        val menu = rule.onNodeWithTag("held-context-actions", useUnmergedTree = true)
        menu.assertExists()
        assertEquals(0, opened.get())
        assertEquals(before, card.fetchSemanticsNode().boundsInRoot)
        val preview = rule.onNodeWithTag("held-context-preview", useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot
        assertTrue(kotlin.math.abs(before.left - preview.left) <= 2f)
        assertTrue(kotlin.math.abs(before.top - preview.top) <= 2f)
        assertTrue(menu.fetchSemanticsNode().boundsInRoot.top >= before.bottom)
        rule.onNodeWithText("Editar").assertHasClickAction().performClick()
        rule.waitForIdle()
        menu.assertDoesNotExist()
        assertEquals(1, edited.get())
        assertEquals(0, opened.get())
        card.performClick()
        assertEquals(1, opened.get())
    }

    @Test
    fun lowCardOpensMenuAboveAndBackCancelsWithoutExecutingAction() {
        showCard(dark = false, nearBottom = true)
        val card = rule.onNodeWithTag("held-test-source")
        val before = card.fetchSemanticsNode().boundsInRoot
        card.performTouchInput { longClick() }
        val menu = rule.onNodeWithTag("held-context-actions", useUnmergedTree = true)
        assertTrue(menu.fetchSemanticsNode().boundsInRoot.bottom <= before.top)
        assertEquals(before, card.fetchSemanticsNode().boundsInRoot)
        rule.runOnUiThread { rule.activity.onBackPressedDispatcher.onBackPressed() }
        rule.waitForIdle()
        menu.assertDoesNotExist()
        assertEquals(0, edited.get())
        assertEquals(0, opened.get())
        card.performClick()
        assertEquals(1, opened.get())
    }

    @Test
    fun edgeHoldIsRejectedButCenterHoldStillWorks() {
        showCard(dark = true, nearBottom = false)
        val card = rule.onNodeWithTag("held-test-source")
        val menu = rule.onNodeWithTag("held-context-actions", useUnmergedTree = true)
        card.performTouchInput { longClick(Offset(1f, center.y)) }
        menu.assertDoesNotExist()
        assertEquals(0, opened.get())
        card.performTouchInput { longClick(Offset(center.x, height - 1f)) }
        menu.assertDoesNotExist()
        assertEquals(0, edited.get())
        card.performTouchInput { longClick() }
        menu.assertExists()
    }

    @Test
    fun searchWorkMenuSavesWithoutNavigating() {
        assertWorkMenuSave(inCollection = false)
    }

    @Test
    fun collectionWorkMenuSavesWithoutNavigating() {
        assertWorkMenuSave(inCollection = true)
    }

    @Test
    fun compactOverflowFitsShortLabelsAndKeepsRowsTappable() {
        rule.runOnUiThread {
            rule.activity.setValidationContent(sceneId = "compact-overflow", dark = true) {
                Box(Modifier.fillMaxSize().padding(24.dp)) {
                    Box(Modifier.align(Alignment.TopEnd).width(48.dp).height(48.dp)) {
                        DefaultSkinContextMenu(expanded = true, onDismissRequest = {}) {
                            DefaultSkinContextMenuItem("Importar", null) {}
                            DefaultSkinContextMenuItem("Exportar", null) {}
                        }
                    }
                }
            }
        }
        rule.waitForIdle()
        val menu = rule.onNodeWithTag("default-skin-compact-overflow", useUnmergedTree = true)
        val width = menu.fetchSemanticsNode().boundsInRoot.width
        val maximum = with(rule.density) { 208.dp.toPx() }
        assertTrue("Short menu must be narrower than the previous minimum", width < maximum)
        rule.onNodeWithText("Importar").assertHasClickAction()
        rule.onNodeWithText("Exportar").assertHasClickAction()
    }

    @Test
    fun libraryWorkMenuReadsAndOpensTheSameCanonicalWork() {
        val read = AtomicInteger()
        val removed = AtomicInteger()
        val item = CanonicalLibraryCardModel(
            canonicalTitleId = "held-library-fixture",
            title = "Held Library Fixture",
            status = LibraryStatus.PLANNING,
            categories = emptyList(),
            readingState = CanonicalLibraryReadingState.NOT_STARTED,
        )
        opened.set(0)
        val readLabel = rule.activity.getString(MR.strings.tsuzuki_library_read_action.resourceId)
        val detailsLabel = rule.activity.getString(MR.strings.tsuzuki_details_title.resourceId)
        rule.runOnUiThread {
            rule.activity.setValidationContent(sceneId = "held-library", dark = true) {
                CanonicalLibraryScreen(
                    state = CanonicalLibraryScreenState.Success(listOf(item)),
                    onUpdateStatus = { _, _ -> error("Unexpected status update") },
                    onRemoveItem = { removed.incrementAndGet() },
                    onRead = {
                        assertEquals(item.canonicalTitleId, it.canonicalTitleId)
                        read.incrementAndGet()
                    },
                    onOpenItem = {
                        assertEquals(item.canonicalTitleId, it.canonicalTitleId)
                        opened.incrementAndGet()
                    },
                )
            }
        }
        rule.waitForIdle()
        val card = rule.onNodeWithText(item.title)
        card.performTouchInput { longClick() }
        val menu = rule.onNodeWithTag("held-context-actions", useUnmergedTree = true)
        menu.assertExists()
        rule.onAllNodesWithTag("default-skin-menu-trailing-icon", useUnmergedTree = true).assertCountEquals(2)
        assertEquals(0, opened.get())
        rule.onNodeWithText(readLabel).assertHasClickAction().performClick()
        rule.waitForIdle()
        menu.assertDoesNotExist()
        assertEquals(1, read.get())
        assertEquals(0, opened.get())
        card.performTouchInput { longClick() }
        rule.onNodeWithText(detailsLabel).assertHasClickAction().performClick()
        rule.waitForIdle()
        assertEquals(1, opened.get())
        assertEquals(1, read.get())
        assertEquals(0, removed.get())
        card.performClick()
        assertEquals(2, opened.get())
    }

    private fun assertWorkMenuSave(inCollection: Boolean) {
        opened.set(0)
        edited.set(0)
        val work = CatalogItem("fixture", "1", "Fixture Work")
        val saveLabel = rule.activity.getString(MR.strings.add_to_library.resourceId)
        rule.runOnUiThread {
            rule.activity.setValidationContent(sceneId = "held-work", dark = true) {
                DefaultSkinHeldMenuHost {
                    Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.TopCenter) {
                        Box(Modifier.width(128.dp)) {
                            if (inCollection) {
                                CatalogGridItem(
                                    item = work,
                                    onClick = { opened.incrementAndGet() },
                                    onSave = { edited.incrementAndGet() },
                                )
                            } else {
                                SearchCompactCard(
                                    item = work,
                                    onClick = { opened.incrementAndGet() },
                                    onSave = { edited.incrementAndGet() },
                                )
                            }
                        }
                    }
                }
            }
        }
        rule.waitForIdle()
        val card = rule.onNodeWithText(work.title)
        card.performTouchInput { longClick() }
        rule.onNodeWithTag("held-context-actions", useUnmergedTree = true).assertExists()
        assertEquals(0, opened.get())
        rule.onNodeWithText(saveLabel).assertHasClickAction().performClick()
        rule.waitForIdle()
        assertEquals(1, edited.get())
        assertEquals(0, opened.get())
        card.performClick()
        assertEquals(1, opened.get())
    }

    private fun showCard(dark: Boolean, nearBottom: Boolean) {
        opened.set(0)
        edited.set(0)
        rule.runOnUiThread {
            rule.activity.setValidationContent(sceneId = "held-menu", dark = dark) {
                DefaultSkinHeldMenuHost {
                    val colors = defaultSkinColors()
                    Box(
                        Modifier.fillMaxSize().background(colors.canvas)
                            .padding(top = 100.dp, bottom = if (nearBottom) 32.dp else 100.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .align(if (nearBottom) Alignment.BottomCenter else Alignment.TopCenter)
                                .width(180.dp)
                                .height(72.dp)
                                .testTag("held-test-source")
                                .defaultSkinHeldMenuClickable(
                                    onClick = { opened.incrementAndGet() },
                                    longClickLabel = "Ações",
                                    actions = listOf(
                                        DefaultSkinHeldAction("Editar", null) { edited.incrementAndGet() },
                                    ),
                                )
                                .background(colors.surface, DefaultSkinShape.Card),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("Coleção", color = colors.foreground)
                        }
                    }
                }
            }
        }
        rule.waitForIdle()
    }
}
