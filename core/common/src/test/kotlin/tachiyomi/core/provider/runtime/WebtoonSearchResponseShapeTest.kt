package tachiyomi.core.provider.runtime

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class WebtoonSearchResponseShapeTest {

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
