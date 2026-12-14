package tachiyomi.core.provider.runtime

import io.kotest.matchers.shouldBe
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.Test

class MangaAllHttpDiagnosticRouteTest {
    @Test
    fun `closed route labels distinguish reviewed operations`() {
        val routes = mapOf(
            "https://api.mangadex.org/manga?title=fixture" to ProviderMangaAllHttpOperation.SEARCH,
            "https://api.mangadex.org/manga/11111111-2222-4333-8444-555555555555" to
                ProviderMangaAllHttpOperation.DETAIL,
            "https://api.mangadex.org/chapter?limit=12" to ProviderMangaAllHttpOperation.INVENTORY,
            "https://api.mangadex.org/at-home/server/11111111-2222-4333-8444-555555555555" to
                ProviderMangaAllHttpOperation.READER_ACCESS,
            "https://atsu.moe/collections/manga/documents/search?q=fixture" to ProviderMangaAllHttpOperation.SEARCH,
            "https://atsu.moe/api/manga/page?id=fixture" to ProviderMangaAllHttpOperation.DETAIL,
            "https://atsu.moe/api/manga/allChapters?mangaId=fixture" to ProviderMangaAllHttpOperation.INVENTORY,
            "https://atsu.moe/api/read/chapter?mangaId=fixture" to ProviderMangaAllHttpOperation.READER_ACCESS,
            "https://www.webtoons.com/es/search?keyword=fixture" to ProviderMangaAllHttpOperation.SEARCH,
            "https://www.webtoons.com/en/action/fixture/list?title_no=1" to ProviderMangaAllHttpOperation.INVENTORY,
            "https://www.webtoons.com/en/action/fixture/episode-1/viewer?episode_no=1" to
                ProviderMangaAllHttpOperation.READER_ACCESS,
        )
        for ((url, operation) in routes) {
            val parsed = url.toHttpUrl()
            MangaAllHttpDiagnosticRoute.operation("app.tsuzuki.mangaall", ProviderHttpMethod.GET, parsed) shouldBe
                operation
            MangaAllHttpDiagnosticRoute.operation("org.example.other", ProviderHttpMethod.GET, parsed) shouldBe null
            MangaAllHttpDiagnosticRoute.operation("app.tsuzuki.mangaall", ProviderHttpMethod.POST, parsed) shouldBe null
            MangaAllHttpDiagnosticRoute.operation(
                "app.tsuzuki.mangaall",
                ProviderHttpMethod.GET,
                parsed.newBuilder().host("example.org").build(),
            ) shouldBe null
        }
    }
}
