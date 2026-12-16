package eu.kanade.tachiyomi.data.tsuzuki.diagnostics

import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Test

class MangaAllTraceSummaryTest {
    @Test
    fun `WEBTOON transport projection retains only closed subtype marker codes`() {
        val summary = MangaAllTraceSummary()
        summary.record(
            event(
                "provider_http_request",
                "session",
                "webtoon-op",
                "succeeded",
                buildJsonObject {
                    put("provider_id", value("app.tsuzuki.mangaall"))
                    put("mangaall_network_source", value("WEBTOON"))
                    put("provider_http_operation", value("SEARCH"))
                    put("http_status", value("200"))
                    put("webtoon_search_shape", value("HTML_WITH_REDIRECT_MARKER"))
                },
            ),
        )

        val report = Json.parseToJsonElement(summary.encode("export_complete=true")).jsonObject
        val operation = report.getValue("transportOperations").jsonArray.single().jsonObject
        operation.getValue("webtoonSearchShapes").jsonArray.single().jsonPrimitive.content shouldBe
            "HTML_WITH_REDIRECT_MARKER"
    }

    @Test
    fun `correlates late host markers without mixing sessions or guessing absent telemetry`() {
        val summary = MangaAllTraceSummary()
        val rows = listOf(
            router("session-one", "invocation-one", "started", 0),
            router("session-one", "invocation-one", "accepted", 7),
            router("session-one", "invocation-one", "accepted", 5),
            host("session-one", "invocation-one"),
            host("session-two", "invocation-one"),
        )
        val retained = StringBuilder()
        val writer = summary.observe(retained)
        rows.forEach { writer.append(it).append('\n') }
        retained.toString() shouldBe rows.joinToString("\n", postfix = "\n")

        val report = Json.parseToJsonElement(summary.encode("export_complete=false")).jsonObject
        report.getValue("hostInvocationsWithoutRetainedRouterTelemetry").jsonPrimitive.content shouldBe "1"
        val invocations = report.getValue("invocations").jsonArray
        invocations.size shouldBe 2
        invocations[0].jsonObject.getValue("canonicalTitleRef").jsonPrimitive.content shouldBe "opaque-title"
        invocations[1].jsonObject.getValue("routerTelemetryObserved").jsonPrimitive.content shouldBe "false"
        val facet = report.getValue("facets").jsonArray.single().jsonObject
        facet.getValue("language").jsonPrimitive.content shouldBe "pt-br"
        facet.getValue("source").jsonPrimitive.content shouldBe "MANGAFIRE"
        facet.getValue("maxObservedCounters").jsonObject
            .getValue("router_published_count").jsonPrimitive.content shouldBe "7"
        facet.getValue("outcomes").jsonObject.getValue("accepted").jsonPrimitive.content shouldBe "2"
    }

    @Test
    fun `rejected metadata counters are retained as per facet maxima`() {
        val summary = MangaAllTraceSummary()
        summary.record(
            event(
                "mangaall_router_progress",
                "session",
                "invocation",
                "succeeded",
                buildJsonObject {
                    put("provider_id", value("app.tsuzuki.mangaall"))
                    put("mangaall_network_source", value("WEBCOMICS"))
                    put("requested_language", value("en"))
                    put("router_rejected_detail_verified_count", value("1"))
                    put("router_rejected_detail_failed_count", value("2"))
                    put("router_rejected_detail_unverified_count", value("3"))
                    put("router_rejected_alias_present_count", value("4"))
                    put("router_rejected_prefix_unqualified_count", value("1"))
                    put("router_rejected_contains_not_prefix_count", value("2"))
                    put("router_rejected_token_overlap_count", value("3"))
                    put("router_rejected_no_usable_title_count", value("4"))
                    put("router_rejected_no_token_overlap_count", value("5"))
                },
            ),
        )
        val report = Json.parseToJsonElement(summary.encode("export_complete=true")).jsonObject
        val counters = report.getValue("facets").jsonArray.single().jsonObject
            .getValue("maxObservedCounters").jsonObject
        counters.getValue("router_rejected_detail_verified_count").jsonPrimitive.content shouldBe "1"
        counters.getValue("router_rejected_detail_failed_count").jsonPrimitive.content shouldBe "2"
        counters.getValue("router_rejected_detail_unverified_count").jsonPrimitive.content shouldBe "3"
        counters.getValue("router_rejected_alias_present_count").jsonPrimitive.content shouldBe "4"
        counters.getValue("router_rejected_prefix_unqualified_count").jsonPrimitive.content shouldBe "1"
        counters.getValue("router_rejected_contains_not_prefix_count").jsonPrimitive.content shouldBe "2"
        counters.getValue("router_rejected_token_overlap_count").jsonPrimitive.content shouldBe "3"
        counters.getValue("router_rejected_no_usable_title_count").jsonPrimitive.content shouldBe "4"
        counters.getValue("router_rejected_no_token_overlap_count").jsonPrimitive.content shouldBe "5"
    }

    @Test
    fun `reports projection truncation without truncating the raw history`() {
        val summary = MangaAllTraceSummary(limit = 1)
        val rows = listOf(host("session", "one"), router("session", "two", "accepted", 1))
        val retained = StringBuilder()
        val writer = summary.observe(retained)
        rows.forEach { writer.append(it).append('\n') }
        retained.toString() shouldBe rows.joinToString("\n", postfix = "\n")
        val report = Json.parseToJsonElement(summary.encode("export_complete=true")).jsonObject
        report.getValue("excludedRows").jsonPrimitive.content shouldBe "1"
        report.getValue("facets").jsonArray.size shouldBe 0
    }

    @Test
    fun `parse budget signals partial projection while preserving all raw rows`() {
        val summary = MangaAllTraceSummary(parseLimit = 1)
        val rows = listOf(host("session", "one"), host("session", "two"), host("session", "three"))
        val retained = StringBuilder()
        val writer = summary.observe(retained)
        rows.forEach { writer.append(it).append('\n') }
        retained.toString() shouldBe rows.joinToString("\n", postfix = "\n")
        summary.projectionComplete shouldBe false
        val report = Json.parseToJsonElement(summary.encode("export_complete=true")).jsonObject
        report.getValue("parsedRows").jsonPrimitive.content shouldBe "1"
        report.getValue("projectionBudgetSkippedRows").jsonPrimitive.content shouldBe "2"
        report.getValue("invocations").jsonArray.size shouldBe 1
    }

    @Test
    fun `links redirect hops but not orphan or cross-session network events`() {
        val summary = MangaAllTraceSummary()
        listOf(
            http("one", "second-hop", "first-hop", "failed", 403),
            http("one", "first-hop", "invocation", "succeeded", 302),
            http("two", "orphan", "invocation", "failed", 403),
            http("one", "loop", "loop", "failed", 500),
            host("one", "invocation"),
        ).forEach(summary::record)
        val report = Json.parseToJsonElement(summary.encode("export_complete=true")).jsonObject
        report.getValue("unlinkedTransportOperations").jsonPrimitive.content shouldBe "2"
        val operations = report.getValue("transportOperations").jsonArray.map { it.jsonObject }
            .associateBy { it.getValue("operationId").jsonPrimitive.content }
        val hop = operations.getValue("second-hop")
        hop.getValue("invocationOperationId").jsonPrimitive.content shouldBe "invocation"
        hop.getValue("hostRequestedLanguage").jsonPrimitive.content shouldBe "pt-br"
        hop.getValue("httpStatuses").jsonArray.single().jsonPrimitive.content shouldBe "403"
        operations.getValue("orphan").containsKey("invocationOperationId") shouldBe false
        operations.getValue("loop").containsKey("invocationOperationId") shouldBe false
    }

    @Test
    fun `transport projection retains bounded route sizes and closed WEBTOON and Webcomics shapes`() {
        val summary = MangaAllTraceSummary()
        fun row(
            id: String,
            source: String,
            operation: String,
            size: String,
            shape: String = "",
            webcomicsShape: String? = null,
            webtoonDocumentShape: String? = null,
        ) = event(
            "provider_http_request",
            "session",
            id,
            "succeeded",
            buildJsonObject {
                put("provider_id", value("app.tsuzuki.mangaall"))
                put("mangaall_network_source", value(source))
                put("provider_http_operation", value(operation))
                put("http_status", value("200"))
                put("http_response_chars_observed", value(size))
                put("webtoon_search_shape", value(shape))
                webcomicsShape?.let { put("webcomics_response_shape", value(it)) }
                webtoonDocumentShape?.let { put("webtoon_document_shape", value(it)) }
            },
        )
        summary.record(row("web", "WEBTOON", "SEARCH", "120000", "HTML_WITHOUT_MARKERS"))
        summary.record(row("web", "WEBTOON", "SEARCH", "100000", "raw html"))
        summary.record(row("dex", "MANGADEX", "INVENTORY", "2100000", "EXPECTED_MARKERS"))
        summary.record(row("dot", "MANGADOT", "INVENTORY", "450000"))
        summary.record(row("fire", "MANGAFIRE", "DETAIL", "650000"))
        summary.record(row("comics", "WEBCOMICS", "SEARCH", "90000", webcomicsShape = "SEARCH_VALID"))
        summary.record(row("webEmpty", "WEBTOON", "SEARCH", "500", "NO_RESULT_MARKERS"))
        summary.record(row("webMixed", "WEBTOON", "SEARCH", "500", "MIXED_RESULT_MARKERS"))
        summary.record(row("comicsEmpty", "WEBCOMICS", "SEARCH", "500", webcomicsShape = "SEARCH_EMPTY_TERMINAL"))
        summary.record(
            row("comicsInventory", "WEBCOMICS", "INVENTORY", "500", webcomicsShape = "INVENTORY_EMPTY_TERMINAL"),
        )
        summary.record(
            row("comicsUnattested", "WEBCOMICS", "DETAIL", "500", webcomicsShape = "DETAIL_IDENTITY_UNATTESTED"),
        )
        summary.record(
            row("comicsWrongShape", "WEBCOMICS", "DETAIL", "500", webcomicsShape = "INVENTORY_IMPLICIT_TERMINAL"),
        )
        summary.record(row("comicsMissing", "WEBCOMICS", "DETAIL", "500"))
        summary.record(row("webReader", "WEBTOON", "READER_ACCESS", "500"))
        summary.record(
            row("webInventory", "WEBTOON", "INVENTORY", "800", webtoonDocumentShape = "INVENTORY_NO_IDENTITY_MARKER"),
        )
        summary.record(
            row("webViewer", "WEBTOON", "READER_ACCESS", "900", webtoonDocumentShape = "VIEWER_NO_IMAGE_CONTAINER"),
        )
        summary.record(
            row("wrongShape", "WEBTOON", "READER_ACCESS", "500", webtoonDocumentShape = "INVENTORY_MARKERS_PRESENT"),
        )
        summary.record(
            row("foreignShape", "MANGADEX", "INVENTORY", "500", webtoonDocumentShape = "INVENTORY_MARKERS_PRESENT"),
        )
        summary.record(row("ball", "MANGABALL", "SEARCH", "120000", "EXPECTED_MARKERS"))
        summary.record(row("ballInventory", "MANGABALL", "INVENTORY", "2100000"))
        summary.record(row("unknown", "OTHER", "SEARCH", "120000", "EXPECTED_MARKERS"))
        summary.record(row("oversized", "ATSUMARU", "DETAIL", "999999999999", "EXPECTED_MARKERS"))
        val report = Json.parseToJsonElement(summary.encode("export_complete=true")).jsonObject
        val operations = report.getValue("transportOperations").jsonArray.map { it.jsonObject }
            .associateBy { it.getValue("operationId").jsonPrimitive.content }
        val web = operations.getValue("web")
        web.getValue("httpOperations").jsonArray.single().jsonPrimitive.content shouldBe "SEARCH"
        web.getValue("webtoonSearchShapes").jsonArray.single().jsonPrimitive.content shouldBe "HTML_WITHOUT_MARKERS"
        web.getValue("maxObservedResponseSizes").jsonObject
            .getValue("http_response_chars_observed").jsonPrimitive.content shouldBe "120000"
        operations.getValue("dex").getValue("maxObservedResponseSizes").jsonObject
            .getValue("http_response_chars_observed").jsonPrimitive.content shouldBe "2100000"
        operations.getValue("dot").getValue("maxObservedResponseSizes").jsonObject
            .getValue("http_response_chars_observed").jsonPrimitive.content shouldBe "450000"
        operations.getValue("fire").getValue("maxObservedResponseSizes").jsonObject
            .getValue("http_response_chars_observed").jsonPrimitive.content shouldBe "650000"
        operations.getValue("comics").getValue("webcomicsResponseShapes").jsonArray.single()
            .jsonPrimitive.content shouldBe "SEARCH_VALID"
        operations.getValue("comics").getValue("maxObservedResponseSizes").jsonObject
            .getValue("http_response_chars_observed").jsonPrimitive.content shouldBe "90000"
        web.getValue("shapeEligibleResponseRows").jsonPrimitive.content shouldBe "2"
        web.getValue("responseRowsWithoutKnownShape").jsonPrimitive.content shouldBe "1"
        operations.getValue("webEmpty").getValue("webtoonSearchShapes").jsonArray.single()
            .jsonPrimitive.content shouldBe "NO_RESULT_MARKERS"
        operations.getValue("webMixed").getValue("webtoonSearchShapes").jsonArray.single()
            .jsonPrimitive.content shouldBe "MIXED_RESULT_MARKERS"
        operations.getValue("comicsEmpty").getValue("webcomicsResponseShapes").jsonArray.single()
            .jsonPrimitive.content shouldBe "SEARCH_EMPTY_TERMINAL"
        operations.getValue("comicsInventory").getValue("webcomicsResponseShapes").jsonArray.single()
            .jsonPrimitive.content shouldBe "INVENTORY_EMPTY_TERMINAL"
        operations.getValue("comicsUnattested").getValue("webcomicsResponseShapes").jsonArray.single()
            .jsonPrimitive.content shouldBe "DETAIL_IDENTITY_UNATTESTED"
        operations.getValue("comicsWrongShape").containsKey("webcomicsResponseShapes") shouldBe false
        operations.getValue("comicsWrongShape").getValue("responseRowsWithoutKnownShape")
            .jsonPrimitive.content shouldBe "1"
        operations.getValue("comicsMissing").getValue("responseRowsWithoutKnownShape")
            .jsonPrimitive.content shouldBe "1"
        operations.getValue("webReader").getValue("shapeEligibleResponseRows").jsonPrimitive.content shouldBe "1"
        operations.getValue("webReader").getValue("responseRowsWithoutKnownShape").jsonPrimitive.content shouldBe "1"
        operations.getValue("webInventory").getValue("webtoonDocumentShapes").jsonArray.single()
            .jsonPrimitive.content shouldBe "INVENTORY_NO_IDENTITY_MARKER"
        operations.getValue("webViewer").getValue("webtoonDocumentShapes").jsonArray.single()
            .jsonPrimitive.content shouldBe "VIEWER_NO_IMAGE_CONTAINER"
        operations.getValue("wrongShape").containsKey("webtoonDocumentShapes") shouldBe false
        operations.getValue("wrongShape").getValue("responseRowsWithoutKnownShape").jsonPrimitive.content shouldBe "1"
        operations.getValue("foreignShape").containsKey("webtoonDocumentShapes") shouldBe false
        operations.getValue("dex").containsKey("webtoonSearchShapes") shouldBe false
        operations.getValue("ball").containsKey("maxObservedResponseSizes") shouldBe false
        operations.getValue("ballInventory").getValue("maxObservedResponseSizes").jsonObject
            .getValue("http_response_chars_observed").jsonPrimitive.content shouldBe "2100000"
        operations.getValue("unknown").containsKey("httpOperations") shouldBe false
        operations.getValue("oversized").containsKey("maxObservedResponseSizes") shouldBe false
    }

    @Test
    fun `separates retained persistence evidence from sampled Reader options and missing title references`() {
        val summary = MangaAllTraceSummary()
        summary.record(host("one", "invocation"))
        summary.record(
            event(
                "provider_reading_snapshot_result",
                "one",
                "snapshot",
                "partial",
                buildJsonObject {
                    put("provider_id", value("app.tsuzuki.mangaall"))
                    put("canonical_title_ref", value("opaque-title"))
                    put("mangaall_network_source", value("MANGAFIRE"))
                    put("language", value("pt-br"))
                    put("persisted_mapped_count", value("12"))
                    put("persisted_unmapped_count", value("3"))
                },
            ),
        )
        val facet = SmokeReaderFacet(
            source = "MANGAFIRE",
            language = "pt-br",
            observed = true,
            knownWorks = 1,
            eligibleWorks = 1,
            mappedRows = 1,
            matchingUnmapped = 0,
            matchingOtherChapter = 0,
            preDedup = 1,
            options = 1,
            labelEligible = 1,
            rejections = emptyMap(),
        )
        val work = SmokeWorkReport(
            query = "First",
            stages = emptyList(),
            ordinal = 1,
            canonicalTitleRef = "opaque-title",
            readerSamples = listOf(
                SmokeReaderSample("1", null, listOf(facet), 0),
                SmokeReaderSample("2", null, listOf(facet.copy(labelEligible = 0)), 0),
            ),
        )
        val smoke = MangaAllSmokeReport(
            runId = "test",
            startedAtMillis = 1,
            works = listOf(
                work,
                work.copy(query = "Alias", ordinal = 2),
                SmokeWorkReport("Unknown", emptyList(), ordinal = 3),
            ),
        )
        val result = Json.parseToJsonElement(summary.encode("export_complete=true", smoke)).jsonObject
        val evidence = result.getValue("hostEvidence").jsonArray.single().jsonObject
        evidence.getValue("maxObservedCounters").jsonObject
            .getValue("persisted_mapped_count").jsonPrimitive.content shouldBe "12"
        val works = result.getValue("works").jsonArray.map { it.jsonObject }
        works[0].getValue("retainedInvocationCount").jsonPrimitive.content shouldBe "1"
        works[0].getValue("sameTitleInMultipleSmokeWorks").jsonPrimitive.content shouldBe "true"
        val reader = works[0].getValue("readerFacets").jsonArray.single().jsonObject
        reader.getValue("reportedSamples").jsonPrimitive.content shouldBe "2"
        reader.getValue("samplesWithEligibleOptions").jsonPrimitive.content shouldBe "1"
        works[2].getValue("association").jsonPrimitive.content shouldBe "NO_TITLE_REFERENCE"
        works[2].containsKey("retainedInvocationCount") shouldBe false
    }

    @Test
    fun `page probe links only its exact parent and rejects conflicting title references`() {
        val summary = MangaAllTraceSummary()
        fun invocation(id: String, parent: String, title: String) = buildJsonObject {
            put("name", "mangaall_router_invocation")
            put("sessionId", "session")
            put("operationId", id)
            put("parentOperationId", parent)
            put("stage", "reader")
            put("outcome", "started")
            put(
                "attributes",
                buildJsonObject {
                    put("provider_id", value("app.tsuzuki.mangaall"))
                    put("canonical_title_ref", value(title))
                    put("requested_language", value("pt-br"))
                },
            )
        }.toString()
        listOf(
            invocation("matched", "probe", "opaque-title"),
            invocation("other-title", "probe", "different-title"),
            invocation("other-probe", "different-probe", "opaque-title"),
        ).forEach(summary::record)
        val work = SmokeWorkReport(
            query = "First",
            stages = emptyList(),
            canonicalTitleRef = "opaque-title",
            pageProbes = listOf(
                SmokePageProbe("1", null, "MANGAFIRE", "pt-br", "probe", SmokeOutcome.PARTIAL, 0),
            ),
        )
        val smoke = MangaAllSmokeReport(runId = "test", startedAtMillis = 1, works = listOf(work))
        val result = Json.parseToJsonElement(summary.encode("export_complete=true", smoke)).jsonObject
        val probe = result.getValue("works").jsonArray.single().jsonObject
            .getValue("pageProbes").jsonArray.single().jsonObject
        probe.getValue("retainedInvocations").jsonArray.single().jsonObject
            .getValue("operationId").jsonPrimitive.content shouldBe "matched"
    }

    @Test
    fun `reports missing host attribution and quarantines contradictory invocation markers`() {
        val summary = MangaAllTraceSummary()
        summary.record(host("one", "invocation"))
        summary.record(host("one", "invocation").replace("opaque-title", "conflicting-title"))
        summary.record(
            event(
                "provider_reading_reconciled_writes",
                "one",
                "write",
                "succeeded",
                buildJsonObject { put("canonical_title_ref", value("opaque-title")) },
            ),
        )
        summary.record(
            event(
                "provider_reading_snapshot_result",
                "one",
                "snapshot",
                "succeeded",
                buildJsonObject { put("provider_id", value("app.tsuzuki.mangaall")) },
            ),
        )
        val work = SmokeWorkReport("First", emptyList(), canonicalTitleRef = "opaque-title")
        val smoke = MangaAllSmokeReport(runId = "test", startedAtMillis = 1, works = listOf(work))
        val result = Json.parseToJsonElement(summary.encode("export_complete=true", smoke)).jsonObject
        result.getValue("hostEvidenceWithoutProviderAttribution").jsonPrimitive.content shouldBe "1"
        result.getValue("mangaallHostEvidenceWithoutCorrelation").jsonPrimitive.content shouldBe "1"
        result.getValue("invocations").jsonArray.single().jsonObject
            .getValue("conflictingIdentity").jsonPrimitive.content shouldBe "true"
        result.getValue("works").jsonArray.single().jsonObject
            .getValue("retainedInvocationCount").jsonPrimitive.content shouldBe "0"
    }

    @Test
    fun `actual Reader transfer and visible drawing remain distinct from page-list results`() {
        val summary = MangaAllTraceSummary()
        val attributes = buildJsonObject {
            put("canonical_title_ref", value("opaque-title"))
            put("canonical_chapter_ref", value("opaque-chapter"))
            put("page_index", value("0"))
            put("page_bytes", value("1200"))
        }
        summary.record(event("reader_page_load", "one", "transfer", "ready", attributes))
        val drawn = JsonObject(
            attributes + ("reader_presentation_phase" to value("visible_draw")),
        )
        summary.record(event("reader_page_presentation", "one", "presentation", "succeeded", drawn))
        val result = Json.parseToJsonElement(summary.encode("export_complete=true")).jsonObject
        val rows = result.getValue("readerPresentationEvidence").jsonArray.map { it.jsonObject }
        rows.size shouldBe 2
        rows[0].getValue("event").jsonPrimitive.content shouldBe "reader_page_load"
        rows[0].containsKey("presentationPhase") shouldBe false
        rows[1].getValue("presentationPhase").jsonPrimitive.content shouldBe "visible_draw"
        rows[1].getValue("canonicalChapterRef").jsonPrimitive.content shouldBe "opaque-chapter"
        result.getValue("invocations").jsonArray.size shouldBe 0
    }

    @Test
    fun `retains explicit source skips and redirect rejection without inventing candidate counts`() {
        val summary = MangaAllTraceSummary()
        summary.record(
            event(
                "mangaall_router_progress",
                "session",
                "lookup",
                "skipped",
                buildJsonObject {
                    put("provider_id", value("app.tsuzuki.mangaall"))
                    put("mangaall_network_source", value("KAGANE"))
                    put("requested_language", value("pt-br"))
                    put("provider_error_code", value("NOT_READING_READY"))
                },
            ),
        )
        summary.record(
            event(
                "provider_http_request",
                "session",
                "redirect",
                "failed",
                buildJsonObject {
                    put("provider_id", value("app.tsuzuki.mangaall"))
                    put("mangaall_network_source", value("MANGABALL"))
                    put("http_status", value("301"))
                    put("provider_http_failure", value("REDIRECT_POLICY"))
                    put("provider_http_redirect_reason", value("ORIGIN_HOST_CHANGED"))
                },
            ),
        )
        val result = Json.parseToJsonElement(summary.encode("export_complete=true")).jsonObject
        val facet = result.getValue("facets").jsonArray.single().jsonObject
        facet.getValue("codes").jsonArray.single().jsonPrimitive.content shouldBe "NOT_READING_READY"
        facet.getValue("maxObservedCounters").jsonObject.isEmpty() shouldBe true
        val transport = result.getValue("transportOperations").jsonArray.single().jsonObject
        transport.getValue("redirectReasons").jsonArray.single().jsonPrimitive.content shouldBe "ORIGIN_HOST_CHANGED"
    }

    @Test
    fun `cursor termination is attributed to its exact source work and not aggregate publication`() {
        val summary = MangaAllTraceSummary()
        fun cursor(work: String, outcome: String, more: Boolean, page: Int) = event(
            "provider_reading_cursor_state",
            "session",
            "target",
            outcome,
            buildJsonObject {
                put("provider_id", value("app.tsuzuki.mangaall"))
                put("canonical_title_ref", value("opaque-title"))
                put("mangaall_network_source", value("MANGAFIRE"))
                put("requested_language", value("en"))
                put("catalog_item_ref", value(work))
                put("provider_coverage_has_more", value(more.toString()))
                put("page_index", value(page.toString()))
            },
        )
        summary.record(cursor("work-one", "succeeded", false, 1))
        summary.record(cursor("work-two", "partial", true, 2))
        summary.record(cursor("work-two", "failed", false, 3))
        summary.record(
            event(
                "provider_reading_target_publication",
                "session",
                "target",
                "partial",
                buildJsonObject {
                    put("provider_id", value("app.tsuzuki.mangaall"))
                    put("canonical_title_ref", value("opaque-title"))
                },
            ),
        )
        val report = Json.parseToJsonElement(summary.encode("export_complete=true")).jsonObject
        val rows = report.getValue("hostEvidence").jsonArray.map { it.jsonObject }
        val cursors = rows.filter { it.getValue("event").jsonPrimitive.content == "provider_reading_cursor_state" }
            .associateBy { it.getValue("sourceWorkRef").jsonPrimitive.content }
        cursors.size shouldBe 2
        cursors.getValue("work-one").getValue("terminalPageObserved").jsonPrimitive.content shouldBe "true"
        cursors.getValue("work-two").getValue("terminalPageObserved").jsonPrimitive.content shouldBe "false"
        cursors.getValue("work-two").getValue("continuationPageObserved").jsonPrimitive.content shouldBe "true"
        val publication = rows.single {
            it.getValue("event").jsonPrimitive.content ==
                "provider_reading_target_publication"
        }
        publication.containsKey("terminalPageObserved") shouldBe false
    }

    @Test
    fun `technical receipt readbacks count distinct exact source facets without changing aggregate result`() {
        val summary = MangaAllTraceSummary()
        fun receipt(id: String, work: String, language: String, reason: String, outcome: String) = event(
            "provider_reading_cursor_persistence",
            "session",
            id,
            outcome,
            buildJsonObject {
                put("provider_id", value("app.tsuzuki.mangaall"))
                put("canonical_title_ref", value("opaque-title"))
                put("mangaall_network_source", value("MANGADOT"))
                put("requested_language", value(language))
                put("catalog_item_ref", value(work))
                put("source_schedule_reason", value(reason))
                put("observation_count", value("10"))
            },
        )
        summary.record(receipt("one", "work-one", "en", "TECHNICAL_INVENTORY_RECORDED", "succeeded"))
        summary.record(receipt("two", "work-one", "en", "TECHNICAL_INVENTORY_RECORDED", "succeeded"))
        summary.record(receipt("three", "work-one", "pt-br", "TECHNICAL_INVENTORY_RECORDED", "succeeded"))
        summary.record(receipt("four", "work-two", "en", "TECHNICAL_INVENTORY_NOT_VERIFIED", "partial"))
        summary.record(receipt("five", "work-three", "en", "CURSOR_READBACK_MATCHED", "succeeded"))
        summary.record(receipt("six", "work-four", "en", "TECHNICAL_INVENTORY_RECORDED", "failed"))
        summary.record(receipt("seven", "work-five", "pt-br", "AUTHORIZATION_CHANGED", "partial"))
        val smoke = MangaAllSmokeReport(
            runId = "test",
            startedAtMillis = 1,
            works = listOf(SmokeWorkReport("First", emptyList(), canonicalTitleRef = "opaque-title")),
        )
        val result = Json.parseToJsonElement(summary.encode("export_complete=true", smoke)).jsonObject
        val work = result.getValue("works").jsonArray.single().jsonObject
        work.getValue("retainedVerifiedTechnicalSourceCount").jsonPrimitive.content shouldBe "2"
        work.getValue("association").jsonPrimitive.content shouldBe "TITLE_REFERENCE_ONLY"
        val coverage = work.getValue("technicalCoverageEvidence").jsonArray.map { it.jsonObject }
        coverage.size shouldBe 7
        coverage.any {
            it.getValue("operationId").jsonPrimitive.content == "seven" &&
                it.getValue("scheduleReason").jsonPrimitive.content == "AUTHORIZATION_CHANGED" &&
                it.getValue("language").jsonPrimitive.content == "pt-br"
        } shouldBe true
        coverage.any {
            it.getValue("operationId").jsonPrimitive.content == "six" &&
                it.getValue("scheduleReason").jsonPrimitive.content == "TECHNICAL_INVENTORY_RECORDED" &&
                it.getValue("outcomes").jsonObject.getValue("failed").jsonPrimitive.content == "1"
        } shouldBe true
    }

    @Test
    fun `native page structure remains source and facet scoped and is never summed across retries`() {
        val summary = MangaAllTraceSummary()
        fun page(source: String, work: String, language: String, count: String) = event(
            "provider_reading_page_detail",
            "session",
            "target",
            "partial",
            buildJsonObject {
                put("provider_id", value("app.tsuzuki.mangaall"))
                put("canonical_title_ref", value("opaque-title"))
                put("catalog_item_ref", value(work))
                put("mangaall_network_source", value(source))
                put("requested_language", value(language))
                put("provider_page_unknown_identity_count", value(count))
                put("provider_page_native_title_blocks_number_count", value(count))
                put("provider_page_low_confidence_count", value("257"))
            },
        )
        summary.record(page("MANGADOT", "one", "en", "125"))
        summary.record(page("MANGADOT", "one", "en", "100"))
        summary.record(page("MANGADOT", "two", "pt-br", "30"))
        summary.record(page("MANGAFIRE", "three", "en", "200"))
        val rows = Json.parseToJsonElement(summary.encode("export_complete=true")).jsonObject
            .getValue("hostEvidence").jsonArray.map { it.jsonObject }
        rows.size shouldBe 2
        val first = rows.single { it.getValue("sourceWorkRef").jsonPrimitive.content == "one" }
        first.getValue("language").jsonPrimitive.content shouldBe "en"
        first.getValue("outcomes").jsonObject.getValue("partial").jsonPrimitive.content shouldBe "2"
        val counters = first.getValue("maxObservedCounters").jsonObject
        counters.getValue("provider_page_unknown_identity_count").jsonPrimitive.content shouldBe "125"
        counters.getValue("provider_page_native_title_blocks_number_count").jsonPrimitive.content shouldBe "125"
        counters["provider_page_low_confidence_count"] shouldBe null
        val second = rows.single { it.getValue("sourceWorkRef").jsonPrimitive.content == "two" }
        second.getValue("language").jsonPrimitive.content shouldBe "pt-br"
        second.getValue("maxObservedCounters").jsonObject
            .getValue("provider_page_unknown_identity_count").jsonPrimitive.content shouldBe "30"
    }

    @Test
    fun `source association projection preserves rejection reason and exact pseudonymous facet`() {
        val summary = MangaAllTraceSummary()
        fun association(work: String, verification: String, count: String) = event(
            "provider_reading_source_association",
            "session",
            "target",
            "rejected",
            buildJsonObject {
                put("provider_id", value("app.tsuzuki.mangaall"))
                put("canonical_title_ref", value("opaque-title"))
                put("mangaall_network_source", value("MANGADOT"))
                put("requested_language", value("en"))
                put("catalog_item_ref", value(work))
                put("provider_work_verification", value(verification))
                put("provider_edition_qualification", value("UNRESOLVED"))
                put("provider_source_creator_count", value(count))
                put("provider_verified_creator_count", value("1"))
            },
        )
        summary.record(association("one", "AUTHOR_CONFLICT", "2"))
        summary.record(association("one", "MISSING_AUTHOR_EVIDENCE", "0"))
        summary.record(association("two", "AUTHOR_CONFLICT", "3"))
        val report = Json.parseToJsonElement(summary.encode("export_complete=true")).jsonObject
        val rows = report.getValue("hostEvidence").jsonArray.map { it.jsonObject }
        rows.size shouldBe 3
        val first = rows.single {
            it.getValue("sourceWorkRef").jsonPrimitive.content == "one" &&
                it.getValue("workVerification").jsonPrimitive.content == "AUTHOR_CONFLICT"
        }
        first.getValue("language").jsonPrimitive.content shouldBe "en"
        first.getValue("editionQualification").jsonPrimitive.content shouldBe "UNRESOLVED"
        first.getValue("maxObservedCounters").jsonObject
            .getValue("provider_source_creator_count").jsonPrimitive.content shouldBe "2"
    }

    @Test
    fun `Webcomics title samples retain closed filter outcomes separately from progress and raw titles`() {
        val summary = MangaAllTraceSummary()
        fun sample(
            session: String,
            page: Int,
            reason: String? = null,
            detail: String = "VERIFIED_NO_ALIASES",
            source: String = "WEBCOMICS",
        ) = event(
            "mangaall_webcomics_title_sample",
            session,
            "invocation",
            if (reason == null) {
                "started"
            } else if (reason == "matched") {
                "accepted"
            } else {
                "rejected"
            },
            buildJsonObject {
                put("provider_id", value("app.tsuzuki.mangaall"))
                put("mangaall_network_source", value(source))
                put("requested_language", value("en"))
                put("webcomics_sample_page", value(page.toString()))
                put("webcomics_sample_kind", value(if (reason == null) "query" else "candidate"))
                put("webcomics_search_title", value("unprojected public title"))
                reason?.let {
                    put("candidate_index", value("1"))
                    put("webcomics_title_match_reason", value(it))
                    put("webcomics_sample_detail_outcome", value(detail))
                }
            },
        )
        listOf(
            sample("one", 1),
            sample("one", 1, "rejectedTokenOverlapOnly"),
            sample("one", 1, "rejectedTokenOverlapOnly"),
            sample("one", 1, "matched", "DETAIL_FAILED"),
            sample("one", 2, "matched"),
            sample("two", 1, "matched"),
            sample("one", 1, "matched", source = "MANGADOT"),
            sample("one", 1, "arbitrary reason"),
            host("one", "invocation"),
        ).forEach(summary::record)
        val encoded = summary.encode("export_complete=true")
        encoded.contains("unprojected public title") shouldBe false
        encoded.contains("arbitrary reason") shouldBe false
        val report = Json.parseToJsonElement(encoded).jsonObject
        report.getValue("malformedRows").jsonPrimitive.content shouldBe "1"
        report.getValue("facets").jsonArray.isEmpty() shouldBe true
        report.getValue("hostInvocationsWithoutRetainedRouterTelemetry").jsonPrimitive.content shouldBe "1"
        val rows = report.getValue("webcomicsTitleSamples").jsonArray.map { it.jsonObject }
        rows.size shouldBe 3
        val first = rows.first()
        first.getValue("hostInvocationCorrelated").jsonPrimitive.content shouldBe "true"
        first.getValue("querySampleRows").jsonPrimitive.content shouldBe "1"
        val counts = first.getValue("candidateSampleRowsByReasonAndDetail").jsonObject
        counts.getValue("rejectedTokenOverlapOnly:VERIFIED_NO_ALIASES").jsonPrimitive.content shouldBe "2"
        counts.getValue("matched:DETAIL_FAILED").jsonPrimitive.content shouldBe "1"
        rows.last().getValue("hostInvocationCorrelated").jsonPrimitive.content shouldBe "false"
    }

    private fun http(session: String, id: String, parent: String, outcome: String, status: Int) =
        buildJsonObject {
            put("name", "provider_http_request")
            put("sessionId", session)
            put("operationId", id)
            put("parentOperationId", parent)
            put("stage", "read")
            put("outcome", outcome)
            put(
                "attributes",
                buildJsonObject {
                    put("provider_id", value("app.tsuzuki.mangaall"))
                    put("mangaall_network_source", value("MANGAFIRE"))
                    put("http_status", value(status.toString()))
                },
            )
        }.toString()

    private fun host(session: String, id: String) = event(
        "mangaall_router_invocation",
        session,
        id,
        "started",
        buildJsonObject {
            put("provider_id", value("app.tsuzuki.mangaall"))
            put("canonical_title_ref", value("opaque-title"))
            put("requested_language", value("pt-br"))
        },
    )

    private fun router(session: String, id: String, outcome: String, count: Int) = event(
        "mangaall_router_progress",
        session,
        id,
        outcome,
        buildJsonObject {
            put("provider_id", value("app.tsuzuki.mangaall"))
            put("mangaall_network_source", value("MANGAFIRE"))
            put("requested_language", value("pt-br"))
            put("router_published_count", value(count.toString()))
        },
    )

    private fun event(name: String, session: String, id: String, outcome: String, attributes: JsonObject) =
        buildJsonObject {
            put("name", name)
            put("sessionId", session)
            put("operationId", id)
            put("stage", "lookup")
            put("outcome", outcome)
            put("attributes", attributes)
        }.toString()

    private fun value(text: String) = buildJsonObject { put("value", text) }
}
