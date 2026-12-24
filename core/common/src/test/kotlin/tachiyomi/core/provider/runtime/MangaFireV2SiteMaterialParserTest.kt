package tachiyomi.core.provider.runtime

import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import org.junit.jupiter.api.Test

class MangaFireV2SiteMaterialParserTest {
    private val signingHex = "11".repeat(32)
    private val responseHex = "22".repeat(32)

    @Test
    fun `homepage parser extracts the live polyfill script URL`() {
        val html = """
            <html><script src="https://cdn.mangafire.to/assets/polyfill-ab12.js"></script></html>
        """.trimIndent()
        MangaFireV2SiteMaterialParser.scriptUrl(html) shouldBe
            "https://cdn.mangafire.to/assets/polyfill-ab12.js"
        MangaFireV2SiteMaterialParser.scriptUrl("<html></html>").shouldBeNull()
        MangaFireV2SiteMaterialParser.scriptUrl(
            """<script src="http://cdn.mangafire.to/polyfill-ab12.js"></script>""",
        ).shouldBeNull()
    }

    @Test
    fun `key payload parser builds session material from runtime hex keys`() {
        val material = MangaFireV2SiteMaterialParser.material(
            """{"prefix":"site","sign":"$signingHex","data":"$responseHex"}""",
        )
        material.shouldNotBeNull()
        val opened = material.open()
        val signed = opened.authenticate(
            ProviderHttpRequest(ProviderHttpMethod.GET, "https://mangafire.to/api/v2/titles?keyword=Fixture"),
        )
        signed.url.shouldContain("vrf=site.")
    }

    @Test
    fun `invalid or incomplete key payloads are rejected`() {
        MangaFireV2SiteMaterialParser.material("""{"prefix":"site"}""").shouldBeNull()
        MangaFireV2SiteMaterialParser.material(
            """{"prefix":"site","sign":"zz","data":"$responseHex"}""",
        ).shouldBeNull()
        MangaFireV2SiteMaterialParser.material(
            """{"prefix":"bad prefix","sign":"$signingHex","data":"$responseHex"}""",
        ).shouldBeNull()
        MangaFireV2SiteMaterialParser.isRetiredKeyBody("""{"error":"key_retired"}""") shouldBe true
        MangaFireV2SiteMaterialParser.isRetiredKeyBody("""{"data":[]}""") shouldBe false
    }

    @Test
    fun `keys page instruments the supplied script URL without embedding secrets`() {
        val page = MangaFireV2SiteMaterialParser.keysPage("https://cdn.mangafire.to/assets/polyfill-ab12.js")
        page.shouldContain("https://cdn.mangafire.to/assets/polyfill-ab12.js")
        page.shouldContain("SubtleCrypto.prototype.importKey")
        page.shouldContain("bridge.postMessage")
        page.contains(signingHex) shouldBe false
    }
}
