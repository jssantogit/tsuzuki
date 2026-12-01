package eu.kanade.presentation.tsuzuki.components

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import eu.kanade.presentation.reader.ReaderSourceCard
import eu.kanade.presentation.tsuzuki.detail.CanonicalDetailsHero
import eu.kanade.tachiyomi.DefaultSkinValidationActivity
import eu.kanade.tachiyomi.ui.tsuzuki.content.ContentSelectorScreenState
import eu.kanade.tachiyomi.ui.tsuzuki.detail.CanonicalChapterDetailItem
import eu.kanade.tachiyomi.ui.tsuzuki.detail.CanonicalTitleScreenState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.domain.tsuzuki.chapter.model.CanonicalChapter
import tachiyomi.domain.tsuzuki.model.CanonicalIdentityState
import tachiyomi.domain.tsuzuki.model.CanonicalTitle
import tachiyomi.domain.tsuzuki.provider.ProviderId
import tachiyomi.domain.tsuzuki.provider.reading.ProviderChapterReadingOption
import tachiyomi.i18n.MR
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class DefaultSkinFifthAuditInstrumentedTest {
    @get:Rule
    val rule = createAndroidComposeRule<DefaultSkinValidationActivity>()

    @Test
    fun heldMenuFourRowsKeepAriaGeometryAndSingleAction() {
        val hits = AtomicInteger()
        rule.runOnUiThread {
            rule.activity.setValidationContent(sceneId = "fifth-held-menu", dark = true) {
                DefaultSkinHeldMenuHost {
                    Box(Modifier.fillMaxSize()) {
                        Text(
                            "Collection",
                            modifier = Modifier.testTag("fifth-held-card").defaultSkinHeldMenuClickable(
                                onClick = {},
                                longClickLabel = "Actions",
                                actions = (1..4).map { index ->
                                    DefaultSkinHeldAction("Action $index", null) { hits.incrementAndGet() }
                                },
                            ),
                        )
                    }
                }
            }
        }
        rule.onNodeWithTag("fifth-held-card").performTouchInput { longClick() }
        val menu = rule.onNodeWithTag("held-context-actions", useUnmergedTree = true)
        val heightDp = menu.fetchSemanticsNode().boundsInRoot.height /
            rule.activity.resources.displayMetrics.density
        assertTrue("Four menu actions have height $heightDp dp", heightDp in 190f..216f)
        rule.onNodeWithText("Action 3").performClick()
        rule.waitForIdle()
        menu.assertDoesNotExist()
        assertEquals(1, hits.get())
    }

    @Test
    fun currentSourceAppearsOnceAndFallbackRemainsVisible() {
        val option = ProviderChapterReadingOption(
            canonicalChapterId = "chapter",
            bindingId = "binding",
            providerId = ProviderId("app.tsuzuki.mangaall"),
            facetId = "en",
            externalWorkId = "mangafire:work",
            providerChapterId = "mangafire:chapter",
            scanlationGroup = "official",
        )
        val activeKey = mutableStateOf(option.readerSourceKey)
        val options = mutableStateOf(listOf(option))
        val selected = AtomicInteger()
        rule.runOnUiThread {
            rule.activity.setValidationContent(sceneId = "fifth-source", dark = true) {
                Column(Modifier.fillMaxSize()) {
                    ReaderSourceCard(
                        state = ContentSelectorScreenState.Empty("work", "chapter"),
                        activeOptionKey = null,
                        activeContentLabel = "MangaFire · English · official",
                        failure = null,
                        onSelect = {},
                        providerOptions = options.value,
                        activeProviderSourceKey = activeKey.value,
                        onSelectProvider = { selected.incrementAndGet() },
                        onRetry = {},
                        onFindSource = {},
                        onChooseEdition = {},
                        onCancelDiscovery = {},
                    )
                }
            }
        }
        rule.onAllNodesWithText("MangaFire", substring = true).assertCountEquals(1)
        rule.onNodeWithText("MangaFire").performClick()
        assertEquals(1, selected.get())
        rule.runOnIdle { options.value = emptyList() }
        rule.onAllNodesWithText("MangaFire", substring = true).assertCountEquals(1)
    }

    @Test
    fun readingButtonIsAlwaysPresentButOnlyReadableChaptersEnableIt() {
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
        val state = mutableStateOf(empty)
        val reads = AtomicInteger()
        rule.runOnUiThread {
            rule.activity.setValidationContent(sceneId = "fifth-reading", dark = true) {
                CanonicalDetailsHero(
                    state = state.value,
                    background = Color.Black,
                    onReadTitle = { reads.incrementAndGet() },
                    onAddToLibrary = {},
                    onRemoveFromLibrary = {},
                    onRefresh = {},
                )
            }
        }
        val label = rule.activity.getString(MR.strings.tsuzuki_details_start_reading.resourceId)
        val read = rule.onNodeWithText(label)
        read.assertIsNotEnabled()
        rule.runOnIdle { state.value = empty.copy(chapters = listOf(chapter.copy(inferredFromCount = true))) }
        read.assertIsNotEnabled()
        rule.runOnIdle { state.value = empty.copy(chapters = listOf(chapter)) }
        read.assertIsEnabled().performClick()
        assertEquals(1, reads.get())
        rule.runOnIdle { state.value = empty.copy(chapters = listOf(chapter), readingStartInProgress = true) }
        read.assertIsNotEnabled()
        rule.runOnIdle { state.value = empty }
        read.assertIsNotEnabled()
    }
}
