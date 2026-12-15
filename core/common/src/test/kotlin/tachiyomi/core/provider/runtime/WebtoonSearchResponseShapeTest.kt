package tachiyomi.core.provider.runtime

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class WebtoonSearchResponseShapeTest {

    @Test
    fun `document diagnostics distinguish inventory and viewer prerequisites`() {
        val inventory = ProviderMangaAllHttpOperation.INVENTORY
        val viewer = ProviderMangaAllHttpOperation.READER_ACCESS
        val identity = "<link rel='canonical' href='https://example.invalid/work'>"
        WebtoonDocumentResponseShape.inspect(identity, ProviderMangaAllHttpOperation.SEARCH) shouldBe null
        WebtoonDocumentResponseShape.inspect("", inventory) shouldBe ProviderWebtoonDocumentShape.EMPTY
        WebtoonDocumentResponseShape.inspect("<html>unknown</html>", inventory) shouldBe
            ProviderWebtoonDocumentShape.INVENTORY_NO_IDENTITY_MARKER
        WebtoonDocumentResponseShape.inspect(identity, inventory) shouldBe
            ProviderWebtoonDocumentShape.INVENTORY_NO_EPISODE_MARKER
        WebtoonDocumentResponseShape.inspect(identity + "<li data-episode-no='1'>", inventory) shouldBe
            ProviderWebtoonDocumentShape.INVENTORY_MARKERS_PRESENT
        WebtoonDocumentResponseShape.inspect("<div id='_imageList'>", viewer) shouldBe
            ProviderWebtoonDocumentShape.VIEWER_NO_IDENTITY_MARKER
        WebtoonDocumentResponseShape.inspect(identity, viewer) shouldBe
            ProviderWebtoonDocumentShape.VIEWER_NO_IMAGE_CONTAINER
        WebtoonDocumentResponseShape.inspect(identity + "<div id='_imageList'>", viewer) shouldBe
            ProviderWebtoonDocumentShape.VIEWER_NO_IMAGE_URL_MARKER
        WebtoonDocumentResponseShape.inspect(identity + "<div id='_imageList'><img data-url='x'>", viewer) shouldBe
            ProviderWebtoonDocumentShape.VIEWER_MARKERS_PRESENT
        WebtoonDocumentResponseShape.inspect("한".repeat(70_000), viewer) shouldBe
            ProviderWebtoonDocumentShape.UTF8_BYTES_OVER_192K
    }

    @Test
    fun `classifies parser prerequisites without keeping HTML or URLs`() {
        WebtoonSearchResponseShape.inspect("") shouldBe ProviderWebtoonSearchShape.EMPTY
        WebtoonSearchResponseShape.inspect("<HTML><body>unrecognized</body></HTML>") shouldBe
            ProviderWebtoonSearchShape.HTML_WITHOUT_MARKERS
        for (marker in listOf("webtoon_list", "SEARCH_RESULT")) {
            WebtoonSearchResponseShape.inspect("<div class='$marker'></div>") shouldBe
                ProviderWebtoonSearchShape.EXPECTED_MARKERS
        }
        for (marker in listOf("search_none", "NO_RESULT")) {
            WebtoonSearchResponseShape.inspect("<div class='$marker'></div>") shouldBe
                ProviderWebtoonSearchShape.NO_RESULT_MARKERS
        }
        WebtoonSearchResponseShape.inspect("<div class='webtoon_list search_none'></div>") shouldBe
            ProviderWebtoonSearchShape.MIXED_RESULT_MARKERS
        WebtoonSearchResponseShape.inspect("""{"status":"ok"}""") shouldBe
            ProviderWebtoonSearchShape.OTHER_WITHOUT_MARKERS
        val wide = "<html>search_result" + "한".repeat(70_000) + "</html>"
        (wide.length < ProviderHttpProtocol.MAX_RESPONSE_BODY_CHARS) shouldBe true
        WebtoonSearchResponseShape.inspect(wide) shouldBe ProviderWebtoonSearchShape.UTF8_BYTES_OVER_192K
    }
}
