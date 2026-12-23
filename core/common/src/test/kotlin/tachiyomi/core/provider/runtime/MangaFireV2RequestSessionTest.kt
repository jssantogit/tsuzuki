package tachiyomi.core.provider.runtime

import io.kotest.matchers.shouldBe
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.jupiter.api.Test
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class MangaFireV2RequestSessionTest {
    private val key = ByteArray(32) { it.toByte() }

    @Test
    fun `authenticates a bounded GET target with invocation material and changes at period boundary`() {
        var time = 599L
        val session = MangaFireV2RequestSession("fixture", key, key) { time }
        val request = ProviderHttpRequest(
            ProviderHttpMethod.GET,
            "https://mangafire.to/api/v2/titles?keyword=Fixture&languages%5B%5D=en&page=1&limit=20",
        )
        val signed = session.authenticate(request).url.toHttpUrl()
        val expectedMac = Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal("0\n/api/v2/titles?keyword=Fixture&languages%5B%5D=en&page=1&limit=20".encodeToByteArray())
        }
        val expected = Base64.getUrlEncoder().withoutPadding().encodeToString(expectedMac).take(16)
        signed.queryParameter("vrf") shouldBe "fixture.0.$expected"
        signed.encodedPath shouldBe "/api/v2/titles"
        signed.queryParameter("languages[]") shouldBe "en"

        time = 600L
        val next = session.authenticate(request).url.toHttpUrl()
        next.queryParameter("vrf")?.startsWith("fixture.1.") shouldBe true
        (next.queryParameter("vrf") != signed.queryParameter("vrf")) shouldBe true
    }

    @Test
    fun `never signs foreign legacy redirected or pre-signed targets`() {
        val session = MangaFireV2RequestSession("fixture", key, key) { 0 }
        val rejected = listOf(
            "https://example.invalid/api/v2/titles",
            "http://mangafire.to/api/v2/titles",
            "https://mangafire.to:444/api/v2/titles",
            "https://mangafire.to/api/titles",
            "https://mangafire.to/api/v2/titles?vrf=other",
            "https://mangafire.to/api/v2/titles?page=1&page=2",
            "https://mangafire.to/api/v2/titles/work/volumes",
            "https://mangafire.to/api/v2/titles/work%2Fother",
            "https://mangafire.to/api/v2/titles#fragment",
        )
        rejected.forEach { url ->
            runCatching { session.authenticate(ProviderHttpRequest(ProviderHttpMethod.GET, url)) }
                .isFailure shouldBe true
        }
        runCatching {
            session.authenticate(
                ProviderHttpRequest(ProviderHttpMethod.POST, "https://mangafire.to/api/v2/titles"),
            )
        }.isFailure shouldBe true
    }
}
