package eu.kanade.tachiyomi.data.tsuzuki.diagnostics

import kotlinx.serialization.json.Json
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
    }

    private class Facet {
        val outcomes = sortedMapOf<String, Int>()
        val maxima = sortedMapOf<String, Long>()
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
    }

    private val transport = linkedMapOf<InvocationKey, Transport>()
    private val invocations = linkedMapOf<InvocationKey, Invocation>()
    private val facets = linkedMapOf<FacetKey, Facet>()
    private var excludedRows = 0L
    private var malformedRows = 0L

    init {
        require(limit > 0)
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
        if (EVENT_NAMES.none(line::contains)) return
        try {
            val event = Json.parseToJsonElement(line) as? JsonObject ?: error("Invalid event")
            val name = event.text("name")
            if (name !in EVENT_NAMES) return
            val attrs = event["attributes"] as? JsonObject ?: error("Missing attributes")
            if (attrs.value("provider_id") != "app.tsuzuki.mangaall") return
            val key = InvocationKey(
                requireNotNull(event.text("sessionId")),
                requireNotNull(event.text("operationId")),
            )
            val outcome = requireNotNull(event.text("outcome"))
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
                invocation.titleRef = attrs.value("canonical_title_ref") ?: invocation.titleRef
                invocation.parent = event.text("parentOperationId") ?: invocation.parent
                invocation.requestedLanguage = attrs.value("requested_language") ?: invocation.requestedLanguage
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
            for (counter in COUNTERS) {
                val count = attrs.value(counter)?.toLongOrNull()?.takeIf { it >= 0 } ?: continue
                facet.maxima[counter] = maxOf(facet.maxima[counter] ?: 0L, count)
            }
        } catch (_: Exception) {
            malformedRows++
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
        attrs.value("provider_browser_failure")?.let(item.failures::add)
    }

    /** Resolve redirect ancestry only within this process session; missing parents remain unlinked. */
    private fun rootInvocation(key: InvocationKey): InvocationKey? {
        var current = key
        val visited = mutableSetOf<InvocationKey>()
        repeat(32) {
            if (!visited.add(current)) return null
            val item = transport[current] ?: return current.takeIf { it in invocations }
            if (item.conflicting) return null
            current = InvocationKey(current.session, item.parent ?: return null)
        }
        return null
    }

    fun encode(laneSummary: String): String = buildJsonObject {
        put("schemaVersion", 1)
        put("scope", "retained_runtime_records_only")
        put("runtimeLaneSummary", laneSummary)
        put("excludedRows", excludedRows)
        put("malformedRows", malformedRows)
        put("invocationsWithHostMarkers", invocations.values.count { it.outcomes.isNotEmpty() })
        put(
            "hostInvocationsWithoutRetainedRouterTelemetry",
            invocations.values.count { it.outcomes.isNotEmpty() && !it.routerObserved },
        )
        put("invocations", buildJsonArray {
            invocations.forEach { (key, item) ->
                add(buildJsonObject {
                    put("sessionId", key.session)
                    put("operationId", key.operation)
                    item.titleRef?.let { put("canonicalTitleRef", it) }
                    item.parent?.let { put("targetOperationId", it) }
                    item.requestedLanguage?.let { put("hostRequestedLanguage", it) }
                    put("hostOutcomes", buildJsonObject { item.outcomes.forEach { (k, v) -> put(k, v) } })
                    put("routerTelemetryObserved", item.routerObserved)
                })
            }
        })
        put("unlinkedTransportOperations", transport.keys.count { rootInvocation(it) == null })
        put("transportOperations", buildJsonArray {
            transport.forEach { (key, item) ->
                add(buildJsonObject {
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
                })
            }
        })
        put("facets", buildJsonArray {
            facets.forEach { (key, item) ->
                add(buildJsonObject {
                    put("sessionId", key.invocation.session)
                    put("operationId", key.invocation.operation)
                    put("stage", key.stage)
                    put("source", key.source)
                    key.language?.let { put("language", it) }
                    put("outcomes", buildJsonObject { item.outcomes.forEach { (k, v) -> put(k, v) } })
                    // Progress counters can be cumulative or repeated. Never sum them as unique inventory.
                    put("maxObservedCounters", buildJsonObject { item.maxima.forEach { (k, v) -> put(k, v) } })
                })
            }
        })
    }.toString()

    private fun JsonObject.text(key: String): String? = (get(key) as? JsonPrimitive)?.content

    private fun JsonObject.value(key: String): String? = (get(key) as? JsonObject)?.text("value")

    private fun MutableMap<String, Int>.increment(key: String) {
        this[key] = (this[key] ?: 0) + 1
    }

    private companion object {
        val EVENT_NAMES = setOf(
            "mangaall_router_invocation",
            "mangaall_router_progress",
            "provider_http_request",
            "provider_browser_request",
        )
        val COUNTERS = listOf(
            "candidate_count",
            "router_matched_count",
            "rejected_count",
            "router_published_count",
            "router_duplicate_count",
            "router_deferred_count",
        )
    }
}
