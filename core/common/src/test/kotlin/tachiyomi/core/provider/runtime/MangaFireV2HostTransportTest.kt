package tachiyomi.core.provider.runtime

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

class MangaFireV2HostTransportTest {
    private val owner = ProviderResourceOwner("org.example.reader", "invocation")
    private val resources = ProviderResourceStore()
    private val key = ByteArray(32) { it.toByte() }
    private val request = ProviderHttpRequest(ProviderHttpMethod.GET, "https://mangafire.to/api/v2/titles")

    @Test
    fun `one request per attempt and no decoding or retry of refusal`(): Unit = runBlocking {
        val requests = mutableListOf<ProviderHttpRequest>()
        val session = MangaFireV2RequestSession("fixture", key, key) { 0 }
        for (status in listOf(302, 401, 403, 404, 429)) {
            val transport = MangaFireV2HostTransport(
                owner,
                resources,
                ProviderAuthenticatedPayloadDecoder(owner, resources),
                session,
            ) {
                requests += it
                ProviderBinaryApiResponse(status)
            }
            transport.request(request) shouldBe ProviderHttpResponse(status, "")
        }
        requests.size shouldBe 5
        (requests.all { it.url.contains("vrf=") }) shouldBe true
    }

    @Test
    fun `releases successful or rejected payload handles`(): Unit = runBlocking {
        val session = MangaFireV2RequestSession("fixture", key, key) { 0 }
        val handle = resources.put(owner, ProviderResourceKind.BINARY, """{"data":[]}""".encodeToByteArray())
        val transport = MangaFireV2HostTransport(
            owner,
            resources,
            ProviderAuthenticatedPayloadDecoder(owner, resources),
            session,
        ) { ProviderBinaryApiResponse(200, handle) }
        transport.request(request) shouldBe ProviderHttpResponse(200, """{"data":[]}""")
        runCatching { resources.read(owner, handle) }.isFailure shouldBe true

        val invalid = resources.put(owner, ProviderResourceKind.BINARY, byteArrayOf(1, 2, 3))
        val rejected = MangaFireV2HostTransport(
            owner,
            resources,
            ProviderAuthenticatedPayloadDecoder(owner, resources),
            session,
        ) { ProviderBinaryApiResponse(200, invalid, encrypted = true) }
        runCatching { rejected.request(request) }.isFailure shouldBe true
        runCatching { resources.read(owner, invalid) }.isFailure shouldBe true
    }
}
