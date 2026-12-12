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
