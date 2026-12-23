package eu.kanade.tachiyomi.provider.runtime

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.core.provider.runtime.ProviderHttpDiagnostic
import tachiyomi.core.provider.runtime.ProviderHttpDiagnosticPhase
import tachiyomi.core.provider.runtime.ProviderHttpFailureFamily
import tachiyomi.core.provider.runtime.ProviderMangaAllHttpOperation
import tachiyomi.core.provider.runtime.ProviderMangaBallHttpOperation
import tachiyomi.core.provider.runtime.ProviderRedirectPolicyReason
import tachiyomi.core.provider.runtime.ProviderWebcomicsResponseShape
import tachiyomi.core.provider.runtime.ProviderWebtoonDocumentShape
import tachiyomi.core.provider.runtime.ProviderWebtoonSearchShape
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttribute
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttributeValue
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticEventName
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticMangaAllNetworkSource
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticOutcome
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticProviderHttpFailure
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticProviderHttpRedirectReason
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticRouterHttpOperation
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticWebcomicsResponseShape
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticWebtoonDocumentShape
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticWebtoonSearchShape
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticSanitizer

class ProviderHttpDiagnosticTraceTest {
    private val session = "35d4ea34-f729-4336-b6ce-d6277ec3ac7c"

    @Test
    fun `provider HTTP timeout is exported as a typed sanitized event, no URL or headers`() {
        val diagnostic = ProviderHttpDiagnostic(
            phase = ProviderHttpDiagnosticPhase.FAILED,
            host = "mangafire.to",
            elapsedMs = 19675,
            timeoutMs = 20000,
            statusCode = null,
            failureFamily = ProviderHttpFailureFamily.HOST_DEADLINE,
            operationId = "5af72325-6771-4599-8d20-1e72fd79e375",
            parentOperationId = "35d4ea34-f729-4336-b6ce-d6277ec3ac7c",
        )
        val event = diagnostic.toStructuredDiagnosticEvent(
            providerId = "app.tsuzuki.mangafire",
            sessionId = session,
            timestampMillis = 1793493480436,
        )
        val sanitized = requireNotNull(StructuredDiagnosticSanitizer.sanitize(event))
        sanitized.name shouldBe DiagnosticEventName.PROVIDER_HTTP_REQUEST
        sanitized.operationId shouldBe "5af72325-6771-4599-8d20-1e72fd79e375"
        sanitized.parentOperationId shouldBe "35d4ea34-f729-4336-b6ce-d6277ec3ac7c"
        sanitized.outcome shouldBe DiagnosticOutcome.FAILED
        sanitized.durationMillis shouldBe 19675
        sanitized.attributes[DiagnosticAttribute.PROVIDER_ID] shouldBe
            DiagnosticAttributeValue.Text("app.tsuzuki.mangafire")
        sanitized.attributes[DiagnosticAttribute.PROVIDER_HTTP_FAILURE] shouldBe
            DiagnosticAttributeValue.Code(DiagnosticProviderHttpFailure.HOST_DEADLINE)
        sanitized.attributes[DiagnosticAttribute.HTTP_STATUS] shouldBe null
        sanitized.attributes.size shouldBe 2
    }

    @Test
    fun `local transport failures retain the closed category and route without a synthetic HTTP status`() {
        val categories = listOf(
            ProviderHttpFailureFamily.ACCESS_PREREQUISITE_MISSING to
                DiagnosticProviderHttpFailure.ACCESS_PREREQUISITE_MISSING,
            ProviderHttpFailureFamily.ACCESS_PREREQUISITE_FAILED to
                DiagnosticProviderHttpFailure.ACCESS_PREREQUISITE_FAILED,
            ProviderHttpFailureFamily.REQUEST_PREPARATION_FAILED to
                DiagnosticProviderHttpFailure.REQUEST_PREPARATION_FAILED,
            ProviderHttpFailureFamily.RESPONSE_PROCESSING_FAILED to
                DiagnosticProviderHttpFailure.RESPONSE_PROCESSING_FAILED,
        )
        for ((source, expected) in categories) {
            val diagnostic = ProviderHttpDiagnostic(
                phase = ProviderHttpDiagnosticPhase.FAILED,
                host = "mangafire.to",
                elapsedMs = 2,
                timeoutMs = 5_000L,
                failureFamily = source,
                operationId = "5af72325-6771-4599-8d20-1e72fd79e375",
                parentOperationId = session,
                mangaAllOperation = ProviderMangaAllHttpOperation.READER_ACCESS,
            )
            val event = requireNotNull(
                StructuredDiagnosticSanitizer.sanitize(
                    diagnostic.toStructuredDiagnosticEvent("app.tsuzuki.mangaall", session, 2000),
                ),
            )
            event.outcome shouldBe DiagnosticOutcome.FAILED
            event.operationId shouldBe diagnostic.operationId
            event.parentOperationId shouldBe session
            event.attributes[DiagnosticAttribute.PROVIDER_HTTP_FAILURE] shouldBe
                DiagnosticAttributeValue.Code(expected)
            event.attributes[DiagnosticAttribute.HTTP_STATUS] shouldBe null
            event.attributes[DiagnosticAttribute.MANGAALL_NETWORK_SOURCE] shouldBe
                DiagnosticAttributeValue.Code(DiagnosticMangaAllNetworkSource.MANGAFIRE)
            event.attributes[DiagnosticAttribute.PROVIDER_HTTP_OPERATION] shouldBe
                DiagnosticAttributeValue.Code(DiagnosticRouterHttpOperation.READER_ACCESS)
            event.attributes.size shouldBe 4
        }
    }

    @Test
    fun `MangaAll HTTP diagnostics distinguish only approved internal sources`() {
        val sources = listOf(
            "api.mangadex.org" to DiagnosticMangaAllNetworkSource.MANGADEX,
            "uploads.mangadex.org" to DiagnosticMangaAllNetworkSource.MANGADEX,
            "edge.mangadex.network" to DiagnosticMangaAllNetworkSource.MANGADEX,
            "mangadot.net" to DiagnosticMangaAllNetworkSource.MANGADOT,
            "mangafire.to" to DiagnosticMangaAllNetworkSource.MANGAFIRE,
            "s1.mangafire.to" to DiagnosticMangaAllNetworkSource.MANGAFIRE,
            "cdn.mfcdn.cc" to DiagnosticMangaAllNetworkSource.MANGAFIRE,
            "mfcdn2.xyz" to DiagnosticMangaAllNetworkSource.MANGAFIRE,
            "mangaball.com" to DiagnosticMangaAllNetworkSource.MANGABALL,
            "mangaball.net" to DiagnosticMangaAllNetworkSource.MANGABALL,
            "cdn.poke-black-and-white.net" to DiagnosticMangaAllNetworkSource.MANGABALL,
            "cdn.red-and-blue.net" to DiagnosticMangaAllNetworkSource.MANGABALL,
            "atsu.moe" to DiagnosticMangaAllNetworkSource.ATSUMARU,
            "cdn.atsu.moe" to DiagnosticMangaAllNetworkSource.ATSUMARU,
            "onisaga.com" to DiagnosticMangaAllNetworkSource.ONISAGA,
            "media.onisaga.com" to DiagnosticMangaAllNetworkSource.ONISAGA,
            "official-website-api.webcomicsapp.com" to DiagnosticMangaAllNetworkSource.WEBCOMICS,
            "cdn.mangaina.com" to DiagnosticMangaAllNetworkSource.WEBCOMICS,
            "kagane.moe" to DiagnosticMangaAllNetworkSource.KAGANE,
            "kstatic.to" to DiagnosticMangaAllNetworkSource.KAGANE,
            "www.webtoons.com" to DiagnosticMangaAllNetworkSource.WEBTOON,
            "webtoon-phinf.pstatic.net" to DiagnosticMangaAllNetworkSource.WEBTOON,
            "webtoon-image-phinf.pstatic.net" to DiagnosticMangaAllNetworkSource.WEBTOON,
            "swebtoon-phinf.pstatic.net" to DiagnosticMangaAllNetworkSource.WEBTOON,
        )
        for ((host, source) in sources) {
            val event = ProviderHttpDiagnostic(
                phase = ProviderHttpDiagnosticPhase.SUCCEEDED,
                host = host,
                elapsedMs = 270,
                timeoutMs = 20_000,
                statusCode = 403,
            ).toStructuredDiagnosticEvent("app.tsuzuki.mangaall", session, 2000)
            val sanitized = requireNotNull(StructuredDiagnosticSanitizer.sanitize(event))
            sanitized.attributes[DiagnosticAttribute.MANGAALL_NETWORK_SOURCE] shouldBe
                DiagnosticAttributeValue.Code(source)
            sanitized.attributes[DiagnosticAttribute.HTTP_STATUS] shouldBe DiagnosticAttributeValue.Number(403)
            sanitized.attributes.size shouldBe 3
        }
    }

    @Test
    fun `network diagnostic omits unmapped host and never labels another provider MangaAll`() {
        for ((provider, host) in listOf(
            "app.tsuzuki.mangaall" to "secret.example",
            "app.tsuzuki.mangaall" to "mangafire.to.evil.example",
            "app.tsuzuki.mangaall" to "mangaball.com.evil.example",
            "app.tsuzuki.mangaall" to "mangaball.net.evil.example",
            "app.tsuzuki.mangaall" to "evil-onisaga.com",
            "app.tsuzuki.mangaall" to "mangaina.com",
            "app.tsuzuki.mangaall" to "evil-mangaina.com",
            "app.tsuzuki.mangaall" to "kagane.moe.evil.example",
            "app.tsuzuki.mangaall" to "evil-kstatic.to",
            "app.tsuzuki.mangaall" to "cdn.kstatic.to",
            "app.tsuzuki.mangaall" to "www.webtoons.com.evil.example",
            "app.tsuzuki.mangaall" to "webtoon-phinf.pstatic.net.evil.example",
            "app.tsuzuki.other" to "kagane.moe",
            "app.tsuzuki.other" to "mangafire.to",
        )) {
            val event = ProviderHttpDiagnostic(
                phase = ProviderHttpDiagnosticPhase.SUCCEEDED,
                host = host,
                elapsedMs = 270,
                timeoutMs = 20_000,
                statusCode = 403,
            ).toStructuredDiagnosticEvent(provider, session, 2000)
            val sanitized = requireNotNull(StructuredDiagnosticSanitizer.sanitize(event))
            sanitized.attributes[DiagnosticAttribute.MANGAALL_NETWORK_SOURCE] shouldBe null
            sanitized.attributes.size shouldBe 2
        }
    }

    @Test
    fun `MangaBall HTTP operation is source scoped and typed`() {
        val diagnostic = ProviderHttpDiagnostic(
            phase = ProviderHttpDiagnosticPhase.FAILED,
            host = "mangaball.net",
            elapsedMs = 100,
            timeoutMs = 20_000,
            statusCode = 200,
            failureFamily = ProviderHttpFailureFamily.RESPONSE_LIMIT,
            mangaBallOperation = ProviderMangaBallHttpOperation.INVENTORY,
        )
        val event = diagnostic.toStructuredDiagnosticEvent("app.tsuzuki.mangaall", session, 2000)
        val attrs = requireNotNull(StructuredDiagnosticSanitizer.sanitize(event)).attributes
        attrs[DiagnosticAttribute.PROVIDER_HTTP_OPERATION] shouldBe
            DiagnosticAttributeValue.Code(DiagnosticRouterHttpOperation.INVENTORY)
        attrs[DiagnosticAttribute.PROVIDER_HTTP_FAILURE] shouldBe
            DiagnosticAttributeValue.Code(DiagnosticProviderHttpFailure.RESPONSE_LIMIT)
        val wrongProvider = diagnostic.toStructuredDiagnosticEvent("app.tsuzuki.other", session, 2000)
        requireNotNull(StructuredDiagnosticSanitizer.sanitize(wrongProvider))
            .attributes[DiagnosticAttribute.PROVIDER_HTTP_OPERATION] shouldBe null
        val wrongHost = diagnostic.copy(host = "mangafire.to")
            .toStructuredDiagnosticEvent("app.tsuzuki.mangaall", session, 2000)
        requireNotNull(StructuredDiagnosticSanitizer.sanitize(wrongHost))
            .attributes[DiagnosticAttribute.PROVIDER_HTTP_OPERATION] shouldBe null
        val spoofed = event.copy(
            attributes = event.attributes +
                ("provider_http_operation" to DiagnosticAttributeValue.Code(DiagnosticRouterHttpOperation.INTEGRITY)),
        )
        requireNotNull(StructuredDiagnosticSanitizer.sanitize(spoofed))
            .attributes[DiagnosticAttribute.PROVIDER_HTTP_OPERATION] shouldBe null
    }

    @Test
    fun `redirect rejection remains typed without exposing the destination`() {
        val event = ProviderHttpDiagnostic(
            phase = ProviderHttpDiagnosticPhase.FAILED,
            host = "mangaball.com",
            elapsedMs = 100,
            timeoutMs = 20_000,
            statusCode = 301,
            failureFamily = ProviderHttpFailureFamily.REDIRECT_POLICY,
            redirectPolicyReason = ProviderRedirectPolicyReason.ORIGIN_HOST_CHANGED,
        ).toStructuredDiagnosticEvent("app.tsuzuki.mangaall", session, 2000)
        val attributes = requireNotNull(StructuredDiagnosticSanitizer.sanitize(event)).attributes
        attributes[DiagnosticAttribute.PROVIDER_HTTP_FAILURE] shouldBe
            DiagnosticAttributeValue.Code(DiagnosticProviderHttpFailure.REDIRECT_POLICY)
        attributes[DiagnosticAttribute.MANGAALL_NETWORK_SOURCE] shouldBe
            DiagnosticAttributeValue.Code(DiagnosticMangaAllNetworkSource.MANGABALL)
        attributes[DiagnosticAttribute.HTTP_STATUS] shouldBe DiagnosticAttributeValue.Number(301)
        attributes[DiagnosticAttribute.PROVIDER_HTTP_REDIRECT_REASON] shouldBe
            DiagnosticAttributeValue.Code(DiagnosticProviderHttpRedirectReason.ORIGIN_HOST_CHANGED)
        attributes.size shouldBe 5
    }

    @Test
    fun `HTTP phase and status preserve response evidence without leaking host`() {
        val response = ProviderHttpDiagnostic(
            phase = ProviderHttpDiagnosticPhase.SUCCEEDED,
            host = "secret.example",
            elapsedMs = 115,
            timeoutMs = 20000,
            statusCode = 403,
        )
        val event = response.toStructuredDiagnosticEvent("app.tsuzuki.mangafire", session, 2000)
        val sanitized = requireNotNull(StructuredDiagnosticSanitizer.sanitize(event))
        sanitized.outcome shouldBe DiagnosticOutcome.SUCCEEDED
        sanitized.attributes[DiagnosticAttribute.HTTP_STATUS] shouldBe DiagnosticAttributeValue.Number(403)
        sanitized.attributes[DiagnosticAttribute.PROVIDER_HTTP_FAILURE] shouldBe null
        sanitized.attributes.size shouldBe 2
    }

    @Test
    fun `lookup response limits retain size evidence for reviewed source operations only`() {
        for ((host, source) in listOf(
            "api.mangadex.org" to DiagnosticMangaAllNetworkSource.MANGADEX,
            "atsu.moe" to DiagnosticMangaAllNetworkSource.ATSUMARU,
            "www.webtoons.com" to DiagnosticMangaAllNetworkSource.WEBTOON,
        )) {
            val diagnostic = ProviderHttpDiagnostic(
                phase = ProviderHttpDiagnosticPhase.FAILED,
                host = host,
                elapsedMs = 100,
                timeoutMs = 5_000,
                statusCode = 200,
                failureFamily = ProviderHttpFailureFamily.RESPONSE_LIMIT,
                responseCharsObserved = 200_000,
                mangaAllOperation = ProviderMangaAllHttpOperation.SEARCH,
            )
            val event = diagnostic.toStructuredDiagnosticEvent("app.tsuzuki.mangaall", session, 2000)
            val attrs = requireNotNull(StructuredDiagnosticSanitizer.sanitize(event)).attributes
            attrs[DiagnosticAttribute.MANGAALL_NETWORK_SOURCE] shouldBe DiagnosticAttributeValue.Code(source)
            attrs[DiagnosticAttribute.PROVIDER_HTTP_OPERATION] shouldBe
                DiagnosticAttributeValue.Code(DiagnosticRouterHttpOperation.SEARCH)
            attrs[DiagnosticAttribute.HTTP_RESPONSE_CHARS_OBSERVED] shouldBe DiagnosticAttributeValue.Number(200_000)
            val spoofed = event.copy(
                attributes = event.attributes +
                    (
                        "provider_http_operation" to
                            DiagnosticAttributeValue.Code(DiagnosticRouterHttpOperation.INTEGRITY)
                        ),
            )
            val rejected = requireNotNull(StructuredDiagnosticSanitizer.sanitize(spoofed)).attributes
            rejected[DiagnosticAttribute.HTTP_RESPONSE_CHARS_OBSERVED] shouldBe null
            rejected[DiagnosticAttribute.PROVIDER_HTTP_OPERATION] shouldBe null
            val unknown = diagnostic.copy(host = "secret.example")
                .toStructuredDiagnosticEvent("app.tsuzuki.mangaall", session, 2000)
            requireNotNull(StructuredDiagnosticSanitizer.sanitize(unknown))
                .attributes[DiagnosticAttribute.HTTP_RESPONSE_CHARS_OBSERVED] shouldBe null
        }
    }

    @Test
    fun `WEBTOON shape is restricted to successful search responses from the reviewed host`() {
        val diagnostic = ProviderHttpDiagnostic(
            phase = ProviderHttpDiagnosticPhase.SUCCEEDED,
            host = "www.webtoons.com",
            elapsedMs = 100,
            timeoutMs = 5_000,
            statusCode = 200,
            mangaAllOperation = ProviderMangaAllHttpOperation.SEARCH,
            webtoonSearchShape = ProviderWebtoonSearchShape.HTML_WITHOUT_MARKERS,
        )
        val valid = diagnostic.toStructuredDiagnosticEvent("app.tsuzuki.mangaall", session, 2000)
        val shape = DiagnosticAttribute.WEBTOON_SEARCH_SHAPE
        requireNotNull(StructuredDiagnosticSanitizer.sanitize(valid)).attributes[shape] shouldBe
            DiagnosticAttributeValue.Code(DiagnosticWebtoonSearchShape.HTML_WITHOUT_MARKERS)
        val rejected = listOf(
            diagnostic.copy(host = "secret.example"),
            diagnostic.copy(host = "api.mangadex.org"),
            diagnostic.copy(mangaAllOperation = ProviderMangaAllHttpOperation.INVENTORY),
            diagnostic.copy(statusCode = 403),
            diagnostic.copy(phase = ProviderHttpDiagnosticPhase.FAILED),
        )
        for (item in rejected) {
            val event = item.toStructuredDiagnosticEvent("app.tsuzuki.mangaall", session, 2000)
            requireNotNull(StructuredDiagnosticSanitizer.sanitize(event)).attributes[shape] shouldBe null
        }
        val wrongProvider = diagnostic.toStructuredDiagnosticEvent("app.tsuzuki.other", session, 2000)
        requireNotNull(StructuredDiagnosticSanitizer.sanitize(wrongProvider)).attributes[shape] shouldBe null
        val spoofed = valid.copy(
            attributes = valid.attributes + ("webtoon_search_shape" to DiagnosticAttributeValue.Text("raw HTML")),
        )
        requireNotNull(StructuredDiagnosticSanitizer.sanitize(spoofed)).attributes[shape] shouldBe null
    }

    @Test
    fun `WEBTOON document shape is scoped to its reviewed operation and source`() {
        val diagnostic = ProviderHttpDiagnostic(
            phase = ProviderHttpDiagnosticPhase.SUCCEEDED,
            host = "www.webtoons.com",
            elapsedMs = 100,
            timeoutMs = 5_000,
            statusCode = 200,
            mangaAllOperation = ProviderMangaAllHttpOperation.INVENTORY,
            webtoonDocumentShape = ProviderWebtoonDocumentShape.INVENTORY_NO_IDENTITY_MARKER,
        )
        val valid = diagnostic.toStructuredDiagnosticEvent("app.tsuzuki.mangaall", session, 2000)
        val shape = DiagnosticAttribute.WEBTOON_DOCUMENT_SHAPE
        requireNotNull(StructuredDiagnosticSanitizer.sanitize(valid)).attributes[shape] shouldBe
            DiagnosticAttributeValue.Code(DiagnosticWebtoonDocumentShape.INVENTORY_NO_IDENTITY_MARKER)
        val rejected = listOf(
            diagnostic.copy(host = "api.mangadex.org"),
            diagnostic.copy(mangaAllOperation = ProviderMangaAllHttpOperation.SEARCH),
            diagnostic.copy(mangaAllOperation = ProviderMangaAllHttpOperation.READER_ACCESS),
            diagnostic.copy(statusCode = 403),
            diagnostic.copy(phase = ProviderHttpDiagnosticPhase.FAILED),
        )
        for (item in rejected) {
            val event = item.toStructuredDiagnosticEvent("app.tsuzuki.mangaall", session, 2000)
            requireNotNull(StructuredDiagnosticSanitizer.sanitize(event)).attributes[shape] shouldBe null
        }
        val spoofed = valid.copy(
            attributes = valid.attributes + ("webtoon_document_shape" to DiagnosticAttributeValue.Text("raw HTML")),
        )
        requireNotNull(StructuredDiagnosticSanitizer.sanitize(spoofed)).attributes[shape] shouldBe null
    }

    @Test
    fun `Webcomics response shape is restricted to successful responses from its exact API host`() {
        val diagnostic = ProviderHttpDiagnostic(
            phase = ProviderHttpDiagnosticPhase.SUCCEEDED,
            host = "official-website-api.webcomicsapp.com",
            elapsedMs = 100,
            timeoutMs = 5_000,
            statusCode = 200,
            mangaAllOperation = ProviderMangaAllHttpOperation.SEARCH,
            webcomicsResponseShape = ProviderWebcomicsResponseShape.SEARCH_LIST_MISSING,
        )
        val valid = diagnostic.toStructuredDiagnosticEvent("app.tsuzuki.mangaall", session, 2000)
        val shape = DiagnosticAttribute.WEBCOMICS_RESPONSE_SHAPE
        requireNotNull(StructuredDiagnosticSanitizer.sanitize(valid)).attributes[shape] shouldBe
            DiagnosticAttributeValue.Code(DiagnosticWebcomicsResponseShape.SEARCH_LIST_MISSING)
        val rejected = listOf(
            diagnostic.copy(host = "secret.example"),
            diagnostic.copy(host = "mangadot.net"),
            diagnostic.copy(statusCode = 403),
            diagnostic.copy(phase = ProviderHttpDiagnosticPhase.FAILED),
        )
        for (item in rejected) {
            val event = item.toStructuredDiagnosticEvent("app.tsuzuki.mangaall", session, 2000)
            requireNotNull(StructuredDiagnosticSanitizer.sanitize(event)).attributes[shape] shouldBe null
        }
        val wrongProvider = diagnostic.toStructuredDiagnosticEvent("app.tsuzuki.other", session, 2000)
        requireNotNull(StructuredDiagnosticSanitizer.sanitize(wrongProvider)).attributes[shape] shouldBe null
        val spoofed = valid.copy(
            attributes = valid.attributes + ("webcomics_response_shape" to DiagnosticAttributeValue.Text("raw JSON")),
        )
        requireNotNull(StructuredDiagnosticSanitizer.sanitize(spoofed)).attributes[shape] shouldBe null
    }

    @Test
    fun `MangaBall inventory response sizes are bounded and source scoped`() {
        val diagnostic = ProviderHttpDiagnostic(
            phase = ProviderHttpDiagnosticPhase.FAILED,
            host = "mangaball.net",
            elapsedMs = 100,
            timeoutMs = 20_000,
            statusCode = 200,
            failureFamily = ProviderHttpFailureFamily.RESPONSE_LIMIT,
            mangaBallOperation = ProviderMangaBallHttpOperation.INVENTORY,
            responseContentLengthBytes = 3_000_000,
            responseCharsObserved = 2_105_000,
        )
        val event = diagnostic.toStructuredDiagnosticEvent("app.tsuzuki.mangaall", session, 2000)
        val attrs = requireNotNull(StructuredDiagnosticSanitizer.sanitize(event)).attributes
        attrs[DiagnosticAttribute.HTTP_RESPONSE_CONTENT_LENGTH_BYTES] shouldBe
            DiagnosticAttributeValue.Number(3_000_000)
        attrs[DiagnosticAttribute.HTTP_RESPONSE_CHARS_OBSERVED] shouldBe
            DiagnosticAttributeValue.Number(2_105_000)

        val wrongOperation = event.copy(
            attributes = event.attributes +
                ("provider_http_operation" to DiagnosticAttributeValue.Code(DiagnosticRouterHttpOperation.SEARCH)),
        )
        val rejected = requireNotNull(StructuredDiagnosticSanitizer.sanitize(wrongOperation)).attributes
        rejected[DiagnosticAttribute.HTTP_RESPONSE_CONTENT_LENGTH_BYTES] shouldBe null
        rejected[DiagnosticAttribute.HTTP_RESPONSE_CHARS_OBSERVED] shouldBe null

        val wrongProvider = diagnostic.toStructuredDiagnosticEvent("app.tsuzuki.other", session, 2000)
        val rejectedProvider = requireNotNull(StructuredDiagnosticSanitizer.sanitize(wrongProvider)).attributes
        rejectedProvider[DiagnosticAttribute.HTTP_RESPONSE_CONTENT_LENGTH_BYTES] shouldBe null
        rejectedProvider[DiagnosticAttribute.HTTP_RESPONSE_CHARS_OBSERVED] shouldBe null

        val tooLarge = event.copy(
            attributes = event.attributes +
                ("http_response_content_length_bytes" to DiagnosticAttributeValue.Number(Long.MAX_VALUE)),
        )
        requireNotNull(StructuredDiagnosticSanitizer.sanitize(tooLarge)).attributes[
            DiagnosticAttribute.HTTP_RESPONSE_CONTENT_LENGTH_BYTES,
        ] shouldBe null
    }
}
