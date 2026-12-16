package tachiyomi.core.provider.runtime

/** Content-free observation of the exact code18 WEBTOON search parser boundary. */
internal object WebtoonSearchResponseShape {

    private val searchMarkers = Regex("webtoon_list|search_result", RegexOption.IGNORE_CASE)
    private val noResultMarkers = Regex("search_none|no_result", RegexOption.IGNORE_CASE)
    private val htmlMarkers = Regex("<!doctype\\s+html|<html\\b|<head\\b|<body\\b", RegexOption.IGNORE_CASE)
    private val challengeMarkers = Regex(
        "cf-chl-|challenge-platform|captcha challenge|verify you are human",
        RegexOption.IGNORE_CASE,
    )
    private val redirectMarkers = Regex(
        "<meta\\b[^>]*http-equiv\\s*=\\s*['\"]?refresh|location\\.href\\s*=|location\\.replace\\s*\\(",
        RegexOption.IGNORE_CASE,
    )
    private val loginFormMarkers = Regex(
        "<form\\b[^>]*>[\\s\\S]{0,4096}(?:type\\s*=\\s*['\"]password|name\\s*=\\s*['\"]password)",
        RegexOption.IGNORE_CASE,
    )

    fun inspect(text: String): ProviderWebtoonSearchShape = when {
        text.isEmpty() -> ProviderWebtoonSearchShape.EMPTY
        text.encodeToByteArray().size > ProviderHttpProtocol.MAX_RESPONSE_BODY_CHARS ->
            ProviderWebtoonSearchShape.UTF8_BYTES_OVER_192K
        searchMarkers.containsMatchIn(text) && noResultMarkers.containsMatchIn(text) ->
            ProviderWebtoonSearchShape.MIXED_RESULT_MARKERS
        noResultMarkers.containsMatchIn(text) -> ProviderWebtoonSearchShape.NO_RESULT_MARKERS
        searchMarkers.containsMatchIn(text) -> ProviderWebtoonSearchShape.EXPECTED_MARKERS
        htmlMarkers.containsMatchIn(text) && challengeMarkers.containsMatchIn(text) ->
            ProviderWebtoonSearchShape.HTML_WITH_CHALLENGE_MARKER
        htmlMarkers.containsMatchIn(text) && redirectMarkers.containsMatchIn(text) ->
            ProviderWebtoonSearchShape.HTML_WITH_REDIRECT_MARKER
        htmlMarkers.containsMatchIn(text) && loginFormMarkers.containsMatchIn(text) ->
            ProviderWebtoonSearchShape.HTML_WITH_LOGIN_FORM_MARKER
        htmlMarkers.containsMatchIn(text) -> ProviderWebtoonSearchShape.HTML_WITHOUT_MARKERS
        else -> ProviderWebtoonSearchShape.OTHER_WITHOUT_MARKERS
    }
}
