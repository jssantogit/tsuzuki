package eu.kanade.presentation.theme.ambient

import androidx.compose.material3.darkColorScheme
import androidx.compose.ui.graphics.Color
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
    fun `stored legacy and unknown presets resolve safely without changing independent preferences`() {
        val store = InMemoryPreferenceStore()
        val raw = store.getString("pref_app_theme", "")
        val preferences = UiPreferences(store)
        preferences.themeDarkAmoled.set(true)
        preferences.workCardCornerRadius.set(16)

        (AppTheme.entries.filter { it.titleRes == null }.map { it.name } + "INVALID").forEach { retired ->
            raw.set(retired)
            preferences.appTheme.get() shouldBe AppTheme.DEFAULT
        }

        preferences.appTheme.set(AppTheme.PROGRESSIVE_BLUR)
        raw.get() shouldBe "PROGRESSIVE_BLUR"
        UiPreferences(store).appTheme.get() shouldBe AppTheme.PROGRESSIVE_BLUR
        preferences.themeDarkAmoled.get() shouldBe true
        preferences.workCardCornerRadius.get() shouldBe 16
        preferences.appTheme.set(AppTheme.MONET)
        raw.get() shouldBe "DEFAULT"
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
    fun `ambient colors preserve contrast and AMOLED black while leaving shared roles untouched`() {
        val palette = AmbientPalette(Color.Red, Color.Blue)
        listOf(true, false).forEach { light ->
            val base = defaultSkinPalette(isLight = light)
            val toned = AmbientColorPolicy.applyTo(base, palette, light)
            toned.foreground shouldBe base.foreground
            toned.secondary shouldBe base.secondary
            toned.accent shouldBe base.accent
            toned.onAccent shouldBe base.onAccent
            toned.outline shouldBe base.outline
            (toned.canvasGradient.size == 3) shouldBe true
            (toned.canvasGradient.first() != base.canvas) shouldBe true
            (toned.canvasGradient + listOf(toned.surface, toned.surfaceMuted)).forEach { background ->
                (AmbientColorPolicy.contrast(background, toned.foreground) >= 4.5f) shouldBe true
                (AmbientColorPolicy.contrast(background, toned.secondary) >= 4.5f) shouldBe true
            }
        }
        val base = defaultSkinPalette(
            isLight = false,
            appTheme = AppTheme.PROGRESSIVE_BLUR,
            scheme = darkColorScheme(),
            amoled = true,
        )
        val neutral = AmbientColorPolicy.applyTo(base, AmbientPalette(), light = false)
        neutral.canvas shouldBe Color.Black
        neutral.surface shouldBe base.surface
        neutral.surfaceMuted shouldBe base.surfaceMuted
        neutral.surfaceElevated shouldBe base.surfaceElevated
        neutral.groupedSurfaceGradient shouldBe listOf(DefaultAmoledPalette.SurfaceGradientStart, base.surface)

        val toned = AmbientColorPolicy.applyTo(base, palette, light = false)
        toned.canvas shouldBe Color.Black
        toned.canvasGradient.size shouldBe 3
        toned.canvasGradient.last() shouldBe Color.Black
        (toned.canvasGradient.first() != Color.Black) shouldBe true
        toned.isAmoledDark shouldBe true
        (toned.surface != base.surface) shouldBe true
        (toned.surfaceMuted != base.surfaceMuted) shouldBe true
        (toned.surfaceElevated != base.surfaceElevated) shouldBe true
        toned.groupedSurfaceGradient.size shouldBe 2
        toned.groupedSurfaceGradient.last() shouldBe toned.surface
        (toned.groupedSurfaceGradient.first() != DefaultAmoledPalette.SurfaceGradientStart) shouldBe true
        val backgrounds = listOf(
            toned.canvas,
            toned.canvasGradient.first(),
            toned.canvasGradient[1],
            toned.canvasGradient.last(),
            toned.surface,
            toned.surfaceMuted,
            toned.surfaceElevated,
        ) + toned.groupedSurfaceGradient
        backgrounds.forEach { background ->
            (AmbientColorPolicy.contrast(background, toned.foreground) >= 4.5f) shouldBe true
            (AmbientColorPolicy.contrast(background, toned.secondary) >= 4.5f) shouldBe true
        }
        (toned.surface.luminance() < toned.surfaceMuted.luminance()) shouldBe true
        (toned.surfaceMuted.luminance() < toned.surfaceElevated.luminance()) shouldBe true

        val materialBase = DefaultAmoledPalette.applyTo(darkColorScheme())
        val materialNeutral = AmbientColorPolicy.applyToMaterial(materialBase, AmbientPalette())
        materialNeutral shouldBe materialBase
        val materialToned = AmbientColorPolicy.applyToMaterial(materialBase, palette)
        materialToned.surfaceContainerLow shouldBe toned.surface
        materialToned.surfaceContainer shouldBe toned.surface
        materialToned.surfaceContainerHigh shouldBe toned.surfaceMuted
        materialToned.surfaceContainerHighest shouldBe toned.surfaceElevated
        materialToned.surfaceVariant shouldBe toned.surface
        materialToned.surfaceBright shouldBe toned.surfaceElevated
        materialToned.surfaceVariant shouldBe toned.surface
        materialToned.surfaceDim shouldBe materialBase.surfaceDim
        materialToned.surfaceContainerLowest shouldBe materialBase.surfaceContainerLowest
        materialToned.outlineVariant shouldBe materialBase.outlineVariant
        materialToned.surfaceDim shouldBe materialBase.surfaceDim
        materialToned.surfaceContainerLowest shouldBe materialBase.surfaceContainerLowest
        materialToned.outlineVariant shouldBe materialBase.outlineVariant
        materialToned.background shouldBe materialBase.background
        materialToned.surface shouldBe materialBase.surface
        materialToned.primary shouldBe materialBase.primary
        materialToned.error shouldBe materialBase.error
        materialToned.onSurface shouldBe materialBase.onSurface
        materialToned.onSurfaceVariant shouldBe materialBase.onSurfaceVariant
    }
}
