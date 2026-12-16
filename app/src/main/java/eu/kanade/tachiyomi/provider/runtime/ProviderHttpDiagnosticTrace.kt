package eu.kanade.tachiyomi.provider.runtime

import tachiyomi.core.provider.runtime.ProviderHttpDiagnostic
import tachiyomi.core.provider.runtime.ProviderHttpDiagnosticPhase
import tachiyomi.core.provider.runtime.ProviderMangaAllHttpOperation
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttributeValue
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticEventName
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticMangaAllNetworkSource
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticOutcome
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticProviderHttpFailure
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticProviderHttpRedirectReason
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticRouterHttpOperation
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSeverity
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticStage
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticSubsystem
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticWebcomicsResponseShape
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticWebtoonDocumentShape
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticWebtoonSearchShape
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticEvent

/**
 * Host-mediated network telemetry for user-started detailed capture only.
 *
 * Only closed failure categories, bounded HTTP status and bounded response-size
 * counters cross to the structured recorder. The upstream URL, path, query/VRF,
 * host, cookies, response content and exception messages never enter history.
 */
internal fun ProviderHttpDiagnostic.toStructuredDiagnosticEvent(
    providerId: String,
    sessionId: String,
    timestampMillis: Long,
): StructuredDiagnosticEvent {
    val category = failureFamily?.let {
        runCatching { DiagnosticProviderHttpFailure.valueOf(it.name) }
            .getOrDefault(DiagnosticProviderHttpFailure.UNKNOWN)
    }
    val details = buildMap<String, DiagnosticAttributeValue> {
        put("provider_id", DiagnosticAttributeValue.Text(providerId))
        if (providerId == "app.tsuzuki.mangaall") {
            sourceFamilyForMangaAllHost(host)?.let { source ->
                put("mangaall_network_source", DiagnosticAttributeValue.Code(source))
                val operation = when (host) {
                    "mangaball.net" -> mangaAllOperation ?: mangaBallOperation
                    "api.mangadex.org", "atsu.moe", "www.webtoons.com", "mangadot.net",
                    "mangafire.to", "official-website-api.webcomicsapp.com",
                    -> mangaAllOperation
                    else -> null
                }
                operation?.let {
                    put(
                        "provider_http_operation",
                        DiagnosticAttributeValue.Code(DiagnosticRouterHttpOperation.valueOf(it.name)),
                    )
                    if (host == "www.webtoons.com" && it == ProviderMangaAllHttpOperation.SEARCH &&
                        phase == ProviderHttpDiagnosticPhase.SUCCEEDED && statusCode == 200
                    ) {
                        webtoonSearchShape?.let { shape ->
                            put(
                                "webtoon_search_shape",
                                DiagnosticAttributeValue.Code(DiagnosticWebtoonSearchShape.valueOf(shape.name)),
                            )
                        }
                    }
                    if (host == "www.webtoons.com" &&
                        (
                            it == ProviderMangaAllHttpOperation.INVENTORY ||
                                it == ProviderMangaAllHttpOperation.READER_ACCESS
                            ) &&
                        phase == ProviderHttpDiagnosticPhase.SUCCEEDED && statusCode == 200
                    ) {
                        webtoonDocumentShape?.let { shape ->
                            put(
                                "webtoon_document_shape",
                                DiagnosticAttributeValue.Code(DiagnosticWebtoonDocumentShape.valueOf(shape.name)),
                            )
                        }
                    }
                    if (host == "official-website-api.webcomicsapp.com" &&
                        phase == ProviderHttpDiagnosticPhase.SUCCEEDED && statusCode == 200
                    ) {
                        webcomicsResponseShape?.let { shape ->
                            put(
                                "webcomics_response_shape",
                                DiagnosticAttributeValue.Code(
                                    DiagnosticWebcomicsResponseShape.valueOf(shape.name),
                                ),
                            )
                        }
                    }
                    if (source != DiagnosticMangaAllNetworkSource.MANGABALL ||
                        it == ProviderMangaAllHttpOperation.INVENTORY
                    ) {
                        responseContentLengthBytes?.takeIf { size -> size in 0..64L * 1024 * 1024 }?.let { size ->
                            put("http_response_content_length_bytes", DiagnosticAttributeValue.Number(size))
                        }
                        responseCharsObserved?.takeIf { size -> size in 0..64L * 1024 * 1024 }?.let { size ->
                            put("http_response_chars_observed", DiagnosticAttributeValue.Number(size))
                        }
                    }
                }
            }
        }
        statusCode?.takeIf { it in 100..599 }?.let { code ->
            put("http_status", DiagnosticAttributeValue.Number(code.toLong()))
        }
        if (category != null) {
            put("provider_http_failure", DiagnosticAttributeValue.Code(category))
        }
        if (category == DiagnosticProviderHttpFailure.REDIRECT_POLICY) {
            redirectPolicyReason?.let { reason ->
                val code = runCatching { DiagnosticProviderHttpRedirectReason.valueOf(reason.name) }
                    .getOrDefault(DiagnosticProviderHttpRedirectReason.UNKNOWN)
                put("provider_http_redirect_reason", DiagnosticAttributeValue.Code(code))
            }
        }
    }
    return StructuredDiagnosticEvent(
        timestampMillis = timestampMillis.coerceAtLeast(0),
        severity = if (phase ==
            ProviderHttpDiagnosticPhase.FAILED
        ) {
            DiagnosticSeverity.WARN
        } else {
            DiagnosticSeverity.DEBUG
        },
        subsystem = DiagnosticSubsystem.NETWORK,
        name = DiagnosticEventName.PROVIDER_HTTP_REQUEST,
        sessionId = sessionId,
        operationId = operationId,
        parentOperationId = parentOperationId,
        stage = DiagnosticStage.READ,
        outcome = when (phase) {
            ProviderHttpDiagnosticPhase.STARTED -> DiagnosticOutcome.STARTED
            ProviderHttpDiagnosticPhase.SUCCEEDED -> DiagnosticOutcome.SUCCEEDED
            ProviderHttpDiagnosticPhase.FAILED -> DiagnosticOutcome.FAILED
        },
        durationMillis = elapsedMs.coerceIn(0, 86_400_000),
        attributes = details,
    )
}

// No arbitrary Host-provided network hostname enters diagnostics. This closed
// classification is limited to MangaAll's declared first-party metadata and
// image origins; unexpected hosts remain unclassified and are never exported.
internal fun sourceFamilyForMangaAllHost(host: String): DiagnosticMangaAllNetworkSource? {
    val value = host.lowercase()
    return when {
        value == "api.mangadex.org" ||
            value == "uploads.mangadex.org" ||
            value.endsWith(".mangadex.network") -> DiagnosticMangaAllNetworkSource.MANGADEX
        value == "mangadot.net" -> DiagnosticMangaAllNetworkSource.MANGADOT
        value == "mangafire.to" ||
            value.endsWith(".mangafire.to") ||
            listOf("mfcdn.cc", "mfcdn.nl", "mfcdn1.xyz", "mfcdn2.xyz", "mfcdn3.xyz").any {
                value == it || value.endsWith(".$it")
            } -> DiagnosticMangaAllNetworkSource.MANGAFIRE
        value == "mangaball.com" ||
            value == "mangaball.net" ||
            value.endsWith(".poke-black-and-white.net") ||
            value.endsWith(".red-and-blue.net") -> DiagnosticMangaAllNetworkSource.MANGABALL
        value == "atsu.moe" ||
            value == "cdn.atsu.moe" -> DiagnosticMangaAllNetworkSource.ATSUMARU
        value == "onisaga.com" ||
            value == "media.onisaga.com" -> DiagnosticMangaAllNetworkSource.ONISAGA
        value == "official-website-api.webcomicsapp.com" ||
            value.endsWith(".mangaina.com") -> DiagnosticMangaAllNetworkSource.WEBCOMICS
        value == "kagane.moe" ||
            value == "kstatic.to" -> DiagnosticMangaAllNetworkSource.KAGANE
        value in setOf(
            "www.webtoons.com",
            "webtoon-phinf.pstatic.net",
            "webtoon-image-phinf.pstatic.net",
            "swebtoon-phinf.pstatic.net",
        ) -> DiagnosticMangaAllNetworkSource.WEBTOON
        else -> null
    }
}
