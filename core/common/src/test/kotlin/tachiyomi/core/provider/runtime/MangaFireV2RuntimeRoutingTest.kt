package tachiyomi.core.provider.runtime

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Test

class MangaFireV2RuntimeRoutingTest {
    private val owner = ProviderResourceOwner("app.tsuzuki.mangaall", "runtime-fixture")
    private val key = ByteArray(32) { it.toByte() }
    private val url = "https://mangafire.to/api/v2/titles?keyword=Fixture"
    private val request = ProviderHttpRequest(ProviderHttpMethod.GET, url)

    @Test
    fun `existing encoded HTTP request reaches signed binary path with supplied material`(): Unit = runBlocking {
        var sources = 0
        val seen = mutableListOf<String?>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request()
            seen += request.url.queryParameter("vrf")
            val status = if (seen.size == 1) 200 else 403
            Response.Builder()
                .request(request)
                .protocol(Protocol.HTTP_1_1)
                .code(status)
                .message("Fixture")
                .body("""{"data":[]}""".toResponseBody())
                .build()
        }.build()
        val resources = ProviderResourceStore()
        val source = MangaFireV2MaterialSource {
            sources++
            MangaFireV2SessionMaterial("fixture", key, key)
        }
        val broker = DefaultProviderHttpHostService(
            owner = owner,
            resources = resources,
            policy = ProviderNetworkPolicy(allowedOrigins = setOf("https://mangafire.to")),
            cookieJar = ProviderHttpSessionStore().cookieJar(owner.providerId),
            baseClient = client,
            mangaFireV2Enabled = true,
            mangaFireV2MaterialSource = source,
        )
        try {
            ProviderHttpProtocol.decodeResponse(broker.requestEncoded(request)) shouldBe
                ProviderHttpResponse(200, """{"data":[]}""")
            broker.request(request) shouldBe ProviderHttpResponse(403, "")
            sources shouldBe 1
            seen.size shouldBe 2
            seen.all { it?.startsWith("fixture.") == true } shouldBe true
            resources.releaseInvocation(owner) shouldBe 0
        } finally {
            broker.close()
        }
    }

    @Test
    fun `missing session fails without network and legacy path stays unchanged`(): Unit = runBlocking {
        var network = 0
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            network++
            Response.Builder()
                .request(chain.request())
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("Fixture")
                .body("legacy".toResponseBody())
                .build()
        }.build()
        val broker = DefaultProviderHttpHostService(
            owner = owner,
            resources = ProviderResourceStore(),
            policy = ProviderNetworkPolicy(allowedOrigins = setOf("https://mangafire.to")),
            cookieJar = ProviderHttpSessionStore().cookieJar(owner.providerId),
            baseClient = client,
            mangaFireV2Enabled = true,
        )
        try {
            runCatching { broker.requestEncoded(request) }.isFailure shouldBe true
            network shouldBe 0
            broker.request(
                ProviderHttpRequest(ProviderHttpMethod.GET, "https://mangafire.to/api/titles"),
            ) shouldBe ProviderHttpResponse(200, "legacy")
            network shouldBe 1
        } finally {
            broker.close()
        }
    }
}
