package eu.kanade.tachiyomi.data.tsuzuki.diagnostics

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Bounded projection of retained router evidence, not a census of provider requests.
 * Correlation uses session + invocation, never timestamp proximity or title similarity.
 */
internal class MangaAllTraceSummary(
    private val limit: Int = 8192,
    private val parseLimit: Long = 250_000,
) {
    private data class InvocationKey(val session: String, val operation: String)

    private data class FacetKey(
        val invocation: InvocationKey,
        val stage: String,
        val source: String,
        val language: String?,
    )

    private class Invocation {
        var titleRef: String? = null
        var parent: String? = null
        var requestedLanguage: String? = null
        val outcomes = sortedMapOf<String, Int>()
        var routerObserved = false
        var conflicting = false
    }

    private class Facet {
        val outcomes = sortedMapOf<String, Int>()
        val codes = sortedSetOf<String>()
        val maxima = sortedMapOf<String, Long>()
    }

    private data class WebcomicsSampleKey(
        val invocation: InvocationKey,
        val language: String,
        val page: Long,
    )

    private class WebcomicsSamples {
        var queryRows = 0
        val candidateRowsByReasonAndDetail = sortedMapOf<String, Int>()
    }

    private class Transport(
        val kind: String,
    ) {
        var parent: String? = null
        var source: String? = null
        var conflicting = false
        val outcomes = sortedMapOf<String, Int>()
        val statuses = sortedSetOf<Int>()
        val failures = sortedSetOf<String>()
        val redirectReasons = sortedSetOf<String>()
        val httpOperations = sortedSetOf<String>()
        val webtoonSearchShapes = sortedSetOf<String>()
        val webtoonDocumentShapes = sortedSetOf<String>()
        val webcomicsResponseShapes = sortedSetOf<String>()
        var shapeEligibleResponses = 0
        var responsesWithoutKnownShape = 0
        val responseSizeMaxima = sortedMapOf<String, Long>()
    }

    private data class EvidenceKey(
        val titleRef: String,
        val session: String,
        val operation: String,
        val name: String,
        val source: String?,
        val language: String?,
        val reason: String?,
        val sourceWorkRef: String?,
        val verification: String?,
        val editionQualification: String?,
    )

    private class Evidence {
        val outcomes = sortedMapOf<String, Int>()
        val maxima = sortedMapOf<String, Long>()
        var maxDurationMillis: Long? = null
        var terminalPageObserved = false
        var continuationPageObserved = false
    }

    private data class ReaderKey(
        val session: String,
        val operation: String,
        val titleRef: String?,
        val chapterRef: String?,
        val index: Long,
        val name: String,
        val phase: String?,
    )

    private val readerEvidence = linkedMapOf<ReaderKey, Evidence>()
    private val evidence = linkedMapOf<EvidenceKey, Evidence>()
    private val transport = linkedMapOf<InvocationKey, Transport>()
    private val invocations = linkedMapOf<InvocationKey, Invocation>()
    private val facets = linkedMapOf<FacetKey, Facet>()
    private val webcomicsSamples = linkedMapOf<WebcomicsSampleKey, WebcomicsSamples>()
    private var parsedRows = 0L
    private var projectionBudgetSkippedRows = 0L
    private var excludedRows = 0L
    private var malformedRows = 0L
    private var hostEvidenceWithoutProvider = 0L
    private var hostEvidenceWithoutCorrelation = 0L

    init {
        require(limit > 0)
        require(parseLimit > 0)
    }

    /**
     * History export emits one complete JSON record per append(CharSequence), followed by a newline.
     * Preserve the original writer and exact exported records even when projection is bounded.
     */
    fun observe(output: Appendable): Appendable = object : Appendable by output {
        override fun append(csq: CharSequence?): Appendable {
            output.append(csq)
            csq?.let { record(it.toString()) }
            return this
        }
    }

    fun record(line: String) {
        if (EVENT_NAMES.none { line.contains(it) }) return
        // Projection runs during the locked raw export. Keep its additional parsing work bounded;
        // the raw JSONL writer is never limited by this derived summary budget.
        if (parsedRows >= parseLimit) {
            projectionBudgetSkippedRows++
            return
        }
        parsedRows++
        try {
            val event = Json.parseToJsonElement(line) as? JsonObject ?: error("Invalid event")
            val name = event.text("name") ?: return
            if (name !in EVENT_NAMES) return
            val attrs = event["attributes"] as? JsonObject ?: error("Missing attributes")
            if (name in READER_NAMES) {
                recordReader(name, event, attrs)
                return
            }
            if (name in EVIDENCE_NAMES) {
                recordEvidence(name, event, attrs)
                return
            }
            if (attrs.value("provider_id") != "app.tsuzuki.mangaall") return
            val key = InvocationKey(
                requireNotNull(event.text("sessionId")),
                requireNotNull(event.text("operationId")),
            )
            val outcome = requireNotNull(event.text("outcome"))
            if (name == "mangaall_webcomics_title_sample") {
                recordWebcomicsSample(key, event, attrs, outcome)
                return
            }
            if (name == "provider_http_request" || name == "provider_browser_request") {
                recordTransport(key, name, event, attrs, outcome)
                return
            }
            val invocation = invocations[key] ?: if (invocations.size < limit) {
                Invocation().also { invocations[key] = it }
            } else {
                excludedRows++
                return
            }
            if (name == "mangaall_router_invocation") {
                val title = attrs.value("canonical_title_ref")
                val parent = event.text("parentOperationId")
                val language = attrs.value("requested_language")
                if (conflicts(invocation.titleRef, title) ||
                    conflicts(invocation.parent, parent) ||
                    conflicts(invocation.requestedLanguage, language)
                ) {
                    invocation.conflicting = true
                }
                invocation.titleRef = invocation.titleRef ?: title
                invocation.parent = invocation.parent ?: parent
                invocation.requestedLanguage = invocation.requestedLanguage ?: language
                invocation.outcomes.increment(outcome)
                return
            }
            invocation.routerObserved = true
            val facetKey = FacetKey(
                key,
                requireNotNull(event.text("stage")),
                requireNotNull(attrs.value("mangaall_network_source")),
                attrs.value("requested_language"),
            )
            val facet = facets[facetKey] ?: if (facets.size < limit) {
                Facet().also { facets[facetKey] = it }
            } else {
                excludedRows++
                return
            }
            facet.outcomes.increment(outcome)
            attrs.value("provider_error_code")?.let(facet.codes::add)
            for (counter in COUNTERS) {
                val count = attrs.value(counter)?.toLongOrNull()?.takeIf { it >= 0 } ?: continue
                facet.maxima[counter] = maxOf(facet.maxima[counter] ?: 0L, count)
            }
        } catch (_: Exception) {
            malformedRows++
        }
    }

    /** Title samples describe router filtering, not admitted works or chapter authorization. */
    private fun recordWebcomicsSample(
        invocation: InvocationKey,
        event: JsonObject,
        attrs: JsonObject,
        outcome: String,
    ) {
        if (event.text("stage") != "lookup" || attrs.value("mangaall_network_source") != "WEBCOMICS") return
        val language = attrs.value("requested_language")?.takeIf { it in setOf("en", "pt", "es") }
            ?: error("Missing sample language")
        val page = attrs.value("webcomics_sample_page")?.toLongOrNull()?.takeIf { it in 1..64 }
            ?: error("Invalid sample page")
        val kind = attrs.value("webcomics_sample_kind")
        val reasonAndDetail = when (kind) {
            "query" -> {
                require(outcome == "started")
                null
            }
            "candidate" -> {
                val reason = attrs.value("webcomics_title_match_reason")?.takeIf { it in WEBCOMICS_TITLE_REASONS }
                    ?: error("Invalid sample reason")
                val detail = attrs.value("webcomics_sample_detail_outcome")?.takeIf { it in WEBCOMICS_DETAIL_OUTCOMES }
                    ?: error("Invalid sample detail outcome")
                require(attrs.value("candidate_index")?.toLongOrNull()?.let { it in 1..20 } == true)
                require(outcome == if (reason == "matched") "accepted" else "rejected")
                "$reason:$detail"
            }
            else -> error("Invalid sample kind")
        }
        val key = WebcomicsSampleKey(invocation, language, page)
        val samples = webcomicsSamples[key] ?: if (webcomicsSamples.size < limit) {
            WebcomicsSamples().also { webcomicsSamples[key] = it }
        } else {
            excludedRows++
            return
        }
        if (reasonAndDetail == null) {
            samples.queryRows++
        } else {
            samples.candidateRowsByReasonAndDetail.increment(reasonAndDetail)
        }
    }

    private fun recordReader(name: String, event: JsonObject, attrs: JsonObject) {
        val index = attrs.value("page_index")?.toLongOrNull()?.takeIf { it >= 0 } ?: error("Missing page index")
        val key = ReaderKey(
            session = requireNotNull(event.text("sessionId")),
            operation = requireNotNull(event.text("operationId")),
            titleRef = attrs.value("canonical_title_ref"),
            chapterRef = attrs.value("canonical_chapter_ref"),
            index = index,
            name = name,
            phase = attrs.value("reader_presentation_phase"),
        )
        val item = readerEvidence[key] ?: if (readerEvidence.size < limit) {
            Evidence().also { readerEvidence[key] = it }
        } else {
            excludedRows++
            return
        }
        item.outcomes.increment(requireNotNull(event.text("outcome")))
        for (counter in READER_COUNTERS) {
            val count = attrs.value(counter)?.toLongOrNull()?.takeIf { it >= 0 } ?: continue
            item.maxima[counter] = maxOf(item.maxima[counter] ?: 0L, count)
        }
        event.text("durationMillis")?.toLongOrNull()?.takeIf { it >= 0 }?.let {
            item.maxDurationMillis = maxOf(item.maxDurationMillis ?: 0L, it)
        }
    }

    private fun recordEvidence(name: String, event: JsonObject, attrs: JsonObject) {
        val nativePage = name == "provider_reading_page_detail"
        // Historical MangaFire detail events lack target correlation and have
        // a different schema. Only project the new MangaDot structure rows.
        if (nativePage && attrs.value("mangaall_network_source") != "MANGADOT") return
        val provider = attrs.value("provider_id")
        // Absence of attribution is an instrumentation gap, not proof of source or query absence.
        if (provider == null) {
            hostEvidenceWithoutProvider++
            return
        }
        if (provider != "app.tsuzuki.mangaall") return
        val title = attrs.value("canonical_title_ref")
        val session = event.text("sessionId")
        val operation = event.text("operationId")
        if (title == null || session == null || operation == null) {
            hostEvidenceWithoutCorrelation++
            return
        }
        if (nativePage && (
                attrs.value("catalog_item_ref").isNullOrBlank() ||
                    attrs.value("requested_language").isNullOrBlank()
                )
        ) {
            hostEvidenceWithoutCorrelation++
            return
        }
        val key = EvidenceKey(
            title,
            session,
            operation,
            name,
            attrs.value("mangaall_network_source"),
            attrs.value("language") ?: attrs.value("requested_language"),
            attrs.value("source_schedule_reason"),
            attrs.value("catalog_item_ref"),
            attrs.value("provider_work_verification").takeIf { name == "provider_reading_source_association" },
            attrs.value("provider_edition_qualification").takeIf { name == "provider_reading_source_association" },
        )
        val item = evidence[key] ?: if (evidence.size < limit) {
            Evidence().also { evidence[key] = it }
        } else {
            excludedRows++
            return
        }
        val outcome = requireNotNull(event.text("outcome"))
        item.outcomes.increment(outcome)
        if (name == "provider_reading_cursor_state" && key.sourceWorkRef != null) {
            when (attrs.value("provider_coverage_has_more")) {
                "false" -> if (outcome == "succeeded") item.terminalPageObserved = true
                "true" -> if (outcome == "partial" || outcome == "succeeded") item.continuationPageObserved = true
            }
        }
        for (counter in EVIDENCE_COUNTERS) {
            val count = attrs.value(counter)?.toLongOrNull()?.takeIf { it >= 0 } ?: continue
            item.maxima[counter] = maxOf(item.maxima[counter] ?: 0L, count)
        }
        if (nativePage) {
            for (counter in NATIVE_PAGE_COUNTERS) {
                val count = attrs.value(counter)?.toLongOrNull()?.takeIf { it in 0..256L } ?: continue
                item.maxima[counter] = maxOf(item.maxima[counter] ?: 0L, count)
            }
        }
        event.text("durationMillis")?.toLongOrNull()?.takeIf { it >= 0 }?.let {
            item.maxDurationMillis = maxOf(item.maxDurationMillis ?: 0L, it)
        }
    }

    private fun recordTransport(
        key: InvocationKey,
        kind: String,
        event: JsonObject,
        attrs: JsonObject,
        outcome: String,
    ) {
        val item = transport[key] ?: if (transport.size < limit) {
            Transport(kind).also { transport[key] = it }
        } else {
            excludedRows++
            return
        }
        val parent = event.text("parentOperationId")
        val source = attrs.value("mangaall_network_source")
        if (item.kind != kind ||
            (parent != null && item.parent != null && parent != item.parent) ||
            (source != null && item.source != null && source != item.source)
        ) {
            item.conflicting = true
        }
        item.parent = parent ?: item.parent
        item.source = source ?: item.source
        item.outcomes.increment(outcome)
        attrs.value("http_status")?.toIntOrNull()?.takeIf { it in 100..599 }?.let(item.statuses::add)
        attrs.value("provider_http_failure")?.let(item.failures::add)
        attrs.value("provider_http_redirect_reason")?.let(item.redirectReasons::add)
        attrs.value("provider_browser_failure")?.let(item.failures::add)
        if (kind == "provider_http_request" && source in HTTP_OPERATION_SOURCES) {
            val operation = attrs.value("provider_http_operation")?.takeIf { it in HTTP_OPERATIONS }
            if (operation != null) {
                item.httpOperations += operation
                if (source != "MANGABALL" || operation == "INVENTORY") {
                    for (counter in HTTP_SIZE_COUNTERS) {
                        val size = attrs.value(counter)?.toLongOrNull()?.takeIf { it in 0..64L * 1024 * 1024 }
                            ?: continue
                        item.responseSizeMaxima[counter] = maxOf(item.responseSizeMaxima[counter] ?: 0L, size)
                    }
                }
                if (source == "WEBTOON" && operation == "SEARCH" && outcome == "succeeded" &&
                    attrs.value("http_status") == "200"
                ) {
                    item.shapeEligibleResponses++
                    val shape = attrs.value("webtoon_search_shape")?.takeIf { it in WEBTOON_SEARCH_SHAPES }
                    if (shape == null) {
                        item.responsesWithoutKnownShape++
                    } else {
                        item.webtoonSearchShapes.add(shape)
                    }
                }
                if (source == "WEBTOON" && operation in setOf("INVENTORY", "READER_ACCESS") &&
                    outcome == "succeeded" && attrs.value("http_status") == "200"
                ) {
                    item.shapeEligibleResponses++
                    val shape = attrs.value("webtoon_document_shape")?.takeIf {
                        it in WEBTOON_DOCUMENT_SHAPES && (
                            it == "EMPTY" || it == "UTF8_BYTES_OVER_192K" ||
                                (operation == "INVENTORY" && it.startsWith("INVENTORY_")) ||
                                (operation == "READER_ACCESS" && it.startsWith("VIEWER_"))
                            )
                    }
                    if (shape == null) {
                        item.responsesWithoutKnownShape++
                    } else {
                        item.webtoonDocumentShapes.add(shape)
                    }
                }
                if (source == "WEBCOMICS" && outcome == "succeeded" &&
                    attrs.value("http_status") == "200"
                ) {
                    item.shapeEligibleResponses++
                    val prefix = if (operation == "READER_ACCESS") "READER_" else "${operation}_"
                    val shape = attrs.value("webcomics_response_shape")?.takeIf {
                        it in WEBCOMICS_RESPONSE_SHAPES && (it in WEBCOMICS_COMMON_SHAPES || it.startsWith(prefix))
                    }
                    if (shape == null) {
                        item.responsesWithoutKnownShape++
                    } else {
                        item.webcomicsResponseShapes.add(shape)
                    }
                }
            }
        }
    }

    /** Resolve redirect ancestry only within this process session; missing parents remain unlinked. */
    private fun rootInvocation(key: InvocationKey): InvocationKey? {
        var current = key
        val visited = mutableSetOf<InvocationKey>()
        repeat(32) {
            if (!visited.add(current)) return null
            val item = transport[current] ?: return current.takeIf { invocations[it]?.conflicting == false }
            if (item.conflicting) return null
            current = InvocationKey(current.session, item.parent ?: return null)
        }
        return null
    }

    val projectionComplete: Boolean
        get() = excludedRows == 0L && malformedRows == 0L && projectionBudgetSkippedRows == 0L

    fun encode(laneSummary: String, report: MangaAllSmokeReport? = null): String = buildString {
        writeTo(this, laneSummary, report)
    }

    /** Serialize one row at a time; never build a full trace JSON tree and UTF-8 copy in memory. */
    fun writeTo(output: Appendable, laneSummary: String, report: MangaAllSmokeReport? = null) {
        val header = buildJsonObject {
            put("schemaVersion", 1)
            put("scope", "retained_runtime_records_only")
            report?.let { put("runId", it.runId) }
            put("projectionComplete", projectionComplete)
            put("runtimeLaneSummary", laneSummary)
            put("excludedRows", excludedRows)
            put("parsedRows", parsedRows)
            put("projectionBudgetSkippedRows", projectionBudgetSkippedRows)
            put("malformedRows", malformedRows)
            put("hostEvidenceWithoutProviderAttribution", hostEvidenceWithoutProvider)
            put("mangaallHostEvidenceWithoutCorrelation", hostEvidenceWithoutCorrelation)
            put("invocationsWithHostMarkers", invocations.values.count { it.outcomes.isNotEmpty() })
            put(
                "hostInvocationsWithoutRetainedRouterTelemetry",
                invocations.values.count { it.outcomes.isNotEmpty() && !it.routerObserved },
            )
            put("unlinkedTransportOperations", transport.keys.count { rootInvocation(it) == null })
        }
        output.append(header.toString().dropLast(1))
        writeRows(output, "invocations", invocationRows())
        writeRows(output, "transportOperations", transportRows())
        writeRows(output, "facets", facetRows())
        writeRows(output, "webcomicsTitleSamples", webcomicsSampleRows())
        writeRows(output, "hostEvidence", evidenceRows())
        writeRows(output, "readerPresentationEvidence", readerEvidenceRows())
        report?.let { writeRows(output, "works", workRows(it).asSequence()) }
        output.append('}')
    }

    private fun writeRows(output: Appendable, name: String, rows: Sequence<JsonElement>) {
        output.append(',').append(JsonPrimitive(name).toString()).append(":[")
        var first = true
        for (row in rows) {
            if (!first) output.append(',')
            first = false
            output.append(row.toString())
        }
        output.append(']')
    }

    private fun invocationRows() = invocations.asSequence().map { (key, item) ->
        buildJsonObject {
            put("sessionId", key.session)
            put("operationId", key.operation)
            item.titleRef?.let { put("canonicalTitleRef", it) }
            item.parent?.let { put("targetOperationId", it) }
            item.requestedLanguage?.let { put("hostRequestedLanguage", it) }
            put("hostOutcomes", buildJsonObject { item.outcomes.forEach { (k, v) -> put(k, v) } })
            put("routerTelemetryObserved", item.routerObserved)
            put("conflictingIdentity", item.conflicting)
        }
    }

    private fun transportRows() = transport.asSequence().map { (key, item) ->
        buildJsonObject {
            put("sessionId", key.session)
            put("operationId", key.operation)
            put("kind", item.kind)
            item.source?.let { put("source", it) }
            item.parent?.let { put("parentOperationId", it) }
            put("conflictingIdentity", item.conflicting)
            rootInvocation(key)?.let { root ->
                put("invocationOperationId", root.operation)
                // The requested facet is host scope, not proof of an upstream response language.
                invocations[root]?.requestedLanguage?.let { put("hostRequestedLanguage", it) }
            }
            put("outcomes", buildJsonObject { item.outcomes.forEach { (k, v) -> put(k, v) } })
            put("httpStatuses", buildJsonArray { item.statuses.forEach { add(JsonPrimitive(it)) } })
            put("failures", buildJsonArray { item.failures.forEach { add(JsonPrimitive(it)) } })
            put("redirectReasons", buildJsonArray { item.redirectReasons.forEach { add(JsonPrimitive(it)) } })
            if (item.httpOperations.isNotEmpty()) {
                put("httpOperations", buildJsonArray { item.httpOperations.forEach { add(JsonPrimitive(it)) } })
            }
            if (item.responseSizeMaxima.isNotEmpty()) {
                put(
                    "maxObservedResponseSizes",
                    buildJsonObject { item.responseSizeMaxima.forEach { (k, v) -> put(k, v) } },
                )
            }
            if (item.shapeEligibleResponses > 0) {
                put("shapeEligibleResponseRows", item.shapeEligibleResponses)
                put("responseRowsWithoutKnownShape", item.responsesWithoutKnownShape)
            }
            if (item.webtoonSearchShapes.isNotEmpty()) {
                put(
                    "webtoonSearchShapes",
                    buildJsonArray { item.webtoonSearchShapes.forEach { add(JsonPrimitive(it)) } },
                )
            }
            if (item.webtoonDocumentShapes.isNotEmpty()) {
                put(
                    "webtoonDocumentShapes",
                    buildJsonArray { item.webtoonDocumentShapes.forEach { add(JsonPrimitive(it)) } },
                )
            }
            if (item.webcomicsResponseShapes.isNotEmpty()) {
                put(
                    "webcomicsResponseShapes",
                    buildJsonArray { item.webcomicsResponseShapes.forEach { add(JsonPrimitive(it)) } },
                )
            }
        }
    }

    private fun facetRows() = facets.asSequence().map { (key, item) ->
        buildJsonObject {
            put("sessionId", key.invocation.session)
            put("operationId", key.invocation.operation)
            put("stage", key.stage)
            put("source", key.source)
            key.language?.let { put("language", it) }
            put("outcomes", buildJsonObject { item.outcomes.forEach { (k, v) -> put(k, v) } })
            put("codes", buildJsonArray { item.codes.forEach { add(JsonPrimitive(it)) } })
            // Progress counters can be cumulative or repeated. Never sum them as unique inventory.
            put("maxObservedCounters", buildJsonObject { item.maxima.forEach { (k, v) -> put(k, v) } })
        }
    }

    private fun webcomicsSampleRows() = webcomicsSamples.asSequence().map { (key, item) ->
        buildJsonObject {
            put("sessionId", key.invocation.session)
            put("operationId", key.invocation.operation)
            put("language", key.language)
            put("page", key.page)
            put(
                "hostInvocationCorrelated",
                invocations[key.invocation]?.let { !it.conflicting && it.outcomes.isNotEmpty() } == true,
            )
            // Repeated rows are observations, never counts of distinct source works.
            put("querySampleRows", item.queryRows)
            put(
                "candidateSampleRowsByReasonAndDetail",
                buildJsonObject { item.candidateRowsByReasonAndDetail.forEach { (k, v) -> put(k, v) } },
            )
        }
    }

    private fun evidenceRows() = evidence.asSequence().map { (key, item) ->
        buildJsonObject {
            put("canonicalTitleRef", key.titleRef)
            put("sessionId", key.session)
            put("operationId", key.operation)
            put("event", key.name)
            key.source?.let { put("source", it) }
            key.language?.let { put("language", it) }
            key.reason?.let { put("scheduleReason", it) }
            key.sourceWorkRef?.let { put("sourceWorkRef", it) }
            key.verification?.let { put("workVerification", it) }
            key.editionQualification?.let { put("editionQualification", it) }
            if (key.name == "provider_reading_cursor_state") {
                put("terminalPageObserved", item.terminalPageObserved)
                put("continuationPageObserved", item.continuationPageObserved)
            }
            item.maxDurationMillis?.let { put("maxDurationMillis", it) }
            put("outcomes", buildJsonObject { item.outcomes.forEach { (k, v) -> put(k, v) } })
            put("maxObservedCounters", buildJsonObject { item.maxima.forEach { (k, v) -> put(k, v) } })
        }
    }

    /** Retained real Reader events, not automatic probe outcomes or source attribution. */
    private fun readerEvidenceRows() = readerEvidence.asSequence().map { (key, item) ->
        buildJsonObject {
            put("sessionId", key.session)
            put("operationId", key.operation)
            key.titleRef?.let { put("canonicalTitleRef", it) }
            key.chapterRef?.let { put("canonicalChapterRef", it) }
            put("pageIndex", key.index)
            put("event", key.name)
            key.phase?.let { put("presentationPhase", it) }
            item.maxDurationMillis?.let { put("maxDurationMillis", it) }
            put("outcomes", buildJsonObject { item.outcomes.forEach { (k, v) -> put(k, v) } })
            put("maxObservedCounters", buildJsonObject { item.maxima.forEach { (k, v) -> put(k, v) } })
        }
    }

    /**
     * Link only by explicit canonical title references. This is title-level evidence:
     * unrelated concurrent work on the same title cannot be assigned exclusively to the smoke.
     */
    private fun workRows(report: MangaAllSmokeReport): JsonArray {
        val invocationTitles = invocations.entries.filterNot { it.value.conflicting }.groupBy { it.value.titleRef }
        val evidenceTitles = evidence.keys.groupBy { it.titleRef }
        val invocationParents = invocations.entries.filterNot { it.value.conflicting }.groupBy { it.value.parent }
        val repeatedTitles = report.works.mapNotNull { it.canonicalTitleRef }.groupingBy { it }.eachCount()
        return JsonArray(
            report.works.map { work ->
                buildJsonObject {
                    work.ordinal?.let { put("ordinal", it) }
                    work.operationId?.let { put("workOperationId", it) }
                    val title = work.canonicalTitleRef
                    title?.let { put("canonicalTitleRef", it) }
                    put("association", if (title == null) "NO_TITLE_REFERENCE" else "TITLE_REFERENCE_ONLY")
                    put("sameTitleInMultipleSmokeWorks", title != null && (repeatedTitles[title] ?: 0) > 1)
                    if (title != null) {
                        val linkedInvocations = invocationTitles[title].orEmpty()
                        val linkedEvidence = evidenceTitles[title].orEmpty()
                        put("retainedInvocationCount", linkedInvocations.size)
                        put("retainedHostEvidenceGroupCount", linkedEvidence.size)
                        // Source receipts are title-level retained readbacks, not an
                        // aggregate inventory verdict or a count of canonical chapters.
                        val technicalSources = linkedEvidence.filter { key ->
                            key.name == "provider_reading_cursor_persistence" &&
                                key.reason == "TECHNICAL_INVENTORY_RECORDED" &&
                                key.source in HTTP_OPERATION_SOURCES &&
                                !key.language.isNullOrBlank() && !key.sourceWorkRef.isNullOrBlank() &&
                                (evidence[key]?.outcomes?.get("succeeded") ?: 0) > 0
                        }.distinctBy { Triple(it.source, it.language, it.sourceWorkRef) }
                        put("retainedVerifiedTechnicalSourceCount", technicalSources.size)
                        put(
                            "technicalCoverageEvidence",
                            JsonArray(
                                linkedEvidence.filter {
                                    it.name == "provider_reading_source_schedule" ||
                                        it.name == "provider_reading_cursor_persistence" ||
                                        it.name == "provider_reading_source_association" ||
                                        it.name == "provider_reading_cursor_state"
                                }.map { key ->
                                    buildJsonObject {
                                        put("sessionId", key.session)
                                        put("operationId", key.operation)
                                        put("event", key.name)
                                        key.source?.let { put("source", it) }
                                        key.language?.let { put("language", it) }
                                        key.sourceWorkRef?.let { put("sourceWorkRef", it) }
                                        key.reason?.let { put("scheduleReason", it) }
                                        key.verification?.let { put("workVerification", it) }
                                        key.editionQualification?.let { put("editionQualification", it) }
                                        if (key.name == "provider_reading_cursor_state") {
                                            put("terminalPageObserved", evidence[key]?.terminalPageObserved == true)
                                            put(
                                                "continuationPageObserved",
                                                evidence[key]?.continuationPageObserved == true,
                                            )
                                        }
                                        put(
                                            "outcomes",
                                            buildJsonObject {
                                                evidence[key]?.outcomes?.forEach { (outcome, count) ->
                                                    put(outcome, count)
                                                }
                                            },
                                        )
                                    }
                                },
                            ),
                        )
                        put(
                            "hostInvocationsWithoutRouterTelemetry",
                            linkedInvocations.count { it.value.outcomes.isNotEmpty() && !it.value.routerObserved },
                        )
                    }
                    put("finished", work.finished)
                    put("readerSampleCount", work.readerSamples.size)
                    put("readerFacets", readerFacetRows(work))
                    put("pageProbes", pageProbeRows(work, invocationParents))
                }
            },
        )
    }

    private fun pageProbeRows(
        work: SmokeWorkReport,
        invocationParents: Map<String?, List<Map.Entry<InvocationKey, Invocation>>>,
    ) = JsonArray(
        work.pageProbes.map { probe ->
            buildJsonObject {
                put("operationId", probe.operationId)
                put("source", probe.source)
                probe.language?.let { put("language", it) }
                put("chapterNumber", probe.chapterNumber)
                probe.chapterVolume?.let { put("chapterVolume", it) }
                put("outcome", probe.outcome.name)
                probe.pageCount?.let { put("pageCount", it) }
                val linked = invocationParents[probe.operationId].orEmpty().filter {
                    // A conflicting title reference must not be assigned to this probe.
                    it.value.titleRef == null || it.value.titleRef == work.canonicalTitleRef
                }
                put(
                    "retainedInvocations",
                    JsonArray(
                        linked.map { (key, _) ->
                            buildJsonObject {
                                put("sessionId", key.session)
                                put("operationId", key.operation)
                            }
                        },
                    ),
                )
            }
        },
    )

    private fun readerFacetRows(work: SmokeWorkReport): JsonArray {
        val grouped = work.readerSamples.flatMap { sample ->
            sample.facets.distinctBy { it.source to it.language }
        }.groupBy { it.source to it.language }
        return JsonArray(
            grouped.map { (key, samples) ->
                buildJsonObject {
                    put("source", key.first)
                    key.second?.let { put("language", it) }
                    put("reportedSamples", samples.size)
                    put("samplesWithPersistedEvidence", samples.count { it.observed })
                    put("samplesWithMappedRows", samples.count { it.mappedRows > 0 })
                    put("samplesWithEligibleOptions", samples.count { it.labelEligible > 0 })
                    put("maxEligibleOptions", samples.maxOf { it.labelEligible })
                    put("maxMatchingUnmapped", samples.maxOf { it.matchingUnmapped })
                    put("maxMatchingOtherChapter", samples.maxOf { it.matchingOtherChapter })
                }
            },
        )
    }

    private fun conflicts(first: String?, second: String?): Boolean =
        first != null && second != null && first != second

    private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.content

    private fun JsonObject.value(key: String): String? = (get(key) as? JsonObject)?.text("value")

    private fun MutableMap<String, Int>.increment(key: String) {
        this[key] = (this[key] ?: 0) + 1
    }

    private companion object {
        val HTTP_OPERATION_SOURCES = setOf(
            "MANGABALL",
            "MANGADEX",
            "MANGADOT",
            "MANGAFIRE",
            "ATSUMARU",
            "WEBTOON",
            "WEBCOMICS",
        )
        val HTTP_OPERATIONS = setOf("SEARCH", "DETAIL", "INVENTORY", "READER_ACCESS")
        val HTTP_SIZE_COUNTERS = listOf("http_response_content_length_bytes", "http_response_chars_observed")
        val WEBTOON_SEARCH_SHAPES = setOf(
            "EMPTY",
            "UTF8_BYTES_OVER_192K",
            "EXPECTED_MARKERS",
            "NO_RESULT_MARKERS",
            "MIXED_RESULT_MARKERS",
            "HTML_WITH_CHALLENGE_MARKER",
            "HTML_WITH_REDIRECT_MARKER",
            "HTML_WITH_LOGIN_FORM_MARKER",
            "HTML_WITHOUT_MARKERS",
            "OTHER_WITHOUT_MARKERS",
        )
        val WEBTOON_DOCUMENT_SHAPES = setOf(
            "EMPTY",
            "UTF8_BYTES_OVER_192K",
            "INVENTORY_NO_IDENTITY_MARKER",
            "INVENTORY_IDENTITY_MISMATCH",
            "INVENTORY_REGIONAL_REFERENCE_ONLY",
            "INVENTORY_NO_EPISODE_MARKER",
            "INVENTORY_MARKERS_PRESENT",
            "VIEWER_NO_IDENTITY_MARKER",
            "VIEWER_IDENTITY_MISMATCH",
            "VIEWER_REGIONAL_REFERENCE_ONLY",
            "VIEWER_NO_IMAGE_CONTAINER",
            "VIEWER_NO_IMAGE_URL_MARKER",
            "VIEWER_MARKERS_PRESENT",
        )
        val WEBCOMICS_TITLE_REASONS = setOf(
            "matched",
            "rejectedPrefixUnqualified",
            "rejectedContainsNotPrefix",
            "rejectedTokenOverlapOnly",
            "rejectedNoUsableTitle",
            "rejectedNoTokenOverlap",
        )
        val WEBCOMICS_DETAIL_OUTCOMES = setOf(
            "NOT_QUERIED",
            "VERIFIED_WITH_ALIASES",
            "VERIFIED_NO_ALIASES",
            "DETAIL_FAILED",
        )
        val WEBCOMICS_COMMON_SHAPES = setOf(
            "EMPTY", "UTF8_BYTES_OVER_192K", "INVALID_JSON", "NON_OBJECT", "MISSING_INTEGER_CODE", "LOCKED_1208",
            "OTHER_CODE", "SUCCESS_DATA_MISSING", "SUCCESS_DATA_NOT_OBJECT", "SUCCESS_OTHER_SHAPE",
        )
        val WEBCOMICS_RESPONSE_SHAPES = WEBCOMICS_COMMON_SHAPES + setOf(
            "SEARCH_LIST_MISSING",
            "SEARCH_LIST_TOO_LARGE", "SEARCH_PAGINATION_INVALID", "SEARCH_VALID", "SEARCH_EMPTY_TERMINAL",
            "DETAIL_NAME_MISSING", "DETAIL_NAME_TOO_LONG", "DETAIL_IDENTITY_UNATTESTED",
            "DETAIL_BOOK_ID_MISMATCH", "DETAIL_VALID", "INVENTORY_LIST_MISSING", "INVENTORY_LIST_TOO_LARGE",
            "INVENTORY_PAGINATION_INVALID", "INVENTORY_IMPLICIT_TERMINAL", "INVENTORY_IMPLICIT_CONTINUATION",
            "INVENTORY_BOOK_ID_MISMATCH", "INVENTORY_VALID", "INVENTORY_EMPTY_TERMINAL",
            "READER_IMAGES_MISSING", "READER_IMAGES_EMPTY", "READER_IMAGES_TOO_LARGE", "READER_VALID",
        )
        val EVIDENCE_NAMES = setOf(
            "provider_reading_reconciled_writes",
            "provider_reading_target_admission",
            "provider_reading_target_publication",
            "provider_reading_lookup_attempt",
            "provider_reading_chapter_attempt",
            "provider_reading_snapshot_result",
            "provider_reading_source_schedule",
            "provider_reading_cursor_state",
            "provider_reading_cursor_persistence",
            "provider_reading_page_evidence",
            "provider_reading_page_detail",
            "provider_reading_source_association",
        )
        val READER_NAMES = setOf("reader_page_load", "reader_page_presentation")
        val READER_COUNTERS = listOf("page_count", "page_bytes", "http_status")
        val EVENT_NAMES = EVIDENCE_NAMES + READER_NAMES + setOf(
            "mangaall_router_invocation",
            "mangaall_router_progress",
            "mangaall_webcomics_title_sample",
            "provider_http_request",
            "provider_browser_request",
        )

        // Page maxima are not unique inventory counts: a page may be retried.
        val NATIVE_PAGE_COUNTERS = listOf(
            "provider_page_missing_number_count",
            "provider_page_unknown_identity_count",
            "provider_page_low_confidence_count",
            "provider_page_hint_conflict_count",
            "provider_page_unsafe_shape_count",
            "provider_page_reliable_identity_count",
            "provider_page_volume_count",
            "provider_page_native_title_blocks_number_count",
        )
        val EVIDENCE_COUNTERS = listOf(
            "page_index",
            "candidate_count",
            "accepted_count",
            "binding_count",
            "observation_count",
            "partial_evidence_count",
            "item_count",
            "chapter_count",
            "persisted_mapped_count",
            "persisted_unmapped_count",
            "persisted_detached_count",
            "provider_source_creator_count",
            "provider_verified_creator_count",
        )
        val COUNTERS = listOf(
            "candidate_count",
            "router_matched_count",
            "router_primary_exact_count",
            "router_alias_exact_count",
            "router_qualified_match_count",
            "router_detail_verified_count",
            "router_detail_failed_count",
            "router_detail_unverified_count",
            "router_author_present_count",
            "router_rejected_detail_verified_count",
            "router_rejected_detail_failed_count",
            "router_rejected_detail_unverified_count",
            "router_rejected_alias_present_count",
            "router_rejected_prefix_unqualified_count",
            "router_rejected_contains_not_prefix_count",
            "router_rejected_token_overlap_count",
            "router_rejected_no_usable_title_count",
            "router_rejected_no_token_overlap_count",
            "rejected_count",
            "router_published_count",
            "router_duplicate_count",
            "router_deferred_count",
        )
    }
}
