package tachiyomi.core.provider.runtime

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test

class MangaAllInventoryContinuationCacheTest {
    private val request = ProviderRuntimeInvocationRequest(
        protocolVersion = ProviderRuntimeProtocol.VERSION,
        invocationId = "test",
        providerId = "app.tsuzuki.mangaall",
        artifactVersionCode = 17,
        capabilityId = "reading.chapters",
        capabilityVersion = 1,
        configurationFingerprint = "configuration",
        fileName = "main.js",
        limits = ProviderRuntimeLimitsDto(),
    )
    private val http = ProviderHttpRequest(
        ProviderHttpMethod.POST,
        "https://mangaball.net/api/v1/chapter/chapter-listing-by-title-id",
        body = """{"title_id":"work"}""",
    )
    private val cursor = "b1:work:en:1234abcd:100"
    private val next = "b1:work:en:1234abcd:200"
    private val bytes = byteArrayOf(1, 2, 3)

    private fun input(cursor: String? = null) =
        """{"binding":{"providerId":"app.tsuzuki.mangaall","externalWorkId":"mangaball:work","facetId":"en"}""" +
            (cursor?.let { ""","cursor":"$it"""" } ?: "") + "}"

    private fun reply(cursor: String?) = ProviderRuntimeInvocationResponse.success(
        """{"items":[],"nextCursor":${cursor?.let { "\"$it\"" } ?: "null"}}""",
    )

    @Test
    fun `exact next cursor reuses one snapshot until terminal result`() {
        val cache = MangaAllInventoryContinuationCache()
        val first = requireNotNull(cache.open(request, input(), bytes))
        first.cachedEnvelope(http) shouldBe null
        first.capture(http, "complete inventory")
        first.complete(reply(cursor))
        requireNotNull(cache.open(request, input(), bytes)).cachedEnvelope(http) shouldBe null
        val continuation = requireNotNull(cache.open(request, input(cursor), bytes))
        continuation.cachedEnvelope(http) shouldBe "complete inventory"
        continuation.complete(reply(next))
        requireNotNull(cache.open(request, input(cursor), bytes)).cachedEnvelope(http) shouldBe null
        val terminal = requireNotNull(cache.open(request, input(next), bytes))
        terminal.cachedEnvelope(http) shouldBe "complete inventory"
        terminal.complete(reply(null))
        requireNotNull(cache.open(request, input(next), bytes)).cachedEnvelope(http) shouldBe null
    }

    @Test
    fun `does not cross artifact configuration source or language and never renews snapshot age`() {
        var now = 1_000L
        val cache = MangaAllInventoryContinuationCache { now }
        val initial = requireNotNull(cache.open(request, input(), bytes))
        initial.capture(http, "inventory")
        initial.complete(reply(cursor))
        requireNotNull(cache.open(request, input(cursor), byteArrayOf(4))).cachedEnvelope(http) shouldBe null
        requireNotNull(cache.open(request.copy(configurationFingerprint = "other"), input(cursor), bytes))
            .cachedEnvelope(http) shouldBe null
        cache.open(request.copy(capabilityId = "reading.pages"), input(cursor), bytes) shouldBe null
        cache.open(request, input(cursor).replace("mangaball:work", "mangaball:other"), bytes) shouldBe null
        now += 40_000L
        val resumed = requireNotNull(cache.open(request, input(cursor), bytes))
        resumed.cachedEnvelope(http) shouldBe "inventory"
        resumed.complete(reply(next))
        now += 5_000L
        requireNotNull(cache.open(request, input(next), bytes)).cachedEnvelope(http) shouldBe null
    }

    @Test
    fun `code18 continuation stays isolated from code17 and unreviewed future packages`() {
        val cache = MangaAllInventoryContinuationCache()
        val nextRequest = request.copy(artifactVersionCode = 18)
        val nextBytes = byteArrayOf(1, 2, 4)
        val first = requireNotNull(cache.open(nextRequest, input(), nextBytes))
        first.capture(http, "code18 inventory")
        first.complete(reply(cursor))
        requireNotNull(cache.open(request, input(cursor), bytes)).cachedEnvelope(http) shouldBe null
        requireNotNull(cache.open(nextRequest, input(cursor), nextBytes))
            .cachedEnvelope(http) shouldBe "code18 inventory"
        requireNotNull(cache.open(request.copy(artifactVersionCode = 19), input(cursor), nextBytes))
            .cachedEnvelope(http) shouldBe null
        requireNotNull(cache.open(request.copy(artifactVersionCode = 20), input(cursor), nextBytes))
            .cachedEnvelope(http) shouldBe null
        cache.open(request.copy(artifactVersionCode = 21), input(cursor), nextBytes) shouldBe null
    }

    @Test
    fun `failed or unrelated acquisition cannot publish continuation`() {
        val cache = MangaAllInventoryContinuationCache()
        val initial = requireNotNull(cache.open(request, input(), bytes))
        initial.capture(http.copy(body = """{"title_id":"foreign"}"""), "foreign")
        initial.complete(reply(cursor))
        requireNotNull(cache.open(request, input(cursor), bytes)).cachedEnvelope(http) shouldBe null
        val failed = requireNotNull(cache.open(request, input(), bytes))
        failed.capture(http, "inventory")
        failed.complete(ProviderRuntimeInvocationResponse.failure(ProviderRuntimeFailureCode.HOST_ERROR))
        requireNotNull(cache.open(request, input(cursor), bytes)).cachedEnvelope(http) shouldBe null
    }
}
