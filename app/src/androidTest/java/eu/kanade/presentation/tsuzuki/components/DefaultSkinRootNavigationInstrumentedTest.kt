package eu.kanade.presentation.tsuzuki.components

import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteType
import androidx.compose.material3.adaptive.navigationsuite.rememberNavigationSuiteScaffoldState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import eu.kanade.tachiyomi.DefaultSkinValidationActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.atomic.AtomicInteger

/** Exercises the real navigation composition without opening providers or the production database. */
@RunWith(AndroidJUnit4::class)
class DefaultSkinRootNavigationInstrumentedTest {
    @get:Rule
    val rule = createAndroidComposeRule<DefaultSkinValidationActivity>()

    private val labels = listOf("Início", "Pesquisa", "Biblioteca", "Perfil")
    private val callbacks = AtomicInteger()

    @Test
    fun touchPreviewFollowsFingerAndCommitsOnlyOnRelease() {
        showNavigation(dark = false)
        val root = rule.onNodeWithTag(rule.activity.validationSceneTagForEvidence)
        val rootBounds = root.fetchSemanticsNode().boundsInRoot
        val home = tabCenter("Início") - rootBounds.topLeft
        val search = tabCenter("Pesquisa") - rootBounds.topLeft

        labels.forEach { rule.onNodeWithText(it).assertDoesNotExist() }
        rule.onNodeWithContentDescription("Início").assertIsSelected()
        root.performTouchInput { down(home) }
        rule.onNodeWithText("Início").assertExists()
        assertEquals(0, callbacks.get())

        root.performTouchInput { moveTo(search) }
        rule.onNodeWithText("Pesquisa").assertExists()
        rule.onNodeWithText("Início").assertDoesNotExist()
        assertEquals(0, callbacks.get())
        root.performTouchInput { up() }

        rule.onNodeWithContentDescription("Pesquisa").assertIsSelected()
        labels.forEach { rule.onNodeWithText(it).assertDoesNotExist() }
        assertEquals(1, callbacks.get())
    }

    @Test
    fun centeredTabsLeaveEqualMarginsAndOutsideReleaseCancels() {
        showNavigation(dark = true)
        val root = rule.onNodeWithTag(rule.activity.validationSceneTagForEvidence)
        val bounds = root.fetchSemanticsNode().boundsInRoot
        val first = rule.onNodeWithContentDescription(labels.first()).fetchSemanticsNode().boundsInRoot
        val last = rule.onNodeWithContentDescription(labels.last()).fetchSemanticsNode().boundsInRoot
        val leftMargin = first.left - bounds.left
        val rightMargin = bounds.right - last.right
        assertTrue("Navigation must leave free margins", leftMargin > 0 && rightMargin > 0)
        assertTrue("Navigation must be centered", kotlin.math.abs(leftMargin - rightMargin) <= 2f)
        val home = tabCenter("Início") - bounds.topLeft
        val outside = Offset(leftMargin / 2f, home.y)

        root.performTouchInput {
            down(home)
            moveTo(outside)
            up()
        }
        rule.onNodeWithContentDescription("Início").assertIsSelected()
        labels.forEach { rule.onNodeWithText(it).assertDoesNotExist() }
        assertEquals(0, callbacks.get())

        val library = tabCenter("Biblioteca") - bounds.topLeft
        root.performTouchInput {
            down(library)
            up()
        }
        rule.onNodeWithContentDescription("Biblioteca").assertIsSelected()
        assertEquals(1, callbacks.get())
    }

    private fun tabCenter(label: String): Offset =
        rule.onNodeWithContentDescription(label).fetchSemanticsNode().boundsInRoot.center

    private fun showNavigation(dark: Boolean) {
        callbacks.set(0)
        rule.runOnUiThread {
            rule.activity.setValidationContent(sceneId = "root_navigation_gesture", dark = dark) {
                var selected by remember { mutableIntStateOf(0) }
                val state = rememberNavigationSuiteScaffoldState()
                TsuzukiRootNavigationScaffold(
                    navigationSuiteType = NavigationSuiteType.NavigationBar,
                    state = state,
                    navigationItems = { modifier ->
                        labels.forEachIndexed { index, label ->
                            TsuzukiRootNavigationItem(
                                selected = selected == index,
                                rail = false,
                                icon = ColorPainter(Color.Gray),
                                label = label,
                                onClick = {
                                    selected = index
                                    callbacks.incrementAndGet()
                                },
                                modifier = modifier,
                            )
                        }
                    },
                    content = {},
                )
            }
        }
        rule.waitForIdle()
    }
}
