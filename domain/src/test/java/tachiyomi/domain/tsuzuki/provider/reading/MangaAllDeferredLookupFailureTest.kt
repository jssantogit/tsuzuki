package tachiyomi.domain.tsuzuki.provider.reading

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class MangaAllDeferredLookupFailureTest {

    @Test
    fun `only matching closed zero-network terminal failure can preserve independent rows`() {
        for ((code, status) in listOf(
            ProviderLookupFailureCode.CHALLENGE_BLOCKED to 403,
            ProviderLookupFailureCode.HTTP_ERROR to 429,
            ProviderLookupFailureCode.INVALID_RESPONSE to null,
            ProviderLookupFailureCode.UNCLASSIFIED_ERROR to null,
        )) {
            val error = ProviderError(
                ProviderErrorCode.SOURCE_READ_ERROR,
                retryable = false,
                sourceFailureCode = code,
                httpStatus = status,
            )
            val raw = """{"v":2,"remaining":{},"facet":"en","failure":{"code":"$code","status":$status}}"""
            fun matches(value: String, facet: String? = "en", failure: ProviderError = error) =
                MangaAllDeferredLookupFailure.matches(ProviderCursor(value), facet, failure)
            matches(raw) shouldBe true
            matches(raw, facet = "es") shouldBe false
            matches(raw, facet = null) shouldBe false
            matches(raw.replace("{}", """{"mangadex":"next"}""")) shouldBe false
            matches(raw.replace("\"v\":2", "\"v\":3")) shouldBe false
            matches(raw, failure = error.copy(code = ProviderErrorCode.MALFORMED_RESULT)) shouldBe false
            matches(raw, failure = error.copy(httpStatus = 500)) shouldBe false
            matches(raw.dropLast(1)) shouldBe false
            MangaAllDeferredLookupFailure.matches(null, "en", error) shouldBe false
        }
    }
}
