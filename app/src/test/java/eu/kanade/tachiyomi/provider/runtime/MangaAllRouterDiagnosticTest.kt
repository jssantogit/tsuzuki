package eu.kanade.tachiyomi.provider.runtime

import io.kotest.matchers.shouldBe
import org.junit.jupiter.api.Test
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttribute
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticAttributeValue
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticMangaAllNetworkSource
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticOutcome
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticProviderPageFailureStage
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticRouterHttpOperation
import tachiyomi.domain.tsuzuki.diagnostics.DiagnosticStage
import tachiyomi.domain.tsuzuki.diagnostics.StructuredDiagnosticSanitizer

class MangaAllRouterDiagnosticTest {
    private fun decode(body: String, provider: String = "app.tsuzuki.mangaall") =
        decodeMangaAllRouterDiagnostic(
            provider,
            "invocation-1",
            "mangaall_router_v1:" + body,
            "35d4ea34-f729-4336-b6ce-d6277ec3ac7c",
            1L,
        )

    @Test
    fun `MangaFire stale evidence is limited to reader 404`() {
        val body = if (System.getenv("CODE21_INTEGRATION") == "true") {
            java.io.File("/tmp/fire-event.json").readText()
        } else {
            """{"stage":"pages","source":"mangafire","outcome":"failed","code":"HTTP_ERROR","httpStatus":404,"pageFailureStage":"STALE_CHAPTER_MAPPING"}"""
        }
        val event = checkNotNull(StructuredDiagnosticSanitizer.sanitize(checkNotNull(decode(body))))
        event.attributes[DiagnosticAttribute.PROVIDER_PAGE_FAILURE_STAGE] shouldBe
            DiagnosticAttributeValue.Code(DiagnosticProviderPageFailureStage.STALE_CHAPTER_MAPPING)
        decode(body.replace("404", "403")) shouldBe null
        decode(body.replace("mangafire", "webcomics")) shouldBe null
    }

    @Test
    fun `counts survive sanitizer and are correlated by invocation`() {
        val event =
            checkNotNull(
                decode(
                    """{"stage":"lookup","source":"kagane","language":"pt-br","outcome":"published","published":4,"duplicates":2,"deferred":1,"terminal":false}""",
                ),
            )
        val sanitized = checkNotNull(StructuredDiagnosticSanitizer.sanitize(event))
        sanitized.outcome shouldBe DiagnosticOutcome.ACCEPTED
        sanitized.attributes[DiagnosticAttribute.ROUTER_PUBLISHED_COUNT] shouldBe DiagnosticAttributeValue.Number(4)
        sanitized.attributes[DiagnosticAttribute.ROUTER_DUPLICATE_COUNT] shouldBe DiagnosticAttributeValue.Number(2)
        sanitized.attributes[DiagnosticAttribute.ROUTER_DEFERRED_COUNT] shouldBe DiagnosticAttributeValue.Number(1)
        val failure =
            checkNotNull(
                decode(
                    """{"stage":"lookup","source":"onisaga","language":"en","outcome":"failed","code":"CHALLENGE_BLOCKED","httpStatus":403}""",
                ),
            )
        failure.operationId shouldBe event.operationId
    }

    @Test
    fun `HTTP operation is closed source specific failure metadata`() {
        val row = """
            {
              "stage":"lookup","source":"kagane","outcome":"failed","code":"CHALLENGE_BLOCKED",
              "httpStatus":403,"sourceHttpOperation":"SEARCH"
            }
        """.trimIndent()
        val event = checkNotNull(StructuredDiagnosticSanitizer.sanitize(checkNotNull(decode(row))))
        event.attributes[DiagnosticAttribute.ROUTER_HTTP_OPERATION] shouldBe
            DiagnosticAttributeValue.Code(DiagnosticRouterHttpOperation.SEARCH)
        decode(row.replace("SEARCH", "https://secret.test")) shouldBe null
        decode(row.replace("kagane", "mangaball")) shouldBe null
        decode(row.replace("SEARCH", "CHAPTER_SELECTION")) shouldBe null
        decode(row.replace("failed", "started")) shouldBe null
        decode(row.replace("\"httpStatus\":403,", "")) shouldBe null
    }

    @Test
    fun `rejects untrusted fields and non MangaAll emitters`() {
        decode("""{"stage":"lookup","source":"kagane","outcome":"started","url":"https://secret.test"}""") shouldBe null
        decode("""{"stage":"lookup","source":"kagane","outcome":"received","received":-1}""") shouldBe null
        decode("""{"stage":"lookup","source":"kagane","outcome":"started","language":"secret"}""") shouldBe null
        decode("""{"stage":"lookup","source":"kagane","outcome":"started"}""", "app.tsuzuki.other") shouldBe null
    }

    @Test
    fun `catalog only source is explicitly skipped without fabricating a request`() {
        val event = checkNotNull(
            decode(
                """{"stage":"lookup","source":"kagane","language":"pt-br","outcome":"not_reading_ready"}""",
            ),
        )
        val sanitized = checkNotNull(StructuredDiagnosticSanitizer.sanitize(event))
        sanitized.outcome shouldBe DiagnosticOutcome.SKIPPED
        sanitized.attributes[DiagnosticAttribute.PROVIDER_ERROR_CODE] shouldBe
            DiagnosticAttributeValue.Text("NOT_READING_READY")
        sanitized.attributes[DiagnosticAttribute.CANDIDATE_COUNT] shouldBe null
        decode(
            """{"stage":"lookup","source":"kagane","outcome":"not_reading_ready","httpStatus":200}""",
        ) shouldBe null
        decode(
            """{"stage":"lookup","source":"mangaball","outcome":"not_reading_ready"}""",
        ) shouldBe null
    }

    @Test
    fun `match detail breakdown validates complete partitions and rejects impossible counts`() {
        val row = """
            {
              "stage":"lookup","source":"webcomics","language":"en","outcome":"received",
              "received":4,"matched":3,"filtered":1,
              "primaryExact":1,"aliasExact":1,"qualifiedMatch":1,
              "detailVerified":1,"detailFailed":1,"detailUnverified":1,"authorPresent":1
            }
        """.trimIndent()
        val event = checkNotNull(decode(row))
        val sanitized = checkNotNull(StructuredDiagnosticSanitizer.sanitize(event))
        for (attribute in listOf(
            DiagnosticAttribute.ROUTER_PRIMARY_EXACT_COUNT,
            DiagnosticAttribute.ROUTER_ALIAS_EXACT_COUNT,
            DiagnosticAttribute.ROUTER_QUALIFIED_MATCH_COUNT,
            DiagnosticAttribute.ROUTER_DETAIL_VERIFIED_COUNT,
            DiagnosticAttribute.ROUTER_DETAIL_FAILED_COUNT,
            DiagnosticAttribute.ROUTER_DETAIL_UNVERIFIED_COUNT,
            DiagnosticAttribute.ROUTER_AUTHOR_PRESENT_COUNT,
        )) {
            sanitized.attributes[attribute] shouldBe DiagnosticAttributeValue.Number(1)
        }
        decode(row.replace("\"primaryExact\":1", "\"primaryExact\":2")) shouldBe null
        decode(row.replace("\"authorPresent\":1", "\"authorPresent\":4")) shouldBe null
        decode(row.replace(",\"detailFailed\":1", "")) shouldBe null
        decode(row.replace("\"received\"", "\"published\"")) shouldBe null
    }

    @Test
    fun `rejected metadata breakdown survives sanitizer without admitting candidates`() {
        val row = """
            {
              "stage":"lookup","source":"webcomics","language":"en","outcome":"received",
              "received":5,"matched":0,"filtered":5,
              "rejectedDetailVerified":1,"rejectedDetailFailed":1,
              "rejectedDetailUnverified":3,"rejectedAliasPresent":1,
              "rejectedPrefixUnqualified":1,"rejectedContainsNotPrefix":1,
              "rejectedTokenOverlapOnly":1,"rejectedNoUsableTitle":1,
              "rejectedNoTokenOverlap":1
            }
        """.trimIndent()
        val sanitized = checkNotNull(StructuredDiagnosticSanitizer.sanitize(checkNotNull(decode(row))))
        for (attribute in listOf(
            DiagnosticAttribute.ROUTER_REJECTED_DETAIL_VERIFIED_COUNT,
            DiagnosticAttribute.ROUTER_REJECTED_DETAIL_FAILED_COUNT,
            DiagnosticAttribute.ROUTER_REJECTED_ALIAS_PRESENT_COUNT,
            DiagnosticAttribute.ROUTER_REJECTED_PREFIX_UNQUALIFIED_COUNT,
            DiagnosticAttribute.ROUTER_REJECTED_CONTAINS_NOT_PREFIX_COUNT,
            DiagnosticAttribute.ROUTER_REJECTED_TOKEN_OVERLAP_COUNT,
            DiagnosticAttribute.ROUTER_REJECTED_NO_USABLE_TITLE_COUNT,
            DiagnosticAttribute.ROUTER_REJECTED_NO_TOKEN_OVERLAP_COUNT,
        )) {
            sanitized.attributes[attribute] shouldBe DiagnosticAttributeValue.Number(1)
        }
        sanitized.attributes[DiagnosticAttribute.ROUTER_REJECTED_DETAIL_UNVERIFIED_COUNT] shouldBe
            DiagnosticAttributeValue.Number(3)
        decode(row.replace("\"rejectedDetailFailed\":1", "\"rejectedDetailFailed\":2")) shouldBe null
        decode(row.replace("\"filtered\":5", "\"filtered\":4")) shouldBe null
        decode(row.replace("\"rejectedAliasPresent\":1", "\"rejectedAliasPresent\":6")) shouldBe null
        decode(row.replace("\"rejectedNoTokenOverlap\":1", "\"rejectedNoTokenOverlap\":2")) shouldBe null
        decode(row.replace("\"received\"", "\"published\"")) shouldBe null
    }

    @Test
    fun `new source page delivery survives structured diagnostic sanitization`() {
        val event = checkNotNull(
            decode(
                """{"stage":"pages","source":"webcomics","language":"pt-br","outcome":"received","published":12,"elapsedMs":100}""",
            ),
        )
        val sanitized = checkNotNull(StructuredDiagnosticSanitizer.sanitize(event))
        sanitized.stage shouldBe DiagnosticStage.READER
        sanitized.attributes[DiagnosticAttribute.MANGAALL_NETWORK_SOURCE] shouldBe
            DiagnosticAttributeValue.Code(DiagnosticMangaAllNetworkSource.WEBCOMICS)
        sanitized.attributes[DiagnosticAttribute.ROUTER_PUBLISHED_COUNT] shouldBe DiagnosticAttributeValue.Number(12)
    }

    @Test
    fun `webcomics title samples preserve diagnostic metadata without affecting routing`() {
        val query = """
            {"stage":"lookup","source":"webcomics","language":"pt","outcome":"title_sample",
            "sampleKind":"query","samplePage":1,"queryTitle":"Original title",
            "titleVariants":"Original title | Nome localizado","variantCount":2}
        """.trimIndent()
        val queryEvent = checkNotNull(StructuredDiagnosticSanitizer.sanitize(checkNotNull(decode(query))))
        queryEvent.attributes[DiagnosticAttribute.WEBCOMICS_QUERY_TITLE] shouldBe
            DiagnosticAttributeValue.Text("Original title")
        queryEvent.attributes[DiagnosticAttribute.WEBCOMICS_TITLE_VARIANTS] shouldBe
            DiagnosticAttributeValue.Text("Original title | Nome localizado")

        val candidate = """
            {"stage":"lookup","source":"webcomics","language":"pt","outcome":"title_sample",
            "sampleKind":"candidate","samplePage":1,"sampleRank":2,
            "searchTitle":"Nome localizado","detailTitle":"Original title",
            "searchTitleFields":"original_name[string]=Original title",
            "sampleDetailOutcome":"VERIFIED_WITH_ALIASES","titleMatchReason":"rejectedTokenOverlapOnly"}
        """.trimIndent()
        val result = checkNotNull(StructuredDiagnosticSanitizer.sanitize(checkNotNull(decode(candidate))))
        result.operationId shouldBe queryEvent.operationId
        result.outcome shouldBe DiagnosticOutcome.REJECTED
        result.attributes[DiagnosticAttribute.WEBCOMICS_SEARCH_TITLE] shouldBe
            DiagnosticAttributeValue.Text("Nome localizado")
        result.attributes[DiagnosticAttribute.WEBCOMICS_DETAIL_TITLE] shouldBe
            DiagnosticAttributeValue.Text("Original title")
        result.attributes[DiagnosticAttribute.WEBCOMICS_TITLE_MATCH_REASON] shouldBe
            DiagnosticAttributeValue.Text("rejectedTokenOverlapOnly")
        decode(candidate.replace("webcomics", "mangaball")) shouldBe null
        decode(candidate.replace("pt", "pt-br")) shouldBe null
        decode(candidate.replace("\"sampleRank\":2", "\"sampleRank\":21")) shouldBe null
        decode(candidate.replace("rejectedTokenOverlapOnly", "unknown")) shouldBe null
        val unsafe = candidate.replace("Nome localizado", "authorization: PRIVATE_TOKEN")
        val sanitized = checkNotNull(StructuredDiagnosticSanitizer.sanitize(checkNotNull(decode(unsafe))))
        sanitized.attributes[DiagnosticAttribute.WEBCOMICS_SEARCH_TITLE] shouldBe null
    }

    @Test
    fun `typed page failure is retained for MangaDex reader failures`() {
        val event = checkNotNull(
            decode(
                """{"stage":"pages","source":"mangadex","outcome":"failed","pageFailureStage":"AT_HOME_REQUEST_FAILED"}""",
            ),
        )
        val sanitized = checkNotNull(StructuredDiagnosticSanitizer.sanitize(event))
        sanitized.attributes[DiagnosticAttribute.PROVIDER_PAGE_FAILURE_STAGE] shouldBe
            DiagnosticAttributeValue.Code(DiagnosticProviderPageFailureStage.AT_HOME_REQUEST_FAILED)
        decode(
            """{"stage":"pages","source":"webcomics","outcome":"failed","pageFailureStage":"AT_HOME_REQUEST_FAILED"}""",
        ) shouldBe
            null
        decode(
            """{"stage":"lookup","source":"mangadex","outcome":"failed","pageFailureStage":"AT_HOME_REQUEST_FAILED"}""",
        ) shouldBe
            null
        decode("""{"stage":"pages","source":"mangadex","outcome":"failed","pageFailureStage":"unknown"}""") shouldBe
            null
    }
}
