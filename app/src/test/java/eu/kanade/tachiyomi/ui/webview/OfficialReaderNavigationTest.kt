package eu.kanade.tachiyomi.ui.webview

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class OfficialReaderNavigationTest {
    private val site = OfficialReaderSite.KAGANE

    @Test
    fun `only reviewed Kagane HTTPS entry routes are accepted`() {
        for (url in listOf(
            "https://kagane.moe/",
            "https://kagane.moe/series/fixture",
            "https://kagane.moe/series/fixture-series/reader/book",
        )) {
            site.allowsEntry(url) shouldBe true
        }
        for (url in listOf(
            "http://kagane.moe/",
            "https://kagane.moe.evil.test/",
            "https://kagane.moe@evil.test/",
            "https://user@kagane.moe/",
            "https://kagane.moe:8443/",
            "https://kagane.moe/series/../reader/book",
            "https://kagane.moe/series/a/reader/%2f",
            "https://kagane.moe/series/a/reader/b?secret=1",
            "https://kagane.moe/series/a/reader/b#fragment",
            "https://kagane.moe/api/v2/series/a",
            "file:///data/local/tmp",
            "javascript:alert(1)",
        )) {
            site.allowsEntry(url) shouldBe false
        }
    }

    @Test
    fun `navigation permits same-origin browser interactions but refuses foreign top-level destinations`() {
        site.allowsNavigation("https://kagane.moe/search?q=Fixture") shouldBe true
        site.allowsNavigation("https://kagane.moe/series/a/reader/b#page=2") shouldBe true
        site.allowsNavigation("https://kagane.net/") shouldBe false
        site.allowsNavigation("https://other.invalid/") shouldBe false
        site.allowsNavigation("http://kagane.moe/") shouldBe false
        site.allowsNavigation("https://user:pass@kagane.moe/") shouldBe false
        site.allowsNavigation("https://kagane.moe:8443/") shouldBe false
        site.allowsNavigation("https://kagane.moe.evil.test/") shouldBe false
        OfficialReaderSite.fromIntentValue("KAGANE") shouldBe site
        OfficialReaderSite.fromIntentValue("unknown") shouldBe null
        OfficialReaderSite.fromIntentValue(null) shouldBe null
    }
}
