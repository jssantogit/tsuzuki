package tachiyomi.domain.tsuzuki.identity.v2

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.provider.ProviderId
import tachiyomi.domain.tsuzuki.provider.reading.ProviderCallResult
import tachiyomi.domain.tsuzuki.provider.reading.ProviderChapterObservation
import tachiyomi.domain.tsuzuki.provider.reading.ProviderCursor
import tachiyomi.domain.tsuzuki.provider.reading.ProviderError
import tachiyomi.domain.tsuzuki.provider.reading.ProviderErrorCode
import tachiyomi.domain.tsuzuki.provider.reading.ProviderLookupFailureCode
import tachiyomi.domain.tsuzuki.provider.reading.ProviderPage
import tachiyomi.domain.tsuzuki.provider.reading.ProviderReadingChaptersRequest
import tachiyomi.domain.tsuzuki.provider.reading.ProviderReadingDelivery
import tachiyomi.domain.tsuzuki.provider.reading.ProviderReadingGateway
import tachiyomi.domain.tsuzuki.provider.reading.ProviderReadingLookupRequest
import tachiyomi.domain.tsuzuki.provider.reading.ProviderReadingPagesRequest
import tachiyomi.domain.tsuzuki.provider.reading.ProviderWorkCandidate

class CanonicalV2SourceDiscoveryTest {
    private val provider = ProviderId("app.tsuzuki.mangaall")
    private val first = ProviderWorkCandidate("mangadot:123", "Work", authors = listOf("Author"))
    private val rival = ProviderWorkCandidate("mangadot:456", "Work Color", chapterCount = 999)

    private fun gateway(
        pages: List<ProviderPage<ProviderWorkCandidate>?>,
        calls: MutableList<ProviderReadingLookupRequest>,
        failure: ProviderError = ProviderError(ProviderErrorCode.HOST_ERROR, true),
    ) = object : ProviderReadingGateway {
        override suspend fun lookup(
            providerId: ProviderId,
            request: ProviderReadingLookupRequest,
        ): ProviderCallResult<ProviderPage<ProviderWorkCandidate>> {
            providerId shouldBe provider
            calls += request
            return pages[calls.lastIndex]?.let { ProviderCallResult.Success(it) }
                ?: ProviderCallResult.Failure(failure)
        }

        override suspend fun chapters(
            providerId: ProviderId,
            request: ProviderReadingChaptersRequest,
        ): ProviderCallResult<ProviderPage<ProviderChapterObservation>> = error("No inventory yet")

        override suspend fun pages(
            providerId: ProviderId,
            request: ProviderReadingPagesRequest,
        ): ProviderCallResult<ProviderReadingDelivery> = error("No Reader")
    }

    @Test
    fun `lookup preserves competing editions and exact language without ranking`() = runTest {
        val calls = mutableListOf<ProviderReadingLookupRequest>()
        val source = gateway(listOf(ProviderPage(listOf(first, rival), null)), calls)
        val result = CaptureUnboundSourceDiscovery(source) { 7 }.execute(provider, "en", listOf("Work"))
        result.stop shouldBe SourceInventoryStop.TERMINAL
        result.candidates.map { it.hid } shouldBe listOf("mangadot:123", "mangadot:456")
        calls.single().requestedLanguage shouldBe "en"
        calls.single().titles shouldBe listOf("Work")
    }

    @Test
    fun `repeated cursor rejects page without merging contradictory creator claims`() = runTest {
        val calls = mutableListOf<ProviderReadingLookupRequest>()
        val cursor = ProviderCursor("again")
        val source = gateway(
            listOf(
                ProviderPage(listOf(first), cursor),
                ProviderPage(listOf(first.copy(authors = listOf("Other"))), cursor),
            ),
            calls,
        )
        val result = CaptureUnboundSourceDiscovery(source) { 7 }.execute(provider, "en", listOf("Work"))
        result.stop shouldBe SourceInventoryStop.INVALID_PAGE
        result.acceptedPages shouldBe 1
        result.candidates.single().authors shouldBe listOf("Author")
    }

    @Test
    fun `every title actually reaches adapter with independent cursor`() = runTest {
        val calls = mutableListOf<ProviderReadingLookupRequest>()
        val cursor = ProviderCursor("same")
        val source = gateway(
            listOf(
                ProviderPage(listOf(first), cursor),
                ProviderPage(emptyList(), null),
                ProviderPage(listOf(rival), cursor),
                ProviderPage(listOf(first), null),
            ),
            calls,
        )
        val result = CaptureUnboundSourceDiscovery(source) { 7 }.execute(provider, "en", listOf("Work", "Alias"))
        calls.map { it.titles.single() } shouldBe listOf("Work", "Work", "Alias", "Alias")
        calls.map { it.cursor } shouldBe listOf(null, cursor, null, cursor)
        result.stop shouldBe SourceInventoryStop.TERMINAL
        result.candidates.map { it.hid } shouldBe listOf(first.externalWorkId, rival.externalWorkId)
        result.queryReceipts.map { it.acceptedPages } shouldBe listOf(2, 2)
    }

    @Test
    fun `failed primary cannot suppress alternative or claim completeness`() = runTest {
        val calls = mutableListOf<ProviderReadingLookupRequest>()
        val source = gateway(listOf(null, ProviderPage(listOf(rival), null)), calls)
        val result = CaptureUnboundSourceDiscovery(source) { 7 }.execute(provider, "en", listOf("Work", "Alias"))
        result.stop shouldBe SourceInventoryStop.SOURCE_FAILURE
        result.candidates.single().hid shouldBe rival.externalWorkId
        result.queryReceipts.first().failureCode shouldBe "HOST_ERROR"
        result.queryReceipts.last().stop shouldBe SourceInventoryStop.TERMINAL
        result.accessRefused shouldBe false
    }

    @Test
    fun `bounded first alias cannot starve remaining aliases or erase conflicts`() = runTest {
        val calls = mutableListOf<ProviderReadingLookupRequest>()
        val source = gateway(
            listOf(
                ProviderPage(listOf(first), ProviderCursor("more")),
                ProviderPage(listOf(first.copy(authors = listOf("Other"))), null),
            ),
            calls,
        )
        val result = CaptureUnboundSourceDiscovery(source) { 7 }.execute(
            provider,
            "en",
            listOf("Work", "Alias"),
            maxPages = 1,
        )
        result.stop shouldBe SourceInventoryStop.PAGE_LIMIT
        result.candidates.map { it.authors } shouldBe listOf(listOf("Author"), listOf("Other"))
        calls.map { it.cursor } shouldBe listOf(null, null)
    }

    @Test
    fun `identical observations do not exhaust the candidate budget across aliases`() = runTest {
        val calls = mutableListOf<ProviderReadingLookupRequest>()
        val repeated = List(256) { first }
        val source = gateway(
            listOf(ProviderPage(repeated, null), ProviderPage(listOf(first, rival), null)),
            calls,
        )
        val result = CaptureUnboundSourceDiscovery(source) { 7 }.execute(provider, "en", listOf("Work", "Alias"))
        result.stop shouldBe SourceInventoryStop.TERMINAL
        result.candidates.map { it.hid } shouldBe listOf(first.externalWorkId, rival.externalWorkId)
        result.queryReceipts.map { it.acceptedPages } shouldBe listOf(1, 1)
    }

    @Test
    fun `full observation budget accepts repeated facts but rejects new facts atomically`() = runTest {
        val calls = mutableListOf<ProviderReadingLookupRequest>()
        val full = List(256) { first.copy(externalWorkId = "mangadot:${it + 1000}") }
        val source = gateway(
            listOf(
                ProviderPage(full, null),
                ProviderPage(listOf(full.first()), ProviderCursor("next")),
                ProviderPage(listOf(full.first(), rival), null),
            ),
            calls,
        )
        val result = CaptureUnboundSourceDiscovery(source) { 7 }.execute(provider, "en", listOf("Work", "Alias"))
        result.stop shouldBe SourceInventoryStop.INVALID_PAGE
        result.candidates.map { it.hid } shouldBe full.map { it.externalWorkId }
        result.queryReceipts.map { it.acceptedPages } shouldBe listOf(1, 1)
    }

    @Test
    fun `explicit HTTP refusal preserves accepted observations and skips every later alias`() = runTest {
        for (status in listOf(401, 403, 429)) {
            val calls = mutableListOf<ProviderReadingLookupRequest>()
            val source = gateway(
                listOf(ProviderPage(listOf(first), ProviderCursor("next")), null),
                calls,
                ProviderError(ProviderErrorCode.SOURCE_READ_ERROR, false, ProviderLookupFailureCode.HTTP_ERROR, status),
            )
            val result = CaptureUnboundSourceDiscovery(source) { 7 }.execute(
                provider,
                "en",
                listOf("Work", "Alias", "Other"),
            )
            calls.size shouldBe 2
            result.stop shouldBe SourceInventoryStop.SOURCE_FAILURE
            result.candidates.single().hid shouldBe first.externalWorkId
            result.queryReceipts.map { it.acceptedPages } shouldBe listOf(1, 0, 0)
            result.queryReceipts.first().httpStatus shouldBe status
            result.queryReceipts.drop(1).map { it.failureCode } shouldBe
                listOf("SKIPPED_AFTER_REFUSAL", "SKIPPED_AFTER_REFUSAL")
        }
    }

    @Test
    fun `typed denial without HTTP status also stops discovery`() = runTest {
        val failures = listOf(
            ProviderError(ProviderErrorCode.SOURCE_READ_ERROR, false, ProviderLookupFailureCode.CHALLENGE_BLOCKED),
            ProviderError(ProviderErrorCode.AUTH_REQUIRED, false),
            ProviderError(ProviderErrorCode.PERMISSION_DENIED, false),
        )
        for (failure in failures) {
            val calls = mutableListOf<ProviderReadingLookupRequest>()
            val source = gateway(listOf(null), calls, failure)
            val result = CaptureUnboundSourceDiscovery(source) { 7 }.execute(provider, "en", listOf("Work", "Alias"))
            calls.size shouldBe 1
            result.queryReceipts.first().sourceFailureCode shouldBe failure.sourceFailureCode?.name
            result.queryReceipts.last().failureCode shouldBe "SKIPPED_AFTER_REFUSAL"
            result.stop shouldBe SourceInventoryStop.SOURCE_FAILURE
        }
    }

    @Test
    fun `last alias refusal blocks downstream inventory even without skipped receipts`() = runTest {
        val calls = mutableListOf<ProviderReadingLookupRequest>()
        val source = gateway(
            listOf(ProviderPage(listOf(first), null), null),
            calls,
            ProviderError(ProviderErrorCode.SOURCE_READ_ERROR, false, ProviderLookupFailureCode.CHALLENGE_BLOCKED),
        )
        val result = CaptureUnboundSourceDiscovery(source) { 7 }.execute(provider, "en", listOf("Work", "Alias"))
        result.accessRefused shouldBe true
        result.candidates.single().hid shouldBe first.externalWorkId
        result.queryReceipts.first().accessRefused shouldBe false
        result.queryReceipts.last().accessRefused shouldBe true
        result.queryReceipts.last().failureCode shouldBe "SOURCE_READ_ERROR"
        result.queryReceipts.last().httpStatus shouldBe null
    }
}
