package eu.kanade.presentation.tsuzuki

import android.app.Instrumentation
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.adaptive.navigationsuite.NavigationSuiteType
import androidx.compose.material3.adaptive.navigationsuite.rememberNavigationSuiteScaffoldState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import cafe.adriel.voyager.navigator.Navigator
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.model.AppTheme
import eu.kanade.domain.ui.model.ThemeMode
import eu.kanade.presentation.library.components.MangaGridCover
import eu.kanade.presentation.manga.components.MangaCoverLoadEvent
import eu.kanade.presentation.more.settings.components.SettingsCanvas
import eu.kanade.presentation.more.settings.components.SettingsGroup
import eu.kanade.presentation.more.settings.screen.IntegrationSettingRow
import eu.kanade.presentation.more.settings.screen.IntegrationToggleRow
import eu.kanade.presentation.more.settings.screen.SettingsAppearanceScreen
import eu.kanade.presentation.more.settings.screen.SettingsMainScreen
import eu.kanade.presentation.theme.LocalWorkCardShape
import eu.kanade.presentation.theme.TachiyomiTheme
import eu.kanade.presentation.theme.ambient.AmbientArtworkScope
import eu.kanade.presentation.theme.ambient.AmbientNavigationState
import eu.kanade.presentation.theme.ambient.AmbientPalette
import eu.kanade.presentation.theme.ambient.AmbientTabScope
import eu.kanade.presentation.theme.ambient.LocalAmbientPalette
import eu.kanade.presentation.theme.ambient.LocalProgressiveNavigationInset
import eu.kanade.presentation.theme.ambient.progressiveArtworkMask
import eu.kanade.presentation.tsuzuki.catalog.CatalogItemCard
import eu.kanade.presentation.tsuzuki.components.DefaultSkinListSurface
import eu.kanade.presentation.tsuzuki.components.DefaultSkinPrimaryButton
import eu.kanade.presentation.tsuzuki.components.DefaultSkinSecondaryButton
import eu.kanade.presentation.tsuzuki.components.DefaultSkinShape
import eu.kanade.presentation.tsuzuki.components.TsuzukiRootNavigationScaffold
import eu.kanade.presentation.tsuzuki.components.defaultSkinColors
import eu.kanade.presentation.tsuzuki.detail.CanonicalDetailsHero
import eu.kanade.presentation.tsuzuki.search.SearchCompactCard
import eu.kanade.tachiyomi.DefaultSkinValidationActivity
import eu.kanade.tachiyomi.ui.tsuzuki.detail.CanonicalTitleScreenState
import eu.kanade.tachiyomi.ui.tsuzuki.settings.TsuzukiIntegrationAuthState
import eu.kanade.tachiyomi.ui.tsuzuki.settings.TsuzukiIntegrationConfigState
import eu.kanade.tachiyomi.ui.tsuzuki.settings.TsuzukiIntegrationSettingsItem
import mihon.app.di.appGraph
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test
import org.junit.runner.RunWith
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.preference.AndroidPreferenceStore
import tachiyomi.domain.tsuzuki.catalog.model.CatalogItem
import tachiyomi.domain.tsuzuki.catalog.model.CatalogScore
import tachiyomi.domain.tsuzuki.integration.IntegrationId
import tachiyomi.domain.tsuzuki.integration.interactor.ComputeTsuzukiRating
import tachiyomi.domain.tsuzuki.integration.model.IntegrationCategory
import tachiyomi.domain.tsuzuki.integration.model.TsuzukiRatingSource
import tachiyomi.domain.tsuzuki.model.CanonicalIdentityState
import tachiyomi.domain.tsuzuki.model.CanonicalTitle
import tachiyomi.i18n.MR
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.Collections
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import android.graphics.Color as AndroidColor

/** Actual production composables rendered in a disposable, network-free host. */
@RunWith(AndroidJUnit4::class)
class DefaultSkinRenderedValidationInstrumentedTest {
    private val instrumentation: Instrumentation
        get() = InstrumentationRegistry.getInstrumentation()

    companion object {
        private val renderedRunId = UUID.randomUUID().toString()

        @JvmStatic
        @BeforeClass
        fun clearOwnedEvidenceDirectoryOnce() {
            val targetContext = InstrumentationRegistry.getInstrumentation().targetContext
            File(requireNotNull(targetContext.getExternalFilesDir(null)), "default-skin-rendered")
                .deleteRecursively()
        }
    }

    @Test
    fun globalWorkCardRadiusPreferenceUpdatesOnlyWorkCardShape() = withHost { activity ->
        val preference = activity.appGraph.uiPreferences.workCardCornerRadius
        val previous = preference.get()
        val observedShapes = AtomicReference<List<Shape>>(emptyList())
        try {
            instrumentation.runOnMainSync {
                preference.set(12)
                activity.setValidationContent(sceneId = "global-work-card-radius-interaction") {
                    TachiyomiTheme {
                        val shapes = listOf(
                            DefaultSkinShape.WorkCard,
                            DefaultSkinShape.Card,
                            DefaultSkinShape.Control,
                            CardDefaults.shape,
                            MaterialTheme.shapes.medium,
                        )
                        SideEffect { observedShapes.set(shapes) }
                        Navigator(screen = SettingsAppearanceScreen, onBackPressed = null) { _ ->
                            SettingsAppearanceScreen.Content()
                        }
                    }
                }
            }
            awaitSemantics(activity) { snapshot ->
                snapshot.any { it.tag == "appearance_theme_mode" } &&
                    observedShapes.get().size == 5
            }
            val initialShapes = observedShapes.get()
            assertEquals(RoundedCornerShape(12.dp), initialShapes[0])
            assertEquals(RoundedCornerShape(18.dp), initialShapes[1])
            assertEquals(RoundedCornerShape(14.dp), initialShapes[2])
            assertEquals(initialShapes[3], initialShapes[4])
            val sceneGeneration = activity.validationSceneGeneration
            val location = screenLocation(activity)
            val centerX = location[0] + activity.composeView.width / 2
            val device = UiDevice.getInstance(instrumentation)
            device.swipe(
                centerX,
                location[1] + (activity.composeView.height * 0.90f).toInt(),
                centerX,
                location[1] + (activity.composeView.height * 0.10f).toInt(),
                16,
            )
            val radii = listOf(0, 4, 8, 12, 16)
            fun radiusOptions(nodes: List<NodeSnapshot>): List<NodeSnapshot> =
                nodes.filter { node -> radii.any { node.tag == "appearance_work_card_radius_$it" } }
            var nodes = awaitSemantics(activity) { snapshot ->
                radiusOptions(snapshot).size == radii.size &&
                    radiusOptions(snapshot).all { it.bounds.width > 0f && it.bounds.height > 0f }
            }
            for (radius in listOf(0, 4, 8, 16, 12)) {
                val tag = "appearance_work_card_radius_$radius"
                val option = nodes.singleNode(tag)
                assertTrue(
                    "Radius preset $radius accepts a real tap",
                    device.click(
                        location[0] + option.bounds.center.x.toInt(),
                        location[1] + option.bounds.center.y.toInt(),
                    ),
                )
                val expectedShape = RoundedCornerShape(radius.dp)
                nodes = awaitSemantics(activity) { snapshot ->
                    snapshot.any { it.tag == tag && it.selected == true } &&
                        observedShapes.get().firstOrNull() == expectedShape
                }
                assertEquals("Selection must persist to the real preference", radius, preference.get())
                assertEquals("Exactly one preset is selected", 1, radiusOptions(nodes).count { it.selected == true })
                assertEquals(expectedShape, observedShapes.get().first())
                assertEquals(
                    "Generic cards, controls and Material shapes must not change",
                    initialShapes.drop(1),
                    observedShapes.get().drop(1),
                )
                assertEquals(
                    "No fixture recreation between selections",
                    sceneGeneration,
                    activity.validationSceneGeneration,
                )
            }
        } finally {
            instrumentation.runOnMainSync { preference.set(previous) }
        }
    }

    @Test
    fun searchAndCatalogCardsRenderAndExpandTheSameAggregate() = withHost { activity ->
        val item = CatalogItem(
            provider = "mal",
            providerId = "rating-fixture",
            title = "Rating fixture",
            scores = listOf(
                CatalogScore(provider = "mal", value = 8.4, maxValue = 10.0),
                CatalogScore(provider = "kitsu", value = 80.0, maxValue = 100.0),
            ),
            tsuzukiRating = requireNotNull(
                ComputeTsuzukiRating(
                    listOf(
                        TsuzukiRatingSource("mal", value = 8.4, maxValue = 10.0),
                        TsuzukiRatingSource("kitsu", value = 80.0, maxValue = 100.0),
                    ),
                ),
            ),
        )
        val workClicks = AtomicInteger()
        val device = UiDevice.getInstance(instrumentation)
        val fixtures = listOf(AppTheme.DEFAULT, AppTheme.PROGRESSIVE_BLUR).flatMap { preset ->
            listOf(false, true).map { catalog -> preset to catalog }
        }
        for ((preset, catalog) in fixtures) {
            val screen = if (catalog) "rating-catalog" else "rating-search"
            instrumentation.runOnMainSync {
                activity.setValidationContent(sceneId = "$screen-${preset.name}") {
                    TachiyomiTheme(appTheme = preset, amoled = false) {
                        Column(Modifier.fillMaxWidth()) {
                            if (catalog) {
                                CatalogItemCard(item = item, onClick = { workClicks.incrementAndGet() })
                            } else {
                                SearchCompactCard(item = item, onClick = { workClicks.incrementAndGet() })
                            }
                        }
                    }
                }
            }
            val collapsed = awaitSemantics(activity) { nodes ->
                nodes.any { "8.2/10" in it.text } && nodes.any { "+2" in it.text } &&
                    nodes.none { it.tag == "tsuzuki_rating_details" }
            }
            val aggregate = collapsed.first { "8.2/10" in it.text }
            val summary = collapsed.singleNode("tsuzuki_rating_summary")
            val density = activity.resources.displayMetrics.density
            assertTrue("Rating summary must remain independently actionable", summary.hasClickAction)
            assertTrue("Rating touch target must retain 48 dp", summary.layoutBounds.height / density >= 47.5f)
            val location = screenLocation(activity)
            fun tapAggregate() {
                assertTrue(
                    device.click(
                        location[0] + aggregate.bounds.center.x.toInt(),
                        location[1] + aggregate.bounds.center.y.toInt(),
                    ),
                )
            }
            tapAggregate()
            val expanded = awaitSemantics(activity) { nodes ->
                nodes.any { it.tag == "tsuzuki_rating_details" } &&
                    nodes.any { "8.4/10" in it.text } && nodes.any { "80%" in it.text }
            }
            val panel = expanded.singleNode("tsuzuki_rating_details")
            assertTrue(
                "Expanded compact ratings must occupy less than 72 dp",
                panel.layoutBounds.height / density < 72f,
            )
            assertEquals("Rating expansion must not open the work", 0, workClicks.get())
            tapAggregate()
            awaitSemantics(activity) { nodes ->
                nodes.none { it.tag == "tsuzuki_rating_details" } && nodes.any { "8.2/10" in it.text }
            }
            assertEquals("Rating collapse must not open the work", 0, workClicks.get())
        }
    }

    @Test
    fun gridCoverClipsArtworkAndOverlayAtEveryCorner() = withHost { activity ->
        val background = AndroidColor.rgb(240, 240, 240)
        val artwork = AndroidColor.rgb(200, 30, 30)
        val overlay = AndroidColor.rgb(30, 60, 200)
        for (radius in listOf(0, 8, 16)) {
            val scene = "grid-cover-radius-$radius"
            instrumentation.runOnMainSync {
                activity.setValidationContent(sceneId = scene) {
                    CompositionLocalProvider(LocalWorkCardShape provides RoundedCornerShape(radius.dp)) {
                        Box(
                            Modifier.width(120.dp).background(Color(background)).testTag("grid_cover_fixture"),
                        ) {
                            MangaGridCover(
                                cover = { Box(Modifier.fillMaxSize().background(Color(artwork))) },
                                content = {
                                    Box(
                                        Modifier.align(Alignment.BottomCenter)
                                            .fillMaxWidth()
                                            .fillMaxHeight(0.33f)
                                            .background(Color(overlay)),
                                    )
                                },
                            )
                        }
                    }
                }
            }
            val pixels = captureRenderedState(
                activity = activity,
                destination = File(artifactDirectory(), "$scene.png"),
                expectedTheme = "light",
                fixtureId = scene,
                expectedSceneId = scene,
                targetTag = "grid_cover_fixture",
                identityTags = listOf("grid_cover_fixture"),
            ) { bitmap, origin, bounds ->
                val left = origin[0] + bounds.left.toInt()
                val top = origin[1] + bounds.top.toInt()
                val right = origin[0] + bounds.right.toInt() - 1
                val bottom = origin[1] + bounds.bottom.toInt() - 1
                val center = (left + right) / 2
                fun probe(x: Int, y: Int) = PixelProbe(x, y, bitmap.getPixel(x, y))
                mapOf(
                    "top-left" to probe(left + 1, top + 1),
                    "top-right" to probe(right - 1, top + 1),
                    "bottom-left" to probe(left + 1, bottom - 1),
                    "bottom-right" to probe(right - 1, bottom - 1),
                    "top-center" to probe(center, top + 1),
                    "bottom-center" to probe(center, bottom - 1),
                )
            }
            val cornerArtwork = if (radius == 0) artwork else background
            val cornerOverlay = if (radius == 0) overlay else background
            assertEquals(cornerArtwork, pixels.getValue("top-left").color)
            assertEquals(cornerArtwork, pixels.getValue("top-right").color)
            assertEquals(cornerOverlay, pixels.getValue("bottom-left").color)
            assertEquals(cornerOverlay, pixels.getValue("bottom-right").color)
            assertEquals(artwork, pixels.getValue("top-center").color)
            assertEquals(overlay, pixels.getValue("bottom-center").color)
        }
    }

    @Test
    fun searchArtworkFixturesKeepTheForegroundInsideOneStableMeasuredFrame() = withHost { activity ->
        val fixtures = listOf(
            ArtworkFixture("two-thirds", 300, 450, whitespace = false),
            ArtworkFixture("wide", 600, 200, whitespace = false),
            ArtworkFixture("tall", 200, 600, whitespace = false),
            ArtworkFixture("intrinsic-whitespace", 300, 450, whitespace = true),
            ArtworkFixture("failed", 0, 0, whitespace = false),
            ArtworkFixture("missing", 0, 0, whitespace = false),
        )
        val artifactDirectory = artifactDirectory()
        val measurements = mutableListOf<String>()

        fixtures.forEach { fixture ->
            val data = if (fixture.name == "failed") {
                File(activity.cacheDir, "does-not-exist-${System.nanoTime()}.png").toURI().toString()
            } else if (fixture.name == "missing") {
                null
            } else {
                createFixture(activity.cacheDir, fixture, markerBands = fixture.name == "wide").toURI().toString()
            }
            val foregroundEvents = Collections.synchronizedList(mutableListOf<MangaCoverLoadEvent>())
            val terminalLoadEvents = CountDownLatch(if (data == null) 0 else 1)
            val cardClicks = AtomicInteger()
            instrumentation.runOnMainSync {
                activity.setValidationContent(sceneId = "search-${fixture.name}") {
                    Column(Modifier.fillMaxWidth()) {
                        SearchCompactCard(
                            item = CatalogItem(
                                provider = "render-fixture",
                                providerId = fixture.name,
                                title = "fixture:${fixture.name}",
                                coverUrl = data,
                            ),
                            onClick = { cardClicks.incrementAndGet() },
                            onForegroundLoadEvent = { event ->
                                foregroundEvents += event
                                if (event is MangaCoverLoadEvent.Succeeded || event is MangaCoverLoadEvent.Failed) {
                                    terminalLoadEvents.countDown()
                                }
                            },
                        )
                    }
                }
            }
            instrumentation.waitForIdleSync()
            if (data != null) {
                assertTrue(
                    "Coil did not finish fixture ${fixture.name}",
                    terminalLoadEvents.await(10, TimeUnit.SECONDS),
                )
            }
            val nodes = awaitSemantics(activity) { snapshot ->
                val missingArtworkAttempted =
                    fixture.name != "missing" ||
                        foregroundEvents.any {
                            it is MangaCoverLoadEvent.Attempt && !it.requestDataPresent
                        }
                snapshot.any { it.tag == "search_compact_card" } &&
                    snapshot.any { it.tag == "search_compact_artwork_frame" } &&
                    snapshot.any { "fixture:${fixture.name}" in it.text } &&
                    missingArtworkAttempted
            }
            if (fixture.name == "failed") {
                assertTrue(foregroundEvents.any { it is MangaCoverLoadEvent.Failed && !it.willFallback })
            } else if (fixture.name == "missing") {
                assertTrue(foregroundEvents.any { it is MangaCoverLoadEvent.Attempt && !it.requestDataPresent })
            } else {
                assertTrue(foregroundEvents.any { it is MangaCoverLoadEvent.Succeeded })
            }

            val card = nodes.singleNode("search_compact_card")
            val frame = nodes.singleNode("search_compact_artwork_frame")
            val foreground = nodes.singleNode("search_compact_artwork_foreground")
            val atmosphere = nodes.singleNodeOrNull("search_compact_artwork_atmosphere")
            assertTrue("Compact card must be the sole click owner", card.hasClickAction && card.role == Role.Button)
            assertEquals(
                "Artwork must not create another clickable target",
                1,
                nodes.count { it.hasClickAction && rectsOverlap(it.bounds, frame.bounds) },
            )
            assertRectApproximately(frame.layoutBounds, foreground.layoutBounds)
            val semanticArtwork = nodes.filter {
                it.contentDescription == listOf("fixture:${fixture.name}") && rectsOverlap(it.bounds, frame.bounds)
            }
            assertEquals("Only the foreground artwork should describe this fixture", 1, semanticArtwork.size)
            atmosphere?.let {
                assertRectApproximately(frame.layoutBounds, it.layoutBounds)
                assertTrue("Decorative artwork must remain semantics-free", it.contentDescription.isEmpty())
            }
            assertRatio(frame.layoutBounds, 2f / 3f)
            val screenshot = File(artifactDirectory, "search-${fixture.name}.png")
            val markerPixels = captureRenderedState(
                activity = activity,
                destination = screenshot,
                expectedTheme = activity.validationThemeForEvidence,
                fixtureId = fixture.name,
                expectedSceneId = "search-${fixture.name}",
                targetTag = "search_compact_card",
                identityTags = listOf(
                    "search_compact_card",
                    "search_compact_artwork_frame",
                    "search_compact_artwork_foreground",
                ),
                requiredSemanticText = "fixture:${fixture.name}",
            ) { bitmap, windowOrigin, _ ->
                if (fixture.name == "wide") {
                    val leftMarker = AndroidColor.rgb(246, 49, 166)
                    val rightMarker = AndroidColor.rgb(25, 221, 242)
                    val centerY = windowOrigin[1] + frame.layoutBounds.center.y.toInt()
                    val leftX = windowOrigin[0] + (frame.layoutBounds.left + frame.layoutBounds.width * 0.12f).toInt()
                    val rightX = windowOrigin[0] + (frame.layoutBounds.left + frame.layoutBounds.width * 0.88f).toInt()
                    val markers = mapOf(
                        "foreground-left-marker" to PixelProbe(leftX, centerY, bitmap.getPixel(leftX, centerY)),
                        "foreground-right-marker" to PixelProbe(rightX, centerY, bitmap.getPixel(rightX, centerY)),
                    )
                    measurements += listOf(
                        "wide-markers",
                        Integer.toHexString(markers.getValue("foreground-left-marker").color),
                        Integer.toHexString(markers.getValue("foreground-right-marker").color),
                    ).joinToString(",")
                    markers
                } else {
                    emptyMap()
                }
            }
            if (fixture.name == "wide") {
                val leftMarker = AndroidColor.rgb(246, 49, 166)
                val rightMarker = AndroidColor.rgb(25, 221, 242)
                val centeredCropBackground = AndroidColor.rgb(246, 207, 218)
                assertEquals(
                    "Crop must keep the centered poster region and exclude both side marker bands",
                    listOf(centeredCropBackground, centeredCropBackground),
                    markerPixels.values.map { it.color },
                )
                assertTrue(
                    "The cropped poster must not expose either discarded side marker",
                    markerPixels.values.none { it.color == leftMarker || it.color == rightMarker },
                )
            }
            measurements += listOf(
                fixture.name,
                frame.bounds.toCsv(),
                frame.layoutBounds.toCsv(),
                foreground.layoutBounds.toCsv(),
            ).joinToString(",")

            val location = screenLocation(activity)
            UiDevice.getInstance(instrumentation).click(
                location[0] + card.bounds.center.x.toInt(),
                location[1] + card.bounds.center.y.toInt(),
            )
            instrumentation.waitForIdleSync()
            assertEquals("Only the compact card tap opens the result", 1, cardClicks.get())
        }

        File(artifactDirectory, "search-measurements.csv").writeText(
            "fixture,visible-frame,raw-frame,raw-foreground\n${measurements.joinToString("\n")}\n",
        )
        assertTrue(File(artifactDirectory, "search-measurements.csv").length() > 0L)
    }

    @Test
    fun measuredLayerAssertionRejectsAnIntentionallyMisalignedFixture() {
        val expected = Rect(0f, 0f, 148f, 222f)
        val shifted = Rect(0f, 2f, 148f, 224f)
        val error = runCatching { assertRectApproximately(expected, shifted) }.exceptionOrNull()
        assertTrue("Bounds probe accepted intentionally shifted layer", error is AssertionError)
        val wrongRatio = runCatching { assertRatio(Rect(0f, 0f, 148f, 300f), 2f / 3f) }.exceptionOrNull()
        assertTrue("Ratio probe accepted intentionally malformed frame", wrongRatio is AssertionError)
        val containmentError = runCatching {
            assertRectContains(Rect(0f, 0f, 100f, 100f), Rect(102f, 102f, 104f, 104f))
        }.exceptionOrNull()
        assertTrue("Surface grouping probe accepted a row escaping its surface", containmentError is AssertionError)
        val flowError = runCatching {
            assertVerticalFlow(Rect(0f, 0f, 100f, 50f), Rect(0f, 48f, 100f, 70f), "negative oracle fixture")
        }.exceptionOrNull()
        assertTrue("Content-flow probe accepted overlapping metadata", flowError is AssertionError)
        val expectedMarkers = listOf(AndroidColor.rgb(246, 49, 166), AndroidColor.rgb(25, 221, 242))
        val cropEquivalentMarkers = listOf(AndroidColor.rgb(246, 207, 218), AndroidColor.rgb(246, 207, 218))
        assertTrue(
            "Foreground-fit pixel oracle accepted crop-equivalent edge pixels",
            runCatching { assertEquals(expectedMarkers, cropEquivalentMarkers) }.exceptionOrNull() is AssertionError,
        )
    }

    @Test
    fun settingsRootRendersSixGroupedSurfacesWithCompactRowsAndSectionRhythm() = withHost { activity ->
        val expectedRows = mapOf(
            "account" to "account",
            "tracking" to "account",
            "personalization" to "experience",
            "reading" to "experience",
            "library" to "experience",
            "integrations" to "content",
            "providers" to "content",
            "downloads" to "data",
            "data_storage" to "data",
            "security" to "system",
            "diagnostics" to "system",
            "advanced" to "system",
            "about" to "about",
        )
        val artifactDirectory = artifactDirectory()
        val foundRows = mutableSetOf<String>()
        val foundHeadings = mutableSetOf<String>()
        val foundSurfaces = mutableSetOf<String>()
        val foundDividers = mutableSetOf<String>()
        val measuredInterGroupGaps = mutableListOf<Float>()
        val measuredLabelSurfaceGaps = mutableListOf<Float>()

        listOf(false, true).forEach { dark ->
            instrumentation.runOnMainSync {
                activity.setValidationContent(sceneId = "settings-root-${if (dark) "dark" else "light"}", dark = dark) {
                    Navigator(screen = SettingsMainScreen, onBackPressed = null) { _ ->
                        SettingsMainScreen.Content(twoPane = false, navigateUp = null)
                    }
                }
            }
            awaitSemantics(activity) { nodes -> nodes.any { it.tag == "settings_heading_account" } }
            captureRenderedState(
                activity = activity,
                destination = File(artifactDirectory, if (dark) "settings-dark.png" else "settings-light.png"),
                expectedTheme = if (dark) "dark" else "light",
                fixtureId = "settings-root",
                expectedSceneId = "settings-root-${if (dark) "dark" else "light"}",
                targetTag = "settings_surface_account",
                identityTags = listOf(
                    "settings_heading_account",
                    "settings_surface_account",
                    "settings_destination_account",
                    "settings_destination_tracking",
                ),
            )

            repeat(18) {
                val nodes = semanticsNodes(activity)
                val byTag = nodes.filter { it.tag.isNotBlank() }.associateBy { it.tag }
                foundHeadings += byTag.keys.filter { it.startsWith("settings_heading_") }
                foundSurfaces += byTag.keys.filter { it.startsWith("settings_surface_") }
                foundDividers += byTag.keys.filter { it.startsWith("settings_divider_") }
                expectedRows.keys.forEach { row ->
                    val rowNode = byTag["settings_destination_$row"] ?: return@forEach
                    foundRows += row
                    val group = expectedRows.getValue(row)
                    val surface = byTag["settings_surface_$group"]
                    assertNotNull("$row must be inside its $group shared surface", surface)
                    assertRectContains(requireNotNull(surface).layoutBounds, rowNode.layoutBounds)
                }

                val visibleGroups = listOf("account", "experience", "content", "data", "system", "about")
                    .mapNotNull { key ->
                        val heading = byTag["settings_heading_$key"] ?: return@mapNotNull null
                        val surface = byTag["settings_surface_$key"] ?: return@mapNotNull null
                        key to (heading.layoutBounds to surface.layoutBounds)
                    }
                visibleGroups.forEach { (_, bounds) ->
                    measuredLabelSurfaceGaps += bounds.second.top - bounds.first.bottom
                }
                visibleGroups.zipWithNext().forEach { (previous, next) ->
                    measuredInterGroupGaps += next.second.first.top - previous.second.second.bottom
                }
                if (foundRows.containsAll(expectedRows.keys)) return@repeat
                val device = UiDevice.getInstance(instrumentation)
                device.swipe(
                    device.displayWidth / 2,
                    device.displayHeight * 3 / 4,
                    device.displayWidth / 2,
                    device.displayHeight / 4,
                    12,
                )
                instrumentation.waitForIdleSync()
            }
        }

        assertEquals(expectedRows.keys, foundRows)
        assertEquals(
            setOf(
                "settings_heading_account",
                "settings_heading_experience",
                "settings_heading_content",
                "settings_heading_data",
                "settings_heading_system",
                "settings_heading_about",
            ),
            foundHeadings,
        )
        assertEquals(
            setOf(
                "settings_surface_account",
                "settings_surface_experience",
                "settings_surface_content",
                "settings_surface_data",
                "settings_surface_system",
                "settings_surface_about",
            ),
            foundSurfaces,
        )
        assertEquals(7, foundDividers.size)
        assertTrue(
            "Need measured adjacent group and label/surface pairs",
            measuredInterGroupGaps.isNotEmpty() && measuredLabelSurfaceGaps.isNotEmpty(),
        )
        assertTrue(
            "Inter-group rhythm should exceed label-to-surface gap " +
                "(inter=$measuredInterGroupGaps intra=$measuredLabelSurfaceGaps)",
            measuredInterGroupGaps.min() > measuredLabelSurfaceGaps.max(),
        )
        writeMeasurements(
            "settings-measurements.csv",
            buildList {
                add("heading,surface,row-count,divider-count,inter-group-gap-px,label-surface-gap-px")
                addAll(
                    foundSurfaces.sorted().map { surface ->
                        val key = surface.removePrefix("settings_surface_")
                        val rows = expectedRows.filterValues { it == key }.keys.joinToString("|")
                        val dividerCount = foundDividers.count { it.startsWith("settings_divider_${key}_") }
                        listOf(
                            "settings_heading_$key",
                            surface,
                            rows,
                            dividerCount,
                            measuredInterGroupGaps.joinToString("|"),
                            measuredLabelSurfaceGaps.joinToString("|"),
                        ).joinToString(",")
                    },
                )
            },
        )
    }

    @Test
    fun ownedPresetsShareIdenticalRenderedGeometryAndActions() = withHost { activity ->
        val tags = listOf("parity_canvas", "parity_surface", "parity_primary", "parity_secondary")
        val clicks = AtomicInteger(0)
        val device = UiDevice.getInstance(instrumentation)
        for (dark in listOf(false, true)) {
            for (amoled in listOf(false, true)) {
                var baseline: List<NodeSnapshot>? = null
                for (preset in listOf(AppTheme.DEFAULT, AppTheme.PROGRESSIVE_BLUR)) {
                    val scene = "preset-parity-$dark-$amoled-${preset.name}"
                    instrumentation.runOnMainSync {
                        activity.setValidationContent(sceneId = scene, dark = dark) {
                            TachiyomiTheme(appTheme = preset, amoled = amoled) {
                                CompositionLocalProvider(
                                    LocalAmbientPalette provides AmbientPalette(Color.Red, Color.Blue),
                                ) {
                                    SettingsCanvas(modifier = Modifier.testTag("parity_canvas")) {
                                        SettingsGroup(surfaceTestTag = "parity_surface") {
                                            DefaultSkinPrimaryButton(
                                                text = "Primary",
                                                onClick = { clicks.incrementAndGet() },
                                                modifier = Modifier.fillMaxWidth().testTag("parity_primary"),
                                            )
                                            DefaultSkinSecondaryButton(
                                                text = "Secondary",
                                                onClick = { clicks.incrementAndGet() },
                                                modifier = Modifier.fillMaxWidth().testTag("parity_secondary"),
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                    val nodes = awaitSemantics(activity) { observed ->
                        tags.all { tag -> observed.any { it.tag == tag } }
                    }
                    val measurements = tags.map { nodes.singleNode(it) }
                    baseline?.let { expected ->
                        assertEquals("Preset must not change shared geometry or semantics", expected, measurements)
                    } ?: run { baseline = measurements }
                    val before = clicks.get()
                    val location = screenLocation(activity)
                    val button = measurements.first { it.tag == "parity_primary" }
                    assertTrue(
                        device.click(
                            location[0] + button.bounds.center.x.toInt(),
                            location[1] + button.bounds.center.y.toInt(),
                        ),
                    )
                    instrumentation.waitForIdleSync()
                    assertEquals("Primary action must execute exactly once", before + 1, clicks.get())
                }
            }
        }
    }

    @Test
    fun defaultSkinCanvasAndGroupSurfaceRenderSemanticLightAndDarkRoles() = withHost { activity ->
        val artifactDirectory = artifactDirectory()
        val paletteMeasurements = mutableListOf<String>()
        val preferences = activity.appGraph.uiPreferences
        val previousAmoled = preferences.themeDarkAmoled.get()
        val previousTheme = preferences.appTheme.get()
        try {
            preferences.appTheme.set(AppTheme.DEFAULT)
            listOf(
                PaletteFixture("light", false, 0xFFF7F7F8.toInt(), 0xFFFFFFFF.toInt()),
                PaletteFixture("dark", true, 0xFF0B0C0D.toInt(), 0xFF1C1E1F.toInt()),
                PaletteFixture("amoled", true, 0xFF000000.toInt(), 0xFF101112.toInt(), amoled = true),
            ).forEach { fixture ->
                instrumentation.runOnMainSync {
                    preferences.themeDarkAmoled.set(fixture.amoled)
                    activity.setValidationContent(sceneId = "palette-${fixture.name}", dark = fixture.dark) {
                        TachiyomiTheme(appTheme = AppTheme.DEFAULT, amoled = fixture.amoled) {
                            val material = MaterialTheme.colorScheme
                            val skin = defaultSkinColors()
                            SideEffect {
                                if (fixture.amoled) {
                                    assertEquals(skin.canvas, material.background)
                                    assertEquals(skin.surface, material.surfaceContainer)
                                    assertEquals(skin.surfaceMuted, material.surfaceContainerHigh)
                                    assertEquals(skin.foreground, material.onSurface)
                                }
                            }
                            SettingsCanvas(modifier = Modifier.testTag("palette_canvas")) {
                                SettingsGroup(surfaceTestTag = "palette_surface") {
                                    Box(Modifier.fillMaxWidth().height(140.dp).testTag("palette_surface_probe"))
                                }
                            }
                        }
                    }
                }
                val nodes = awaitSemantics(activity) { it.any { node -> node.tag == "palette_surface_probe" } }
                val canvas = nodes.singleNode("palette_canvas").bounds
                val surface = nodes.singleNode("palette_surface").bounds
                val screenshot = File(artifactDirectory, "palette-${fixture.name}.png")
                val pixels = captureRenderedState(
                    activity = activity,
                    destination = screenshot,
                    expectedTheme = if (fixture.dark) "dark" else "light",
                    fixtureId = "semantic-palette-roles",
                    expectedSceneId = "palette-${fixture.name}",
                    targetTag = "palette_canvas",
                    identityTags = listOf("palette_canvas", "palette_surface", "palette_surface_probe"),
                ) { bitmap, windowOrigin, _ ->
                    val canvasX = windowOrigin[0] + canvas.left.toInt() + 2
                    val canvasY = windowOrigin[1] + canvas.center.y.toInt()
                    val surfaceX = windowOrigin[0] + surface.right.toInt() - 3
                    val surfaceY = windowOrigin[1] + surface.center.y.toInt()
                    mapOf(
                        "canvas" to PixelProbe(canvasX, canvasY, bitmap.getPixel(canvasX, canvasY)),
                        "surface" to PixelProbe(surfaceX, surfaceY, bitmap.getPixel(surfaceX, surfaceY)),
                    )
                }
                val canvasProbe = pixels.getValue("canvas")
                val surfaceProbe = pixels.getValue("surface")
                val canvasPixel = canvasProbe.color
                val surfacePixel = surfaceProbe.color
                paletteMeasurements += listOf(
                    fixture.name,
                    Integer.toHexString(canvasPixel),
                    Integer.toHexString(surfacePixel),
                    canvas.toCsv(),
                    surface.toCsv(),
                    "${canvasProbe.x};${canvasProbe.y}",
                    "${surfaceProbe.x};${surfaceProbe.y}",
                ).joinToString(",")
                assertEquals("${fixture.name} canvas sample", fixture.canvasColor, canvasPixel)
                assertEquals("${fixture.name} surface sample", fixture.surfaceColor, surfacePixel)
            }
        } finally {
            preferences.themeDarkAmoled.set(previousAmoled)
            preferences.appTheme.set(previousTheme)
        }
        val paletteHeader = listOf(
            "theme",
            "canvas-pixel",
            "surface-pixel",
            "canvas-bounds",
            "surface-bounds",
            "canvas-window-point",
            "surface-window-point",
        ).joinToString(",")
        writeMeasurements(
            "palette-measurements.csv",
            listOf(paletteHeader) + paletteMeasurements,
        )
    }

    @Test
    fun visualPresetMigrationPersistsWithAndroidPreferenceStore() {
        val context = instrumentation.targetContext
        val storage = context.getSharedPreferences("visual-preset-migration-${UUID.randomUUID()}", 0)
        try {
            val preferences = UiPreferences(AndroidPreferenceStore(storage))
            preferences.themeDarkAmoled.set(true)
            preferences.workCardCornerRadius.set(16)
            val retired = AppTheme.entries.filter { it.titleRes == null }.map { it.name } + "INVALID"
            retired.forEach { value ->
                assertTrue(storage.edit().putString("pref_app_theme", value).commit())
                assertEquals(AppTheme.DEFAULT, preferences.appTheme.get())
            }
            preferences.appTheme.set(AppTheme.PROGRESSIVE_BLUR)
            assertEquals("PROGRESSIVE_BLUR", storage.getString("pref_app_theme", null))
            val reopened = UiPreferences(AndroidPreferenceStore(storage))
            assertEquals(AppTheme.PROGRESSIVE_BLUR, reopened.appTheme.get())
            assertTrue(reopened.themeDarkAmoled.get())
            assertEquals(16, reopened.workCardCornerRadius.get())
            reopened.appTheme.set(AppTheme.MONET)
            assertEquals("DEFAULT", storage.getString("pref_app_theme", null))
            assertEquals(AppTheme.DEFAULT, preferences.appTheme.get())
        } finally {
            storage.edit().clear().commit()
        }
    }

    @Test
    fun progressiveBlurAmoledCompositesTheSameMaterialOverDistinctBackdrops() = withHost { activity ->
        verifyProgressiveMaterialComposition(activity, amoled = true)
    }

    @Test
    fun progressiveBlurConventionalDarkCompositesTheSameMaterialOverDistinctBackdrops() = withHost { activity ->
        verifyProgressiveMaterialComposition(activity, amoled = false)
    }

    @Test
    fun progressiveBlurLightCompositesTheSameMaterialOverDistinctBackdrops() = withHost { activity ->
        verifyProgressiveMaterialComposition(activity, amoled = false, dark = false)
    }

    private fun verifyProgressiveMaterialComposition(
        activity: DefaultSkinValidationActivity,
        amoled: Boolean,
        dark: Boolean = true,
    ) {
        val observedPalette = AtomicReference<List<Int>>(emptyList())
        val navigation = AmbientNavigationState()
        val artwork = navigation.contextStore("progressive-material").stateFor("screen")
        check(artwork.reserve("fixture-artwork"))
        artwork.complete("fixture-artwork", listOf(Color(0xFF8C2222), Color(0xFFAA70D0)))
        val warm = if (dark) Color(0xFF401B19) else Color(0xFFF1D8D2)
        val cool = if (dark) Color(0xFF192438) else Color(0xFFD2DEF1)
        val sceneId = when {
            amoled -> "progressive-amoled-material"
            dark -> "progressive-dark-material"
            else -> "progressive-light-material"
        }

        instrumentation.runOnMainSync {
            activity.setValidationContent(sceneId = sceneId, dark = dark) {
                TachiyomiTheme(appTheme = AppTheme.PROGRESSIVE_BLUR, amoled = amoled) {
                    AmbientTabScope(navigation, "progressive-material") {
                        AmbientArtworkScope("screen") {
                            val colors = defaultSkinColors()
                            val material = MaterialTheme.colorScheme
                            SideEffect {
                                observedPalette.set(
                                    listOf(
                                        colors.surface.compositeOver(warm).toArgb(),
                                        colors.surface.compositeOver(cool).toArgb(),
                                        colors.canvas.toArgb(),
                                        colors.surface.toArgb(),
                                        colors.surface.compositeOver(colors.canvas).toArgb(),
                                        material.surfaceContainerLow.toArgb(),
                                    ),
                                )
                            }
                            SettingsCanvas(modifier = Modifier.testTag("progressive_canvas")) {
                                Column(Modifier.fillMaxSize()) {
                                    Box(
                                        Modifier.weight(1f).fillMaxWidth().testTag("progressive_top"),
                                    )
                                    Box(Modifier.fillMaxWidth().height(72.dp).background(warm)) {
                                        DefaultSkinListSurface(Modifier.fillMaxSize().testTag("progressive_warm")) {
                                            Box(Modifier.fillMaxSize())
                                        }
                                    }
                                    Box(Modifier.fillMaxWidth().height(72.dp).background(cool)) {
                                        DefaultSkinListSurface(Modifier.fillMaxSize().testTag("progressive_cool")) {
                                            Box(Modifier.fillMaxSize())
                                        }
                                    }
                                    Box(
                                        Modifier.weight(1f).fillMaxWidth().testTag("progressive_bottom"),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        val tags = listOf(
            "progressive_canvas",
            "progressive_top",
            "progressive_warm",
            "progressive_cool",
            "progressive_bottom",
        )
        val nodes = awaitSemantics(activity) { observed ->
            tags.all { tag -> observed.any { it.tag == tag } } && observedPalette.get().size == 6
        }
        SystemClock.sleep(450)
        instrumentation.waitForIdleSync()

        val pixels = captureRenderedState(
            activity = activity,
            destination = File(artifactDirectory(), "$sceneId.png"),
            expectedTheme = if (dark) "dark" else "light",
            fixtureId = sceneId,
            expectedSceneId = sceneId,
            targetTag = "progressive_canvas",
            identityTags = tags,
        ) { bitmap, origin, _ ->
            fun sample(tag: String, y: Float): PixelProbe {
                val bounds = nodes.singleNode(tag).bounds
                val x = (origin[0] + bounds.center.x).toInt()
                val py = (origin[1] + bounds.top + bounds.height * y).toInt()
                return PixelProbe(x, py, bitmap.getPixel(x, py))
            }
            mapOf(
                "warm" to sample("progressive_warm", 0.5f),
                "cool" to sample("progressive_cool", 0.5f),
                "top" to sample("progressive_top", 0.1f),
                "bottom" to sample("progressive_bottom", 0.98f),
            )
        }
        fun distance(first: Int, second: Int): Int =
            kotlin.math.abs(AndroidColor.red(first) - AndroidColor.red(second)) +
                kotlin.math.abs(AndroidColor.green(first) - AndroidColor.green(second)) +
                kotlin.math.abs(AndroidColor.blue(first) - AndroidColor.blue(second))

        val expected = observedPalette.get()
        val warmPixel = pixels.getValue("warm").color
        val coolPixel = pixels.getValue("cool").color
        assertTrue(
            "Warm backdrop must remain visible through the shared material",
            distance(warmPixel, expected[0]) <= 8,
        )
        assertTrue(
            "Cool backdrop must remain visible through the shared material",
            distance(coolPixel, expected[1]) <= 8,
        )
        assertTrue("Identical material must reveal distinct backdrops", distance(warmPixel, coolPixel) > 20)
        assertTrue("Material pigment must be translucent", AndroidColor.alpha(expected[3]) in 1..254)
        assertEquals(expected[4], expected[5])
        assertTrue(
            "Artwork atmosphere must remain visible near the top",
            distance(pixels.getValue("top").color, expected[2]) > 4,
        )
        assertTrue(
            "Atmosphere must converge to the neutral base",
            distance(pixels.getValue("bottom").color, expected[2]) <= 4,
        )
        if (amoled) assertEquals(Color.Black.toArgb(), expected[2])
    }

    @Test
    fun progressiveArtworkMaskRevealsBackdropWithoutFadingForeground() = withHost { activity ->
        val sceneId = "progressive-artwork-mask"
        val backdrop = Color(0xFF18273D)
        instrumentation.runOnMainSync {
            activity.setValidationContent(sceneId = sceneId, dark = true) {
                Box(Modifier.fillMaxSize().background(backdrop).testTag("mask_canvas")) {
                    Box(
                        Modifier.fillMaxSize()
                            .progressiveArtworkMask(enabled = true, amoled = false)
                            .background(Color.Red)
                            .testTag("mask_art"),
                    )
                    Box(
                        Modifier.align(Alignment.BottomCenter).padding(bottom = 12.dp)
                            .size(24.dp).background(Color.White).testTag("mask_foreground"),
                    )
                }
            }
        }
        val tags = listOf("mask_canvas", "mask_art", "mask_foreground")
        val nodes = awaitSemantics(activity) { observed ->
            tags.all { tag -> observed.any { it.tag == tag } }
        }
        val pixels = captureRenderedState(
            activity = activity,
            destination = File(artifactDirectory(), "$sceneId.png"),
            expectedTheme = "dark",
            fixtureId = sceneId,
            expectedSceneId = sceneId,
            targetTag = "mask_canvas",
            identityTags = tags,
        ) { bitmap, origin, _ ->
            fun sample(tag: String, x: Float, y: Float): PixelProbe {
                val bounds = nodes.singleNode(tag).bounds
                val px = (origin[0] + bounds.left + bounds.width * x).toInt()
                val py = (origin[1] + bounds.top + bounds.height * y).toInt()
                return PixelProbe(px, py, bitmap.getPixel(px, py))
            }
            mapOf(
                "art-top" to sample("mask_art", 0.25f, 0.10f),
                "art-bottom" to sample("mask_art", 0.25f, 0.97f),
                "foreground" to sample("mask_foreground", 0.5f, 0.5f),
            )
        }
        assertEquals(Color.Red.toArgb(), pixels.getValue("art-top").color)
        assertEquals(backdrop.toArgb(), pixels.getValue("art-bottom").color)
        assertEquals(Color.White.toArgb(), pixels.getValue("foreground").color)
    }

    @Test
    fun productionRootSharesAtmosphereBetweenContentAndNavigation() = withHost { activity ->
        val sceneId = "progressive-root-composition"
        val childHosted = AtomicReference(false)
        val baseCanvas = AtomicInteger(0)
        val reservedInset = AtomicInteger(0)
        val phase = mutableIntStateOf(0)
        val settledPhase = AtomicInteger(0)

        fun Modifier.stripes(color: Color): Modifier = drawBehind {
            val stripe = 4.dp.toPx()
            var left = 0f
            var index = 0
            while (left < size.width) {
                drawRect(
                    color = if (index % 2 == 0) color else Color.Black,
                    topLeft = Offset(left, 0f),
                    size = Size(minOf(stripe, size.width - left), size.height),
                )
                left += stripe
                index++
            }
        }

        instrumentation.runOnMainSync {
            activity.setValidationContent(sceneId = sceneId, dark = true) {
                TachiyomiTheme(appTheme = AppTheme.PROGRESSIVE_BLUR, amoled = false) {
                    CompositionLocalProvider(
                        LocalAmbientPalette provides AmbientPalette(Color(0xFFC02020), Color(0xFF7040A0)),
                    ) {
                        val colors = defaultSkinColors()
                        SideEffect { baseCanvas.set(colors.canvas.toArgb()) }
                        Box(Modifier.fillMaxSize().testTag("shared_root")) {
                            TsuzukiRootNavigationScaffold(
                                navigationSuiteType = NavigationSuiteType.NavigationBar,
                                state = rememberNavigationSuiteScaffoldState(),
                                navigationItems = { itemModifier ->
                                    Box(itemModifier.height(36.dp).testTag("shared_nav"))
                                },
                            ) {
                                val hosted = defaultSkinColors().atmosphereHosted
                                val inset = LocalProgressiveNavigationInset.current
                                SideEffect {
                                    childHosted.set(hosted)
                                    reservedInset.set(inset.value.toInt())
                                }
                                SettingsCanvas {
                                    BoxWithConstraints(Modifier.fillMaxSize().testTag("shared_content")) {
                                        val viewport = maxHeight
                                        val scroll = rememberScrollState()
                                        LaunchedEffect(phase.intValue, scroll.maxValue) {
                                            if (scroll.maxValue in 1 until Int.MAX_VALUE) {
                                                when (phase.intValue) {
                                                    1 -> scroll.scrollTo(scroll.maxValue / 2)
                                                    2 -> scroll.scrollTo(scroll.maxValue)
                                                }
                                                settledPhase.set(phase.intValue)
                                            }
                                        }
                                        Column(
                                            Modifier.fillMaxSize().verticalScroll(scroll).padding(bottom = inset),
                                        ) {
                                            Box(Modifier.fillMaxWidth().height(viewport / 2))
                                            Box(
                                                Modifier.fillMaxWidth().height(viewport / 2)
                                                    .stripes(Color(0xFFFF2020)),
                                            )
                                            Box(
                                                Modifier.fillMaxWidth().height(viewport)
                                                    .stripes(Color(0xFF2020FF)),
                                            )
                                            Box(Modifier.fillMaxWidth().height(24.dp).testTag("shared_last"))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        val tags = listOf(
            "shared_root",
            "shared_content",
            "shared_nav",
            "progressive_navigation_field",
            "progressive_navigation_surface",
        )
        fun capture(suffix: String): Map<String, PixelProbe> {
            val nodes = awaitSemantics(activity) { observed ->
                tags.all { tag -> observed.any { it.tag == tag } } &&
                    childHosted.get() && reservedInset.get() > 0 &&
                    settledPhase.get() == phase.intValue
            }
            instrumentation.waitForIdleSync()
            SystemClock.sleep(450)
            return captureRenderedState(
                activity = activity,
                destination = File(artifactDirectory(), "$sceneId$suffix.png"),
                expectedTheme = "dark",
                fixtureId = sceneId,
                expectedSceneId = sceneId,
                targetTag = "shared_root",
                identityTags = tags,
            ) { bitmap, origin, _ ->
                val nav = nodes.singleNode("shared_nav").bounds
                val content = nodes.singleNode("shared_content").bounds
                val field = nodes.singleNode("progressive_navigation_field").bounds
                val navSurface = nodes.singleNode("progressive_navigation_surface").bounds
                assertTrue(
                    "Transition field must continue beneath the rounded navigation surface",
                    field.top < navSurface.top && field.bottom >= navSurface.bottom - 1f,
                )
                assertTrue("Effect must start above the navigation surface", field.top < navSurface.top)
                assertTrue(
                    "Floating dock must have side margins",
                    navSurface.left > field.left && navSurface.right < field.right,
                )
                assertTrue("Floating dock must have a bottom margin", navSurface.bottom < field.bottom)
                assertTrue(
                    "Transition must stay near the navigation instead of obscuring the list",
                    navSurface.top - field.top <= nav.height * 1.25f,
                )
                fun sample(x: Float, y: Float): PixelProbe {
                    val px = (origin[0] + x).toInt()
                    val py = (origin[1] + y).toInt()
                    return PixelProbe(px, py, bitmap.getPixel(px, py))
                }
                buildMap {
                    put(
                        "atmosphere",
                        sample(content.left + content.width * 0.18f, content.top + content.height * 0.08f),
                    )
                    for ((side, edgeX) in listOf("left" to navSurface.left + 2f, "right" to navSurface.right - 3f)) {
                        put("corner-$side-above", sample(edgeX, navSurface.top - 2f))
                        put("corner-$side-below", sample(edgeX, navSurface.top + 2f))
                    }
                    for (index in 0 until 48) {
                        val x = nav.center.x + index - 24
                        put("nav-$index", sample(x, nav.center.y))
                        put("source-$index", sample(x, content.top + content.height * 0.78f))
                        put("fade-start-$index", sample(x, field.top + 1f))
                        put("fade-end-$index", sample(x, navSurface.top - 2f))
                    }
                }
            }
        }

        val initial = capture("")
        instrumentation.runOnMainSync { phase.intValue = 1 }
        val scrolled = capture("-scrolled")
        fun red(probe: PixelProbe): Int = AndroidColor.red(probe.color)
        fun blue(probe: PixelProbe): Int = AndroidColor.blue(probe.color)
        val initialNav = (0 until 48).map { initial.getValue("nav-$it") }
        val scrolledNav = (0 until 48).map { scrolled.getValue("nav-$it") }
        val initialSource = (0 until 48).map { initial.getValue("source-$it") }
        assertTrue(
            "Content must reveal the root atmosphere rather than repainting a solid canvas",
            initial.getValue("atmosphere").color != baseCanvas.get(),
        )
        assertTrue(
            "Red source must be visible through the navigation material",
            initialNav.map(::red).average() > initialNav.map(::blue).average() + 6,
        )
        assertTrue(
            "Scrolling the real content must change the sampled navigation hue",
            scrolledNav.map(::blue).average() > scrolledNav.map(::red).average() + 6,
        )
        val sourceRange = initialSource.maxOf(::red) - initialSource.minOf(::red)
        val navRange = initialNav.maxOf(::red) - initialNav.minOf(::red)
        assertTrue("Fixture must contain high-frequency source detail", sourceRange > 150)
        val fadeStart = (0 until 48).map { initial.getValue("fade-start-$it") }
        val fadeEnd = (0 until 48).map { initial.getValue("fade-end-$it") }
        val fadeStartRange = fadeStart.maxOf(::red) - fadeStart.minOf(::red)
        val fadeEndRange = fadeEnd.maxOf(::red) - fadeEnd.minOf(::red)
        assertTrue("Upper edge of the field must preserve sharp artwork", fadeStartRange > sourceRange * 0.7f)
        assertTrue("Artwork should soften before reaching navigation", fadeEndRange < fadeStartRange * 0.6f)
        assertTrue("The navigation backdrop must soften content", navRange < sourceRange * 0.9f)
        for (pixels in listOf(initial, scrolled)) {
            for (side in listOf("left", "right")) {
                val above = pixels.getValue("corner-$side-above").color
                val below = pixels.getValue("corner-$side-below").color
                val difference = maxOf(
                    kotlin.math.abs(AndroidColor.red(above) - AndroidColor.red(below)),
                    kotlin.math.abs(AndroidColor.green(above) - AndroidColor.green(below)),
                    kotlin.math.abs(AndroidColor.blue(above) - AndroidColor.blue(below)),
                )
                assertTrue("The $side rounded corner must not interrupt the continuous backdrop", difference <= 32)
            }
        }

        instrumentation.runOnMainSync { phase.intValue = 2 }
        val finalNodes = awaitSemantics(activity) { observed ->
            settledPhase.get() == 2 && observed.any { it.tag == "shared_last" && it.bounds.height > 0f }
        }
        assertTrue(
            "The final item must be scrollable completely above navigation",
            finalNodes.singleNode("shared_last").bounds.bottom <= finalNodes.singleNode("shared_nav").bounds.top,
        )
    }

    @Test
    fun productionDetailsHeroRevealsBackdropAtItsLowerEdge() = withHost { activity ->
        val sceneId = "progressive-production-hero"
        val backdrop = Color(0xFF18273D)
        val artwork = createFixture(
            activity.cacheDir,
            ArtworkFixture("progressive-hero", 300, 450, whitespace = false, darkArtwork = false),
        ).toURI().toString()
        val loaded = CountDownLatch(1)
        val state = CanonicalTitleScreenState.Loaded(
            title = CanonicalTitle(
                id = "progressive-hero-fixture",
                displayTitle = "Fixture Hero",
                identityState = CanonicalIdentityState.SOURCE_ONLY,
                createdAt = 0,
                updatedAt = 0,
            ),
            libraryEntry = null,
            chapters = emptyList(),
            coverUrl = artwork,
            startDate = "1997",
            editorialFormat = "Manga",
            editorialStatus = "Ongoing",
        )
        instrumentation.runOnMainSync {
            activity.setValidationContent(sceneId = sceneId, dark = true) {
                TachiyomiTheme(appTheme = AppTheme.PROGRESSIVE_BLUR, amoled = false) {
                    Column(
                        Modifier.fillMaxSize().background(backdrop).verticalScroll(rememberScrollState())
                            .testTag("progressive_hero_host"),
                    ) {
                        CanonicalDetailsHero(
                            state = state,
                            background = defaultSkinColors().canvas,
                            onReadTitle = {},
                            onAddToLibrary = {},
                            onRemoveFromLibrary = {},
                            onRefresh = {},
                            onArtworkLoadEvent = { event ->
                                if (event is MangaCoverLoadEvent.Succeeded) loaded.countDown()
                            },
                        )
                    }
                }
            }
        }
        assertTrue("Production Hero must load its local artwork fixture", loaded.await(10, TimeUnit.SECONDS))
        instrumentation.waitForIdleSync()
        val tags = listOf(
            "progressive_hero_host",
            "canonical_details_hero_content",
            "canonical_details_hero_visual",
            "canonical_details_hero_title",
        )
        val nodes = awaitSemantics(activity) { observed -> tags.all { tag -> observed.any { it.tag == tag } } }
        val frame = nodes.singleNode("canonical_details_hero_visual").layoutBounds
        val pixels = captureRenderedState(
            activity = activity,
            destination = File(artifactDirectory(), "$sceneId.png"),
            expectedTheme = "dark",
            fixtureId = sceneId,
            expectedSceneId = sceneId,
            targetTag = "progressive_hero_host",
            identityTags = tags,
        ) { bitmap, origin, _ ->
            fun sample(x: Float, y: Float): PixelProbe {
                val px = (origin[0] + frame.left + frame.width * x).toInt()
                val py = (origin[1] + frame.top + frame.height * y).toInt()
                return PixelProbe(px, py, bitmap.getPixel(px, py))
            }
            mapOf(
                "artwork" to sample(0.5f, 0.12f),
                "lower-edge" to sample(0.015f, 0.97f),
            )
        }
        assertTrue("Upper Hero must still paint artwork", pixels.getValue("artwork").color != backdrop.toArgb())
        assertEquals(
            "Lower Hero must reveal the actual backdrop, not a solid fade",
            backdrop.toArgb(),
            pixels.getValue("lower-edge").color,
        )
    }

    @Test
    fun appearanceExposesThemeModeAndGlobalCatalogControls() = withHost { activity ->
        val artifactDirectory = artifactDirectory()
        val preferences = activity.appGraph.uiPreferences
        val previousThemeMode = preferences.themeMode.get()
        val previousAmoled = preferences.themeDarkAmoled.get()
        val previousRadius = preferences.workCardCornerRadius.get()
        val modeLabels = mapOf(
            ThemeMode.SYSTEM to activity.stringResource(MR.strings.theme_system),
            ThemeMode.LIGHT to activity.stringResource(MR.strings.theme_light),
            ThemeMode.DARK to activity.stringResource(MR.strings.theme_dark),
        )
        val themeModeTitle = activity.stringResource(MR.strings.tsuzuki_theme_mode_title)
        val radiusLabel = activity.stringResource(MR.strings.tsuzuki_appearance_card_radius)
        val appearanceMeasurements = mutableListOf<String>()
        try {
            preferences.workCardCornerRadius.set(12)
            preferences.themeDarkAmoled.set(true)
            instrumentation.runOnMainSync {
                activity.setValidationContent(sceneId = "appearance-theme-mode-system") {
                    Navigator(screen = SettingsAppearanceScreen, onBackPressed = null) { _ ->
                        SettingsAppearanceScreen.Content()
                    }
                }
            }
            ThemeMode.entries.forEachIndexed { index, mode ->
                instrumentation.runOnMainSync {
                    preferences.themeMode.set(mode)
                    activity.markValidationScene("appearance-theme-mode-${mode.name.lowercase()}")
                }
                val modeNodes = awaitSemantics(activity) { snapshot ->
                    snapshot.any { it.tag == "appearance_theme_mode" } &&
                        snapshot.any {
                            it.role == Role.RadioButton && snapshot.textWithin(it).contains(modeLabels.getValue(mode))
                        }
                }
                val modeTag = modeNodes.singleNode("appearance_theme_mode")
                val modeTitle = modeNodes.single { themeModeTitle in it.text }
                assertRectContains(modeTag.layoutBounds, modeTitle.layoutBounds)
                val modeOptions = modeNodes.filter {
                    it.role == Role.RadioButton &&
                        modeNodes.textWithin(it).any { text -> text in modeLabels.values }
                }
                assertEquals("Theme Mode exposes three segmented options", 3, modeOptions.size)
                assertEquals("Exactly one Theme Mode is selected", 1, modeOptions.count { it.selected == true })
                assertTrue("Theme Mode options remain selectable", modeOptions.all { it.hasClickAction })
                val selectedOption = modeOptions.single { it.selected == true }
                assertTrue(
                    "Selected option reflects the displayed Theme Mode",
                    modeNodes.textWithin(selectedOption).contains(modeLabels.getValue(mode)),
                )
                assertRectContains(modeTag.layoutBounds, selectedOption.layoutBounds)

                val amoledTag = modeNodes.singleNode("appearance_amoled")
                val amoled = modeNodes.singleOrNull {
                    it.tag == "appearance_amoled" && it.role == Role.Switch
                } ?: modeNodes.single {
                    it.role == Role.Switch && rectsOverlap(it.layoutBounds, amoledTag.layoutBounds)
                }
                assertEquals(Role.Switch, amoled.role)
                assertEquals(
                    "AMOLED's stored value survives disabled state",
                    ToggleableState.On,
                    amoled.toggleableState,
                )
                assertEquals("AMOLED is disabled only for Light mode", mode != ThemeMode.LIGHT, amoled.enabled)

                val modeName = mode.name.lowercase()
                captureRenderedState(
                    activity = activity,
                    destination = File(artifactDirectory, "appearance-mode-$modeName.png"),
                    expectedTheme = "light",
                    fixtureId = "theme-mode-$modeName",
                    expectedSceneId = "appearance-theme-mode-$modeName",
                    targetTag = "appearance_theme_mode",
                    identityTags = listOf("appearance_theme_mode"),
                    requiredSemanticText = modeLabels.getValue(mode),
                )

                val nextMode = ThemeMode.entries[(index + 1) % ThemeMode.entries.size]
                val nextOption = modeOptions.single {
                    modeNodes.textWithin(it).contains(modeLabels.getValue(nextMode))
                }
                val location = screenLocation(activity)
                assertTrue(
                    "Segmented Theme Mode option accepts selection",
                    UiDevice.getInstance(instrumentation).click(
                        location[0] + nextOption.bounds.center.x.toInt(),
                        location[1] + nextOption.bounds.center.y.toInt(),
                    ),
                )
                awaitSemantics(activity) { snapshot ->
                    snapshot.any { it.tag == "appearance_theme_mode" } &&
                        snapshot.any {
                            it.role == Role.RadioButton &&
                                it.selected == true &&
                                snapshot.textWithin(it).contains(modeLabels.getValue(nextMode))
                        }
                }
                assertEquals("Selecting a segment persists its Theme Mode", nextMode, preferences.themeMode.get())
            }

            listOf(false, true).forEach { dark ->
                val sceneId = "appearance-catalog-${if (dark) "dark" else "light"}"
                instrumentation.runOnMainSync {
                    preferences.workCardCornerRadius.set(12)
                    activity.setValidationContent(sceneId = sceneId, dark = dark) {
                        Navigator(screen = SettingsAppearanceScreen, onBackPressed = null) { _ ->
                            SettingsAppearanceScreen.Content()
                        }
                    }
                }
                val nodes = awaitSemantics(activity) { snapshot ->
                    snapshot.any { it.tag == "appearance_theme_mode" } &&
                        snapshot.any { it.tag == "appearance_amoled" } &&
                        snapshot.any { it.tag == "appearance_custom_titles" }
                }
                val themeModeTag = nodes.singleNode("appearance_theme_mode")
                val themeModeOptions = nodes.filter {
                    it.role == Role.RadioButton &&
                        nodes.textWithin(it).any { text -> text in modeLabels.values }
                }
                assertEquals("Theme Mode keeps all three segments", 3, themeModeOptions.size)
                assertEquals(
                    "Exactly one Theme Mode segment is selected",
                    1,
                    themeModeOptions.count { it.selected == true },
                )
                assertTrue("Theme Mode remains independently selectable", themeModeOptions.all { it.hasClickAction })
                themeModeOptions.forEach { option ->
                    assertRectContains(themeModeTag.layoutBounds, option.layoutBounds)
                }

                val customTitlesTag = nodes.singleNode("appearance_custom_titles")
                val customTitlesSwitch = nodes.singleOrNull {
                    it.tag == "appearance_custom_titles" && it.role == Role.Switch
                } ?: nodes.single {
                    it.role == Role.Switch && rectsOverlap(it.layoutBounds, customTitlesTag.layoutBounds)
                }
                assertTrue("Custom titles remain a real preference switch", customTitlesSwitch.hasClickAction)

                assertTrue(
                    "Landscape mode belongs to each collection",
                    nodes.none { it.tag == "appearance_catalog_landscape_mode" },
                )
                assertTrue(
                    "Theme Mode and Catalog controls remain separate",
                    !rectsOverlap(themeModeTag.layoutBounds, customTitlesTag.layoutBounds),
                )

                val location = screenLocation(activity)
                val centerX = location[0] + activity.composeView.width / 2
                UiDevice.getInstance(instrumentation).swipe(
                    centerX,
                    location[1] + (activity.composeView.height * 0.90f).toInt(),
                    centerX,
                    location[1] + (activity.composeView.height * 0.10f).toInt(),
                    16,
                )
                val catalogNodes = awaitSemantics(activity) { snapshot ->
                    snapshot.any { it.tag == "appearance_work_card_radius" } &&
                        snapshot.any { it.tag == "appearance_work_card_radius_preview" } &&
                        snapshot.any { radiusLabel in it.text } &&
                        listOf(0, 4, 8, 12, 16).all { radius ->
                            snapshot.any { it.tag == "appearance_work_card_radius_$radius" }
                        }
                }
                assertTrue(
                    "Global landscape control must be absent",
                    catalogNodes.none { it.tag == "appearance_catalog_landscape_mode" },
                )
                val radiusNode = catalogNodes.singleNode("appearance_work_card_radius")
                val radiusPreview = catalogNodes.singleNode("appearance_work_card_radius_preview")
                val radiusOptions = listOf(0, 4, 8, 12, 16).map { radius ->
                    catalogNodes.singleNode("appearance_work_card_radius_$radius")
                }
                assertTrue(
                    "Global work-card radius control must have measured bounds",
                    radiusNode.layoutBounds.height > 0f,
                )
                assertTrue("Live preview must be measured", radiusPreview.layoutBounds.height > 0f)
                assertEquals("All five Nuvio radius presets must be exposed", 5, radiusOptions.size)
                assertTrue(
                    "Every radius preset must be selectable",
                    radiusOptions.all {
                        it.role == Role.Button &&
                            it.hasClickAction
                    },
                )
                assertEquals(
                    "Exactly one radius preset must be selected",
                    1,
                    radiusOptions.count {
                        it.selected == true
                    },
                )
                assertTrue(
                    "Default radius must match Nuvio's 12 dp preset",
                    catalogNodes.textWithin(radiusOptions.single { it.selected == true }).contains("12 dp"),
                )
                captureRenderedState(
                    activity = activity,
                    destination = File(
                        artifactDirectory,
                        "appearance-catalog-${if (dark) "dark" else "light"}.png",
                    ),
                    expectedTheme = if (dark) "dark" else "light",
                    fixtureId = "appearance-catalog",
                    expectedSceneId = sceneId,
                    targetTag = "appearance_work_card_radius",
                    identityTags = listOf(
                        "appearance_work_card_radius",
                        "appearance_work_card_radius_preview",
                        "appearance_work_card_radius_0",
                        "appearance_work_card_radius_4",
                        "appearance_work_card_radius_8",
                        "appearance_work_card_radius_12",
                        "appearance_work_card_radius_16",
                    ),
                    requiredSemanticText = radiusLabel,
                )
                val (viewportBounds, density) = appearanceViewport(activity)
                appearanceMeasurements += workCardRadiusMeasurementRows(
                    theme = if (dark) "dark" else "light",
                    nodes = catalogNodes,
                    viewportBounds = viewportBounds,
                    density = density,
                )
            }
            writeMeasurements(
                "appearance-measurements.csv",
                listOf(appearanceMeasurementHeader()) + appearanceMeasurements,
            )
        } finally {
            instrumentation.runOnMainSync {
                preferences.themeMode.set(previousThemeMode)
                preferences.themeDarkAmoled.set(previousAmoled)
                preferences.workCardCornerRadius.set(previousRadius)
            }
        }
    }

    @Test
    fun appearanceRadiusPresetsRemainAccessibleOnNarrowViewport() = withHost { activity ->
        val preferences = activity.appGraph.uiPreferences
        val previousRadius = preferences.workCardCornerRadius.get()
        val radiusLabel = activity.stringResource(MR.strings.tsuzuki_appearance_card_radius)
        try {
            preferences.workCardCornerRadius.set(12)
            instrumentation.runOnMainSync {
                activity.setValidationContent(sceneId = "appearance-catalog-narrow") {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                        Box(
                            Modifier
                                .width(320.dp)
                                .fillMaxHeight()
                                .testTag("appearance_narrow_viewport"),
                        ) {
                            Navigator(screen = SettingsAppearanceScreen, onBackPressed = null) { _ ->
                                SettingsAppearanceScreen.Content()
                            }
                        }
                    }
                }
            }
            val initialNodes = awaitSemantics(activity) { nodes ->
                nodes.any { it.tag == "appearance_narrow_viewport" } &&
                    nodes.any { it.tag == "appearance_theme_mode" }
            }
            val narrowViewport = initialNodes.singleNode("appearance_narrow_viewport")
            val (fullViewport, density) = appearanceViewport(activity)
            assertTrue(
                "Narrow test host must be 320 dp wide",
                kotlin.math.abs(narrowViewport.layoutBounds.width / density - 320f) < 1f,
            )
            val location = screenLocation(activity)
            val centerX = location[0] + narrowViewport.layoutBounds.center.x.toInt()
            UiDevice.getInstance(instrumentation).swipe(
                centerX,
                location[1] + (activity.composeView.height * 0.90f).toInt(),
                centerX,
                location[1] + (activity.composeView.height * 0.10f).toInt(),
                16,
            )
            val catalogNodes = awaitSemantics(activity) { nodes ->
                nodes.any { it.tag == "appearance_narrow_viewport" } &&
                    nodes.any { it.tag == "appearance_work_card_radius" } &&
                    nodes.any { it.tag == "appearance_work_card_radius_preview" } &&
                    nodes.any { radiusLabel in it.text } &&
                    listOf(0, 4, 8, 12, 16).all { radius ->
                        nodes.any { it.tag == "appearance_work_card_radius_$radius" }
                    }
            }
            val measuredViewport = catalogNodes.singleNode("appearance_narrow_viewport").layoutBounds
            val measurements = workCardRadiusMeasurementRows(
                theme = "narrow",
                nodes = catalogNodes,
                viewportBounds = measuredViewport,
                density = density,
            )
            captureRenderedState(
                activity = activity,
                destination = File(artifactDirectory(), "appearance-catalog-narrow.png"),
                expectedTheme = "light",
                fixtureId = "appearance-catalog-narrow",
                expectedSceneId = "appearance-catalog-narrow",
                targetTag = "appearance_work_card_radius",
                identityTags = listOf(
                    "appearance_narrow_viewport",
                    "appearance_work_card_radius",
                    "appearance_work_card_radius_preview",
                    "appearance_work_card_radius_0",
                    "appearance_work_card_radius_4",
                    "appearance_work_card_radius_8",
                    "appearance_work_card_radius_12",
                    "appearance_work_card_radius_16",
                ),
                requiredSemanticText = radiusLabel,
            )
            writeMeasurements(
                "appearance-narrow-measurements.csv",
                listOf(appearanceMeasurementHeader()) + measurements,
            )
        } finally {
            preferences.workCardCornerRadius.set(previousRadius)
        }
    }

    @Test
    fun integrationRootIsNavigationOnlyWhileDetailOwnsTheEnablementSwitch() = withHost { activity ->
        val opened = CountDownLatch(1)
        val openCount = AtomicInteger()
        val tracker = activity.appGraph.trackerManager.myAnimeList
        val previousClientId = tracker.getClientId()
        try {
            tracker.setClientId("")
            val malIncomplete = integrationItem("mal", enabled = true)
            val kitsuActive = integrationItem("kitsu", enabled = true)
            val komgaDisabled = integrationItem("komga", enabled = false)
            instrumentation.runOnMainSync {
                activity.setValidationContent(sceneId = "integrations-runtime-statuses") {
                    SettingsCanvas {
                        SettingsGroup(title = "Fixture integrations") {
                            listOf(malIncomplete, kitsuActive, komgaDisabled).forEach { item ->
                                IntegrationSettingRow(item, statusRefreshToken = 0) {
                                    openCount.incrementAndGet()
                                    opened.countDown()
                                }
                            }
                        }
                    }
                }
            }

            val rootNodes = awaitSemantics(activity) { nodes ->
                listOf("mal", "kitsu", "komga").all { id ->
                    nodes.any { it.tag == "integration_root_row_$id" } &&
                        nodes.any { it.tag == "integration_status_$id" }
                }
            }
            assertIntegrationStatus(activity, rootNodes, "mal", MR.strings.tsuzuki_integration_status_not_configured)
            assertIntegrationStatus(activity, rootNodes, "kitsu", MR.strings.tsuzuki_integration_status_active)
            assertIntegrationStatus(activity, rootNodes, "komga", MR.strings.tsuzuki_integration_status_disabled)
            assertTrue(
                "Every Integration root row is one navigation action",
                rootNodes.filter { it.tag.startsWith("integration_root_row_") }.all { node ->
                    node.hasClickAction && node.role == Role.Button
                },
            )
            assertTrue(
                "Status is informational text, not an interaction",
                rootNodes.filter { it.tag.startsWith("integration_status_") }.all { node ->
                    !node.hasClickAction && node.text.isNotEmpty()
                },
            )
            assertTrue("No enablement switch may be exposed on root", rootNodes.none { it.role == Role.Switch })
            captureRenderedState(
                activity = activity,
                destination = File(artifactDirectory(), "integrations-root.png"),
                expectedTheme = "light",
                fixtureId = "integrations-runtime-statuses",
                expectedSceneId = "integrations-runtime-statuses",
                targetTag = "integration_root_row_kitsu",
                identityTags = listOf(
                    "integration_root_row_mal",
                    "integration_status_mal",
                    "integration_root_row_kitsu",
                    "integration_status_kitsu",
                    "integration_root_row_komga",
                    "integration_status_komga",
                ),
            )
            val rootRow = rootNodes.singleNode("integration_root_row_kitsu")
            val location = screenLocation(activity)
            UiDevice.getInstance(instrumentation).click(
                location[0] + rootRow.bounds.center.x.toInt(),
                location[1] + rootRow.bounds.center.y.toInt(),
            )
            assertTrue("Tapping Integration root should open detail", opened.await(2, TimeUnit.SECONDS))
            assertEquals(1, openCount.get())

            tracker.setClientId("render-validation-client-id")
            val malConfigured = integrationItem("mal", enabled = true)
            val configuredStatusLabel =
                activity.stringResource(MR.strings.tsuzuki_integration_status_configured)
            instrumentation.runOnMainSync {
                activity.setValidationContent(sceneId = "integrations-mal-configured") {
                    SettingsCanvas {
                        SettingsGroup(title = "Configured integration") {
                            IntegrationSettingRow(malConfigured, statusRefreshToken = 1) {}
                        }
                    }
                }
            }
            val configuredNodes = awaitSemantics(activity) { nodes ->
                nodes.any { it.tag == "integration_root_row_mal" } &&
                    nodes.any {
                        it.tag == "integration_status_mal" && it.text.singleOrNull() == configuredStatusLabel
                    }
            }
            assertIntegrationStatus(activity, configuredNodes, "mal", MR.strings.tsuzuki_integration_status_configured)
            assertTrue(
                "Configured MAL remains a root navigation row",
                configuredNodes.singleNode("integration_root_row_mal").hasClickAction,
            )
            assertTrue(
                "Configured root still has no enablement switch",
                configuredNodes.none { it.role == Role.Switch },
            )
            captureRenderedState(
                activity = activity,
                destination = File(artifactDirectory(), "integrations-mal-configured.png"),
                expectedTheme = "light",
                fixtureId = "integrations-mal-configured",
                expectedSceneId = "integrations-mal-configured",
                targetTag = "integration_root_row_mal",
                identityTags = listOf("integration_root_row_mal", "integration_status_mal"),
                requiredSemanticText = configuredStatusLabel,
            )

            val changed = CountDownLatch(1)
            val changeValue = AtomicReference<Boolean>()
            instrumentation.runOnMainSync {
                activity.setValidationContent(sceneId = "integration-detail-disabled-switch") {
                    SettingsCanvas {
                        SettingsGroup {
                            IntegrationToggleRow(
                                title = "Enable fixture integration",
                                checked = false,
                                enabled = true,
                                onCheckedChange = { value ->
                                    changeValue.set(value)
                                    changed.countDown()
                                },
                                testTag = "integration_detail_enablement",
                            )
                        }
                    }
                }
            }
            val detailNodes = awaitSemantics(activity) { nodes ->
                nodes.any { it.tag == "integration_detail_enablement" } && nodes.any { it.role == Role.Switch }
            }
            captureRenderedState(
                activity = activity,
                destination = File(artifactDirectory(), "integrations-detail.png"),
                expectedTheme = "light",
                fixtureId = "integration-detail-disabled-switch",
                expectedSceneId = "integration-detail-disabled-switch",
                targetTag = "integration_detail_enablement",
                identityTags = listOf("integration_detail_enablement"),
            )
            val switchTag = detailNodes.singleNode("integration_detail_enablement")
            val switchNode = detailNodes.single { it.role == Role.Switch && rectsOverlap(it.bounds, switchTag.bounds) }
            assertTrue("Detail enablement must be a toggle action", switchNode.hasClickAction)
            val toggleLocation = screenLocation(activity)
            UiDevice.getInstance(instrumentation).click(
                toggleLocation[0] + switchNode.bounds.center.x.toInt(),
                toggleLocation[1] + switchNode.bounds.center.y.toInt(),
            )
            assertTrue("Detail toggle should invoke its callback", changed.await(2, TimeUnit.SECONDS))
            assertEquals(true, changeValue.get())
            writeMeasurements(
                "integrations-measurements.csv",
                listOf("element,role,click,bounds") + rootNodes
                    .filter { it.tag.startsWith("integration_root_row_") || it.tag.startsWith("integration_status_") }
                    .map { "${it.tag},${it.role},${it.hasClickAction},${it.bounds.toCsv()}" } +
                    "${switchNode.tag},${switchNode.role},${switchNode.hasClickAction},${switchNode.bounds.toCsv()}",
            )
        } finally {
            tracker.setClientId(previousClientId)
        }
    }

    @Test
    fun canonicalDetailsHeroUsesSharedBoundsAndFlowsLongTitle() = withHost { activity ->
        val cases = listOf(
            HeroFixture("short-dark", "Re:Zero", dark = true, artwork = "two-thirds"),
            HeroFixture(
                "long-light",
                "Re:Zero kara Hajimeru Isekai Seikatsu: Dai-1 Shou - Outo no Ichinichi-hen",
                dark = false,
                artwork = "wide",
            ),
            HeroFixture(
                "very-long-title",
                "A very long canonical title that wraps naturally across several lines without truncation " +
                    "and keeps every metadata row below the end of its own title geometry",
                dark = false,
                artwork = "tall",
            ),
            HeroFixture("missing-artwork", "No Artwork", dark = false, artwork = null),
            HeroFixture("failed-artwork", "Failed Artwork", dark = false, artwork = "failed"),
        )
        val artifactDirectory = artifactDirectory()
        val measurements = mutableListOf<String>()

        cases.forEach { fixture ->
            val data = when (fixture.artwork) {
                null -> null
                "failed" -> File(activity.cacheDir, "missing-hero-${System.nanoTime()}.png").toURI().toString()
                else -> {
                    val artwork = requireNotNull(fixture.artwork)
                    val dimensions = when (artwork) {
                        "two-thirds" -> ArtworkFixture(
                            artwork,
                            300,
                            450,
                            whitespace = false,
                            darkArtwork = fixture.dark,
                        )
                        "wide" -> ArtworkFixture(
                            artwork,
                            600,
                            200,
                            whitespace = false,
                            darkArtwork = fixture.dark,
                        )
                        else -> ArtworkFixture(
                            artwork,
                            200,
                            600,
                            whitespace = false,
                            darkArtwork = fixture.dark,
                        )
                    }
                    createFixture(activity.cacheDir, dimensions).toURI().toString()
                }
            }
            val loadEvents = Collections.synchronizedList(mutableListOf<MangaCoverLoadEvent>())
            val artworkLoad = CountDownLatch(if (data == null) 0 else 1)
            val state = CanonicalTitleScreenState.Loaded(
                title = CanonicalTitle(
                    id = "fixture-${fixture.name}",
                    displayTitle = fixture.title,
                    identityState = CanonicalIdentityState.SOURCE_ONLY,
                    createdAt = 0,
                    updatedAt = 0,
                ),
                libraryEntry = null,
                chapters = emptyList(),
                coverUrl = data,
                startDate = "1997",
                editorialFormat = "Manga",
                editorialStatus = "Ongoing",
            )
            instrumentation.runOnMainSync {
                activity.setValidationContent(sceneId = "details-${fixture.name}", dark = fixture.dark) {
                    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
                        CanonicalDetailsHero(
                            state = state,
                            background = defaultSkinColors().canvas,
                            onReadTitle = {},
                            onAddToLibrary = {},
                            onRemoveFromLibrary = {},
                            onRefresh = {},
                            onArtworkLoadEvent = { event ->
                                loadEvents += event
                                if (event is MangaCoverLoadEvent.Succeeded || event is MangaCoverLoadEvent.Failed) {
                                    artworkLoad.countDown()
                                }
                            },
                        )
                        Text(
                            "First content after Hero",
                            Modifier.padding(16.dp).then(Modifier.testTag("hero_first_post_content")),
                        )
                    }
                }
            }
            instrumentation.waitForIdleSync()
            if (data != null) {
                assertTrue("Hero artwork did not complete for ${fixture.name}", artworkLoad.await(10, TimeUnit.SECONDS))
            }
            if (fixture.artwork == "failed") {
                assertTrue(loadEvents.any { it is MangaCoverLoadEvent.Failed && !it.willFallback })
            } else if (data != null) {
                assertTrue(loadEvents.any { it is MangaCoverLoadEvent.Succeeded })
            }
            fun hasTitleText(snapshot: List<NodeSnapshot>): Boolean {
                val titleNode = snapshot.singleOrNull { it.tag == "canonical_details_hero_title" } ?: return false
                return fixture.title in titleNode.text || fixture.title in snapshot.textWithin(titleNode)
            }
            var nodes = awaitSemantics(activity) { snapshot ->
                hasTitleText(snapshot) &&
                    (
                        fixture.artwork == null || fixture.artwork == "failed" ||
                            snapshot.any { it.tag == "canonical_details_hero_frame" }
                        )
            }
            if (fixture.artwork == "failed") {
                nodes = awaitSemantics(activity) { snapshot ->
                    hasTitleText(snapshot) && snapshot.none { it.tag == "canonical_details_hero_frame" }
                }
            }
            val accessibleTitle = semanticsNodes(activity, mergingEnabled = true)
                .singleOrNull { it.tag == "canonical_details_hero_title" }
            assertNotNull(
                "Hero title must expose its text in merged accessible semantics for ${fixture.name}",
                accessibleTitle,
            )
            val accessibleText = requireNotNull(accessibleTitle).text
            assertTrue(
                "Hero title must expose its current text to accessibility for ${fixture.name}. " +
                    "Expected '${fixture.title}', got '$accessibleText'",
                fixture.title in accessibleText,
            )
            val hero = nodes.singleNode("canonical_details_hero_content")
            val title = nodes.singleNode("canonical_details_hero_title")
            val metadata = nodes.singleNode("canonical_details_editorial_metadata")
            val nextContent = nodes.singleNode("hero_first_post_content")
            assertVerticalFlow(title.layoutBounds, metadata.layoutBounds, "metadata for ${fixture.name}")
            assertVerticalFlow(metadata.layoutBounds, nextContent.layoutBounds, "post-Hero content for ${fixture.name}")
            assertTrue(
                "post-Hero content overlaps Hero for ${fixture.name}",
                nextContent.layoutBounds.top >= hero.layoutBounds.bottom - 1f,
            )

            val frame = nodes.singleNodeOrNull("canonical_details_hero_frame")
            val artwork = nodes.singleNodeOrNull("canonical_details_hero_artwork")
            val fade = nodes.singleNodeOrNull("canonical_details_hero_fade")
            if (fixture.artwork == null || fixture.artwork == "failed") {
                assertTrue("Absent/failed artwork must collapse the frame", frame == null)
            } else {
                assertNotNull("Loaded artwork frame missing for ${fixture.name}", frame)
                assertNotNull("Artwork layer missing for ${fixture.name}", artwork)
                assertNotNull("Fade layer missing for ${fixture.name}", fade)
                assertRectApproximately(requireNotNull(frame).layoutBounds, requireNotNull(artwork).layoutBounds)
                assertRectApproximately(requireNotNull(frame).layoutBounds, requireNotNull(fade).layoutBounds)
                assertTrue(
                    "Decorative Hero image must not expose duplicate semantics",
                    artwork?.contentDescription.isNullOrEmpty(),
                )
            }

            val screenshot = File(artifactDirectory, "details-${fixture.name}.png")
            val probes = captureRenderedState(
                activity = activity,
                destination = screenshot,
                expectedTheme = if (fixture.dark) "dark" else "light",
                fixtureId = fixture.name,
                expectedSceneId = "details-${fixture.name}",
                targetTag = "canonical_details_hero_content",
                identityTags = listOf(
                    "canonical_details_hero_content",
                    "canonical_details_hero_title",
                    "canonical_details_editorial_metadata",
                ),
                requiredSemanticText = fixture.title,
            ) { bitmap, windowOrigin, _ ->
                if (frame != null && (fixture.name == "short-dark" || fixture.name == "long-light")) {
                    val sampleX = windowOrigin[0] + (frame.layoutBounds.left + frame.layoutBounds.width / 2f).toInt()
                    val sampleY = windowOrigin[1] + (frame.layoutBounds.top + frame.layoutBounds.height * 0.12f).toInt()
                    mapOf("painted-artwork" to PixelProbe(sampleX, sampleY, bitmap.getPixel(sampleX, sampleY)))
                } else {
                    emptyMap()
                }
            }
            probes["painted-artwork"]?.let { probe ->
                if (fixture.name == "short-dark") {
                    assertTrue(
                        "Dark Hero fixture must paint dark artwork, actual=${Integer.toHexString(probe.color)}",
                        AndroidColor.red(probe.color) in 20..100 && AndroidColor.green(probe.color) in 20..100,
                    )
                } else {
                    assertTrue(
                        "Light Hero fixture must paint light artwork, actual=${Integer.toHexString(probe.color)}",
                        AndroidColor.red(probe.color) > 180 &&
                            AndroidColor.green(probe.color) in 140..235 &&
                            AndroidColor.blue(probe.color) > 150,
                    )
                }
                measurements += "${fixture.name}-painted-artwork,${Integer.toHexString(probe.color)}"
            }
            measurements += listOf(
                fixture.name,
                hero.layoutBounds.toCsv(),
                title.layoutBounds.toCsv(),
                metadata.layoutBounds.toCsv(),
                nextContent.layoutBounds.toCsv(),
            ).joinToString(",")
        }

        File(artifactDirectory, "details-measurements.csv").writeText(
            "fixture,hero,title,metadata,next\n${measurements.joinToString("\n")}\n",
        )
    }

    private fun withHost(block: (DefaultSkinValidationActivity) -> Unit) {
        val context = instrumentation.targetContext
        val intent = Intent(context, DefaultSkinValidationActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val activity = instrumentation.startActivitySync(intent) as DefaultSkinValidationActivity
        try {
            block(activity)
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }

    private fun semanticsNodes(
        activity: DefaultSkinValidationActivity,
        mergingEnabled: Boolean = false,
    ): List<NodeSnapshot> {
        var result = emptyList<NodeSnapshot>()
        instrumentation.runOnMainSync {
            if (
                !activity.composeView.isAttachedToWindow ||
                !activity.composeView.isLaidOut ||
                !activity.composeView.hasWindowFocus()
            ) {
                return@runOnMainSync
            }
            val root = activity.findViewRootForTest()
            root.measureAndLayoutForTest()
            result = root.semanticsOwner.getAllSemanticsNodes(mergingEnabled = mergingEnabled).map { node ->
                val position = node.positionInRoot
                val size = node.size
                NodeSnapshot(
                    tag = node.config.getOrElse(SemanticsProperties.TestTag) { "" },
                    bounds = node.boundsInRoot,
                    layoutBounds = Rect(
                        position.x,
                        position.y,
                        position.x + size.width,
                        position.y + size.height,
                    ),
                    contentDescription = node.config.getOrElse(SemanticsProperties.ContentDescription) { emptyList() },
                    text = node.config.getOrElse(SemanticsProperties.Text) { emptyList() }.map { it.text },
                    role = if (node.config.contains(SemanticsProperties.Role)) {
                        node.config[SemanticsProperties.Role]
                    } else {
                        null
                    },
                    hasClickAction = node.config.contains(SemanticsActions.OnClick),
                    selected = if (node.config.contains(SemanticsProperties.Selected)) {
                        node.config[SemanticsProperties.Selected]
                    } else {
                        null
                    },
                    enabled = !node.config.contains(SemanticsProperties.Disabled),
                    toggleableState = if (node.config.contains(SemanticsProperties.ToggleableState)) {
                        node.config[SemanticsProperties.ToggleableState]
                    } else {
                        null
                    },
                )
            }
        }
        return result
    }

    private fun scrollHorizontalThemeRailToIndex(activity: DefaultSkinValidationActivity, index: Int): Boolean {
        var scrolled = false
        instrumentation.runOnMainSync {
            val scrollableNodes = activity.findViewRootForTest().semanticsOwner
                .getAllSemanticsNodes(mergingEnabled = false)
                .filter { node ->
                    node.config.contains(SemanticsProperties.HorizontalScrollAxisRange) &&
                        node.config.contains(SemanticsActions.ScrollToIndex)
                }
            if (scrollableNodes.size == 1) {
                scrolled = scrollableNodes.single()
                    .config[SemanticsActions.ScrollToIndex]
                    .action
                    ?.invoke(index) == true
            }
        }
        return scrolled
    }

    private fun DefaultSkinValidationActivity.findViewRootForTest(): ViewRootForTest {
        fun find(view: View): ViewRootForTest? {
            if (view is ViewRootForTest) return view
            if (view is ViewGroup) {
                for (index in 0 until view.childCount) {
                    find(view.getChildAt(index))?.let { return it }
                }
            }
            return null
        }
        return requireNotNull(find(window.decorView)) { "Compose ViewRootForTest was not attached" }
    }

    private fun captureRenderedState(
        activity: DefaultSkinValidationActivity,
        destination: File,
        expectedTheme: String,
        fixtureId: String,
        expectedSceneId: String,
        targetTag: String,
        identityTags: List<String>,
        requiredSemanticText: String? = null,
        pixelProbes: (Bitmap, IntArray, Rect) -> Map<String, PixelProbe> = { _, _, _ -> emptyMap() },
    ): Map<String, PixelProbe> {
        fun matches(nodes: List<NodeSnapshot>): Boolean {
            val tags = nodes.map { it.tag }.toSet()
            val texts = nodes.flatMap { it.text + it.contentDescription }
            return identityTags.all { it in tags } &&
                (requiredSemanticText == null || requiredSemanticText in texts)
        }

        var sceneTag = ""
        var sceneGeneration = -1
        var activeSceneId = ""
        instrumentation.runOnMainSync {
            sceneTag = activity.validationSceneTagForEvidence
            sceneGeneration = activity.validationSceneGeneration
            activeSceneId = activity.validationSceneIdForEvidence
        }
        assertEquals("Capture request must name the active host fixture", expectedSceneId, activeSceneId)
        val before = awaitSemantics(activity) { nodes ->
            matches(nodes) && nodes.any { it.tag == sceneTag } && renderedTheme(nodes) == expectedTheme
        }
        val targetBefore = before.singleNode(targetTag)
        val actualThemeBefore = renderedTheme(before)
        var hostRequestedTheme = ""
        var windowOrigin = IntArray(2)
        var bitmapWidth = 0
        var bitmapHeight = 0
        instrumentation.runOnMainSync {
            hostRequestedTheme = activity.validationThemeForEvidence
            val composeView = activity.composeView
            assertTrue("Rendered capture requires hardware acceleration", composeView.isHardwareAccelerated)
            composeView.getLocationInWindow(windowOrigin)
            bitmapWidth = activity.window.decorView.width
            bitmapHeight = activity.window.decorView.height
        }
        assertEquals("Host theme request must agree with rendered configuration", expectedTheme, hostRequestedTheme)
        assertTrue("Window capture has no measured bounds", bitmapWidth > 0 && bitmapHeight > 0)

        val frameCommitted = CountDownLatch(1)
        instrumentation.runOnMainSync {
            val view = activity.composeView
            val observer = view.viewTreeObserver
            assertTrue("Compose ViewTreeObserver is not alive", observer.isAlive)
            observer.registerFrameCommitCallback { frameCommitted.countDown() }
            view.invalidate()
        }
        val frameCommittedInTime = frameCommitted.await(5, TimeUnit.SECONDS)
        if (!frameCommittedInTime) {
            val diagnostics = writeHostTimeoutDiagnostics(activity, before)
            throw AssertionError("Timed out waiting for a committed frame for $fixtureId; $diagnostics")
        }

        val bitmap = Bitmap.createBitmap(bitmapWidth, bitmapHeight, Bitmap.Config.ARGB_8888)
        try {
            val copied = CountDownLatch(1)
            val pixelCopyResult = AtomicInteger(Int.MIN_VALUE)
            PixelCopy.request(
                activity.window,
                bitmap,
                { result ->
                    pixelCopyResult.set(result)
                    copied.countDown()
                },
                Handler(Looper.getMainLooper()),
            )
            assertTrue(
                "Timed out copying committed window pixels for $fixtureId",
                copied.await(5, TimeUnit.SECONDS),
            )
            assertEquals("PixelCopy failed for $fixtureId", PixelCopy.SUCCESS, pixelCopyResult.get())

            val after = semanticsNodes(activity)
            assertTrue("Semantic state changed during capture for $fixtureId", matches(after))
            assertTrue(
                "Committed frame does not contain the expected scene tag for $fixtureId",
                after.any { it.tag == sceneTag },
            )
            val actualThemeAfter = renderedTheme(after)
            var sceneIdAfter = ""
            var sceneGenerationAfter = -1
            var themeAfter = ""
            instrumentation.runOnMainSync {
                sceneIdAfter = activity.validationSceneIdForEvidence
                sceneGenerationAfter = activity.validationSceneGeneration
                themeAfter = activity.validationThemeForEvidence
            }
            assertEquals("Active scene changed during capture for $fixtureId", expectedSceneId, sceneIdAfter)
            assertEquals(
                "Scene generation changed during capture for $fixtureId",
                sceneGeneration,
                sceneGenerationAfter,
            )
            assertEquals("Host theme changed during capture for $fixtureId", hostRequestedTheme, themeAfter)
            assertEquals("Rendered theme changed during capture for $fixtureId", actualThemeBefore, actualThemeAfter)
            assertEquals(
                "Rendered theme does not match requested fixture for $fixtureId",
                expectedTheme,
                actualThemeAfter,
            )
            val targetAfter = after.singleNode(targetTag)
            val beforeIdentity = semanticIdentity(
                before,
                identityTags,
                requiredSemanticText,
                sceneTag,
                sceneGeneration,
                actualThemeBefore,
            )
            val afterIdentity = semanticIdentity(
                after,
                identityTags,
                requiredSemanticText,
                sceneTag,
                sceneGeneration,
                actualThemeAfter,
            )
            assertEquals("Capture identity changed across frame commit for $fixtureId", beforeIdentity, afterIdentity)
            assertEquals("Target role changed during capture", targetBefore.role, targetAfter.role)
            assertEquals("Target selection changed during capture", targetBefore.selected, targetAfter.selected)
            assertEquals(
                "Target click semantics changed during capture",
                targetBefore.hasClickAction,
                targetAfter.hasClickAction,
            )

            val targetInWindow = Rect(
                (targetAfter.bounds.left + windowOrigin[0]).coerceAtLeast(0f),
                (targetAfter.bounds.top + windowOrigin[1]).coerceAtLeast(0f),
                (targetAfter.bounds.right + windowOrigin[0]).coerceAtMost(bitmap.width.toFloat()),
                (targetAfter.bounds.bottom + windowOrigin[1]).coerceAtMost(bitmap.height.toFloat()),
            )
            assertTrue(
                "Visible target does not intersect the captured app window: $targetInWindow",
                targetInWindow.width > 1f && targetInWindow.height > 1f,
            )
            val contentSamples = sampleRenderedPixels(bitmap, targetInWindow)
            val contentColors = contentSamples.map { it.color }.toSet()
            val probes = pixelProbes(bitmap, windowOrigin, targetAfter.bounds)
            probes.forEach { (name, probe) ->
                assertTrue(
                    "Pixel probe $name is outside captured window ${bitmap.width}x${bitmap.height}",
                    probe.x in 0 until bitmap.width && probe.y in 0 until bitmap.height,
                )
            }

            destination.parentFile?.mkdirs()
            FileOutputStream(destination).use { output ->
                assertTrue(
                    "PNG encoding failed for $fixtureId",
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, output),
                )
            }
            assertTrue("Expected a non-empty committed render for $fixtureId", destination.length() > 0L)
            writeCaptureSidecar(
                destination = destination,
                expectedTheme = expectedTheme,
                actualTheme = actualThemeBefore,
                hostRequestedTheme = hostRequestedTheme,
                fixtureId = fixtureId,
                sceneId = expectedSceneId,
                sceneTag = sceneTag,
                sceneGeneration = sceneGeneration,
                targetTag = targetTag,
                identityTags = identityTags,
                beforeIdentity = beforeIdentity,
                afterIdentity = afterIdentity,
                target = targetAfter,
                windowOrigin = windowOrigin,
                bitmap = bitmap,
                targetInWindow = targetInWindow,
                contentSamples = contentSamples,
                probes = probes,
            )
            assertTrue(
                "Capture target has no rendered content in its app-window region; target=$targetInWindow",
                contentColors.size >= 2,
            )
            return probes
        } finally {
            bitmap.recycle()
        }
    }

    private fun semanticIdentity(
        nodes: List<NodeSnapshot>,
        identityTags: List<String>,
        requiredSemanticText: String?,
        sceneTag: String,
        sceneGeneration: Int,
        actualTheme: String,
    ): String {
        val relevant = nodes.filter { it.tag in identityTags }.sortedBy { it.tag }
        assertEquals("Each captured semantic tag must identify one node", identityTags.size, relevant.size)
        return buildString {
            append("scene=").append(sceneTag).append('#').append(sceneGeneration)
                .append(";theme=").append(actualTheme)
                .append(";required=").append(requiredSemanticText.orEmpty()).append('|')
            relevant.forEach { node ->
                append(node.tag).append(':')
                    .append(node.role).append(':')
                    .append(node.selected).append(':')
                    .append(node.hasClickAction).append(':')
                    .append(node.text.joinToString("\u001f")).append(':')
                    .append(node.contentDescription.joinToString("\u001f")).append(':')
                    .append(node.layoutBounds.toCsv()).append(':')
                    .append(node.bounds.toCsv()).append('|')
            }
        }
    }

    private fun renderedTheme(nodes: List<NodeSnapshot>): String {
        val markers = nodes.map { it.tag }
            .filter { it.startsWith("validation_rendered_theme_") }
            .map { it.removePrefix("validation_rendered_theme_") }
        assertEquals("Validation host must expose one theme derived from LocalConfiguration", 1, markers.size)
        return markers.single()
    }

    private fun sampleRenderedPixels(bitmap: Bitmap, bounds: Rect): List<PixelProbe> {
        val left = bounds.left.toInt().coerceIn(0, bitmap.width - 1)
        val top = bounds.top.toInt().coerceIn(0, bitmap.height - 1)
        val right = bounds.right.toInt().coerceIn(left + 1, bitmap.width)
        val bottom = bounds.bottom.toInt().coerceIn(top + 1, bitmap.height)
        val samples = mutableListOf<PixelProbe>()
        for (row in 0..4) {
            for (column in 0..4) {
                val x = (left + ((right - left - 1) * (column + 0.5f) / 5f).toInt()).coerceIn(left, right - 1)
                val y = (top + ((bottom - top - 1) * (row + 0.5f) / 5f).toInt()).coerceIn(top, bottom - 1)
                samples += PixelProbe(x, y, bitmap.getPixel(x, y))
            }
        }
        return samples
    }

    private fun writeCaptureSidecar(
        destination: File,
        expectedTheme: String,
        actualTheme: String,
        hostRequestedTheme: String,
        fixtureId: String,
        sceneId: String,
        sceneTag: String,
        sceneGeneration: Int,
        targetTag: String,
        identityTags: List<String>,
        beforeIdentity: String,
        afterIdentity: String,
        target: NodeSnapshot,
        windowOrigin: IntArray,
        bitmap: Bitmap,
        targetInWindow: Rect,
        contentSamples: List<PixelProbe>,
        probes: Map<String, PixelProbe>,
    ) {
        fun rectJson(rect: Rect) = JSONObject()
            .put("left", rect.left)
            .put("top", rect.top)
            .put("right", rect.right)
            .put("bottom", rect.bottom)

        val probeJson = JSONObject()
        probes.forEach { (name, probe) ->
            probeJson.put(
                name,
                JSONObject()
                    .put("x", probe.x)
                    .put("y", probe.y)
                    .put("color", "%08x".format(java.util.Locale.ROOT, probe.color)),
            )
        }
        val identityTagJson = JSONArray().apply { identityTags.forEach { put(it) } }
        val uniqueContentColors = contentSamples.map { it.color }.toSet()
        val colorJson = JSONArray().apply {
            uniqueContentColors.forEach { put("%08x".format(java.util.Locale.ROOT, it)) }
        }
        val contentSamplesJson = JSONArray().apply {
            contentSamples.forEach { sample ->
                put(
                    JSONObject()
                        .put("x", sample.x)
                        .put("y", sample.y)
                        .put("color", "%08x".format(java.util.Locale.ROOT, sample.color)),
                )
            }
        }
        val sidecar = JSONObject()
            .put("runId", renderedRunId)
            .put("stateId", destination.nameWithoutExtension)
            .put("png", destination.name)
            .put("expectedTheme", expectedTheme)
            .put("actualTheme", actualTheme)
            .put("hostRequestedTheme", hostRequestedTheme)
            .put("fixtureId", fixtureId)
            .put("sceneId", sceneId)
            .put("sceneTag", sceneTag)
            .put("sceneGeneration", sceneGeneration)
            .put("targetTag", targetTag)
            .put("identityTags", identityTagJson)
            .put("semanticIdentityBefore", beforeIdentity)
            .put("semanticIdentityAfter", afterIdentity)
            .put("targetRole", target.role?.toString().orEmpty())
            .put("targetSelected", target.selected ?: JSONObject.NULL)
            .put("targetHasClickAction", target.hasClickAction)
            .put("targetText", JSONArray().apply { target.text.forEach { put(it) } })
            .put("targetContentDescription", JSONArray().apply { target.contentDescription.forEach { put(it) } })
            .put("targetVisibleBoundsRoot", rectJson(target.bounds))
            .put("targetRawBoundsRoot", rectJson(target.layoutBounds))
            .put("composeOriginInWindow", JSONArray().put(windowOrigin[0]).put(windowOrigin[1]))
            .put(
                "targetRawBoundsWindow",
                rectJson(
                    Rect(
                        target.layoutBounds.left + windowOrigin[0],
                        target.layoutBounds.top + windowOrigin[1],
                        target.layoutBounds.right + windowOrigin[0],
                        target.layoutBounds.bottom + windowOrigin[1],
                    ),
                ),
            )
            .put("targetBoundsWindow", rectJson(targetInWindow))
            .put("bitmapWidth", bitmap.width)
            .put("bitmapHeight", bitmap.height)
            .put("capturePath", "PixelCopy.Window")
            .put("hardwareAccelerated", true)
            .put("contentColors", colorJson)
            .put("contentColorSampleCount", uniqueContentColors.size)
            .put("contentPixelSamples", contentSamplesJson)
            .put("pixelProbes", probeJson)
            .put("pngSha256", destination.readBytes().sha256())
        File(destination.parentFile, "${destination.nameWithoutExtension}.json").writeText(sidecar.toString(2))
    }

    private fun ByteArray.sha256(): String = MessageDigest.getInstance("SHA-256").digest(this)
        .joinToString("") { "%02x".format(java.util.Locale.ROOT, it) }

    private data class PixelProbe(val x: Int, val y: Int, val color: Int)

    private fun List<NodeSnapshot>.singleNode(tag: String): NodeSnapshot =
        single { it.tag == tag }

    private fun List<NodeSnapshot>.singleNodeOrNull(tag: String): NodeSnapshot? =
        singleOrNull { it.tag == tag }

    private fun List<NodeSnapshot>.textWithin(node: NodeSnapshot): List<String> =
        filter { it.text.isNotEmpty() && rectContains(node.layoutBounds, it.layoutBounds) }
            .flatMap { it.text }

    private fun integrationItem(id: String, enabled: Boolean) = TsuzukiIntegrationSettingsItem(
        id = IntegrationId(id),
        label = when (id) {
            "mal" -> "MyAnimeList"
            "kitsu" -> "Kitsu"
            "komga" -> "Komga"
            else -> id
        },
        category = if (id == "komga") IntegrationCategory.PERSONAL_SERVER else IntegrationCategory.METADATA_SERVICE,
        enabled = enabled,
        legacyTrackerId = when (id) {
            "mal" -> 1L
            "kitsu" -> 3L
            "komga" -> 6L
            else -> null
        },
        supportsTracking = false,
        capabilities = emptyList(),
        configurableCapabilities = emptySet(),
        restrictedCapabilities = emptyMap(),
        policies = emptyMap(),
        configState = TsuzukiIntegrationConfigState.DEFAULT,
        authState = TsuzukiIntegrationAuthState.NOT_REQUIRED,
        capabilityEnabled = emptyMap(),
    )

    private fun assertIntegrationStatus(
        context: android.content.Context,
        nodes: List<NodeSnapshot>,
        id: String,
        expectedResource: dev.icerock.moko.resources.StringResource,
    ) {
        val status = nodes.singleNode("integration_status_$id")
        assertEquals(
            "Unexpected runtime-backed status for $id",
            context.stringResource(expectedResource),
            status.text.singleOrNull(),
        )
        assertTrue("Integration status must not own a separate click action", !status.hasClickAction)
    }

    private fun screenLocation(activity: DefaultSkinValidationActivity): IntArray {
        val location = IntArray(2)
        instrumentation.runOnMainSync { activity.composeView.getLocationOnScreen(location) }
        return location
    }

    private fun rectsOverlap(first: Rect, second: Rect): Boolean =
        first.left < second.right && first.right > second.left &&
            first.top < second.bottom && first.bottom > second.top

    private fun rectContains(outer: Rect, inner: Rect, tolerance: Float = 1.1f): Boolean =
        outer.left <= inner.left + tolerance && outer.top <= inner.top + tolerance &&
            outer.right + tolerance >= inner.right && outer.bottom + tolerance >= inner.bottom

    private fun assertRectContains(outer: Rect, inner: Rect) {
        val tolerance = 1.1f
        assertTrue("Expected $outer to contain $inner", outer.left <= inner.left + tolerance)
        assertTrue("Expected $outer to contain $inner", outer.top <= inner.top + tolerance)
        assertTrue("Expected $outer to contain $inner", outer.right + tolerance >= inner.right)
        assertTrue("Expected $outer to contain $inner", outer.bottom + tolerance >= inner.bottom)
    }

    private fun assertVerticalFlow(previous: Rect, next: Rect, label: String) {
        assertTrue("$label overlaps previous content: previous=$previous next=$next", next.top >= previous.bottom - 1f)
    }

    private fun awaitSemantics(
        activity: DefaultSkinValidationActivity,
        timeoutMs: Long = 5_000,
        predicate: (List<NodeSnapshot>) -> Boolean,
    ): List<NodeSnapshot> {
        val deadline = SystemClock.uptimeMillis() + timeoutMs
        var latest = emptyList<NodeSnapshot>()
        while (SystemClock.uptimeMillis() < deadline) {
            instrumentation.waitForIdleSync()
            latest = semanticsNodes(activity)
            if (predicate(latest)) return latest
            SystemClock.sleep(40)
        }
        val diagnostics = writeHostTimeoutDiagnostics(activity, latest)
        throw AssertionError("Timed out waiting for current Compose fixture; $diagnostics")
    }

    private fun writeHostTimeoutDiagnostics(
        activity: DefaultSkinValidationActivity,
        latest: List<NodeSnapshot>,
    ): String {
        var viewState = "unavailable"
        instrumentation.runOnMainSync {
            val composeView = activity.composeView
            val decorView = activity.window.decorView
            viewState = listOf(
                "activityWindowFocus=${activity.hasWindowFocus()}",
                "decorAttached=${decorView.isAttachedToWindow}",
                "decorLaidOut=${decorView.isLaidOut}",
                "decorWindowFocus=${decorView.hasWindowFocus()}",
                "composeAttached=${composeView.isAttachedToWindow}",
                "composeLaidOut=${composeView.isLaidOut}",
                "composeWindowFocus=${composeView.hasWindowFocus()}",
                "composeShown=${composeView.isShown}",
                "composeVisibility=${composeView.visibility}",
                "composeWindowVisibility=${composeView.windowVisibility}",
                "composeSize=${composeView.width}x${composeView.height}",
                "finishing=${activity.isFinishing}",
                "destroyed=${activity.isDestroyed}",
            ).joinToString(" ")
        }
        val context = instrumentation.targetContext
        val power = context.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager
        val keyguard = context.getSystemService(android.content.Context.KEYGUARD_SERVICE) as android.app.KeyguardManager
        val deviceSnapshot = timeoutDeviceSnapshot(UiDevice.getInstance(instrumentation))
        val directory = artifactDirectory()
        val stem = "diagnostic-host-${SystemClock.uptimeMillis()}"
        val screenshot = File(directory, "$stem.png")
        val screenshotResult = runCatching {
            saveDiagnosticScreenshot(screenshot)
            screenshot.absolutePath
        }.getOrElse { "failed:${it.javaClass.simpleName}:${it.message}" }
        val details = listOf(
            viewState,
            "screenInteractive=${power.isInteractive}",
            "keyguardLocked=${keyguard.isKeyguardLocked}",
            "deviceLocked=${keyguard.isDeviceLocked}",
            deviceSnapshot,
            "lastTags=${latest.map { it.tag }}",
            "screenshot=$screenshotResult",
        ).joinToString("\n")
        File(directory, "$stem.txt").writeText(details)
        return details.replace('\n', ';')
    }

    private fun timeoutDeviceSnapshot(device: UiDevice): String {
        fun shell(command: String): String = runCatching {
            device.executeShellCommand(command).trim().take(1_600)
        }.getOrElse { "UNAVAILABLE:${it.javaClass.simpleName}:${it.message}" }

        val home = shell(
            "cmd package resolve-activity --brief -a android.intent.action.MAIN " +
                "-c android.intent.category.HOME",
        ).lineSequence().lastOrNull { '/' in it }.orEmpty()
        val homePackage = home.substringBefore('/').takeIf { it.matches(Regex("[A-Za-z0-9_.]+")) }
        val focusedCommand = "dumpsys window windows | grep -E " +
            "'mCurrentFocus|mFocusedApp|mFocusedWindow|mObscuringWindow' | head -n 12"
        val activitiesCommand = "dumpsys activity activities | grep -E " +
            "'topResumedActivity|mResumedActivity|ResumedActivity|mFocusedActivity' | head -n 16"
        val powerCommand = "dumpsys power | grep -E " +
            "'mWakefulness|Wakefulness|mInteractive|Display Power' | head -n 12"
        val keyguardCommand = "dumpsys window policy | grep -E " +
            "'mShowingLockscreen|mKeyguard|mDreamingLockscreen' | head -n 12"
        val homeDiagnostics = if (homePackage != null) {
            val lastAnrCommand = "dumpsys activity lastanr | grep -i -C 2 -E " +
                "'$homePackage|ANR|not responding' | tail -n 20"
            val logcatCommand = "logcat -b main -b system -b events -d -t 500 | grep -i -E " +
                "'$homePackage|ActivityTaskManager|WindowManager|am_anr|InputDispatcher|not responding|launcher' " +
                "| tail -n 50"
            listOf(
                "homePid=${shell("pidof $homePackage")}",
                "homeProcesses=${shell("ps -A | grep -F $homePackage | head -n 8")}",
                "homeExitInfo=${shell("dumpsys activity exit-info $homePackage | head -n 24")}",
                "homeLastAnr=${shell(lastAnrCommand)}",
                "filteredLogcat=${shell(logcatCommand)}",
            )
        } else {
            listOf("homeDiagnostics=UNAVAILABLE_HOME_COMPONENT")
        }
        return (
            listOf(
                "homeComponent=$home",
                "focusedWindows=${shell(focusedCommand)}",
                "topActivities=${shell(activitiesCommand)}",
                "power=${shell(powerCommand)}",
                "keyguard=${shell(keyguardCommand)}",
                "deviceProvisioned=${shell("settings get global device_provisioned")}",
                "userSetupComplete=${shell("settings get secure user_setup_complete")}",
            ) + homeDiagnostics
            ).joinToString("\n")
    }

    private fun assertRectApproximately(actual: Rect, expected: Rect) {
        val tolerance = 1.1f
        assertTrue("left differs: $actual vs $expected", kotlin.math.abs(actual.left - expected.left) <= tolerance)
        assertTrue("top differs: $actual vs $expected", kotlin.math.abs(actual.top - expected.top) <= tolerance)
        assertTrue("right differs: $actual vs $expected", kotlin.math.abs(actual.right - expected.right) <= tolerance)
        assertTrue(
            "bottom differs: $actual vs $expected",
            kotlin.math.abs(actual.bottom - expected.bottom) <= tolerance,
        )
    }

    private fun assertRatio(bounds: Rect, expected: Float) {
        val actual = bounds.width / bounds.height
        assertTrue("Expected 2:3 artwork frame, actual=$actual", kotlin.math.abs(actual - expected) < 0.015f)
    }

    private fun Rect.toCsv(): String =
        listOf(left, top, right, bottom).joinToString(";") { "%.1f".format(java.util.Locale.ROOT, it) }

    private fun artifactDirectory(): File = File(
        requireNotNull(instrumentation.targetContext.getExternalFilesDir(null)),
        "default-skin-rendered",
    ).apply {
        mkdirs()
    }

    private fun saveDiagnosticScreenshot(destination: File) {
        val bitmap = requireNotNull(UiDevice.getInstance(instrumentation).takeScreenshot())
        FileOutputStream(destination).use { output ->
            assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output))
        }
        bitmap.recycle()
        assertTrue("Could not save non-empty render artifact: $destination", destination.length() > 0L)
    }

    private fun writeMeasurements(name: String, lines: List<String>) {
        val output = File(artifactDirectory(), name)
        output.writeText(lines.joinToString("\n", postfix = "\n"))
        assertTrue("Expected measured evidence in $name", output.length() > 0L)
    }

    private fun appearanceViewport(activity: DefaultSkinValidationActivity): Pair<Rect, Float> {
        var viewport = Rect(0f, 0f, 0f, 0f)
        var density = 1f
        instrumentation.runOnMainSync {
            viewport = Rect(
                0f,
                0f,
                activity.composeView.width.toFloat(),
                activity.composeView.height.toFloat(),
            )
            density = activity.resources.displayMetrics.density
        }
        return viewport to density
    }

    private fun appearanceMeasurementHeader(): String = listOf(
        "theme",
        "component",
        "tag",
        "role",
        "selected",
        "click",
        "accessible-name",
        "visible-bounds",
        "layout-bounds",
        "section-bounds",
        "viewport-bounds",
        "density",
        "viewport-clipped",
    ).joinToString(",")

    private fun workCardRadiusMeasurementRows(
        theme: String,
        nodes: List<NodeSnapshot>,
        viewportBounds: Rect,
        density: Float,
    ): List<String> {
        val section = nodes.singleNode("appearance_work_card_radius")
        val preview = nodes.singleNode("appearance_work_card_radius_preview")
        val radii = listOf(0, 4, 8, 12, 16)
        val options = radii.map { nodes.singleNode("appearance_work_card_radius_$it") }
        val labels = options.map { nodes.textWithin(it).joinToString(" ") }

        assertTrue("Display density must be positive", density > 0f)
        assertRectContains(viewportBounds, section.layoutBounds)
        assertRectContains(section.layoutBounds, preview.layoutBounds)
        assertRectContains(viewportBounds, preview.layoutBounds)
        assertTrue(
            "Radius preview must have visible measured bounds",
            preview.bounds.width > 0f && preview.bounds.height > 0f,
        )
        assertEquals("All radius preset labels must remain readable", radii.map { "$it dp" }, labels)
        assertEquals("Exactly one radius preset must be selected", 1, options.count { it.selected == true })
        assertEquals(
            "The default selected preset must be 12 dp",
            "12 dp",
            labels[options.indexOfFirst { it.selected == true }],
        )

        options.forEachIndexed { index, option ->
            assertEquals("Preset ${radii[index]} dp must be a button", Role.Button, option.role)
            assertTrue("Preset ${radii[index]} dp must be clickable", option.hasClickAction)
            val labelNode = nodes.single { node ->
                node.tag != option.tag &&
                    labels[index] in node.text &&
                    rectContains(option.layoutBounds, node.layoutBounds)
            }
            assertTrue(
                "Preset ${radii[index]} dp label must retain 24.5 dp of width on $theme viewport",
                labelNode.layoutBounds.width / density >= 24.5f,
            )
            assertTrue(
                "Preset ${radii[index]} dp must retain a 48 dp touch target",
                option.layoutBounds.height / density >= 47.5f,
            )
            assertRectContains(section.layoutBounds, option.layoutBounds)
            assertRectContains(viewportBounds, option.layoutBounds)
            assertRectContains(option.bounds, option.layoutBounds)
        }
        options.zipWithNext().forEach { (previous, next) ->
            assertTrue(
                "Radius pills must not overlap horizontally",
                next.layoutBounds.left >= previous.layoutBounds.right - 1.1f,
            )
            assertTrue(
                "Radius pills must remain on one row",
                kotlin.math.abs(next.layoutBounds.top - previous.layoutBounds.top) <= 1.1f,
            )
        }

        val components = listOf("preview" to preview) + radii.mapIndexed { index, radius ->
            "preset:$radius" to options[index]
        }
        return components.map { (component, node) ->
            val clipped = !rectContains(viewportBounds, node.layoutBounds) ||
                !rectContains(node.bounds, node.layoutBounds)
            assertTrue("Appearance radius component $component must not be clipped", !clipped)
            listOf(
                theme,
                component,
                node.tag,
                node.role?.toString().orEmpty(),
                node.selected?.toString().orEmpty(),
                node.hasClickAction.toString(),
                nodes.textWithin(node).joinToString(" "),
                node.bounds.toCsv(),
                node.layoutBounds.toCsv(),
                section.layoutBounds.toCsv(),
                viewportBounds.toCsv(),
                "%.3f".format(java.util.Locale.ROOT, density),
                clipped.toString(),
            ).joinToString(",")
        }
    }

    private fun createFixture(directory: File, fixture: ArtworkFixture, markerBands: Boolean = false): File {
        val bitmap = Bitmap.createBitmap(fixture.width, fixture.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val background = if (fixture.darkArtwork) AndroidColor.rgb(37, 40, 45) else AndroidColor.rgb(246, 207, 218)
        canvas.drawColor(background)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (fixture.darkArtwork) AndroidColor.rgb(235, 221, 184) else AndroidColor.rgb(57, 43, 52)
        }
        if (fixture.whitespace) {
            canvas.drawRect(
                RectF(fixture.width * 0.22f, fixture.height * 0.24f, fixture.width * 0.78f, fixture.height * 0.76f),
                paint,
            )
        } else if (markerBands) {
            paint.color = AndroidColor.rgb(246, 49, 166)
            canvas.drawRect(0f, fixture.height * 0.25f, fixture.width * 0.2f, fixture.height * 0.75f, paint)
            paint.color = AndroidColor.rgb(25, 221, 242)
            canvas.drawRect(
                fixture.width * 0.8f,
                fixture.height * 0.25f,
                fixture.width.toFloat(),
                fixture.height * 0.75f,
                paint,
            )
        }
        val tone = if (fixture.darkArtwork) "dark" else "light"
        val markers = if (markerBands) "-markers" else ""
        val output = File(directory, "default-skin-${fixture.name}-$tone$markers.png")
        FileOutputStream(output).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        return output
    }

    private data class ArtworkFixture(
        val name: String,
        val width: Int,
        val height: Int,
        val whitespace: Boolean,
        val darkArtwork: Boolean = false,
    )

    private data class HeroFixture(
        val name: String,
        val title: String,
        val dark: Boolean,
        val artwork: String?,
    )

    private data class PaletteFixture(
        val name: String,
        val dark: Boolean,
        val canvasColor: Int,
        val surfaceColor: Int,
        val amoled: Boolean = false,
    )

    private data class NodeSnapshot(
        val tag: String,
        val bounds: Rect,
        val layoutBounds: Rect,
        val contentDescription: List<String>,
        val text: List<String>,
        val role: Role?,
        val hasClickAction: Boolean,
        val selected: Boolean?,
        val enabled: Boolean,
        val toggleableState: ToggleableState?,
    )
}
