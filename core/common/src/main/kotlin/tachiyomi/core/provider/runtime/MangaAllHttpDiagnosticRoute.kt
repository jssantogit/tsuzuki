package tachiyomi.core.provider.runtime

import okhttp3.HttpUrl

/** Closed content-free labels for public reading adapter requests. This is not a network grant. */
internal object MangaAllHttpDiagnosticRoute {
    private val mangaDexId = "[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}"
    private val mangaDexDetail = Regex("/manga/$mangaDexId")
    private val mangaDexReader = Regex("/(?:chapter|at-home/server)/$mangaDexId")
    private val webtoonSearch = Regex("/(?:en|es)/search")
    private val webtoonList = Regex("/(?:en|es)/[a-z0-9_-]{1,96}/[a-z0-9_-]{1,96}/list")
    private val webtoonViewer = Regex("/(?:en|es)/(?:[a-z0-9_-]{1,96}/){3}viewer")
    private val mangaDotId = "[1-9][0-9]{0,15}"
    private val mangaDotDetail = Regex("/api/manga/$mangaDotId")
    private val mangaDotInventory = Regex("/api/manga/$mangaDotId/chapters/list")
    private val mangaDotReader = Regex("/api/(?:uploads|chapters)/$mangaDotId/images")
    private val mangaFireSlug = "[a-zA-Z0-9_-]{1,128}"
    private val mangaFireDetail = Regex("/api(?:/v2)?/titles/$mangaFireSlug")
    private val mangaFireInventory = Regex("/api(?:/v2)?/titles/$mangaFireSlug/chapters")
    private val mangaFireReader = Regex("/api(?:/v2)?/chapters/$mangaFireSlug")

    fun operation(
        providerId: String,
        method: ProviderHttpMethod,
        url: HttpUrl,
    ): ProviderMangaAllHttpOperation? {
        if (providerId != "app.tsuzuki.mangaall" || url.scheme != "https" || url.port != 443) return null
        MangaBallResponseProjection.operation(providerId, method, url)?.let { return it }
        val path = url.encodedPath
        if (method == ProviderHttpMethod.POST && url.host == "official-website-api.webcomicsapp.com") {
            return when (path) {
                "/api/web/v4/book/search" -> ProviderMangaAllHttpOperation.SEARCH
                "/api/web/v4/book/info" -> ProviderMangaAllHttpOperation.DETAIL
                "/api/web/v4/book/chapter/list" -> ProviderMangaAllHttpOperation.INVENTORY
                "/api/web/v4/book/chapter/detail" -> ProviderMangaAllHttpOperation.READER_ACCESS
                else -> null
            }
        }
        if (method != ProviderHttpMethod.GET) return null
        return when (url.host) {
            "api.mangadex.org" -> when {
                path == "/manga" -> ProviderMangaAllHttpOperation.SEARCH
                mangaDexDetail.matches(path) -> ProviderMangaAllHttpOperation.DETAIL
                path == "/chapter" -> ProviderMangaAllHttpOperation.INVENTORY
                mangaDexReader.matches(path) -> ProviderMangaAllHttpOperation.READER_ACCESS
                else -> null
            }
            "atsu.moe" -> when (path) {
                "/collections/manga/documents/search" -> ProviderMangaAllHttpOperation.SEARCH
                "/api/manga/page" -> ProviderMangaAllHttpOperation.DETAIL
                "/api/manga/allChapters" -> ProviderMangaAllHttpOperation.INVENTORY
                "/api/read/chapter" -> ProviderMangaAllHttpOperation.READER_ACCESS
                else -> null
            }
            "www.webtoons.com" -> when {
                webtoonSearch.matches(path) -> ProviderMangaAllHttpOperation.SEARCH
                webtoonList.matches(path) -> ProviderMangaAllHttpOperation.INVENTORY
                webtoonViewer.matches(path) -> ProviderMangaAllHttpOperation.READER_ACCESS
                else -> null
            }
            "mangadot.net" -> when {
                path == "/api/search" -> ProviderMangaAllHttpOperation.SEARCH
                mangaDotInventory.matches(path) -> ProviderMangaAllHttpOperation.INVENTORY
                mangaDotReader.matches(path) -> ProviderMangaAllHttpOperation.READER_ACCESS
                mangaDotDetail.matches(path) -> ProviderMangaAllHttpOperation.DETAIL
                else -> null
            }
            "mangafire.to" -> when {
                path == "/api/titles" || path == "/api/v2/titles" -> ProviderMangaAllHttpOperation.SEARCH
                mangaFireInventory.matches(path) -> ProviderMangaAllHttpOperation.INVENTORY
                mangaFireReader.matches(path) -> ProviderMangaAllHttpOperation.READER_ACCESS
                mangaFireDetail.matches(path) -> ProviderMangaAllHttpOperation.DETAIL
                else -> null
            }
            else -> null
        }
    }
}
