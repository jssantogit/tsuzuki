package eu.kanade.presentation.more.settings.screen

import eu.kanade.presentation.tsuzuki.catalog.shouldShowCatalogTitleTextFallback
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.file.Files
import java.nio.file.Path

class SettingsAppearanceCatalogClearLogoTest {

    @Test
    fun `custom catalog titles are persisted in the dedicated Appearance Catalog group`() {
        val settings = source("presentation/more/settings/screen/SettingsAppearanceScreen.kt")
        val preferences = source("domain/ui/UiPreferences.kt")

        settings shouldContain "getCatalogGroup(uiPreferences = uiPreferences)"
        settings shouldContain "title = stringResource(MR.strings.tsuzuki_appearance_catalog)"
        settings shouldContain "preference = uiPreferences.customCatalogTitles"
        settings shouldContain "testTag = \"appearance_custom_titles\""
        preferences shouldContain "getBoolean(\"tsuzuki_custom_catalog_titles\", true)"
    }

    @Test
    fun `both catalog heroes honor the setting and retain a textual fallback`() {
        val home = source("presentation/tsuzuki/home/TsuzukiHomeScreen.kt")
        val details = source("presentation/tsuzuki/detail/CanonicalDetailsHero.kt")
        val title = source("presentation/tsuzuki/catalog/CatalogClearLogoTitle.kt")

        home shouldContain
            "val customTitlesEnabled by context.appGraph.uiPreferences.customCatalogTitles.collectAsState()"
        home shouldContain "customTitlesEnabled = customTitlesEnabled"
        home shouldContain "if (!customTitlesEnabled) return@LaunchedEffect"
        home shouldContain "private fun HomeHeroTitle("
        home shouldContain "CatalogClearLogoTitle("
        home shouldContain "enabled = customTitlesEnabled"
        details shouldContain
            "val customTitlesEnabled by context.appGraph.uiPreferences.customCatalogTitles.collectAsState()"
        details shouldContain "CatalogClearLogoTitle("
        details shouldContain "identity = state.titleLogoIdentity"
        details shouldContain "enabled = customTitlesEnabled"
        title shouldContain "identity?.takeIf { enabled && it.clearLogoLookupKey() != null }"
        title shouldContain "shouldShowCatalogTitleTextFallback(resolvedLogo != null, loaded)"
        title shouldContain "text = title"
        title shouldContain "onError = { loaded = false }"
    }

    @Test
    fun `text fallback stays visible without a logo or while the image is loading and after failure`() {
        assertTrue(shouldShowCatalogTitleTextFallback(logoAvailable = false, imageLoaded = false))
        assertTrue(shouldShowCatalogTitleTextFallback(logoAvailable = false, imageLoaded = true))
        assertTrue(shouldShowCatalogTitleTextFallback(logoAvailable = true, imageLoaded = false))
        assertFalse(shouldShowCatalogTitleTextFallback(logoAvailable = true, imageLoaded = true))
    }

    private fun source(relativePath: String): String {
        val candidates = listOf(
            Path.of("src/main/java/eu/kanade/$relativePath"),
            Path.of("app/src/main/java/eu/kanade/$relativePath"),
        )
        val path = candidates.firstOrNull(Files::exists)
            ?: error("Source $relativePath was not found from ${Path.of("").toAbsolutePath()}")
        return Files.readString(path)
    }
}
