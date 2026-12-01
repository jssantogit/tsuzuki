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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import eu.kanade.tachiyomi.DefaultSkinValidationActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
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

    private fun showCard(dark: Boolean, nearBottom: Boolean) {
        opened.set(0)
        edited.set(0)
        rule.runOnUiThread {
            rule.activity.setValidationContent(sceneId = "held-menu", dark = dark) {
                DefaultSkinHeldMenuHost {
                    val colors = defaultSkinColors()
                    Box(Modifier.fillMaxSize().background(colors.canvas).padding(vertical = 100.dp)) {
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
