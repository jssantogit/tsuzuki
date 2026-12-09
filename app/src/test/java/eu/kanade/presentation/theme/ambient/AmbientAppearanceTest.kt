package eu.kanade.presentation.theme.ambient

import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.graphics.luminance
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.model.AppTheme
import eu.kanade.presentation.theme.DefaultAmoledPalette
import eu.kanade.presentation.tsuzuki.components.defaultSkinPalette
import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore

class AmbientAppearanceTest {

    @Test
    fun `legacy and unknown preset identifiers normalize without changing independent preferences`() {
        val preferences = UiPreferences(InMemoryPreferenceStore())
        preferences.themeDarkAmoled.set(true)
        preferences.workCardCornerRadius.set(16)

        (AppTheme.entries.filter { it.titleRes == null }.map { it.name } + "INVALID").forEach { retired ->
            AppTheme.fromStored(retired) shouldBe AppTheme.DEFAULT
        }

        AppTheme.fromStored("PROGRESSIVE_BLUR") shouldBe AppTheme.PROGRESSIVE_BLUR
        AppTheme.MONET.supported().name shouldBe "DEFAULT"
        preferences.appTheme.set(AppTheme.PROGRESSIVE_BLUR)
        preferences.appTheme.get() shouldBe AppTheme.PROGRESSIVE_BLUR
        preferences.themeDarkAmoled.get() shouldBe true
        preferences.workCardCornerRadius.get() shouldBe 16
    }

    @Test
    fun `extraction rejects transparent and neutral pixels and retains distinct colors`() {
        val pixels = intArrayOf(
            0x00FF0000,
            0xFF111111.toInt(),
            0xFFFFFFFF.toInt(),
            0xFFFF2020.toInt(),
            0xFFFF2020.toInt(),
            0xFF2020FF.toInt(),
        )
        val extracted = extractAmbientColors(pixels)
        extracted.size shouldBe 2
        (extracted[0].red > extracted[0].blue) shouldBe true
        (extracted[1].blue > extracted[1].red) shouldBe true
        extractAmbientColors(intArrayOf(0xFF777777.toInt())) shouldBe emptyList()
        composeAmbientPalette(extracted) shouldBe composeAmbientPalette(extracted.reversed())
    }

    @Test
    fun `screen samples are bounded and cancelled or duplicate reservations cannot leak colors`() {
        val state = AmbientArtworkState()
        state.reserve("cancelled") shouldBe true
        state.cancel("cancelled")
        state.complete("cancelled", listOf(Color.Red))
        state.palette shouldBe AmbientPalette()
        repeat(6) { index ->
            state.reserve("work-$index") shouldBe true
            state.reserve("work-$index") shouldBe false
            state.complete("work-$index", listOf(Color.Blue))
        }
        state.reserve("seventh") shouldBe false
        state.palette shouldBe AmbientPalette(Color.Blue, Color.Blue)
        AmbientArtworkState().palette shouldBe AmbientPalette()
    }

    @Test
    fun `hero palette takes priority and reserves slots for later slides`() {
        val state = AmbientArtworkState(priorityArtworkKeys = setOf("first", "second"))
        repeat(4) { index ->
            state.reserve("ordinary-$index") shouldBe true
            state.complete("ordinary-$index", listOf(Color.Green))
        }
        state.reserve("ordinary-extra") shouldBe false
        state.preferArtwork("first")
        state.reserve("first") shouldBe true
        state.complete("first", listOf(Color.Red))
        state.palette shouldBe AmbientPalette(Color.Red, Color.Red)
        state.reserve("second") shouldBe true
        state.complete("second", listOf(Color.Blue))
        state.preferArtwork("second")
        state.palette shouldBe AmbientPalette(Color.Blue, Color.Blue)
        state.preferArtwork("first")
        state.palette shouldBe AmbientPalette(Color.Red, Color.Red)
    }

    @Test
    fun `floating dock concentrates protection and hero controls reveal artwork safely`() {
        for (light in listOf(true, false)) {
            val roles = AmbientColorPolicy.applyTo(defaultSkinPalette(light), AmbientPalette(), light)
            val dock = progressiveNavigationDockTint(roles)
            val full = progressiveBackdropTint(roles, ProgressiveBackdropRole.NAVIGATION)
            for (source in listOf(Color.White, Color.Black, Color.Red, Color.Yellow, Color.Blue)) {
                val field = full.copy(alpha = 0.40f).compositeOver(source)
                val composed = roles.surface.compositeOver(dock.compositeOver(field))
                (AmbientColorPolicy.contrast(composed, roles.foreground) >= 4.5f) shouldBe true
                (AmbientColorPolicy.contrast(composed, roles.secondary) >= 3f) shouldBe true
                val action = progressiveHeroActionTint(roles, AmbientPalette(Color.Yellow, Color.Red))
                (action.alpha < 0.91f) shouldBe true
                (AmbientColorPolicy.contrast(action.compositeOver(source), roles.foreground) >= 4.5f) shouldBe true
            }
        }
    }

    @Test
    fun `tab restoration reuses its current artwork without leaking across filters or tabs`() {
        val navigation = AmbientNavigationState()
        val home = navigation.contextStore("home").stateFor("initial")
        home.reserve("work") shouldBe true
        home.complete("work", listOf(Color.Red))
        navigation.contextStore("home").stateFor("initial") shouldBe home
        navigation.contextStore("library").stateFor("initial").palette shouldBe AmbientPalette()
        val filtered = navigation.contextStore("home").stateFor("filtered")
        filtered.palette shouldBe AmbientPalette()
        (filtered === home) shouldBe false
        navigation.contextStore("home").stateFor("filtered") shouldBe filtered
    }

    @Test
    fun `materials reveal distinct backdrops without inheriting artwork hue`() {
        val warm = AmbientPalette(Color.Red, Color.Yellow)
        val cool = AmbientPalette(Color.Blue, Color.Cyan)
        for (light in listOf(true, false)) {
            val base = defaultSkinPalette(isLight = light)
            val first = AmbientColorPolicy.applyTo(base, warm, light)
            val second = AmbientColorPolicy.applyTo(base, cool, light)
            first.surface shouldBe second.surface
            first.surfaceMuted shouldBe second.surfaceMuted
            (first.surface.alpha in 0f..0.99f) shouldBe true
            first.canvas shouldBe base.canvas
            first.canvasGradient.last() shouldBe base.canvas
            val firstComposite = first.surface.compositeOver(first.canvasGradient.first())
            val secondComposite = second.surface.compositeOver(second.canvasGradient.first())
            (firstComposite != secondComposite) shouldBe true
            first.groupedSurfaceGradient shouldBe emptyList()
            first.foreground shouldBe base.foreground
            first.secondary shouldBe base.secondary
            first.accent shouldBe base.accent
            first.onAccent shouldBe base.onAccent
            first.outline shouldBe base.outline
            first.surfaceOverlay.alpha shouldBe 1f
            AmbientColorPolicy.applyTo(base, AmbientPalette(), light).canvasGradient shouldBe emptyList()
        }
    }

    @Test
    fun `composited surfaces preserve contrast across representative artwork and theme modes`() {
        val schemes = listOf(
            defaultSkinPalette(isLight = true) to true,
            defaultSkinPalette(isLight = false) to false,
            defaultSkinPalette(false, AppTheme.PROGRESSIVE_BLUR, darkColorScheme(), amoled = true) to false,
        )
        val palettes = listOf(
            AmbientPalette(),
            AmbientPalette(Color.Red, Color.Blue),
            AmbientPalette(Color.Yellow, Color.Cyan),
            AmbientPalette(Color.White, Color.Magenta),
            AmbientPalette(Color.Black, Color.Black),
            AmbientPalette(Color.Cyan, Color.Yellow),
            AmbientPalette(Color.Green, Color.White),
        )
        for ((base, light) in schemes) {
            for (palette in palettes) {
                val roles = AmbientColorPolicy.applyTo(base, palette, light)
                val backgrounds = listOf(roles.canvas) + roles.canvasGradient
                for (background in backgrounds) {
                    val surface = roles.surface.compositeOver(background)
                    val muted = roles.surfaceMuted.compositeOver(background)
                    for (pixel in listOf(background, surface, muted, roles.surfaceMuted.compositeOver(surface))) {
                        (AmbientColorPolicy.contrast(pixel, roles.foreground) >= 4.5f) shouldBe true
                        (AmbientColorPolicy.contrast(pixel, roles.secondary) >= 4.5f) shouldBe true
                    }
                }
                roles.canvas shouldBe base.canvas
                roles.canvasGradient.lastOrNull()?.let { it shouldBe base.canvas }
            }
        }
    }

    @Test
    fun `backdrop materials stay translucent and protect content on arbitrary bright or dark artwork`() {
        val schemes = listOf(
            defaultSkinPalette(isLight = true),
            defaultSkinPalette(isLight = false),
            defaultSkinPalette(false, AppTheme.PROGRESSIVE_BLUR, darkColorScheme(), amoled = true),
        )
        val backgrounds = listOf(Color.Black, Color.White, Color.Red, Color.Blue, Color.Yellow)
        for (colors in schemes) {
            for (role in ProgressiveBackdropRole.entries) {
                val pigment = progressiveBackdropTint(colors, role)
                (pigment.alpha > 0f && pigment.alpha < 1f) shouldBe true
                val warm = pigment.compositeOver(Color.Red)
                val cool = pigment.compositeOver(Color.Blue)
                (warm != cool) shouldBe true
                for (background in backgrounds) {
                    val painted = pigment.compositeOver(background)
                    val roles = AmbientColorPolicy.applyTo(
                        colors,
                        AmbientPalette(),
                        colors.canvas.luminance() > 0.5f,
                    )
                    val material = if (role == ProgressiveBackdropRole.NAVIGATION) {
                        roles.surface.compositeOver(painted)
                    } else {
                        painted
                    }
                    val minimumSecondary = if (role == ProgressiveBackdropRole.NAVIGATION) 3f else 4.5f
                    (AmbientColorPolicy.contrast(material, colors.foreground) >= 4.5f) shouldBe true
                    (AmbientColorPolicy.contrast(material, colors.secondary) >= minimumSecondary) shouldBe true
                    val nested = roles.surfaceMuted.compositeOver(material)
                    (AmbientColorPolicy.contrast(nested, colors.foreground) >= 4.5f) shouldBe true
                }
            }
        }
    }

    @Test
    fun `navigation scrim limits artwork influence while retaining translucency`() {
        for (light in listOf(true, false)) {
            val base = defaultSkinPalette(isLight = light)
            val roles = AmbientColorPolicy.applyTo(base, AmbientPalette(), light)
            val scrim = progressiveBackdropTint(roles, ProgressiveBackdropRole.NAVIGATION)
            val warm = roles.surface.compositeOver(scrim.compositeOver(Color.Red))
            val cool = roles.surface.compositeOver(scrim.compositeOver(Color.Blue))
            (warm != cool) shouldBe true
            (kotlin.math.abs(warm.red - cool.red) <= 0.20f) shouldBe true
            (kotlin.math.abs(warm.blue - cool.blue) <= 0.20f) shouldBe true
            (AmbientColorPolicy.contrast(warm, roles.foreground) >= 4.5f) shouldBe true
            (AmbientColorPolicy.contrast(cool, roles.foreground) >= 4.5f) shouldBe true
        }
    }

    @Test
    fun `navigation protection starts gently and reaches the full material at the bar`() {
        navigationScrimFraction(0f) shouldBe 0f
        navigationScrimFraction(0.125f) shouldBe 0f
        navigationScrimFraction(1f) shouldBe 1f
        val ramp = (0..16).map { navigationScrimFraction(it / 16f) }
        ramp.zipWithNext().all { (before, after) -> before <= after } shouldBe true
        (navigationScrimFraction(0.25f) < 0.1f) shouldBe true
        (navigationScrimFraction(0.875f) > 0.9f) shouldBe true
    }

    @Test
    fun `elevated backdrop references share the same material pigments`() {
        for (light in listOf(true, false)) {
            val base = defaultSkinPalette(isLight = light)
            val roles = AmbientColorPolicy.applyTo(base, AmbientPalette(), light)
            val toolbar = progressiveBackdropTint(roles, ProgressiveBackdropRole.TOOLBAR)
            val menu = progressiveBackdropTint(roles, ProgressiveBackdropRole.MENU)
            val modal = progressiveBackdropTint(roles, ProgressiveBackdropRole.MODAL)
            toolbar.copy(alpha = 1f) shouldBe roles.surface.compositeOver(roles.canvas)
            menu.copy(alpha = 1f) shouldBe roles.surfaceMuted.compositeOver(roles.canvas)
            modal.copy(alpha = 1f) shouldBe roles.surfaceOverlay
            (toolbar.alpha < menu.alpha && menu.alpha < modal.alpha) shouldBe true
        }
    }

    @Test
    fun `details toolbar inherits the exact work canvas hue in every theme`() {
        val bases = listOf(
            defaultSkinPalette(isLight = true),
            defaultSkinPalette(isLight = false),
            defaultSkinPalette(false, AppTheme.PROGRESSIVE_BLUR, darkColorScheme(), amoled = true),
        )
        for (base in bases) {
            val palettes = listOf(
                AmbientPalette(),
                AmbientPalette(Color.Red, Color.Yellow),
                AmbientPalette(Color.Blue, Color.Cyan),
            )
            for (palette in palettes) {
                val top = AmbientColorPolicy.detailsCanvasStops(base, palette).firstOrNull() ?: base.canvas
                val tint = AmbientColorPolicy.detailsToolbarTint(base, palette)
                tint.copy(alpha = 1f) shouldBe top
                (tint.alpha < 1f) shouldBe true
                (AmbientColorPolicy.contrast(tint.compositeOver(top), base.foreground) >= 4.5f) shouldBe true
            }
        }
    }

    @Test
    fun `menu material remains translucent and follows the work context`() {
        val base = defaultSkinPalette(isLight = false)
        val colors = AmbientColorPolicy.applyTo(base, AmbientPalette(), false)
        val warm = Color(0xFF301810)
        val cool = Color(0xFF102030)
        val palette = AmbientPalette()
        for (role in listOf(ProgressiveBackdropRole.MENU, ProgressiveBackdropRole.MODAL)) {
            val first = progressiveMenuMaterialTint(colors, role, palette, warm)
            val second = progressiveMenuMaterialTint(colors, role, palette, cool)
            (first.copy(alpha = 1f) != second.copy(alpha = 1f)) shouldBe true
            for (tint in listOf(first, second)) {
                (tint.alpha <= 0.94f) shouldBe true
                (tint.alpha <= 229f / 255f) shouldBe true
                for (source in listOf(Color.Black, Color.White)) {
                    val painted = tint.compositeOver(source)
                    val control = colors.surfaceMuted.compositeOver(painted)
                    for (background in listOf(painted, control)) {
                        (AmbientColorPolicy.contrast(background, colors.foreground) >= 4.5f) shouldBe true
                        (AmbientColorPolicy.contrast(background, colors.secondary) >= 4.5f) shouldBe true
                    }
                }
            }
        }
    }

    @Test
    fun `floating menu paint protects nested controls across theme modes`() {
        val bases = listOf(
            defaultSkinPalette(isLight = true),
            defaultSkinPalette(isLight = false),
            defaultSkinPalette(false, AppTheme.PROGRESSIVE_BLUR, darkColorScheme(), amoled = true),
        )
        for (base in bases) {
            val roles = AmbientColorPolicy.applyTo(base, AmbientPalette(), base.canvas.luminance() > 0.5f)
            for (role in listOf(ProgressiveBackdropRole.MENU, ProgressiveBackdropRole.MODAL)) {
                for (context in listOf(Color.Black, Color.White, Color.Red, Color.Blue)) {
                    val tint = progressiveMenuMaterialTint(roles, role, AmbientPalette(), context)
                    for (source in listOf(Color.Black, Color.White)) {
                        val background = tint.compositeOver(source)
                        val nested = roles.surfaceMuted.compositeOver(background)
                        for (painted in listOf(background, nested)) {
                            (AmbientColorPolicy.contrast(painted, roles.foreground) >= 4.5f) shouldBe true
                            (AmbientColorPolicy.contrast(painted, roles.secondary) >= 4.5f) shouldBe true
                        }
                    }
                }
            }
        }
    }

    @Test
    fun `amoled detail atmosphere follows hero scroll and never restarts below it`() {
        val base = defaultSkinPalette(false, AppTheme.PROGRESSIVE_BLUR, darkColorScheme(), amoled = true)
        val palette = AmbientPalette(Color.Red, Color.Yellow)
        val fractions = listOf(0, 250, 500, 750, 1000).map {
            AmbientColorPolicy.detailsAtmosphereFraction(0, it, 1000, false)
        }
        fractions shouldBe listOf(0f, 0.25f, 0.5f, 0.75f, 1f)
        val stops = fractions.map { AmbientColorPolicy.detailsAtmosphereColor(base, palette, it) }
        val cachedStops = AmbientColorPolicy.detailsCanvasStops(base, palette)
        fractions.map { AmbientColorPolicy.detailsAtmosphereColor(base.canvas, cachedStops, it) } shouldBe stops
        stops.last() shouldBe Color.Black
        AmbientColorPolicy.detailsAtmosphereFraction(1, 0, 1000, false) shouldBe 1f
        AmbientColorPolicy.detailsAtmosphereFraction(0, 0, 1000, true) shouldBe 1f
        AmbientColorPolicy.detailsToolbarTint(base, palette, 1f).copy(alpha = 1f) shouldBe Color.Black
    }

    @Test
    fun `work details retain artwork color through the viewport with accessible shared materials`() {
        val bases = listOf(
            defaultSkinPalette(isLight = true),
            defaultSkinPalette(isLight = false),
            defaultSkinPalette(false, AppTheme.PROGRESSIVE_BLUR, darkColorScheme(), amoled = true),
        )
        val hues = listOf(Color.Red, Color.Blue, Color.Yellow, Color.Cyan, Color.Magenta, Color.White)
        for (base in bases) {
            val light = base.canvas.luminance() > 0.5f
            val roles = AmbientColorPolicy.applyTo(base, AmbientPalette(), light)
            AmbientColorPolicy.detailsCanvasStops(base, AmbientPalette()) shouldBe emptyList()
            for (hue in hues) {
                val palette = AmbientPalette(hue, hue)
                val stops = AmbientColorPolicy.detailsCanvasStops(base, palette)
                stops.size shouldBe 3
                for (stop in stops) {
                    val surface = roles.surface.compositeOver(stop)
                    val muted = roles.surfaceMuted.compositeOver(stop)
                    val nested = roles.surfaceMuted.compositeOver(surface)
                    for (background in listOf(stop, surface, muted, nested)) {
                        (AmbientColorPolicy.contrast(background, roles.foreground) >= 4.5f) shouldBe true
                        (AmbientColorPolicy.contrast(background, roles.secondary) >= 4.5f) shouldBe true
                    }
                }
                if (base.isAmoledDark) {
                    stops.last() shouldBe Color.Black
                } else if (hue != Color.White || !light) {
                    (stops.last() != base.canvas) shouldBe true
                }
            }
            val warm = AmbientColorPolicy.detailsCanvasStops(base, AmbientPalette(Color.Red, Color.Red))
            val cool = AmbientColorPolicy.detailsCanvasStops(base, AmbientPalette(Color.Blue, Color.Blue))
            (warm[1] != cool[1]) shouldBe true
        }
    }

    @Test
    fun `isolated work atmosphere accepts only its own cover`() {
        val state = AmbientArtworkState(onlyArtworkKey = "current")
        state.reserve("recommendation") shouldBe false
        state.reserve("current") shouldBe true
        state.complete("current", listOf(Color.Red))
        state.palette shouldBe AmbientPalette(Color.Red, Color.Red)
        AmbientArtworkState(onlyArtworkKey = "next").palette shouldBe AmbientPalette()
    }

    @Test
    fun `Material uses opaque references from the same neutral pigments`() {
        val base = defaultSkinPalette(false, AppTheme.PROGRESSIVE_BLUR, darkColorScheme(), amoled = true)
        val materialBase = DefaultAmoledPalette.applyTo(darkColorScheme())
        val roles = AmbientColorPolicy.applyTo(base, AmbientPalette(Color.Red, Color.Blue), light = false)
        val material = AmbientColorPolicy.applyToMaterial(materialBase, roles)
        roles.canvas shouldBe Color.Black
        material.background shouldBe Color.Black
        material.surfaceContainerLow shouldBe roles.surface.compositeOver(roles.canvas)
        material.surfaceContainerHigh shouldBe roles.surfaceMuted.compositeOver(roles.canvas)
        material.surfaceContainerHighest shouldBe roles.surfaceElevated.compositeOver(roles.canvas)
        material.primary shouldBe materialBase.primary
        material.error shouldBe materialBase.error
        material.onSurface shouldBe materialBase.onSurface
    }
}
