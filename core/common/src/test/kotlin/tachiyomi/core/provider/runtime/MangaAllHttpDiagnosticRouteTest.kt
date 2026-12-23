package tachiyomi.core.provider.runtime

import io.kotest.matchers.shouldBe
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.Test

class MangaAllHttpDiagnosticRouteTest {

    @Test
    fun `classifies MangaDot MangaFire and Webcomics public API routes`() {
        fun route(method: ProviderHttpMethod, url: String) =
            MangaAllHttpDiagnosticRoute.operation("app.tsuzuki.mangaall", method, url.toHttpUrl())

        route(ProviderHttpMethod.GET, "https://mangadot.net/api/search") shouldBe
            ProviderMangaAllHttpOperation.SEARCH
        route(ProviderHttpMethod.GET, "https://mangadot.net/api/manga/123") shouldBe
            ProviderMangaAllHttpOperation.DETAIL
        route(ProviderHttpMethod.GET, "https://mangadot.net/api/manga/123/chapters/list") shouldBe
            ProviderMangaAllHttpOperation.INVENTORY
        route(ProviderHttpMethod.GET, "https://mangadot.net/api/uploads/456/images") shouldBe
            ProviderMangaAllHttpOperation.READER_ACCESS

        route(ProviderHttpMethod.GET, "https://mangafire.to/api/titles?q=example") shouldBe
            ProviderMangaAllHttpOperation.SEARCH
        route(ProviderHttpMethod.GET, "https://mangafire.to/api/titles/example-work") shouldBe
            ProviderMangaAllHttpOperation.DETAIL
        route(ProviderHttpMethod.GET, "https://mangafire.to/api/titles/example-work/chapters") shouldBe
            ProviderMangaAllHttpOperation.INVENTORY
        route(ProviderHttpMethod.GET, "https://mangafire.to/api/chapters/chapter-123") shouldBe
            ProviderMangaAllHttpOperation.READER_ACCESS

        route(ProviderHttpMethod.GET, "https://mangafire.to/api/v2/titles?keyword=example") shouldBe
            ProviderMangaAllHttpOperation.SEARCH
        route(ProviderHttpMethod.GET, "https://mangafire.to/api/v2/titles/example-work") shouldBe
            ProviderMangaAllHttpOperation.DETAIL
        route(ProviderHttpMethod.GET, "https://mangafire.to/api/v2/titles/example-work/chapters") shouldBe
            ProviderMangaAllHttpOperation.INVENTORY
        route(ProviderHttpMethod.GET, "https://mangafire.to/api/v2/chapters/chapter-123") shouldBe
            ProviderMangaAllHttpOperation.READER_ACCESS

        route(ProviderHttpMethod.POST, "https://official-website-api.webcomicsapp.com/api/web/v4/book/search") shouldBe
            ProviderMangaAllHttpOperation.SEARCH
        route(ProviderHttpMethod.POST, "https://official-website-api.webcomicsapp.com/api/web/v4/book/info") shouldBe
            ProviderMangaAllHttpOperation.DETAIL
        route(
            ProviderHttpMethod.POST,
            "https://official-website-api.webcomicsapp.com/api/web/v4/book/chapter/list",
        ) shouldBe ProviderMangaAllHttpOperation.INVENTORY
        route(
            ProviderHttpMethod.POST,
            "https://official-website-api.webcomicsapp.com/api/web/v4/book/chapter/detail",
        ) shouldBe ProviderMangaAllHttpOperation.READER_ACCESS
    }

    @Test
    fun `does not classify other hosts methods providers or lookalike paths`() {
        fun route(providerId: String, method: ProviderHttpMethod, url: String) =
            MangaAllHttpDiagnosticRoute.operation(providerId, method, url.toHttpUrl())

        route("app.tsuzuki.other", ProviderHttpMethod.GET, "https://mangadot.net/api/search") shouldBe null
        route("app.tsuzuki.mangaall", ProviderHttpMethod.POST, "https://mangadot.net/api/search") shouldBe null
        route("app.tsuzuki.mangaall", ProviderHttpMethod.GET, "https://mangadot.net/api/manga/0") shouldBe null
        route("app.tsuzuki.mangaall", ProviderHttpMethod.GET, "https://mangafire.to/api/titles/a/extra") shouldBe null
        route("app.tsuzuki.mangaall", ProviderHttpMethod.GET, "https://mangafire.to/api/v2/titles/a/extra") shouldBe
            null
        route("app.tsuzuki.mangaall", ProviderHttpMethod.GET, "https://mangafire.to/api/v3/titles") shouldBe null
        route(
            "app.tsuzuki.mangaall",
            ProviderHttpMethod.POST,
            "https://official-website-api.webcomicsapp.com/api/web/v4/book/search/extra",
        ) shouldBe null
        route("app.tsuzuki.mangaall", ProviderHttpMethod.GET, "https://mangadot.net:444/api/search") shouldBe null
    }
}
