package eu.kanade.presentation.tsuzuki.components

import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import eu.kanade.presentation.tsuzuki.detail.CanonicalTitleDetailScreen
import eu.kanade.tachiyomi.DefaultSkinValidationActivity
import eu.kanade.tachiyomi.ui.tsuzuki.detail.CanonicalChapterDetailItem
import eu.kanade.tachiyomi.ui.tsuzuki.detail.CanonicalTitleScreenState
import eu.kanade.tachiyomi.ui.tsuzuki.detail.NativeInventoryRefreshState
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapter
import tachiyomi.domain.tsuzuki.model.CanonicalIdentityState
import tachiyomi.domain.tsuzuki.model.CanonicalTitle

@RunWith(AndroidJUnit4::class)
class DefaultSkinDetailsAvailabilityInstrumentedTest {
    @get:Rule
    val rule = createAndroidComposeRule<DefaultSkinValidationActivity>()

    @Test
    fun unavailablePanelsNeverRenderAndAvailableTabsRecoverDuringRefresh() {
        val empty = CanonicalTitleScreenState.Loaded(
            title = CanonicalTitle("work", "Title", CanonicalIdentityState.RESOLVED, 0L, 0L),
            libraryEntry = null,
            chapters = emptyList(),
        )
        val chapter = CanonicalChapterDetailItem(
            chapter = CanonicalChapter(id = "one", canonicalTitleId = "work", displayNumber = "1"),
            progress = null,
            downloaded = false,
        )
        val state = mutableStateOf(empty.copy(isRefreshing = true))
        rule.runOnUiThread {
            rule.activity.setValidationContent(sceneId = "details-availability", dark = true) {
                CanonicalTitleDetailScreen(
                    state = state.value,
                    navigateUp = {},
                    onAtualizar = {},
                    onAddToLibrary = {},
                    onRemoveFromLibrary = {},
                    onReadTitle = {},
                    onOpenChapter = {},
                    onBaixarChapter = {},
                    onOpenProvidersSettings = {},
                    inventoryRefresh = NativeInventoryRefreshState(),
                )
            }
        }
        val chapters = rule.onNodeWithTag("default-skin-panel-tab-0")
        val details = rule.onNodeWithTag("default-skin-panel-tab-1")
        val chapterPanel = rule.onNodeWithTag("canonical-details-chapter-panel")
        val editorialPanel = rule.onNodeWithTag("canonical-details-editorial-panel")

        chapters.assertIsNotEnabled().assertIsNotSelected()
        details.assertIsNotEnabled().assertIsNotSelected()
        chapterPanel.assertDoesNotExist()
        editorialPanel.assertDoesNotExist()

        rule.runOnIdle { state.value = empty.copy(author = "Author", isRefreshing = true) }
        chapters.assertIsNotEnabled().assertIsNotSelected()
        details.assertIsEnabled().assertIsSelected()
        chapterPanel.assertDoesNotExist()
        editorialPanel.assertExists()

        rule.runOnIdle {
            state.value = empty.copy(author = "Author", chapters = listOf(chapter), isRefreshing = false)
        }
        chapters.assertIsEnabled().assertIsSelected()
        details.assertIsEnabled().assertIsNotSelected()
        chapterPanel.assertExists()
        details.performClick()
        details.assertIsSelected()
        editorialPanel.assertExists()

        rule.runOnIdle { state.value = empty.copy(chapters = listOf(chapter)) }
        chapters.assertIsSelected()
        details.assertIsNotEnabled().assertIsNotSelected()
        editorialPanel.assertDoesNotExist()

        rule.runOnIdle { state.value = empty }
        chapters.assertIsNotEnabled().assertIsNotSelected()
        details.assertIsNotEnabled().assertIsNotSelected()
        chapterPanel.assertDoesNotExist()
        editorialPanel.assertDoesNotExist()
    }
}
