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
    fun `exact public identity diagnostics distinguish regional-only references from wrong work and episode`() {
        val inventory = ProviderMangaAllHttpOperation.INVENTORY
        val viewer = ProviderMangaAllHttpOperation.READER_ACCESS
        val work = "/en/fantasy/fixture"
        val list = "$work/list?title_no=3349"
        val regional = "https://usw.webtoons.com"
        val desktop = "https://www.webtoons.com"
        fun canonical(url: String) = "<link rel='canonical' href='$url'>"
        fun listShape(html: String) = WebtoonDocumentResponseShape.inspect(html, inventory, "$work/list", "3349")
        val rows = "<li data-episode-no='1'>"
        listShape(canonical(regional + list) + rows) shouldBe
            ProviderWebtoonDocumentShape.INVENTORY_REGIONAL_REFERENCE_ONLY
        listShape(canonical(desktop + list) + rows) shouldBe ProviderWebtoonDocumentShape.INVENTORY_MARKERS_PRESENT
        listShape(canonical(list) + rows) shouldBe ProviderWebtoonDocumentShape.INVENTORY_MARKERS_PRESENT
        listShape(canonical(regional + list) + canonical(desktop + list) + rows) shouldBe
            ProviderWebtoonDocumentShape.INVENTORY_MARKERS_PRESENT
        listShape(canonical(regional + list.replace("3349", "3350")) + rows) shouldBe
            ProviderWebtoonDocumentShape.INVENTORY_IDENTITY_MISMATCH
        listShape(canonical("https://usw.webtoons.com.evil.invalid" + list) + rows) shouldBe
            ProviderWebtoonDocumentShape.INVENTORY_IDENTITY_MISMATCH
        val path = "$work/episode-one/viewer"
        val query = "?title_no=3349&amp;episode_no=1"
        val images = "<div id='_imageList'><img data-url='x'>"
        fun viewerShape(html: String) = WebtoonDocumentResponseShape.inspect(html, viewer, path, "3349", "1")
        viewerShape(canonical(regional + path + query) + images) shouldBe
            ProviderWebtoonDocumentShape.VIEWER_REGIONAL_REFERENCE_ONLY
        viewerShape(canonical(desktop + path + query) + images) shouldBe
            ProviderWebtoonDocumentShape.VIEWER_MARKERS_PRESENT
        viewerShape(canonical(desktop + path + query.replace("episode_no=1", "episode_no=2")) + images) shouldBe
            ProviderWebtoonDocumentShape.VIEWER_IDENTITY_MISMATCH
        viewerShape(canonical(regional + path + query + "&amp;episode_no=2") + images) shouldBe
            ProviderWebtoonDocumentShape.VIEWER_IDENTITY_MISMATCH
    }

    @Test
    fun `regional reference without the required episode or image markers is not evidence of a domain-only failure`() {
        val work = "/en/fantasy/fixture"
        val origin = "https://usw.webtoons.com"
        val list = "<link rel='canonical' href='$origin$work/list?title_no=42'>"
        val inventory = ProviderMangaAllHttpOperation.INVENTORY
        WebtoonDocumentResponseShape.inspect(list, inventory, "$work/list", "42") shouldBe
            ProviderWebtoonDocumentShape.INVENTORY_NO_EPISODE_MARKER
        val path = "$work/episode/viewer"
        val canonical = "<link rel='canonical' href='$origin$path?title_no=42&amp;episode_no=3'>"
        val viewer = ProviderMangaAllHttpOperation.READER_ACCESS
        fun shape(html: String) = WebtoonDocumentResponseShape.inspect(html, viewer, path, "42", "3")
        shape(canonical) shouldBe ProviderWebtoonDocumentShape.VIEWER_NO_IMAGE_CONTAINER
        shape(canonical + "<div id='_imageList'>") shouldBe ProviderWebtoonDocumentShape.VIEWER_NO_IMAGE_URL_MARKER
        shape(canonical + "<div id='_imageList'><img data-url='image'>") shouldBe
            ProviderWebtoonDocumentShape.VIEWER_REGIONAL_REFERENCE_ONLY
        shape(canonical.replace("episode_no=3", "episode_no=4")) shouldBe
            ProviderWebtoonDocumentShape.VIEWER_IDENTITY_MISMATCH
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

    @Test
    fun `classifies explicit non-content HTML failure markers`() {
        WebtoonSearchResponseShape.inspect("<html><body>challenge-platform</body></html>") shouldBe
            ProviderWebtoonSearchShape.HTML_WITH_CHALLENGE_MARKER
        WebtoonSearchResponseShape.inspect("<html><head><meta http-equiv='refresh' content='0'></head></html>") shouldBe
            ProviderWebtoonSearchShape.HTML_WITH_REDIRECT_MARKER
        WebtoonSearchResponseShape.inspect("<html><script>location.href = '/search'</script></html>") shouldBe
            ProviderWebtoonSearchShape.HTML_WITH_REDIRECT_MARKER
        WebtoonSearchResponseShape.inspect("<html><script>location.replace('/search')</script></html>") shouldBe
            ProviderWebtoonSearchShape.HTML_WITH_REDIRECT_MARKER
        WebtoonSearchResponseShape.inspect(
            "<html><form action='/login'><input type='password'></form></html>",
        ) shouldBe ProviderWebtoonSearchShape.HTML_WITH_LOGIN_FORM_MARKER
    }

    @Test
    fun `valid search markers take priority over auxiliary HTML markers`() {
        WebtoonSearchResponseShape.inspect(
            "<html><div class='webtoon_list'></div><form><input type='password'></form></html>",
        ) shouldBe ProviderWebtoonSearchShape.EXPECTED_MARKERS
        WebtoonSearchResponseShape.inspect(
            "<html><div class='search_result'></div><script>challenge-platform</script></html>",
        ) shouldBe ProviderWebtoonSearchShape.EXPECTED_MARKERS
    }
}
