package tachiyomi.domain.tsuzuki.identity.v2

import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.provider.ProviderId
import tachiyomi.domain.tsuzuki.provider.reading.ProviderBindingRef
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

class CanonicalV2UnboundInventoryTest {
    private val binding = ProviderBindingRef(ProviderId("app.tsuzuki.mangaall"), "en", "mangadot:123")
    private fun chapter(id: String) = ProviderChapterObservation(id, "Chapter $id", language = "en")

    private fun gateway(
        rows: List<ProviderPage<ProviderChapterObservation>>,
        calls: MutableList<ProviderReadingChaptersRequest>,
    ) = object : ProviderReadingGateway {
        override suspend fun lookup(
            providerId: ProviderId,
            request: ProviderReadingLookupRequest,
        ): ProviderCallResult<ProviderPage<ProviderWorkCandidate>> = error("No lookup")

        override suspend fun pages(
            providerId: ProviderId,
            request: ProviderReadingPagesRequest,
        ): ProviderCallResult<ProviderReadingDelivery> = error("No Reader")

        override suspend fun chapters(
            providerId: ProviderId,
            request: ProviderReadingChaptersRequest,
        ): ProviderCallResult<ProviderPage<ProviderChapterObservation>> {
            providerId shouldBe binding.providerId
            request.binding shouldBe binding
            calls += request
            return ProviderCallResult.Success(rows[calls.lastIndex])
        }
    }

    @Test
    fun `terminal pagination preserves exact binding and raw observations`() = runTest {
        val calls = mutableListOf<ProviderReadingChaptersRequest>()
        val next = ProviderCursor("next")
        val source = gateway(
            listOf(ProviderPage(listOf(chapter("1")), next), ProviderPage(listOf(chapter("2")), null)),
            calls,
        )
        val result = CaptureUnboundSourceInventory(source) { 9 }.execute(binding)
        calls.map { it.cursor } shouldBe listOf(null, next)
        result.stop shouldBe SourceInventoryStop.TERMINAL
        result.hid shouldBe binding.externalWorkId
        result.releases.map { it.id } shouldBe listOf("1", "2")
    }

    @Test
    fun `duplicate across pages does not contaminate accepted inventory`() = runTest {
        val calls = mutableListOf<ProviderReadingChaptersRequest>()
        val source = gateway(
            listOf(
                ProviderPage(listOf(chapter("1")), ProviderCursor("next")),
                ProviderPage(listOf(chapter("1")), null),
            ),
            calls,
        )
        val result = CaptureUnboundSourceInventory(source) { 9 }.execute(binding)
        result.stop shouldBe SourceInventoryStop.INVALID_PAGE
        result.acceptedPages shouldBe 1
        result.releases.size shouldBe 1
        result.terminalObserved shouldBe false
    }

    @Test
    fun `typed source failure survives without converting to empty terminal inventory`() = runTest {
        val base = gateway(emptyList(), mutableListOf())
        val failing = object : ProviderReadingGateway by base {
            override suspend fun chapters(
                providerId: ProviderId,
                request: ProviderReadingChaptersRequest,
            ): ProviderCallResult<ProviderPage<ProviderChapterObservation>> =
                ProviderCallResult.Failure(ProviderError(ProviderErrorCode.TIMEOUT, retryable = true))
        }
        val result = CaptureUnboundSourceInventory(failing) { 9 }.execute(binding)
        result.stop shouldBe SourceInventoryStop.SOURCE_FAILURE
        result.failure?.code shouldBe "TIMEOUT"
        result.failure?.retryable shouldBe true
        result.terminalObserved shouldBe false
    }

    @Test
    fun `budget exhaustion retains observations without claiming terminal pagination`() = runTest {
        val calls = mutableListOf<ProviderReadingChaptersRequest>()
        val source = gateway(listOf(ProviderPage(listOf(chapter("1")), ProviderCursor("next"))), calls)
        val result = CaptureUnboundSourceInventory(source) { 9 }.execute(binding, maxPages = 1)
        result.stop shouldBe SourceInventoryStop.PAGE_LIMIT
        result.terminalObserved shouldBe false
        calls.size shouldBe 1
    }

    @Test
    fun `source numeric field is preserved independently of a seasonal title`() = runTest {
        val calls = mutableListOf<ProviderReadingChaptersRequest>()
        val row = ProviderChapterObservation("source-510", "S7-44", rawNumber = 510.0, title = "S7-44", language = "en")
        val source = gateway(listOf(ProviderPage(listOf(row), null)), calls)
        val result = CaptureUnboundSourceInventory(source) { 9 }.execute(binding)
        result.releases.single().rawNumber shouldBe 510.0
        result.releases.single().label shouldBe "S7-44"
    }

    @Test
    fun `distinct releases retain source group and date without choosing a winner`() = runTest {
        val calls = mutableListOf<ProviderReadingChaptersRequest>()
        val official = chapter("1").copy(rawNumber = 510.0, scanlationGroup = "official", releaseDateMillis = 123L)
        val alternate = official.copy(
            providerChapterId = "2",
            scanlationGroup = "fan",
            releaseDateMillis = 456L,
            externalDeliveryOnly = true,
        )
        val source = gateway(listOf(ProviderPage(listOf(official, alternate), null)), calls)
        val result = CaptureUnboundSourceInventory(source) { 9 }.execute(binding)
        result.releases.map { it.scanlationGroup } shouldBe listOf("official", "fan")
        result.releases.map { it.releaseDateMillis } shouldBe listOf(123L, 456L)
        result.releases.map { it.rawNumber } shouldBe listOf(510.0, 510.0)
        result.releases.map { it.externalDeliveryOnly } shouldBe listOf(false, true)
        Json.decodeFromString<UnboundSourceInventory>(Json.encodeToString(result)) shouldBe result
    }

    @Test
    fun `historical capture without release metadata remains unknown`() {
        val old = """{"id":"one","label":"Ch. 1","volume":null,"title":null,"reportedLanguage":"en"}"""
        val decoded = Json.decodeFromString<UnboundSourceRelease>(old)
        decoded.scanlationGroup shouldBe null
        decoded.releaseDateMillis shouldBe null
        decoded.externalDeliveryOnly shouldBe false
    }

    @Test
    fun `invalid release metadata rejects entire page without dropping accepted evidence`() = runTest {
        for (invalid in listOf("x".repeat(513), "bad\nvalue")) {
            val calls = mutableListOf<ProviderReadingChaptersRequest>()
            val source = gateway(
                listOf(
                    ProviderPage(listOf(chapter("1")), ProviderCursor("next")),
                    ProviderPage(listOf(chapter("2"), chapter("3").copy(scanlationGroup = invalid)), null),
                ),
                calls,
            )
            val result = CaptureUnboundSourceInventory(source) { 9 }.execute(binding)
            result.stop shouldBe SourceInventoryStop.INVALID_PAGE
            result.acceptedPages shouldBe 1
            result.releases.map { it.id } shouldBe listOf("1")
        }
    }

    @Test
    fun `inventory refusal retains partial evidence and stops remaining bindings`() = runTest {
        val second = binding.copy(externalWorkId = "mangadot:456")
        val third = binding.copy(externalWorkId = "mangadot:789")
        val calls = mutableListOf<ProviderReadingChaptersRequest>()
        val base = gateway(emptyList(), mutableListOf())
        val source = object : ProviderReadingGateway by base {
            override suspend fun chapters(
                providerId: ProviderId,
                request: ProviderReadingChaptersRequest,
            ): ProviderCallResult<ProviderPage<ProviderChapterObservation>> {
                calls += request
                return when (calls.size) {
                    1 -> ProviderCallResult.Success(ProviderPage(listOf(chapter("1")), null))
                    2 -> ProviderCallResult.Success(ProviderPage(listOf(chapter("2")), ProviderCursor("next")))
                    3 -> ProviderCallResult.Failure(
                        ProviderError(
                            ProviderErrorCode.SOURCE_READ_ERROR,
                            false,
                            ProviderLookupFailureCode.CHALLENGE_BLOCKED,
                        ),
                    )
                    else -> error("Unexpected request after refusal")
                }
            }
        }
        val result = CaptureUnboundSourceInventory(source) { 9 }.executeBatch(listOf(binding, second, third))
        calls.map { it.binding } shouldBe listOf(binding, second, second)
        result.map { it.hid } shouldBe listOf(binding.externalWorkId, second.externalWorkId)
        result.first().terminalObserved shouldBe true
        result.last().terminalObserved shouldBe false
        result.last().releases.map { it.id } shouldBe listOf("2")
        result.last().failure?.accessRefused shouldBe true
    }

    @Test
    fun `ordinary inventory failure allows the next independent binding`() = runTest {
        val second = binding.copy(externalWorkId = "mangadot:456")
        val calls = mutableListOf<ProviderReadingChaptersRequest>()
        val base = gateway(emptyList(), mutableListOf())
        val source = object : ProviderReadingGateway by base {
            override suspend fun chapters(
                providerId: ProviderId,
                request: ProviderReadingChaptersRequest,
            ): ProviderCallResult<ProviderPage<ProviderChapterObservation>> {
                calls += request
                return if (request.binding == binding) {
                    ProviderCallResult.Failure(ProviderError(ProviderErrorCode.HOST_ERROR, true))
                } else {
                    ProviderCallResult.Success(ProviderPage(listOf(chapter("1")), null))
                }
            }
        }
        val result = CaptureUnboundSourceInventory(source) { 9 }.executeBatch(listOf(binding, second))
        calls.map { it.binding } shouldBe listOf(binding, second)
        result.first().failure?.accessRefused shouldBe false
        result.last().terminalObserved shouldBe true
    }
}
